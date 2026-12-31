package com.kingtaooooo.m500.battfilter;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;

/**
 * M500 电池状态防抖 v3.1
 * 作用域：系统框架（system_server 里的 com.android.server.BatteryService）
 *
 * 要解决的问题：这台机器的充电 IC 在低电流 / 接近满电时会短暂丢掉 online，
 * framework 因此把"还在充电"判成"拔掉了"，随后又判回"插上了"：
 *   - 每次都会发 ACTION_POWER_CONNECTED，系统界面的充电动画、充电界面被反复重播；
 *   - PowerManagerService 也把这次假插拔当成真插入，息屏被点亮。
 * 过去的做法是在系统界面里 hook 掉重播、再写一个 Magisk 脚本重启系统界面让模块注入，
 * 代价是开机黑屏一次、开机后近一分钟才生效。本模块改成在电池状态的源头上判真假。
 *
 * 判据（两层，任一层足够就下结论）：
 *   1) 充电 IC 的 online 节点（直读 sysfs；system_server 受 SELinux 限制读不到时，
 *      退回 Magisk 模块事件驱动导出的 sys.m500.chg_online，它带 50ms~3s 递增重读）；
 *   2) 电池自己的充放电状态：真拔线后状态会立刻变 DISCHARGING，假断电时仍是 CHARGING/FULL。
 * 策略：
 *   - HAL 报"没插"、但物理在线且电池仍在充电/满电 = 假断电 → 保持上一次的插电类型，
 *     不发 POWER_DISCONNECTED，也就不存在后面那次"又插上了"的重播；
 *   - HAL 报"插着"、但物理已离线且电池在放电 = 假插入 → 归零，不触发充电动画；
 *   - 真拔线（状态变 DISCHARGING）立刻放行，不会把图标卡在"充电中"；
 *   - v1.7：物理离线时插电标记与充电状态一律清零，不再有"电流在流就先保持旧 plugged"
 *     的保活分支（本机 HAL 电流恒 0，那条分支只会把旧值永久留住，界面一直显示充电中）；
 *     并在 sendBatteryChangedIntentLocked 里加了最后一道闸，物理离线时投出去的广播里
 *     不会带 mPlugType 与 CHARGING；
 *   - 真插入（物理在线、状态 CHARGING）立刻放行；
 *   - 满电停充（电量 100%、电流≈0，但 HAL 还报 USB 在线/CHARGING）= 统一改写成 FULL：
 *     界面显示"已充满"，不再每 1~2 秒在"充电中→未充电"之间翻，充电界面也就不再反复弹；
 *   - v2.4：满电保活不再依赖电量计的瞬时状态。电量 100%、电流≈0、充电 IC 仍在线时，
 *     即使 cw2015 这一秒报 Discharging 也继续钉住 plugged 与 status。上一版要求"电池正在充"
 *     才保活，满电停充那一刻 cw 会短暂报 Discharging，于是放行 HAL 的 plugged=0，下一秒又
 *     报回 2，PowerUI 把这一轮当成一次真插入，满电后每 55 秒重弹一次初音充电动画；
 *   - v2.5：保活的"插着"判据试过改看 VBUS 电压，但 tcpm 节点的 SELinux 标签是普通 sysfs，
 *     system_server 读不到（实测恒 -1），只能退回充电 IC 的 online；
 *   - v2.6：改成给插电标记本身去抖，不再靠越来越多的旁证判真假。满电插着时充电驱动会周期性
 *     把 usb 这个 power_supply 注销再注册，HAL 跟着把 plugged 报 0 约 1 秒又报回 1，
 *     PowerUI 拿这一轮当真插入 → 每 55~60 秒弹一次初音充电动画（内核侧高频采样全程无抖动，
 *     抖的是 HAL 上报）。现在 plugged 掉 0 先按住 2.5 秒，中途回来就整段吞掉，界面无闪动；
 *     真拔线持续为 0，2.5 秒后照常认账，不会重演"拔了还显示充电"；
 *   - v2.7：找出 v2.6 仍漏弹的原因——"假插电"分支（HAL 说插着但物理判据说没插、电池在放电、
 *     没有充电电流）在满电停充时全部成立，这不是假插电而是正常停充，2 秒后它把插电标记清掉，
 *     next 一次 HAL 报回就变成一次"真插入"，动画照样弹。所以满电归一不再伪造插电标记、
 *     只改电池状态，且只在"去抖后仍认定插着"时生效；物理判据一次读失败也不再永久改信属性，
 *     每 30 秒重试 sysfs；
 *   - v2.8：靠 m500_chgstate 把适配器 VBUS 电压导出成 sys.m500.vbus（system_server 读不到
 *     tcpm 的 sysfs），按住逻辑改由它定性：VBUS 还在说明充电器没拔，按住的窗口给到 30 秒
 *     （满电停充时 HAL 报 0 能持续十几秒）；VBUS 已经没了就是真拔线，立刻认账。
 *     属性都读不到时退回 2.5 秒兜底窗口，不冒险。
 *   - v3.0：满电停充时 HAL 报"没插"能持续 30 秒以上（实测 12:04:13 起、12:04:59 仍在报），
 *     v2.8 的 30 秒按住上限一到就放行，系统把它当成刚插上、动画再弹一次。现在按住上限提到
 *     15 分钟（正常拔线 tcpm 电压百毫秒内掉 0，下一次 update 立刻放行，不影响拔线灵敏度），
 *     并新增"满电插着就钉死"：电量 100%、电流≈0、VBUS 在时，无论 HAL 这一帧报什么都不变量。
 *   - v3.1：钉死条件去掉"电流≈0"。实测满电后充电 IC 在停充与补电之间循环，补电那一段
 *     HAL 报 CHARGING、电流超过 100mA，v3.0 的条件整段放行，status 每轮在 5 与 2 之间
 *     翻约 40 秒，初音充电动画跟着重播（18:28:48~18:29:28 一次 41 秒，vbus 全程为 1）。
 *     电量 100% 时"充电中"没有信息价值，只要充电器还在就一律按已充满处理。
 *   - 判据全都读不到 = 完全交回原生逻辑，不冒险。
 * 另外把"语义字段完全没变"的电池广播合并掉：HAL 电流档位每 1~2 秒抖一次，
 * 原生会为此反复发 ACTION_BATTERY_CHANGED，是系统界面反复回到电池回调的源头。
 *
 * 运行时开关（system 属性，改完 10 秒内自动生效）：
 *   persist.m500.battfilter = "总开关,去重开关"，例如 "1,1"、"0,1"
 *   拆开写也认：persist.m500.battfilter.enabled / persist.m500.battfilter.dedupe
 *   su -c "setprop persist.m500.battfilter 0,1"
 * 说明：v1.3 把开关放在 /data/local/tmp/m500battfilter.cfg，system_server 是
 * system_server 域、读不了 shell_data_file，每次 10 秒重读都刷一条 avc denial，
 * 开关实际一直无效（功能走默认开）。v1.4 起改读 system_prop 属性，零文件访问。
 *
 * 作者：KingTaooooo
 */
