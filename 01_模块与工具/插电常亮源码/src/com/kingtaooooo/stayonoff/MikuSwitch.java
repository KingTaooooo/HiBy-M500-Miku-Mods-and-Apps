package com.kingtaooooo.stayonoff;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/**
 * 初音风格自绘开关：开 = 青松石渐变轨道，关 = 初音粉渐变轨道；白色滑钮 + 外发光。
 */
public class MikuSwitch extends View {

    public interface OnCheckedChangeListener {
        void onCheckedChanged(boolean checked);
    }

    private static final int C_ON_A = 0xFF39C5BB;
    private static final int C_ON_B = 0xFF1D9A93;
    private static final int C_OFF_A = 0xFFE12885;
    private static final int C_OFF_B = 0xFFB01566;
    private static final int C_OFF_STROKE = 0x99E12885;

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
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

        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(dp(1.2f));
        strokePaint.setColor(C_OFF_STROKE);

        glowPaint.setStyle(Paint.Style.FILL);
        glowPaint.setColor(C_ON_A);
        glowPaint.setAlpha(0);
        glowPaint.setMaskFilter(new BlurMaskFilter(dp(9), BlurMaskFilter.Blur.NORMAL));

        knobPaint.setStyle(Paint.Style.FILL);
        knobPaint.setColor(Color.WHITE);
        knobPaint.setShadowLayer(dp(5), 0, dp(2), 0x77000000);

        dotPaint.setStyle(Paint.Style.FILL);
        dotPaint.setColor(C_ON_A);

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
        int w = (int) dp(132);
        int h = (int) dp(58);
        setMeasuredDimension(resolveSize(w, wSpec), resolveSize(h, hSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        float r = h / 2f;
        rect.set(0, 0, w, h);

        if (fraction < 0.99f) {
            glowPaint.setColor(C_OFF_A);
            glowPaint.setAlpha((int) (58 * (1f - fraction)));
            canvas.drawRoundRect(rect, r, r, glowPaint);
        }
        if (fraction > 0.01f) {
            glowPaint.setColor(C_ON_A);
            glowPaint.setAlpha((int) (85 * fraction));
            canvas.drawRoundRect(rect, r, r, glowPaint);
        }

        trackPaint.setShader(new LinearGradient(0, 0, w, h,
                C_OFF_A, C_OFF_B, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(rect, r, r, trackPaint);
        trackPaint.setShader(null);

        if (fraction > 0.01f) {
            trackPaint.setShader(new LinearGradient(0, 0, w, h,
                    C_ON_A, C_ON_B, Shader.TileMode.CLAMP));
            trackPaint.setAlpha((int) (255 * fraction));
            canvas.drawRoundRect(rect, r, r, trackPaint);
            trackPaint.setAlpha(255);
            trackPaint.setShader(null);
        }

        strokePaint.setColor(blendColor(C_OFF_STROKE, C_ON_A, fraction));
        strokePaint.setAlpha((int) (255 * (1f - fraction * 0.85f)));
        canvas.drawRoundRect(rect, r, r, strokePaint);
        strokePaint.setAlpha(255);

        float pad = dp(5);
        float knobR = r - pad;
        float cx = pad + knobR + (w - 2 * pad - 2 * knobR) * fraction;
        canvas.drawCircle(cx, r, knobR, knobPaint);

        dotPaint.setColor(blendColor(C_OFF_A, C_ON_A, fraction));
        canvas.drawCircle(cx, r, knobR * 0.42f, dotPaint);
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
                return true;
            case MotionEvent.ACTION_UP:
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
