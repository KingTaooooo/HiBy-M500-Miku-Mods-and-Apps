package com.kingtaooooo.m500sound;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.text.Layout;
import android.text.TextPaint;
import android.view.View;
import android.view.animation.LinearInterpolator;
import android.widget.TextView;

/**
 * 标题霓虹灯牌（双色灯管）：
 *  左段「音色调」青色灯管，右段「音台」粉色灯管，两段光晕顺着字连成一条渐变光带；
 *  上面压一层玻璃反光与细白亮边，再叠一道缓慢横扫的柔光。
 * 全部自绘，不用 shadowLayer（那会在文字后面留下矩形伪影）。
 * BlurMaskFilter 只在软件层生效，因此本 View 固定 LAYER_TYPE_SOFTWARE。
 */
public class NeonTitle extends TextView {

    private static final int R_CYAN = 0x39, G_CYAN = 0xC5, B_CYAN = 0xBB;
    private static final int R_PINK = 0xE1, G_PINK = 0x28, B_PINK = 0x85;
    private static final int C_CYAN = 0xFF39C5BB;
    private static final int C_CYAN_HI = 0xFF9BF7EC;
    private static final int C_PINK = 0xFFE12885;
    private static final int C_PINK_HI = 0xFFFF8FD2;
    private static final long PERIOD = 4200L;

    private final Paint wide = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edgeP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sweepP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private ValueAnimator anim;
    private float phase;

    public NeonTitle(Context c) {
        super(c);
        cfg();
    }

    private void cfg() {
        setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        setIncludeFontPadding(false);
        float r = getResources().getDisplayMetrics().density;
        // 留出模糊半径的空间，否则光晕会被 View 边界裁成平口
        setPadding((int) (20 * r), (int) (11 * r), (int) (20 * r), (int) (11 * r));
        wide.setStyle(Paint.Style.FILL);
        wide.setMaskFilter(new BlurMaskFilter(17f * r, BlurMaskFilter.Blur.NORMAL));
        glow.setStyle(Paint.Style.FILL);
        glow.setMaskFilter(new BlurMaskFilter(9f * r, BlurMaskFilter.Blur.NORMAL));
        edgeP.setStyle(Paint.Style.STROKE);
        edgeP.setStrokeWidth(0.5f * r);
        edgeP.setStrokeJoin(Paint.Join.ROUND);
        sweepP.setStyle(Paint.Style.FILL);
    }

    private void prep(Paint p, TextPaint tp) {
        p.setStyle(Paint.Style.FILL);
        p.setTextSize(tp.getTextSize());
        p.setTypeface(tp.getTypeface());
    }

