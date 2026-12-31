package com.kingtaooooo.m500sound;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/**
 * 初音风格自绘开关（与卡片、档位按钮同一套视觉语言）：
 *  开 = 亮青对角渐变轨道 + 白亮描边 + 玻璃高光 + 青色外光；
 *  关 = 暗青竖渐变轨道 + 初音粉描边；
 *  滑钮是带球面高光的白色圆钮，中心一颗随状态变色的小圆点。
 */
public class MikuSwitch extends View {

    public interface OnCheckedChangeListener {
        void onCheckedChanged(boolean checked);
    }

    private static final int ON_A = 0xFF9FF5E9;
    private static final int ON_B = 0xFF40CDBF;
    private static final int ON_C = 0xFF1F9C95;
    private static final int OFF_A = 0xFF173941;
    private static final int OFF_B = 0xFF0B222A;
    private static final int PINK = 0xFFE12885;
    private static final int CYAN = 0xFF39C5BB;

    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gloss = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knobShadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knobBall = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knobRing = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotGlow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hiPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    private final float density;
    private boolean checked = false;
    private float fraction = 0f;
    private ValueAnimator animator;
    private OnCheckedChangeListener listener;

    public MikuSwitch(Context c) {
        super(c);
        density = c.getResources().getDisplayMetrics().density;
        setClickable(true);
        setFocusable(true);

        edge.setStyle(Paint.Style.STROKE);
        edge.setStrokeWidth(dp(1f));

        glowPaint.setStyle(Paint.Style.FILL);
        glowPaint.setMaskFilter(new BlurMaskFilter(dp(7), BlurMaskFilter.Blur.NORMAL));

        knobShadow.setStyle(Paint.Style.FILL);
        knobShadow.setColor(0xFF00120F);
        knobShadow.setMaskFilter(new BlurMaskFilter(dp(2.4f), BlurMaskFilter.Blur.NORMAL));

        knobBall.setStyle(Paint.Style.FILL);

        knobRing.setStyle(Paint.Style.STROKE);
        knobRing.setStrokeWidth(dp(0.6f));
        knobRing.setColor(0x8CFFFFFF);

        dotGlow.setStyle(Paint.Style.FILL);
        dotGlow.setMaskFilter(new BlurMaskFilter(dp(3f), BlurMaskFilter.Blur.NORMAL));

        dotPaint.setStyle(Paint.Style.FILL);
        hiPaint.setStyle(Paint.Style.FILL);
        hiPaint.setColor(0x9CFFFFFF);

        setLayerType(LAYER_TYPE_SOFTWARE, null);
    }

    public void setOnCheckedChangeListener(OnCheckedChangeListener l) {
        this.listener = l;
    }

    public boolean isChecked() {
        return checked;
    }

    public void setChecked(boolean c, boolean animate) {
        checked = c;
        float target = c ? 1f : 0f;
        if (animate && fraction != target) {
            animateTo(target);
        } else {
            fraction = target;
            invalidate();
        }
    }

