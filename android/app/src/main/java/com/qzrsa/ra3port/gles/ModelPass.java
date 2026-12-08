package com.qzrsa.ra3port.gles;

import android.opengl.GLES20;
import android.opengl.Matrix;
import android.util.Log;

import com.qzrsa.ra3port.NativeBridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.util.Arrays;
import java.util.concurrent.locks.LockSupport;

/**
 * Draws the real W3DMesh geometry of the base buildings inside the terrain
 * scene.
 *
 * <p>Kept separate from {@link TerrainRenderer} on purpose: the terrain shader
 * bakes world positions into its vertex buffer and therefore has no model
 * matrix, while these meshes are instanced (one mesh, many placements). A
 * second tiny program with its own {@code uMvp} keeps both simple.
 *
 * <p>Vertices arrive already converted to the terrain's Y-up world layout, so
 * the only per instance transform is {@code T(position) * Rz(yaw) * S(scale)}.
 */
public final class ModelPass {

    private static final String TAG = "ra3port";
    private static final int FPV = 8;               // px py pz nx ny nz u v
    private static final int BYTES_PER_VERTEX = FPV * 4;

    private static final String VERTEX_SHADER =
            "uniform mat4 uMvp;\n"
            + "uniform vec3 uLightDir;\n"
            + "uniform vec3 uAmbient;\n"
            + "uniform vec3 uDiffuse;\n"
            + "attribute vec3 aPos;\n"
            + "attribute vec3 aNormal;\n"
            + "attribute vec2 aUv;\n"
            + "varying vec3 vLight;\n"
            + "varying vec2 vUv;\n"
            + "varying float vLocalY;\n"
            + "void main() {\n"
            + "    // The reveal cut is applied in mesh space, so an instance can grow\n"
            + "    // out of the ground regardless of where it stands or how big it is.\n"
            + "    // Yaw and uniform scale do not reorder vertices along Y.\n"
            + "    vLocalY = aPos.y;\n"
            + "    vUv = vec2(aUv.x, 1.0 - aUv.y);\n"
            + "    float ndl = max(dot(normalize(aNormal), normalize(uLightDir)), 0.15);\n"
            + "    vLight = uAmbient + uDiffuse * ndl;\n"
            + "    gl_Position = uMvp * vec4(aPos, 1.0);\n"
            + "}\n";

    private static final String FRAGMENT_SHADER =
            "precision mediump float;\n"
            + "varying vec3 vLight;\n"
            + "varying vec2 vUv;\n"
            + "varying float vLocalY;\n"
            + "uniform sampler2D uTexture;\n"
            + "uniform float uTextured;\n"
            + "uniform float uAlphaTest;\n"
            + "uniform vec3 uTint;\n"
            + "uniform vec3 uVoid;\n"
            + "uniform float uMono;\n"
            + "uniform vec3 uPass;\n"
            + "uniform float uCut;\n"
            + "void main() {\n"
            + "    if (uCut >= 0.0 && vLocalY > uCut) discard;\n"
            + "    vec3 base = vec3(0.62, 0.65, 0.70);\n"
            + "    if (uTextured > 0.5) {\n"
            + "        vec4 tex = texture2D(uTexture, vUv);\n"
            + "        if (uAlphaTest > 0.5 && tex.a < 0.5) discard;\n"
            + "        base = tex.rgb * uTint;\n"
            + "        // Character sheets leave most of the UV space unused, and the\n"
            + "        // unused texels are transparent black. Sampling them paints the\n"
            + "        // face black, which is what makes a soldier look like a striped\n"
            + "        // shirt. Four fifths of this mesh lands there. Dilating the\n"
            + "        // painted islands into the gutter recovers a local colour, and\n"
            + "        // the mix below pulls the remaining hard black towards the\n"
            + "        // sheet's own tone, because a monochrome sheet is a light map\n"
            + "        // for RA3's infantry shader, not a finished colour.\n"
            + "        if (uMono > 0.5) base = mix(uVoid * uTint, base, 0.55);\n"
            + "        if (tex.a < 0.5) base = uVoid * uTint;\n"
            + "    }\n"
            + "    // Room 颜色: a per-channel ratio that turns the sheet's own\n"
            + "    // faction colour into the chosen one. Multiplying is what keeps\n"
            + "    // the texture readable - a flat fill would erase the panel lines\n"
            + "    // and weathering - so the loss of light is paid back afterwards\n"
            + "    // with a luminance gain. Black means the side keeps its colour.\n"
            + "    if (uPass.r + uPass.g + uPass.b > 0.001) {\n"
            + "        float before = dot(base, vec3(0.299, 0.587, 0.114));\n"
            + "        base *= uPass;\n"
            + "        float after = dot(base, vec3(0.299, 0.587, 0.114));\n"
            + "        base *= clamp(before / max(after, 0.004), 0.5, 2.4);\n"
            + "    }\n"
            + "    gl_FragColor = vec4(base * vLight, 1.0);\n"
            + "}\n";

    private int program;
    private int aPos = -1;
    private int aNormal = -1;
    private int aUv = -1;
    private int uMvp = -1;
    private int uLightDir = -1;
    private int uAmbient = -1;
    private int uDiffuse = -1;
    private int uTexture = -1;
    private int uTextured = -1;
    private int uAlphaTest = -1;
    /** 1 = discard texels with alpha < 0.5 for this model (cutout sheets). */
    private float[] modelAlphaTest;
    /** True where the sheet was authored to tile and must use REPEAT, not CLAMP. */
    private boolean[] modelUvWrap;
    private int uTint = -1;
    private int uVoid = -1;
    private int uMono = -1;
    private int uPass = -1;
    /** Mesh-space height above which fragments are dropped, -1 for "no cut". */
    private int uCut = -1;
    /**
     * Per-side colour ratio, three floats per side, indexed by the renderer's
     * allegiance (0 allied, 1 soviet, 2 japan): house colour divided by the
     * colour the side's sheets were baked in, normalised so no channel clips.
     * A side whose entry is black keeps its baked colour.
     */
    private float[] teamTint;
    /** Side per instance, so a draw can look up its own offset. */
    private byte[] instanceTeam;

    /**
     * Per-instance visual scale and an optional second mesh drawn in the same
     * transform. The three factions put a structure up in three different ways
     * and the pack carries a mesh for each: the Allies' {@code _BLD} body, the
     * Soviets' {@code _SCAFFOLD} cage, the Empire's {@code _EGG} pod. Keeping
     * the extra mesh on the instance means a building under construction needs
     * no second object in the gameplay arrays - nothing to click, target or
     * count, and nothing to clean up when the sequence ends.
     */
    private float[] instanceScale;
    private int[] instanceExtra;
    /**
     * How much of a mesh is standing, as a fraction of its own height: 0 draws
     * nothing, 1 draws all of it, negative means "no cut at all".
     *
     * <p>The pack has no assembly animation for the Soviet cage or the imperial
     * pod - V91 established that by looking for one and finding nothing but a
     * crane hook - so the reveal is done here instead: the fragment shader
     * drops everything above a height that climbs from the ground up. That is
     * what a scaffold being erected and a building being assembled inside it
     * actually look like, and it costs one uniform.
     */
    private float[] instanceCut;
    /** Same, for the extra mesh drawn alongside (a cage coming down again). */
    private float[] instanceCutExtra;
    /** Debug: stretches clip playback by this factor, so a build can be caught. */
    private float clipTimeScale = 1f;
    /** Per-model stand-in colour for unpainted UV space. */
    private float[] modelVoid;
    /** 1 when the sheet is monochrome, i.e. a light map rather than a colour. */
    private float[] modelMono;
    private final float[] voidScratch = new float[3];

    /**
     * Per-model colour multiplier, applied in the fragment shader.
     *
     * <p>Infantry sheets are painted in greyscale: the Soviet anti vehicle
     * infantry's opaque texels average 147/150/150 with a saturation of 4, while
     * the barracks averages 81/84/65 with a saturation of 22. Buildings and
     * vehicles therefore carry their own colour, and the soldiers were drawn as
     * light-and-shade only, because RA3's infantry shader multiplies them by a
     * faction colour at draw time. Without that multiply a soldier renders flat
     * grey. Sheets whose saturation gives them away as grey get a faction tint
     * here; the rest keep 1,1,1.
     */
    private float[] modelTint;
    private String[] modelNames = new String[0];

    /**
     * Face culling mode: 0 = draw both sides, 1 = keep counter-clockwise
     * triangles, 2 = keep clockwise ones.
     *
     * <p>Drawing both sides is what makes the soldier look like a striped
     * shirt. Infantry meshes are double-walled in places (uniform over body),
     * and the inner wall's UVs sit on the empty half of the sheet, so wherever
     * the two walls are within a depth-buffer step of each other the black
     * inside wins and the model goes black-and-white. Buildings are single
     * walled and were never affected, which is why this went unnoticed.
     */
    private int cullMode = 0;
    private boolean alphaTest = false;
    private boolean noAlphaTest;   // --ez noalpha: the overdraw experiment

    public void setCullMode(int mode) {
        cullMode = mode;
    }

    /**
     * Per-side colour offsets for the room's 颜色 control, and the side each
     * instance belongs to.
     *
     * <p>Null (or a null team array) means "no recolour": the shader treats
     * black as disabled, so a battle launched without a colour costs nothing
     * but one uniform store per instance.
     */
    public void setTeamTint(float[] rgb, byte[] teamOfInstance) {
        teamTint = rgb;
        instanceTeam = teamOfInstance;
    }

    /** Debug: slows every clip down so a single pose can be photographed. */
    public void setClipTimeScale(float scale) {
        if (scale > 0f) clipTimeScale = scale;
    }

    /** Per-instance construction visuals; both arrays are read by reference. */
    public void setBuildVisuals(float[] scale, int[] extraMesh) {
        instanceScale = scale;
        instanceExtra = extraMesh;
    }

    /** Per-instance reveal fraction (0..1) for the body and the extra mesh. */
    public void setBuildCuts(float[] cut, float[] cutExtra) {
        instanceCut = cut;
        instanceCutExtra = cutExtra;
    }

    /**
     * Restarts a model's one-shot clip from frame zero.
     *
     * <p>Clips are timed off one clock per model, not per instance, so a
     * scaffold that has been sitting in the pack since load would already have
     * finished its build animation by the time the player puts a building down.
     * Construction assets are few and are only ever on screen for a couple of
     * seconds, so re-anchoring the model's start time when the sequence begins
     * is enough - and it keeps every scaffold in step, which is what the retail
     * game does too.
     */
    public void restartClip(int model) {
        if (model < 0 || model >= modelCount || clipNames == null) return;
        final int clip = startClip(model);
        if (clip < 0) return;   // rigid prop: nothing to animate
        clipCurrent[model] = clip;
        clipStartNanos[model] = System.nanoTime();
        clipFrame[model] = -1;
    }

    /**
     * Makes a model's current clip run over {@code seconds} instead of its own
     * length.
     *
     * <p>The Soviet cage clip is 500 frames at 24 fps - twenty seconds of a
     * crane hook going down and coming back up - while the cage itself is only
     * on screen for the three and a bit seconds a structure takes to go up. At
     * the asset's own rate the hook would barely move; stretched over the
     * sequence it lowers and lifts once, which is what the footage looks like.
     */
    public void stretchClip(int model, float seconds) {
        if (clipRate == null || clipNames == null || model < 0 || model >= modelCount) return;
        final int clip = clipCurrent[model];
        if (clip < 0 || clipNames[model] == null || clip >= clipNames[model].length) return;
        final int frames = clipFrames[model][clip];
        final int fps = clipFps[model][clip];
        if (frames <= 1 || fps <= 0 || seconds <= 0f) return;
        clipRate[model] = frames / (seconds * fps);
        Log.i(TAG, "stretch " + clipNames[model][clip] + " (" + frames + "f@" + fps
                + ") over " + seconds + "s, rate x" + clipRate[model]);
    }

    public void setAlphaTest(boolean on) {
        alphaTest = on;
    }

    /**
     * `--ez noalpha true` drops the alpha cut-out on every model.
     *
     * <p>A `discard` in the fragment shader forces the driver to shade before it
     * can depth-test, so a few thousand overlapping trees all pay full price for
     * pixels that never reach the screen. Turning the cut-out off is not a look
     * anyone wants - leaves go square - but the number it produces says whether
     * the overdraw theory is worth acting on.
     */
    public void setNoAlphaTest(boolean on) {
        noAlphaTest = on;
    }

    /** One model's cut-out threshold, with the debug override on top. */
    private float alphaTestOf(int model) {
        if (noAlphaTest) return 0f;
        if (modelAlphaTest != null && model >= 0 && model < modelAlphaTest.length) {
            return modelAlphaTest[model];
        }
        return alphaTest ? 1f : 0f;
    }

    /** Type names, in the same order as the arrays handed to setModels. */
    public void setModelNames(String[] names) {
        modelNames = names == null ? new String[0] : names;
    }

