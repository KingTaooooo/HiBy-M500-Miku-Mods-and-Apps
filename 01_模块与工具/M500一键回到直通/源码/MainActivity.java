package com.kingtaooooo.m500directreset;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Process;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * M500 一键回到直通 / 一键混音 v2.0
 * 作者：KingTaooooo
 *
 * 界面重做：与「插电常亮」同一套视觉——竖屏用开机画面线稿初音铺满并加青绿微光，
 * 横屏用左文右图的专用壁纸，状态栏透明沉浸式。
 */
public class MainActivity extends Activity {

    private static final String PKG = "com.hiby.music";

    private static final int C_CYAN = 0xFF39C5BB;
    private static final int C_CYAN_D = 0xFF1D9A93;
    private static final int C_PINK = 0xFFE12885;
    private static final int C_PINK_D = 0xFFB01566;
    private static final int C_GREEN = 0xFF7ED6A5;
    private static final int C_ORANGE = 0xFFFFB74D;
    private static final int C_GREY = 0xFF9CBCBF;
    private static final int C_DIM = 0xFF8FB3B8;
    private static final int C_FOOT = 0xFF5E8288;
    private static final int C_INK = 0xFF06222A;

    private AudioManager am;
    private TextView tvTitle, tvSub, tvHead, tvNote;
    private TextView btnMain, btnMixer, btnClear, btnKill;
    private volatile boolean busy = false;
    private int lastHead = -1;
    private final Handler h = new Handler();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);

        getWindow().setStatusBarColor(0x00000000);
        getWindow().setNavigationBarColor(0x00000000);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);

        FrameLayout root = new FrameLayout(this);
        root.addView(new Backdrop(this), new FrameLayout.LayoutParams(-1, -1));

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        sv.setClipToPadding(false);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        boolean land = getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        col.setGravity(land ? Gravity.CENTER
                : (Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        if (land) {
            int wpx = getResources().getDisplayMetrics().widthPixels;
            col.setPadding(dp(40), dp(14), (int) (wpx * 0.40f), dp(14));
        } else {
            int hpx = getResources().getDisplayMetrics().heightPixels;
            col.setPadding(dp(30), (int) (hpx * 0.28f), dp(30), dp(26));
        }
        sv.addView(col, new ScrollView.LayoutParams(-1, -1));
        root.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);

        final int baseL = col.getPaddingLeft();
        final int baseT = col.getPaddingTop();
        final int baseR = col.getPaddingRight();
        final int baseB = col.getPaddingBottom();
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets ins) {
                col.setPadding(baseL, baseT + ins.getSystemWindowInsetTop(),
                        baseR, baseB + ins.getSystemWindowInsetBottom());
                return ins;
            }
        });

        TextView kicker = text("M500 · DIRECT PLAYBACK", 10, C_PINK);
        kicker.setLetterSpacing(0.3f);
        kicker.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(kicker, lp(0, dp(10)));

        tvTitle = text("读取中", 30, C_GREY);
        tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tvTitle.setPadding(dp(24), dp(8), dp(24), dp(8));
        tvTitle.setShadowLayer(dp(12), 0, 0, 0x5539C5BB);
        col.addView(tvTitle, lp(0, dp(6)));

        tvSub = text("", 13, C_GREY);
        col.addView(tvSub, lp(0, dp(2)));

        tvHead = text("", 13, C_GREEN);
        col.addView(tvHead, lp(0, dp(16)));

        btnMain = pill("一键回到直通", C_CYAN, C_CYAN_D, C_INK, 58, 17);
        col.addView(btnMain, lpb(dp(16)));
        btnMain.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (busy) { toast("正在处理，稍等…"); return; }
                new Thread(new Runnable() { public void run() { doFull(); } }).start();
            }
        });

        btnMixer = pill("一键切混音", C_PINK, C_PINK_D, 0xFFFFFFFF, 58, 17);
        col.addView(btnMixer, lpb(dp(16)));
        btnMixer.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (busy) { toast("正在处理，稍等…"); return; }
                new Thread(new Runnable() { public void run() { doMixer(); } }).start();
            }
        });

        btnClear = ghost("只清其他 App 的混音", 14);
        col.addView(btnClear, lpb(dp(10)));
        btnClear.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (busy) { toast("正在处理，稍等…"); return; }
                new Thread(new Runnable() { public void run() { doClearOnly(); } }).start();
            }
        });

        btnKill = ghost("只结束海贝音乐进程", 14);
        col.addView(btnKill, lpb(dp(18)));
        btnKill.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (busy) { toast("正在处理，稍等…"); return; }
                new Thread(new Runnable() {
                    public void run() {
                        busy = true;
                        if (!needRoot()) { busy = false; return; }
                        String pid = pidOf(PKG);
                        if (TextUtils.isEmpty(pid)) {
                            ui("海贝音乐没在运行", C_DIM);
                            toast("海贝音乐没在运行");
                        } else {
                            runRoot("kill -9 " + pid);
                            ui("已结束海贝音乐进程", C_DIM);
                            toast("已结束海贝音乐进程");
                        }
                        busy = false;
                    }
                }).start();
            }
        });

        tvNote = text("耳机下才能走直通；扬声器下点「一键切混音」", 12, C_DIM);
        tvNote.setLineSpacing(dp(4), 1f);
        col.addView(tvNote, lp(dp(4), dp(10)));

        final TextView help = text("1. 耳机下才可能走直通（DIRECT 独占输出），扬声器下只能走混音。\n"
                + "2. 「一键切混音」= 结束占着直通或正在出声的 App，再用媒体键续播，落到 48K 混音。\n"
                + "3. 「清混音」直接把其他出声的 App 进程结束（不回放）。\n"
                + "4. 只做三件事：判耳机、结束进程、按一次播放键，不改任何音频参数。需要 root。", 11, C_FOOT);
        help.setLineSpacing(dp(5), 1f);
        help.setVisibility(View.GONE);
        col.addView(help, lp(dp(8), dp(8)));

        final TextView more = text("查看使用说明", 11, C_FOOT);
        more.setPadding(dp(12), dp(8), dp(12), dp(8));
        more.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                boolean show = help.getVisibility() != View.VISIBLE;
                help.setVisibility(show ? View.VISIBLE : View.GONE);
                more.setText(show ? "收起说明" : "查看使用说明");
            }
        });
        col.addView(more, lp(0, dp(6)));

        TextView foot = text("KingTaooooo · HiBy M500", 10, C_FOOT);
        foot.setLetterSpacing(0.15f);
        col.addView(foot, lp(0, 0));

        h.post(new Runnable() {
            public void run() {
                refresh();
                h.postDelayed(this, 1000);
            }
        });
    }

    @Override
    protected void onDestroy() {
        h.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    // ---------- 状态刷新 ----------

    private void refresh() {
        if (busy) return;
        int head = headsetState();
        if (head != lastHead) {
            lastHead = head;
            boolean hs = head != 0;
            btnMain.setVisibility(hs ? View.VISIBLE : View.GONE);
            btnClear.setVisibility(hs ? View.VISIBLE : View.GONE);
            btnKill.setVisibility(hs ? View.VISIBLE : View.GONE);
            btnMixer.setVisibility(hs ? View.GONE : View.VISIBLE);
        }

        String[] p = props();
        String sr = p[0], mode = p[1], thread = p[2];
        boolean direct = "direct".equals(mode);

        if (head == 0) {
            tvHead.setText("输出：扬声器（未插耳机）");
            tvHead.setTextColor(C_DIM);
            if (TextUtils.isEmpty(sr)) {
                setTitle("未在播放", C_GREY, 0x3339C5BB);
                tvSub.setText("有 App 出声时，点「一键切混音」把直通切回混音");
            } else if (direct) {
                setTitle(sr + " 直通", C_ORANGE, 0x3329A6FF);
                tvSub.setText("扬声器上直通可能没声音，点「一键切混音」");
            } else {
                setTitle(sr + " 混音", C_CYAN, 0x5539C5BB);
                tvSub.setText("混音模式，扬声器正常出声");
            }
            tvSub.setTextColor(C_GREY);
            return;
        }

        if (TextUtils.isEmpty(sr)) {
            setTitle("未在播放", C_GREY, 0x3339C5BB);
            tvSub.setText(TextUtils.isEmpty(thread) ? "" : thread);
        } else {
            setTitle(sr + (direct ? " 直通" : " 混音"), direct ? C_CYAN : C_ORANGE,
                    direct ? 0x5539C5BB : 0x3329A6FF);
            tvSub.setText(sr + " · " + thread);
        }
        tvSub.setTextColor(C_GREY);
        tvHead.setText(head == 1 ? "耳机：已插入（有线）" : "耳机：USB 声卡已连接");
        tvHead.setTextColor(C_GREEN);
    }

    private void setTitle(String s, int color, int glow) {
        tvTitle.setText(s);
        tvTitle.setTextColor(color);
        tvTitle.setShadowLayer(dp(12), 0, 0, glow);
    }

    private int headsetState() {
        try {
            AudioDeviceInfo[] ds = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
            for (AudioDeviceInfo d : ds) {
                int t = d.getType();
                if (t == AudioDeviceInfo.TYPE_WIRED_HEADSET || t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES) return 1;
            }
            for (AudioDeviceInfo d : ds) {
                int t = d.getType();
                if (t == AudioDeviceInfo.TYPE_USB_HEADSET || t == AudioDeviceInfo.TYPE_USB_DEVICE) return 2;
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    // ---------- 扬声器：一键切混音 ----------

    private void doMixer() {
        busy = true;
        try {
            if (!needRoot()) return;
            if (headsetState() != 0) {
                ui("插着耳机，用上面的「一键回到直通」", C_ORANGE);
                toast("请先拔掉耳机");
                return;
            }
            ArrayList<Integer> targets = directOwners();
            String why = "占着直通的";
            if (targets.isEmpty()) {
                targets = startedPids();
                why = "正在出声的";
            }
            if (targets.isEmpty()) {
                ui("没有 App 在出声，不用切", C_DIM);
                toast("没有 App 在出声");
                return;
            }
            ui("正在结束" + why + " App…", C_DIM);
            StringBuilder names = new StringBuilder();
            for (int pid : targets) {
                String n = procName(pid);
                if (names.length() > 0) names.append("、");
                names.append(n);
                runRoot("kill -9 " + pid);
            }
            sleep(1700);

            ui("正在续播…", C_DIM);
            boolean resumed = resumePlayback();
            sleep(1200);

            String sr = "";
            String mode = "";
            for (int i = 0; i < 6; i++) {
                sr = prop("debug.m500.sr");
                mode = prop("debug.m500.srmode");
                if (sr.length() > 0) break;
                sleep(700);
            }

            String who = names.length() == 0 ? "" : ("（" + names + "）");
            if (!resumed) {
                ui("已结束" + who + "，但没有续播起来", C_DIM);
                toast("已结束，没续播起来");
            } else if ("mixer".equals(mode)) {
                ui("已切到 " + sr + " 混音" + who, C_CYAN);
                toast("已切到 " + sr + " 混音");
            } else if ("direct".equals(mode)) {
                ui("仍是 " + sr + " 直通" + who + "：该 App 不肯回落，试试暂停再播", C_ORANGE);
                toast("仍是直通，试试暂停再播");
            } else {
                ui("已续播，模式待确认" + who, C_DIM);
                toast("已续播，模式待确认");
            }
        } catch (Throwable t) {
            ui("出错：" + t, C_ORANGE);
        } finally {
            busy = false;
        }
    }

    // ---------- 耳机：主流程 ----------

    private void doFull() {
        busy = true;
        try {
            if (!needRoot()) return;
            if (headsetState() == 0) {
                ui("没插耳机：用「一键切混音」", C_ORANGE);
                toast("请先插有线耳机");
                return;
            }
            ui("正在清除其他 App 的混音…", C_DIM);
            String cleared = clearMixer();
            sleep(1300);

            String pid = pidOf(PKG);
            if (!TextUtils.isEmpty(pid)) {
                runRoot("kill -9 " + pid);
                sleep(1700);
            }

            ui("正在重新起播…", C_DIM);
            boolean playing = resumePlayback();
            sleep(1500);

            String sr = "";
            String mode = "";
            for (int i = 0; i < 8; i++) {
                sr = prop("debug.m500.sr");
                mode = prop("debug.m500.srmode");
                if (sr.length() > 0) break;
                sleep(800);
            }

            String tail = TextUtils.isEmpty(cleared) ? "没发现其他混音" : ("清掉：" + cleared);
            if (!playing) {
                ui("已重置，但没有声音在播 · " + tail, C_DIM);
                toast("已重置，等待播放（" + tail + "）");
            } else if (sr.length() == 0) {
                ui("已起播，采样率待确认 · " + tail, C_DIM);
                toast("已起播（" + tail + "）");
            } else if ("direct".equals(mode)) {
                ui("已回到 " + sr + " 直通 · " + tail, C_CYAN);
                toast("已回到 " + sr + " 直通（" + tail + "）");
            } else {
                ui("仍是 " + sr + " 混音 · " + tail, C_ORANGE);
                toast("仍是 " + sr + " 混音，检查是否有别的 App 在出声");
            }
        } catch (Throwable t) {
            ui("出错：" + t, C_ORANGE);
        } finally {
            busy = false;
        }
    }

    private void doClearOnly() {
        busy = true;
        try {
            if (!needRoot()) return;
            if (headsetState() == 0) {
                ui("没插耳机：扬声器下走不了直通", C_ORANGE);
                toast("请先插有线耳机");
                return;
            }
            ui("正在清除其他 App 的混音…", C_DIM);
            String cleared = clearMixer();
            if (TextUtils.isEmpty(cleared)) {
                ui("没有在出声的其他 App", C_DIM);
                toast("没有其他 App 在出声");
            } else {
                ui("已结束：" + cleared, C_CYAN);
                toast("已结束：" + cleared);
            }
        } catch (Throwable t) {
            ui("出错：" + t, C_ORANGE);
        } finally {
            busy = false;
        }
    }

    // ---------- dumpsys 解析 ----------

    private ArrayList<Integer> directOwners() {
        String dump = runRoot("dumpsys audio");
        ArrayList<Integer> pids = new ArrayList<Integer>();
        Pattern pp = Pattern.compile("u/pid:(\\d+)/(\\d+)");
        int self = Process.myPid();
        for (String line : dump.split("\n")) {
            if (!line.contains("state:started")) continue;
            if (!line.contains("type:android.media.AudioTrack")) continue;
            if (!line.contains("direct_flag=1")) continue;
            Matcher m = pp.matcher(line);
            if (!m.find()) continue;
            int pid = parseInt(m.group(2));
            if (pid <= 0 || pid == self || pids.contains(pid)) continue;
            pids.add(pid);
        }
        return pids;
    }

    private ArrayList<Integer> startedPids() {
        String dump = runRoot("dumpsys audio");
        ArrayList<Integer> pids = new ArrayList<Integer>();
        Pattern pp = Pattern.compile("u/pid:(\\d+)/(\\d+)");
        int self = Process.myPid();
        for (String line : dump.split("\n")) {
            if (!line.contains("state:started")) continue;
            if (!line.contains("type:android.media.AudioTrack")) continue;
            Matcher m = pp.matcher(line);
            if (!m.find()) continue;
            int pid = parseInt(m.group(2));
            if (pid <= 0 || pid == self || pids.contains(pid)) continue;
            pids.add(pid);
        }
        return pids;
    }

    private String clearMixer() {
        String dump = runRoot("dumpsys audio");
        ArrayList<Integer> pids = new ArrayList<Integer>();
        StringBuilder names = new StringBuilder();
        Pattern pp = Pattern.compile("u/pid:(\\d+)/(\\d+)");
        int hiby = parseInt(pidOf(PKG));
        int self = Process.myPid();
        for (String line : dump.split("\n")) {
            if (!line.contains("state:started")) continue;
            if (!line.contains("type:android.media.AudioTrack")) continue;
            if (line.contains("direct_flag=1")) continue;
            Matcher m = pp.matcher(line);
            if (!m.find()) continue;
            int pid = parseInt(m.group(2));
            if (pid <= 0 || pid == self || pid == hiby) continue;
            if (pids.contains(pid)) continue;
            pids.add(pid);
            String name = procName(pid);
            if (names.length() > 0) names.append("、");
            names.append(name);
        }
        for (int pid : pids) {
            runRoot("kill -9 " + pid);
        }
        return names.toString();
    }

    private String procName(int pid) {
        String c = runRoot("cat /proc/" + pid + "/cmdline").replace("\u0000", "").trim();
        if (c.length() == 0) return "pid " + pid;
        return c;
    }

    // ---------- 底层 ----------

    private String[] props() {
        String out = runShell("getprop debug.m500.sr; getprop debug.m500.srmode; getprop debug.m500.srthread");
        String[] l = out.split("\n");
        String a = l.length > 0 ? l[0].trim() : "";
        String b = l.length > 1 ? l[1].trim() : "";
        String c = l.length > 2 ? l[2].trim() : "";
        return new String[]{a, b, c};
    }

    private String prop(String n) {
        return runShell("getprop " + n).trim();
    }

    private String pidOf(String pkg) {
        String r = runRoot("pidof " + pkg).trim();
        if (r.length() == 0) return "";
        return r.split(" ")[0];
    }

    /** 免 root 执行：只用来读 getprop 这类人人可读的东西，绝不能在这里碰 /proc 或 dumpsys */
    private String runShell(String cmd) {
        StringBuilder sb = new StringBuilder();
        java.lang.Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"/system/bin/sh", "-c", cmd});
            // 普通 shell 理论上不会挂，但读流前一样给个兜底超时，避免任何路径把刷新线程卡死
            final java.lang.Process fp = p;
            Thread wd = new Thread(new Runnable() {
                public void run() {
                    try {
                        Thread.sleep(2000);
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
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String l;
            while ((l = br.readLine()) != null) sb.append(l).append('\n');
            br.close();
            p.waitFor();
        } catch (Throwable ignored) {
        } finally {
            if (p != null) {
                try {
                    p.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
        return sb.toString();
    }

    private Boolean rootCache = null;

    /** su 有没有真正拿到 root；拿不到时按钮一律禁用，不要再假装能用 */
    private boolean rootOk() {
        if (rootCache == null) rootCache = "0".equals(runRoot("id -u").trim());
        return rootCache;
    }

    private boolean needRoot() {
        if (rootOk()) return true;
        ui("没有 root 授权，这个按钮用不了", C_ORANGE);
        toast("请先允许本 App 的 root 请求");
        return false;
    }

    private String runRoot(String cmd) {
        StringBuilder sb = new StringBuilder();
        try {
            java.lang.Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
            // 先等进程退出：没有授权时 su 会挂住，直接读流会把 UI 线程一起卡死
            if (!p.waitFor(3000, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                p.destroy();
                return "";
            }
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String l;
            while ((l = br.readLine()) != null) sb.append(l).append('\n');
            br.close();
        } catch (Throwable ignored) {
        }
        return sb.toString();
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable t) {
            return 0;
        }
    }

    /**
     * 结束进程后把播放恢复起来。关键点：海贝被 kill 后要几十秒才冷启动完，
     * 冷启动阶段发出去的媒体键会被直接丢掉（表现就是"已结束，但没有续播起来"）。
     * 所以先等进程真的回来，再用 MediaSession 直接下发 play，媒体键只作兜底。
     */
    private boolean resumePlayback() {
        for (int i = 0; i < 8; i++) {
            if (am.isMusicActive()) return true;
            if (TextUtils.isEmpty(pidOf(PKG))) {
                sleep(1000);
                continue;
            }
            runRoot("cmd media_session dispatch play");
            sleep(600);
            if (am.isMusicActive()) return true;
            runRoot("input keyevent 126");
            sleep(1200);
            if (am.isMusicActive()) return true;
        }
        return am.isMusicActive();
    }

    private void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    private void ui(final String msg, final int color) {
        runOnUiThread(new Runnable() {
            public void run() {
                tvNote.setText(msg);
                tvNote.setTextColor(color);
            }
        });
    }

    private void toast(final String msg) {
        runOnUiThread(new Runnable() {
            public void run() {
                Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show();
            }
        });
    }

    // ---------- 视图工具 ----------

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    /** 主按钮：左→右渐变胶囊 */
    private TextView pill(String s, int c1, int c2, int ink, int hDp, int sp) {
        final TextView v = text(s, sp, ink);
        v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setPadding(dp(30), 0, dp(30), 0);
        v.setMinWidth(dp(232));
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT, new int[]{c1, c2});
        g.setCornerRadius(dp(hDp) / 2f);
        v.setBackground(g);
        v.setClickable(true);
        v.setFocusable(true);
        v.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View view, MotionEvent e) {
                view.setAlpha(e.getAction() == MotionEvent.ACTION_DOWN ? 0.84f : 1f);
                return false;
            }
        });
        return v;
    }

    /** 次按钮：暗青底 + 描边 */
    private TextView ghost(String s, int sp) {
        final TextView v = text(s, sp, 0xFFCFE3E4);
        v.setPadding(dp(24), 0, dp(24), 0);
        v.setMinWidth(dp(232));
        GradientDrawable g = new GradientDrawable();
        g.setColor(0xFF123138);
        g.setCornerRadius(dp(27));
        g.setStroke(dp(1), 0x5539C5BB);
        v.setBackground(g);
        v.setClickable(true);
        v.setFocusable(true);
        v.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View view, MotionEvent e) {
                view.setAlpha(e.getAction() == MotionEvent.ACTION_DOWN ? 0.8f : 1f);
                return false;
            }
        });
        return v;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private LinearLayout.LayoutParams lp(int top, int bottom) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = top;
        lp.bottomMargin = bottom;
        return lp;
    }

    private LinearLayout.LayoutParams lpb(int bottom) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(58));
        lp.bottomMargin = bottom;
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        return lp;
    }

    /** 背景：竖屏开机画面线稿初音（含青绿微光），横屏专用左文右图壁纸 */
    static class Backdrop extends View {
        private final Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        private final RectF dst = new RectF();
        private final Bitmap port;
        private final Bitmap land;

        Backdrop(Context c) {
            super(c);
            port = BitmapFactory.decodeResource(c.getResources(), R.drawable.bg_splash);
            land = BitmapFactory.decodeResource(c.getResources(), R.drawable.bg_land);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            canvas.drawColor(0xFF000000);
            Bitmap art = w > h ? land : port;
            if (art != null && !art.isRecycled()) {
                float s = Math.max((float) w / art.getWidth(), (float) h / art.getHeight());
                float dw = art.getWidth() * s;
                float dh = art.getHeight() * s;
                dst.set((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f);
                canvas.drawBitmap(art, null, dst, p);
            }
        }
    }
}

