package com.kingtaooooo.m500.selfcheck;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * M500 状态自检的核心检查逻辑（纯只读，不改任何系统状态）
 * 作者：KingTaooooo
 *
 * v2.0 的变化：v1.0 只查「东西在不在」，查不到「东西还在不在干活」。
 * 2026-12-29 盘出的模块故障（audio_rate 整夜空转、powerkeeper 静默失效）
 * 全是「目录在、进程在、其实什么都没做」，静态点名一律报通过。
 * 所以这一版补了运行时活性层：
 *  - 守护型模块的主进程是否真的在（按 /proc/&lt;pid&gt;/cwd 归属 + ppid 认主进程，双实例也能抓）
 *  - SELinux 三个节点是否还能读（读不到 = 模块静默失效的根因）
 *  - 后台限制有没有误伤白名单应用（直接读 pk.conf 的白名单再逐个读回 appops）
 *  - 模块目录里有没有堆积的备份残留（版本混乱的根源）
 *  - 电池时间线不只看有没有内容，还看最后一条有多旧
 */
public class Checks {

    public static final int OK = 0;
    public static final int WARN = 1;
    public static final int FAIL = 2;

    public static class Item {
        public final String name;
        public final int level;
        public final String detail;

        public Item(String name, int level, String detail) {
            this.name = name;
            this.level = level;
            this.detail = detail;
        }
    }

    /**
     * v2.2：不再在代码里写死"这台机器有哪几个模块"。
     * 每个模块目录可以自带一份 selftest.conf 声明自己该怎么被检查
     * （kind / procs / exists / check / fresh / prop / port），自检按声明干活。
     * 新增模块只要带一份 conf 就自动纳入；不带 conf 的会被点名"未登记自检"，
     * 而不是像以前那样——清单没改，它就悄无声息地不受检。
     */
    public static final String CONF_NAME = "selftest.conf";

    /**
     * v2.6：契约文件从「模块目录内」搬到「/data/adb/selftest.d/模块id.conf」。
     * 原因：Zygisk Next 启动时会校验自己模块目录的文件完整性，目录里多一个它不认识的
     * selftest.conf 就写 .abort_msg "Module files corrupted" 并拒绝注入，整机 Xposed 全瘫
     * （2026-12-29 实测）。模块目录之外的契约不影响任何模块的自我校验。
     * 这里同时兼容旧布局：selftest.d 里没有该模块的 conf 时，才回退读模块目录内的。
     */
    public static final String CONF_LIST_SH =
            "CONFS=\"\"; "
                    + "for f in /data/adb/selftest.d/*.conf; do [ -f \"$f\" ] || continue; CONFS=\"$CONFS $f\"; done; "
                    + "for f in /data/adb/modules/*/" + CONF_NAME + "; do [ -f \"$f\" ] || continue; "
                    + "mid=$(basename $(dirname \"$f\")); "
                    + "[ -f \"/data/adb/selftest.d/$mid.conf\" ] && continue; CONFS=\"$CONFS $f\"; done; ";

    /** 由当前的 $f（契约文件路径）推出模块 id 到变量 i。 */
    public static final String MODID_OF =
            "case \"$f\" in /data/adb/selftest.d/*) i=$(basename \"$f\" .conf);; "
                    + "*) i=$(basename $(dirname \"$f\"));; esac; ";

