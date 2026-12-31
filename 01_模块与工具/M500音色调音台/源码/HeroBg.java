package com.kingtaooooo.m500sound;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Matrix;
import android.graphics.SweepGradient;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.view.animation.LinearInterpolator;

/**
 * 「纯净 HIFI」专用背景：脉动霓虹外光 + 旋转虚线光环 + 青粉对角渐变
 * + 极光片 + 45°斜纹 + 三道扫光 + 玻璃顶边 + 呼吸描边 + 带光晕指示灯。
 * 作者：KingTaooooo
 */
public class HeroBg extends Drawable {

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path pp = new Path();
    private float d = 2f;
    private boolean on = false;
    private float phase = 0f;
    private ValueAnimator anim;

    private static final int CY = 0xFF39C5BB;   // 初音青
    private static final int CY_HI = 0xFF6BEEE0;
    private static final int PK = 0xFFE12885;   // 初音粉
    private static final int PK_HI = 0xFFF45CB0;

    public void setDensity(float density) {
        d = density;
    }

    public void setOn(boolean v) {
        if (on == v) return;
        on = v;
        if (on) start(); else stop();
        invalidateSelf();
    }

    public void stop() {
        if (anim != null) {
            anim.cancel();
            anim = null;
        }
    }

    private void start() {
        if (anim != null) return;
        anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(2600);
        anim.setRepeatCount(ValueAnimator.INFINITE);
        anim.setInterpolator(new LinearInterpolator());
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            public void onAnimationUpdate(ValueAnimator a) {
                phase = (Float) a.getAnimatedValue();
                invalidateSelf();
            }
        });
        anim.start();
    }

    private float dp(float v) {
        return v * d;
    }

    private static int mix(int a, int b, float t) {
        float u = 1f - t;
        int A = (int) (((a >> 24) & 0xFF) * u + ((b >> 24) & 0xFF) * t);
        int R = (int) (((a >> 16) & 0xFF) * u + ((b >> 16) & 0xFF) * t);
        int G = (int) (((a >> 8) & 0xFF) * u + ((b >> 8) & 0xFF) * t);
        int B = (int) ((a & 0xFF) * u + (b & 0xFF) * t);
        return (A << 24) | (R << 16) | (G << 8) | B;
    }

    private static int withAlpha(int color, float k) {
        int a = (int) (((color >> 24) & 0xFF) * k);
        if (a < 0) a = 0;
        if (a > 255) a = 255;
        return (a << 24) | (color & 0x00FFFFFF);
    }

    @Override
    public void draw(Canvas c) {
        RectF b = new RectF(getBounds());
        if (b.width() <= 0 || b.height() <= 0) return;
        float rad = dp(21);

        // 呼吸系数：两个周期，0.72 ~ 1.0
        float br = 0.72f + 0.28f * (float) Math.sin(phase * 4.0 * Math.PI);

        // 1) 脉动霓虹外光（青粉交替四层）
        p.setStyle(Paint.Style.STROKE);
        p.setShader(null);
        p.setPathEffect(null);
        for (int k = 4; k >= 1; k--) {
            float grow = dp(1.8f * k);
            p.setStrokeWidth(dp(1.9f));
            if (on) {
                int base = (k == 1 || k == 3) ? 0xFF39C5BB : 0xFFE12885;
                int alpha = k == 1 ? 0x86 : (k == 2 ? 0x52 : (k == 3 ? 0x34 : 0x1C));
                p.setColor(withAlpha(base, alpha / 255f * br));
            } else {
                p.setColor(k == 1 ? 0x2E39C5BB : 0x1039C5BB);
            }
            RectF o = new RectF(b.left + grow, b.top + grow, b.right - grow, b.bottom - grow);
            c.drawRoundRect(o, rad + grow, rad + grow, p);
        }

        RectF in = new RectF(b.left + dp(2), b.top + dp(2), b.right - dp(2), b.bottom - dp(2));
        float irad = rad - dp(1);
        Path clip = new Path();
        clip.addRoundRect(in, irad, irad, Path.Direction.CW);

        // 2) 绕圈跑的弧形光（青、粉两段弧反向环绕，比虚线干净）
        if (on) {
            float cx = in.centerX();
            float cy = in.centerY();
            for (int i = 0; i < 2; i++) {
                float grow = dp(2.4f + i * 2.0f);
                RectF o = new RectF(in.left - grow, in.top - grow, in.right + grow, in.bottom + grow);
                pp.reset();
                pp.addRoundRect(o, irad + grow, irad + grow, Path.Direction.CW);
                SweepGradient sg = new SweepGradient(cx, cy,
                        new int[]{0x00FFFFFF, i == 0 ? 0xC8F45CB0 : 0xA86BEEE0,
                                0x00FFFFFF, 0x00FFFFFF},
                        new float[]{i == 0 ? 0f : 0.5f, i == 0 ? 0.14f : 0.64f, i == 0 ? 0.46f : 0.96f, 1f});
                Matrix mx = new Matrix();
                mx.setRotate((i == 0 ? phase : -phase) * 360f, cx, cy);
                sg.setLocalMatrix(mx);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(dp(i == 0 ? 1.8f : 1.2f));
                p.setAlpha(255); p.setShader(sg);
                c.drawPath(pp, p);
                p.setShader(null);
            }
        }

        p.setStyle(Paint.Style.FILL);
        if (on) {
            // 3) 青 → 亮青 → 粉 → 亮粉 对角渐变实心
            p.setAlpha(255); p.setShader(new LinearGradient(in.left, in.top, in.right, in.bottom,
                    new int[]{0xFF6BEEE0, 0xFF33C2B6, 0xFFDF2E8E, 0xFFF45CB0},
                    new float[]{0f, 0.30f, 0.56f, 1f}, Shader.TileMode.CLAMP));
            c.drawRoundRect(in, irad, irad, p);
            p.setShader(null);

            c.save();
            c.clipPath(clip);

            // 4) 极光片：青→粉反向的半透渐变，随相位横扫，让整块颜色"活"起来
            float aw = in.width() * 0.95f;
            float ax = in.left - aw + (in.width() + aw * 2f) * phase;
            p.setAlpha(255); p.setShader(new LinearGradient(ax, in.top, ax + aw, in.bottom,
                    new int[]{0x00000000, 0x166BEEE0, 0x12F45CB0, 0x00000000},
                    null, Shader.TileMode.CLAMP));
            c.drawRect(in, p);
            p.setShader(null);

            // 4.5) 中央柔光：SCREEN 叠加，让整块像 LED 灯珠一样发亮
            p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SCREEN));
            p.setAlpha(255); p.setShader(new RadialGradient(in.centerX(), in.centerY(), in.width() * 0.62f,
                    new int[]{withAlpha(0xFFFFFFF0, 0.10f * br), 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
            c.drawRoundRect(in, irad, irad, p);
            p.setShader(null);
            p.setXfermode(null);

            // 5) 45° 细斜纹
            p.setColor(0x13000000);
            p.setStrokeWidth(dp(1));
            p.setPathEffect(null);
            for (float x = in.left - in.height(); x < in.right + in.height(); x += dp(6)) {
                c.drawLine(x, in.bottom, x + in.height(), in.top, p);
            }

            // 6) 三道流动高光（主亮 + 副 + 细亮线）
            float sw = in.width() * 0.24f;
            float sx = in.left - sw + (in.width() + sw * 2f) * phase;
            p.setAlpha(255); p.setShader(new LinearGradient(sx, in.top, sx + sw, in.bottom,
                    new int[]{0x00FFFFFF, 0x66FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
            c.drawRect(in, p);
            float pa = (phase + 0.5f) % 1f;
            float sa = in.left - sw + (in.width() + sw * 2f) * pa;
            p.setAlpha(255); p.setShader(new LinearGradient(sa, in.top, sa + sw * 0.6f, in.bottom,
                    new int[]{0x00FFFFFF, 0x2EFFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
            c.drawRect(in, p);
            float pb = (phase + 0.25f) % 1f;
            float sb = in.left - sw + (in.width() + sw * 2f) * pb;
            p.setAlpha(255); p.setShader(new LinearGradient(sb, in.top, sb + dp(3.5f), in.bottom,
                    new int[]{0x00FFFFFF, 0x88FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
            c.drawRect(in, p);
            p.setShader(null);

            c.restore();
        } else {
            p.setColor(0x1439C5BB);
            c.drawRoundRect(in, irad, irad, p);
        }

        // 7) 上半部玻璃高光 + 底部暗压，做出立体
        p.setAlpha(255); p.setShader(new LinearGradient(in.left, in.top, in.left, in.top + in.height() * 0.62f,
                withAlpha(0xFFFFFFFF, (on ? 0.12f : 0.09f) * (0.9f + 0.1f * br)), 0x00FFFFFF,
                Shader.TileMode.CLAMP));
        c.drawRoundRect(in, irad, irad, p);
        p.setShader(null);
        if (on) {
            p.setAlpha(255); p.setShader(new LinearGradient(in.left, in.bottom - in.height() * 0.34f, in.left, in.bottom,
                    0x00000000, 0x14000000, Shader.TileMode.CLAMP));
            c.drawRoundRect(in, irad, irad, p);
            p.setShader(null);
        }

        // 8) 顶边一道亮白细线
        if (on) {
            c.save();
            c.clipPath(clip);
            p.setAlpha(255); p.setShader(new LinearGradient(in.left, in.top, in.right, in.top,
                    new int[]{0x00FFFFFF, 0xB3FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
            c.drawRect(in.left, in.top + dp(1), in.right, in.top + dp(2.4f), p);
            p.setShader(null);
            c.restore();
        }

        // 9) 呼吸描边：青 ↔ 粉 之间来回渐变
        float bt = 0.5f + 0.5f * (float) Math.sin(phase * 2.0 * Math.PI);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(on ? dp(1.6f) : dp(1.1f));
        p.setAlpha(255); p.setShader(new LinearGradient(in.left, in.top, in.right, in.bottom,
                new int[]{on ? 0xE8FFFFFF : mix(CY, PK, bt), on ? mix(PK_HI, PK, bt) : mix(PK, CY, bt)}, null, Shader.TileMode.CLAMP));
        c.drawRoundRect(in, irad, irad, p);
        p.setShader(null);

        // 10) 两端指示灯（带径向光晕）
        p.setStyle(Paint.Style.FILL);
        if (on) {
            float ry = in.centerY();
            drawLamp(c, in.left + dp(11), ry, 0xFFB8FFF7);
            drawLamp(c, in.right - dp(11), ry, 0xFFFFB3DA);
        }
    }

    private void drawLamp(Canvas c, float x, float y, int color) {
        float hr = dp(7);
        p.setAlpha(255); p.setShader(new RadialGradient(x, y, hr, new int[]{withAlpha(color, 0.45f), 0x00FFFFFF},
                null, Shader.TileMode.CLAMP));
        c.drawCircle(x, y, hr, p);
        p.setShader(null);
        p.setColor(0xF0FFFFFF);
        c.drawCircle(x, y, dp(1.5f), p);
        p.setColor(color);
        c.drawCircle(x, y, dp(2.3f), p);
    }

    @Override
    public void setAlpha(int alpha) {
    }

    @Override
    public void setColorFilter(android.graphics.ColorFilter cf) {
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}









