package com.kingtaooooo.stayonoff;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.content.res.Configuration;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

public class MainActivity extends Activity {

    static final String KEY = "stay_on_while_plugged_in";
    static final int ON = 15;
    static final int OFF = 0;

    private static final int C_MIKU = 0xFF39C5BB;
    private static final int C_MIKU_DIM = 0xFF7FC8C2;
    private static final int C_PINK = 0xFFE12885;

    private MikuSwitch sw;
    private TextView title;
    private boolean binding = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        // 状态栏/导航栏透明并让背景铺到栏下，避免横屏时顶部出现一条纯黑硬边
        getWindow().setStatusBarColor(0x00000000);
        getWindow().setNavigationBarColor(0x00000000);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);

        FrameLayout root = new FrameLayout(this);
        root.addView(new Backdrop(this), new FrameLayout.LayoutParams(-1, -1));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        int px = dp(30);
        FrameLayout.LayoutParams colLp = new FrameLayout.LayoutParams(-1, -2);
        boolean land = getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        if (land) {
            int wpx = getResources().getDisplayMetrics().widthPixels;
            col.setPadding(dp(40), dp(6), (int) (wpx * 0.40f), dp(6));
            colLp.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        } else {
            col.setPadding(px, px, px, px);
            colLp.gravity = Gravity.CENTER;
        }
        root.addView(col, colLp);

        TextView kicker = text("HATSUNE MIKU EDITION", 10, C_PINK);
        kicker.setLetterSpacing(0.3f);
        kicker.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(kicker, lp(0, dp(12)));

        title = text("插电常亮", 32, C_MIKU);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(dp(30), dp(10), dp(30), dp(10));
        title.setShadowLayer(dp(12), 0, 0, 0x6639C5BB);
        col.addView(title, lp(0, dp(8)));

        TextView sub = text("充电时屏幕是否保持点亮", 13, 0xFF9CBCBF);
        col.addView(sub, lp(0, dp(34)));

        sw = new MikuSwitch(this);
        col.addView(sw, lp(dp(8), dp(4)));

        TextView desc = text("开启：插电后屏幕不再自动熄灭\n关闭：插电也按正常的 60 秒息屏", 12, 0xFF86A9AE);
        desc.setGravity(Gravity.CENTER);
        desc.setLineSpacing(dp(5), 1f);
        col.addView(desc, lp(0, dp(36)));

        TextView foot = text("下拉通知栏 → 编辑磁贴 → 添加「插电常亮」", 11, 0xFF72959B);
        foot.setGravity(Gravity.CENTER);
        col.addView(foot, lp(0, 0));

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

        sw.setOnCheckedChangeListener(new MikuSwitch.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(boolean checked) {
                if (binding) return;
                apply(checked);
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private int current() {
        return Settings.Global.getInt(getContentResolver(), KEY, ON);
    }

    private void refresh() {
        int v = current();
        boolean on = v != 0;
        binding = true;
        sw.setChecked(on, false);
        binding = false;
        paintState(on, v);
    }

    /** 大字随状态切换：开 = 插电常亮（亮青发光），关 = 正常息屏（柔青弱光） */
    private void paintState(boolean on, int value) {
        title.setText(on ? "插电常亮" : "正常息屏");
        title.setTextColor(on ? C_MIKU : C_MIKU_DIM);
        title.setShadowLayer(on ? dp(12) : dp(7), 0, 0, on ? 0x6639C5BB : 0x3339C5BB);
    }

    private void apply(final boolean on) {
        final int v = on ? ON : OFF;
        sw.setEnabled(false);
        new Thread(new Runnable() {
            @Override
            public void run() {
                final boolean ok = write(v);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        sw.setEnabled(true);
                        if (ok) {
                            refresh();
                        } else {
                            binding = true;
                            sw.setChecked(!on, true);
                            binding = false;
                            title.setText("修改失败");
                            title.setTextColor(0xFFE12885);
                            title.setShadowLayer(dp(7), 0, 0, 0x33E12885);
                        }
                    }
                });
            }
        }).start();
    }

    private boolean write(int v) {
        if (putInt(v)) return true;
        return su("settings put global " + KEY + " " + v);
    }

    private boolean putInt(int v) {
        try {
            Settings.Global.putInt(getContentResolver(), KEY, v);
            return current() == v;
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean su(String cmd) {
        if (suExec(new String[]{"su", "-c", cmd})) return true;
        return suExec(new String[]{"/system/bin/sh", "-c", "su -c \"" + cmd + "\""});
    }

    /**
     * 带 3 秒超时的 su 调用：没有授权时 su 会一直挂着等弹窗，
     * 老写法 waitFor() 无超时会把后台线程永久挂住，界面就一直"点了没反应"。
     */
    private static boolean suExec(String[] argv) {
        Process pr = null;
        try {
            pr = Runtime.getRuntime().exec(argv);
            if (pr.waitFor(3000, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                return pr.exitValue() == 0;
            }
        } catch (Throwable ignored) {
        } finally {
            if (pr != null) {
                try {
                    pr.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
        return false;
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private LinearLayout.LayoutParams lp(int top, int bottom) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = top;
        lp.bottomMargin = bottom;
        return lp;
    }

    /** 背景：竖屏用开机欢迎画面那张线稿初音整页铺满；横屏用预排版好的横版壁纸 */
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