    /**
     * 契约比对脚本：在设备端按每个 conf 跑完，只把「OK|模块|说明」「BAD|模块|说明」传回来。
     * 不把节点值整段拉回 Java，免得脚本类文件太长把输出撑爆。
     */
    private static final String CONF_CHECK_SH =
            CONF_LIST_SH
                    + "for f in $CONFS; do\n"
                    + "  [ -f \"$f\" ] || continue\n"
                    + "  " + MODID_OF + "\n"
                    + "  grep '^exists=' \"$f\" 2>/dev/null | cut -d= -f2- | while read -r p; do\n"
                    + "    if [ -e \"$p\" ]; then echo \"OK|$i|有 $(basename $p)\"; else echo \"BAD|$i|缺 $(basename $p)\"; fi\n"
                    + "  done\n"
                    + "  grep '^check=' \"$f\" 2>/dev/null | cut -d= -f2- | while read -r kv; do\n"
                    + "    p=${kv%%=*}; w=${kv#*=}; g=$(cat \"$p\" 2>/dev/null | tr -d ' \\n')\n"
                    + "    case \"$w\" in\n"
                    + "      ~*) x=${w#\\~}; case \"$g\" in *\"$x\"*) echo \"OK|$i|$(basename $p)\";; *) echo \"BAD|$i|$(basename $p) 期望含 $x，实际 ${g:-空}\";; esac ;;\n"
                    + "      *) if [ \"$g\" = \"$w\" ]; then echo \"OK|$i|$(basename $p)\"; else echo \"BAD|$i|$(basename $p) 期望 $w，实际 ${g:-空}\"; fi ;;\n"
                    + "    esac\n"
                    + "  done\n"
                    + "  grep '^fresh=' \"$f\" 2>/dev/null | cut -d= -f2- | while read -r kv; do\n"
                    + "    p=${kv%%=*}; h=${kv#*=}; t=$(stat -c %Y \"$p\" 2>/dev/null)\n"
                    + "    if [ -z \"$t\" ]; then echo \"BAD|$i|$(basename $p) 文件不存在\"; else\n"
                    + "      age=$(( ( $(date +%s) - t ) / 3600 ))\n"
                    + "      if [ \"$age\" -le \"$h\" ]; then echo \"OK|$i|$(basename $p) ${age}h 前更新\"; else echo \"BAD|$i|$(basename $p) 已 ${age}h（限 ${h}h）\"; fi\n"
                    + "    fi\n"
                    + "  done\n"
                    + "  grep '^prop=' \"$f\" 2>/dev/null | cut -d= -f2- | while read -r kv; do\n"
                    + "    n=${kv%%=*}; p=${kv#*=}; pv=$(getprop \"$n\"); nv=$(cat \"$p\" 2>/dev/null | tr -d ' \\n')\n"
                    + "    if [ -n \"$nv\" ] && [ \"$pv\" = \"$nv\" ]; then echo \"OK|$i|$n\"; else echo \"BAD|$i|$n 属性 ${pv:-空}/节点 ${nv:-空}\"; fi\n"
                    + "  done\n"
                    /* v2.10：prop= 比的是原样字符串，只适合节点本身就是 0/1 的情形。
                       节点吐的是 Charging/Discharging 这类文本、模块却把它归一化成 0/1 导出时，
                       prop= 永远不可能相等，红得毫无意义（m500_chgstate 就踩了这个）。
                       propcheck= 是给这种归一化属性用的条件断言，一行一个模式：
                       propcheck=属性名=期望值=节点路径=节点应命中的模式
                       节点命中模式时才要求属性等于期望值，没命中说明当前不是这种状态，跳过不报。
                       例：propcheck=sys.m500.batt_charging=1=/sys/class/power_supply/cw2015/status=Charging* */
                    + "  grep '^propcheck=' \"$f\" 2>/dev/null | cut -d= -f2- | while read -r kv; do\n"
                    + "    n=${kv%%=*}; r=${kv#*=}; want=${r%%=*}; r2=${r#*=}; p=${r2%%=*}; pat=${r2#*=}\n"
                    + "    [ -n \"$pat\" ] || continue\n"
                    + "    pv=$(getprop \"$n\"); nv=$(cat \"$p\" 2>/dev/null | tr -d ' \\n')\n"
                    + "    case \"$nv\" in\n"
                    + "      $pat) if [ \"$pv\" = \"$want\" ]; then echo \"OK|$i|$n\"; else echo \"BAD|$i|$n 节点 ${nv:-空} 时属性应为 $want，实际 ${pv:-空}\"; fi ;;\n"
                    + "    esac\n"
                    + "  done\n"
                    + "  grep '^port=' \"$f\" 2>/dev/null | cut -d= -f2- | while read -r pt; do\n"
                    + "    n=$(ss -ltn 2>/dev/null | grep -c \":$pt\")\n"
                    + "    if [ \"$n\" -gt 0 ]; then echo \"OK|$i|端口 $pt 在听\"; else echo \"BAD|$i|端口 $pt 没在听\"; fi\n"
                    + "  done\n"
                    + "  k=$(grep -m1 '^kind=' \"$f\" 2>/dev/null | cut -d= -f2)\n"
                    + "  if [ \"$k\" = \"managed\" ]; then\n"
                    + "    pn=$(grep -m1 '^proc=' \"$f\" 2>/dev/null | cut -d= -f2)\n"
                    + "    if [ -n \"$pn\" ]; then\n"
                    + "      n=$(ps -A -o ARGS 2>/dev/null | grep \"$pn\" | grep -v grep | wc -l)\n"
                    + "      if [ \"$n\" -gt 0 ]; then echo \"OK|$i|托管进程 $pn 在跑\"; else echo \"BAD|$i|托管进程 $pn 不在\"; fi\n"
                    + "    fi\n"
                    + "  fi\n"
                    + "done\n";

    /** 需要长期驻留守护进程的模块（必须有 service.sh 且一直活着）。 */

    /** 模块脚本要读、SELinux 却默认拒绝给 magisk 域的节点 */
    public static final String[] WATCHED_NODES = {
            "/sys/class/backlight/panel0-backlight/brightness",
            "/sys/class/switch/h2w/state",
            "/sys/class/power_supply/cw2015/capacity"
    };

    /**
     * v2.3：自制 App 也不写死清单了，改成现扫 pm list 里 com.kingtaooooo.* 的包。
     * 以前写死 7 个包名，新做的 App 不会被统计，"7 个都在"这句话本身就过期。
     */

    public static final String TIMELINE = "/data/adb/m500logs/电池时间线.log";
    public static final String PK_CONF = "/data/adb/modules/m500_powerkeeper/pk.conf";

    /** 时间线超过这个小时数没更新就提示（正常使用三天内必然有插拔/充放电事件） */
    public static final int TIMELINE_STALE_HOURS = 72;

    /* ------------------------------------------------------------------ */