public class BattFilter implements IXposedHookLoadPackage {

    private static final String TAG = "[M500Batt] ";
    private static final int PLUG_NONE = 0;
    private static final int PLUG_USB = 2;
    private static final int STATUS_CHARGING = 2;
    private static final int STATUS_FULL = 5;
    private static final int STATUS_DISCHARGING = 3;
    private static final int STATUS_NOT_CHARGING = 4;
    /** 满电停充判定：电量 100% 且 |电流| 小于这个值（微安）就认为没在充 */
    private static final int FULL_IDLE_UA = 100000;
    /**
     * "确实在充电"的电流门槛（微安，100 mA）。只有正向电流大于它，才认为 HALL 报的
     * 充电状态可信、可以压过"物理离线"这条判据。
     * 注意本机 HAL 的 batteryCurrentMicroamps 恒为 0，这个门槛实际上只会挡住
     * 那些真的在灌电流的时刻，不会让 plugged 卡住。
     */
    private static final int CHARGE_MIN_UA = 100000;
    /** 判"假插电"要连续成立的时长（毫秒）：给电池状态 1 秒左右的滞后留余量 */
    private static final long FAKE_ON_CONFIRM_MS = 2000L;
    /** 判"假断电"要连续成立的时长（毫秒） */
    private static final long FAKE_OFF_CONFIRM_MS = 1000L;
    /**
     * "插电标记掉 0"要连续成立的时长（毫秒）：这台机器的充电驱动会周期性把 usb 这个
     * power_supply 注销再注册，HAL 因此把 plugged 报成 0 约 1 秒，随后又报回 1。
     * 真拔线时 HAL 报 0 会一直持续，所以掉 0 先按住，超过这个窗口还没回来才认账。
     */
    private static final long PULL_OFF_CONFIRM_MS = 2500L;
    /**
     * 适配器 VBUS 供电状态（由 m500_chgstate 模块从 tcpm 的 voltage_now 导出）：
     * 1 = 5V 还在（充电器插着），0 = 已拔，读不到为空。
     * 满电停充时充电 IC 会关断、HAL 的 plugged 掉 0 长达十几秒，但适配器的 5V 一直在；
     * 真拔线 VBUS 立刻掉 0。这是唯一能把这二者分开的信号。
     */
    private static final String PROP_VBUS = "sys.m500.vbus";
    /** VBUS 电压节点（微伏）：插着约 5V，拔掉是 0；门槛取 4V */
    private static final String[] VBUS_PATHS = {
            "/sys/class/power_supply/tcpm-source-psy-7-0022/voltage_now",
            "/sys/class/power_supply/usb/voltage_now"
    };
    private static final long VBUS_MIN_UV = 4000000L;
    /** VBUS 还在时允许按住 plugged 的时长（毫秒）：充电器没拔就不该显示"没在充电"。
     *  v3.0：满电停充时充电 IC 关断会让 HAL 报"没插"延续到 30 秒以上（实测 12:04:13 开始、
     *  到 12:04:59 仍在报），30 秒上限一到就放行，系统把它当成刚插上、初音动画弹一次。
     *  这里提到 15 分钟当安全上限：正常拔线时 tcpm 电压在一两百毫秒内就掉 0，
     *  下一次 update 立刻读到 0 放行，不会把"拔了还显示充电"重新引回来。 */
    private static final long VBUS_HOLD_MS = 900000L;
    private static volatile boolean lastPlugUsb = false;
    private static volatile long plugOffStart = 0L;
    private static volatile long fakeOnStart = 0L;
    private static long nStatus = 0L;
    private static volatile long fakeOffStart = 0L;

