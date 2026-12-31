package com.kingtaooooo.m500rate;

import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * M500 状态栏采样率 v2.1
 * 作者：KingTaooooo
 *
 * 相对 v2.0 的改动：
 * 1. 桌面那条状态栏不再由本模块画字，交还给海贝官方控件（hibybar.SamplingText，
 *    读 vendor.audio.hiby.hw.sample_rate），观感、字重、配色全是官方的；
 * 2. 本模块只在锁屏那条状态栏显示，格式改成官方写法（44.1K / 48K / 88.2K / 22K / 192K）；
 * 3. 锁屏时把官方控件透明掉，避免它从桌面那条透上来，在锁屏顶部多出一行字。
 */
public class Hook implements IXposedHookLoadPackage {

    private static final String TAGV = "m500rate_v19";
    private static final String TAGH = "m500rate_host19";
    private static final boolean DEBUG = true; // 诊断用；正式包保持 false
    private static Method sPropGet;
    /** 已经插过文字的状态栏（桌面一条、锁屏一条，各自独立） */
    private static final Set<View> BARS = Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final Set<String> sRoots = new java.util.HashSet<String>();
    private static final Set<String> sCands = new java.util.HashSet<String>();
    private static int sTreeLines;

    private static void dumpTreeStatic(View v, int depth) {
        if (depth > 14 || sTreeLines > 120) return;
        sTreeLines++;
        String id = "";
        try {
            if (v.getId() != View.NO_ID) id = "[" + v.getResources().getResourceEntryName(v.getId()) + "]";
        } catch (Throwable ignored) {
        }
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < depth; i++) sb.append('.');
        sb.append(v.getClass().getSimpleName()).append(id).append(' ')
                .append(v.getWidth()).append('x').append(v.getHeight())
                .append(" abs=").append(loc[0]).append(',').append(loc[1])
                .append(v.getVisibility() == View.VISIBLE ? "" : " inv")
                .append(v.getAlpha() < 1f ? (" a=" + v.getAlpha()) : "");
        XposedBridge.log("[m500rate] 结构 " + sb);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) dumpTreeStatic(g.getChildAt(i), depth + 1);
        }
    }
    private static boolean sScanning;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) {
        if (!"com.android.systemui".equals(lp.packageName)) return;
        XposedBridge.log("[m500rate] 已挂钩 v2.1");

        try {
            Class<?> clock = lp.classLoader.loadClass("com.android.systemui.statusbar.policy.Clock");
            XposedBridge.hookAllConstructors(clock, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    if (p.thisObject instanceof TextView) attachFromClock((TextView) p.thisObject);
                }
            });
        } catch (Throwable t) {
            XposedBridge.log("[m500rate] 挂钩 Clock 失败: " + t);
        }

        try {
            Class<?> kg = lp.classLoader.loadClass("com.android.systemui.statusbar.phone.KeyguardStatusBarView");
            XposedBridge.hookAllConstructors(kg, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    if (p.thisObject instanceof View) attachToBar((View) p.thisObject);
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static void attachFromClock(final TextView clock) {
        attempt(clock, 0);
    }

    /** Clock 构造时视图树往往还没铺好，所以自己重试，不要指望下一次构造 */
    private static void attempt(final TextView clock, final int n) {
        if (!retry(clock, n) && n < 30) {
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override
                public void run() {
                    attempt(clock, n + 1);
                }
            }, 400);
        }
    }

    private static boolean retry(TextView clock, int n) {
        try {
            View battery = findBattery(clock.getRootView());
            View bar = battery == null ? findBar(clock) : findBar(battery);
            if (battery == null || bar == null) {
                if (n % 10 == 0) XposedBridge.log("[m500rate] 视图树未就绪（第 " + n + " 次），继续等");
                return false;
            }
            return install(bar, battery, clock);
        } catch (Throwable t) {
            XposedBridge.log("[m500rate] attach 异常: " + t);
            return true;
        }
    }

    private static void attachToBar(View bar) {
        try {
            View battery = findBattery(bar);
            TextView clock = firstText(bar);
            if (battery == null && clock == null) return;
            install(bar, battery, clock);
        } catch (Throwable t) {
            XposedBridge.log("[m500rate] attach(锁屏) 异常: " + t);
        }
    }

    /** 从电池视图往上找状态栏容器（PhoneStatusBarView / KeyguardStatusBarView 都命中） */
    private static View findBar(View v) {
        View cur = v;
        for (int i = 0; i < 12 && cur != null; i++) {
            String cn = cur.getClass().getName();
            if (cn.endsWith("StatusBarView")) return cur;
            Object p = cur.getParent();
            cur = (p instanceof View) ? (View) p : null;
        }
        return null;
    }

    private static View findBattery(View v) {
        if (v == null) return null;
        String cn = v.getClass().getName();
        if (cn.contains("BatteryMeterView") || cn.contains("StatusBarBatteryView")) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = findBattery(g.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }

    private static TextView firstText(View v) {
        if (v instanceof TextView) {
            return TAGV.equals(((TextView) v).getTag()) ? null : (TextView) v;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                TextView r = firstText(g.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }

    private static TextView batteryPercentText(View battery) {
        if (battery instanceof TextView) return (TextView) battery;
        if (battery instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) battery;
            for (int i = 0; i < g.getChildCount(); i++) {
                TextView r = batteryPercentText(g.getChildAt(i));
                if (r != null && r.getTextSize() > 0) return r;
            }
        }
        return null;
    }

    private static boolean install(View bar, View battery, TextView clock) {
        if (!(bar instanceof ViewGroup)) return true;
        ViewGroup g = (ViewGroup) bar;
        for (int i = g.getChildCount() - 1; i >= 0; i--) {
            Object t = g.getChildAt(i).getTag();
            if (TAGV.equals(t) || TAGH.equals(t)) {
                BARS.add(bar);
                return true; // 已经装好，别重复插
            }
        }

        // 桌面那条状态栏是 FrameLayout，直接往里放；锁屏那条（HiBy 自绘）是 LinearLayout，
        // 没法绝对定位，就先套一层全屏透明的 FrameLayout 当载体。
        FrameLayout host;
        if (g instanceof FrameLayout) {
            host = (FrameLayout) g;
        } else {
            host = new FrameLayout(g.getContext());
            host.setTag(TAGH);
            host.setClickable(false);
            host.setFocusable(false);
            host.setLayoutParams(new android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT));
            g.addView(host);
        }

        TextView tv = new TextView(g.getContext());
        tv.setTag(TAGV);
        tv.setSingleLine(true);
        tv.setIncludeFontPadding(false);
        tv.setGravity(0x11);
        tv.setVisibility(View.GONE);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = 0x800035; // TOP|END，具体上下位置在 syncPosition 里按图标算
        tv.setLayoutParams(lp);
        host.addView(tv);
        BARS.add(bar);

        final Sync s = new Sync(host, bar, battery, clock, tv);
        host.getViewTreeObserver().addOnPreDrawListener(s);
        s.startTick();
        startScanner();
        XposedBridge.log("[m500rate] 已插入: bar=" + bar.getClass().getName()
                + " 载体=" + host.getClass().getSimpleName()
                + " 宽=" + bar.getWidth()
                + (battery == null ? " 电池=无" : " 电池top=" + battery.getTop() + " 电池高=" + battery.getHeight()));
        return true;
    }

    /**
     * 锁屏那条状态栏（KeyguardStatusBarView）和桌面那条是两个不同的窗口，
     * 不一定能从某一条的视图树里摸到。这里直接遍历 WindowManagerGlobal 里的所有窗口根视图，
     * 找到每条状态栏都各插一份，谁在前台谁显示，位置按自己那条栏里的图标算。
     */
    private static void startScanner() {
        if (sScanning) return;
        sScanning = true;
        final Handler h = new Handler(Looper.getMainLooper());
        h.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    if (BARS.size() < 8) scanWindows();
                } catch (Throwable ignored) {
                }
                h.postDelayed(this, 800);
            }
        }, 800);
    }

    private static void scanWindows() {
        try {
            Class<?> wmg = Class.forName("android.view.WindowManagerGlobal");
            Object inst = wmg.getMethod("getInstance").invoke(null);
            Field f = wmg.getDeclaredField("mViews");
            f.setAccessible(true);
            List<?> views = (List<?>) f.get(inst);
            if (views == null) return;
            Object[] roots = views.toArray();
            for (Object o : roots) {
                if (o instanceof View) {
                    if (DEBUG) {
                        String rn = o.getClass().getName();
                        if (!sRoots.contains(rn)) {
                            sRoots.add(rn);
                            XposedBridge.log("[m500rate] 窗口根: " + rn);
                        }
                    }
                    scanBars((View) o, 0);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void scanBars(View v, int depth) {
        if (depth > 20) return;
        if (DEBUG && "KeyguardStatusBarView".equals(v.getClass().getSimpleName())
                && !sCands.contains("KGD_TREE")) {
            sCands.add("KGD_TREE");
            XposedBridge.log("[m500rate] 锁屏状态栏结构:");
            dumpTreeStatic(v, 0);
        }
        if (DEBUG) {
            String cn = v.getClass().getSimpleName();
            if (cn.contains("Keyguard") || cn.contains("Battery") || cn.endsWith("StatusBarView")
                    || cn.equals("container")) {
                int[] loc = new int[2];
                v.getLocationOnScreen(loc);
                String sig = cn + " " + v.getWidth() + "x" + v.getHeight() + " abs=" + loc[0] + "," + loc[1]
                        + (v.getVisibility() == View.VISIBLE ? "" : " inv");
                if (!sCands.contains(sig)) {
                    sCands.add(sig);
                    XposedBridge.log("[m500rate] 候选 " + sig);
                }
            }
        }
        if (v instanceof ViewGroup && v.getClass().getName().endsWith("StatusBarView")
                && v.getWidth() > v.getResources().getDisplayMetrics().widthPixels * 0.8) {
            if (!BARS.contains(v)) {
                View battery = findBattery(v);
                TextView clock = firstText(v);
                if (battery != null || clock != null) {
                    XposedBridge.log("[m500rate] 发现状态栏: " + v.getClass().getName()
                            + (battery == null ? " 无电池" : " 有电池"));
                    install(v, battery, clock);
                }
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) scanBars(g.getChildAt(i), depth + 1);
        }
    }

    /**
     * 每一帧（preDraw）做三件事：跟旁边文字同步字号/颜色/透明度、按右侧图标区重新对齐、必要时改文字。
     * 文字内容读系统属性较贵，按 400 毫秒节流；位置与颜色每帧都同步，所以没有可观感的延迟。
     */
    private static final class Sync implements ViewTreeObserver.OnPreDrawListener, Runnable {
        /** 承载文字的 FrameLayout：桌面那条就是状态栏本身，锁屏那条是套上去的透明层 */
        private final View host;
        /** 真正的状态栏容器，用来找右侧图标 */
        private final View bar;
        private final View battery;
        private final TextView clock;
        private final TextView tv;
        private final Handler h = new Handler(Looper.getMainLooper());
        private long lastText;
        private String lastSig = "";

        Sync(View host, View bar, View battery, TextView clock, TextView tv) {
            this.host = host;
            this.bar = bar;
            this.battery = battery;
            this.clock = clock;
            this.tv = tv;
        }

        void startTick() {
            h.postDelayed(this, 300);
        }

        @Override
        public boolean onPreDraw() {
            try {
                if (tv.getParent() == null) return true;
                syncStyle();
                syncPosition();
                if (DEBUG && !dumped && bar.getWidth() > 0) {
                    dumped = true;
                    XposedBridge.log("[m500rate] 根=" + tv.getRootView().getClass().getName());
                    dumpTree(tv.getRootView(), 0);
                }
            } catch (Throwable ignored) {
            }
            return true;
        }

        private boolean dumped;
        private int treeLines;

        private void dumpTree(View v, int depth) {
            if (depth > 14 || treeLines > 160) return;
            treeLines++;
            String id = "";
            try {
                if (v.getId() != View.NO_ID) {
                    id = "[" + v.getResources().getResourceEntryName(v.getId()) + "]";
                }
            } catch (Throwable ignored) {
            }
            int[] loc = new int[2];
            v.getLocationOnScreen(loc);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < depth; i++) sb.append('.');
            sb.append(v.getClass().getSimpleName()).append(id).append(' ')
                    .append(v.getWidth()).append('x').append(v.getHeight())
                    .append(" @").append(v.getLeft()).append(',').append(v.getTop())
                    .append(" abs=").append(loc[0]).append(',').append(loc[1])
                    .append(v.getVisibility() == View.VISIBLE ? "" : " inv")
                    .append(v.getAlpha() < 1f ? (" a=" + v.getAlpha()) : "");
            XposedBridge.log("[m500rate] 树 " + sb);
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) dumpTree(g.getChildAt(i), depth + 1);
            }
        }

        @Override
        public void run() {
            try {
                updateText();
            } catch (Throwable ignored) {
            }
            h.postDelayed(this, 400);
        }

        private static long sLockCheck;
        private static boolean sLocked;

        /** 是否处于锁屏（500 毫秒缓存，不必每帧都问系统） */
        private boolean isLocked() {
            long now = android.os.SystemClock.uptimeMillis();
            if (now - sLockCheck > 500) {
                sLockCheck = now;
                try {
                    android.app.KeyguardManager km = (android.app.KeyguardManager)
                            tv.getContext().getSystemService(android.content.Context.KEYGUARD_SERVICE);
                    sLocked = km != null && km.isKeyguardLocked();
                } catch (Throwable ignored) {
                }
            }
            return sLocked;
        }

        private TextView refText() {            TextView t = battery != null ? batteryPercentText(battery) : null;
            if (t != null && t.getTextSize() > 0) return t;
            return clock != null ? clock : tv;
        }

        private void syncStyle() {
            TextView ref = refText();
            if (ref == tv) return;
            float size = ref.getTextSize();
            if (size > 0 && tv.getTextSize() != size) tv.setTextSize(0, size);
            Typeface tf = ref.getTypeface();
            if (tf != null && tf != tv.getTypeface()) tv.setTypeface(tf);
            int color = ref.getCurrentTextColor();
            if (tv.getCurrentTextColor() != color) tv.setTextColor(color);
            float a = ref.getAlpha();
            if (tv.getAlpha() != a) tv.setAlpha(a);
        }

        private void syncPosition() {
            int bw = host.getWidth();
            if (bw <= 0) return;

            ViewGroup.LayoutParams raw = tv.getLayoutParams();
            if (!(raw instanceof FrameLayout.LayoutParams)) return;
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) raw;

            // 基准：状态图标容器（StatusIconContainer）的左边缘和垂直中线。
            // 逐个挑图标会被透明占位图标带偏，容器本身最稳。
            View anchor = findIconContainer(bar);
            if (anchor == null) anchor = rightClusterView(bar, tv);
            View vref = anchor != null ? anchor : battery;

            int margin = lp.rightMargin;
            int top = lp.topMargin;

            // 两条状态栏（桌面 / 锁屏）的内边距和窗口位置都不一样，所以一律用“屏幕坐标”换算，
            // 不推算层级：图标在屏幕上的位置减去载体在屏幕上的位置，就是它在载体内的真实位置。
            int myH = tv.getMeasuredHeight();
            int myW = tv.getMeasuredWidth();
            if (vref != null && myH > 0 && myW > 0) {
                int[] hostLoc = new int[2];
                int[] aLoc = new int[2];
                host.getLocationOnScreen(hostLoc);
                vref.getLocationOnScreen(aLoc);
                if (aLoc[1] > hostLoc[1] - 4 && aLoc[0] > hostLoc[0]) {
                    int targetTop = aLoc[1] - hostLoc[1] - host.getPaddingTop()
                            + (vref.getHeight() - myH) / 2;
                    // 边距是相对“内容区”算的，所以要减掉载体自己的左右内边距（桌面那条左右各有十几像素）
                    int targetRightEdge = aLoc[0] - hostLoc[0] - host.getPaddingLeft() - dp(tv, 6);
                    top = Math.max(0, targetTop);
                    margin = Math.max(0, host.getWidth() - host.getPaddingRight() - targetRightEdge);
                }
            }

            // 透明度跟着旁边图标走
            float a = vref == null ? 1f : vref.getAlpha();
            Object vp = vref == null ? null : vref.getParent();
            if (vp instanceof View) a = Math.min(a, ((View) vp).getAlpha());

            // v2.1：桌面那条交给海贝官方控件，本模块只在锁屏那条上显示；
            // 同时在锁屏时把官方控件透明掉，否则它会从下面那条透上来、贴在锁屏最顶端。
            // 桌面那条和锁屏那条会同时存在（锁屏那条背景透明，会露出下面那条）。
            boolean selfKeyguard = bar.getClass().getSimpleName().contains("Keyguard");
            boolean locked = isLocked();
            if (!selfKeyguard || !locked) a = 0f;
            if (tv.getAlpha() != a) tv.setAlpha(a);
            setVendorTextHidden(locked);

            if (lp.rightMargin != margin || lp.topMargin != top) {
                lp.rightMargin = margin;
                lp.topMargin = top;
                tv.setLayoutParams(lp);
            }

            // 诊断用：值变化时打一行几何数据，确认锁屏/桌面各处在什么位置
            if (DEBUG) {
                int[] dbgA = new int[2];
                int[] dbgA2 = new int[2];
                int[] dbgT = new int[2];
                if (vref != null) {
                    vref.getLocationOnScreen(dbgA);
                    dbgA2[0] = dbgA[0];
                }
                tv.getLocationOnScreen(dbgT);
                String sig = "bar=" + bar.getClass().getSimpleName()
                        + " barH=" + bar.getHeight() + " hostW=" + host.getWidth()
                        + " anchor=" + (anchor == null ? "无" : anchor.getClass().getSimpleName())
                        + " anchorAbsY=" + (vref == null ? -1 : dbgA[1])
                        + " anchorAbsX=" + (vref == null ? -1 : dbgA2[0]) + " anchorH=" + (vref == null ? -1 : vref.getHeight())
                        + " tvAbsX=" + dbgT[0] + " tvAbsY=" + dbgT[1]
                        + " tvL=" + tv.getLeft() + " tvR=" + tv.getRight()
                        + " tvW=" + myW + " myH=" + myH + " 本栏文字数=" + countTagged(bar)
                        + " top=" + top + " right=" + margin + " a=" + tv.getAlpha();
                if (!sig.equals(lastSig)) {
                    lastSig = sig;
                    XposedBridge.log("[m500rate] 几何 " + sig);
                }
            }
        }

        /** 某个视图相对状态栏容器的左边距 */
        private int absLeftOf(View v) {
            int x = 0;
            View cur = v;
            for (int i = 0; i < 16 && cur != null && cur != bar; i++) {
                x += cur.getLeft() - cur.getScrollX();
                Object p = cur.getParent();
                cur = (p instanceof View) ? (View) p : null;
            }
            return x;
        }

        /** 某个视图相对状态栏容器的上边距 */
        private int absTopOf(View v) {
            int y = 0;
            View cur = v;
            for (int i = 0; i < 16 && cur != null && cur != bar; i++) {
                y += cur.getTop();
                Object p = cur.getParent();
                cur = (p instanceof View) ? (View) p : null;
            }
            return y;
        }

        private void updateText() {
            // 主数据源是厂商属性（Hz），格式与官方控件一字不差；没有它才退回 debug.m500.sr
            String sr = label(prop("vendor.audio.hiby.hw.sample_rate", ""));
            if (sr.length() == 0) sr = upperK(prop("debug.m500.sr", ""));
            if (sr == null) sr = "";
            CharSequence cur = tv.getText();
            if (sr.length() == 0) {
                if (tv.getVisibility() != View.GONE) tv.setVisibility(View.GONE);
                return;
            }
            if (!sr.equals(String.valueOf(cur))) {
                tv.setText(sr);
                if (tv.getVisibility() != View.VISIBLE) tv.setVisibility(View.VISIBLE);
                final String s = sr;
                tv.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        String mode = prop("debug.m500.srmode", "");
                        String th = prop("debug.m500.srthread", "");
                        String cn = "未知";
                        if ("direct".equals(mode)) cn = "直通";
                        else if ("mixer".equals(mode)) cn = "混音";
                        StringBuilder sb = new StringBuilder(s).append(" · ").append(cn);
                        if (th != null && th.length() > 0) sb.append(" · ").append(th);
                        Toast.makeText(v.getContext(), sb.toString(), Toast.LENGTH_SHORT).show();
                    }
                });
            }
        }
    }

    /** 右侧图标区最左边那个可见元素（相对状态栏），排除我们自己；返回 null 表示右半区没有可见元素 */
    /** 数一下这条栏里我们插了几份文字（排查重复插入用） */
    private static int countTagged(View v) {
        int n = TAGV.equals(v.getTag()) ? 1 : 0;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) n += countTagged(g.getChildAt(i));
        }
        return n;
    }

    /** 找状态图标容器：所有状态图标都排在它里面，它的左边缘就是图标区的起点 */    private static View findIconContainer(View v) {
        if (v == null) return null;
        String cn = v.getClass().getSimpleName();
        if (cn.equals("StatusIconContainer") && v.getWidth() > 0 && v.getHeight() > 0
                && v.getVisibility() == View.VISIBLE) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = findIconContainer(g.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }

    private static View rightClusterView(View bar, View self) {
        View[] best = new View[]{null};
        int[] bestLeft = new int[]{bar.getWidth()};
        walkRight(bar, bar, bar.getWidth() / 2, best, bestLeft, self, 0, true);
        if (best[0] == null) {
            bestLeft[0] = bar.getWidth();
            walkRight(bar, bar, bar.getWidth() / 2, best, bestLeft, self, 0, false);
        }
        return best[0];
    }

    /** 只认真正的状态图标（耳机、信号、电池…），避免选到图标区左边那些小控件 */
    private static boolean isStatusIcon(View v) {
        String cn = v.getClass().getSimpleName();
        return cn.startsWith("StatusBarIconView") || cn.contains("ModernStatusBar") || cn.contains("Battery");
    }

    private static void walkRight(View root, View v, int mid, View[] best, int[] bestLeft, View self, int offsetX, boolean strict) {
        // 只认真正占地方的可见视图：图标容器里有一堆 0×0 的占位 ImageView，选中它们会把文字顶到最上面；
        // 整条栏一样高的容器（system_icons / statusIcons）也不能当基准，它们的“中线”不是图标的中线
        if (v != self && v.getVisibility() == View.VISIBLE && v.getWidth() > 0 && v.getHeight() > 0
                && v.getHeight() < root.getHeight() && (!strict || isStatusIcon(v))) {
            int left = offsetX + v.getLeft() - v.getScrollX();
            if (left > mid && left < bestLeft[0]) {
                bestLeft[0] = left;
                best[0] = v;
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View c = g.getChildAt(i);
                walkRight(root, c, mid, best, bestLeft, self, offsetX + v.getLeft() - v.getScrollX(), strict);
            }
        }
    }

    private static int dp(View v, int value) {
        return Math.round(value * v.getContext().getResources().getDisplayMetrics().density);
    }

    /** 单帧最多补 40px，避免异常几何把文字一步甩飞 */
    private static int clamp(int v) {
        return v > 40 ? 40 : (v < -40 ? -40 : v);
    }

    /** 官方格式：44100→44.1K、88200→88.2K、48000→48K、96000→96K、192000→192K、22050→22K */
    private static String label(String hzStr) {
        int hz = 0;
        try {
            hz = Integer.parseInt(String.valueOf(hzStr).trim());
        } catch (Throwable ignored) {
        }
        if (hz <= 0) return "";
        if (hz % 1000 == 0) return (hz / 1000) + "K";
        if (hz % 100 == 0) return String.format(java.util.Locale.US, "%.1fK", hz / 1000.0);
        return (hz / 1000) + "K";
    }

    private static String upperK(String s) {
        return s == null ? "" : s.replace('k', 'K');
    }

    private static View sVendorText;
    private static long sVendorCheck;

    /** 锁屏时把官方采样率控件透明掉，解锁后恢复，避免锁屏上出现两行采样率 */
    private static void setVendorTextHidden(boolean hidden) {
        long now = android.os.SystemClock.uptimeMillis();
        if (sVendorText == null || now - sVendorCheck > 2000) {
            sVendorCheck = now;
            sVendorText = findVendorText();
        }
        View v = sVendorText;
        if (v == null) return;
        try {
            float want = hidden ? 0f : 1f;
            if (v.getAlpha() != want) v.setAlpha(want);
        } catch (Throwable ignored) {
        }
    }

    private static View findVendorText() {
        try {
            Class<?> wmg = Class.forName("android.view.WindowManagerGlobal");
            Object inst = wmg.getMethod("getInstance").invoke(null);
            Field f = wmg.getDeclaredField("mViews");
            f.setAccessible(true);
            List<?> views = (List<?>) f.get(inst);
            if (views != null) {
                for (Object o : views.toArray()) {
                    if (o instanceof View) {
                        View r = findVendorText((View) o, 0);
                        if (r != null) return r;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static View findVendorText(View v, int depth) {
        if (depth > 20) return null;
        if ("SamplingText".equals(v.getClass().getSimpleName())) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = findVendorText(g.getChildAt(i), depth + 1);
                if (r != null) return r;
            }
        }
        return null;
    }

    private static String prop(String key, String def) {
        try {
            if (sPropGet == null) {
                Class<?> c = Class.forName("android.os.SystemProperties");
                sPropGet = c.getMethod("get", String.class, String.class);
            }
            Object r = sPropGet.invoke(null, key, def);
            return r == null ? def : String.valueOf(r);
        } catch (Throwable t) {
            return def;
        }
    }
}