    public static List<Item> run(Context ctx) {
        List<Item> out = new ArrayList<>();

        /* 1. root / magisk */
        String id = su("id").trim();
        boolean rooted = id.contains("uid=0");
        if (!rooted) {
            out.add(new Item("Root 与 Magisk", FAIL, "拿不到 root，后面所有检查都不可靠：" + one(id)));
            return out;   // 没 root 继续查没有意义
        }
        String mv = su("/data/adb/magisk/magisk -V 2>/dev/null").trim();
        out.add(new Item("Root 与 Magisk", OK, mv.isEmpty() ? "root 可用" : "root 可用，Magisk " + mv));

        /* 2. Magisk 模块：全量扫目录，受不受检看它自己有没有 selftest.conf（v2.2 去掉硬编码清单） */
        String modOut = su("for d in /data/adb/modules/*/; do d=${d%/}; i=$(basename $d); "
                + "if [ -e \"$d/remove\" ] && [ -e \"$d/disable\" ]; then s=temp; "
                + "elif [ -e \"$d/remove\" ]; then s=remove; "
                + "elif [ -e \"$d/disable\" ]; then s=disabled; else s=on; fi; "
                + "v=$(grep -m1 '^version=' \"$d/module.prop\" 2>/dev/null | cut -d= -f2); "
                + "if [ -f \"/data/adb/selftest.d/$i.conf\" ] || [ -f \"$d/" + CONF_NAME + "\" ]; then c=1; else c=0; fi; "
                + "echo \"$s|$i|$v|$c\"; done");
        List<String> gone = new ArrayList<>();        // 待删除
        List<String> disabled = new ArrayList<>();    // 已禁用（点名，但不判故障）
        List<String> noConf = new ArrayList<>();      // 启用但没登记自检
        int covered = 0;
        for (String line : modOut.split("\n")) {
            String[] f = line.trim().split("\\|");
            if (f.length < 4) continue;
            String st = f[0];
            String mid = f[1];
            String ver = f[2];
            boolean hasConf = "1".equals(f[3]);
            if ("remove".equals(st)) gone.add(mid);
            else if ("disabled".equals(st) || "temp".equals(st)) disabled.add(mid + (ver.isEmpty() ? "" : " " + ver));
            else if (hasConf) covered++;
            else noConf.add(mid);
        }
        int modTotal = covered + noConf.size() + disabled.size() + gone.size();
        if (modTotal == 0) {
            out.add(new Item("Magisk 模块", FAIL, "扫不到 /data/adb/modules 下任何模块，root 或挂载可能有问题"));
        } else {
            StringBuilder mdesc = new StringBuilder();
            mdesc.append(modTotal).append(" 个模块：").append(covered).append(" 个启用且带契约（受检）");
            if (!noConf.isEmpty()) mdesc.append("，").append(noConf.size()).append(" 个未登记");
            if (!disabled.isEmpty()) mdesc.append("，").append(disabled.size()).append(" 个已禁用");
            if (!gone.isEmpty()) mdesc.append("，").append(gone.size()).append(" 个待删除");
            if (!disabled.isEmpty()) {
                mdesc.append("（已禁用：").append(join(disabled.toArray(new String[0]))).append("，不在自检范围）");
            }
            if (!gone.isEmpty()) {
                out.add(new Item("Magisk 模块", FAIL,
                        "待删除的模块下次开机会被清掉：" + join(gone.toArray(new String[0])) + "  ——" + mdesc));
            } else if (!noConf.isEmpty()) {
                out.add(new Item("Magisk 模块", WARN,
                        "这些模块没登记自检契约（/data/adb/selftest.d/<模块id>.conf），自检查不出它们在不在干活："
                                + join(noConf.toArray(new String[0])) + "  ——" + mdesc));
            } else {
                out.add(new Item("Magisk 模块", OK, mdesc.toString()));
            }
        }

        /* 3. 模块进程活性（v2.2：要查哪些守护模块由各自 conf 的 kind=daemon 决定，不写死） */
        String confOut = su(CONF_LIST_SH + "for f in $CONFS; do [ -f \"$f\" ] || continue; "
                + MODID_OF
                + "k=$(grep -m1 '^kind=' \"$f\" 2>/dev/null | cut -d= -f2); "
                + "n=$(grep -m1 '^procs=' \"$f\" 2>/dev/null | cut -d= -f2); "
                + "echo \"$i|$k|$n\"; done");
        List<String> daemon = new ArrayList<>();
        Map<String, Integer> wantProcs = new LinkedHashMap<>();
        for (String line : confOut.split("\n")) {
            String[] f = line.trim().split("\\|");
            if (f.length < 2 || !"daemon".equals(f[1])) continue;
            daemon.add(f[0]);
            int n = 1;
            if (f.length >= 3 && !f[2].isEmpty()) {
                try {
                    n = Integer.parseInt(f[2]);
                } catch (NumberFormatException ignored) {
                }
            }
            wantProcs.put(f[0], Integer.valueOf(n));
        }
        // 输出格式：模块id pid ppid，每行一个
        // 认主进程不能只看 cwd：运行期手动/异常拉起的守护 cwd 可能是 /，但 cmdline 里有模块路径。
        // 两者任一命中即可（v2.4 修：曾把 cwd=/ 的正常守护误判为"没在跑"）。
        String procOut = su("ps -A -o PID,ARGS 2>/dev/null | awk '/service\\.sh/ {print $1}' | while read p; do "
                + "c=$(readlink /proc/$p/cwd 2>/dev/null); m=; "
                + "case \"$c\" in /data/adb/modules/*) m=${c#/data/adb/modules/};; esac; "
                + "if [ -z \"$m\" ]; then a=$(tr '\\0' ' ' < /proc/$p/cmdline 2>/dev/null); "
                + "case \"$a\" in *\"/data/adb/modules/\"*) x=${a#*/data/adb/modules/}; m=${x%%/*};; esac; fi; "
                + "[ -n \"$m\" ] && echo \"$m $p $(awk '{print $4}' /proc/$p/stat 2>/dev/null)\"; done");
        Map<String, List<Integer>> pids = new LinkedHashMap<>();
        Map<Integer, Integer> ppidOf = new LinkedHashMap<>();
        int totalProc = 0;
        for (String line : procOut.split("\n")) {
            String[] f = line.trim().split("\\s+");
            if (f.length < 3) continue;
            try {
                String mid = f[0];
                int pid = Integer.parseInt(f[1]);
                int pp = Integer.parseInt(f[2]);
                List<Integer> l = pids.get(mid);
                if (l == null) {
                    l = new ArrayList<Integer>();
                    pids.put(mid, l);
                }
                l.add(Integer.valueOf(pid));
                ppidOf.put(Integer.valueOf(pid), Integer.valueOf(pp));
                totalProc++;
            } catch (NumberFormatException ignored) {
            }
        }
        List<String> down = new ArrayList<>();
        List<String> dup = new ArrayList<>();
        for (String m : daemon) {
            int expect = wantProcs.containsKey(m) ? wantProcs.get(m).intValue() : 1;
            List<Integer> list = pids.get(m);
            if (list == null || list.isEmpty()) {
                down.add(m);
                continue;
            }
            int mains = 0;
            for (int i = 0; i < list.size(); i++) {
                Integer pid = list.get(i);
                Integer pp = ppidOf.get(pid);
                if (pp == null || !list.contains(pp)) mains++;   // ppid 不在本模块进程集合里 = 主进程
            }
            if (mains == 0) down.add(m);
            else if (mains < expect) down.add(m + "(主进程 " + mains + "/" + expect + ")");
            else if (mains > expect) dup.add(m + "(" + mains + " 个主进程，声明 " + expect + ")");
        }
        if (daemon.isEmpty()) {
            out.add(new Item("模块进程活性", WARN, "没有任何模块在 " + CONF_NAME + " 里声明 kind=daemon，这一项没东西可查"));
        } else if (down.isEmpty() && dup.isEmpty()) {
            out.add(new Item("模块进程活性", OK,
                    "按契约声明的 " + daemon.size() + " 个守护模块，主进程都在（共 " + totalProc + " 个 service.sh 进程）"));
        } else {
            StringBuilder d = new StringBuilder();
            if (!down.isEmpty()) d.append("没在跑：").append(join(down.toArray(new String[0])))
                    .append("（目录在但守护没起来，或启动后退出） ");
            if (!dup.isEmpty()) d.append("重复实例：").append(join(dup.toArray(new String[0])));
            out.add(new Item("模块进程活性", FAIL, d.toString().trim()));
        }

        /* 3.5 模块契约值（v2.2 新增）：照每个模块自己声明的目标值逐个核对 */
        String b64 = android.util.Base64.encodeToString(
                CONF_CHECK_SH.getBytes(java.nio.charset.Charset.forName("UTF-8")),
                android.util.Base64.NO_WRAP);
        String cvOut = su("printf '%s' " + b64
                + " | base64 -d > /data/local/tmp/.sc_conf.sh 2>/dev/null; "
                + "sh /data/local/tmp/.sc_conf.sh 2>/dev/null; rm -f /data/local/tmp/.sc_conf.sh", 20000);
        int cvOk = 0;
        List<String> cvBad = new ArrayList<>();
        for (String line : cvOut.split("\n")) {
            int i1 = line.indexOf('|');
            if (i1 < 0) continue;
            String lv = line.substring(0, i1).trim();
            String rest = line.substring(i1 + 1).trim();
            if ("OK".equals(lv)) cvOk++;
            else if ("BAD".equals(lv) && !rest.isEmpty()) cvBad.add(rest);
        }
        if (cvBad.isEmpty() && cvOk == 0) {
            out.add(new Item("模块契约值", WARN, "没有任何模块带 " + CONF_NAME + "，这一层还是空的"));
        } else if (cvBad.isEmpty()) {
            out.add(new Item("模块契约值", OK, "契约 check 断言 " + cvOk + " 条全部达标（" + covered + " 个模块；存在性/新鲜度/端口类由全栈自检脚本另算，两边口径不同不代表故障）"));
        } else {
            StringBuilder d = new StringBuilder();
            int n = 0;
            for (String s : cvBad) {
                if (n++ > 0) d.append("；");
                d.append(s);
                if (n >= 5) {
                    d.append("；…共 ").append(cvBad.size()).append(" 条不达标");
                    break;
                }
            }
            out.add(new Item("模块契约值", FAIL, "不达标：" + d));
        }

        /* 4. SELinux 节点可读（v2.0 新增：这是模块静默失效最常见的根因） */
        String nodeOut = su("for f in " + join(WATCHED_NODES, " ") + "; do "
                + "if cat \"$f\" >/dev/null 2>&1; then echo \"OK $f\"; else echo \"DENY $f\"; fi; done");
        List<String> deny = new ArrayList<>();
        List<String> readable = new ArrayList<>();
        for (String line : nodeOut.split("\n")) {
            String t = line.trim();
            if (t.startsWith("DENY ")) deny.add(shortNode(t.substring(5)));
            else if (t.startsWith("OK ")) readable.add(shortNode(t.substring(3)));
        }
        if (deny.isEmpty() && readable.isEmpty()) {
            out.add(new Item("SELinux 节点可读", WARN, "节点检查没有返回结果，可能 su 执行异常"));
        } else if (deny.isEmpty()) {
            out.add(new Item("SELinux 节点可读", OK,
                    readable.size() + " 个关键节点都能读（" + join(readable.toArray(new String[0]))
                            + "），模块不会因权限静默失效"));
        } else {
            out.add(new Item("SELinux 节点可读", FAIL,
                    "读不到：" + join(deny.toArray(new String[0]))
                            + "。任一个模块的 sepolicy.rule 丢失或开机注入失败就会这样，"
                            + "依赖它的模块会静默失效（典型：整夜空转、熄屏后不再扫描）。"));
        }

        /* 5. Xposed 框架服务（2026-12-29 换到 Vector：守护进程名是 vectord；保留 lspd 兼容） */
        String vd = su("ps -A -o NAME= 2>/dev/null | grep -x vectord | head -1").trim();
        String lspd = su("ps -A -o NAME= 2>/dev/null | grep -x lspd | head -1").trim();
        boolean fwAlive = !vd.isEmpty() || !lspd.isEmpty();
        String fwDetail;
        if (!vd.isEmpty()) fwDetail = "Vector 守护进程 vectord 在跑";
        else if (!lspd.isEmpty()) fwDetail = "老 LSPosed lspd 在跑";
        else fwDetail = "找不到 vectord/lspd，Xposed 模块不会注入";
        out.add(new Item("Xposed 框架服务", fwAlive ? OK : FAIL, fwDetail));

        /* 6. Xposed 模块配置（读库，只读副本；兼容两种 schema：
              - Vector（2026-12-29 起）：modules 表自带 enabled，scope 表用 mid 关联
              - 老 LSPosed：modules_state 表存 enabled，scope 表直接存 module_pkg_name） */
        Map<String, String> enabled = new LinkedHashMap<>();
        Map<String, List<String>> scopes = new LinkedHashMap<>();
        List<String> deadPaths = new ArrayList<>();
        String dbErr = null;
        try {
            File db = new File(ctx.getCacheDir(), "lspd_read.db");
            su("cp -f /data/adb/lspd/config/modules_config.db " + db.getAbsolutePath() + " 2>/dev/null; "
                    + "cp -f /data/adb/lspd/config/modules_config.db-wal " + db.getAbsolutePath() + "-wal 2>/dev/null; "
                    + "cp -f /data/adb/lspd/config/modules_config.db-shm " + db.getAbsolutePath() + "-shm 2>/dev/null; "
                    + "chmod 644 " + db.getAbsolutePath() + "* 2>/dev/null");
            SQLiteDatabase d = SQLiteDatabase.openDatabase(db.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY);

            // 探测 schema：scope 表有没有 mid 列（Vector 用 mid 关联，老 LSPosed 直接存 module_pkg_name）
            boolean vecSchema = false;
            Cursor probe = d.rawQuery("pragma table_info(scope)", null);
            while (probe.moveToNext()) {
                if ("mid".equals(probe.getString(1))) { vecSchema = true; break; }
            }
            probe.close();

            if (vecSchema) {
                Cursor c = d.rawQuery("select module_pkg_name, apk_path, enabled from modules", null);
                while (c.moveToNext()) {
                    String pkg = c.getString(0);
                    if ("lspd".equals(pkg)) continue;   // Vector 自身占位条目，不算用户模块
                    String apk = c.isNull(1) ? "" : c.getString(1);
                    enabled.put(pkg, String.valueOf(c.getInt(2)));
                    if (!apk.isEmpty() && su("test -f " + apk + " && echo 1 || echo 0").trim().equals("0")) {
                        deadPaths.add(pkg);
                    }
                }
                c.close();
                c = d.rawQuery("select m.module_pkg_name, s.app_pkg_name from scope s join modules m on s.mid=m.mid where s.user_id=0", null);
                while (c.moveToNext()) {
                    String k = c.getString(0);
                    List<String> l = scopes.get(k);
                    if (l == null) {
                        l = new ArrayList<>();
                        scopes.put(k, l);
                    }
                    l.add(c.getString(1));
                }
                c.close();
            } else {
                Cursor c = d.rawQuery("select module_pkg_name, apk_path from modules", null);
                while (c.moveToNext()) {
                    String pkg = c.getString(0);
                    String apk = c.isNull(1) ? "" : c.getString(1);
                    enabled.put(pkg, "0");
                    if (!apk.isEmpty() && su("test -f " + apk + " && echo 1 || echo 0").trim().equals("0")) {
                        deadPaths.add(pkg);
                    }
                }
                c.close();
                c = d.rawQuery("select module_pkg_name, enabled from modules_state where user_id=0", null);
                while (c.moveToNext()) {
                    enabled.put(c.getString(0), String.valueOf(c.getInt(1)));
                }
                c.close();
                c = d.rawQuery("select module_pkg_name, app_pkg_name from scope where user_id=0", null);
                while (c.moveToNext()) {
                    String k = c.getString(0);
                    List<String> l = scopes.get(k);
                    if (l == null) {
                        l = new ArrayList<>();
                        scopes.put(k, l);
                    }
                    l.add(c.getString(1));
                }
                c.close();
            }
            d.close();
        } catch (Throwable t) {
            dbErr = one(String.valueOf(t));
        }

        if (dbErr != null) {
            out.add(new Item("Xposed 模块配置", WARN, "读不到模块库：" + dbErr));
        } else {
            List<String> on = new ArrayList<>();
            for (Map.Entry<String, String> e : enabled.entrySet()) {
                if ("1".equals(e.getValue())) on.add(shortPkg(e.getKey()));
            }
            List<String> problems = new ArrayList<>();
            String[][] expect = {
                    {"com.kingtaooooo.m500.battfilter", "system"},
                    {"com.kingtaooooo.m500drekill", "com.android.settings"},
                    {"com.kingtaooooo.m500lmem", "com.android.launcher3"},
                    {"com.kingtaooooo.m500.nowakeonplug", "system"}
            };
            for (String[] e : expect) {
                if (!"1".equals(enabled.get(e[0]))) {
                    problems.add(shortPkg(e[0]) + " 未启用");
                } else {
                    List<String> s = scopes.get(e[0]);
                    if (s == null || !s.contains(e[1])) problems.add(shortPkg(e[0]) + " 作用域不对");
                }
            }
            if (problems.isEmpty()) {
                out.add(new Item("Xposed 模块配置", OK, "已启用 " + on.size() + " 个：" + join(on.toArray(new String[0]))));
            } else {
                out.add(new Item("Xposed 模块配置", FAIL, join(problems.toArray(new String[0]))));
            }
        }

        /* 7. 残留模块（库里有路径、文件已没有 => 钩子可能还在跑着的老进程里） */
        if (dbErr == null) {
            if (deadPaths.isEmpty()) {
                out.add(new Item("残留模块检查", OK, "没有已卸载但仍登记的模块"));
            } else {
                List<String> names = new ArrayList<>();
                for (String p : deadPaths) names.add(shortPkg(p));
                out.add(new Item("残留模块检查", WARN,
                        "这些模块的 APK 已不存在但仍登记：" + join(names.toArray(new String[0]))
                                + "。如果对应进程还在跑，钩子仍生效，需重启该进程（系统界面/系统框架）后才彻底消失。"));
            }
        }

        /* 8. 自制 App：按包名前缀现扫已安装列表（v2.3 去掉写死的 7 个包名） */
        String pkgList = su("pm list packages").toLowerCase();
        List<String> mine = new ArrayList<>();
        for (String line : pkgList.split("\n")) {
            String t = line.trim();
            if (!t.startsWith("package:com.kingtaooooo.")) continue;
            String p = t.substring("package:".length());
            if (p.equals("com.kingtaooooo.m500.selfcheck")) continue;   // 自检自己不参与统计
            mine.add(p.substring("com.kingtaooooo.".length()));
        }
        if (mine.isEmpty()) {
            out.add(new Item("自制 App", WARN, "没扫到任何自制 App（包名前缀 com.kingtaooooo.）"));
        } else {
            out.add(new Item("自制 App", OK,
                    "现扫到 " + mine.size() + " 个自制 App：" + join(mine.toArray(new String[0]))));
        }

        /* 9. 后台限制有没有误伤白名单（v2.0 新增） */
        String white = su("grep '^WHITELIST=' " + PK_CONF + " 2>/dev/null | cut -d'\"' -f2").trim();
        if (white.isEmpty()) {
            out.add(new Item("后台限制白名单", WARN, "读不到 " + PK_CONF + " 的白名单，无法核对误伤"));
        } else {
            String ops = su("for p in " + white + "; do "
                    + "echo \"$p|$(cmd appops get $p RUN_ANY_IN_BACKGROUND 2>/dev/null | head -1)\"; done");
            List<String> hurt = new ArrayList<>();
            int checked = 0;
            for (String line : ops.split("\n")) {
                int bar = line.indexOf('|');
                if (bar <= 0) continue;
                String pkg = line.substring(0, bar).trim();
                String op = line.substring(bar + 1).trim();
                checked++;
                if (op.contains("ignore")) hurt.add(pkg);
            }
            if (hurt.isEmpty()) {
                out.add(new Item("后台限制白名单", OK,
                        "白名单 " + checked + " 个应用都没有被限制后台（音乐/视频不会被误伤）"));
            } else {
                out.add(new Item("后台限制白名单", FAIL,
                        "这些白名单应用被设成 ignore，熄屏会断后台：" + join(hurt.toArray(new String[0]))
                                + "。恢复命令 cmd appops set <包名> RUN_ANY_IN_BACKGROUND allow"));
            }
        }

        /* 10. 模块目录备份残留（v2.0 新增：版本混乱的根源） */
        String junk = su("find /data/adb/modules -maxdepth 2 \\( -name '*.orig' -o -name '*bak*' -o -name '*~' \\) 2>/dev/null | grep -v '/module.prop.orig$' | head -20").trim();
        if (junk.isEmpty()) {
            out.add(new Item("模块目录整洁", OK, "没有 *.orig / *bak 之类残留文件"));
        } else {
            out.add(new Item("模块目录整洁", WARN,
                    "有备份残留：" + one(junk) + "。留着会让人误判哪个才是正在用的版本。"));
        }

        /* 11. 充电物理判据 */
        String prop = su("getprop sys.m500.chg_online").trim();
        String tcpm = su("cat /sys/class/power_supply/tcpm-source-psy-7-0022/online 2>/dev/null").trim();
        String chg = su("cat /sys/class/power_supply/mp2731-charger/online 2>/dev/null").trim();
        boolean critOk = !prop.isEmpty() && (!tcpm.isEmpty() || !chg.isEmpty());
        out.add(new Item("充电物理判据", critOk ? OK : FAIL,
                "属性 sys.m500.chg_online=" + (prop.isEmpty() ? "空" : prop)
                        + "，Type-C online=" + (tcpm.isEmpty() ? "-" : tcpm)
                        + "，充电IC online=" + (chg.isEmpty() ? "-" : chg)
                        + (critOk ? "" : "（判据断了，插拔防抖会退回原生行为）")));

        /* 12. 系统与界面电池状态一致性 */
        String bat = su("dumpsys battery");
        boolean sysPlugged = bat.contains("AC powered: true") || bat.contains("USB powered: true")
                || bat.contains("Wireless powered: true") || bat.contains("Dock powered: true");
        String status = "";
        for (String line : bat.split("\n")) {
            line = line.trim();
            if (line.startsWith("status:")) status = line.substring(7).trim();
        }
        String ui = su("dumpsys activity service com.android.systemui/.SystemUIService 2>/dev/null | grep -m1 mPluggedIn=").trim();
        String uiCharging = su("dumpsys activity service com.android.systemui/.SystemUIService 2>/dev/null | grep -m1 mCharging=").trim();
        boolean uiPlugged = ui.contains("mPluggedIn=true");
        boolean uiChargingOn = uiCharging.contains("mCharging=true");
        if (ui.isEmpty()) {
            out.add(new Item("系统/界面电池状态", WARN, "读不到系统界面的电池状态（系统界面可能在重启）"));
        } else if (sysPlugged != uiPlugged) {
            out.add(new Item("系统/界面电池状态", FAIL,
                    "不一致：系统 plugged=" + (sysPlugged ? "已插" : "未插") + "，界面 plugged=" + (uiPlugged ? "已插" : "未插")
                            + "。界面状态卡住了，重启系统界面即可（多半是已卸载模块的钩子还留在内存里）。"));
        } else if (!sysPlugged && uiChargingOn) {
            out.add(new Item("系统/界面电池状态", FAIL,
                    "系统说未插电，界面还显示充电中。重启系统界面即可清除残留钩子。"));
        } else {
            out.add(new Item("系统/界面电池状态", OK,
                    "两侧一致：plugged=" + (sysPlugged ? "已插" : "未插") + "，status=" + status
                            + "，界面 charging=" + (uiChargingOn ? "是" : "否")));
        }

        /* 13. 移动数据开关一致性（熄屏断网恢复不全的典型病灶） */
        String mdGlobal = su("settings get global mobile_data").trim();
        String mdList = su("settings list global 2>/dev/null | grep -E '^mobile_data[0-9]+='").trim();
        List<String> mdOff = new ArrayList<>();
        int mdN = 0;
        for (String line : mdList.split("\n")) {
            line = line.trim();
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            mdN++;
            if ("0".equals(line.substring(eq + 1).trim())) mdOff.add(line.substring(0, eq));
        }
        boolean mdOn = mdGlobal.isEmpty() || "1".equals(mdGlobal);
        if (mdN == 0) {
            out.add(new Item("移动数据开关", WARN,
                    "没有每卡独立的 mobile_data<N> 键，只看到全局 mobile_data=" + (mdGlobal.isEmpty() ? "空" : mdGlobal)));
        } else if (mdOn && !mdOff.isEmpty()) {
            out.add(new Item("移动数据开关", FAIL,
                    "全局 mobile_data=" + (mdGlobal.isEmpty() ? "空(默认开)" : mdGlobal) + "，但卡内 "
                            + join(mdOff.toArray(new String[0])) + "=0，实际数据是断的。"
                            + "典型原因是熄屏断网恢复只写回全局键，卡内键留在 0；"
                            + "先执行 settings put global <键> 1 恢复，再把熄屏断网模块更新到 v4.0"));
        } else if (!mdOn && mdOff.size() < mdN) {
            out.add(new Item("移动数据开关", WARN,
                    "全局 mobile_data=0，但卡内还有 " + (mdN - mdOff.size()) + " 个键是 1，开关不一致"));
        } else {
            out.add(new Item("移动数据开关", OK,
                    "全局与每卡一致：mobile_data=" + (mdGlobal.isEmpty() ? "空(默认开)" : mdGlobal)
                            + "，" + mdN + " 个卡内键都跟随"));
        }

        /* 14. Doze */
        String di = su("dumpsys deviceidle 2>/dev/null | grep -m1 'mDeepEnabled'").trim();
        String ds = su("dumpsys deviceidle 2>/dev/null | grep -m1 'mState='").trim();
        boolean dozeOn = di.contains("mDeepEnabled=true") && di.contains("mLightEnabled=true");
        out.add(new Item("待机 Doze", dozeOn ? OK : WARN,
                di.isEmpty() ? "读不到 deviceidle 状态"
                        : di + (ds.isEmpty() ? "" : "，" + ds) + (dozeOn ? "" : "（Doze 被关掉了，待机会明显变差）")));

        /* 15. 电池时间线（v2.0：不只看有没有内容，还看有多旧） */
        String mt = su("stat -c %Y \"" + TIMELINE + "\" 2>/dev/null").trim();
        String last = su("tail -1 \"" + TIMELINE + "\" 2>/dev/null").trim();
        if (mt.isEmpty()) {
            out.add(new Item("电池事件时间线", WARN, "还没生成，模块 m500_battlog 未生效"));
        } else {
            long ageH = -1;
            try {
                long age = System.currentTimeMillis() / 1000 - Long.parseLong(mt);
                ageH = age / 3600;
            } catch (NumberFormatException ignored) {
            }
            String tail = last.isEmpty() ? "-" : last;
            if (ageH < 0) {
                out.add(new Item("电池事件时间线", OK, "最近一条：" + tail));
            } else if (ageH >= TIMELINE_STALE_HOURS) {
                out.add(new Item("电池事件时间线", WARN,
                        "已经 " + ageH + " 小时没有新记录（超过 " + TIMELINE_STALE_HOURS + " 小时），可能停写了。最近一条：" + tail));
            } else {
                out.add(new Item("电池事件时间线", OK, ageH + " 小时前有新记录：" + tail));
            }
        }

        /* 16. 音频设置一致性（v2.9，只读：驱动节点 ↔ 系统属性 ↔ 调音台记录） */
        final String SND = "/sys/devices/platform/sa_sound_setting/";
        final String SND_CONF = "/data/misc/m500sound/last.conf";
        String raw = su("echo G=$(cat " + SND + "gain 2>/dev/null);"
                + "echo F=$(cat " + SND + "digital_filter 2>/dev/null);"
                + "echo H=$(cat " + SND + "high_power_mode 2>/dev/null);"
                + "echo R=$(cat " + SND + "dre_mode 2>/dev/null);"
                + "echo O=$(cat " + SND + "bal_po_lo_switch 2>/dev/null);"
                + "echo L=$(cat " + SND + "lo_gain 2>/dev/null);"
                + "echo T=$(cat " + SND + "timbre 2>/dev/null);"
                + "echo PH=$(getprop vendor.audio.hiby.high_power);"
                + "echo PR=$(getprop vendor.audio.hiby.dre_mode);"
                + "echo PF=$(getprop vendor.audio.hiby.hw.digital_filter);"
                + "echo SR=$(getprop debug.m500.sr);"
                + "echo SM=$(getprop debug.m500.srmode);"
                + "echo ST=$(getprop debug.m500.srthread);"
                + "echo FG=$(dumpsys activity activities 2>/dev/null | grep -m1 topResumedActivity | tr -d ' ');"
                + "echo PL=$(dumpsys media_session 2>/dev/null | grep -c state=PLAYING);"
                + "echo CF=$(cat " + SND_CONF + " 2>/dev/null | tr '\\n' ';')");
        java.util.HashMap<String, String> kv = new java.util.HashMap<String, String>();
        for (String line : raw.split("\n")) {
            line = line.trim();
            int eq = line.indexOf('=');
            if (eq > 0) kv.put(line.substring(0, eq), line.substring(eq + 1).trim());
        }
        java.util.HashMap<String, String> conf = new java.util.HashMap<String, String>();
        for (String kvp : nz(kv.get("CF")).split(";")) {
            int eq = kvp.indexOf('=');
            if (eq > 0) conf.put(kvp.substring(0, eq).trim(), kvp.substring(eq + 1).trim());
        }

        final String nGain = nz(kv.get("G")), nFil = nz(kv.get("F")), nHp = nz(kv.get("H"));
        final String nDre = nz(kv.get("R")), nOut = nz(kv.get("O")), nLo = nz(kv.get("L")), nTim = nz(kv.get("T"));
        final String pFil = nz(kv.get("PF")), pHp = nz(kv.get("PH")), pDre = nz(kv.get("PR"));
        final String sr = nz(kv.get("SR")), srmode = nz(kv.get("SM")), srthread = nz(kv.get("ST"));
        final String fg = nz(kv.get("FG")), pl = nz(kv.get("PL"));
        boolean playing = !pl.isEmpty() && !"0".equals(pl);

        if (nGain.isEmpty() && nFil.isEmpty() && nHp.isEmpty()) {
            out.add(new Item("音频设置一致性", WARN,
                    "读不到 " + SND + " 的节点（su 未授权或节点改名），这一项没法对账"));
        } else {
            StringBuilder bad = new StringBuilder();
            if (!pFil.isEmpty() && !pFil.equals(nFil)) {
                bad.append("滤波器：属性 ").append(pFil).append(" / 节点 ").append(nFil).append('\n');
            }
            if (!pHp.isEmpty() && !pHp.equals(nHp)) {
                bad.append("功率：属性 ").append(pHp).append(" / 节点 ").append(nHp).append('\n');
            }
            if (!pDre.isEmpty() && !pDre.equals(nDre)) {
                bad.append("DRE：属性 ").append(pDre).append(" / 节点 ").append(nDre).append('\n');
            }
            int confDiff = 0;
            confDiff += cmp(conf.get("filter"), nFil);
            confDiff += cmp(conf.get("high_power"), nHp);
            confDiff += cmp(conf.get("dre"), nDre);
            confDiff += cmp(conf.get("gain"), nGain);
            confDiff += cmp(conf.get("timbre"), nTim);
            confDiff += cmp(conf.get("lo_gain"), nLo);
            if (conf.isEmpty()) {
                bad.append("调音台还没有保存过设置（").append(SND_CONF).append(" 不存在）\n");
            } else if (confDiff > 0) {
                bad.append("调音台记录与现场不同 ").append(confDiff).append(" 项（可能刚在系统音频设置页手动改过）\n");
            }
            if ("bal_po".equals(nOut) && !nLo.isEmpty() && !"high".equals(nLo)) {
                bad.append("线路口增益已设为 ").append(nLo).append("，当前是平衡耳机口，不生效\n");
            }
            if ("mixer".equals(srmode) && fg.contains("com.hiby.music") && playing) {
                bad.append("海贝在前台播放，当前走 ").append(sr.isEmpty() ? "混音" : sr)
                        .append(" 混音（srmode=mixer），非直通\n");
            }
            if (bad.length() == 0) {
                out.add(new Item("音频设置一致性", OK,
                        "节点、系统属性、调音台记录三方一致（7 节点 / 3 属性）；播放 " + (playing ? "中" : "停")
                                + (sr.isEmpty() ? "" : "，" + sr + "/" + (srmode.isEmpty() ? "-" : srmode))));
            } else {
                out.add(new Item("音频设置一致性", WARN, bad.toString().trim()));
            }
        }

        return out;
    }

