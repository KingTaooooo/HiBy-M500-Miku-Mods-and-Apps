package com.android.dialer;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.View;
import android.view.animation.LinearInterpolator;

/** 来电脉冲头像：外扩光环 + 中心渐变圆 + 首字。 */
public class PulseView extends View {

    private final Paint mRing = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mCore = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mGlow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mRim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mText = new Paint(Paint.ANTI_ALIAS_FLAG);

    private float mPhase = 0f;
    private boolean mPulsing = true;
    private String mInitial = "";
    private ValueAnimator mAnim;

    public PulseView(Context c) {
        super(c);
        mRing.setStyle(Paint.Style.STROKE);
        mText.setTextAlign(Paint.Align.CENTER);
        mText.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    }

    public void setInitial(String s) {
        if (s == null) s = "";
        if (s.length() > 1) s = s.substring(0, 1);
        if (!s.equals(mInitial)) {
            mInitial = s;
            invalidate();
        }
    }

    public void setPulsing(boolean on) {
        if (mPulsing == on) return;
        mPulsing = on;
        if (on) startAnim();
        else stopAnim();
        invalidate();
    }

    private void startAnim() {
        if (mAnim != null) return;
        mAnim = ValueAnimator.ofFloat(0f, 1f);
        mAnim.setDuration(2400);
        mAnim.setRepeatCount(ValueAnimator.INFINITE);
        mAnim.setInterpolator(new LinearInterpolator());
        mAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                mPhase = (float) a.getAnimatedValue();
                invalidate();
            }
        });
        mAnim.start();
    }

    private void stopAnim() {
        if (mAnim != null) {
            mAnim.cancel();
            mAnim = null;
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (mPulsing) startAnim();
    }

    @Override
    protected void onDetachedFromWindow() {
        stopAnim();
        super.onDetachedFromWindow();
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        float cx = w / 2f;
        float cy = h / 2f;
        float r = Math.min(w, h) * 0.30f;

        // 外光晕
        mGlow.setShader(new RadialGradient(cx, cy, r * 2.75f,
                new int[]{0x2E22E6D8, 0x1422E6D8, 0x00000000},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, r * 2.75f, mGlow);

        // 扩散环
        if (mPulsing) {
            mRing.setStrokeWidth(dp(1.3f));
            for (int i = 0; i < 3; i++) {
                float t = (mPhase + i / 3f) % 1f;
                float rr = r * (1f + t * 1.18f);
                int alpha = (int) (80 * (1f - t) * (1f - t));
                mRing.setColor(Color.argb(alpha, 0x2F, 0xE8, 0xDC));
                canvas.drawCircle(cx, cy, rr, mRing);
            }
        }

        // 中心圆
        mCore.setShader(new RadialGradient(cx - r * 0.34f, cy - r * 0.44f, r * 1.85f,
                new int[]{0xFF2BEBDB, 0xFF12878A, 0xFF0A454C},
                new float[]{0f, 0.58f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, r, mCore);

        // 内描边
        mRim.setStyle(Paint.Style.STROKE);
        mRim.setStrokeWidth(dp(1f));
        mRim.setColor(0x42FFFFFF);
        canvas.drawCircle(cx, cy, r - dp(1.2f), mRim);

        // 首字
        if (!mInitial.isEmpty()) {
            mText.setColor(0xFFFFFFFF);
            mText.setTextSize(r * 0.86f);
            Paint.FontMetrics fm = mText.getFontMetrics();
            float baseline = cy - (fm.ascent + fm.descent) / 2f;
            canvas.drawText(mInitial, cx, baseline, mText);
        }
    }
}
