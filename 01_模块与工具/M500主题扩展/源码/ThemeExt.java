package com.kingtaooooo.m500theme;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ContentResolver;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsetsController;
import android.widget.ImageView;
import android.widget.TextView;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 设备主题扩展：在「设备主题」里增加一个可选主题，并负责该主题在设置界面里的视觉呈现。
 * 只改运行时视图，不改任何 APK、不动签名、可随时卸载。
 */
public class ThemeExt implements IXposedHookLoadPackage {

    private static final String PKG = "com.android.settings";
    private static final String KEY_THEME = "device_theme";
    private static final String KEY_EXT = "miku_ext_theme";
    private static final String EXT_NEON = "neon";

    private static final String THEME_ORIGINAL = "original";
    private static final String THEME_MIKU = "miku";

    static final int COLOR_INK = 0xFF06222A;
    static final int COLOR_MIKU = 0xFF39C5BB;
    static final int COLOR_MIKU_LIGHT = 0xFF7FF2E4;
    static final int COLOR_PINK = 0xFFE12885;
    static final int COLOR_TEXT = 0xFFE6FFFB;
    static final int COLOR_SECTION = 0xFF5FE8DC;

    private static Dialog sDialog;
    private static long sLastApply;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!PKG.equals(lpparam.packageName)) return;
        try {
            hookThemeEntry(lpparam);
        } catch (Throwable t) {
            XposedBridge.log("[M500Theme] hookThemeEntry fail: " + t);
        }
        try {
            hookActivity(lpparam);
        } catch (Throwable t) {
            XposedBridge.log("[M500Theme] hookActivity fail: " + t);
        }
        XposedBridge.log("[M500Theme] loaded in " + lpparam.processName);
    }

    /* ---------------- 主题入口 ---------------- */

    private void hookThemeEntry(XC_LoadPackage.LoadPackageParam lpparam) {
        XC_MethodHook click = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                Object pref = param.thisObject;
                if (pref == null) return;
                String key;
                try {
                    key = (String) XposedHelpers.callMethod(pref, "getKey");
                } catch (Throwable t) {
                    return;
                }
                if (!KEY_THEME.equals(key)) return;
                XposedBridge.log("[M500Theme] intercept click: " + pref.getClass().getName()
                        + " key=" + key);
                param.setResult(null);
                try {
                    showThemeDialog(pref);
                } catch (Throwable t) {
                    XposedBridge.log("[M500Theme] dialog fail: " + t);
                }
            }
        };

        String[] classes = new String[]{
                "com.android.settings.DeviceThemeListPreference",
                "androidx.preference.ListPreference",
                "androidx.preference.DialogPreference",
                "androidx.preference.Preference"
        };
        for (String cn : classes) {
            Class<?> clz = XposedHelpers.findClassIfExists(cn, lpparam.classLoader);
            if (clz == null) {
                XposedBridge.log("[M500Theme] class missing: " + cn);
                continue;
            }
            boolean ok = hookAllLogged(clz, "onClick", click);
            ok |= hookAllLogged(clz, "performClick", click);
            XposedBridge.log("[M500Theme] hook " + cn + " -> " + ok);
        }

        // 页面出现后同步一次摘要文字
        Class<?> prefClz = XposedHelpers.findClassIfExists(
                "androidx.preference.Preference", lpparam.classLoader);
        if (prefClz != null) {
            XC_MethodHook attach = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object pref = param.thisObject;
                    try {
                        String key = (String) XposedHelpers.callMethod(pref, "getKey");
                        if (!KEY_THEME.equals(key)) return;
                        Context ctx = (Context) XposedHelpers.callMethod(pref, "getContext");
                        String ext = Settings.Global.getString(ctx.getContentResolver(), KEY_EXT);
                        if (EXT_NEON.equals(ext)) {
                            XposedHelpers.callMethod(pref, "setSummary", "初音未来 · 霓虹");
                        }
                    } catch (Throwable ignored) {
                    }
                }
            };
            hookAllQuiet(prefClz, "onAttached", attach);
        }
    }

    private static void hookAllQuiet(Class<?> clz, String name, XC_MethodHook hook) {
        try {
            XposedBridge.hookAllMethods(clz, name, hook);
        } catch (Throwable ignored) {
        }
    }

    private static boolean hookAllLogged(Class<?> clz, String name, XC_MethodHook hook) {
        try {
            java.util.Set<XC_MethodHook.Unhook> s = XposedBridge.hookAllMethods(clz, name, hook);
            return s != null && !s.isEmpty();
        } catch (Throwable t) {
            return false;
        }
    }

    private void showThemeDialog(Object pref) {
        final Context ctx = (Context) XposedHelpers.callMethod(pref, "getContext");
        if (sDialog != null && sDialog.isShowing()) return;

        final String[] names = {"原生主题", "初音未来主题", "初音未来 · 霓虹"};
        int checked = readThemeIndex(ctx);

        AlertDialog.Builder builder = newBuilder(ctx);
        builder.setTitle("设备主题");
        builder.setSingleChoiceItems(names, checked, new android.content.DialogInterface.OnClickListener() {
            @Override
            public void onClick(android.content.DialogInterface d, int which) {
                d.dismiss();
                onPickTheme(pref, ctx, which, names[which]);
            }
        });
        sDialog = builder.create();
        sDialog.show();
    }

    private static AlertDialog.Builder newBuilder(Context ctx) {
        try {
            Class<?> clz = Class.forName("com.google.android.material.dialog.MaterialAlertDialogBuilder",
                    false, ctx.getClassLoader());
            Object o = clz.getConstructor(Context.class).newInstance(ctx);
            return (AlertDialog.Builder) o;
        } catch (Throwable t) {
            return new AlertDialog.Builder(ctx);
        }
    }

    private static int readThemeIndex(Context ctx) {
        ContentResolver cr = ctx.getContentResolver();
        String theme = Settings.Global.getString(cr, KEY_THEME);
        String ext = Settings.Global.getString(cr, KEY_EXT);
        if (EXT_NEON.equals(ext) && THEME_MIKU.equals(theme)) return 2;
        if (THEME_ORIGINAL.equals(theme)) return 0;
        return 1;
    }

    private static void onPickTheme(Object pref, Context ctx, int which, String label) {
        ContentResolver cr = ctx.getContentResolver();
        try {
            if (which == 0) {
                Settings.Global.putString(cr, KEY_THEME, THEME_ORIGINAL);
                Settings.Global.putString(cr, KEY_EXT, "");
            } else if (which == 1) {
                Settings.Global.putString(cr, KEY_THEME, THEME_MIKU);
                Settings.Global.putString(cr, KEY_EXT, "");
            } else {
                Settings.Global.putString(cr, KEY_THEME, THEME_MIKU);
                Settings.Global.putString(cr, KEY_EXT, EXT_NEON);
            }
        } catch (Throwable t) {
            XposedBridge.log("[M500Theme] put fail: " + t);
        }
        try {
            XposedHelpers.callMethod(pref, "setSummary", which == 2 ? "初音未来 · 霓虹" : label);
        } catch (Throwable ignored) {
        }
        Activity act = findActivity(ctx);
        if (act != null) {
            applyToActivity(act, true);
        }
    }

    /* ---------------- 视觉应用 ---------------- */

    private void hookActivity(XC_LoadPackage.LoadPackageParam lpparam) {
        XC_MethodHook onCreate = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!(param.thisObject instanceof Activity)) return;
                final Activity a = (Activity) param.thisObject;
                View decor = a.getWindow().getDecorView();
                decor.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        applyToActivity(a, false);
                    }
                }, 260);
                decor.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        applyToActivity(a, false);
                    }
                }, 900);
            }
        };
        XC_MethodHook onResume = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!(param.thisObject instanceof Activity)) return;
                final Activity a = (Activity) param.thisObject;
                a.getWindow().getDecorView().postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        applyToActivity(a, false);
                    }
                }, 200);
            }
        };
        try {
            XposedBridge.hookAllMethods(Activity.class, "onCreate", onCreate);
            XposedBridge.hookAllMethods(Activity.class, "onResume", onResume);
        } catch (Throwable t) {
            XposedBridge.log("[M500Theme] activity hook fail: " + t);
        }
    }

    static boolean isNeonOn(Context ctx) {
        try {
            ContentResolver cr = ctx.getContentResolver();
            String ext = Settings.Global.getString(cr, KEY_EXT);
            String theme = Settings.Global.getString(cr, KEY_THEME);
            return EXT_NEON.equals(ext) && THEME_MIKU.equals(theme);
        } catch (Throwable t) {
            return false;
        }
    }

    static void applyToActivity(Activity a, boolean force) {
        if (a == null || a.isFinishing()) return;
        long now = System.currentTimeMillis();
        if (!force && now - sLastApply < 200) return;
        sLastApply = now;
        try {
            Window w = a.getWindow();
            View decor = w.getDecorView();
            View root = decor.findViewById(android.R.id.content);
            if (root == null) return;

            if (!isNeonOn(a)) {
                restore(a, w, root);
                return;
            }

            w.setStatusBarColor(COLOR_INK);
            w.setNavigationBarColor(COLOR_INK);
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                WindowInsetsController ic = w.getInsetsController();
                if (ic != null) {
                    ic.setSystemBarsAppearance(0,
                            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
                }
            }

            if (root.getTag() == null) {
                root.setTag(root.getBackground());
            }
            root.setBackground(new MikuBg());
            clearDarkBackgrounds((ViewGroup) root);
            walk(root);
        } catch (Throwable t) {
            XposedBridge.log("[M500Theme] apply fail: " + t);
        }
    }

    private static void restore(Activity a, Window w, View root) {
        try {
            Object tag = root.getTag();
            if (tag instanceof Drawable) {
                root.setBackground((Drawable) tag);
                root.setTag(null);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void clearDarkBackgrounds(ViewGroup g) {
        int n = g.getChildCount();
        for (int i = 0; i < n; i++) {
            View c = g.getChildAt(i);
            Drawable bg = c.getBackground();
            if (bg instanceof ColorDrawable) {
                int color = ((ColorDrawable) bg).getColor();
                if (Color.alpha(color) > 200 && luminance(color) < 0x22) {
                    c.setBackground(null);
                }
            }
            if (c instanceof ViewGroup) clearDarkBackgrounds((ViewGroup) c);
        }
    }

    private static int luminance(int c) {
        int r = (c >> 16) & 0xFF, gg = (c >> 8) & 0xFF, b = c & 0xFF;
        return (r * 30 + gg * 59 + b * 11) / 100;
    }

    private static void walk(View v) {
        String cn = v.getClass().getName();
        if (cn.endsWith("Switch") || cn.endsWith("SwitchCompat") || cn.contains("Switch")) {
            tintSwitch(v);
        } else if (v instanceof ImageView) {
            tintIcon((ImageView) v);
        } else if (v instanceof TextView) {
            recolor((TextView) v);
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            int n = g.getChildCount();
            for (int i = 0; i < n; i++) walk(g.getChildAt(i));
        }
    }

    private static void tintSwitch(View v) {
        try {
            int[][] states = new int[][]{
                    new int[]{android.R.attr.state_checked},
                    new int[]{-android.R.attr.state_checked}
            };
            ColorStateList track = new ColorStateList(states, new int[]{0xFF2FB3A8, 0xFF12333A});
            XposedHelpers.callMethod(v, "setTrackTintList", track);
            XposedHelpers.callMethod(v, "setThumbTintList", ColorStateList.valueOf(COLOR_TEXT));
        } catch (Throwable ignored) {
        }
    }

    private static void tintIcon(ImageView iv) {
        try {
            Drawable d = iv.getDrawable();
            if (d == null) return;
            Drawable m = d.mutate();
            m.setTint(COLOR_MIKU);
        } catch (Throwable ignored) {
        }
    }

    private static void recolor(TextView tv) {
        int c = tv.getCurrentTextColor();
        if (isAccentGreen(c)) {
            tv.setTextColor(COLOR_SECTION);
        }
    }

    private static boolean isAccentGreen(int c) {
        int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
        return g > 120 && g > r + 25 && g >= b - 8;
    }

    /* ---------------- 背景 ---------------- */

    static class MikuBg extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private Shader base;
        private Shader glow;
        private Shader pink;
        private int w, h;

        private void build(int width, int height) {
            if (width == w && height == h && base != null) return;
            w = width; h = height;
            base = new LinearGradient(0, 0, 0, height,
                    new int[]{0xFF0C2B34, 0xFF08202A, 0xFF05161D},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
            glow = new RadialGradient(width * 0.5f, -height * 0.08f, height * 0.72f,
                    new int[]{0x5539C5BB, 0x0006222A}, new float[]{0f, 1f}, Shader.TileMode.CLAMP);
            pink = new RadialGradient(width * 0.92f, height * 1.02f, height * 0.45f,
                    new int[]{0x22E12885, 0x0006222A}, new float[]{0f, 1f}, Shader.TileMode.CLAMP);
        }

        @Override
        public void draw(Canvas canvas) {
            android.graphics.Rect b = getBounds();
            build(b.width(), b.height());
            paint.setShader(base);
            canvas.drawRect(b, paint);
            paint.setShader(glow);
            canvas.drawRect(b, paint);
            paint.setShader(pink);
            canvas.drawRect(b, paint);
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(android.graphics.ColorFilter cf) {
            paint.setColorFilter(cf);
        }

        @Override
        public int getOpacity() {
            return android.graphics.PixelFormat.OPAQUE;
        }
    }

    /* ---------------- 工具 ---------------- */

    static Activity findActivity(Context ctx) {
        Context c = ctx;
        while (c instanceof ContextWrapper) {
            if (c instanceof Activity) return (Activity) c;
            c = ((ContextWrapper) c).getBaseContext();
        }
        return null;
    }
}