    private static final String PROP_ONLINE = "sys.m500.chg_online";
    private static final String[] ONLINE_PATHS = {
            "/sys/class/power_supply/mp2731-charger/online",
            "/sys/class/power_supply/usb/online"
    };
    private static final String PROP_CFG = "persist.m500.battfilter";
    /** 电池自己的充放电状态节点（cw2015 电量计） */
    private static final String CW_STATUS = "/sys/class/power_supply/cw2015/status";
    /** 由 m500_chgstate 模块导出的电池充放电状态（1=在充 0=没在充） */
    private static final String PROP_BATT_CHG = "sys.m500.batt_charging";
    private static volatile int lastBattChg = -1;
    private static volatile long lastBattChgAt = 0L;
    private static final String PROP_ENABLED = "persist.m500.battfilter.enabled";
    private static final String PROP_DEDUPE = "persist.m500.battfilter.dedupe";

    /** 0=未探测 1=sysfs 可读 -1=sysfs 不可读 */
    private static volatile int sysfsState = 0;
    /** v2.7：sysfs 判据偶发读失败不再永久放弃，每 30 秒重试一次 */
    private static volatile long lastSysfsRetryAt = 0L;
    /** 归一化后对外的插电类型 */
    private static volatile int lastPlug = 0;
    private static volatile int lastOnline = -1;
    private static volatile long lastOnlineAt = 0L;

    private static volatile boolean enabled = true;
    private static volatile boolean dedupe = true;
    private static volatile long cfgAt = 0L;

    private static volatile String lastSig = null;
    private static long nFakeOff = 0, nFakeOn = 0, nDedupe = 0, nCalls = 0, nUpd = 0, nFull = 0, nHold = 0;
    private static long lastStatAt = 0L;