    /** Mean (max-min) of the opaque texels: near zero means a greyscale sheet. */
    private static float saturation(byte[] rgba) {
        long sum = 0;
        int n = 0;
        for (int i = 0; i + 3 < rgba.length; i += 4 * 13) {
            if ((rgba[i + 3] & 0xff) < 128) continue;
            final int r = rgba[i] & 0xff;
            final int g = rgba[i + 1] & 0xff;
            final int b = rgba[i + 2] & 0xff;
            sum += Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b));
            ++n;
        }
        return n == 0 ? 255f : (float) sum / n;
    }

    /**
     * True when this type is a character, i.e. the one family whose sheets are
     * deliberately painted in greyscale and tinted at draw time.
     *
     * <p>Saturation alone is not enough: `JapanPowerPlant`, `JapanNavyScoutShip`
     * and `JapanAntiInfantryVehicle` are also near-greyscale (5.7–6.5 measured),
     * but their sheets carry the colours the art department painted. Tinting
     * those turned power plants yellow and ships brown. Only a character token
     * at the *end* of the type name qualifies, so `AlliedAntiVehicleInfantry`
     * passes while `JapanAntiInfantryVehicle` does not.
     */
    private static boolean isCharacterSheet(String name) {
        final String n = name == null ? "" : name.toLowerCase(java.util.Locale.US);
        for (final String suffix : new String[]{
                "infantry", "ranger", "engineer", "sniper", "rocketeer",
                "trooper", "conscript", "commando", "spy"}) {
            if (n.endsWith(suffix)) return true;
        }
        // Tech-variant agents (e.g. JapanCommandoTech1) do not end in the
        // bare class name, but are still characters rather than vehicles.
        return n.contains("commando") && !n.contains("vehicle") && !n.contains("ship");
    }

    /** Faction tint for a greyscale sheet, read off the type name. */
    private static float[] factionTint(String name) {
        final String n = name == null ? "" : name;
        if (n.startsWith("Allied")) return new float[]{0.40f, 0.58f, 0.88f};
        if (n.startsWith("Soviet")) return new float[]{0.72f, 0.44f, 0.34f};
        if (n.startsWith("Japan")) return new float[]{0.78f, 0.68f, 0.40f};
        return new float[]{1f, 1f, 1f};
    }

    /**
     * Mean colour of the sheet's opaque texels, used as the stand-in for UV
     * space the sheet never painted.
     */
    private static float[] meanColor(byte[] rgba, float[] out) {        long r = 0, g = 0, b = 0;
        int n = 0;
        for (int i = 0; i + 3 < rgba.length; i += 4 * 7) {
            if ((rgba[i + 3] & 0xff) < 128) continue;
            r += rgba[i] & 0xff;
            g += rgba[i + 1] & 0xff;
            b += rgba[i + 2] & 0xff;
            ++n;
        }
        if (n == 0) {
            out[0] = out[1] = out[2] = 0.52f;
            return out;
        }
        out[0] = r / (n * 255f);
        out[1] = g / (n * 255f);
        out[2] = b / (n * 255f);
        return out;
    }

    /**
     * Grows the painted islands outwards into the transparent gutter.
     *
     * <p>Filling the void with one flat colour is what the first pass did, and
     * it is why the flak trooper's cannon reads as a grey slab: every void texel
     * got the same value regardless of which part of the sheet it neighbours.
     * Dilation instead copies the average of the nearby painted texels, so a
     * face that straddles the seam continues the colour of the part next to it.
     * Twenty-four passes reach 24 texels, which covers every gutter on a 128 px
     * character sheet; a sheet with no transparent texels returns after one.
     */
    private static void fillTransparent(byte[] rgba, int w, int h) {
        byte[] cur = rgba;
        byte[] next = new byte[rgba.length];
        for (int pass = 0; pass < 24; ++pass) {
            boolean changed = false;
            System.arraycopy(cur, 0, next, 0, cur.length);
            for (int y = 0; y < h; ++y) {
                for (int x = 0; x < w; ++x) {
                    final int o = (y * w + x) * 4;
                    if ((cur[o + 3] & 0xff) >= 8) continue;
                    int r = 0, g = 0, b = 0, n = 0;
                    for (int dy = -1; dy <= 1; ++dy) {
                        final int yy = y + dy;
                        if (yy < 0 || yy >= h) continue;
                        for (int dx = -1; dx <= 1; ++dx) {
                            final int xx = x + dx;
                            if (xx < 0 || xx >= w) continue;
                            final int q = (yy * w + xx) * 4;
                            if ((cur[q + 3] & 0xff) < 8) continue;
                            r += cur[q] & 0xff;
                            g += cur[q + 1] & 0xff;
                            b += cur[q + 2] & 0xff;
                            ++n;
                        }
                    }
                    if (n == 0) continue;
                    next[o] = (byte) (r / n);
                    next[o + 1] = (byte) (g / n);
                    next[o + 2] = (byte) (b / n);
                    // Mark as painted so the next pass can spread past this texel.
                    next[o + 3] = (byte) 255;
                    changed = true;
                }
            }
            final byte[] swap = cur;
            cur = next;
            next = swap;
            if (!changed) break;
        }
        if (cur != rgba) System.arraycopy(cur, 0, rgba, 0, rgba.length);
    }

    /**
     * Spreads colour into the transparent texels but leaves alpha alone, for
     * cutout sheets (walls with arch openings, fences, foliage): the RGB gutter
     * keeps mip filtering from pulling black into the edges, while alpha=0 is
     * still there for the shader to discard. Filling alpha the way characters
     * need would paint those openings solid.
     */
    private static void fillTransparentKeepAlpha(byte[] rgba, int w, int h) {
        final int n = w * h;
        boolean[] have = new boolean[n];
        for (int i = 0; i < n; ++i) have[i] = (rgba[i * 4 + 3] & 0xff) >= 8;
        byte[] cur = rgba;
        byte[] next = new byte[rgba.length];
        boolean[] nextHave = new boolean[n];
        boolean[] have2;
        for (int pass = 0; pass < 8; ++pass) {
            boolean changed = false;
            System.arraycopy(cur, 0, next, 0, cur.length);
            System.arraycopy(have, 0, nextHave, 0, n);
            for (int y = 0; y < h; ++y) {
                for (int x = 0; x < w; ++x) {
                    final int cell = y * w + x;
                    if (have[cell]) continue;
                    int r = 0, g = 0, b = 0, count = 0;
                    for (int dy = -1; dy <= 1; ++dy) {
                        final int yy = y + dy;
                        if (yy < 0 || yy >= h) continue;
                        for (int dx = -1; dx <= 1; ++dx) {
                            final int xx = x + dx;
                            if (xx < 0 || xx >= w) continue;
                            final int nb = yy * w + xx;
                            if (!have[nb]) continue;
                            final int q = nb * 4;
                            r += cur[q] & 0xff;
                            g += cur[q + 1] & 0xff;
                            b += cur[q + 2] & 0xff;
                            ++count;
                        }
                    }
                    if (count == 0) continue;
                    final int o = cell * 4;
                    next[o] = (byte) (r / count);
                    next[o + 1] = (byte) (g / count);
                    next[o + 2] = (byte) (b / count);
                    // alpha stays 0 on purpose: this texel is a hole.
                    nextHave[cell] = true;
                    changed = true;
                }
            }
            final byte[] swapBytes = cur;
            cur = next;
            next = swapBytes;
            final boolean[] swapHave = have;
            // `have`/`nextHave` are separate arrays, so the swap is real.
            System.arraycopy(nextHave, 0, swapHave, 0, n);
            have2 = swapHave;
            have = nextHave;
            nextHave = have2;
            if (!changed) break;
        }
        if (cur != rgba) System.arraycopy(cur, 0, rgba, 0, rgba.length);
    }

    /** Fraction of texels whose alpha is (nearly) zero. */
    private static float transparentFraction(byte[] rgba) {
        int clear = 0;
        final int texels = rgba.length / 4;
        for (int i = 0; i < texels; ++i) {
            if ((rgba[i * 4 + 3] & 0xff) < 8) ++clear;
        }
        return texels == 0 ? 0f : (float) clear / texels;
    }

    /**
     * Fraction of this model's own UVs that land on clear texels.
     *
     * <p>This is the only alpha measurement that answers the question the
     * renderer actually has. An RA3 sheet is an atlas - the painted islands are
     * scattered over a mostly empty page - so the page average says nothing
     * about what the model shows. Measured on the UVs instead: a Soviet power
     * plant samples 3.6% clear, a barracks 9%, a naval yard 15%, while a fern
     * card samples 46% and a grass card 75%. Judging the page rather than the
     * samples threw away whole structures whose sheet happened to have generous
     * margins; measured here, the two populations never overlap.
     */
    private static float uvClearFraction(float[] verts, byte[] rgba, int w, int h) {
        if (verts == null || rgba == null || w <= 0 || h <= 0) return 0f;
        final int n = verts.length / FPV;
        if (n <= 0) return 0f;
        // A few thousand samples separate a solid hull from a leaf card; every
        // vertex of a 50k-vertex mesh would only revisit the same islands.
        final int step = Math.max(1, n / 4000);
        int total = 0;
        int clear = 0;
        for (int i = 0; i < n; i += step) {
            final int o = i * FPV;
            final int x = Math.floorMod(Math.round(verts[o + 6] * w), w);
            final int y = Math.floorMod(Math.round((1f - verts[o + 7]) * h), h);
            if ((rgba[(y * w + x) * 4 + 3] & 0xff) < 8) ++clear;
            ++total;
        }
        return total == 0 ? 0f : (float) clear / total;
    }

    private int modelCount;
    private FloatBuffer[] buffers;
    private ByteBuffer[] rawBuffers;   // same memory as buffers, addressable by JNI
    private ShortBuffer[] indices;
    private int[] textureIds;
    private int[] textureSizes;

    // Animation: every model carries a small clip table, sampled on one clock.
    private String packPath;
    private String[][] clipNames;      // per model, per clip
    private int[][] clipFrames;
    private int[][] clipFps;
    private boolean[][] clipLoop;
    private int[] clipCurrent;         // which clip the model is playing
    private long[] clipStartNanos;     // when that clip started
    private float[] clipRate;          // per-model playback multiplier (1 = asset fps)
    private int[] clipFrame;           // last frame uploaded
    private int[] moveClip;            // locomotion segment, -1 when there is none
    private int[] idleLoop;            // segment to fall back to when standing still
    private boolean[] playingMove;     // is the model on its locomotion segment
    private float[] prevPos;           // per instance x,y,z of the previous frame
    private boolean[] modelMoved;
    private float[] modelRadius;       // half extent per model, mesh units      // scratch: did any instance of it travel
    private float[] modelTop;          // rest-pose top above the origin, mesh units
    /**
     * Six floats per model: min x, max x, min y, max y, min z, max z of the rest
     * pose. The far box is built from this rather than from the radius, because
     * a rock that is twice as long as it is wide would otherwise become a
     * square twice as big as the rock.
     */
    private float[] modelBox;
    private int animatedModels;
    private int animFrameCounter;
    private long skinNanos;
    private long skinNanosAtLog;
    private int skinCallsAtLog;
    private long skinWallNanos;  // real time spent in the pose phase this frame
    /** Frames since the last log that skipped the fan-out and ran serial. */
    private int skinSerialFrames;
    private int skinCalls;

    // V107: per-frame skin jobs. The native pose call is pure CPU work over a
    // private destination buffer, so it can run on other cores while the render
    // thread keeps its GL context to itself. Nothing here is touched by a
    // worker except the per-job scalar slots and each instance's own ByteBuffer.
    private SkinWorker[] skinWorkers;
    private int skinThreads = 1;
    private int[] jobSlot, jobModel, jobClip, jobFrame, jobOk, jobKind;
    private ByteBuffer[] jobDst;
    private long[] jobNanos;
    /** Frame each animated model will hold after the pending pose jobs commit. */
    private int[] plannedFrame;
    private int jobCount;
    /**
     * One 4x4 model-view-projection matrix per instance, filled on the worker
     * threads. Three thousand instances cost about 2 ms of pure Java maths per
     * frame, which is the single largest thing on this thread that does not
     * need a GL context.
     */
    private float[] instMvp;
    /** Flattened xyz + yaw + draw scale, so workers read one array each. */
    private float[] instPos;
    private float[] instYaw;
    private float[] instDrawScale;
    private FloatBuffer[] drawVb;
    private boolean[] drawHeld;
    private boolean[] drawVisible;

    private final float[] modelMatrix = new float[16];
    private final float[] mvp = new float[16];
    private int drawnInstances;
    /**
     * Vertices handed to the driver this frame, merged chunks and per-instance
     * draws together. Frame time alone cannot say whether a view is limited by
     * what is submitted or by how many pixels it covers; this can.
     */
    private long vertsDrawn;
    /**
     * Per-instance frustum culling. A big map carries thousands of static
     * props and the camera shows a fraction of it; before this, cannes drew
     * 3553 instances every frame at ~13 us each whether they were on screen
     * or a mile behind the camera. Sphere against six planes from the same
     * matrix the shader uses, so "culled" and "off screen" cannot disagree.
     * `--ez nocull true` turns it off for A/B.
     */
    private boolean cullInstances = true;
    private boolean lightWithYaw = true;
    /** World-space sun for this frame, so an instance can rotate it into mesh space. */
    private float lightX, lightY, lightZ;
    private final float[] frustum = new float[24];
    private boolean cullDebug;          // one line on the first culled instance
    private boolean cullLogged;
    private boolean planesLogged;
    private boolean animationEnabled = true;
    /** Debug: pin every model to this frame of its start clip, -1 = play. */
    private int fixedFrame = -1;

    /**
     * Stagger identical units. Every drawing slot owns a skinned vertex buffer
     * and samples the clip at a phase derived from its world position, so a row
     * of soldiers no longer marches in lockstep. The old shared-buffer behaviour
     * is one debug switch away (--ez stagger false).
     */
    private boolean staggerAnimation = true;
    private ByteBuffer[] slotRaw;
    private FloatBuffer[] slotFb;
    private int[] slotModel;            // model last skinned into each slot
    private int[] slotFrame;            // frame last skinned into each slot
    private boolean staggerLog;         // one-shot dump of slot phases
    private boolean staggerLogged;

    /**
     * Merged static props: scenery has no owner, no clip and no build
     * fraction, so its transform is fixed for the life of the map. Baking
     * those transforms into one vertex buffer per model turns a few thousand
     * draw calls into a few dozen, which is what a zoomed-out view needs:
     * culling only helps while the camera is close.
     */
    private boolean propBatching = true;
    private boolean[] batchSkip = new boolean[0];   // per instance: drawn already
    private FloatBuffer[] batchVerts = new FloatBuffer[0];
    private ShortBuffer[] batchIndices = new ShortBuffer[0];
    private int[] batchIndexCount = new int[0];
    private int[] batchModel = new int[0];
    private int[] batchInstances = new int[0];      // props merged into the chunk
    private float[] batchBounds = new float[0];     // cx, cy, cz, r per chunk
    private int batchChunks;
    private int batchedInstances;
    private long batchBytes;

    /**
     * Far stand-ins, one per merged chunk: a box per prop, sized to the model's
     * own bounds and coloured with the model's mean texture colour. Only drawn
     * when the chunk is small on screen, where the real mesh is a few pixels
     * and its detail cannot survive anyway.
     */
    private FloatBuffer[] farVerts = new FloatBuffer[0];
    private ShortBuffer[] farIndices = new ShortBuffer[0];
    private int[] farIndexCount = new int[0];
    private int[] farInstances = new int[0];
    private long farBytes;
    private float[] farPropRadius = new float[0];   // per chunk: one prop's half width, world units
    private int farDraws;               // chunks drawn as boxes this frame
    private int farVertsDrawn;          // props that were boxes this frame

    /**
     * Geometry that never changes, kept on the GPU instead of in a Java array.
     *
     * <p>A client-side float array is not a buffer the driver keeps: every draw
     * that points at one makes the GL implementation copy the whole array into
     * the GPU first. The merged scenery is tens of MB and the terrain 22 MB, so
     * that copy was happening once a frame - which is exactly the "it is the
     * vertex submission, not the fill" V100 measured without explaining.
     *
     * <p>Uploaded once into real buffer objects the per-frame cost is a bind,
     * and the Java copy can be dropped afterwards, so the merge stops spending
     * heap on something the GPU already owns. Animating models are excluded:
     * their vertices are rewritten in place every pose.
     *
     * <p>{@code --ez novbo true} keeps the old client-array path, which is what
     * the A/B was shot against.
     */
    private boolean useVbo = true;
    private int[] batchVbo = new int[0];
    private int[] batchIbo = new int[0];
    private int[] batchVertexCount = new int[0];   // per chunk, for the vertex count
    private int[] farVbo = new int[0];
    private int[] farIbo = new int[0];
    private int[] modelVbo = new int[0];
    private int[] modelIbo = new int[0];
    /** Frozen pose per model, shared by every distant instance of it. */
    private int[] heldVbo = new int[0];
    private ByteBuffer[] heldRaw = new ByteBuffer[0];
    private FloatBuffer[] heldFb = new FloatBuffer[0];
    /** The buffer each model's GPU copy was made from; identity says when to redo it. */
    private FloatBuffer[] modelVboSrc = new FloatBuffer[0];
    private long modelGpuBytes;
    private int vboUploads;

    /** Camera, so a chunk's on-screen size can be measured without a matrix. */
    private float eyeX, eyeY, eyeZ;
    /** Pixels per world unit at one unit of distance: h / (2 tan(fov/2)). */
    private float pxPerUnit = 800f;
    /** Diameter in pixels below which a prop becomes a box. */
    private static final float LOD_PX = 10f;
    /**
     * Diameter in pixels below which a unit stops re-skinning.
     *
     * <p>A skinned instance costs about 170 us of native code and a fresh copy
     * of its mesh every frame. At eight pixels across, one leg of a walk cycle
     * is a fraction of one pixel, so the pose is pinned at whatever phase the
     * instance already had and the slot is never refilled. Measured on the
     * whole-map camera this is the difference between 21 ms of skinning per
     * frame and none.
     */
    private static final float FREEZE_POSE_PX = 60f;
    private boolean lodEnabled = true;
    private boolean freezeFarPoses = true;
    private int frozenPoses;           // instances holding a pose this frame
    private int heldVboDraws;          // of those, how many drew from the GPU copy
    /** Set by the renderer once per frame; a map cell is drawn whole or as boxes. */
    private int whiteTexture;

    public void setViewParams(float x, float y, float z, float pxPerUnitAtOne) {
        eyeX = x;
        eyeY = y;
        eyeZ = z;
        pxPerUnit = pxPerUnitAtOne;
    }

    /** Diagnostic: `--ez nolod true` keeps every prop at full detail. */
    public void setLodEnabled(boolean on) {
        lodEnabled = on;
    }

    /** Diagnostic: `--ez nofarpose true` re-skins distant units every frame. */
    public void setFreezeFarPoses(boolean on) {
        freezeFarPoses = on;
    }

    /**
     * Number of CPU threads used for animation poses. One means the old
     * in-order path; the default is four on this 8-core device.
     */
    public void setSkinThreads(int n) {
        final int want = Math.max(1, Math.min(8, n));
        if (want == skinThreads && (skinWorkers != null || want == 1)) return;
        stopSkinWorkers();
        skinThreads = want;
        if (want > 1) startSkinWorkers(want);
    }

    /**
     * Long-lived pose workers with a generation barrier.
     *
     * <p>An ExecutorService submit plus Future.get per frame was measurably
     * worse than the work it carried: waking four parked threads and joining
     * them cost 0.5-3.5 ms depending on the scheduler, for about 2 ms of actual
     * pose maths. These threads stay alive, spin briefly for the next
     * generation, then park; the render thread publishes a generation number
     * and spins on the completion counter. No allocation, no lock, no wake-up
     * latency in the common case.
     */
    private static final class SkinWorker extends Thread {
        private final ModelPass owner;
        private final int index;
        private volatile boolean running = true;

        SkinWorker(ModelPass owner, int index) {
            super("ra3-pose-" + index);
            this.owner = owner;
            this.index = index;
            // Normal priority. Raising it to NORM+2 made the workers contend
            // with the render thread it is supposed to help: 200 units went
            // from 1346-1857 us to 1840-2028 us. Lowering it to NORM-1 pushed
            // them onto the little cores instead. Neither is a fix, and both
            // are evidence that the slice is too small to schedule well.
            setPriority(Thread.NORM_PRIORITY);
            setDaemon(true);
        }

        void shutdown() {
            running = false;
            LockSupport.unpark(this);
        }

        @Override
        public void run() {
            int seen = 0;
            while (running) {
                final int gen = owner.skinGeneration;
                if (gen == seen) {
                    // Woken by an explicit unpark from the render thread. The
                    // timeout is only a safety net for a lost wake-up, and it
                    // is deliberately short: when it did fire it cost a whole
                    // frame, which showed up as a 3.5 ms pose phase against
                    // 0.8 ms serial.
                    LockSupport.parkNanos(this, 400_000L);
                    continue;
                }
                seen = gen;
                owner.runSlice(index);
                owner.skinDone.incrementAndGet();
            }
        }
    }

    /**
     * Performance cores on this SoC, for diagnostics.
     *
     * <p>Kept because the log's thread count is meaningless without it: three
     * workers are a sensible ask on four 2.8 GHz cores and a bad one on eight
     * cores split 4x2.0 + 3x2.8 + 1x3.36 GHz. Not used to pick the default any
     * more - that is serial, on the measurement.
     */
    public static int performanceCores() {
        int big = 0;
        for (int i = 0; ; ++i) {
            final String path = "/sys/devices/system/cpu/cpu" + i + "/cpufreq/cpuinfo_max_freq";
            final String freq = readFirstLine(path);
            if (freq == null) break;
            try {
                if (Long.parseLong(freq.trim()) >= 2_400_000L) ++big;
            } catch (NumberFormatException ignored) {
                // A core that will not say how fast it is does not count.
            }
        }
        return big;
    }

    private static String readFirstLine(String path) {
        try (java.io.BufferedReader r = new java.io.BufferedReader(
                new java.io.FileReader(path))) {
            return r.readLine();
        } catch (java.io.IOException e) {
            return null;
        }
    }

    private volatile int skinGeneration;
    private final java.util.concurrent.atomic.AtomicInteger skinDone =
            new java.util.concurrent.atomic.AtomicInteger();

    private void startSkinWorkers(int n) {
        skinWorkers = new SkinWorker[n];
        skinGeneration = 0;
        for (int i = 0; i < n; ++i) {
            skinWorkers[i] = new SkinWorker(this, i);
            skinWorkers[i].start();
        }
    }

    private void stopSkinWorkers() {
        if (skinWorkers == null) return;
        ++skinGeneration;   // let any parked worker notice `running`
        for (SkinWorker w : skinWorkers) w.shutdown();
        skinWorkers = null;
    }

    public int skinThreads() {
        return skinThreads;
    }

    /** Reset the per-frame job lists and make sure the scratch arrays fit. */
    private void prepareSkinFrame(int count) {
        jobCount = 0;
        if (drawVb == null || drawVb.length < count) {
            drawVb = new FloatBuffer[count];
            drawHeld = new boolean[count];
            drawVisible = new boolean[count];
            instMvp = new float[count * 16];
            instPos = new float[count * 3];
            instYaw = new float[count];
            instDrawScale = new float[count];
        } else {
            Arrays.fill(drawVisible, 0, count, false);
        }
        // The list holds two kinds of work: one pose per visible instance, and
        // one pose per animated model. A map can have more models than instances
        // (a fresh tutorial camp is 27 units over 100+ models), so size for the
        // larger of the two or the animation pass runs off the end.
        final int need = Math.max(count, modelCount);
        if (jobSlot == null || jobSlot.length < need) {
            jobSlot = new int[need];
            jobModel = new int[need];
            jobClip = new int[need];
            jobFrame = new int[need];
            jobOk = new int[need];
            jobKind = new int[need];
            jobDst = new ByteBuffer[need];
            jobNanos = new long[need];
        }
    }

    /** Fan the collected poses out, wait, then commit the successful ones. */
    private void runSkinJobs() {
        runSkinJobs(null, 0, 1f);
    }

    /**
     * Same fan-out, plus the per-instance MVP maths when a projection is
     * supplied. Both kinds of work go into one batch so the threads are woken
     * once and the render thread waits once: a submit/join pair costs about
     * 40 us here, which is more than a single chunk of either job.
     */
    private void runSkinJobs(float[] projection, int count, float scale) {
        final boolean doMvp = projection != null && instMvp != null;
        if (jobCount == 0 && !doMvp) return;
        // Publish the frame's parameters before the workers are told to go.
        frameProjection = projection;
        frameCount = count;
        frameScale = scale;
        frameDoMvp = doMvp;
        if (skinWorkers == null) {
            // Single-threaded build: do the poses inline and the maths inline.
            for (int j = 0; j < jobCount; ++j) {
                final long t0 = System.nanoTime();
                jobOk[j] = NativeBridge.nativeModelPackSkin(
                        packPath, jobModel[j], jobClip[j], jobFrame[j], jobDst[j]);
                jobNanos[j] = System.nanoTime() - t0;
            }
            commitSkinJobs();
            if (doMvp) computeMvpRange(projection, count, scale, 0, count, skinScratch);
            return;
        }
        final int n = skinWorkers.length;
        // Task granularity decides whether fanning out is a win at all. Waking
        // a worker and collecting its result costs a few tens of microseconds,
        // and a frame of scenery/MVP work is only a few hundred microseconds of
        // arithmetic, so fanning out a light frame spends more on handoff than
        // it saves. The threshold is a slice count, not a byte count: each
        // thread wants at least a couple of pose calls and a decent run of
        // matrices before the wake-up is paid for.
        final int mvpPerThread = doMvp ? count / (n + 1) : 0;
        // The matrix range is the only part large enough to matter: 300+
        // instances of two trig calls each. Below that the measured cost of a
        // fan-out exceeded the work it split, so stay serial.
        final boolean worthIt = (jobCount >= 2 * n && mvpPerThread >= 128)
                || mvpPerThread >= 256;
        if (!worthIt) {
            ++skinSerialFrames;
            for (int j = 0; j < jobCount; ++j) {
                final long t0 = System.nanoTime();
                jobOk[j] = NativeBridge.nativeModelPackSkin(
                        packPath, jobModel[j], jobClip[j], jobFrame[j], jobDst[j]);
                jobNanos[j] = System.nanoTime() - t0;
            }
            commitSkinJobs();
            if (doMvp) computeMvpRange(projection, count, scale, 0, count, skinScratch);
            return;
        }
        skinDone.set(0);
        ++skinGeneration;
        // Publish, then wake: a worker parked on its timeout would otherwise sit
        // out the rest of a 2 ms interval while the render thread spins on the
        // completion counter. The unpark is what makes the fan-out cheap; the
        // timeout is only there so a lost wake-up cannot wedge the frame.
        for (SkinWorker w : skinWorkers) LockSupport.unpark(w);
        // The render thread keeps a slice instead of idling in the spin: with
        // workers on slices 0..n-1 the render thread would otherwise burn one
        // core waiting for work it could have done itself.
        runSlice(n);
        final long deadline = System.nanoTime() + 8_000_000L;
        while (skinDone.get() < n) {
            if (System.nanoTime() > deadline) {
                Log.w(TAG, "pose workers late (" + skinDone.get() + "/" + n + "), continuing");
                break;
            }
            Thread.onSpinWait();
        }
        commitSkinJobs();
    }

    /** Frame parameters a worker reads; written before the generation bump. */
    private volatile float[] frameProjection;
    private volatile int frameCount;
    private volatile float frameScale;
    private volatile boolean frameDoMvp;

    /** One slice of this frame's work: pose jobs, then a matrix range. */
    private void runSlice(int index) {
        // The render thread is slice `n`, so the divisor is one more than the
        // number of workers. Getting this wrong makes the last worker and the
        // render thread skin the same instances twice.
        final int slices = skinWorkers.length + 1;
        final int jFrom = index * jobCount / slices;
        final int jTo = (index + 1) * jobCount / slices;
        for (int j = jFrom; j < jTo; ++j) {
            final long t0 = System.nanoTime();
            jobOk[j] = NativeBridge.nativeModelPackSkin(
                    packPath, jobModel[j], jobClip[j], jobFrame[j], jobDst[j]);
            jobNanos[j] = System.nanoTime() - t0;
        }
        if (frameDoMvp) {
            final int mFrom = index * frameCount / slices;
            final int mTo = (index + 1) * frameCount / slices;
            computeMvpRange(frameProjection, frameCount, frameScale, mFrom, mTo, skinScratch);
        }
    }

    /** Per-worker matrix scratch, indexed by the caller's own thread slot. */
    private final ThreadLocal<float[][]> skinScratch = new ThreadLocal<float[][]>() {
        @Override
        protected float[][] initialValue() {
            return new float[][]{new float[16], new float[16]};
        }
    };

    private void computeMvpRange(float[] projection, int count, float scale,
                                 int from, int to, ThreadLocal<float[][]> scratch) {
        final float[][] work = scratch.get();
        final float[] model = work[0];
        final float[] mvpOut = work[1];
        for (int i = from; i < to; ++i) {
            if (!drawVisible[i]) continue;
            final float drawScale = instDrawScale[i];
            Matrix.setIdentityM(model, 0);
            Matrix.translateM(model, 0, instPos[i * 3], instPos[i * 3 + 1], instPos[i * 3 + 2]);
            Matrix.rotateM(model, 0, (float) Math.toDegrees(-instYaw[i]), 0f, 1f, 0f);
            Matrix.scaleM(model, 0, drawScale, drawScale, drawScale);
            Matrix.multiplyMM(mvpOut, 0, projection, 0, model, 0);
            System.arraycopy(mvpOut, 0, instMvp, i * 16, 16);
        }
    }

    /** Commit the finished pose jobs; only valid after every worker has joined. */
    private void commitSkinJobs() {
        for (int j = 0; j < jobCount; ++j) {
            final int slot = jobSlot[j];
            skinNanos += jobNanos[j];
            ++skinCalls;
            ++animFrameCounter;
            if (jobOk[j] > 0) {
                if (jobKind[j] == 0) {
                    slotModel[slot] = jobModel[j];
                    slotFrame[slot] = jobFrame[j];
                } else {
                    clipFrame[slot] = jobFrame[j];
                }
            } else if (jobKind[j] == 0) {
                // A failed pose must not leave the instance pointing at a slot
                // that was never written; the rest pose is still valid.
                drawVb[slot] = buffers[jobModel[j]];
            } else {
                clipCurrent[slot] = -1;
            }
        }
    }

    /** True when a unit is too small on screen for its pose to read at all. */
    private boolean poseInvisible(int model, float drawScale, float[] inst, int o) {
        if (!freezeFarPoses) return false;
        final float r = radiusOf(model) * drawScale;
        if (r <= 0f) return false;
        final float dx = inst[o + 1] - eyeX;
        final float dy = inst[o + 2] - eyeY;
        final float dz = inst[o + 3] - eyeZ;
        final float dist = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        return 2f * r * pxPerUnit / Math.max(dist, 1e-3f) < FREEZE_POSE_PX;
    }
    /** Short indices cap a single chunk at 65535 vertices. */
    private static final int BATCH_VERTEX_LIMIT = 60000;
    /** Below this many placements a model stays one chunk. */
    private static final int CELL_SPLIT_MIN = 12;
    /** Cells per side for the spatial split; 6 keeps a chunk near one cell. */
    private static final int CELL_SPLIT_MAX = 6;
    /**
     * Ceiling for the merged buffers.
     *
     * <p>Since V103 the merge is not a second permanent copy - each chunk is
     * uploaded the first time it is drawn and its Java array dropped - so this
     * only has to cover the one-off peak while the bake still holds all of
     * them. That peak is real (the first attempt took the process out on a
     * 256 MB heap), so the ceiling stays. Raising it to 128 MB on cannes
     * produced the same 470 chunk draws and the same 3328 merged props: the
     * props still drawn one at a time are one-off placements and sided or
     * moving objects, which never qualified, not groups the budget refused.
     */
    private static final long BATCH_BYTE_BUDGET = 64L << 20;

    /** Diagnostic switch: `--ez nopropbatch true` keeps the old per-instance path. */
    public void setPropBatching(boolean on) {
        propBatching = on;
    }

    /**
     * Diagnostic switch: drop every clip so the pack's own vertices are drawn
     * untouched. Comparing the two tells a broken skin from a broken mesh.
     */
    public void setAnimationEnabled(boolean on) {
        animationEnabled = on;
    }

    /** Uploads decoded vertex/index/texture data; must run on the GL thread. */
    public void setModels(String packPath, float[][] verts, short[][] tris, int[][] texSize,
                          byte[][] texPixels) {
        releaseTextures();
        // A new pack means the old meshes mean nothing: their GPU copies have to
        // go with them, or the next map would draw the previous one's trees.
        deleteBuffers(modelVbo);
        deleteBuffers(modelIbo);
        deleteBuffers(heldVbo);
        modelGpuBytes = 0;
        this.packPath = packPath;
        modelCount = verts == null ? 0 : verts.length;
        modelVbo = new int[modelCount];
        modelIbo = new int[modelCount];
        modelVboSrc = new FloatBuffer[modelCount];
        // One frozen pose per model for the units too small to animate. The
        // array is rebuilt with the pack, so an old map's poses cannot leak into
        // the next one.
        heldVbo = new int[modelCount];
        heldRaw = new ByteBuffer[modelCount];
        heldFb = new FloatBuffer[modelCount];
        buffers = new FloatBuffer[modelCount];
        rawBuffers = new ByteBuffer[modelCount];
        indices = new ShortBuffer[modelCount];
        textureIds = new int[modelCount];
        textureSizes = new int[modelCount];
        clipNames = new String[modelCount][];
        clipFrames = new int[modelCount][];
        clipFps = new int[modelCount][];
        clipLoop = new boolean[modelCount][];
        clipCurrent = new int[modelCount];
        clipStartNanos = new long[modelCount];
        clipRate = new float[modelCount];
        java.util.Arrays.fill(clipRate, 1f);
        clipFrame = new int[modelCount];
        moveClip = new int[modelCount];
        idleLoop = new int[modelCount];
        playingMove = new boolean[modelCount];
        modelMoved = new boolean[modelCount];
        modelRadius = new float[modelCount];
        modelTop = new float[modelCount];
        modelBox = new float[modelCount * 6];
        modelTint = new float[modelCount * 3];
        java.util.Arrays.fill(modelTint, 1f);
        modelMono = new float[modelCount];
        modelVoid = new float[modelCount * 3];
        modelAlphaTest = new float[modelCount];
        modelUvWrap = new boolean[modelCount];
        java.util.Arrays.fill(modelVoid, 0.52f);
        animatedModels = 0;
        // Slot buffers are sized from the instance list at draw time, which is
        // not known here; drop the old generation so a new pack cannot reuse
        // buffers whose model indices no longer mean anything.
        slotRaw = null;
        slotFb = null;
        slotModel = null;
        slotFrame = null;
        for (int i = 0; i < modelCount; ++i) {
            // A broken pack entry leaves a null slot in the arrays the loader
            // builds. Keep the index stable (instances refer to it) but draw
            // nothing instead of throwing on the GL thread.
            if (verts[i] == null) verts[i] = new float[0];
            if (tris[i] == null) tris[i] = new short[0];
            // Horizontal half-extent of the rest pose: the selection ring has to
            // fit around a tank as well as around a soldier.
            float rx = 0f, rz = 0f, top = 0f;
            float minX = 0f, maxX = 0f, minY = 0f, maxY = 0f, minZ = 0f, maxZ = 0f;
            float uMin = 1e9f, uMax = -1e9f, vMin = 1e9f, vMax = -1e9f;
            for (int v = 0; v + 7 < verts[i].length; v += 8) {
                minX = Math.min(minX, verts[i][v]);
                maxX = Math.max(maxX, verts[i][v]);
                minY = Math.min(minY, verts[i][v + 1]);
                maxY = Math.max(maxY, verts[i][v + 1]);
                minZ = Math.min(minZ, verts[i][v + 2]);
                maxZ = Math.max(maxZ, verts[i][v + 2]);
                rx = Math.max(rx, Math.abs(verts[i][v]));
                rz = Math.max(rz, Math.abs(verts[i][v + 2]));
                top = Math.max(top, verts[i][v + 1]);
                uMin = Math.min(uMin, verts[i][v + 6]);
                uMax = Math.max(uMax, verts[i][v + 6]);
                vMin = Math.min(vMin, verts[i][v + 7]);
                vMax = Math.max(vMax, verts[i][v + 7]);
            }
            // A sheet is either an atlas (UVs sit inside 0..1 and a texel past
            // the edge is float noise, so clamping is right) or a tiling sheet
            // (the artists ran past 1.0 on purpose - the advanced reactor spans
            // v 0..1.96). Clamping those pins a whole row of pixels across a
            // wall, so the wrap mode follows the data instead of the guess.
            modelUvWrap[i] = uMin < -0.02f || uMax > 1.02f || vMin < -0.02f || vMax > 1.02f;
            if (modelUvWrap[i] && i < modelNames.length) {
                Log.i(TAG, String.format(java.util.Locale.US,
                        "tiling sheet #%d %s u %.2f..%.2f v %.2f..%.2f -> REPEAT",
                        i, modelNames[i], uMin, uMax, vMin, vMax));
            }
            modelRadius[i] = Math.max(rx, rz);
            {
                final int o = i * 6;
                modelBox[o] = minX;
                modelBox[o + 1] = maxX;
                modelBox[o + 2] = minY;
                modelBox[o + 3] = maxY;
                modelBox[o + 4] = minZ;
                modelBox[o + 5] = maxZ;
            }
            // Rest-pose height above the instance origin. Picking needs it: a
            // soldier's body is drawn a model-height above the ground point
            // the renderer instances him at, so a tap on his chest is tens of
            // pixels from his feet - which is where the old pick looked.
            modelTop[i] = top;
            rawBuffers[i] = ByteBuffer.allocateDirect(verts[i].length * 4)
                    .order(ByteOrder.nativeOrder());
            buffers[i] = rawBuffers[i].asFloatBuffer();
            buffers[i].put(verts[i]).position(0);
            // A clip is only useful when the entry actually carries one; the
            // rest pose already in the buffer stays valid otherwise.
            clipCurrent[i] = -1;
            clipFrame[i] = -1;
            moveClip[i] = -1;
            idleLoop[i] = -1;
            final String[] names = packPath == null || !animationEnabled
                    || !NativeBridge.nativeModelPackHasAnim(packPath, i)
                    ? null : NativeBridge.nativeModelPackClips(packPath, i);
            if (names != null && names.length > 0) {
                clipNames[i] = names;
                clipFrames[i] = new int[names.length];
                clipFps[i] = new int[names.length];
                clipLoop[i] = new boolean[names.length];
                boolean playable = false;
                for (int c = 0; c < names.length; ++c) {
                    final int[] info = NativeBridge.nativeModelPackClipInfo(packPath, i, c);
                    if (info == null) continue;
                    clipFrames[i][c] = info[0];
                    clipFps[i][c] = Math.max(1, info[1]);
                    clipLoop[i][c] = info[2] != 0;
                    // A construction clip is a one-shot whatever its header says:
                    // the Allied bodies carry the assembly in `_BLD` and flag it
                    // as a loop, so the building would take itself apart and put
                    // itself back together for as long as it stood there.
                    if (isBuild(names[c])) clipLoop[i][c] = false;
                    playable |= info[0] > 1;
                }
                if (playable) {
                    clipCurrent[i] = startClip(i);
                    moveClip[i] = findClip(i, true);
                    idleLoop[i] = findClip(i, false);
                    playingMove[i] = isMove(names[clipCurrent[i]]);
                    ++animatedModels;
                    Log.i(TAG, "animated model " + i + " clips=" + names.length
                            + " start=" + names[clipCurrent[i]]
                            + " frames=" + clipFrames[i][clipCurrent[i]]
                            + " move=" + (moveClip[i] >= 0 ? names[moveClip[i]] : "-"));
                }
            }
            indices[i] = ByteBuffer.allocateDirect(tris[i].length * 2)
                    .order(ByteOrder.nativeOrder()).asShortBuffer();
            indices[i].put(tris[i]).position(0);
            if (texSize != null && texPixels != null && i < texSize.length
                    && texSize[i][0] > 0 && texPixels[i] != null
                    && texPixels[i].length >= texSize[i][0] * texSize[i][1] * 4) {
                final int[] ids = new int[1];
                GLES20.glGenTextures(1, ids, 0);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0]);
                // Both readings come off the sheet as authored, before the
                // gutter gets filled in: saturation decides whether this is a
                // monochrome sheet, the mean colour is the fallback for texels
                // the dilation cannot reach.
                final String modelName = i < modelNames.length ? modelNames[i] : "";
                final float sheetSaturation = saturation(texPixels[i]);
                if (sheetSaturation < 8f && isCharacterSheet(modelName)) {
                    final float[] t = factionTint(modelName);
                    modelTint[i * 3] = t[0];
                    modelTint[i * 3 + 1] = t[1];
                    modelTint[i * 3 + 2] = t[2];
                    modelMono[i] = 1f;
                    Log.i(TAG, String.format(java.util.Locale.US,
                            "faction sheet #%d %s sat=%.2f tint=%.2f/%.2f/%.2f",
                            i, modelName, sheetSaturation, t[0], t[1], t[2]));
                }
                meanColor(texPixels[i], voidScratch);
                modelVoid[i * 3] = voidScratch[0];
                modelVoid[i * 3 + 1] = voidScratch[1];
                modelVoid[i * 3 + 2] = voidScratch[2];
                // Scenery sheets punch holes (arch openings, railings, leaves)
                // by alpha, so those must keep their alpha and be discarded in
                // the shader. Character sheets go the other way - a fifth of
                // their UVs sit in the empty gutter, so filling it in is what
                // keeps a soldier from turning into a sieve.
                //
                // Where the alpha is measured decides this, and it has to be on
                // the UVs, not on the sheet. V125 read the page average and
                // concluded that anything above 35% clear was a stencil; but a
                // page average is not a stencil. The Soviet power plant's sheet
                // is a third empty and still samples only 3.6% clear texels -
                // under that rule the whole building was discarded in the
                // fragment shader and simply did not exist on screen, which
                // reads as "missing model", not "wrong texture". Measured on the
                // UVs the two populations separate cleanly: solids sit at
                // 0-16%, foliage cards at 46-75%. 30% is the gap.
                final float clear = uvClearFraction(verts[i], texPixels[i],
                        texSize[i][0], texSize[i][1]);
                final boolean characterSheet = isCharacterSheet(modelName);
                final boolean cutout = modelMono[i] < 0.5f && !characterSheet
                        && clear > 0.30f && clear < 0.9f;
                modelAlphaTest[i] = cutout ? 1f : 0f;
                if (cutout) {
                    fillTransparentKeepAlpha(texPixels[i], texSize[i][0], texSize[i][1]);
                } else {
                    fillTransparent(texPixels[i], texSize[i][0], texSize[i][1]);
                }
                final ByteBuffer pixels = ByteBuffer.allocateDirect(texPixels[i].length)
                        .order(ByteOrder.nativeOrder());
                pixels.put(texPixels[i]).position(0);
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
                        texSize[i][0], texSize[i][1], 0,
                        GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels);
                GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER,
                        GLES20.GL_LINEAR_MIPMAP_LINEAR);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER,
                        GLES20.GL_LINEAR);
                // Clamp, not repeat. These sheets are atlases: a UV a hair
                // past 1.0 - which a few meshes carry as float noise - wrapped
                // to the opposite edge and painted a strip of somebody else's
                // texture across the model. W3D has no tiled-texture semantics,
                // so there is nothing REPEAT was buying here.
                final int wrap = modelUvWrap != null && i < modelUvWrap.length && modelUvWrap[i]
                        ? GLES20.GL_REPEAT : GLES20.GL_CLAMP_TO_EDGE;
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, wrap);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, wrap);
                textureIds[i] = ids[0];
                textureSizes[i] = texSize[i][0];
            }
        }
        Log.i(TAG, "model pass loaded " + modelCount + " meshes, "
                + animatedModels + " animated");
    }

    /**
     * Poses every animated model to the current wall clock frame.
     *
     * Skinning happens in native code and writes straight into the vertex
     * buffers the draw call is about to read, so there is no upload here: the
     * JNI call only does the arithmetic. A model whose frame did not change is
     * skipped, which is most of them at 24 fps on a 60 Hz display.
     */
    /** True when the clip name says this is a construction animation. */
    private static boolean isBuild(String name) {
        return name != null && (name.contains("_BLD") || name.contains("_BUILD"));
    }

    /**
     * True when the clip name says this is a locomotion segment.
     *
     * <p>RA3 spells these three ways: {@code _MOVA} on vehicles, {@code _RUNA}
     * on infantry, {@code _WLKA} on anything that only walks. Having a move clip
     * at all is what makes an entry a unit rather than a building, so the
     * renderer uses it as the test when it decides what may travel.
     */
    private static boolean isMove(String name) {
        return name != null
                && (name.contains("_MOV") || name.contains("_RUN") || name.contains("_WLK"));
    }

    /** Half the horizontal extent of a model's rest pose, in mesh units. */
    public float radiusOf(int model) {
        return model >= 0 && modelRadius != null && model < modelRadius.length
                ? modelRadius[model] : 0f;
    }

    /** Rest-pose top of a model above its origin, in mesh units. */
    public float topOf(int model) {
        return model >= 0 && modelTop != null && model < modelTop.length
                ? modelTop[model] : 0f;
    }

    /** True when this entry can be driven around, i.e. it has a move segment. */
    public boolean hasMoveClip(int model) {
        return model >= 0 && model < modelCount && moveClip != null && moveClip[model] >= 0;
    }

    /**
     * First usable segment of the requested kind.
     *
     * <p>Idle prefers anything containing {@code _ID} (so an infantryman settles
     * into {@code _BIDA} rather than into his attack pose) and only then falls
     * back to any non-build, non-move segment.
     */
    private int findClip(int model, boolean move) {
        final String[] names = clipNames[model];
        if (names == null) return -1;
        if (move) {
            for (int c = 0; c < names.length; ++c) {
                if (clipFrames[model][c] > 1 && isMove(names[c])) return c;
            }
            return -1;
        }
        for (int c = 0; c < names.length; ++c) {
            if (clipFrames[model][c] > 1 && !isBuild(names[c]) && names[c].contains("_ID")) return c;
        }
        // Infantry idle poses are not named "_ID": a soldier's standing segment
        // ends in "IDA"/"IDB" (battle idle / alert idle), so match that too.
        for (int c = 0; c < names.length; ++c) {
            if (clipFrames[model][c] > 1 && !isBuild(names[c]) && !isMove(names[c])
                    && (names[c].endsWith("IDA") || names[c].endsWith("IDB"))) return c;
        }
        for (int c = 0; c < names.length; ++c) {
            if (clipFrames[model][c] > 1 && !isBuild(names[c]) && !isMove(names[c])) return c;
        }
        return -1;
    }

    /**
     * Which clip a model starts on: the construction animation when it has one,
     * so a base builds itself up once, then settles into whatever comes next.
     */
    private int startClip(int model) {
        // A rigid construction prop (scaffold cage) carries no skeleton and so
        // no clips at all; asking for its first clip used to dereference a null
        // row and take the GL thread down.
        if (clipNames == null || clipFrames == null || clipNames[model] == null
                || clipFrames[model] == null) return -1;
        final String[] names = clipNames[model];
        for (int c = 0; c < names.length; ++c) {
            if (isBuild(names[c]) && clipFrames[model][c] > 1) return c;
        }
        for (int c = 0; c < names.length; ++c) {
            if (clipFrames[model][c] > 1) return c;
        }
        return 0;
    }

    /** The clip to fall into when a one-shot finishes, -1 when there is none. */
    private int idleClip(int model, int from) {
        final String[] names = clipNames[model];
        if (names == null) return -1;
        for (int c = 0; c < names.length; ++c) {
            if (c == from || clipFrames[model][c] <= 1) continue;
            if (!isBuild(names[c])) return c;
        }
        return -1;
    }

    /**
     * Flags which models actually travelled since the last frame.
     *
     * <p>Cheaper and more honest than a per-instance "is moving" flag: the
     * renderer is free to move instances however it likes, and the animation
     * follows the geometry instead of the other way round. Only the instance
     * positions are inspected, never the whole array.
     */
    private void updateMovingState(float[] inst, int count) {
        if (prevPos == null || prevPos.length < count * 3) prevPos = new float[count * 3];
        for (int m = 0; m < modelCount; ++m) modelMoved[m] = false;
        for (int i = 0; i < count; ++i) {
            final int o = i * 5;
            final int p = i * 3;
            final float dx = inst[o + 1] - prevPos[p];
            final float dy = inst[o + 2] - prevPos[p + 1];
            final float dz = inst[o + 3] - prevPos[p + 2];
            prevPos[p] = inst[o + 1];
            prevPos[p + 1] = inst[o + 2];
            prevPos[p + 2] = inst[o + 3];
            if (dx * dx + dy * dy + dz * dz > 1e-12f) {
                final int model = (int) inst[o];
                if (model >= 0 && model < modelCount) modelMoved[model] = true;
            }
        }
    }

    /** Freezes playback on one frame so screenshots of a pose are comparable. */
    public void setFixedFrame(int frame) {
        fixedFrame = frame;
    }

    /** --ez stagger false keeps every instance of a model on the same frame. */
    public void setStaggerAnimation(boolean on) {
        staggerAnimation = on;
    }

    /** --ez staggerlog true dumps each slot's position-derived phase once. */
    public void setStaggerLog(boolean on) {
        staggerLog = on;
        staggerLogged = false;
    }

    private void updateAnimation() {
        if (animatedModels == 0 || packPath == null) return;
        final long now = System.nanoTime();
        if (plannedFrame == null || plannedFrame.length < modelCount) {
            plannedFrame = new int[modelCount];
        }
        for (int i = 0; i < modelCount; ++i) plannedFrame[i] = clipFrame[i];
        for (int i = 0; i < modelCount; ++i) {
            final int clip = clipCurrent[i];
            if (clip < 0) continue;
            if (clipStartNanos[i] == 0) clipStartNanos[i] = now;

            // Locomotion: units swap to their move segment while they travel and
            // back to the idle loop when they stop. Buildings have no move clip,
            // so they never enter this branch.
            if (fixedFrame < 0 && moveClip[i] >= 0 && !isBuild(clipNames[i][clip])
                    && modelMoved[i] != playingMove[i]) {
                final int next = modelMoved[i] ? moveClip[i] : idleLoop[i];
                if (next >= 0 && next != clip) {
                    Log.i(TAG, "model " + i + " " + clipNames[i][clip] + " -> "
                            + clipNames[i][next] + (modelMoved[i] ? " (moving)" : " (stopped)"));
                    playingMove[i] = modelMoved[i];
                    clipCurrent[i] = next;
                    clipStartNanos[i] = now;
                    clipFrame[i] = -1;
                    plannedFrame[i] = -1;
                    continue;
                }
                playingMove[i] = modelMoved[i];
            }

            final int frames = clipFrames[i][clip];
            final int raw = fixedFrame >= 0 ? fixedFrame
                    : (int) ((now - clipStartNanos[i]) / 1.0e9f / clipTimeScale
                             * clipFps[i][clip] * (clipRate != null ? clipRate[i] : 1f));
            int frame;
            if (clipLoop[i][clip]) {
                frame = raw % frames;
            } else if (raw >= frames) {
                // A construction animation is done: hand over to the idle loop
                // if the asset has one, otherwise hold the finished pose.
                final int next = idleClip(i, clip);
                if (next >= 0) {
                    Log.i(TAG, "model " + i + " " + clipNames[i][clip] + " done -> "
                            + clipNames[i][next]);
                    clipCurrent[i] = next;
                    clipStartNanos[i] = now;
                    clipFrame[i] = -1;
                    plannedFrame[i] = -1;
                    continue;
                }
                frame = frames - 1;
            } else {
                frame = raw;
            }
            if (frame == clipFrame[i]) continue;
            if (skinThreads > 1) {
                final int j = jobCount++;
                jobSlot[j] = i;
                jobModel[j] = i;
                jobClip[j] = clipCurrent[i];
                jobFrame[j] = frame;
                jobKind[j] = 1;
                jobDst[j] = rawBuffers[i];
                plannedFrame[i] = frame;
            } else {
                final long t0 = System.nanoTime();
                if (NativeBridge.nativeModelPackSkin(packPath, i, clipCurrent[i], frame,
                        rawBuffers[i]) < 0) {
                    clipCurrent[i] = -1;   // give up once, never retry every frame
                    continue;
                }
                skinNanos += System.nanoTime() - t0;
                ++skinCalls;
                clipFrame[i] = frame;
                ++animFrameCounter;
            }
        }
    }

    /**
     * Direct buffer owned by drawing slot {@code slot}, sized for a model with
     * {@code floats} vertex floats. Reallocated only when the slot is new or the
     * model it now draws is larger than the buffer it had. New slots start with
     * model -1 so the caller always skins them once before drawing.
     */
    private FloatBuffer ensureSlot(int slot, int floats) {
        // The first call can already be for a high slot: instances are drawn in
        // map order, so slot 0 is not necessarily the first one asking. Growing
        // only in an "else" branch left the arrays at their initial length and
        // blew up with ArrayIndexOutOfBounds as soon as a map had more than 64
        // instances (the tutorial's five units never reached that).
        final int need = slot + 1;
        if (slotRaw == null || slotRaw.length < need) {
            final int old = slotRaw == null ? 0 : slotRaw.length;
            final int n = Math.max(need, Math.max(64, old * 2));
            slotRaw = slotRaw == null ? new ByteBuffer[n]
                                      : java.util.Arrays.copyOf(slotRaw, n);
            slotFb = slotFb == null ? new FloatBuffer[n]
                                    : java.util.Arrays.copyOf(slotFb, n);
            slotModel = slotModel == null ? new int[n]
                                          : java.util.Arrays.copyOf(slotModel, n);
            slotFrame = slotFrame == null ? new int[n]
                                          : java.util.Arrays.copyOf(slotFrame, n);
            for (int k = old; k < n; ++k) slotModel[k] = -1;
        }
        if (slotFb[slot] == null || slotFb[slot].capacity() < floats) {
            slotRaw[slot] = ByteBuffer.allocateDirect(floats * 4)
                    .order(ByteOrder.nativeOrder());
            slotFb[slot] = slotRaw[slot].asFloatBuffer();
            slotModel[slot] = -1;
        }
        return slotFb[slot];
    }

    /**
     * One frozen pose per model, built on demand and kept for the map.
     *
     * <p>Every distant instance of a model shares this pose instead of owning a
     * skinned copy of its own, and because the pose never changes its vertices
     * go to a buffer object once - the draw then reads the GPU copy like any
     * static mesh. Holding a pose without this still pushed the whole array
     * across from client memory sixty times a second, which is why freezing it
     * bought five milliseconds instead of twenty.
     */
    private FloatBuffer heldSlotFor(int model) {
        if (heldFb == null || model < 0 || model >= heldFb.length) return null;
        if (heldFb[model] != null) return heldFb[model];
        final FloatBuffer src = buffers[model];
        if (src == null || clipCurrent[model] < 0) return null;
        final int floats = src.capacity();
        final ByteBuffer bb = ByteBuffer.allocateDirect(floats * 4)
                .order(ByteOrder.nativeOrder());
        final long t = System.nanoTime();
        if (NativeBridge.nativeModelPackSkin(packPath, model, clipCurrent[model], 0, bb) < 0) {
            return null;
        }
        skinNanos += System.nanoTime() - t;
        ++skinCalls;
        final FloatBuffer fb = bb.asFloatBuffer();
        if (useVbo) {
            final int[] id = new int[1];
            GLES20.glGenBuffers(1, id, 0);
            if (id[0] != 0) {
                GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, id[0]);
                GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, floats * 4, fb,
                        GLES20.GL_STATIC_DRAW);
                GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
                heldVbo[model] = id[0];
            }
        }
        heldRaw[model] = bb;
        heldFb[model] = fb;
        return fb;
    }

    /** Frames skinned since the pass was loaded, for status readouts. */    public int animationFrames() {
        return animFrameCounter;
    }

    /** Average time one native pose call took, in microseconds. */
    public float skinMicros() {
        return skinCalls == 0 ? 0f : (skinNanos / 1000f) / skinCalls;
    }

    /** Wall time of the whole pose phase this frame, in microseconds. */
    public float skinWallMicros() {
        return skinWallNanos / 1000f;
    }

    /** Poses produced since the last log, and the CPU time they cost. */
    public int skinCallsFrame() {
        return skinCalls - skinCallsAtLog;
    }

    public float skinTotalMicros() {
        return (skinNanos - skinNanosAtLog) / 1000f;
    }

    /** Snapshot the skin counters so the next log reports this window only. */
    public void resetSkinFrameStats() {
        skinCallsAtLog = skinCalls;
        skinNanosAtLog = skinNanos;
        skinSerialFrames = 0;
    }

    /**
     * How the pose phase was actually run, for the log.
     *
     * <p>Without this a two-thread frame and a serial frame print the same
     * wall time, so a run where the fan-out silently declined to engage looks
     * exactly like a run where it engaged and did not help - and the two call
     * for opposite fixes.
     */
    public String skinPathReport() {
        if (skinWorkers == null) return "serial";
        final int serial = skinSerialFrames;
        if (serial == 0) return "fanout";
        return "serial " + serial + "f";
    }

    public int animatedCount() {
        return animatedModels;
    }

    /** Units drawn this frame whose pose was held rather than re-skinned. */
    public int frozenPoseCount() {
        return frozenPoses;
    }

    /** Of the held poses, how many were drawn out of a buffer object. */
    public int heldPoseGpuCount() {
        return heldVboDraws;
    }

    public boolean ready() {
        // The GL program is created lazily inside draw(), so it must not be part
        // of this test: requiring it here would keep draw() from ever running.
        return modelCount > 0;
    }

    public int instanceCount() {
        return drawnInstances;
    }

    /** Debug switch for the frustum test (`--ez nocull true`). */
    public void setCullInstances(boolean on) {
        cullInstances = on;
    }

    /**
     * Keep static geometry in buffer objects (`--ez novbo true` turns it off).
     *
     * <p>Off, everything goes back to client-side arrays, which is the only
     * way to prove the change drew the same picture and saved what it claims.
     */
    public void setUseVbo(boolean on) {
        useVbo = on;
    }

    /**
     * Sun follows the instance's yaw.
     *
     * <p>Normals arrive in mesh space and the light is in world space, so until
     * now every prop was lit as if it faced north - a palm rotated 90° kept its
     * highlights on the old side. Turning this off (`--ez nolightyaw true`)
     * restores exactly that, which is what the A/B was shot against.
     */
    public void setLightWithYaw(boolean on) {
        lightWithYaw = on;
    }

    /** Debug switch: explain the first culled instance on each run. */
    public void setCullDebug(boolean on) {
        cullDebug = on;
        cullLogged = false;
    }

    /**
     * Six planes of the view frustum, extracted from the very matrix handed to
     * the shader. Android matrices are column-major, so row i is
     * m[i], m[i+4], m[i+8], m[i+12].
     */
    private void buildFrustum(float[] m) {
        for (int i = 0; i < 6; ++i) {
            final int row = i / 2;                        // 0 = x, 1 = y, 2 = z
            final float sign = (i % 2 == 0) ? 1f : -1f;    // even: low side
            final float p0 = m[3] + sign * m[row];
            final float p1 = m[7] + sign * m[row + 4];
            final float p2 = m[11] + sign * m[row + 8];
            final float p3 = m[15] + sign * m[row + 12];
            final float len = (float) Math.sqrt(p0 * p0 + p1 * p1 + p2 * p2);
            final float inv = len > 1e-6f ? 1f / len : 0f;
            frustum[i * 4] = p0 * inv;
            frustum[i * 4 + 1] = p1 * inv;
            frustum[i * 4 + 2] = p2 * inv;
            frustum[i * 4 + 3] = p3 * inv;
        }
        if (cullDebug && !planesLogged) {
            planesLogged = true;
            Log.i(TAG, String.format(java.util.Locale.US,
                    "cull planes: %s", java.util.Arrays.toString(frustum)));
        }
    }

    /**
     * Sphere test for one instance. The radius is the model's own bounding
     * circle in mesh space times the draw scale, with a little slack: a prop
     * that pops in at the edge of the screen is worse than one drawn for
     * nothing.
     */
    private boolean instanceVisible(float[] inst, int o, int model, float drawScale) {
        final float top = topOf(model) * drawScale;
        final float r = (radiusOf(model) + top * 0.5f) * drawScale * 1.15f;
        final float cx = inst[o + 1];
        final float cy = inst[o + 2] + top * 0.5f;
        final float cz = inst[o + 3];
        for (int p = 0; p < 24; p += 4) {
            if (frustum[p] * cx + frustum[p + 1] * cy + frustum[p + 2] * cz
                    + frustum[p + 3] < -r) {
                if (cullDebug && !cullLogged) {
                    cullLogged = true;
                    Log.i(TAG, String.format(java.util.Locale.US,
                            "cull: model %d at %.3f,%.3f,%.3f r=%.4f plane %d -> %.4f",
                            model, cx, cy, cz, r, p / 4,
                            frustum[p] * cx + frustum[p + 1] * cy + frustum[p + 2] * cz
                                    + frustum[p + 3]));
                }
                return false;
            }
        }
        return true;
    }

    private void initIfNeeded() {
        if (program != 0) return;
        final int vs = compile(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER);
        final int fs = compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER);
        program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, vs);
        GLES20.glAttachShader(program, fs);
        GLES20.glLinkProgram(program);
        aPos = GLES20.glGetAttribLocation(program, "aPos");
        aNormal = GLES20.glGetAttribLocation(program, "aNormal");
        aUv = GLES20.glGetAttribLocation(program, "aUv");
        uMvp = GLES20.glGetUniformLocation(program, "uMvp");
        uLightDir = GLES20.glGetUniformLocation(program, "uLightDir");
        uAmbient = GLES20.glGetUniformLocation(program, "uAmbient");
        uDiffuse = GLES20.glGetUniformLocation(program, "uDiffuse");
        uTexture = GLES20.glGetUniformLocation(program, "uTexture");
        uTextured = GLES20.glGetUniformLocation(program, "uTextured");
        uAlphaTest = GLES20.glGetUniformLocation(program, "uAlphaTest");
        uTint = GLES20.glGetUniformLocation(program, "uTint");
        uVoid = GLES20.glGetUniformLocation(program, "uVoid");
        uMono = GLES20.glGetUniformLocation(program, "uMono");
        uPass = GLES20.glGetUniformLocation(program, "uPass");
        uCut = GLES20.glGetUniformLocation(program, "uCut");
    }

    // ------------------------------------------------------- merged scenery

    /**
     * Rebuilds the merged scenery buffers for the current instance set.
     *
     * <p>Only props that can never change qualify: no owner, no clip, no build
     * fraction, not a structure. Their transform is therefore fixed for the
     * life of the map, and baking it into one buffer per model turns thousands
     * of draw calls into dozens.
     *
     * @param inst      five floats per instance, in the order {@link #draw} takes
     * @param mobile    per instance: travels (units are never scenery), may be null
     * @param structure per instance: is a building, may be null
     * @return one line for the log
     */
    public String buildStaticBatches(float[] inst, int count, float scale,
                                     boolean[] mobile, boolean[] structure) {
        clearBatches();
        if (!propBatching) return "prop batches: off";
        if (inst == null || count <= 0 || !ready()) return "prop batches: nothing to merge";
        final int[] perModel = new int[modelCount];
        int candidates = 0;
        for (int i = 0; i < count; ++i) {
            if (!batchable(inst, i, mobile, structure)) continue;
            ++perModel[(int) inst[i * 5]];
            ++candidates;
        }
        if (candidates == 0) return "prop batches: 0 props";
        // Group members per model in one pass, then bake the biggest groups
        // first: the budget has to buy the draw calls, and a model placed once
        // is not worth a buffer.
        final int[][] members = new int[modelCount][];
        for (int m = 0; m < modelCount; ++m) {
            if (perModel[m] > 0) members[m] = new int[perModel[m]];
        }
        final int[] fill = new int[modelCount];
        for (int i = 0; i < count; ++i) {
            if (!batchable(inst, i, mobile, structure)) continue;
            final int m = (int) inst[i * 5];
            members[m][fill[m]++] = i;
        }
        final int[] order = new int[modelCount];
        int groups = 0;
        for (int m = 0; m < modelCount; ++m) {
            if (perModel[m] > 1) order[groups++] = m;   // a single prop saves nothing
        }
        for (int a = 1; a < groups; ++a) {
            final int v = order[a];
            int b = a - 1;
            while (b >= 0 && perModel[order[b]] < perModel[v]) {
                order[b + 1] = order[b];
                --b;
            }
            order[b + 1] = v;
        }
        long budget = Math.min(BATCH_BYTE_BUDGET,
                Math.max(4L << 20, headroomMb() * 1048576L / 2));
        int skipped = 0;
        final java.util.ArrayList<FloatBuffer> vertsOut = new java.util.ArrayList<>();
        final java.util.ArrayList<ShortBuffer> idxOut = new java.util.ArrayList<>();
        final java.util.ArrayList<Integer> idxCount = new java.util.ArrayList<>();
        final java.util.ArrayList<Integer> modelOut = new java.util.ArrayList<>();
        final java.util.ArrayList<Integer> instOut = new java.util.ArrayList<>();
        final java.util.ArrayList<Float> boundsOut = new java.util.ArrayList<>();
        final java.util.ArrayList<int[]> chunkMembers = new java.util.ArrayList<>();
        try {
            for (int g = 0; g < groups; ++g) {
                final int m = order[g];
                final int floats = buffers[m].capacity();
                final int tris = indices[m].capacity();
                if (floats < 8 || tris < 3) { ++skipped; continue; }
                final long cost = (long) perModel[m] * (floats * 4L + tris * 2L);
                if (cost > budget) { ++skipped; continue; }
            budget -= cost;
            // One buffer per model would draw every tree on the map as soon as
            // a single one of them is on screen. Split the members into map
            // cells first, so a chunk covers a patch of ground and the frustum
            // test still throws the rest away.
            for (int[] cell : splitByCell(inst, members[m])) {
                bakeModel(inst, m, cell, scale, vertsOut, idxOut, idxCount, modelOut,
                        instOut, boundsOut, chunkMembers);
            }
            }
        } catch (OutOfMemoryError oom) {
            // A second copy of the scenery is a luxury, not a requirement: keep
            // the per-instance path rather than take the process down.
            clearBatches();
            return "prop batches: out of memory (" + oom.getMessage()
                    + "), kept the per-instance path";
        }
        batchLogPending = true;
        batchChunks = instOut.size();
        batchVerts = vertsOut.toArray(new FloatBuffer[0]);
        batchIndices = idxOut.toArray(new ShortBuffer[0]);
        batchIndexCount = new int[batchChunks];
        batchVertexCount = new int[batchChunks];
        batchVbo = new int[batchChunks];
        batchIbo = new int[batchChunks];
        batchModel = new int[batchChunks];
        batchInstances = new int[batchChunks];
        batchBounds = new float[batchChunks * 4];
        batchSkip = new boolean[count];
        batchBytes = 0;
        for (int b = 0; b < batchChunks; ++b) {
            batchVertexCount[b] = batchVerts[b].capacity() / FPV;
            batchIndexCount[b] = idxCount.get(b);
            batchModel[b] = modelOut.get(b);
            batchInstances[b] = instOut.get(b);
            batchedInstances += instOut.get(b);
            batchBytes += batchVerts[b].capacity() * 4L + batchIndices[b].capacity() * 2L;
            for (int k = 0; k < 4; ++k) batchBounds[b * 4 + k] = boundsOut.get(b * 4 + k);
            // Mark the members of this chunk, so the per-instance loop can skip
            // them without repeating the filter.
            final int[] chunkMembersOf = chunkMembers.get(b);
            for (int i : chunkMembersOf) if (i < batchSkip.length) batchSkip[i] = true;
        }
        // Far stand-ins last: they are small (256 bytes a prop), so a budget
        // that only just paid for the merge still gets the whole merge, and a
        // failure here just means every chunk keeps its detail.
        farPropRadius = new float[batchChunks];
        farVerts = new FloatBuffer[batchChunks];
        farIndices = new ShortBuffer[batchChunks];
        farIndexCount = new int[batchChunks];
        farInstances = new int[batchChunks];
        farVbo = new int[batchChunks];
        farIbo = new int[batchChunks];
        farBytes = 0;
        if (lodEnabled) {
            try {
                for (int b = 0; b < batchChunks; ++b) {
                    final int mo = batchModel[b] * 6;
                    final int m = batchModel[b];
                    farPropRadius[b] = m < 0 || m >= modelCount || modelBox == null ? 0f
                            : Math.max(Math.max(Math.abs(modelBox[mo]), Math.abs(modelBox[mo + 1])),
                                    Math.max(Math.abs(modelBox[mo + 4]), Math.abs(modelBox[mo + 5])))
                                    * scale;
                    bakeFarBoxes(inst, chunkMembers.get(b), m, scale, b);
                }
            } catch (OutOfMemoryError oom) {
                deleteBuffers(farVbo);
                deleteBuffers(farIbo);
                farVerts = new FloatBuffer[batchChunks];
                farIndices = new ShortBuffer[batchChunks];
                farIndexCount = new int[batchChunks];
                farInstances = new int[batchChunks];
                farVbo = new int[batchChunks];
                farIbo = new int[batchChunks];
                farBytes = 0;
            }
        }
        if (skipped > 0) {
            return String.format(java.util.Locale.US,
                    "prop batches: %d props in %d draws, %.1f MB + %.1f MB far"
                            + " (budget cut %d large groups, %d MB headroom)",
                    batchedInstances, batchChunks, batchBytes / 1048576.0,
                    farBytes / 1048576.0, skipped, headroomMb());
        }
        return String.format(java.util.Locale.US,
                "prop batches: %d props in %d draws, %.1f MB + %.1f MB far, %d MB headroom",
                batchedInstances, batchChunks, batchBytes / 1048576.0,
                farBytes / 1048576.0, headroomMb());
    }

    /**
     * Bakes one box per prop into a chunk's far buffer.
     *
     * <p>The box is the model's own measured bounds - a square tube of half
     * width {@link #modelRadius} and height {@link #modelTop} - so it is the
     * smallest shape that cannot be wrong about where a prop is or how big it
     * is. Yaw is dropped because a square tube rotated about Y is the same
     * tube; that is the only place this stands in for the real transform, and
     * it is used at a size where a prop is a dozen pixels wide.
     *
     * <p>Eight vertices and thirty-six indices a prop against a few hundred
     * vertices for the mesh: this is where the whole-map view gets its frame
     * back, because the cost there turned out to be submission, not fill.
     */
    private void bakeFarBoxes(float[] inst, int[] members, int model, float scale, int slot) {
        if (members == null || members.length == 0) return;
        if (model < 0 || model >= modelCount || modelBox == null) return;
        final int mo = model * 6;
        final float hx = Math.max(Math.abs(modelBox[mo]), Math.abs(modelBox[mo + 1])) * scale;
        final float hz = Math.max(Math.abs(modelBox[mo + 4]), Math.abs(modelBox[mo + 5])) * scale;
        final float y0 = modelBox[mo + 2] * scale;
        final float y1 = modelBox[mo + 3] * scale;
        // No measured bounds means no box: inventing a silhouette is worse than
        // paying for the mesh.
        if (hx <= 1e-6f || hz <= 1e-6f || y1 - y0 <= 1e-6f) return;
        final int n = members.length;
        final FloatBuffer vb = ByteBuffer.allocateDirect(n * 8 * FPV * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        final ShortBuffer ib = ByteBuffer.allocateDirect(n * 36 * 2)
                .order(ByteOrder.nativeOrder()).asShortBuffer();
        for (int k = 0; k < n; ++k) {
            final int o = members[k] * 5;
            final float x = inst[o + 1], y = inst[o + 2], z = inst[o + 3];
            final int base = k * 8;
            for (int c = 0; c < 8; ++c) {
                final float sx = (c & 1) == 0 ? -hx : hx;
                final float sz = (c & 2) == 0 ? -hz : hz;
                final float sy = (c & 4) == 0 ? y0 : y1;
                // Normals lean outwards and up, so the tube shades like a lump
                // rather than a cube: nearer to what a canopy does with light.
                final float ny = Math.max(hx, hz);
                final float len = (float) Math.sqrt(sx * sx + ny * ny + sz * sz);
                final float inv = len > 1e-5f ? 1f / len : 0f;
                vb.put(x + sx).put(y + sy).put(z + sz);
                vb.put(sx * inv).put(ny * inv).put(sz * inv);
                vb.put(0.5f).put(0.5f);
            }
            // Sides, then top, then bottom. Winding only matters for drivers
            // that cull; the pass draws both faces by default.
            final short[] quads = {
                    0, 1, 5, 0, 5, 4,
                    1, 2, 6, 1, 6, 5,
                    2, 3, 7, 2, 7, 6,
                    3, 0, 4, 3, 4, 7,
                    4, 5, 6, 4, 6, 7,
                    0, 3, 2, 0, 2, 1,
            };
            for (short q : quads) ib.put((short) (base + q));
        }
        vb.position(0);
        ib.position(0);
        farVerts[slot] = vb;
        farIndices[slot] = ib;
        farIndexCount[slot] = n * 36;
        farInstances[slot] = n;
        farBytes += (long) n * 8 * FPV * 4 + (long) n * 36 * 2;
    }

    /**
     * Is this chunk far enough out to be drawn as boxes?
     *
     * <p>Measured as a prop's diameter in pixels - the model's own half width,
     * not the chunk's - against the distance to the chunk's centre. A chunk is
     * all or nothing, which is what keeps it at one draw call; the switch lands
     * at {@link #LOD_PX}, where a prop is barely wider than a fingertip.
     */
    private boolean useFarProxy(int b) {
        if (!lodEnabled) return false;
        // Asked of the index count, not of the Java array: once the box buffer
        // has been uploaded the array is null on purpose, and testing it would
        // quietly turn the whole stand-in off.
        if (b >= farIndexCount.length || farIndexCount[b] <= 0) return false;
        if (b >= farPropRadius.length || farPropRadius[b] <= 0f) return false;
        final int k = b * 4;
        final float dx = batchBounds[k] - eyeX;
        final float dy = batchBounds[k + 1] - eyeY;
        final float dz = batchBounds[k + 2] - eyeZ;
        final float dist = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        final float px = 2f * farPropRadius[b] * pxPerUnit / Math.max(dist, 1e-3f);
        return px < LOD_PX;
    }

    /** Free heap after the merge, in whole MB - the number that decides the budget. */    private static long headroomMb() {
        final Runtime rt = Runtime.getRuntime();
        return (rt.maxMemory() - (rt.totalMemory() - rt.freeMemory())) / 1048576L;
    }

    /**
     * Splits one model's props into map-cell groups.
     *
     * <p>The world box is -1..1, so a {@code CELLS x CELLS} grid puts a chunk
     * within one cell of the props it holds and the culling sphere stays small.
     * A model with few placements is left whole: a dozen trees in twelve
     * buffers is more draw calls than it saves.
     */
    private static int[][] splitByCell(float[] inst, int[] members) {
        if (members.length < CELL_SPLIT_MIN) return new int[][]{members};
        // A fixed grid, not a count-derived one: a handful of props at opposite
        // ends of the map still has to be two chunks, or its bounding sphere
        // covers the whole map and every camera draws it.
        final int n = CELL_SPLIT_MAX;
        final int[] count = new int[n * n];
        final int[] which = new int[members.length];
        for (int k = 0; k < members.length; ++k) {
            final int o = members[k] * 5;
            final int gx = clampCell((inst[o + 1] + 1f) * 0.5f * n, n);
            final int gz = clampCell((inst[o + 3] + 1f) * 0.5f * n, n);
            which[k] = gz * n + gx;
            ++count[which[k]];
        }
        final int[][] out = new int[n * n][];
        for (int c = 0; c < n * n; ++c) out[c] = count[c] > 0 ? new int[count[c]] : null;
        final int[] fill = new int[n * n];
        for (int k = 0; k < members.length; ++k) {
            final int c = which[k];
            out[c][fill[c]++] = members[k];
        }
        int used = 0;
        for (int c = 0; c < n * n; ++c) if (out[c] != null) ++used;
        final int[][] kept = new int[used][];
        used = 0;
        for (int c = 0; c < n * n; ++c) if (out[c] != null) kept[used++] = out[c];
        return kept;
    }

    private static int clampCell(float v, int n) {
        final int c = (int) Math.floor(v);
        return c < 0 ? 0 : c >= n ? n - 1 : c;
    }

    private void bakeModel(float[] inst, int model, int[] members, float scale,
                           java.util.ArrayList<FloatBuffer> vertsOut,
                           java.util.ArrayList<ShortBuffer> idxOut,
                           java.util.ArrayList<Integer> idxCount,
                           java.util.ArrayList<Integer> modelOut,
                           java.util.ArrayList<Integer> instOut,
                           java.util.ArrayList<Float> boundsOut,
                           java.util.ArrayList<int[]> chunkMembersOut) {
        final int floats = buffers[model].capacity();
        final int tris = indices[model].capacity();
        final int perInstance = Math.max(1, floats / 8);
        final int chunkLimit = Math.max(1, BATCH_VERTEX_LIMIT / perInstance);
        final FloatBuffer src = buffers[model];
        final ShortBuffer srcIdx = indices[model];
        for (int start = 0; start < members.length; start += chunkLimit) {
            final int n = Math.min(chunkLimit, members.length - start);
            final FloatBuffer vb = ByteBuffer.allocateDirect(n * floats * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();
            final ShortBuffer ib = ByteBuffer.allocateDirect(n * tris * 2)
                    .order(ByteOrder.nativeOrder()).asShortBuffer();
            double sx = 0, sy = 0, sz = 0;
            float reach = 0f;
            for (int j = 0; j < n; ++j) {
                final int i = members[start + j];
                final int o = i * 5;
                final float x = inst[o + 1], y = inst[o + 2], z = inst[o + 3];
                final float yaw = inst[o + 4];
                final float ca = (float) Math.cos(-yaw), sa = (float) Math.sin(-yaw);
                sx += x;
                sy += y;
                sz += z;
                for (int v = 0; v < floats; v += 8) {
                    final float px = src.get(v), py = src.get(v + 1), pz = src.get(v + 2);
                    vb.put(x + (ca * px + sa * pz) * scale);
                    vb.put(y + py * scale);
                    vb.put(z + (-sa * px + ca * pz) * scale);
                    // Normals turn with the mesh, so a baked prop is lit the
                    // same way the live path lights it: the sun stays in world
                    // space and each instance rotates it, which comes to the
                    // same thing as rotating the normals once here.
                    if (lightWithYaw) {
                        final float nx = src.get(v + 3), ny = src.get(v + 4), nz = src.get(v + 5);
                        vb.put(ca * nx + sa * nz);
                        vb.put(ny);
                        vb.put(-sa * nx + ca * nz);
                    } else {
                        vb.put(src.get(v + 3));
                        vb.put(src.get(v + 4));
                        vb.put(src.get(v + 5));
                    }
                    vb.put(src.get(v + 6));
                    vb.put(src.get(v + 7));
                }
                final int base = j * perInstance;
                for (int t = 0; t < tris; ++t) {
                    ib.put((short) (srcIdx.get(t) + base));
                }
            }
            vb.position(0);
            ib.position(0);
            final float cx = (float) (sx / n), cy = (float) (sy / n), cz = (float) (sz / n);
            for (int j = 0; j < n; ++j) {
                final int o = members[start + j] * 5;
                final float dx = inst[o + 1] - cx, dy = inst[o + 2] - cy, dz = inst[o + 3] - cz;
                final float d = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
                reach = Math.max(reach, d);
            }
            reach += (radiusOf(model) + topOf(model) * 0.5f) * scale * 1.15f;
            vertsOut.add(vb);
            idxOut.add(ib);
            idxCount.add(tris * n);
            modelOut.add(model);
            instOut.add(n);
            boundsOut.add(cx);
            boundsOut.add(cy + topOf(model) * scale * 0.5f);
            boundsOut.add(cz);
            boundsOut.add(reach);
            final int[] slice = java.util.Arrays.copyOfRange(members, start, start + n);
            chunkMembersOut.add(slice);
        }
    }

    /** A prop is scenery only if nothing about it can change while the map stands. */
    private boolean batchable(float[] inst, int i, boolean[] mobile, boolean[] structure) {
        if (mobile != null && i < mobile.length && mobile[i]) return false;
        if (structure != null && i < structure.length && structure[i]) return false;
        if (instanceTeam != null && i < instanceTeam.length && instanceTeam[i] >= 0) return false;
        if (instanceScale != null && i < instanceScale.length && instanceScale[i] < 0.999f) return false;
        if (instanceCut != null && i < instanceCut.length && instanceCut[i] >= 0f) return false;
        if (instanceExtra != null && i < instanceExtra.length && instanceExtra[i] >= 0) return false;
        final int model = (int) inst[i * 5];
        if (model < 0 || model >= modelCount) return false;
        if (clipCurrent[model] >= 0) return false;
        if (buffers[model] == null || indices[model] == null) return false;
        // Untextured entries are a handful of box-like props; leaving them on
        // the old path keeps the batching honest about what it saves.
        return textureIds[model] != 0;
    }

    private void clearBatches() {
        // The GPU copies belong to the chunks being cleared: delete them before
        // the bookkeeping goes, or a rebuild leaks a frame's worth of buffers.
        deleteBuffers(batchVbo);
        deleteBuffers(batchIbo);
        deleteBuffers(farVbo);
        deleteBuffers(farIbo);
        batchVbo = new int[0];
        batchIbo = new int[0];
        batchVertexCount = new int[0];
        farVbo = new int[0];
        farIbo = new int[0];
        batchSkip = new boolean[0];
        batchVerts = new FloatBuffer[0];
        batchIndices = new ShortBuffer[0];
        batchIndexCount = new int[0];
        batchModel = new int[0];
        batchInstances = new int[0];
        batchBounds = new float[0];
        farVerts = new FloatBuffer[0];
        farIndices = new ShortBuffer[0];
        farIndexCount = new int[0];
        farInstances = new int[0];
        farBytes = 0;
        farPropRadius = new float[0];
        batchChunks = 0;
        batchedInstances = 0;
        batchBytes = 0;
    }

    /** Log fragment: how much of the map ended up merged. */
    public String batchReport() {
        if (!useVbo) {
            return String.format(java.util.Locale.US, " draws=%d+%d merged=%d far=%d/%d"
                            + " gpu=off heap=%dMB",
                    batchDraws, liveDraws, batchedInstances, farDraws, farVertsDrawn,
                    headroomMb());
        }
        return String.format(java.util.Locale.US, " draws=%d+%d merged=%d far=%d/%d"
                        + " gpu=%.1fMB/%d heap=%dMB",
                batchDraws, liveDraws, batchedInstances, farDraws, farVertsDrawn,
                (batchBytes + farBytes + modelGpuBytes) / 1048576.0, vboUploads,
                headroomMb());
    }

    /** A single white texel, so a flat colour can be drawn through uTint. */
    private int makeWhiteTexture() {
        final int[] one = new int[1];
        GLES20.glGenTextures(1, one, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, one[0]);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER,
                GLES20.GL_NEAREST);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER,
                GLES20.GL_NEAREST);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S,
                GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T,
                GLES20.GL_CLAMP_TO_EDGE);
        ByteBuffer px = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder());
        px.put((byte) 255).put((byte) 255).put((byte) 255).put((byte) 255);
        px.position(0);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, 1, 1, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, px);
        return one[0];
    }

    public int batchChunkCount() {
        return batchChunks;
    }

    private boolean sphereVisible(float cx, float cy, float cz, float r) {
        for (int p = 0; p < 24; p += 4) {
            if (frustum[p] * cx + frustum[p + 1] * cy + frustum[p + 2] * cz
                    + frustum[p + 3] < -r) {
                return false;
            }
        }
        return true;
    }

    /** Uploads a vertex array and returns its buffer name (0 on failure). */
    private int uploadVerts(FloatBuffer data) {
        final int[] id = new int[1];
        GLES20.glGenBuffers(1, id, 0);
        if (id[0] == 0) return 0;
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, id[0]);
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, data.capacity() * 4, data,
                GLES20.GL_STATIC_DRAW);
        ++vboUploads;
        return id[0];
    }

    private int uploadIndices(ShortBuffer data) {
        final int[] id = new int[1];
        GLES20.glGenBuffers(1, id, 0);
        if (id[0] == 0) return 0;
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, id[0]);
        GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, data.capacity() * 2, data,
                GLES20.GL_STATIC_DRAW);
        return id[0];
    }

    private static void deleteBuffers(int[] ids) {
        for (int id : ids) {
            if (id != 0) GLES20.glDeleteBuffers(1, new int[]{id}, 0);
        }
    }

    /**
     * Points the three attributes at a buffer object and its index buffer.
     *
     * <p>Offsets here are bytes into the buffer, not positions in a FloatBuffer:
     * once a buffer is bound the driver reads the pointer as an offset, so the
     * two forms cannot be mixed, and the client form must have no buffer bound.
     */
    private void bindVboArrays(int vbo, int ibo) {
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo);
        GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, BYTES_PER_VERTEX, 0);
        GLES20.glEnableVertexAttribArray(aPos);
        GLES20.glVertexAttribPointer(aNormal, 3, GLES20.GL_FLOAT, false, BYTES_PER_VERTEX, 12);
        GLES20.glEnableVertexAttribArray(aNormal);
        GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, BYTES_PER_VERTEX, 24);
        GLES20.glEnableVertexAttribArray(aUv);
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ibo);
    }

    private void bindClientArrays(FloatBuffer vb, ShortBuffer ib) {
        // No buffer object may be bound while the pointers come from client
        // memory, or the driver treats the array address as an offset into it.
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0);
        vb.position(0);
        GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, BYTES_PER_VERTEX, vb);
        GLES20.glEnableVertexAttribArray(aPos);
        vb.position(3);
        GLES20.glVertexAttribPointer(aNormal, 3, GLES20.GL_FLOAT, false, BYTES_PER_VERTEX, vb);
        GLES20.glEnableVertexAttribArray(aNormal);
        vb.position(6);
        GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, BYTES_PER_VERTEX, vb);
        GLES20.glEnableVertexAttribArray(aUv);
        ib.position(0);
    }

    /** Leaves no buffer bound, so the next client-side draw cannot inherit one. */
    private static void unbindArrays() {
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0);
    }

    /**
     * Uploads one static chunk the first time it is drawn, then throws away the
     * Java copy: the GPU owns it now, and holding both was the reason a big map
     * needed a budget at all.
     */
    private boolean ensureStaticVbo(int[] vboArr, int[] iboArr, FloatBuffer[] verts,
                                    ShortBuffer[] idx, int b) {
        if (b >= vboArr.length || b >= verts.length) return false;
        if (vboArr[b] == 0) {
            if (verts[b] == null || idx[b] == null) return false;
            verts[b].position(0);
            idx[b].position(0);
            final int v = uploadVerts(verts[b]);
            final int i = uploadIndices(idx[b]);
            if (v == 0 || i == 0) {
                if (v != 0) deleteBuffers(new int[]{v});
                if (i != 0) deleteBuffers(new int[]{i});
                return false;
            }
            vboArr[b] = v;
            iboArr[b] = i;
            verts[b] = null;
            idx[b] = null;
        }
        return true;
    }

    /**
     * A model's mesh on the GPU, or false when it has to stay on the CPU.
     *
     * <p>Animated models are skinned into their own buffer between frames, so
     * their vertices are not static and a copy would go stale. Everything else
     * - every prop, every building - is uploaded once.
     */
    /**
     * A model's index buffer on the GPU, built on first use.
     *
     * <p>Separate from {@link #ensureModelVbo} because the two have different
     * lifetimes: an animated model has no static vertex copy worth keeping, but
     * its triangles never change, and a frozen pose needs exactly the indices
     * and not the mesh.
     */
    private int ensureModelIbo(int model) {
        if (modelIbo == null || model >= modelIbo.length) return 0;
        if (modelIbo[model] != 0) return modelIbo[model];
        final ShortBuffer idx = indices[model];
        if (idx == null || idx.capacity() == 0) return 0;
        idx.position(0);
        final int i = uploadIndices(idx);
        if (i != 0) modelIbo[model] = i;
        return i;
    }

    private boolean ensureModelVbo(int model) {        if (clipCurrent != null && model < clipCurrent.length && clipCurrent[model] >= 0) {
            return false;
        }
        final FloatBuffer src = buffers[model];
        final ShortBuffer idx = indices[model];
        if (src == null || idx == null || idx.capacity() == 0) return false;
        if (model >= modelVbo.length) return false;
        if (modelVbo[model] != 0 && modelVboSrc[model] == src) return true;
        if (modelVbo[model] != 0) {
            deleteBuffers(new int[]{modelVbo[model]});
            deleteBuffers(new int[]{modelIbo[model]});
            modelGpuBytes -= src.capacity() * 4L + idx.capacity() * 2L;
            modelVbo[model] = 0;
            modelIbo[model] = 0;
        }
        src.position(0);
        idx.position(0);
        final int v = uploadVerts(src);
        final int i = uploadIndices(idx);
        if (v == 0 || i == 0) {
            if (v != 0) deleteBuffers(new int[]{v});
            if (i != 0) deleteBuffers(new int[]{i});
            return false;
        }
        modelVbo[model] = v;
        modelIbo[model] = i;
        modelVboSrc[model] = src;
        modelGpuBytes += src.capacity() * 4L + idx.capacity() * 2L;
        return true;
    }

    /**
     * Draws the merged scenery. The vertices already stand in world space, so
     * the model matrix is the identity and every chunk costs one uniform set
     * plus one draw call.
     */
    private void drawBatches(float[] projectionView) {
        boolean mvpSet = false;
        int drawn = 0;
        final boolean logThis = batchLogPending;
        int tested = 0;
        int passed = 0;
        long cullNanos = 0;
        long setupNanos = 0;
        long submitNanos = 0;
        for (int b = 0; b < batchChunks; ++b) {
            final long tCull = System.nanoTime();
            final int k = b * 4;
            ++tested;
            final boolean visible = !cullInstances || sphereVisible(batchBounds[k],
                    batchBounds[k + 1], batchBounds[k + 2], batchBounds[k + 3]);
            cullNanos += System.nanoTime() - tCull;
            if (!visible) continue;
            ++passed;
            final long tSetup = System.nanoTime();
            final int model = batchModel[b];
            if (!mvpSet) {
                GLES20.glUniformMatrix4fv(uMvp, 1, false, projectionView, 0);
                // Baked geometry already carries world-space normals, so the sun
                // goes back to world space here - the live path may have left it
                // rotated into the last instance's mesh.
                GLES20.glUniform3f(uLightDir, lightX, lightY, lightZ);
                mvpSet = true;
            }
            GLES20.glUniform1f(uCut, -1f);
            GLES20.glUniform3f(uPass, 0f, 0f, 0f);
            final boolean far = useFarProxy(b);
            int indexCount;
            int vertCount;
            if (far) {
                // Mean colour of the model's own sheet, on a white texel: the
                // box then carries the tone a tree or a rock has at that size,
                // which is all that survives anyway.
                if (whiteTexture == 0) whiteTexture = makeWhiteTexture();
                GLES20.glUniform1f(uTextured, 1f);
                GLES20.glUniform1f(uAlphaTest, 0f);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, whiteTexture);
                final float r = modelVoid != null ? modelVoid[model * 3] : 0.6f;
                final float g = modelVoid != null ? modelVoid[model * 3 + 1] : 0.62f;
                final float bl = modelVoid != null ? modelVoid[model * 3 + 2] : 0.65f;
                GLES20.glUniform3f(uTint, r, g, bl);
                GLES20.glUniform3f(uVoid, r, g, bl);
                GLES20.glUniform1f(uMono, 0f);
                indexCount = farIndexCount[b];
                vertCount = farInstances[b] * 8;
                ++farDraws;
                farVertsDrawn += farInstances[b];
            } else {
                GLES20.glUniform1f(uTextured, 1f);
                GLES20.glUniform1f(uAlphaTest, alphaTestOf(model));
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureIds[model]);
                if (modelTint != null) {
                    GLES20.glUniform3f(uTint, modelTint[model * 3], modelTint[model * 3 + 1],
                            modelTint[model * 3 + 2]);
                }
                if (modelVoid != null) {
                    GLES20.glUniform3f(uVoid, modelVoid[model * 3], modelVoid[model * 3 + 1],
                            modelVoid[model * 3 + 2]);
                    GLES20.glUniform1f(uMono, modelMono[model]);
                }
                indexCount = batchIndexCount[b];
                vertCount = batchVertexCount[b];
            }
            // Uploaded once, then drawn from the GPU for the rest of the map's
            // life. A failure falls back to the client array, which is slow but
            // correct, so a driver that refuses the upload does not lose props.
            setupNanos += System.nanoTime() - tSetup;
            final long tSubmit = System.nanoTime();
            boolean fromGpu = false;
            if (useVbo) {
                fromGpu = far
                        ? ensureStaticVbo(farVbo, farIbo, farVerts, farIndices, b)
                        : ensureStaticVbo(batchVbo, batchIbo, batchVerts, batchIndices, b);
            }
            if (fromGpu) {
                bindVboArrays(far ? farVbo[b] : batchVbo[b], far ? farIbo[b] : batchIbo[b]);
                GLES20.glDrawElements(GLES20.GL_TRIANGLES, indexCount,
                        GLES20.GL_UNSIGNED_SHORT, 0);
            } else {
                final FloatBuffer vb = far ? farVerts[b] : batchVerts[b];
                final ShortBuffer ib = far ? farIndices[b] : batchIndices[b];
                if (vb == null || ib == null) continue;
                bindClientArrays(vb, ib);
                GLES20.glDrawElements(GLES20.GL_TRIANGLES, indexCount,
                        GLES20.GL_UNSIGNED_SHORT, ib);
            }
            submitNanos += System.nanoTime() - tSubmit;
            vertsDrawn += vertCount;
            drawnInstances += batchInstances[b];
            ++drawn;
        }
        batchCullNanos = cullNanos;
        batchSetupNanos = setupNanos;
        batchSubmitNanos = submitNanos;
        // Nothing may stay bound: the per-instance path and the renderer both
        // hand the driver client memory next.
        unbindArrays();
        batchDraws = drawn;
        if (logThis) {
            batchLogPending = false;
            int big = 0, bigAt = -1, visibleProps = 0;
            float maxR = 0f;
            for (int b = 0; b < batchChunks; ++b) {
                if (batchInstances[b] > big) { big = batchInstances[b]; bigAt = b; }
                maxR = Math.max(maxR, batchBounds[b * 4 + 3]);
                if (sphereVisible(batchBounds[b * 4], batchBounds[b * 4 + 1],
                        batchBounds[b * 4 + 2], batchBounds[b * 4 + 3])) {
                    visibleProps += batchInstances[b];
                }
            }
            Log.i(TAG, String.format(java.util.Locale.US,
                    "batch cull: %d/%d chunks visible holding %d props; biggest chunk %d props"
                            + " at model %d, max radius %.2f, %d chunk draws this frame",
                    passed, tested, visibleProps, big, bigAt >= 0 ? batchModel[bigAt] : -1,
                    maxR, drawn));
        }
    }

    private boolean batchLogPending;

    private int batchDraws;
    /** Per-instance draws this frame - the number the merge is supposed to cut. */
    private int liveDraws;
    // Split of the per-instance loop: Java-side transform/uniform cost that
    // could move to another core, versus the GL submission that cannot.
    private long drawCpuNanos;
    private long drawGlNanos;
    private long drawBatchNanos;
    private long batchCullNanos;
    private long batchSetupNanos;
    private long batchSubmitNanos;
    private int drawFrames;

    /** Per-frame average cost of the merged scenery chunks, in microseconds. */
    public long drawBatchMicros() {
        return drawFrames == 0 ? 0 : drawBatchNanos / 1000 / drawFrames;
    }

    /** Merged-chunk cost, split into cull test, state setup and submission. */
    public String batchSplitReport() {
        if (drawFrames == 0) return "";
        final int f = drawFrames;
        return String.format(java.util.Locale.US, " (cull=%d setup=%d submit=%d us)",
                batchCullNanos / 1000 / f, batchSetupNanos / 1000 / f,
                batchSubmitNanos / 1000 / f);
    }

    /** Per-frame average Java-side transform cost, in microseconds. */
    public long drawCpuMicros() {
        return drawFrames == 0 ? 0 : drawCpuNanos / 1000 / drawFrames;
    }

    /** Per-frame average GL submission cost, in microseconds. */
    public long drawGlMicros() {
        return drawFrames == 0 ? 0 : drawGlNanos / 1000 / drawFrames;
    }

    /** Reset the per-frame split so the log prints an average, not a spike. */
    public void resetDrawSplit() {
        drawCpuNanos = 0;
        drawGlNanos = 0;
        drawBatchNanos = 0;
        batchCullNanos = 0;
        batchSetupNanos = 0;
        batchSubmitNanos = 0;
        drawFrames = 0;
    }

    public int batchDrawCount() {
        return batchDraws;
    }

    /** Vertices submitted this frame, both paths. See {@link #vertsDrawn}. */
    public long drawnVerts() {
        return vertsDrawn;
    }

    /**
     * @param inst     five floats per instance: model index, x, y, z, yaw
     * @param scale    mesh units to normalized scene units
     */
    public void draw(float[] projectionView, float[] inst, int count, float scale,
                     float[] lightDir, float[] ambient, float[] diffuse) {
        if (inst == null || count == 0) return;
        initIfNeeded();
        if (program == 0) return;
        GLES20.glUseProgram(program);
        GLES20.glUniform3f(uLightDir, lightDir[0], lightDir[1], lightDir[2]);
        lightX = lightDir[0];
        lightY = lightDir[1];
        lightZ = lightDir[2];
        GLES20.glUniform3f(uAmbient, ambient[0], ambient[1], ambient[2]);
        GLES20.glUniform3f(uDiffuse, diffuse[0], diffuse[1], diffuse[2]);
        GLES20.glUniform1i(uTexture, 0);
        GLES20.glUniform1f(uAlphaTest, alphaTest ? 1f : 0f);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glFrontFace(GLES20.GL_CCW);
        if (cullMode > 0) {
            GLES20.glEnable(GLES20.GL_CULL_FACE);
            GLES20.glCullFace(cullMode == 1 ? GLES20.GL_BACK : GLES20.GL_FRONT);
        } else {
            GLES20.glDisable(GLES20.GL_CULL_FACE);
        }

        drawnInstances = 0;
        vertsDrawn = 0;
        frozenPoses = 0;
        heldVboDraws = 0;
        farDraws = 0;
        farVertsDrawn = 0;
        liveDraws = 0;
        batchDraws = 0;
        ++drawFrames;
        if (cullInstances) buildFrustum(projectionView);
        final boolean logSlots = staggerLog && !staggerLogged;
        updateMovingState(inst, count);
        // Phase 0: plan the shared model clips, then decide which instances
        // need their own pose. Both only queue jobs; no GL calls until phase 2.
        prepareSkinFrame(count);
        updateAnimation();
        for (int i = 0; i < count; ++i) {
            final int o = i * 5;
            final int model = (int) inst[o];
            if (model < 0 || model >= modelCount) continue;
            // Scenery already baked into a merged buffer is drawn once, below;
            // drawing it here as well would paint it twice for nothing.
            if (i < batchSkip.length && batchSkip[i]) continue;
            FloatBuffer vb = buffers[model];
            boolean heldPose = false;
            final ShortBuffer ib = indices[model];
            if (vb == null || ib == null || ib.capacity() == 0) continue;

            final float buildScale = instanceScale != null && i < instanceScale.length
                    ? instanceScale[i] : 1f;
            // A zero scale is a degenerate matrix; a hair above zero keeps the
            // instance invisible without asking the driver to normalise a
            // singularity.
            final float drawScale = scale * (buildScale > 0.0005f ? buildScale : 0.0005f);
            // Off screen means no skinning, no matrix, no draw call. This is
            // the whole of the fix for big maps: the props outside the view
            // were never the ones a player could see.
            if (cullInstances && !instanceVisible(inst, o, model, drawScale)) continue;

            // Identical units used to share one skinned buffer and marched in
            // lockstep. Skin a phase-shifted pose into a slot-owned buffer so
            // each unit sits at its own point in the clip. The phase comes from
            // world position, so it survives a change of draw order and a
            // freeze+frame capture stays reproducible for A/B comparison.
            if (staggerAnimation && animatedModels > 0
                    && clipCurrent[model] >= 0 && plannedFrame[model] >= 0) {
                final int frames = clipFrames[model][clipCurrent[model]];
                if (frames > 1) {
                    final int px = Math.round(inst[o + 1] * 1000f);
                    final int pz = Math.round(inst[o + 3] * 1000f);
                    final int phase = Math.floorMod(px * 73856093 ^ pz * 19349663, frames);
                    // Too small to read a pose: every such instance of this
                    // model shares one frozen pose, uploaded to the GPU once and
                    // never touched again. The unit keeps a standing pose; it
                    // just stops paying to walk.
                    if (poseInvisible(model, drawScale, inst, o)) {
                        final FloatBuffer shared = heldSlotFor(model);
                        if (shared != null) {
                            vb = shared;
                            heldPose = true;
                            ++frozenPoses;
                        }
                    }
                    if (!heldPose) {
                        final int base = fixedFrame >= 0 ? fixedFrame : plannedFrame[model];
                        final int frame = Math.floorMod(base + phase, frames);
                        final FloatBuffer dst = ensureSlot(i, buffers[model].capacity());
                        if (slotModel[i] != model || slotFrame[i] != frame) {
                            if (skinThreads > 1) {
                                final int j = jobCount++;
                                jobSlot[j] = i;
                                jobModel[j] = model;
                                jobClip[j] = clipCurrent[model];
                                jobFrame[j] = frame;
                                jobOk[j] = -1;
                                jobKind[j] = 0;
                                jobDst[j] = slotRaw[i];
                                vb = dst;
                            } else {
                                final long t = System.nanoTime();
                                if (NativeBridge.nativeModelPackSkin(packPath, model,
                                        clipCurrent[model], frame, slotRaw[i]) >= 0) {
                                    slotModel[i] = model;
                                    slotFrame[i] = frame;
                                    vb = dst;
                                    skinNanos += System.nanoTime() - t;
                                    ++skinCalls;
                                    ++animFrameCounter;
                                }
                            }
                            if (logSlots) {
                                Log.i(TAG, "stagger slot=" + i + " model=" + model
                                        + " pos=" + inst[o + 1] + "," + inst[o + 3]
                                        + " phase=" + phase + " frame=" + frame + "/" + frames);
                            }
                        } else {
                            vb = dst;
                        }
                    }
                }
            }
            drawVb[i] = vb;
            drawHeld[i] = heldPose;
            drawVisible[i] = true;
            // Hand the transform to the worker threads as plain floats: reading
            // the instance array from four threads at once would be four
            // pointers into the same cache lines for no reason.
            instPos[i * 3] = inst[o + 1];
            instPos[i * 3 + 1] = inst[o + 2];
            instPos[i * 3 + 2] = inst[o + 3];
            instYaw[i] = inst[o + 4];
            instDrawScale[i] = drawScale;
        }

        // Phase 2: all pose buffers are complete. From here on we are back on
        // the render thread and every call is a GL call or its uniform setup.
        final long skinWallStart = System.nanoTime();
        runSkinJobs(projectionView, count, scale);
        skinWallNanos = System.nanoTime() - skinWallStart;
        for (int i = 0; i < count; ++i) {
            if (!drawVisible[i]) continue;
            final long c0 = System.nanoTime();
            final int o = i * 5;
            final int model = (int) inst[o];
            final FloatBuffer vb = drawVb[i];
            final boolean heldPose = drawHeld[i];
            final ShortBuffer ib = indices[model];
            GLES20.glUniformMatrix4fv(uMvp, 1, false, instMvp, i * 16);
            GLES20.glUniform1f(uCut, cutFor(i, model, instanceCut));
            applyPassTint(i);
            // The model matrix turns the mesh by -yaw, so the sun has to turn by
            // +yaw to stay put in the world: the dot product below is then the
            // one the artist lit the mesh for.
            if (lightWithYaw) {
                final float ca = (float) Math.cos(-inst[o + 4]);
                final float sa = (float) Math.sin(-inst[o + 4]);
                GLES20.glUniform3f(uLightDir, ca * lightX - sa * lightZ, lightY,
                        sa * lightX + ca * lightZ);
            }

            if (textureIds[model] != 0) {
                GLES20.glUniform1f(uTextured, 1f);
                GLES20.glUniform1f(uAlphaTest, alphaTestOf(model));
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureIds[model]);
                if (modelTint != null) {
                    GLES20.glUniform3f(uTint, modelTint[model * 3], modelTint[model * 3 + 1],
                            modelTint[model * 3 + 2]);
                }
                if (modelVoid != null) {
                    GLES20.glUniform3f(uVoid, modelVoid[model * 3], modelVoid[model * 3 + 1],
                            modelVoid[model * 3 + 2]);
                    GLES20.glUniform1f(uMono, modelMono[model]);
                }
            } else {
                GLES20.glUniform1f(uTextured, 0f);
                GLES20.glUniform1f(uAlphaTest, 0f);
            }

            // A skinned instance borrows a slot buffer that was written this
            // frame, so only instances still pointing at the model's own mesh
            // can be drawn from the GPU copy.
            drawCpuNanos += System.nanoTime() - c0;
            final long g0 = System.nanoTime();
            final boolean fromGpu = useVbo && vb == buffers[model] && ensureModelVbo(model);
            // A frozen pose has its own buffer object, so it is drawn from the
            // GPU even though its FloatBuffer is not the model's own. Only the
            // indices come from the model: a skin moves vertices and leaves the
            // triangles alone.
            if (heldPose && useVbo && heldVbo != null && model < heldVbo.length
                    && heldVbo[model] != 0) {
                final int ibo = ensureModelIbo(model);
                if (ibo != 0) {
                    bindVboArrays(heldVbo[model], ibo);
                    GLES20.glDrawElements(GLES20.GL_TRIANGLES, ib.capacity(),
                            GLES20.GL_UNSIGNED_SHORT, 0);
                    ++heldVboDraws;
                } else {
                    bindClientArrays(vb, ib);
                    GLES20.glDrawElements(GLES20.GL_TRIANGLES, ib.capacity(),
                            GLES20.GL_UNSIGNED_SHORT, ib);
                }
            } else if (fromGpu) {
                bindVboArrays(modelVbo[model], modelIbo[model]);
                GLES20.glDrawElements(GLES20.GL_TRIANGLES, ib.capacity(),
                        GLES20.GL_UNSIGNED_SHORT, 0);
            } else {
                bindClientArrays(vb, ib);
                GLES20.glDrawElements(GLES20.GL_TRIANGLES, ib.capacity(),
                        GLES20.GL_UNSIGNED_SHORT, ib);
            }
            vertsDrawn += buffers[model].capacity() / FPV;
            ++drawnInstances;
            ++liveDraws;
            drawGlNanos += System.nanoTime() - g0;
        } // end of phase 2 (GL only)
        // Scaffolding and egg pods share the building's transform for as long
        // as its build sequence runs, so they are drawn here rather than as
        // objects of their own.
        if (instanceExtra != null) {
            for (int i = 0; i < count; ++i) {
                final int extra = i < instanceExtra.length ? instanceExtra[i] : -1;
                if (extra < 0 || extra >= modelCount) continue;
                // Extra meshes ride the same transform, so they follow the same
                // visibility answer: a scaffold behind the camera is not drawn
                // either.
                if (cullInstances && !instanceVisible(inst, i * 5, extra,
                        scale * (instanceScale != null && i < instanceScale.length
                                && instanceScale[i] > 0.0005f ? instanceScale[i] : 1f))) {
                    continue;
                }
                drawExtraMesh(projectionView, inst, i * 5, extra, scale, modelMatrix, mvp,
                        cutFor(i, extra, instanceCutExtra));
            }
        }
        // Merged scenery last: it shares the depth buffer, so the order only
        // decides who wins a tie on the same pixel, and props are behind units.
        final long tBatch = System.nanoTime();
        if (batchChunks > 0) drawBatches(projectionView);
        drawBatchNanos += System.nanoTime() - tBatch;
        GLES20.glDisableVertexAttribArray(aPos);
        GLES20.glDisableVertexAttribArray(aNormal);
        GLES20.glDisableVertexAttribArray(aUv);
        if (cullMode > 0) GLES20.glDisable(GLES20.GL_CULL_FACE);
        if (logSlots) staggerLogged = true;
    }

    /**
     * Turns a reveal fraction into a mesh-space cut height.
     *
     * <p>The caller passes how much of the model should be standing (0 at the
     * ground, 1 at the top) and the pass scales it by the model's own rest-pose
     * height. Doing the multiply here keeps the renderer from having to know
     * how tall a cage or a pod is in mesh units, and it keeps the two draws of
     * an instance (body and extra) consistent.
     */
    private float cutFor(int instance, int model, float[] fractions) {
        if (fractions == null || instance >= fractions.length) return -1f;
        final float f = fractions[instance];
        if (f < 0f) return -1f;
        if (f >= 1f) return -1f;
        final float top = modelTop != null && model < modelTop.length ? modelTop[model] : 0f;
        // A model with no measured height cannot be cut - drawing nothing would
        // be a silent disappearance rather than a reveal.
        if (top <= 0f) return -1f;
        return f * top;
    }

    /**
     * Draws one construction extra (scaffold cage, egg pod) in an instance's
     * transform.
     *
     * <p>The cage is skinned like any other model: its entry carries the rig it
     * was cut for (`W3DHierarchy:SBBARRACKS_SCAFFOLD`, 46 bones) and its own
     * clip, so {@code updateAnimation} refreshes this buffer every frame and
     * the crane hook travels while the structure goes up. The egg pod is rigid:
     * its parts have no bone stream, and the pack gives it neither skeleton nor
     * clip - the buffer is simply the model-space geometry.
     */
    private void drawExtraMesh(float[] projectionView, float[] inst, int o, int model,
                               float scale, float[] modelMatrix, float[] mvp, float cut) {
        final FloatBuffer vb = buffers[model];
        final ShortBuffer ib = indices[model];
        if (vb == null || ib == null || vb.capacity() == 0) return;
        Matrix.setIdentityM(modelMatrix, 0);
        Matrix.translateM(modelMatrix, 0, inst[o + 1], inst[o + 2], inst[o + 3]);
        Matrix.rotateM(modelMatrix, 0, (float) Math.toDegrees(-inst[o + 4]), 0f, 1f, 0f);
        Matrix.scaleM(modelMatrix, 0, scale, scale, scale);
        Matrix.multiplyMM(mvp, 0, projectionView, 0, modelMatrix, 0);
        GLES20.glUniformMatrix4fv(uMvp, 1, false, mvp, 0);
        GLES20.glUniform1f(uCut, cut);
        applyPassTint(o / 5);
        if (lightWithYaw) {
            final float ca = (float) Math.cos(-inst[o + 4]);
            final float sa = (float) Math.sin(-inst[o + 4]);
            GLES20.glUniform3f(uLightDir, ca * lightX - sa * lightZ, lightY,
                    sa * lightX + ca * lightZ);
        }
        if (textureIds[model] != 0) {
            GLES20.glUniform1f(uTextured, 1f);
            GLES20.glUniform1f(uAlphaTest, alphaTestOf(model));
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureIds[model]);
            if (modelTint != null) {
                GLES20.glUniform3f(uTint, modelTint[model * 3], modelTint[model * 3 + 1],
                        modelTint[model * 3 + 2]);
            }
            if (modelVoid != null) {
                GLES20.glUniform3f(uVoid, modelVoid[model * 3], modelVoid[model * 3 + 1],
                        modelVoid[model * 3 + 2]);
                GLES20.glUniform1f(uMono, modelMono[model]);
            }
        } else {
            GLES20.glUniform1f(uTextured, 0f);
            GLES20.glUniform1f(uAlphaTest, 0f);
        }
        final boolean fromGpu = useVbo && ensureModelVbo(model);
        if (fromGpu) {
            bindVboArrays(modelVbo[model], modelIbo[model]);
            GLES20.glDrawElements(GLES20.GL_TRIANGLES, ib.capacity(),
                    GLES20.GL_UNSIGNED_SHORT, 0);
        } else {
            bindClientArrays(vb, ib);
            GLES20.glDrawElements(GLES20.GL_TRIANGLES, ib.capacity(),
                    GLES20.GL_UNSIGNED_SHORT, ib);
        }
        vertsDrawn += vb.capacity() / FPV;
    }

    /** Stores this instance's house colour; black when the side has none. */
    private void applyPassTint(int instance) {        float r = 0f, g = 0f, b = 0f;
        if (teamTint != null && instanceTeam != null && instance < instanceTeam.length) {
            final int team = instanceTeam[instance];
            if (team >= 0 && team * 3 + 2 < teamTint.length) {
                r = teamTint[team * 3];
                g = teamTint[team * 3 + 1];
                b = teamTint[team * 3 + 2];
            }
        }
        GLES20.glUniform3f(uPass, r, g, b);
    }

    private void releaseTextures() {
        if (textureIds == null) return;
        for (int id : textureIds) {
            if (id != 0) GLES20.glDeleteTextures(1, new int[]{id}, 0);
        }
        textureIds = null;
    }

    private static int compile(int type, String source) {
        final int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, source);
        GLES20.glCompileShader(shader);
        final int[] ok = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) {
            Log.e(TAG, "model shader failed: " + GLES20.glGetShaderInfoLog(shader));
        }
        return shader;
    }
}
