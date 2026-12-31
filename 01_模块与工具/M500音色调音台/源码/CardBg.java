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
 * 卡片底：深色竖向渐变（上亮下暗）+ 顶部一层青雾 + 顶部内亮线 + 青描边。
 * 比纯色底更有厚度，也不抢内容。
 */
public class CardBg extends Drawable {

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mist = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final float radius;
    private final float stroke;

    public CardBg(float radiusPx, float strokePx) {
        this.radius = radiusPx;
        this.stroke = Math.max(1f, strokePx);
        mist.setStyle(Paint.Style.FILL);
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

        // 主体竖向渐变
        fill.setStyle(Paint.Style.FILL);
        fill.setShader(null);
        fill.setAlpha(255);
        fill.setShader(new LinearGradient(r.left, r.top, r.left, r.bottom,
                new int[]{0xF40A2B34, 0xEE07222A, 0xE6051C23},
                new float[]{0f, 0.42f, 1f}, Shader.TileMode.CLAMP));
        c.drawRoundRect(r, rad, rad, fill);

        // 顶部青雾，让卡片像被上方灯光照亮
        mist.setShader(null);
        mist.setAlpha(255);
        mist.setShader(new LinearGradient(0, r.top, 0, r.top + r.height() * 0.34f,
                0x1439C5BB, 0x0039C5BB, Shader.TileMode.CLAMP));
        c.save();
        c.clipRect(r.left, r.top, r.right, r.top + r.height() * 0.34f);
        c.drawRoundRect(r, rad, rad, mist);
        c.restore();

        // 顶部内亮线
        mist.setShader(null);
        mist.setColor(0x26FFFFFF);
        c.save();
        c.clipRect(r.left, r.top, r.right, r.top + stroke * 1.2f);
        c.drawRoundRect(r, rad, rad, mist);
        c.restore();

        // 描边
        edge.setShader(null);
        edge.setColor(0x3D39C5BB);
        c.drawRoundRect(r, rad, rad, edge);
    }

    @Override
    public void setAlpha(int alpha) { }

    @Override
    public void setColorFilter(ColorFilter cf) { }

    @Override
    public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