    /** 只读对账用：两边都有值且不同才算不一致（conf 缺键不算故障） */
    private static int cmp(String confVal, String nodeVal) {
        if (confVal == null || confVal.isEmpty() || nodeVal == null || nodeVal.isEmpty()) return 0;
        return confVal.equals(nodeVal) ? 0 : 1;
    }

    /* ------------------------------------------------------------------ */

    /**
     * su 的候选路径：不同 ROM 上 Magisk 的 su 挂载点不一样，这台机器是 /product/bin/su，
     * 而 App 的 PATH 里通常没有它，所以按顺序逐个试，直到有一个不返回"Permission denied"。
     */
    private static final String[] SU_BINS = {
            "/debug_ramdisk/su", "/product/bin/su", "/system/bin/su", "/system/xbin/su", "su"
    };

    /** 以 root 执行一条命令，返回合并后的输出（只读命令） */
    public static String su(String cmd) {
        return su(cmd, 5000);
    }

    /**
     * v2.10：给慢命令单独放宽看门狗。
     * 整盘契约检查要在设备上 fork 上百个进程，实测 3.3 秒（负载低时）；刚开机或负载高时会顶到
     * 5 秒被 exec 的看门狗踢掉，输出变成空，界面就变成"没有任何模块带 selftest.conf"这种假红。
     */
    public static String su(String cmd, int timeoutMs) {
        String last = "";
        for (String bin : SU_BINS) {
            String out = exec(new String[]{bin, "-c", cmd}, timeoutMs);
            if (out == null) continue;          // 这个路径不存在，换下一个
            last = out;
            if ("Permission denied".equals(out.trim())) continue;
            return out;
        }
        return last;
    }

