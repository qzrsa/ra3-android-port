package com.qzrsa.ra3port.gles;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

import java.util.Locale;

/**
 * The retail power gauge: a narrow vertical column of green cells beside the
 * minimap, drained from the top down as the base draws more than it makes.
 *
 * <p>Fed by {@link #setGrid(int, int)} with the supply and demand of the
 * structures actually standing on the map, so the level is spare capacity:
 * full column = nothing built yet, a sliver = the base is running on reserves,
 * red cells at the top = brown-out.
 */
final class PowerBar extends View {

    private static final int CELLS = 22;
    private float level;
    // -1 so the very first reading is always applied: with 0/0 initialised the
    // early-out below swallowed it and the bar sat at its default level.
    private int provided = -1;
    private int consumed = -1;
    private boolean deficit;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    PowerBar(Context context) {
        super(context);
    }

    void setLevel(float v) {
        level = Math.max(0f, Math.min(1f, v));
        invalidate();
    }

    /**
     * Supply and demand in the guide's power units. The lit part of the column
     * is what is left over, so it drains as the base grows and empties the
     * moment demand passes supply.
     */
    void setGrid(int provided, int consumed) {
        if (provided == this.provided && consumed == this.consumed) return;
        this.provided = provided;
        this.consumed = consumed;
        deficit = consumed > provided;
        level = provided <= 0 ? 0f
                : Math.max(0f, Math.min(1f, (provided - consumed) / (float) provided));
        invalidate();
    }

    /** "250 / 200" style readout for the tooltip. */
    String readout() {
        return String.format(Locale.US, "电力 %d / %d%s", consumed, provided,
                deficit ? "（不足）" : "");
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
            final boolean warn = deficit && i < 3;
            final float top = pad + i * cellH;
            final RectF cell = new RectF(pad, top, w - pad, top + cellH - gap);
            if (on) {
                paint.setShader(new LinearGradient(0, cell.top, 0, cell.bottom,
                        new int[]{0xFF9CF53A, 0xFF35C412, 0xFF1B7A08},
                        null, Shader.TileMode.CLAMP));
            } else if (warn) {
                paint.setShader(new LinearGradient(0, cell.top, 0, cell.bottom,
                        new int[]{0xFFFF8A5A, 0xFFD92B12, 0xFF6E0F04},
                        null, Shader.TileMode.CLAMP));
            } else {
                paint.setShader(null);
                paint.setColor(0xFF20261B);
            }
            c.drawRect(cell, paint);
        }
        paint.setShader(null);

        // Rim light so the column reads as glass over the cells - and a red one
        // while the grid is overloaded.
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1f, dp(0.8f)));
        paint.setColor(deficit ? 0xCCFF4A2A : 0x66D9C88E);
        c.drawRoundRect(new RectF(0.5f, 0.5f, w - 0.5f, h - 0.5f),
                w * 0.28f, w * 0.28f, paint);
        paint.setStyle(Paint.Style.FILL);
    }
}