    private void animateTo(float target) {
        if (animator != null) {
            animator.cancel();
        }
        animator = ValueAnimator.ofFloat(fraction, target);
        animator.setDuration(220);
        animator.setInterpolator(new DecelerateInterpolator());
        animator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                fraction = (Float) a.getAnimatedValue();
                invalidate();
            }
        });
        animator.start();
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int w = (int) dp(72);
        int h = (int) dp(39);
        setMeasuredDimension(resolveSize(w, wSpec), resolveSize(h, hSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        // 四周留出模糊半径的空间，否则外发光会被 View 边界裁成一圈矩形亮块
        final float padOut = dp(6);
        canvas.save();
        canvas.translate(padOut, padOut);
        final float w = getWidth() - padOut * 2f;
        final float h = getHeight() - padOut * 2f;
        final float r = h / 2f;
        rect.set(0, 0, w, h);

        // 1) 打开时的外发光
        if (fraction > 0.01f) {
            glowPaint.setShader(null);
            glowPaint.setColor(CYAN);
            glowPaint.setAlpha((int) (92 * fraction));
            canvas.drawRoundRect(rect, r, r, glowPaint);
        }

        // 2) 轨道：关态暗青竖渐变，开态亮青对角渐变，两段用 alpha 交叉过渡
        if (fraction < 0.99f) {
            track.setShader(null);
            track.setAlpha(255);
            track.setShader(new LinearGradient(0, 0, 0, h, OFF_A, OFF_B, Shader.TileMode.CLAMP));
            track.setAlpha((int) (255 * (1f - fraction)));
            canvas.drawRoundRect(rect, r, r, track);
        }
        if (fraction > 0.01f) {
            track.setShader(null);
            track.setAlpha(255);
            track.setShader(new LinearGradient(0, 0, w, h,
                    new int[]{ON_A, ON_B, ON_C}, new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
            track.setAlpha((int) (255 * fraction));
            canvas.drawRoundRect(rect, r, r, track);
        }
        track.setShader(null);
        track.setAlpha(255);

        // 3) 玻璃高光（软边渐变，不硬切）
        gloss.setShader(null);
        gloss.setAlpha(255);
        final float gh = h * 0.58f;
        gloss.setShader(new LinearGradient(0, 0, 0, gh, 0x40FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        canvas.save();
        canvas.clipRect(0, 0, w, gh);
        canvas.drawRoundRect(rect, r, r, gloss);
        canvas.restore();

        // 4) 底部内阴影
        gloss.setShader(null);
        gloss.setShader(new LinearGradient(0, h - h * 0.34f, 0, h,
                0x00000000, 0x26000000, Shader.TileMode.CLAMP));
        canvas.save();
        canvas.clipRect(0, h - h * 0.34f, w, h);
        canvas.drawRoundRect(rect, r, r, gloss);
        canvas.restore();
        gloss.setShader(null);

        // 5) 描边：关态初音粉，开态亮白，交叉过渡
        if (fraction < 0.99f) {
            edge.setShader(null);
            edge.setColor(PINK);
            edge.setAlpha((int) (150 * (1f - fraction)));
            canvas.drawRoundRect(rect, r, r, edge);
        }
        if (fraction > 0.01f) {
            edge.setShader(new LinearGradient(0, 0, w, h,
                    new int[]{0xF0F7FFFE, 0x9AFFFFFF}, null, Shader.TileMode.CLAMP));
            edge.setAlpha((int) (240 * fraction));
            canvas.drawRoundRect(rect, r, r, edge);
            edge.setShader(null);
        }
        edge.setAlpha(255);

        // 6) 滑钮
        final float pad = dp(4.2f);
        final float knobR = r - pad;
        final float cx = pad + knobR + (w - 2 * pad - 2 * knobR) * fraction;

        // 落影
        knobShadow.setAlpha((int) (150 * (0.4f + 0.6f * fraction)));
        canvas.drawCircle(cx, r + dp(1.1f), knobR, knobShadow);

        // 球面
        knobBall.setShader(null);
        knobBall.setAlpha(255);
        knobBall.setShader(new RadialGradient(cx - knobR * 0.32f, r - knobR * 0.36f, knobR * 1.45f,
                new int[]{0xFFFFFFFF, 0xFFF2FBFA, 0xFFD5EBE8},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, r, knobR, knobBall);
        knobBall.setShader(null);

        // 球缘细亮环
        canvas.drawCircle(cx, r, knobR - knobRing.getStrokeWidth() / 2f, knobRing);

        // 中心圆点：关=粉 开=青，带柔光
        final int dotColor = blendColor(PINK, CYAN, fraction);
        dotGlow.setShader(null);
        dotGlow.setColor(dotColor);
        dotGlow.setAlpha(155);
        canvas.drawCircle(cx, r, knobR * 0.52f, dotGlow);

        dotPaint.setShader(null);
        dotPaint.setColor(dotColor);
        dotPaint.setAlpha(255);
        canvas.drawCircle(cx, r, knobR * 0.40f, dotPaint);

        // 圆点左上高光
        canvas.drawCircle(cx - knobR * 0.13f, r - knobR * 0.16f, knobR * 0.13f, hiPaint);

        canvas.restore();
    }

    /** 按进度混合两个颜色（只混 RGB，Alpha 由调用方设定） */
    private static int blendColor(int from, int to, float t) {
        if (t < 0f) t = 0f;
        if (t > 1f) t = 1f;
        int r = (int) (((from >> 16) & 0xFF) * (1f - t) + ((to >> 16) & 0xFF) * t);
        int g = (int) (((from >> 8) & 0xFF) * (1f - t) + ((to >> 8) & 0xFF) * t);
        int b = (int) ((from & 0xFF) * (1f - t) + (to & 0xFF) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                setAlpha(0.85f);
                return true;
            case MotionEvent.ACTION_CANCEL:
                setAlpha(1f);
                return true;
            case MotionEvent.ACTION_UP:
                setAlpha(1f);
                if (isEnabled()) {
                    performClick();
                }
                return true;
            default:
                return super.onTouchEvent(e);
        }
    }

    @Override
    public boolean performClick() {
        super.performClick();
        checked = !checked;
        animateTo(checked ? 1f : 0f);
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        if (listener != null) {
            listener.onCheckedChanged(checked);
        }
        return true;
    }

    private float dp(float v) {
        return v * density;
    }
}