    /** 执行一条命令；进程起不来（二进制不存在）时返回 null */
    private static String exec(String[] argv) {
        return exec(argv, 5000);
    }

    /** 带超时的执行；超时由看门狗 destroy 进程 */
    private static String exec(String[] argv, final int timeoutMs) {
        StringBuilder sb = new StringBuilder();
        Process p = null;
        try {
            p = new ProcessBuilder(argv).redirectErrorStream(true).start();
            // 看门狗：未授权时 su 会挂着等弹窗，读到 EOF 之前必须有人把进程踢掉，
            // 否则整轮自检会永远停在"正在检查..."
            final Process fp = p;
            Thread wd = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Thread.sleep(timeoutMs);
                    } catch (Throwable ignored) {
                    }
                    try {
                        fp.destroy();
                    } catch (Throwable ignored) {
                    }
                }
            });
            wd.setDaemon(true);
            wd.start();
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
            br.close();
            p.waitFor();
            return sb.toString();
        } catch (Throwable t) {
            return null;
        } finally {
            if (p != null) {
                try {
                    p.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    static String one(String s) {
        if (s == null) return "";
        s = s.replace('\n', ' ').trim();
        return s.length() > 160 ? s.substring(0, 160) + "…" : s;
    }

    /** 空值统一成空串，省掉满地 null 判断 */
    static String nz(String s) {
        return s == null ? "" : s.trim();
    }

    static String join(String[] a) {
        return join(a, "、");
    }

    static String join(String[] a, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < a.length; i++) {
            if (i > 0) sb.append(sep);
            sb.append(a[i]);
        }
        return sb.toString();
    }

    static String shortPkg(String pkg) {
        if (pkg == null) return "";
        if (pkg.startsWith("com.kingtaooooo.")) return pkg.substring("com.kingtaooooo.".length());
        return pkg;
    }

    /** 节点路径太长，只留最后两段便于界面阅读 */
    static String shortNode(String path) {
        if (path == null) return "";
        int i = path.lastIndexOf('/', path.length() - 2);
        if (i <= 0) return path;
        String two = path.substring(i + 1);
        return two.length() > 40 ? one(two) : two;
    }

    /** 给通知/导出用的一句话结论 */
    public static String summary(List<Item> items) {
        int ok = 0, warn = 0, fail = 0;
        for (Item i : items) {
            if (i.level == OK) ok++;
            else if (i.level == WARN) warn++;
            else fail++;
        }
        return "通过 " + ok + " 项，注意 " + warn + " 项，异常 " + fail + " 项";
    }
}