    private static final Map<String, Field> FIELDS = new HashMap<String, Field>();

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) throws Throwable {
        if (!"android".equals(lp.packageName)) {
            return;
        }
        try {
            Class<?> bs = Class.forName("com.android.server.BatteryService", false, lp.classLoader);
            XposedBridge.log(TAG + "v3.1 hooked: " + bs.getName() + "（配置走 persist.m500.battfilter）");
            probeSysfs();

            Class<?> hiClass = Class.forName("android.hardware.health.HealthInfo", false, lp.classLoader);
            java.lang.reflect.Method plugTypeMethod = bs.getDeclaredMethod("plugType", hiClass);
            plugTypeMethod.setAccessible(true);
            XposedBridge.hookMethod(plugTypeMethod, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        onPlugType(param);
                    } catch (Throwable ignored) {
                        // framework 绝不能因为这里出问题
                    }
                }
            });
            XposedBridge.log(TAG + "plugType 钩子已装: " + plugTypeMethod);

            java.lang.reflect.Method updateMethod = bs.getDeclaredMethod("update", hiClass);
            updateMethod.setAccessible(true);
            XposedBridge.hookMethod(updateMethod, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        onUpdate(param);
                    } catch (Throwable ignored) {
                    }
                }
            });
            XposedBridge.log(TAG + "update 钩子已装: " + updateMethod);

            XposedBridge.hookAllMethods(bs, "sendBatteryChangedIntentLocked", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        onSendChanged(param);
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "init failed: " + t);
        }
    }

    /* ---------------- 入口归一化：直接改写 HAL 上报的供电标记 ---------------- */

    private static void onUpdate(XC_MethodHook.MethodHookParam param) {
        loadCfgIfNeeded();
        nUpd++;
        if (!enabled) {
            return;
        }
        Object hi = (param.args != null && param.args.length > 0) ? param.args[0] : null;
        if (hi == null) {
            return;
        }
        int on = readOnline();
        int batt = readBatteryCharging();
        int status = getInt(hi, "batteryStatus");
        // v2.0：电池状态读不到时，用 HAL 自己报的充电电流兜底。
        // 实测充电时 HAL 报 +350mA 左右（350000uA），放电/未插时报 0；
        // 电流是"电真的在往电池里灌"的直接证据，比任何 online 节点都硬。
        if (batt < 0 && getInt(hi, "batteryCurrentMicroamps") >= CHARGE_MIN_UA) {
            batt = 1;
        }
        boolean chargingNow = (status == STATUS_CHARGING || status == STATUS_FULL);
        boolean ac = getBool(hi, "chargerAcOnline");
        boolean usb = getBool(hi, "chargerUsbOnline");
        boolean wl = getBool(hi, "chargerWirelessOnline");
        boolean dock = getBool(hi, "chargerDockOnline");
        boolean anyOnline = ac || usb || wl || dock;

        if (nUpd <= 2) {
            XposedBridge.log(TAG + "update 调用 #" + nUpd + "：物理=" + on + "（prop=" + getProp(PROP_ONLINE)
                    + "）电池=" + batt + " status=" + status + " ac=" + ac + " usb=" + usb
                    + " 计数 假断电/假插入/合并=" + nFakeOff + "/" + nFakeOn + "/" + nDedupe);
        }

        // ---- v2.1：一律"先看证据、再过时间"才动手 ----
        // 本机三条信号各有 1~2 秒的滞后：HAL 的 plugged 最灵敏；充电 IC(online) 往往晚一步；
        // cw2015 的 Charging/Discharging 晚约 1 秒。上一版把 cw 当权威，
        // 结果插上瞬间"HAL 已报插着、cw 还没翻"被当成假插电压掉（充电动画不弹），
        // 拔线瞬间又反过来把插电标记补回来（拔了还显示充电）。
        // 现在只在证据确凿并且持续成立时才改：假插电要连续 2 秒三个真信号全否，假断电要有真实充电电流持续 1 秒。
        int cur = getInt(hi, "batteryCurrentMicroamps");
        boolean physOn = (on == 1);
        boolean battChg = (batt == 1);
        boolean battOff = (batt == 0);
        boolean curChg = cur >= CHARGE_MIN_UA;
        long now = System.currentTimeMillis();

        // ---- v3.0：满电插着就钉死 ----
        // 电量 100%、VBUS 还在，就是"插着、已经充满"，不管 HAL 这一帧报 inserted 还是 not。
        // 满电停充时充电 IC 会长时间关断，HAL 的 plugged 与 status 会反复跳；只要 VBUS 在就统一压成
        // "充满 + 插着"，界面与充电动画就完全没有变化可播。真拔线后 VBUS 掉 0，这里立刻失效。
        // v3.1：去掉"电流≈0"这半条。实测满电后充电 IC 在"停充"与"补电"之间来回，补电那一段
        // HAL 报 CHARGING 且电流超过 100mA，原条件因此整段放行，status 在 5 与 2 之间每轮翻
        // 40 秒上下，ROM 的初音充电动画跟着重播。电量已经 100% 时"充电中"没有信息价值，
        // 只要充电器还在（VBUS=1）就一律按"已充满"处理；拔线 VBUS 掉 0 后立刻恢复原逻辑。
        if (readVbus() == 1 && getInt(hi, "batteryLevel") >= 100) {
            boolean needFix = !getBool(hi, "chargerUsbOnline") || status != STATUS_FULL;
            setBool(hi, "chargerUsbOnline", true);
            setInt(hi, "batteryStatus", STATUS_FULL);
            lastPlugUsb = true;
            plugOffStart = 0L;
            if (needFix) {
                nFull++;
                logDetail("满电插着钉住（原 status=" + status + "）", hi, 1, on, STATUS_FULL, nFull);
            }
            return;
        }

        // ---- v2.6：插电标记掉 0 去抖 ----
        // 满电插着充电器时，这台机器的充电驱动会周期性把名为 usb 的 power_supply 注销再注册，
        // HAL 就跟着把 plugged 报成 0（同一时刻 mp2731-charger/online 与 cw2015/status 全程不变，
        // 高频采样证实内核侧无抖动），一两秒后又报回 1，PowerUI 把这一轮当成真插入，
        // 于是每 55~60 秒重弹一次初音充电动画。真拔线时 HAL 报 0 会一直持续下去。
        // 所以掉 0 先按住，连续够 PULL_OFF_CONFIRM_MS 仍为 0 才认账；中途报回 1 就整段吞掉，
        // 界面看不到任何闪动，拔线最多晚 PULL_OFF_CONFIRM_MS 显示"没在充电"。
        boolean usbOn = getBool(hi, "chargerUsbOnline");
        if (usbOn) {
            lastPlugUsb = true;
            plugOffStart = 0L;
        } else if (lastPlugUsb) {
            if (plugOffStart == 0L) {
                plugOffStart = now;
            }
            int vbus = readVbus();
            // v2.8：VBUS 还在 = 充电器没拔，按住的时间给足（满电停充时 HAL 会报 0 十几秒）；
            // VBUS 已经没了 = 真拔线，立刻认账，界面不必等；都读不到才用 2.5 秒兜底窗口。
            long holdMs = (vbus == 1) ? VBUS_HOLD_MS : PULL_OFF_CONFIRM_MS;
            if (vbus != 0 && now - plugOffStart < holdMs) {
                setBool(hi, "chargerUsbOnline", true);
                if (status == STATUS_DISCHARGING || status == STATUS_NOT_CHARGING) {
                    setInt(hi, "batteryStatus",
                            getInt(hi, "batteryLevel") >= 100 ? STATUS_FULL : STATUS_CHARGING);
                }
                nHold++;
                logDetail("插电标记闪断已按住（vbus=" + vbus + "）", hi, 0, on, status, nHold);
                return;
            }
            lastPlugUsb = false;
        }

        // 满电停充归一（沿用 v1.6）：插着电到 100% 后 HAL 在 CHARGING/DISCHARGING 之间来回翻，
        // 充电界面跟着闪。统一成"已充满"。
        // v2.7：只改电池状态，不再伪造插电标记（插电标记一律交给上面的 2.5 秒去抖），
        // 并且只在"插电标记仍被认定为插着"时归一：真拔线时去抖窗口一过 lastPlugUsb 就为 false，
        // 这里随之失效，不会重演"拔了还显示充电"。
        if (fullStopped(hi) && lastPlugUsb) {
            setInt(hi, "batteryStatus", STATUS_FULL);
            nFull++;
            logDetail("满电停充归一到已充满（原 status=" + status + "）", hi, 0, on, STATUS_FULL, nFull);
            return;
        }

        // ② 状态归一（v2.2，本次"插上不弹动画"的直接原因）：
        // 这台机器的 HAL 在插上充电器后，会先报 status=4（未充电）达 5~10 秒，
        // 之后才报 2（充电中）。而 SystemUI 的充电涟漪/充电动画与充电图标都要求
        // "正在充电"，所以那几秒里界面毫无反应，动画也不弹。
        // 电池自己在充（cw2015=Charging）时，把"未充电"归一成"充电中"；
        // 反过来电池已经停充而 HAL 还报充电中，就归一成放电。
        if (battChg && status == STATUS_NOT_CHARGING) {
            setInt(hi, "batteryStatus", STATUS_CHARGING);
            nStatus++;
            logDetail("电池在充电而 HAL 报未充电，归一为充电中", hi, 0, on, status, nStatus);
            statMaybe();
            return;
        }
        if (battOff && !curChg && status == STATUS_CHARGING) {
            setInt(hi, "batteryStatus", STATUS_DISCHARGING);
            nStatus++;
            logDetail("电池已停充而 HAL 报充电中，归一为放电", hi, 1, on, status, nStatus);
            statMaybe();
            return;
        }

        // ③ 假插电：HAL 说插着，但充电 IC 离线、电池在放电、没有充电电流 —— 三者同时成立并持续 2 秒才清。
        if (anyOnline && !physOn && !curChg && battOff) {
            if (fakeOnStart == 0L) {
                fakeOnStart = now;
            }
            if (now - fakeOnStart >= FAKE_ON_CONFIRM_MS) {
                if (ac) {
                    setBool(hi, "chargerAcOnline", false);
                }
                if (usb) {
                    setBool(hi, "chargerUsbOnline", false);
                }
                if (wl) {
                    setBool(hi, "chargerWirelessOnline", false);
                }
                if (dock) {
                    setBool(hi, "chargerDockOnline", false);
                }
                if (status == STATUS_CHARGING || status == STATUS_FULL) {
                    setInt(hi, "batteryStatus", STATUS_DISCHARGING);
                }
                nFakeOn++;
                fakeOnStart = 0L;
                logDetail("确认未在充电，清掉插电标记", hi, 1, on, status, nFakeOn);
                statMaybe();
            }
            return;
        }
        fakeOnStart = 0L;

        // ② 假断电：HAL 说没插，但电池确实在吃电流 —— 只有电流这一条能证明，
        //    持续 1 秒才补回。拔线瞬间 tcpm 与 cw 都会滞后，不能拿它们当补回依据。
        if (!anyOnline && curChg) {
            if (fakeOffStart == 0L) {
                fakeOffStart = now;
            }
            if (now - fakeOffStart >= FAKE_OFF_CONFIRM_MS) {
                setBool(hi, "chargerUsbOnline", true);
                if (status == STATUS_DISCHARGING || status == STATUS_NOT_CHARGING) {
                    setInt(hi, "batteryStatus", STATUS_CHARGING);
                }
                nFakeOff++;
                fakeOffStart = 0L;
                logDetail("确认正在充电，补回插电标记", hi, 0, on, status, nFakeOff);
                statMaybe();
            }
            return;
        }
        fakeOffStart = 0L;

        // ③ 其余情况不动：HAL 自己的 plugged 在插拔瞬间是准的，交回原生。
        statMaybe();
    }

    /* ---------------- 插电类型归一化（兜底） ---------------- */

    private static void onPlugType(XC_MethodHook.MethodHookParam param) {
        loadCfgIfNeeded();
        nCalls++;
        Object hi = (param.args != null && param.args.length > 0) ? param.args[0] : null;
        int nativePlug = (param.getResult() instanceof Integer) ? ((Integer) param.getResult()).intValue() : PLUG_NONE;
        int on = readOnline();
        int batt = readBatteryCharging();
        int status = (hi != null) ? getInt(hi, "batteryStatus") : -1;
        if (batt < 0 && hi != null && getInt(hi, "batteryCurrentMicroamps") >= CHARGE_MIN_UA) {
            batt = 1;
        }
        boolean chargingNow = (status == STATUS_CHARGING || status == STATUS_FULL);

        if (nCalls <= 2) {
            XposedBridge.log(TAG + "plugType 调用 #" + nCalls + "：HAL plugged=" + nativePlug
                    + " 物理=" + on + "（prop=" + getProp(PROP_ONLINE) + "）电池=" + batt
                    + " status=" + status + " enabled=" + enabled);
        }
        if (!enabled) {
            return;
        }

        // v2.1：这里不再做任何改写。插电类型直接决定 SystemUI 的插电动画与图标，
        // 判据一滞后就会"插上不弹动画／拔了还显示充电"。所有归一化都放到 update 里，
        // 由那里带时间确认地改 HealthInfo，plugged 由原生逻辑跟着算。
        lastPlug = nativePlug;
        statMaybe();
    }

    /* ---------------- 满电停充（v1.5） ---------------- */

    /**
     * 满电停充判定：电量 100% 且 |电流| 很小 → 电池没在充。
     * 必须带电流条件：只看 100% 会把"刚插上还在大电流充"误判成满电。
     * 这台机器满电后 HAL 仍可能报 CHARGING + USB 在线，与电流 0 自相矛盾，
     * 原生界面因此反复在"充电中/未充电"之间跳，充电界面反复弹。
     */
    private static boolean fullStopped(Object hi) {
        if (hi == null) {
            return false;
        }
        int level = getInt(hi, "batteryLevel");
        int status = getInt(hi, "batteryStatus");
        int cur = getInt(hi, "batteryCurrentMicroamps");
        if (level < 100) {
            return false;
        }
        if (status == STATUS_FULL) {
            return true;
        }
        if (status != STATUS_CHARGING && status != STATUS_DISCHARGING && status != STATUS_NOT_CHARGING) {
            return false;
        }
        return Math.abs(cur) < FULL_IDLE_UA;
    }

    /* ---------------- 电池广播去重 ---------------- */

    private static void onSendChanged(XC_MethodHook.MethodHookParam param) {
        loadCfgIfNeeded();
        Object svc = param.thisObject;
        Object hi = getObj(svc, "mHealthInfo");
        if (hi == null) {
            return;
        }
        // v2.1：这里不再按判据强压 mPlugType。上一版在拼 extras 前按电池状态再压一次，
        // 结果插上充电器那一秒电池状态还没翻，就把刚出现的插电标记压掉，充电动画不弹。
        // 真正的归一化统一由 update 钩子带时间确认完成，这里只做去重。
        if (!dedupe) {
            return;
        }
        String sig = getInt(hi, "batteryStatus") + "|"
                + getInt(hi, "batteryHealth") + "|"
                + getBool(hi, "batteryPresent") + "|"
                + getInt(hi, "batteryLevel") + "|"
                + getInt(svc, "mPlugType") + "|"
                + getInt(svc, "mInvalidCharger") + "|"
                + getInt(hi, "batteryCycleCount") + "|"
                + getInt(hi, "chargingState") + "|"
                + getBool(svc, "mSentLowBatteryBroadcast");
        String prev = lastSig;
        lastSig = sig;
        if (sig.equals(prev)) {
            param.setResult(null);     // 语义没变，这次广播纯属电流档位抖动
            nDedupe++;
            if (nDedupe <= 5 || (nDedupe % 50) == 0) {
                XposedBridge.log(TAG + "合并无变化的电池广播（累计 " + nDedupe + " 次）");
            }
        }
    }

    /* ---------------- 观测 ---------------- */

    private static void statMaybe() {
        long now = System.currentTimeMillis();
        if (now - lastStatAt < 60000L) {
            return;
        }
        lastStatAt = now;
        if (nFakeOff == 0 && nFakeOn == 0 && nDedupe == 0) {
            return;
        }
        XposedBridge.log(TAG + "统计：假断电 " + nFakeOff + " 次，假插入 " + nFakeOn
                + " 次，合并广播 " + nDedupe + " 次，update 调用 " + nUpd + " 次，当前 plugged=" + lastPlug
                + " 物理=" + lastOnline);
    }

    private static void logDetail(String msg, Object hi, int nativePlug, int on, int status, long n) {
        if (n > 10 && (n % 50) != 0) {
            return;
        }
        int level = (hi != null) ? getInt(hi, "batteryLevel") : -1;
        int cur = (hi != null) ? getInt(hi, "batteryCurrentMicroamps") : 0;
        XposedBridge.log(TAG + msg + "（HAL plugged=" + nativePlug + " 物理=" + on
                + " status=" + status + " level=" + level + " 电流=" + cur + "uA，累计 " + n + " 次）");
    }

    /* ---------------- 物理供电判据 ---------------- */

    private static void probeSysfs() {
        int v = readSysfs();
        if (v >= 0) {
            sysfsState = 1;
            XposedBridge.log(TAG + "sysfs online readable, value=" + v);
        } else {
            sysfsState = -1;
            XposedBridge.log(TAG + "sysfs NOT readable, fallback to prop " + PROP_ONLINE
                    + "（当前 " + getProp(PROP_ONLINE) + "）");
        }
    }
    /**
     * 适配器还在不在供 5V：直接读 tcpm-source-psy 的 VBUS 电压。
     * 1 = 5V 还在，0 = 已拔，-1 = 读不到（再退回 m500_chgstate 导出的属性）。
     * v2.9：拔线后设备会很快挂起，用户态的轮询循环在挂起期间不计时，
     * 属性最多晚三十多秒才刷成 0；而拔线时 BatteryService 的 update 是立刻被 HAL 叫醒的，
     * 所以必须在这里自己读电压，不能靠属性。为此 m500_chgstate 的 sepolicy 放了
     * system_server 对 sysfs 的只读权限（该节点的标签是普通 sysfs）。
     */
    private static int readVbus() {
        for (String p : VBUS_PATHS) {
            FileInputStream in = null;
            try {
                in = new FileInputStream(p);
                byte[] buf = new byte[24];
                int n = in.read(buf);
                if (n > 0) {
                    long uv = Long.parseLong(new String(buf, 0, n).trim());
                    return (uv >= VBUS_MIN_UV) ? 1 : 0;
                }
            } catch (Throwable ignored) {
                // 试下一个节点
            } finally {
                if (in != null) {
                    try {
                        in.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        String p = getProp(PROP_VBUS);
        if ("1".equals(p)) {
            return 1;
        }
        if ("0".equals(p)) {
            return 0;
        }
        return -1;
    }

    private static int readSysfs() {
        for (String p : ONLINE_PATHS) {
            FileInputStream in = null;
            try {
                in = new FileInputStream(p);
                byte[] buf = new byte[8];
                int n = in.read(buf);
                if (n <= 0) {
                    continue;
                }
                String s = new String(buf, 0, n).trim();
                if (s.startsWith("1")) {
                    return 1;
                }
                if (s.startsWith("0")) {
                    return 0;
                }
            } catch (Throwable ignored) {
                // 试下一个节点
            } finally {
                if (in != null) {
                    try {
                        in.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return -1;
    }

    /**
     * 电池自己在不在充电：读 cw2015 的 status。
     * 1 = Charging / Full（真在充），0 = Discharging / Not charging（真没在充），-1 = 读不到（交回原生）。
     * 这是 v1.8 的第一判据：它比充电 IC 的 online 更贴近"有没有真的在充"，
     * 插上充电器时不会因为 tcpm 还没落定就误判成没插，拔线后也会立刻翻成放电。
     */
    private static int readBatteryCharging() {
        long now = System.currentTimeMillis();
        if (now - lastBattChgAt < 400L) {
            return lastBattChg;
        }
        lastBattChgAt = now;
        int v = -1;
        FileInputStream in = null;
        try {
            in = new FileInputStream(CW_STATUS);
            byte[] buf = new byte[32];
            int n = in.read(buf);
            if (n > 0) {
                String s = new String(buf, 0, n).trim();
                if (s.startsWith("Charging") || s.startsWith("Full")) {
                    v = 1;
                } else if (s.startsWith("Discharging") || s.startsWith("Not")) {
                    v = 0;
                }
            }
        } catch (Throwable ignored) {
            // 读不到就走属性
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
        if (v < 0) {
            // system_server 受 SELinux 限制读不到 power_supply，
            // 由 Magisk 模块 m500_chgstate 事件驱动导出的属性兜底
            String p = getProp(PROP_BATT_CHG);
            if ("1".equals(p)) {
                v = 1;
            } else if ("0".equals(p)) {
                v = 0;
            }
        }
        if (v != lastBattChg) {
            XposedBridge.log(TAG + "电池判据 " + lastBattChg + "→" + v);
        }
        lastBattChg = v;
        return v;
    }

    private static int readOnline() {
        long now = System.currentTimeMillis();
        if (now - lastOnlineAt < 400L) {
            return lastOnline;
        }
        lastOnlineAt = now;
        int v = -1;
        if (sysfsState != -1) {
            v = readSysfs();
            if (v < 0) {
                sysfsState = -1;
            }
        } else if (now - lastSysfsRetryAt >= 30000L) {
            // v2.7：一次读失败就永久改信属性，会让物理判据长期不可用（属性本身也会抖）。
            lastSysfsRetryAt = now;
            v = readSysfs();
            if (v >= 0) {
                sysfsState = 1;
            }
        }
        if (v < 0) {
            String p = getProp(PROP_ONLINE);
            if ("1".equals(p)) {
                v = 1;
            } else if ("0".equals(p)) {
                v = 0;
            }
        }
        lastOnline = v;
        return v;
    }

    private static String getProp(String key) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            java.lang.reflect.Method m = sp.getMethod("get", String.class);
            Object v = m.invoke(null, key);
            return (v == null) ? "" : v.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /* ---------------- 配置与工具 ---------------- */

    private static void loadCfgIfNeeded() {
        long now = System.currentTimeMillis();
        if (now - cfgAt < 10000L) {
            return;
        }
        cfgAt = now;
        boolean en = true, dd = true;
        // 合并写法优先：persist.m500.battfilter = "enabled,dedupe"
        String v = getProp(PROP_CFG).trim();
        if (v.length() > 0) {
            String[] parts = v.split(",");
            if (parts.length > 0) {
                String a = parts[0].trim();
                if (a.length() > 0) {
                    en = !"0".equals(a);
                }
            }
            if (parts.length > 1) {
                String b = parts[1].trim();
                if (b.length() > 0) {
                    dd = !"0".equals(b);
                }
            }
        }
        // 拆开的键可以单独覆盖
        String e2 = getProp(PROP_ENABLED).trim();
        if (e2.length() > 0) {
            en = !"0".equals(e2);
        }
        String d2 = getProp(PROP_DEDUPE).trim();
        if (d2.length() > 0) {
            dd = !"0".equals(d2);
        }
        if (en != enabled || dd != dedupe) {
            XposedBridge.log(TAG + "配置：enabled=" + en + " dedupe=" + dd);
        }
        enabled = en;
        dedupe = dd;
    }

    private static Field fld(Class<?> c, String name) {
        String key = c.getName() + "#" + name;
        Field f = FIELDS.get(key);
        if (f != null) {
            return f;
        }
        Class<?> k = c;
        while (k != null) {
            try {
                f = k.getDeclaredField(name);
                f.setAccessible(true);
                FIELDS.put(key, f);
                return f;
            } catch (Throwable ignored) {
                k = k.getSuperclass();
            }
        }
        return null;
    }

    private static int getInt(Object o, String name) {
        if (o == null) {
            return 0;
        }
        try {
            Field f = fld(o.getClass(), name);
            if (f == null) {
                return 0;
            }
            Object v = f.get(o);
            return (v instanceof Integer) ? ((Integer) v).intValue() : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static boolean getBool(Object o, String name) {
        if (o == null) {
            return false;
        }
        try {
            Field f = fld(o.getClass(), name);
            if (f == null) {
                return false;
            }
            Object v = f.get(o);
            return (v instanceof Boolean) && ((Boolean) v).booleanValue();
        } catch (Throwable t) {
            return false;
        }
    }

    private static void setBool(Object o, String name, boolean value) {
        if (o == null) {
            return;
        }
        try {
            Field f = fld(o.getClass(), name);
            if (f != null) {
                f.setBoolean(o, value);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void setInt(Object o, String name, int value) {
        if (o == null) {
            return;
        }
        try {
            Field f = fld(o.getClass(), name);
            if (f != null) {
                f.setInt(o, value);
            }
        } catch (Throwable ignored) {
        }
    }

    private static Object getObj(Object o, String name) {
        if (o == null) {
            return null;
        }
        try {
            Field f = fld(o.getClass(), name);
            if (f == null) {
                return null;
            }
            return f.get(o);
        } catch (Throwable t) {
            return null;
        }
    }
}


