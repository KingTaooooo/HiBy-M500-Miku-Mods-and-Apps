package com.kingtaooooo.m500sound;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * 分段按钮底：
 * 选中 = 亮青对角渐变 + 顶部玻璃高光 + 底部内阴影 + 白亮描边；
 * 未选中 = 暗青竖渐变 + 顶部微光 + 青描边。
 */
public class SegBg extends Drawable {

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gloss = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final float radius;
    private final float stroke;
    private final boolean on;

    public SegBg(float radiusPx, float strokePx, boolean on) {
        this.radius = radiusPx;
        this.stroke = Math.max(1f, strokePx);
        this.on = on;
        gloss.setStyle(Paint.Style.FILL);
        edge.setStyle(Paint.Style.STROKE);
        edge.setStrokeWidth(this.stroke);
    }

    @Override
    public void draw(Canvas c) {
        final Rect b = getBounds();
        if (b.width() <= 0 || b.height() <= 0) return;
        final float inset = stroke / 2f;
        r.set(b.left + inset, b.top + inset, b.right - inset, b.bottom - inset);
        final float rad = Math.max(0f, radius - inset);

        // 主体
        fill.setStyle(Paint.Style.FILL);
        fill.setShader(null);
        fill.setAlpha(255);
        if (on) {
            fill.setShader(new LinearGradient(r.left, r.top, r.right, r.bottom,
                    new int[]{0xFF93F2E7, 0xFF40CDBF, 0xFF1F9C95},
                    new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        } else {
            fill.setShader(new LinearGradient(r.left, r.top, r.left, r.bottom,
                    0xFF173941, 0xFF0B222A, Shader.TileMode.CLAMP));
        }
        c.drawRoundRect(r, rad, rad, fill);

        // 顶部玻璃高光：用渐变而不是硬切，避免“上白下青”的分界
        gloss.setAlpha(255);
        gloss.setShader(null);
        final float gTop = r.top;
        final float gBot = r.top + r.height() * (on ? 0.62f : 0.5f);
        gloss.setShader(new LinearGradient(0, gTop, 0, gBot,
                on ? 0x46FFFFFF : 0x14FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.save();
        c.clipRect(r.left, r.top, r.right, gBot);
        c.drawRoundRect(r, rad, rad, gloss);
        c.restore();

        // 底部内阴影，让按钮更“鼓”
        if (on) {
            gloss.setShader(null);
            gloss.setShader(new LinearGradient(0, r.bottom - r.height() * 0.34f, 0, r.bottom,
                    0x00000000, 0x24000000, Shader.TileMode.CLAMP));
            c.save();
            c.clipRect(r.left, r.bottom - r.height() * 0.34f, r.right, r.bottom);
            c.drawRoundRect(r, rad, rad, gloss);
            c.restore();
        }

        // 描边
        edge.setShader(null);
        if (on) {
            edge.setShader(new LinearGradient(r.left, r.top, r.right, r.bottom,
                    new int[]{0xEFF8FFFE, 0x8AFFFFFF}, null, Shader.TileMode.CLAMP));
        } else {
            edge.setColor(0x5A39C5BB);
        }
        c.drawRoundRect(r, rad, rad, edge);
    }

    @Override
    public void setAlpha(int alpha) { /* 由 View 的 alpha 统一控制 */ }

    @Override
    public void setColorFilter(ColorFilter cf) { }

    @Override
    public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
