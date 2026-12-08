package com.qzrsa.ra3port.gles;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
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

    /**
     * The retail "sell structure" button: an olive drab raised plate with four
     * crimson arrows driving inward and a pinprick of red in the middle.
     *
     * <p>Drawn rather than sampled because the only copy of this artwork in the
     * packaged atlases is a 31x32 thumbnail (atlas 001 at 3,36), and blowing
     * that up to command-row size turns the arrowheads into a soft red smear -
     * the arrows sit right on the plate edge and the dark seam between them
     * thickens into a cross. The retail proportions are measured off the
     * reference screenshot: the arrow cluster spans about 70% of the plate,
     * leaving a clear ring of green, and the centre pin is roughly a tenth.
     */
    static BitmapDrawable sellButton(int sizePx, float density) {
        final int s = Math.max(8, sizePx);
        final float d = density;
        final Bitmap bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        final Canvas c = new Canvas(bmp);
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final float rOut = s * 0.18f;

        // 1. Body: lit olive at the top, weathered into shadow at the foot.
        final RectF box = new RectF(0, 0, s, s);
        p.setShader(new LinearGradient(0, 0, 0, s,
                new int[]{0xFFB7BB92, 0xFF7E8254, 0xFF44472C},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawRoundRect(box, rOut, rOut, p);
        p.setShader(null);

        // 2. Rim: a thin lit hairline with a dark seam under it.
        final float rim = Math.max(1.5f, 0.030f * s);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1.5f, rim * 0.60f));
        p.setColor(0xC8CACDAE);
        c.drawRoundRect(new RectF(rim * 0.5f, rim * 0.5f,
                s - rim * 0.5f, s - rim * 0.5f), rOut, rOut, p);
        p.setColor(0xD22A2C1C);
        c.drawRoundRect(new RectF(rim, rim, s - rim, s - rim),
                rOut * 0.86f, rOut * 0.86f, p);
        p.setStyle(Paint.Style.FILL);

        // 3. Inner face, slightly darker than the rim so the plate reads raised.
        final float ins = s * 0.085f;
        final RectF face = new RectF(ins, ins, s - ins, s - ins);
        p.setColor(0xFF545838);
        c.drawRoundRect(face, s * 0.125f, s * 0.125f, p);
        p.setShader(new LinearGradient(0, ins, 0, ins + s * 0.26f,
                new int[]{0x55000000, 0x00000000}, null, Shader.TileMode.CLAMP));
        c.drawRoundRect(face, s * 0.125f, s * 0.125f, p);
        p.setShader(null);

        // 4. Four arrows converging on the centre.
        final float cx = s * 0.5f;
        final float cy = s * 0.5f;
        // The retail glyph is a big arrowhead with a forked tail, not an
        // arrow on a shaft: tip close to the centre pin, barbs reaching almost
        // to the rim, and a deep V cut into the back edge.
        final float r0 = s * 0.098f;
        final float headLen = s * 0.220f;
        final float headHalf = s * 0.175f;
        final float shaftLen = s * 0.068f;
        final float shaftHalf =  s * 0.078f;
        // The tail is forked, but only just: a deep V turns the arrow into a
        // pair of thin hooks instead of the retail's solid winged head.
        final float notch = r0 + headLen + shaftLen * 0.45f;
        final float[] dirs = {225f, 315f, 135f, 45f};
        for (float deg : dirs) {
            final double a = Math.toRadians(deg);
            final float ux = (float) Math.cos(a);
            final float uy = (float) Math.sin(a);
            final float px = -uy;
            final float py = ux;
            final Path path = barbedArrow(cx, cy, ux, uy, px, py, r0,
                    headLen, headHalf, shaftLen, shaftHalf, notch);
            // Dark cut line, then the crimson fill, then a lit upper edge - the
            // retail arrow is bevelled, and at 22dp that bevel is what keeps it
            // from reading as a flat sticker.
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, 0.016f * s));
            p.setColor(0xFF240503);
            c.drawPath(path, p);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFFD62210);
            c.drawPath(path, p);
            c.save();
            c.scale(0.62f, 0.62f, cx, cy);
            p.setColor(0xFFF03C1C);
            c.drawPath(path, p);
            c.restore();
        }

        // 5. The centre pin.
        final float q = s * 0.048f;
        p.setColor(0xFFC01807);
        c.drawRoundRect(new RectF(cx - q, cy - q, cx + q, cy + q),
                q * 0.35f, q * 0.35f, p);

        return new BitmapDrawable(null, bmp);
    }

    // ---- Command-row keys -------------------------------------------------
    //
    // The foot of the retail sidebar carries three olive keys with flat crimson
    // silhouettes: an open-end wrench (repair), a dollar sign (sell) and the
    // radiation trefoil (special power). The packaged atlases only hold these
    // as 31x32 thumbnails, and at command-row size the blow-up turns the
    // wrench jaw and the trefoil blades into red mush, so all three are drawn.

    /** Repair: a double open-end wrench lying across the key. */
    static final int GLYPH_WRENCH = 0;
    /** Sell: a heavy dollar sign. */
    static final int GLYPH_DOLLAR = 1;
    /** Special power: the radiation trefoil. */
    static final int GLYPH_RAD = 2;

    /**
     * One command key: the same worn-olive raised plate as
     * {@link #sellButton}, carrying a crimson glyph.
     *
     * @param wPx     pixel width of the key (the retail keys are slightly
     *                wider than tall)
     * @param hPx     pixel height
     * @param density display density
     * @param glyph   one of the {@code GLYPH_*} constants
     */
    static BitmapDrawable commandButton(int wPx, int hPx, float density,
                                        int glyph) {
        final int w = Math.max(10, wPx);
        final int h = Math.max(10, hPx);
        final float s = Math.min(w, h);
        final Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        final Canvas c = new Canvas(bmp);
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final float rOut = s * 0.19f;

        // 1. Body: lit olive along the top, weathered into shadow at the foot.
        p.setShader(new LinearGradient(0, 0, 0, h,
                new int[]{0xFFBCC199, 0xFF878C5D, 0xFF474A2E},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawRoundRect(new RectF(0, 0, w, h), rOut, rOut, p);
        p.setShader(null);

        // 2. Rim: lit hairline, then the dark seam that milled metal shows.
        final float rim = Math.max(1.2f, 0.055f * s);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1.4f, rim * 0.72f));
        p.setColor(0xE8DEE0C4);
        c.drawRoundRect(new RectF(rim * 0.5f, rim * 0.5f,
                w - rim * 0.5f, h - rim * 0.5f), rOut, rOut, p);
        p.setColor(0xD22A2C1C);
        c.drawRoundRect(new RectF(rim, rim, w - rim, h - rim),
                rOut * 0.85f, rOut * 0.85f, p);
        p.setStyle(Paint.Style.FILL);

        // 3. Inner face, a touch darker than the rim so the key reads raised.
        final float ins = s * 0.10f;
        final RectF face = new RectF(ins, ins, w - ins, h - ins);
        final float rIn = s * 0.13f;
        p.setColor(0xFF565A3A);
        c.drawRoundRect(face, rIn, rIn, p);
        p.setShader(new LinearGradient(0, ins, 0, ins + s * 0.30f,
                new int[]{0x5A000000, 0x00000000}, null, Shader.TileMode.CLAMP));
        c.drawRoundRect(face, rIn, rIn, p);
        p.setShader(null);

        // 4. The glyph, measured per-shape: the wrench lies across the key so
        //    it is scaled off the width, the taller marks off the height.
        //
        //    All three used to run to 76-96% of the key, which left no olive
        //    between the mark and the rim: at 22dp the row read as three red
        //    blobs rather than three keys, and the dark cut-line around each
        //    glyph fell on top of the plate edge instead of separating the two.
        //    Retail keeps roughly a fifth of the plate clear on every side, so
        //    each mark is pulled in to ~65% and the plate does the framing.
        //    The dollar is passed lower because drawDollar scales its text up
        //    by 1.30, so the number here is not the final glyph height.
        final float cx = w * 0.5f;
        final float cy = h * 0.5f;
        switch (glyph) {
            case GLYPH_WRENCH: drawWrench(c, p, cx, cy, w * 0.66f); break;
            case GLYPH_DOLLAR: drawDollar(c, p, cx, cy, h * 0.58f); break;
            default:           drawRad(c, p, cx, cy, h * 0.70f); break;
        }

        return new BitmapDrawable(null, bmp);
    }

    /** Crimson used by every command glyph. */
    private static final int GLYPH_RED = 0xFFC0160A;

    /** Flat crimson fill with a dark cut-line, so the glyph sits *in* the
     * key rather than floating on it. */
    private static void fillGlyph(Canvas c, Paint p, Path path, float size) {
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1f, 0.045f * size));
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setColor(0xFF2A0402);
        c.drawPath(path, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(GLYPH_RED);
        c.drawPath(path, p);
    }

    /** Double open-end wrench, jaws biting left and right.
     *
     * @param w overall width of the mark; the jaws are thick-walled with a
     *          narrow bite, which is what separates a wrench from a figure
     *          eight at 22dp
     */
    private static void drawWrench(Canvas c, Paint p, float cx, float cy,
                                   float w) {
        final float rOut = w * 0.190f;       // jaw outer radius
        final float rIn = w * 0.052f;        // bore: a heavy wall, thin hole
        final float shaft = w * 0.072f;      // half-height of the handle
        final float jawX = w * 0.312f;       // jaw centres, handle between

        final Path path = new Path();
        final RectF bar = new RectF(cx - jawX, cy - shaft,
                cx + jawX, cy + shaft);
        path.addRoundRect(bar, shaft, shaft, Path.Direction.CW);
        path.op(openJaw(cx - jawX, cy, rOut, rIn, 36f, 180f), Path.Op.UNION);
        path.op(openJaw(cx + jawX, cy, rOut, rIn, 36f, 0f), Path.Op.UNION);
        fillGlyph(c, p, path, w);
    }

    /** A ring with a wedge bitten out, its opening pointing at {@code dirDeg}. */
    private static Path openJaw(float cx, float cy, float rOut, float rIn,
                                float gapDeg, float dirDeg) {
        final float half = gapDeg * 0.5f;
        final Path path = new Path();
        path.arcTo(new RectF(cx - rOut, cy - rOut, cx + rOut, cy + rOut),
                dirDeg + half, 360f - gapDeg, true);
        path.arcTo(new RectF(cx - rIn, cy - rIn, cx + rIn, cy + rIn),
                dirDeg - half, -(360f - gapDeg), false);
        path.close();
        return path;
    }

    /** The dollar key. A single weight of stroke only - outlining a bold
     * system glyph and filling it as well closes up the waist of the S. */
    private static void drawDollar(Canvas c, Paint p, float cx, float cy,
                                   float g) {
        final Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        tp.setTypeface(android.graphics.Typeface.create(
                android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD));
        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTextSize(g * 1.30f);
        tp.setStrokeJoin(Paint.Join.ROUND);
        tp.setStrokeCap(Paint.Cap.ROUND);
        final float baseline = cy - (tp.descent() + tp.ascent()) * 0.5f;
        tp.setStrokeWidth(g * 0.090f);
        tp.setColor(GLYPH_RED);
        tp.setStyle(Paint.Style.STROKE);
        c.drawText("$", cx, baseline, tp);
        tp.setStyle(Paint.Style.FILL);
        c.drawText("$", cx, baseline, tp);
    }

    /** The special-power key. Not a radiation trefoil, which is what the
     * first pass drew: the retail mark is a solid core ringed by four hooked
     * lobes at the diagonals, plus a short spike out each side on the
     * horizontal axis. Blown up twelve times the reference reads clearly -
     * four crescents hugging the centre, two thin spikes left and right. */
    private static void drawRad(Canvas c, Paint p, float cx, float cy,
                                float g) {
        // The lobes are round-capped arcs, not annular sectors: the retail
        // crescents end in a bullet nose, and a sector's flat cut edge reads
        // as a sawn-off ring instead.
        final float rMid = g * 0.372f;
        final float thick = g * 0.166f;
        final RectF orbit = new RectF(cx - rMid, cy - rMid,
                cx + rMid, cy + rMid);
        final Paint ap = new Paint(p);
        ap.setStyle(Paint.Style.STROKE);
        ap.setStrokeCap(Paint.Cap.ROUND);
        ap.setStrokeWidth(thick + g * 0.070f);
        ap.setColor(0xFF2A0402);
        for (int k = 0; k < 4; ++k) {
            c.drawArc(orbit, 45f + k * 90f - 23f, 46f, false, ap);
        }
        ap.setStrokeWidth(thick);
        ap.setColor(GLYPH_RED);
        for (int k = 0; k < 4; ++k) {
            c.drawArc(orbit, 45f + k * 90f - 23f, 46f, false, ap);
        }

        // The side spikes, drawn separately so the cut-line separates them
        // from the lobes the way the retail mark is separated.
        final Path spikes = new Path();
        for (int s = -1; s <= 1; s += 2) {
            spikes.moveTo(cx + s * g * 0.175f, cy - g * 0.048f);
            spikes.lineTo(cx + s * g * 0.505f, cy);
            spikes.lineTo(cx + s * g * 0.175f, cy + g * 0.048f);
            spikes.close();
        }
        fillGlyph(c, p, spikes, g);

        p.setStyle(Paint.Style.FILL);
        p.setColor(GLYPH_RED);
        c.drawCircle(cx, cy, g * 0.196f, p);
    }

    /**
     * One arrow, pointing along {@code (ux,uy)} from the centre: a wide head
     * on a short shaft, with a shallow V bitten out of the tail.
     */
    private static Path barbedArrow(float cx, float cy, float ux, float uy,
                                    float px, float py, float r0, float headLen,
                                    float headHalf, float shaftLen,
                                    float shaftHalf, float notch) {
        final float hb = r0 + headLen;              // head / shaft shoulder
        final float tail = r0 + headLen + shaftLen; // tail corners
        final Path path = new Path();
        path.moveTo(cx + ux * r0, cy + uy * r0);
        path.lineTo(cx + ux * hb + px * headHalf, cy + uy * hb + py * headHalf);
        path.lineTo(cx + ux * hb + px * shaftHalf, cy + uy * hb + py * shaftHalf);
        path.lineTo(cx + ux * tail + px * shaftHalf, cy + uy * tail + py * shaftHalf);
        path.lineTo(cx + ux * notch, cy + uy * notch);
        path.lineTo(cx + ux * tail - px * shaftHalf, cy + uy * tail - py * shaftHalf);
        path.lineTo(cx + ux * hb - px * shaftHalf, cy + uy * hb - py * shaftHalf);
        path.lineTo(cx + ux * hb - px * headHalf, cy + uy * hb - py * headHalf);
        path.close();
        return path;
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
