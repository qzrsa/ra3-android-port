package com.qzrsa.ra3port.gles;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;

/**
 * Retail RA3 HUD skin, painted at runtime.
 *
 * <p>The shipping panel art sits behind the {@code id_hash} naming in
 * {@code Apt.big}'s PackedImages stream and has not been recovered (see
 * {@code docs/REVERSE_LOG.md}, V51) - what *is* known is exactly how it reads,
 * because it is pixel-legible in the retail screenshot: an olive-brass bevel
 * with a lit top edge, a near-black recessed well inside it, a hazard-stripe
 * strip down one side, and riveted corners. This class reproduces that recipe
 * so the port's panels carry the same silhouette and palette instead of flat
 * grey rectangles.
 *
 * <p>Everything is drawn once into a {@link Bitmap} and handed out as a
 * {@link BitmapDrawable}: these panels are static decoration, so the cost is
 * one allocation at build time and nothing per frame.
 */
final class HudSkin {

    /** Hazard stripes down the left edge (the retail minimap frame). */
    static final int STRIPES_LEFT = 1;
    /** Hazard stripes along the top edge (the retail build panel). */
    static final int STRIPES_TOP = 1 << 1;
    /** Brass rivets in the four corners. */
    static final int RIVETS = 1 << 2;
    /** Deep red well instead of near-black - the faction emblem plate. */
    static final int WELL_RED = 1 << 3;
    /** Small panel: thinner bevel, smaller rivets (buttons and readouts). */
    static final int COMPACT = 1 << 4;

    private HudSkin() {
    }