    @Override
    protected void onDraw(Canvas canvas) {
        final Layout lay = getLayout();
        if (lay == null || lay.getLineCount() < 1) return;
        final CharSequence cs = lay.getText();
        final String s = cs == null ? "" : cs.toString();
        if (s.length() == 0) return;

        final TextPaint tp = getPaint();
        // layout 坐标是相对“内容区”（已扣 padding）的，自绘时必须把 padding 加回来，否则整块字会偏左上
        final float x = getPaddingLeft() + lay.getLineLeft(0);
        final float base = getPaddingTop() + lay.getLineBaseline(0);
        final float w = lay.getLineWidth(0);
        final float size = tp.getTextSize();
        final float pulse = 0.5f + 0.5f * (float) Math.sin(phase * Math.PI * 2);

        // 双色分界：5 个字 → 前 3 字青、后 2 字粉，落在字间空隙，不会切断笔画
        final int splitChars = Math.max(1, (s.length() + 1) / 2);
        final float split = x + tp.measureText(s, 0, splitChars);
        final float dirX = x, dirY = base - size;
        final float dirX2 = x + w, dirY2 = base + size * 0.35f;

        // 1) 氛围光：大而弱，青粉两端各自呼吸（反相）
        prep(wide, tp);
        wide.setAlpha(255);
        wide.setShader(new LinearGradient(dirX, dirY, dirX2, dirY2,
                Color.argb((int) (26 + 26 * pulse), R_CYAN, G_CYAN, B_CYAN),
                Color.argb((int) (24 + 24 * (1 - pulse)), R_PINK, G_PINK, B_PINK),
                Shader.TileMode.CLAMP));
        canvas.drawText(s, x, base, wide);

        // 2) 管身外光：紧而亮
        prep(glow, tp);
        glow.setAlpha(255);
        glow.setShader(new LinearGradient(dirX, dirY, dirX2, dirY2,
                Color.argb((int) (150 + 80 * pulse), R_CYAN, G_CYAN, B_CYAN),
                Color.argb((int) (135 + 75 * (1 - pulse)), R_PINK, G_PINK, B_PINK),
                Shader.TileMode.CLAMP));
        canvas.drawText(s, x, base, glow);

        // 3) 灯管主体：左段亮青→青，右段粉→亮粉
        prep(fillP, tp);
        fillP.setAlpha(255);   // 换 shader 前必须复位 alpha，否则 paint 的 alpha 会压暗 shader
        fillP.setShader(new LinearGradient(x, dirY, split, base + size * 0.3f,
                new int[]{0xFFCDFBF4, C_CYAN_HI, C_CYAN},
                new float[]{0f, 0.42f, 1f}, Shader.TileMode.CLAMP));
        clipDraw(canvas, s, x, base, fillP, 0, split + 1);

        prep(fillP, tp);
        fillP.setAlpha(255);
        fillP.setShader(new LinearGradient(split, dirY, x + w, base + size * 0.3f,
                new int[]{C_PINK, C_PINK_HI, 0xFFFFD6ED},
                new float[]{0f, 0.6f, 1f}, Shader.TileMode.CLAMP));
        clipDraw(canvas, s, x, base, fillP, split - 1, getWidth());

        // 4) 玻璃反光：上半部亮一层
        prep(fillP, tp);
        fillP.setAlpha(255);
        fillP.setShader(new LinearGradient(0, base - size * 0.95f, 0,
                base - size * 0.05f, 0x6EFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        canvas.drawText(s, x, base, fillP);

        // 5) 细白亮边：把笔画边缘勾出来
        prep(edgeP, tp);
        edgeP.setStyle(Paint.Style.STROKE);
        edgeP.setShader(null);
        edgeP.setColor(0xFFF4FEFF);
        edgeP.setAlpha(205);
        canvas.drawText(s, x, base, edgeP);

        // 6) 扫光：一条柔边白带从左扫到右
        prep(sweepP, tp);
        final float sx = x - size * 0.8f + (w + size * 1.6f) * phase;
        sweepP.setAlpha(255);
        sweepP.setShader(new LinearGradient(sx - size * 0.34f, 0, sx + size * 0.34f, 0,
                new int[]{0x00FFFFFF, 0xB4FFFFFF, 0x00FFFFFF},
                new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawText(s, x, base, sweepP);
    }

    /** 只在这段横向区间里画一次文字（用于左右分段，扫光已改用渐变软边） */
    private void clipDraw(Canvas canvas, String s, float x, float base, Paint p,
                          float from, float to) {
        if (to - from < 0.5f) return;
        canvas.save();
        canvas.clipRect(from, base - p.getTextSize() * 1.9f, to, base + p.getTextSize() * 0.9f);
        canvas.drawText(s, x, base, p);
        canvas.restore();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        start();
    }

    private void start() {
        if (anim != null) return;
        anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(PERIOD);
        anim.setRepeatCount(ValueAnimator.INFINITE);
        anim.setInterpolator(new LinearInterpolator());
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                phase = (float) a.getAnimatedValue();
                invalidate();
            }
        });
        anim.start();
    }

    @Override
    protected void onDetachedFromWindow() {
        if (anim != null) {
            anim.cancel();
            anim = null;
        }
        super.onDetachedFromWindow();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (anim == null) {
            if (visibility == View.VISIBLE) start();
        } else if (visibility == View.VISIBLE) {
            anim.resume();
        } else {
            anim.pause();
        }
    }
}
