package com.qzrsa.ra3port.gles;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/**
 * The retail power gauge: a narrow vertical column of green cells beside the
 * minimap, half-drained cells at the top like the original.
 *
 * <p>The game's power model is not wired into this port yet, so the bar shows
 * a fixed reserve - it is here because in the retail layout the gauge is what
 * sits between the icon column and the minimap, and its absence is the most
 * obvious silhouette difference. {@link #setLevel(float)} is the hook for the
 * real figure once the power grid is simulated.
 */
final class PowerBar extends View {

    private static final int CELLS = 22;
    private float level = 0.72f;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    PowerBar(Context context) {
        super(context);
    }

    void setLevel(float v) {
        level = Math.max(0f, Math.min(1f, v));
        invalidate();
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onDraw(Canvas c) {
        final float w = getWidth();
        final float h = getHeight();
        if (w <= 0 || h <= 0) return;

        // Channel: dark slot with a brass hairline, matching the frame.
        final RectF slot = new RectF(0, 0, w, h);
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFF0B0E09);
        c.drawRoundRect(slot, w * 0.28f, w * 0.28f, paint);

        final float pad = Math.max(1f, w * 0.16f);
        final float cellH = (h - pad * 2f) / CELLS;
        final float gap = Math.max(0.6f, cellH * 0.22f);
        final int lit = Math.round(CELLS * level);

        for (int i = 0; i < CELLS; ++i) {
            // Cells fill from the bottom up: index 0 is the top cell.
            final boolean on = (CELLS - i) <= lit;
            final float top = pad + i * cellH;
            final RectF cell = new RectF(pad, top, w - pad, top + cellH - gap);
            if (on) {
                paint.setShader(new LinearGradient(0, cell.top, 0, cell.bottom,
                        new int[]{0xFF9CF53A, 0xFF35C412, 0xFF1B7A08},
                        null, Shader.TileMode.CLAMP));
            } else {
                paint.setShader(null);
                paint.setColor(0xFF20261B);
            }
            c.drawRect(cell, paint);
        }
        paint.setShader(null);

        // Rim light so the column reads as glass over the cells.
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1f, dp(0.8f)));
        paint.setColor(0x66D9C88E);
        c.drawRoundRect(new RectF(0.5f, 0.5f, w - 0.5f, h - 0.5f),
                w * 0.28f, w * 0.28f, paint);
        paint.setStyle(Paint.Style.FILL);
    }
}
