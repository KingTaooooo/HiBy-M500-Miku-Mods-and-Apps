package com.android.dialer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.view.MotionEvent;
import android.view.View;

/** 圆形操作按钮：渐变底 + 矢量图标 + 下方文字。 */
public class CircleButton extends View {

    private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mLabelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Drawable mIcon;
    private int mTint = 0xFF2FD9CB;
    private String mLabel = "";
    private boolean mActive = false;
    private float mScale = 1f;

    public CircleButton(Context c, int iconRes, int tint, String label) {
        super(c);
        mTint = tint;
        mLabel = label == null ? "" : label;
        mIcon = c.getDrawable(iconRes);
        if (mIcon != null) {
            mIcon = mIcon.mutate();
            mIcon.setTint(0xFFFFFFFF);
        }
        mLabelPaint.setTextAlign(Paint.Align.CENTER);
        mLabelPaint.setTypeface(android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL));
        setClickable(true);
    }

    public void setActive(boolean on) {
        if (mActive != on) {
            mActive = on;
            invalidate();
        }
    }

    public void setLabel(String label) {
        mLabel = label == null ? "" : label;
        requestLayout();
        invalidate();
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec);
        if (MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED || w <= 0) {
            w = (int) dp(84);
        }
        int extra = mLabel.isEmpty() ? 0 : (int) dp(24);
        setMeasuredDimension(w, w + extra);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float r = w / 2f - dp(4);
        float cx = w / 2f;
        float cy = r + dp(4);

        canvas.save();
        canvas.scale(mScale, mScale, cx, cy);

        // 投影
        mPaint.setShader(null);
        mPaint.setColor(0x38000000);
        canvas.drawCircle(cx, cy + dp(2.8f), r, mPaint);

        // 主体渐变
        mPaint.setShader(new RadialGradient(cx - r * 0.32f, cy - r * 0.42f, r * 1.85f,
                new int[]{lighten(mTint, 0.26f), mTint, darken(mTint, 0.28f)},
                new float[]{0f, 0.56f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, r, mPaint);

        // 激活描边
        if (mActive) {
            mPaint.setShader(null);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeWidth(dp(2f));
            mPaint.setColor(0xE6FFFFFF);
            canvas.drawCircle(cx, cy, r - dp(1.6f), mPaint);
            mPaint.setStyle(Paint.Style.FILL);
        }

        // 图标
        if (mIcon != null) {
            int s = (int) (r * 1.02f);
            int left = (int) (cx - s / 2f);
            int top = (int) (cy - s / 2f);
            mIcon.setBounds(left, top, left + s, top + s);
            mIcon.draw(canvas);
        }

        // 标签
        if (!mLabel.isEmpty()) {
            mLabelPaint.setColor(0xB8FFFFFF);
            mLabelPaint.setTextSize(dp(12.5f));
            canvas.drawText(mLabel, cx, cy + r + dp(16.5f), mLabelPaint);
        }

        canvas.restore();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                mScale = 0.93f;
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
                mScale = 1f;
                invalidate();
                performClick();
                return true;
            case MotionEvent.ACTION_CANCEL:
                mScale = 1f;
                invalidate();
                return true;
            default:
                return super.onTouchEvent(e);
        }
    }

    private static int lighten(int color, float f) {
        int r = (int) (Color.red(color) + (255 - Color.red(color)) * f);
        int g = (int) (Color.green(color) + (255 - Color.green(color)) * f);
        int b = (int) (Color.blue(color) + (255 - Color.blue(color)) * f);
        return Color.rgb(r, g, b);
    }

    private static int darken(int color, float f) {
        int r = (int) (Color.red(color) * (1f - f));
        int g = (int) (Color.green(color) * (1f - f));
        int b = (int) (Color.blue(color) * (1f - f));
        return Color.rgb(r, g, b);
    }
}