    /**
     * Builds one panel background.
     *
     * @param wPx      pixel width of the panel
     * @param hPx      pixel height of the panel
     * @param density  display density, so the bevel keeps its physical size
     * @param flags    any combination of the constants above
     */
    static BitmapDrawable panel(int wPx, int hPx, float density, int flags) {
        final int w = Math.max(4, wPx);
        final int h = Math.max(4, hPx);
        final float d = density;
        final boolean compact = (flags & COMPACT) != 0;

        final Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        final Canvas c = new Canvas(bmp);
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        final float bevel = (compact ? 2.2f : 3.0f) * d;
        final float rOut = (compact ? 2f : 2.4f) * d;
        final float rIn = Math.max(1f, rOut - 0.6f * d);

        // 1. Brass body: lit along the top, falling into shadow at the foot.
        //    Kept olive and fairly dark - the retail frame reads as weathered
        //    gunmetal with a brass shine, not as pale gold.
        final RectF outer = new RectF(0, 0, w, h);
        p.setShader(new LinearGradient(0, 0, 0, h,
                new int[]{0xFF9AA074, 0xFF767C52, 0xFF3E422C, 0xFF23251A},
                new float[]{0f, 0.20f, 0.70f, 1f}, Shader.TileMode.CLAMP));
        c.drawRoundRect(outer, rOut, rOut, p);
        p.setShader(null);

        // 2. Lit hairline just inside the rim, then a dark seam under it -
        //    this pair is what makes the frame read as milled metal.
        final RectF litRect = new RectF(0.8f * d, 0.8f * d,
                w - 0.8f * d, h - 0.8f * d);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1f, 0.9f * d));
        p.setColor(0xB3DCC98C);
        c.drawRoundRect(litRect, rOut, rOut, p);
        final RectF seam = new RectF(bevel * 0.62f, bevel * 0.62f,
                w - bevel * 0.62f, h - bevel * 0.62f);
        p.setStrokeWidth(Math.max(1f, 0.8f * d));
        p.setColor(0xD01A1A10);
        c.drawRoundRect(seam, rIn, rIn, p);
        p.setStyle(Paint.Style.FILL);

        // 3. The recessed well the content sits in.
        final RectF well = new RectF(bevel, bevel, w - bevel, h - bevel);
        p.setShader(new LinearGradient(0, bevel, 0, h - bevel,
                (flags & WELL_RED) != 0
                        ? new int[]{0xFF4A0808, 0xFF2C0404}
                        : new int[]{0xFF23261C, 0xFF0C0E09},
                null, Shader.TileMode.CLAMP));
        c.drawRoundRect(well, rIn, rIn, p);
        p.setShader(null);

        // 4. Hazard stripes: brass-dark diagonal bands, clipped to a strip so
        //    they read as the retail edge marking rather than a full pattern.
        if ((flags & STRIPES_LEFT) != 0) {
            stripes(c, p, 0, 0, bevel * 1.5f, h, d);
        }
        if ((flags & STRIPES_TOP) != 0) {
            stripes(c, p, 0, 0, w, bevel * 1.5f, d);
        }

        // 5. Rivets.
        if ((flags & RIVETS) != 0) {
            final float rad = (compact ? 1.5f : 2.4f) * d;
            final float off = bevel * 1.75f;
            final float[][] at = {{off, off}, {w - off, off},
                    {off, h - off}, {w - off, h - off}};
            for (float[] xy : at) {
                p.setShader(new LinearGradient(xy[0] - rad, xy[1] - rad,
                        xy[0] + rad, xy[1] + rad,
                        new int[]{0xFFFFEBB4, 0xFFC6A96A, 0xFF6A5730},
                        null, Shader.TileMode.CLAMP));
                c.drawCircle(xy[0], xy[1], rad, p);
                p.setShader(null);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(1f, 0.6f * d));
                p.setColor(0x99000000);
                c.drawCircle(xy[0], xy[1], rad, p);
                p.setStyle(Paint.Style.FILL);
            }
        }

        return new BitmapDrawable(null, bmp);
    }

    /** Diagonal hazard banding inside the given pixel rect. */
    private static void stripes(Canvas c, Paint p, float x, float y,
                                float w, float h, float d) {
        final int save = c.save();
        c.clipRect(x, y, x + w, y + h);
        final float step = Math.max(3f, 5f * d);
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFD8B62E);
        c.drawRect(x, y, x + w, y + h, p);
        p.setColor(0xFF17160E);
        final float span = w + h;
        for (float t = -h; t < span; t += step * 2f) {
            final android.graphics.Path path = new android.graphics.Path();
            path.moveTo(x + t, y + h);
            path.lineTo(x + t + step, y + h);
            path.lineTo(x + t + step + h, y);
            path.lineTo(x + t + h, y);
            path.close();
            c.drawPath(path, p);
        }
        // Dim them down so they sit under the bevel highlight instead of
        // shouting; the retail strip is worn, not fresh paint.
        p.setColor(0x33000000);
        c.drawRect(x, y, x + w, y + h, p);
        c.restoreToCount(save);
    }

    /** Raised button face: the brass rim without the recessed well. */
    static BitmapDrawable button(int wPx, int hPx, float density, int flags) {
        final int w = Math.max(4, wPx);
        final int h = Math.max(4, hPx);
        final float d = density;
        final Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        final Canvas c = new Canvas(bmp);
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final float r = 3f * d;

        final RectF box = new RectF(0, 0, w, h);
        p.setShader(new LinearGradient(0, 0, 0, h,
                new int[]{0xFFC6CA9C, 0xFF9AA070, 0xFF5A5E40},
                new float[]{0f, 0.42f, 1f}, Shader.TileMode.CLAMP));
        c.drawRoundRect(box, r, r, p);
        p.setShader(null);

        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1f, 1.1f * d));
        p.setColor(0xF0F0E2AE);
        c.drawRoundRect(new RectF(0.9f * d, 0.9f * d, w - 0.9f * d, h - 0.9f * d),
                r, r, p);
        p.setStyle(Paint.Style.FILL);

        // Face plate: dark slate, so red or amber artwork on top stays legible.
        final RectF face = new RectF(2.4f * d, 2.4f * d, w - 2.4f * d, h - 2.4f * d);
        p.setShader(new LinearGradient(0, face.top, 0, face.bottom,
                new int[]{0xFF3A4038, 0xFF191D18}, null, Shader.TileMode.CLAMP));
        c.drawRoundRect(face, Math.max(1f, r - d), Math.max(1f, r - d), p);
        p.setShader(null);

        if ((flags & STRIPES_TOP) != 0) {
            stripes(c, p, 0, 0, w, 2.2f * d, d);
        }
        return new BitmapDrawable(null, bmp);
    }

    /** Flat fill matching the well / plate behind a label. */
    static int wellColor(boolean red) {
        return red ? 0xFF2C0404 : 0xFF14170F;
    }

    /** Brass used for text on the panels. */
    static final int BRASS = 0xFFD9C88E;
    /** Lit brass - headings and the credit readout. */
    static final int BRASS_LIT = 0xFFFFE9AE;
    /** Dimmed brass - unaffordable prices and hints. */
    static final int BRASS_DIM = 0xFF8F8A68;
}
