package com.qzrsa.ra3port.gles;

import android.os.SystemClock;
import android.opengl.GLES20;
import android.opengl.Matrix;
import android.util.Log;
import android.opengl.GLSurfaceView;

import com.qzrsa.ra3port.Economy;
import com.qzrsa.ra3port.GameData;
import com.qzrsa.ra3port.WeaponData;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.util.Locale;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * GLES 2.0 renderer for the native-decoded RA3 height field, tile atlas and objects.
 *
 * Every blend cell is drawn as its own quad so it can carry a full 32x32 atlas
 * rectangle, and the fragment stage applies the map's GlobalLighting ambient,
 * diffuse and sun vector to per-vertex normals taken from the height field.
 *
 * Objects from the ObjectsList chunk are extruded into rotated boxes whose
 * footprint comes from their type name, so the scene reads as a real base
 * layout instead of a cloud of dots. FogSettings drives a linear fog term and
 * GlobalWaterSettings can add a translucent water plane.
 */
public class TerrainRenderer implements GLSurfaceView.Renderer {
    private static final String VERTEX_SHADER =
            "attribute vec3 aPos;\n" +
            "attribute vec4 aColor;\n" +
            "attribute vec2 aUV;\n" +
            "attribute vec3 aNormal;\n" +
            "attribute vec2 aUVB;\n" +
            "attribute float aBlend;\n" +
            "uniform mat4 uMvp;\n" +
            "uniform vec3 uCamPos;\n" +
            "uniform vec3 uLightDir;\n" +
            "uniform vec3 uAmbient;\n" +
            "uniform vec3 uDiffuse;\n" +
            "varying vec4 vColor;\n" +
            "varying vec2 vUV;\n" +
            "varying vec2 vUVB;\n" +
            "varying float vBlend;\n" +
            "varying vec3 vLight;\n" +
            "varying float vFogDepth;\n" +
            "varying highp vec2 vWorld;\n" +
            "void main() {\n" +
            "  float ndl = max(dot(normalize(aNormal), normalize(uLightDir)), 0.0);\n" +
            "  vLight = uAmbient + uDiffuse * ndl;\n" +
            "  vColor = aColor;\n" +
            "  vUV = aUV;\n" +
            "  vUVB = aUVB;\n" +
            "  vBlend = aBlend;\n" +
            "  vWorld = aPos.xz;\n" +
            "  vFogDepth = length(aPos - uCamPos);\n" +
            "  gl_Position = uMvp * vec4(aPos, 1.0);\n" +
            "}";

    private static final String FRAGMENT_SHADER =
            // highp where the device has it: the world->cell transform turns
            // +-1 render units into a cell index near 130, and fp16 would
            // quantise fract(gx) into 0.125 steps there - visible banding on
            // every blend mask. The 16-bit secondary cell index also needs
            // highp both as float (255*65280 overflows fp16) and as int.
            "#ifdef GL_FRAGMENT_PRECISION_HIGH\n" +
            "precision highp float;\n" +
            "#else\n" +
            "precision mediump float;\n" +
            "#endif\n" +
            "uniform sampler2D uTex;\n" +
            "uniform sampler2D uLut;\n" +
            "uniform sampler2D uBlendLut;\n" +
            "uniform float uTextured;\n" +
            "uniform float uWaterMode;\n" +
            "uniform float uTime;\n" +
            "uniform vec3 uFogColor;\n" +
            "uniform float uFogNear;\n" +
            "uniform float uFogFar;\n" +
            "uniform float uFogOn;\n" +
            "uniform highp vec4 uGrid;\n" +
            "uniform highp vec4 uAtlas;\n" +
            "varying vec4 vColor;\n" +
            "varying vec2 vUV;\n" +
            "varying vec2 vUVB;\n" +
            "varying float vBlend;\n" +
            "varying vec3 vLight;\n" +
            "varying float vFogDepth;\n" +
            "varying highp vec2 vWorld;\n" +
            // Shape of the second-texture mask inside one cell, from the
            // BlendDirection flags. p is the position in the cell, 0..1 in map
            // X and map Z. The names look mirrored (Left -> +X) because they
            // are relative to the secondary-texture block, measured against
            // the 8 neighbours at 90-96% agreement on two maps:
            //   1 Left -> east edge   17 Right -> west edge
            //   2 Bottom -> +Z edge   18 Top -> -Z edge
            //  36/40/52/56 outer corners: two edge bands overlap (max)
            //   4/20/8/24 Except* inner corners: one wedge (min)
            // dir 0 means no recorded direction: fall back to a flat mask.
            "float blendMask(float dir, vec2 p) {\n" +
            "  float ex = smoothstep(0.4, 1.0, p.x);\n" +
            "  float wx = smoothstep(0.4, 1.0, 1.0 - p.x);\n" +
            "  float sz = smoothstep(0.4, 1.0, p.y);\n" +
            "  float nz = smoothstep(0.4, 1.0, 1.0 - p.y);\n" +
            "  int d = int(dir + 0.5);\n" +
            "  if (d == 1)  return ex;\n" +
            "  if (d == 17) return wx;\n" +
            "  if (d == 2)  return sz;\n" +
            "  if (d == 18) return nz;\n" +
            "  if (d == 36) return max(ex, sz);\n" +
            "  if (d == 40) return max(wx, sz);\n" +
            "  if (d == 52) return max(ex, nz);\n" +
            "  if (d == 56) return max(wx, nz);\n" +
            "  if (d == 4)  return min(ex, sz);\n" +
            "  if (d == 20) return min(ex, nz);\n" +
            "  if (d == 8)  return min(wx, sz);\n" +
            "  if (d == 24) return min(wx, nz);\n" +
            "  return 1.0;\n" +
            "}\n" +
            // Secondary-texture atlas UV for one pixel. secCellF is the 16-bit
            // cell index from the LUT: index = textureIndex * 64 + position,
            // and the position code is a permutation of the 8x8 grid (rx/ry
            // fine bits, bx/by coarse pair bits, cx/cy the cell inside the
            // texture period). This mirrors the UV table native builds.
            // p is the position inside the cell, so the secondary texture is
            // sampled continuously across the cell - the same half-texel
            // inset the primary UV carries, not one colour per cell.
            // uAtlas = (texturesPerRow, textureSizePx, subCellPx, atlasWidth).
            // All decoding is arithmetic (mod/floor): GLSL ES 1.00 fragment
            // shaders have no bit operators (an Adreno driver rejects them),
            // and int maths would be mediump on some devices anyway.
            "vec2 secUv(float secCellF, vec2 p) {\n" +
            "  highp float secCell = floor(secCellF + 0.5);\n" +
            "  highp float texIdx = floor(secCell / 64.0);\n" +
            "  highp float pos = secCell - texIdx * 64.0;\n" +
            "  highp float rx = mod(pos, 2.0);\n" +
            "  highp float ry = mod(floor(pos / 2.0), 2.0);\n" +
            "  highp float bx = mod(floor(pos / 4.0), 4.0);\n" +
            "  highp float by = mod(floor(pos / 16.0), 4.0);\n" +
            "  highp float cx = bx * 2.0 + rx;\n" +
            "  highp float cy = by * 2.0 + ry;\n" +
            "  highp float texCol = mod(texIdx, uAtlas.x);\n" +
            "  highp float texRow = floor(texIdx / uAtlas.x);\n" +
            "  highp float base = uAtlas.z;\n" +
            "  highp float inset = 0.5;\n" +
            "  highp float span = base - 2.0 * inset;\n" +
            "  highp float px = texCol * uAtlas.y + cx * base + inset + p.x * span;\n" +
            "  highp float py = texRow * uAtlas.y + cy * base + inset + p.y * span;\n" +
            "  return vec2(px / uAtlas.w, py / uAtlas.w);\n" +
            "}\n" +
            "void main() {\n" +
            "  vec4 base;\n" +
            "  if (uWaterMode > 0.5) {\n" +
            "    // vUV.x is terrain-relative depth, vUV.y a world-space phase.\n" +
            "    // LUTDepthTint.tga supplies the real shallow->deep colour ramp;\n" +
            "    // the small sine offset is an approximation of the ripple bump.\n" +
            "    float wave = 0.035 * sin(vUV.y * 26.0 + uTime * 2.2)\n" +
            "               + 0.020 * sin(vUV.y * 61.0 - uTime * 1.4);\n" +
            "    vec3 tint = texture2D(uLut,\n" +
            "        vec2(clamp(vUV.x + wave, 0.0, 1.0), 0.5)).rgb;\n" +
            "    base = vec4(mix(vColor.rgb, tint, 0.75), vColor.a);\n" +
            "  } else if (uTextured > 0.5) {\n" +
            "    vec3 albedo = texture2D(uTex, vUV).rgb;\n" +
            "    if (vBlend > 0.001) {\n" +
            "      // Blend cells carry a second texture from the map's BlendInfo\n" +
            "      // table. The LUT has one texel per map cell: R is the 6-bit\n" +
            "      // BlendDirection, G the 8-bit weight, B/A the 16-bit secondary\n" +
            "      // cell index. World position -> cell -> per-pixel mask, so the\n" +
            "      // band shape and the secondary sample are exact even inside a\n" +
            "      // quad that spans two cells.\n" +
            "      highp float gx = vWorld.x * uGrid.z + uGrid.x;\n" +
            "      highp float gz = vWorld.y * uGrid.z + uGrid.y;\n" +
            "      highp vec2 cell = vec2(floor(gx), floor(gz));\n" +
            "      vec4 lut = texture2D(uBlendLut,\n" +
            "          vec2((cell.x + 0.5) / (uGrid.x * 2.0),\n" +
            "               (cell.y + 0.5) / uGrid.w));\n" +
            "      float mask = lut.g * blendMask(lut.r * 255.0,\n" +
            "                                     vec2(fract(gx), fract(gz)));\n" +
            "      if (mask > 0.001) {\n" +
            "        vec3 albedoB = texture2D(uTex,\n" +
            "            secUv(lut.b * 255.0 + lut.a * 65280.0,\n" +
            "                  vec2(fract(gx), fract(gz)))).rgb;\n" +
            "        albedo = mix(albedo, albedoB, min(mask, 1.0));\n" +
            "      }\n" +
            "    }\n" +
            "    albedo *= vColor.rgb;\n" +
            "    base = vec4(albedo * vLight, vColor.a);\n" +
            "  } else {\n" +
            "    base = vec4(vColor.rgb * mix(vec3(1.0), vLight, 0.65), vColor.a);\n" +
            "  }\n" +
            "  float f = clamp((vFogDepth - uFogNear) / max(uFogFar - uFogNear, 1e-4),\n" +
            "                  0.0, 1.0) * uFogOn;\n" +
            "  gl_FragColor = vec4(mix(base.rgb, uFogColor, f), base.a);\n" +
            "}";

    // pos3 + color4 + uv2 + normal3 + uvB2 + blendWeight1
    // uvB/blend carry the second texture of a blend cell and how strongly it
    // shows; 0 means "no second texture" and the fragment shader pays nothing.
    private static final int FLOATS_PER_VERTEX = 15;
    private static final int STRIDE = FLOATS_PER_VERTEX * 4;
    private static final int BOX_VERTS = 8;
    /**
     * Ground quads per side in one drawn chunk. At two map cells per quad this
     * is a 64x64 cell patch: big enough that the draw count stays in the dozens
     * even on the largest map, small enough that a default camera culls most of
     * them instead of paying for the whole map every frame.
     */
    private static final int TERRAIN_CHUNK_QUADS = 32;
    /**
     * Where a slope starts reading as a cliff, measured as {@code 1 - normal.y}:
     * 0.25 is about 45 degrees (tile already stretched, still a lawn) and 0.62
     * about 70 degrees (a wall). In between the tint eases in, so a bank fades
     * from grass to dirt instead of switching at an edge.
     */
    private static final float CLIFF_SOFT = 0.25f;
    private static final float CLIFF_HARD = 0.62f;

    /** Cap on how many health bars a box selection may draw. */
    private static final int MAX_HP_BARS = 48;
    private static final int BOX_INDICES = 36;
    private static final float WORLD_SCALE = 10.0f;
    /**
     * RA3 world units per terrain cell. ObjectsList world coordinates span about
     * 8.5 units per cell on the tutorial map and the W3DMesh geometry agrees, so
     * one cell is 8 world units across.
     */
    private static final float CELL_WORLD = 8.0f;
    /** The u16 heightmap stores world height as a 1/32 fixed point value. */
    private static final float HEIGHT_UNIT = 32.0f;
    /**
     * True relief is only 4-5 cells across a 300 cell map, which reads as a flat
     * plate from the orbit camera, so the vertical scale is exaggerated slightly.
     */
    private static final float HEIGHT_EXAGGERATION = 2.0f;
    // One map cell maps to one 32px cell of a 256px terrain texture: the sheet
    // is laid over an 8x8 cell period, 256/8 = 32. This is also the UV step, so
    // a wrong value samples the wrong fraction of the cell.
    private static final float TILE_PX = 32f;
    // Terrain height is strongly exaggerated, so boxes get the same gain or they
    // look like flat decals next to the hills.
    private static final float VERTICAL_GAIN = 2.5f;

    private volatile short[] heights;
    private volatile byte[] colors;
    private volatile short[] tiles;
    /** Secondary tile value and weight per cell, for two-texture blend cells. */
    private volatile short[] blendTiles;
    private volatile byte[] blendWeights;
    /** 6-bit BlendDirection per cell; drives where the second texture shows. */
    private volatile byte[] blendDirs;
    /** Second-texture UV and weight of the quad currently being emitted. */
    private final float[] quadUvB = new float[2];
    private float quadBlend;
    /** Local position of the current vertex inside its quad, for dir weights. */
    private float quadLocalX;
    private float quadLocalY;
    /** Origin and span of the current quad in map cells. */
    private int quadGx0;
    private int quadGy0;
    private int quadCellsX;
    private int quadCellsY;
    private volatile byte[] atlas;
    private volatile float[] tileUv;
    private volatile String[] objects;
    /**
     * Spawn table from the map's waypoint objects, indexed by seat: entry 0 is
     * {@code Player_1_Start}, the seat the player opens on. Scene coordinates,
     * so the minimap and the base anchors read the same numbers.
     */
    private final String[] startName = new String[6];
    private final float[] startX = new float[6];
    private final float[] startZ = new float[6];
    /** Seat each computer was given (1-based, 0 = it fell back to geometry). */
    private final int[] aiStartSeat = new int[3];
    private volatile int atlasWidth;
    private volatile int atlasHeight;
    private volatile int gridWidth;
    private volatile int gridHeight;
    private volatile boolean meshPending;
    /** Map cells per ground quad; 2 keeps the vertex buffer sane. See buildMesh. */
    private int step = 2;

    // Map environment, defaults used until the native layer reports real values.
    private volatile float[] ambient = {0.6f, 0.6f, 0.6f};
    private volatile float[] diffuse = {1.0f, 1.0f, 1.0f};
    private volatile float[] lightDir = {0.5f, 0.4f, -0.75f};
    /** Model lighting is lifted off the map's terrain ambient; see setEnvironment. */
    private float[] modelAmbient = {0.28f, 0.29f, 0.30f};
    private float[] modelDiffuse = {0.95f, 0.95f, 0.92f};
    private volatile boolean waterEnabled;
    private volatile float waterHeight;
    /** Water surface in heightmap units, -1 when the map has no visible water. */
    private volatile int waterLevel = -1;
    /** Render height per heightmap unit; derived from the map size in buildMesh. */
    private volatile float heightScale = 1e-4f;
    private volatile boolean fogEnabled;
    private volatile float fogFar;
    private volatile float[] fogColor = {0.62f, 0.68f, 0.75f};

    // Terrain elevation bounds captured during mesh build, needed to place boxes.
    private volatile float groundMin;
    private volatile float groundSpan = 1f;

    // Object bookkeeping for picking.
    // --- real model pack --------------------------------------------------
    // Object types that resolve to a W3DMesh record are drawn from the packed
    // geometry instead of the heuristic box; everything else stays a box.
    private final ModelPass modelPass = new ModelPass();
    // Rolling frame cost, logged every couple of seconds: skinning is the only
    // per-frame work that scales with how many buildings are animated.
    private long lastFrameNanos;
    private long frameNanos;
    private int frameCount;
    // --- simulation clock ------------------------------------------------
    // The simulation runs on a fixed tick, never on the frame delta. This is
    // not an optimisation: a variable step makes the outcome depend on how
    // fast the device draws, so two phones watching the same match diverge
    // within seconds. Networking needs every peer to compute the same state
    // from the same inputs, which is only possible if the step is a constant.
    //
    // 30 Hz matches the retail logic rate and costs nothing: the costs that
    // matter (skinning, terrain, draw submission) are per frame, not per tick.
    static final int TICK_HZ = 30;
    static final float TICK_SECONDS = 1f / TICK_HZ;
    /** Real time not yet spent by the simulation, in nanoseconds. */
    private long tickAccumNanos;
    /** Ticks simulated since the match started; the network's frame number. */
    private int simTick;
    /** Ticks simulated in the current frame, for the log. */
    private int ticksThisFrame;
    private int tickClampCount;
    /** How often to log a state fingerprint; 0 disables it. */
    private int hashEveryTicks = TICK_HZ;
    /**
     * Longest run of catch-up ticks allowed in one frame. Without a cap a slow
     * frame asks for more ticks, which makes the next frame slower still.
     */
    private static final int MAX_TICKS_PER_FRAME = 4;
    // Where the frame actually goes. The multi-core question cannot be answered
    // from a total: 20 ms of GPU wait and 20 ms of Java both print as 20 ms, and
    // only one of them can be fixed with threads.
    private long segLogicNanos;
    private long segTerrainNanos;
    private long segModelNanos;
    private long segTailNanos;
    // Inside the model segment: CPU-side transform and uniform work versus the
    // draw submission itself. Threads can only help the first half.
    private long segPoseNanos;
    private long segMatrixNanos;
    private long segDrawNanos;
    private long segHeadNanos;
    private volatile String packPath;
    private volatile String[] packNames = new String[0];
    private volatile float[][] packVerts;
    private volatile short[][] packIndices;
    private volatile int[][] packTexSize;
    private volatile byte[][] packTexPixels;
    private volatile boolean packPending;
    private volatile float[] instanceData = new float[0];
    private volatile int instanceCount;
    /**
     * Scenery is merged into world-space buffers because its transform never
     * changes; a new map, a new model pack or a rebuilt instance list all
     * invalidate that merge, and nothing else does.
     */
    private boolean propBatchesDirty;
    private volatile float modelScale = 0.001f;
    private volatile String pendingFocus;
    /** Which placement of {@link #pendingFocus} to frame, counting from zero. */
    private volatile int pendingFocusIndex;
    /** True once the default framing has been applied, so a rebuild keeps the camera. */
    private boolean framed;
    /** One-shot camera distance from {@code --ef dist}, for close-up captures. */
    private volatile float pendingDistance;
    /** One-shot camera pitch from {@code --ef pitch}, for close-up captures. */
    private volatile float pendingPitch = Float.NaN;

    /** Debug gallery layout: columns and slot pitch, measured in map cells. */
    /** Dumps the first 40 resolved placements to logcat; handy when debugging type mapping. */
    private static final boolean DEBUG_INSTANCES = false;
    private static final int GALLERY_COLUMNS = 3;
    private static final int GALLERY_SPACING_CELLS = 22;
    /** Unit demo: patrol radius in world units (the map spans -1..1) and angular rate. */
    private static final float UNIT_PATROL_RADIUS = 0.045f;
    private static final float UNIT_PATROL_RATE = 0.5f;
    /** Ordered units drive at this speed, world units per second. */
    private static final float UNIT_SPEED = 0.08f;
    /** How close a tap has to land to a unit's centre to select it, in pixels. */
    private static final float TAP_RADIUS_PX = 44f;
    /**
     * Ceiling on the model-follows tolerance. A barracks is hundreds of pixels
     * wide, and without a cap a tap meant as a move order would land on the
     * building behind the finger.
     */
    private static final float TAP_RADIUS_MAX_PX = 140f;
    /** Beyond this the nearest-unit probe is noise, so a miss stays quiet. */
    private static final float MISS_LOG_PX = 400f;
    /** A group order keeps this many waypoints per unit, oldest ones dropped first. */
    private static final int MAX_PATH_POINTS = 16;
    /** Spacing between formation slots for one waypoint, in scene units. */
    private static final float WAYPOINT_SPACING = 0.022f;
    /**
     * A delivery is lifted this far off the sampled ground. The terrain mesh is
     * drawn through the midpoints of two-cell quads, so the exact cell height
     * can sit a little under the rendered surface and bury a model's base.
     */
    private static final float SPAWN_LIFT = 0.001f;
    private static final int MARK_SEGMENTS = 48;
    private FloatBuffer markBuffer;
    /** Trigger area polygons: packed source data and the built line vertices. */
    private volatile float[] areaPacked;
    private FloatBuffer areaBuffer;
    private int areaVertCount;
    private int areaFillVerts;
    /**
     * Whether the trigger-area overlay is painted at all.
     *
     * <p>Off by default: retail Red Alert 3 never shows these polygons, they are
     * map-authoring scaffolding (spawn guards, reveal shroud bounds, script
     * regions). V120 drew them unconditionally and a custom map with several
     * overlapping large regions turned the whole left half of the screen into
     * flat magenta, which reads exactly like a broken terrain texture. The
     * viewer exposes a 区域 chip instead.
     */
    private volatile boolean showAreaOverlay;

    /**
     * Vertical field of view, radians.
     *
     * <p>0.9 rad (51.6°) was the value this port started with and it is too
     * wide: at the orbit distance a player actually uses, a barracks filled a
     * sixth of the screen and the horizon swept away into a fisheye. Retail
     * Red Alert 3 sits near 45°, which is what 0.78 gives, and the narrower
     * cone is most of the reason a building now reads as a building.
     */
    private static final float FOV_Y = 0.78f;

    /**
     * Health bar size in device pixels. Retail draws a fixed-size bar: a
     * conscript three metres from the camera and one at the far edge of the
     * screen wear the same 44-pixel strip. Sizing the bar in world units made
     * it balloon on a close-up (38 px tall on the V84 capture) and shrink to
     * a hair on a wide shot - the "too thick" report is exactly that, because
     * the bar grew with the unit and the unit was being framed close.
     */
    private static final float HP_BAR_W_PX = 46f;
    private static final float HP_BAR_H_PX = 8f;

    private volatile String[] previewTypes;

    /**
     * Types waiting to be stood on the map, drained on the GL thread at the top
     * of a frame. Building happens on the UI thread and the instance arrays are
     * only ever touched while drawing, so a queue keeps the two apart.
     */
    private final java.util.ArrayDeque<String> pendingSpawns = new java.util.ArrayDeque<>();
    /** Ring counter so successive deliveries do not land on the same spot. */
    private int spawnCounter;
    private volatile String lastSpawn = "";

    private volatile String[] objectNames = new String[0];
    private volatile float[] objectWorld = new float[0];   // normalized scene xyz
    private volatile float[] objectRaw = new float[0];     // map-space x,y per object
    private volatile float[] objectBase = new float[0];    // terrain Y per object
    private volatile int objectCount;
    private volatile int pickedIndex = -1;

    // Orbit camera state driven by touch input. The camera looks at an explicit
    // target point, which keeps focus/gallery framing exact.
    // Retail's default framing is much closer than a map view: a phone screen
    // is a sixth of a desktop's, so a camera that shows two base widths of
    // ground leaves every building the size of a stamp. 0.40 keeps a tank at
    // roughly the size the PC game puts it at when fully zoomed out.
    private volatile float yaw = -0.6f;
    private volatile float pitch = 0.72f;
    private volatile float distance = 0.28f;
    /** Non-zero overrides the distance the model gallery picks for itself. */
    private volatile float galleryDistance = 0f;
    /** Longest side of the map in cells, so the opening distance can scale. */
    private volatile int mapSpanCells = 512;
    private volatile float targetX;
    private volatile float targetY;
    private volatile float targetZ;
    private final float[] viewMatrix = new float[16];
    private long camLogAt;

    private int program;
    private int posHandle;
    private int colorHandle;
    private int uvHandle;
    private int normalHandle;
    private int uvBHandle;
    private int blendHandle;
    private int mvpHandle;
    private int texHandle;
    private int lutHandle;
    private int waterModeHandle;
    private int timeHandle;
    private int texturedHandle;
    private int lightDirHandle;
    private int ambientHandle;
    private int diffuseHandle;
    private int camPosHandle;
    private int fogColorHandle;
    private int fogNearHandle;
    private int fogFarHandle;
    private int fogOnHandle;
    private int blendLutHandle;
    private int gridHandle;
    private int atlasHandle;
    /**
     * Per-cell blend LUT texture: one RGBA texel per map cell, R = 6-bit
     * BlendDirection, G = 8-bit weight, B/A = 16-bit secondary cell index.
     * Created in {@link #buildMesh} from the data set by
     * {@link #setTerrainBlends}; 0 means the map has no blend table (the
     * shader still binds unit 2, sampling black which decodes to no blend).
     */
    private int blendLutId;
    private int textureId;
    private FloatBuffer mesh;
    /**
     * The terrain as a buffer object, and the array it was made from.
     *
     * <p>{@link #mesh} is 22 MB on the largest map and was handed to the driver
     * as client memory, so every frame it had to be copied into the GPU before
     * the draw could start. Uploaded once, the frame only binds it. Rebuilt
     * meshes (a new map) are detected by array identity, not by a flag.
     */
    private int terrainVbo;
    private FloatBuffer terrainVboSrc;
    private boolean useVbo = true;
    private boolean skipTerrain;
    private boolean skipProps;
    private boolean skipLogic;
    private String terrainVboReport = "";
    /**
     * The ground is cut into square chunks while it is built, each one recorded
     * as a vertex range plus a bounding sphere, so the draw can skip the pieces
     * the camera cannot see. Same vertices, same picture: the only change is
     * that a default camera stops submitting four fifths of a map it is not
     * looking at.
     */
    private int[] terrainChunkFirst = new int[0];
    private int[] terrainChunkCount = new int[0];
    private float[] terrainChunkSphere = new float[0];   // cx, cy, cz, radius
    private final float[] terrainPlanes = new float[24];
    private boolean terrainCull = true;
    private boolean cliffShade = true;
    /** Split steep 2-cell quads into cells; off is the pre-V106 mesh. */
    private boolean cliffSubdivide = true;
    private String[] terrainTextureNames;
    /** Atlas base of the map's steep-cell texture, or -1 when it has none. */
    private int cliffTileBase = -1;
    private String cliffTileName;
    private int cliffQuads;
    /** Slope histogram of the current mesh, by quad. */
    private int statFlat, statGentle, statSteep, statWall;
    /** Cliff quads that were split into their four cells while building. */
    private int splitQuads;
    /** Quads actually emitted, including the four children of a split cliff. */
    private int builtQuads;
    private int terrainChunksDrawn;
    private int terrainVertsDrawn;
    private FloatBuffer boxes;
    private ShortBuffer boxIndices;
    private FloatBuffer waterQuad;
    /** Vertex count of {@link #waterQuad}; a standing area need not be a quad. */
    private int waterVertexCount;
    /** LUTDepthTint.tga from Terrain.big; uploaded as the water colour ramp. */
    private volatile byte[] waterLutPixels;
    private volatile int waterLutWidth;
    private volatile int waterLutHeight;
    private int waterLutId;
    /**
     * Standing water polygons from the map, one {@code Object[]} per area:
     * height, point count, then x/z pairs in map world units, then the type
     * name. See {@link com.qzrsa.ra3port.NativeBridge#nativeWaterAreas}.
     */
    private Object[][] waterAreas;
    private FloatBuffer selection;

    // Health bars over the selected units. Rebuilt only when the selection or
    // the camera yaw changes, since the quads are billboarded by hand.
    private FloatBuffer hpBars;
    private int boxIndexCount;
    private int[] rowCount;
    private int viewportWidth = 1;
    private int viewportHeight = 1;
    /** See {@link #setRenderScale}: 1 is the full surface. */
    private float renderScale = 1f;
    private boolean gpuFinish;
    private volatile float[] lastMvp;
    /** Two-float scratch for {@link #projectUnitFootprint}; touch thread only. */
    private final float[] viewScratch = new float[2];
    private volatile String status = "waiting for native terrain";

    public void setTerrain(short[] h, byte[] rgba, short[] t, int w, int ht,
                           byte[] atlasPixels, int aw, int ah, float[] uv, String[] objectList) {
        this.heights = h;
        this.colors = rgba;
        this.tiles = t;
        this.gridWidth = w;
        this.gridHeight = ht;
        this.atlas = atlasPixels;
        this.atlasWidth = aw;
        this.atlasHeight = ah;
        this.tileUv = uv;
        this.objects = objectList;
        // A new heightmap means the water probe and the base anchors are about
        // a map that no longer exists, and a new map brings a new model pack:
        // the miner resolved for the last one may not be in this file.
        this.aiWaterOk = -1;
        java.util.Arrays.fill(aiAnchored, false);
        java.util.Arrays.fill(aiMinerProbed, false);
        java.util.Arrays.fill(aiMinerType, null);
        java.util.Arrays.fill(aiMined, 0f);
        // Damage memory, the alarm point and the outpost all describe
        // buildings on the heightmap that just went away.
        this.aiHpSeen = null;
        java.util.Arrays.fill(aiAlarmSet, false);
        resetOutposts();
        java.util.Arrays.fill(aiOrderX, Float.NaN);
        java.util.Arrays.fill(aiOrderZ, Float.NaN);
        this.meshPending = true;
    }

    /**
     * Hands over the map's terrain texture names, in atlas order.
     *
     * <p>Tile values are {@code textureIndex * 64 + subCell}, so names are the
     * only stable way to find "the gravel texture" on a map that numbers its
     * textures differently. Called before the mesh is built, because the answer
     * decides what a steep cell draws.
     */
    public void setTerrainTextureNames(String[] names) {
        terrainTextureNames = names;
        meshPending = true;
    }

    /** Blend cells: second tile, base weight and 6-bit direction per cell. */
    public void setTerrainBlends(short[] secondary, byte[] weights, byte[] dirs) {
        this.blendTiles = secondary;
        this.blendWeights = weights;
        this.blendDirs = dirs;
        meshPending = true;
    }

    /**
     * Trigger area polygons, packed as [count, then per area: pointCount,
     * flag, unk, x,y pairs in SAGE world units (10 per heightmap cell)].
     * Drawn as outlines on the terrain once the mesh is rebuilt.
     */
    public void setTriggerAreas(float[] packed) {
        this.areaPacked = packed;
        meshPending = true;
    }

    /** True when the current map carries at least one trigger-area polygon. */
    public boolean hasTriggerAreas() {
        final float[] packed = areaPacked;
        return packed != null && packed.length >= 5 && (int) packed[0] > 0;
    }

    /**
     * Shows or hides the trigger-area overlay. Nothing is rebuilt - the vertex
     * buffer stays resident and only the draw call is skipped.
     */
    public void setAreaOverlayVisible(boolean show) {
        this.showAreaOverlay = show;
    }

    /**
     * Hands over the map's spawn points.
     *
     * <p>These are `*Waypoints/Waypoint` objects named {@code Player_N_Start}.
     * The obvious-looking source, {@code MPPositionList}, turned out to be six
     * lobby slots carrying the same eleven bytes on every map in the game - no
     * coordinates at all - so this is the only place a spawn is really written
     * down. Coordinates arrive in world units, the same space the object list
     * uses, and are converted here once so nothing downstream has to know.
     */
    public void setStartPositions(String[] list) {
        java.util.Arrays.fill(startName, null);
        java.util.Arrays.fill(aiStartSeat, 0);
        if (list == null || gridWidth <= 0 || gridHeight <= 0) return;
        final int w = gridWidth, ht = gridHeight;
        final StringBuilder found = new StringBuilder();
        for (String record : list) {
            if (record == null) continue;
            final String[] parts = record.split("\\|");
            if (parts.length < 3) continue;
            final int seat = seatNumber(parts[0].trim());
            if (seat < 0) continue;
            float ox, oy;
            try {
                ox = Float.parseFloat(parts[1]);
                oy = Float.parseFloat(parts[2]);
            } catch (NumberFormatException ignored) {
                continue;
            }
            // ObjectsList coordinates are per cell, cell centre included: the
            // same conversion measurePlacements uses for every prop on the map.
            final float gx = ox / WORLD_SCALE;
            final float gy = oy / WORLD_SCALE;
            startName[seat] = parts[0].trim();
            startX[seat] = mapX(gx, w, ht);
            startZ[seat] = mapZ(gy, w, ht);
            if (found.length() > 0) found.append(", ");
            found.append(startName[seat]).append('@')
                 .append(String.format(Locale.US, "%.2f,%.2f", startX[seat], startZ[seat]));
        }
        Log.i("ra3port", "spawn points: " + (found.length() == 0
                ? "none in this map - bases fall back to geometry" : found));
    }

    /** Seat index (0-based) for a {@code Player_N_Start} name, or -1. */
    private static int seatNumber(String name) {
        if (name == null || !name.startsWith("Player_") || !name.endsWith("_Start")) return -1;
        final String digits = name.substring(7, name.length() - 6);
        if (digits.isEmpty() || digits.length() > 1) return -1;
        final char c = digits.charAt(0);
        if (c < '1' || c > '6') return -1;
        return c - '1';
    }

    /**
     * Spawn points for the minimap, {x, z, side} triples; side is -1 for a seat
     * nobody is using, so the room can mark a spawn without claiming it.
     */
    public float[] spawnMarkers() {
        int n = 0;
        final float[] out = new float[startX.length * 3];
        for (int i = 0; i < startName.length; ++i) {
            if (startName[i] == null) continue;
            int side = -1;
            if (i == 0) {
                side = ownTeam();
            } else {
                for (int t = 0; t < 3; ++t) {
                    if (aiStartSeat[t] == i + 1) { side = t; break; }
                }
            }
            out[n * 3] = startX[i];
            out[n * 3 + 1] = startZ[i];
            out[n * 3 + 2] = side;
            ++n;
        }
        return java.util.Arrays.copyOf(out, n * 3);
    }

    /**
     * Ore fields for the minimap, {x, z, fraction} triples: fraction is what
     * is left of the node, 1 at full and 0 once stripped. The positions are
     * the same scene coordinates the trucks drive to, so a fleck on the
     * minimap and a harvester's destination are the same point by
     * construction. A stripped node is left out rather than drawn faded - the
     * map has to be able to say "there is nothing there any more".
     */
    public float[] oreMarkers() {
        if (oreNodes.isEmpty()) return new float[0];
        final float[] out = new float[oreNodes.size() * 3];
        int n = 0;
        for (int i = 0; i < oreNodes.size(); ++i) {
            float frac = 1f;
            if (oreReserve != null && i < oreReserve.length) {
                frac = oreReserve[i] / ORE_NODE_VALUE;
            }
            if (frac <= 0.02f) continue;
            final float[] p = oreNodes.get(i);
            out[n * 3] = p[0];
            out[n * 3 + 1] = p[1];
            out[n * 3 + 2] = Math.min(1f, frac);
            ++n;
        }
        return java.util.Arrays.copyOf(out, n * 3);
    }

    /** The side the player is on; -1 until a unit has been asked about. */
    private int ownTeam() {
        if (unitTeam == null || unitDead == null) return -1;
        for (int i = 0; i < instanceCount && i < unitTeam.length; ++i) {
            if (!unitDead[i] && unitHp[i] > 0f) return unitTeam[i];
        }
        return -1;
    }

    /** Hands over the decoded model pack (one entry per resolved object type). */
    public void setModelPack(String packPath, String[] names, float[][] verts, short[][] tris,
                             int[][] texSize, byte[][] texPixels) {
        this.packPath = packPath;
        packNames = names != null ? names : new String[0];
        packVerts = verts;
        packIndices = tris;
        packTexSize = texSize;
        packTexPixels = texPixels;
        packPending = true;
        // Rebuild so box suppression and instance collection see the pack.
        meshPending = true;
    }

    /**
     * Points the camera at a world position by solving for the pan offsets that
     * the view matrix applies *before* rotating, so the target lands on screen
     * centre regardless of yaw and pitch.
     */
    private void centerOn(float x, float y, float z) {
        targetX = x;
        targetY = y;
        targetZ = z;
    }

    /** Number of object placements that resolved to real geometry. */
    public int getModelInstanceCount() {
        return instanceCount;
    }

    // --- naval pontoons ---------------------------------------------------
    /**
     * Floating docks under the naval yards, one entry per pontoon:
     * {@code x, z, surfaceY, halfDepth, yaw, instance}.
     *
     * <p>Only the naval yard gets one. V85 gave every structure a round pad when
     * it was ordered onto a water cell, which is not what retail does: retail
     * refuses the order. The pad was also a 26-gon nearly twice the building's
     * width, so a barracks on a canal read as something parked on a manhole
     * cover. What is left is the one case that is real - a naval yard floats,
     * and what it stands on is a rectangle of pontoon the shape of its own
     * hull, with the piles that hold it against the bank.
     */
    private final java.util.ArrayList<float[]> decks = new java.util.ArrayList<>();
    private FloatBuffer deckBuffer;
    private int deckVertexCount;
    private volatile boolean decksDirty = true;
    /** How far the pontoon rim shows above the water, and its skirt below. */
    private static final float DECK_SKIRT = 0.008f;

    // --- player structure placement ---------------------------------------
    /**
     * The structure the player has paid for and not yet put down, or null.
     *
     * <p>Retail does not choose the cell: the player does, with a green or red
     * ghost under the cursor. Before V86 a finished structure simply appeared
     * beside the camera - the single most "the game is playing itself" thing in
     * the build loop.
     */
    private volatile String placeType;
    private volatile int placeTeam = -1;
    private volatile float placeX, placeZ;
    private volatile boolean placeValid;
    private volatile String placeWhy = "";
    private volatile boolean placeShow;
    private FloatBuffer ghostBuffer;
    /** How far from an existing building a new one may go, in map units. */
    private static final float BUILD_REACH = 0.30f;

    /** Queues a close-up on the first placement of {@code type} once the scene exists. */
    public void requestFocus(String type) {
        requestFocus(type, 0);
    }

    /** Queues a close-up on the {@code which}-th placement of {@code type}. */
    public void requestFocus(String type, int which) {
        pendingFocus = type;
        pendingFocusIndex = which;
    }

    /** Frames the scene from this orbit distance once the mesh is ready. */
    public void requestDistance(float metres) {
        pendingDistance = metres;
    }

    /** Sets the orbit elevation for the next frame (radians, 0 = level). */
    public void requestPitch(float radians) {
        pendingPitch = radians;
    }

    /**
     * Overrides the distance the model gallery picks for itself.
     *
     * <p>The gallery frames the grid it laid out, which is a one-model close-up:
     * a row of six factories simply does not fit. A debug run that wants the
     * whole row in frame asks for a specific distance instead.
     */
    public void requestGalleryDistance(float metres) {
        galleryDistance = metres;
    }

    /**
     * Debug aid: stands one instance of each named type on the map at true world
     * scale and frames the resulting grid. Used to verify that decoded geometry,
     * textures and scale are correct in an otherwise empty map.
     */
    public void showModelGallery(String[] types) {
        previewTypes = types;
        meshPending = true;
    }

    /**
     * Centres the camera on the first placement of the given object type and
     * drops it to a close-up distance. Returns false when the type is absent.
     * Used by the viewer's {@code focus} extra to verify a specific building.
     */
    public boolean focusOnType(String type) {
        return focusOnType(type, 0);
    }

    /** As {@link #focusOnType(String)} but skips the first {@code which} matches. */
    public boolean focusOnType(String type, int which) {
        final float[] inst = instanceData;
        final String[] names = packNames;
        if (type == null || inst == null || names == null) return false;
        int seen = 0;
        for (int i = 0; i + 4 < inst.length; i += 5) {
            final int model = (int) inst[i];
            if (model < 0 || model >= names.length) continue;
            if (!type.equalsIgnoreCase(names[model])) continue;
            if (seen++ < which) continue;
            distance = 0.11f;
            pitch = 0.55f;
            centerOn(inst[i + 1], inst[i + 2], inst[i + 3]);
            Log.i("ra3port", String.format(Locale.US,
                    "focus %s at world %.3f,%.3f,%.3f scale %.5f", type,
                    inst[i + 1], inst[i + 2], inst[i + 3], modelScale));
            return true;
        }
        Log.w("ra3port", "focus: no instance of " + type + " among " + instanceCount
                + " instances / " + names.length + " types");
        return false;
    }

    /** Same as {@link #focusOnType} but picks instance {@code index} of that type. */    public String describeInstance(int index) {
        final float[] inst = instanceData;
        final String[] names = packNames;
        if (inst == null || names == null || index < 0) return "";
        int seen = 0;
        for (int i = 0; i + 4 < inst.length; i += 5) {
            final int model = (int) inst[i];
            final String name = model >= 0 && model < names.length ? names[model] : "?";
            if (seen++ == index) {
                return String.format(Locale.US, "%s @ %.1f,%.1f,%.1f yaw %.2f",
                        name, inst[i + 1], inst[i + 2], inst[i + 3], inst[i + 4]);
            }
        }
        return "";
    }

    /**
     * Lowest heightmap elevation an object was placed at, or -1 when nothing was
     * placed. Kept for logging; the water plane is bounded by the placement
     * distribution instead (see {@link #placementElevations}).
     */
    private volatile int lowestPlacement = -1;

    /**
     * Every placement's heightmap elevation, so the water plane can be checked
     * against the map rather than against one unlucky rock.
     *
     * <p>A single object in the canal bed used to drag the whole water surface
     * down to the bed: Leningrad's canal sits at 6400 but one prop on the river
     * floor pushed the clamp to 1010, which drained the canal and left the
     * buildings along it standing in a dry trench - the "why is this building
     * underwater" report is the other side of that same bug.
     */
    private int[] placementElevations = new int[0];
    private int placementElevationCount;

    /**
     * Whether unresolved objects get a coloured stand-in box. Off by default:
     * a map carries well over a thousand scenery objects and a hundred grey
     * pillars hide the base they are supposed to hint at. `--ez boxes true`
     * brings them back for a map with no model pack at all.
     */
    private volatile boolean placeholderBoxes;

    public void setPlaceholderBoxes(boolean on) {
        placeholderBoxes = on;
    }

    /** Debug override for the water plane, null keeps whatever the map declares. */
    private volatile Boolean waterOverride;

    public void setWaterOverride(boolean on) {
        waterOverride = on;
    }

    /** Apply native map environment: ambient rgb, diffuse rgb, sun xyz, water flag/height, fog. */
    public void setEnvironment(float[] env) {
        if (env == null || env.length < 11) return;
        // Some shipping maps declare ambient 0,0,0: they lean on baked lighting
        // and point lights we do not emulate yet, so every surface came out pure
        // black (camp_s01_leningradcanals did exactly that). Hold a floor per
        // channel so terrain and models stay readable while the sun direction
        // still decides the shading.
        final float ambientFloor = 0.40f;
        this.ambient = new float[]{Math.max(env[0], ambientFloor),
                Math.max(env[1], ambientFloor), Math.max(env[2], ambientFloor)};
        this.diffuse = new float[]{env[3], env[4], env[5]};
        float len = (float) Math.sqrt(env[6] * env[6] + env[7] * env[7] + env[8] * env[8]);
        if (len < 1e-4f) len = 1f;
        this.lightDir = new float[]{env[6] / len, env[7] / len, env[8] / len};
        // Models get their own ambient/sun split, and it is *scaled* rather than
        // copied: a map may declare ambient 0.54 with a sun of 1.27, and adding
        // those the way the terrain does put every upward face at 1.8 - a white
        // roof clipped to flat paper, a pale building losing all its windows.
        // Hold the peak at 1.02 and keep the map's own warm/cool ratio, so a
        // sunlit wall never blows out while shadowed ones stay readable.
        final float peak = 1.02f;
        final float amb = 0.38f + 0.12f * Math.min(1f, (env[0] + env[1] + env[2]) / 3f);
        float sun = Math.max(env[3], Math.max(env[4], env[5]));
        if (sun < 1e-3f) sun = 1f;
        final float room = Math.max(0.10f, peak - amb);
        this.modelAmbient = new float[]{amb, amb, amb};
        this.modelDiffuse = new float[]{env[3] / sun * room, env[4] / sun * room,
                env[5] / sun * room};
        this.waterEnabled = waterOverride != null ? waterOverride : env[9] > 0.5f;
        this.waterHeight = env[10];
        // A map that describes its water with standing areas must not also get
        // the global plane. Cannes declares the plane at height 200 while its
        // heightmap tops out at 198.4, so drawing it put the entire island
        // underwater and the ground read as one flat plate. The map's own
        // FXOceanRA3 area plus four wave areas are the real water; until those
        // are meshed, the honest thing is to leave the plane off.
        if (env.length >= 14 && env[13] > 0.5f && waterOverride == null) {
            this.waterEnabled = false;
            Log.i("ra3port", "water: global plane off, map uses standing areas");
        }
        if (env.length >= 13) {
            this.fogEnabled = env[11] > 0.5f && env[12] > 0f;
            this.fogFar = env[12];
        }
    }

    /** LUTDepthTint.tga decoded from Terrain.big, used as the water colour ramp. */
    public void setWaterLut(byte[] pixels, int width, int height) {
        if (pixels == null || width <= 0 || height <= 0) return;
        this.waterLutPixels = pixels;
        this.waterLutWidth = width;
        this.waterLutHeight = height;
        Log.i("ra3port", "water: LUTDepthTint " + width + "x" + height);
    }

    /**
     * Hands over the map's standing water polygons before the mesh is built.
     *
     * <p>Not part of {@link #setEnvironment} because the renderer needs the
     * geometry, not just a flag: cannes' sea is a 16-point polygon, and the
     * whole reason the global plane had to be suppressed is that the polygon
     * covers a fraction of the map while the plane covered all of it.
     */
    public void setWaterAreas(Object[][] areas) {
        this.waterAreas = areas;
        if (areas != null && areas.length > 0) {
            // Belt and braces: setEnvironment may have run before the areas were
            // known, and the global plane must be off before the mesh build
            // chooses which water to draw.
            if (waterOverride == null) this.waterEnabled = false;
            Log.i("ra3port", "water: " + areas.length + " standing area(s) from map");
        }
    }

    public String getStatus() {
        return status;
    }

    /** Human readable description of the last picked object, empty when nothing is selected. */
    public String getPickedInfo() {
        final int index = pickedIndex;
        final String[] names = objectNames;
        final float[] world = objectWorld;
        if (index < 0 || names == null || index >= names.length || world == null) return "";
        final float[] raw = objectRaw;
        if (raw == null || index * 2 + 1 >= raw.length) return "";
        return String.format(Locale.US, "%s @ %.0f, %.0f",
                names[index], raw[index * 2], raw[index * 2 + 1]);
    }

    /** Single-finger drag: orbit the camera around the map centre. */
    public void orbit(float dx, float dy) {
        yaw += dx * 0.006f;
        pitch = Math.max(0.15f, Math.min(1.5f, pitch + dy * 0.006f));
    }

    /**
     * Two-finger twist: rotate the camera yaw by a raw radian delta, so the
     * map turns with the fingers instead of with an arbitrary pixel scale.
     */
    public void rotate(float dyaw) {
        yaw += dyaw;
    }

    /** Pinch zoom: factor > 1 moves closer. */
    public void zoom(float factor) {
        // The near end used to stop at 0.6 so a player could not pinch into the
        // ground and get stuck; with the narrower cone and a 0.72 start, 0.30
        // is a proper building close-up (a barracks fills the screen) and the
        // double-tap reset is one gesture away.
        distance = Math.max(0.16f, Math.min(4.5f, distance / factor));
    }

    /**
     * Debug only ({@code --ef camdist 0.25}): puts the orbit at that distance.
     *
     * <p>{@link #zoom} clamps at 0.6 because a player who pinches into the
     * ground has no way back out; a capture does not need that protection and
     * a ten-man skirmish at 0.6 is still four pixels wide.
     */
    public void setCamDistance(float d) {
        distance = Math.max(0.05f, Math.min(9f, d));
    }

    /**
     * Pinch zoom about the finger midpoint: the patch of ground under the
     * midpoint stays under it.
     *
     * <p>Zooming about the screen centre - what {@link #zoom} alone does -
     * slides the thing the player is looking at out from under the fingers on
     * every pinch, so a close-up of a building has to be re-aimed afterwards.
     * {@link #groundPoint} derives the eye from the current camera state, so a
     * second call after the distance change gives exactly the drift to undo.
     */
    public void zoomAt(float factor, float screenX, float screenY) {
        final float[] before = groundPoint(screenX, screenY);
        final float was = distance;
        zoom(factor);
        if (before == null || Math.abs(distance - was) < 1e-6f) return;
        final float[] after = groundPoint(screenX, screenY);
        if (after == null) return;
        targetX = Math.max(-0.98f, Math.min(0.98f, targetX + before[0] - after[0]));
        targetZ = Math.max(-0.98f, Math.min(0.98f, targetZ + before[1] - after[1]));
    }

    /** Drag gesture: slide the map under the camera, clamped to the map. */
    public void pan(float dx, float dy) {
        final float speed = distance * 0.0016f;
        final float cy = (float) Math.cos(yaw);
        final float sy = (float) Math.sin(yaw);
        // Right and forward are the camera's ground-plane axes.
        targetX -= (dx * cy + dy * sy) * speed;
        targetZ -= (-dx * sy + dy * cy) * speed;
        // Without this clamp one hard swipe slides the whole map off screen
        // and only a double-tap reset can recover; the scene spans -1..1.
        targetX = Math.max(-0.98f, Math.min(0.98f, targetX));
        targetZ = Math.max(-0.98f, Math.min(0.98f, targetZ));
    }

    /** Rebuilds the view matrix from the orbit state. */
    /**
     * Orbit eye height. Held just above the water surface when the map has
     * water: a close-up on a low-lying object put the eye under the translucent
     * water plane, which tinted the entire frame blue - including the sky.
     */
    private float eyeHeight(float orbitDistance, float sinPitch) {
        float ey = targetY + orbitDistance * sinPitch;
        if (waterEnabled && waterLevel >= 0) {
            final float surface = mapY(waterLevel) + 0.006f;
            if (ey < surface) ey = surface;
        }
        return ey;
    }

    private float[] buildView() {
        if (SystemClock.uptimeMillis() - camLogAt > 4000L) {
            camLogAt = SystemClock.uptimeMillis();
            Log.i("ra3port", String.format(Locale.US, "camera: distance %.3f pitch %.3f target %.3f,%.3f cells %d",
                    distance, pitch, targetX, targetZ, mapSpanCells));
        }
        final float cp = (float) Math.cos(pitch);
        final float sp = (float) Math.sin(pitch);
        final float ex = targetX + distance * cp * (float) Math.sin(yaw);
        final float ey = eyeHeight(distance, sp);
        final float ez = targetZ + distance * cp * (float) Math.cos(yaw);
        Matrix.setLookAtM(viewMatrix, 0, ex, ey, ez, targetX, targetY, targetZ, 0f, 1f, 0f);
        return viewMatrix;
    }

    /**
     * Opening distance for a map whose longest side is {@code cells} cells.
     *
     * <p>A normalised distance means nothing across maps: 0.45 showed a whole
     * tutorial parade ground and filled the screen with one Cannes hotel.
     * Fifty-seven cells is what the retail camera puts on a phone-shaped
     * screen - a base and the ground in front of it, buildings big enough to
     * tell a barracks from a reactor.
     */
    private static float defaultDistanceFor(int cells) {
        final float d = 35f / (Math.max(120, cells) * (float) Math.tan(FOV_Y * 0.5f));
        return Math.max(0.16f, Math.min(0.80f, d));
    }

    public void resetCamera() {
        yaw = -0.6f;
        pitch = 0.72f;
        distance = defaultDistanceFor(mapSpanCells);
        targetX = 0f;
        targetY = 0f;
        targetZ = 0f;
    }

    /** Minimap tap/drag: jump the camera target straight to a world point. */
    public void centerOnWorld(float x, float z) {
        targetX = Math.max(-0.98f, Math.min(0.98f, x));
        targetZ = Math.max(-0.98f, Math.min(0.98f, z));
    }

    /** Camera state for the minimap viewport rectangle. */
    public float camYaw() { return yaw; }

    /** Camera state for the minimap viewport rectangle. */
    public float camDistance() { return distance; }

    /** Camera state for the minimap viewport rectangle. */
    public float camTargetX() { return targetX; }

    /** Camera state for the minimap viewport rectangle. */
    public float camTargetZ() { return targetZ; }

    /**
     * World units per metre for the loaded map - the same factor weapon ranges
     * and model sizes go through. Commander powers store their radius in
     * metres (the retail unit), so the caller converts with this instead of
     * hardcoding a slice of the map.
     */
    public float metersToWorld() { return modelScale; }

    /**
     * Snapshot of every live unit as [x, z, team, selected] quads for the
     * minimap dots. Allocated fresh each call - it runs on the UI thread at a
     * few Hz, against volatile arrays the GL thread mutates, so read-only is
     * safe.
     *
     * <p>Scenery is not a contact. Cannes carries 3553 instances and 3353 of
     * them are trees, rocks and railings with no side; drawing a dot for each
     * turned the whole map into a grey smear that hid the ore and the ground
     * alike. Dropping them did not move the frame rate - the 3D pass is the
     * cost there - but 3500 antialiased circles per invalidate was pure waste
     * on the UI thread. A structure without an owner still earns a blip,
     * because a neutral derrick is something a player can walk up to and a
     * shrub is not.
     */
    public float[] minimapUnits() {
        if (instanceData == null || unitDead == null) return new float[0];
        // The scratch buffer is sized for the whole map, the result for the
        // blips: a 3553-instance map handed the UI thread a 56 KB array every
        // invalidate when four fifths of it was scenery that never got drawn.
        final int need = instanceCount * 4;
        if (minimapScratch == null || minimapScratch.length < need) {
            minimapScratch = new float[Math.max(64, need)];
        }
        final float[] out = minimapScratch;
        int n = 0;
        for (int i = 0; i < instanceCount; ++i) {
            if (i >= unitDead.length || unitDead[i]) continue;
            final int o = i * 5;
            if (o + 3 >= instanceData.length) continue;
            final int team = i < unitTeam.length ? unitTeam[i] : -1;
            if (team < 0 && (unitStructure == null || i >= unitStructure.length
                    || !unitStructure[i])) {
                continue;
            }
            out[n * 4] = instanceData[o + 1];
            out[n * 4 + 1] = instanceData[o + 3];
            out[n * 4 + 2] = team;
            out[n * 4 + 3] = unitSelected != null && i < unitSelected.length
                    && unitSelected[i] ? 1f : 0f;
            ++n;
        }
        return java.util.Arrays.copyOf(out, n * 4);
    }

    /**
     * Classic RTS double-tap: select every instance of the tapped unit's type
     * (the screen-wide variant the PC original maps to a double click).
     */
    public String selectAllSameType(int unit) {
        if (unit < 0 || unit >= instanceCount) return null;
        final String type = unitTypeName(unit);
        if (type == null) return null;
        java.util.Arrays.fill(unitSelected, false);
        selectedCount = 0;
        for (int i = 0; i < instanceCount; ++i) {
            if (!selectable(i)) continue;
            final String t = unitTypeName(i);
            if (!type.equalsIgnoreCase(t)) continue;
            unitSelected[i] = true;
            selectedList[selectedCount++] = i;
        }
        Log.i("ra3port", "select all of type " + type + " -> " + selectedCount);
        return getUnitSelectionInfo() + "（" + GameData.display(type) + " ×" + selectedCount + "）";
    }

    // --- control groups -------------------------------------------------------
    // Ctrl+1..9 and 1..9 in the original: nine banks of instance indices.
    // A bank stores what was assigned, not what is still alive. That is
    // deliberate - a recall has to be able to say "3 of 5 left", and a bank
    // whose units all died has to be able to fall empty instead of quietly
    // selecting nothing. Membership is re-tested on every recall, because a
    // bank outlives the units in it and an index survives a death (the dead
    // are dropped under the terrain, never spliced out of the arrays).
    private static final int GROUP_SLOTS = 9;
    private final int[][] groups = new int[GROUP_SLOTS][];

    /** Live, ours, on the map - the test a bank runs on each member. */
    private boolean groupMemberAlive(int i) {
        if (i < 0 || i >= instanceCount) return false;
        if (unitDead != null && i < unitDead.length && unitDead[i]) return false;
        if (unitHp != null && i < unitHp.length && unitHp[i] <= 0f) return false;
        if (unitTeam == null || i >= unitTeam.length) return false;
        return playerTeam < 0 || unitTeam[i] == playerTeam;
    }

    /** Members of bank {@code slot} still standing; 0 for an empty bank. */
    public int groupCount(int slot) {
        if (slot < 0 || slot >= GROUP_SLOTS || groups[slot] == null) return 0;
        int n = 0;
        for (int i : groups[slot]) if (groupMemberAlive(i)) ++n;
        return n;
    }

    /** Size the bank had when it was assigned, dead included. */
    public int groupSize(int slot) {
        return slot < 0 || slot >= GROUP_SLOTS || groups[slot] == null
                ? 0 : groups[slot].length;
    }

    /** " · 步兵×3、坦克×2" - the first two types, for the status line. */
    private String groupSummary(int[] list) {
        if (list == null || list.length == 0) return "";
        final java.util.LinkedHashMap<String, Integer> counts = new java.util.LinkedHashMap<>();
        for (int i : list) {
            if (i < 0 || i >= instanceCount) continue;
            final String name = unitTypeName(i);
            if (name == null) continue;
            counts.put(name, counts.containsKey(name) ? counts.get(name) + 1 : 1);
        }
        final StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (java.util.Map.Entry<String, Integer> e : counts.entrySet()) {
            if (shown >= 2) { sb.append("…"); break; }
            if (shown > 0) sb.append('、');
            sb.append(GameData.display(e.getKey())).append('×').append(e.getValue());
            ++shown;
        }
        return sb.length() == 0 ? "" : " · " + sb;
    }

    /**
     * Banks the current selection into {@code slot}, overwriting it - the
     * Ctrl+number half of the pair. An empty selection is refused rather than
     * silently clearing a bank the player relies on.
     */
    public String assignGroup(int slot) {
        if (slot < 0 || slot >= GROUP_SLOTS) return null;
        if (selectedCount <= 0 || selectedList == null) {
            return "编队 " + (slot + 1) + "：先选中单位";
        }
        final int[] bank = java.util.Arrays.copyOf(selectedList, selectedCount);
        groups[slot] = bank;
        Log.i("ra3port", String.format(Locale.US, "group %d <- %d units%s",
                slot + 1, bank.length, groupSummary(bank)));
        return "编队 " + (slot + 1) + "：" + bank.length + " 个单位" + groupSummary(bank);
    }

    /**
     * Recalls a bank: selects whoever is still alive, drops the rotation, and
     * puts the camera on the group's centre - the number half of the pair.
     * A member that died since the assignment is reported as a loss.
     */
    public String recallGroup(int slot) {
        if (slot < 0 || slot >= GROUP_SLOTS) return null;
        final int[] bank = groups[slot];
        if (bank == null || bank.length == 0) return "编队 " + (slot + 1) + "：空";
        if (unitSelected == null) return null;
        java.util.Arrays.fill(unitSelected, false);
        selectedCount = 0;
        if (selectedList.length < bank.length) selectedList = new int[bank.length];
        float cx = 0f, cz = 0f;
        int alive = 0;
        for (int i : bank) {
            if (!groupMemberAlive(i)) continue;
            unitSelected[i] = true;
            selectedList[selectedCount++] = i;
            final int o = i * 5;
            cx += instanceData[o + 1];
            cz += instanceData[o + 3];
            ++alive;
        }
        final int lost = bank.length - alive;
        if (alive == 0) {
            groups[slot] = null;
            Log.i("ra3port", "group " + (slot + 1) + " wiped, bank dropped");
            return "编队 " + (slot + 1) + "：已全灭";
        }
        centerOnWorld(cx / alive, cz / alive);
        Log.i("ra3port", String.format(Locale.US, "group %d -> %d/%d units%s",
                slot + 1, alive, bank.length, groupSummary(bank)));
        return "编队 " + (slot + 1) + "：" + alive + " 个单位"
                + (lost > 0 ? "（损失 " + lost + "）" : "") + groupSummary(bank);
    }

    /** Drops every bank - used when the commanded side changes under them. */
    public void clearGroups() {
        java.util.Arrays.fill(groups, null);
    }

    /**
     * Project every object centre through the current MVP and select the one
     * closest to the touch position. Returns true when something was picked.
     */
    public boolean pickAt(float screenX, float screenY) {
        final float[] mvp = lastMvp;
        final float[] world = objectWorld;
        if (mvp == null || world == null || world.length < 3) return false;
        final float halfW = viewportWidth * 0.5f;
        final float halfH = viewportHeight * 0.5f;
        final float limit = Math.max(48f, viewportHeight * 0.06f);
        int best = -1;
        float bestDist = limit;
        for (int i = 0; i + 2 < world.length; i += 3) {
            final float x = world[i], y = world[i + 1], z = world[i + 2];
            final float cw = mvp[3] * x + mvp[7] * y + mvp[11] * z + mvp[15];
            if (cw <= 1e-5f) continue;
            final float cx = mvp[0] * x + mvp[4] * y + mvp[8] * z + mvp[12];
            final float cy = mvp[1] * x + mvp[5] * y + mvp[9] * z + mvp[13];
            final float sx = (cx / cw * 0.5f + 0.5f) * viewportWidth;
            final float sy = (1f - (cy / cw * 0.5f + 0.5f)) * viewportHeight;
            final float dx = sx - screenX;
            final float dy = sy - screenY;
            final float d = (float) Math.sqrt(dx * dx + dy * dy);
            if (d < bestDist) {
                bestDist = d;
                best = i / 3;
            }
        }
        pickedIndex = best;
        buildSelection();
        return best >= 0;
    }

    @Override
    public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        // Buffer objects do not survive a new context: the names the last one
        // handed out mean nothing here, so forget them and let the draw path
        // upload again.
        terrainVbo = 0;
        terrainVboSrc = null;
        GLES20.glClearColor(0.05f, 0.07f, 0.10f, 1.0f);
        GLES20.glEnable(GLES20.GL_DEPTH_TEST);
        int vs = compile(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER);
        int fs = compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER);
        program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, vs);
        GLES20.glAttachShader(program, fs);
        GLES20.glLinkProgram(program);
        int[] linked = {0};
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0);
        if (linked[0] == 0) {
            status = "link error: " + GLES20.glGetProgramInfoLog(program);
            return;
        }
        posHandle = GLES20.glGetAttribLocation(program, "aPos");
        colorHandle = GLES20.glGetAttribLocation(program, "aColor");
        uvHandle = GLES20.glGetAttribLocation(program, "aUV");
        normalHandle = GLES20.glGetAttribLocation(program, "aNormal");
        uvBHandle = GLES20.glGetAttribLocation(program, "aUVB");
        blendHandle = GLES20.glGetAttribLocation(program, "aBlend");
        mvpHandle = GLES20.glGetUniformLocation(program, "uMvp");
        texHandle = GLES20.glGetUniformLocation(program, "uTex");
        lutHandle = GLES20.glGetUniformLocation(program, "uLut");
        waterModeHandle = GLES20.glGetUniformLocation(program, "uWaterMode");
        timeHandle = GLES20.glGetUniformLocation(program, "uTime");
        texturedHandle = GLES20.glGetUniformLocation(program, "uTextured");
        lightDirHandle = GLES20.glGetUniformLocation(program, "uLightDir");
        ambientHandle = GLES20.glGetUniformLocation(program, "uAmbient");
        diffuseHandle = GLES20.glGetUniformLocation(program, "uDiffuse");
        camPosHandle = GLES20.glGetUniformLocation(program, "uCamPos");
        fogColorHandle = GLES20.glGetUniformLocation(program, "uFogColor");
        fogNearHandle = GLES20.glGetUniformLocation(program, "uFogNear");
        fogFarHandle = GLES20.glGetUniformLocation(program, "uFogFar");
        fogOnHandle = GLES20.glGetUniformLocation(program, "uFogOn");
        blendLutHandle = GLES20.glGetUniformLocation(program, "uBlendLut");
        gridHandle = GLES20.glGetUniformLocation(program, "uGrid");
        atlasHandle = GLES20.glGetUniformLocation(program, "uAtlas");
        status = "GL ready";
    }

    private int compile(int type, String source) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, source);
        GLES20.glCompileShader(shader);
        int[] compiled = {0};
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0);
        if (compiled[0] == 0) status = "shader error: " + GLES20.glGetShaderInfoLog(shader);
        return shader;
    }

    private static float mapX(float x, int w, int ht) {
        return (x - w / 2f) / Math.max(w, ht) * 2f;
    }

    private static float mapZ(float y, int w, int ht) {
        return (y - ht / 2f) / Math.max(w, ht) * 2f;
    }

    /**
     * Heightmap unit to render height.
     *
     * One cell spans {@code 2 / max(w, ht)} render units and {@link #CELL_WORLD}
     * world units, and the heightmap is a 1/{@link #HEIGHT_UNIT} fixed point, so
     * the per-unit scale follows the map size rather than the elevation range.
     * Normalizing by the range (the old {@code HEIGHT_SCALE = 0.30} constant)
     * blew the tutorial map's real 4-cell harbour ledge up into a 34-cell cliff.
     */
    private float mapY(float elevation) {
        return elevation * heightScale - 0.25f;
    }

    private void buildMesh() {
        final short[] h = heights;
        final byte[] c = colors;
        final short[] t = tiles;
        final byte[] a = atlas;
        final float[] uv = tileUv;
        final int w = gridWidth;
        final int ht = gridHeight;
        if (h == null || c == null || h.length < w * ht || w < 2 || ht < 2) return;

        int min = 0xffff, max = 0;
        for (short e : h) {
            int v = e & 0xffff;
            if (v < min) min = v;
            if (v > max) max = v;
        }
        final float span = max > min ? (max - min) : 1f;
        groundMin = min;
        groundSpan = span;
        // One cell is 2/max(w, ht) render units and CELL_WORLD world units, and
        // the heightmap is a 1/HEIGHT_UNIT fixed point, so this is the render
        // height of a single heightmap unit on this particular map.
        final float cellRender = 2f / Math.max(1, Math.max(w, ht));
        heightScale = cellRender / (CELL_WORLD * HEIGHT_UNIT) * HEIGHT_EXAGGERATION;
        final float du = atlasWidth > 0 ? TILE_PX / atlasWidth : 0f;
        final float dv = atlasHeight > 0 ? TILE_PX / atlasHeight : 0f;
        // Two map cells per quad keeps the vertex buffer near 5 MB on this device.
        // Two map cells per quad keeps the vertex buffer near 5 MB on this device.
        // emitQuad needs the same number to work out how many sub-cells of
        // texture a quad covers, so it lives on the instance rather than being a
        // local of this method.
        step = 2;
        final int cols = (w - 1) / step;
        final int rows = (ht - 1) / step;
        final int quadCount = cols * rows;
        // Cliff quads get split one level finer (see the build loop), so the
        // buffer is sized for a quarter more quads than the grid produces. A
        // map that would need more than that is capped and says so in the log.
        final int quadBudget = quadCount + quadCount / 4;
        mesh = ByteBuffer.allocateDirect(quadBudget * 6 * FLOATS_PER_VERTEX * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        // Inset by half a texel: sampling exactly on the block border with
        // GL_LINEAR bleeds the neighbouring atlas block into the seam.
        final float halfU = atlasWidth > 0 ? 0.5f / atlasWidth : 0f;
        final float halfV = atlasHeight > 0 ? 0.5f / atlasHeight : 0f;
        // One map cell maps to one sub-cell of texture, so this is the UV step
        // for a single cell. emitQuad multiplies it by the number of cells the
        // quad actually covers (a step=2 quad gets 2x2 sub-cells, a quad split
        // down for a cliff gets 1x1), which is what keeps the texture from
        // being stretched across twice its intended area.
        final float spanU = Math.max(du - 2f * halfU, 1e-4f);
        final float spanV = Math.max(dv - 2f * halfV, 1e-4f);

        // Walk the quads in square blocks and keep each block's vertex range and
        // bounds. Quads inside a block stay in the same order they had before,
        // so the block's slice of the buffer is contiguous and can be drawn on
        // its own with glDrawArrays(first, count).
        final int chunkCols = (cols + TERRAIN_CHUNK_QUADS - 1) / TERRAIN_CHUNK_QUADS;
        final int chunkRows = (rows + TERRAIN_CHUNK_QUADS - 1) / TERRAIN_CHUNK_QUADS;
        final int chunkTotal = chunkCols * chunkRows;
        terrainChunkFirst = new int[chunkTotal];
        terrainChunkCount = new int[chunkTotal];
        terrainChunkSphere = new float[chunkTotal * 4];
        statFlat = statGentle = statSteep = statWall = 0;
        splitQuads = 0;
        builtQuads = 0;
        int subBudget = quadCount / 4;
        // A near-vertical cell carrying the ground tile reads as a lawn stood
        // on edge: the tile is stretched along the slope and its colour is
        // wrong for a wall. Most maps ship a gravel or rock texture, and
        // gravel stretched along a slope still reads as rock, so steep cells
        // borrow it. Which texture that is differs per map, which is why this
        // asks for the names rather than a tile number.
        cliffTileBase = cliffShade ? pickCliffTile(uv) : -1;
        cliffQuads = 0;
        int chunk = 0;
        for (int by = 0; by < rows; by += TERRAIN_CHUNK_QUADS) {
            final int yEnd = Math.min(rows, by + TERRAIN_CHUNK_QUADS);
            for (int bx = 0; bx < cols; bx += TERRAIN_CHUNK_QUADS) {
                final int xEnd = Math.min(cols, bx + TERRAIN_CHUNK_QUADS);
                terrainChunkFirst[chunk] = mesh.position() / FLOATS_PER_VERTEX;
                for (int y = by; y < yEnd; ++y) {
                    final int gy0 = y * step;
                    final int gy1 = Math.min(ht - 1, gy0 + step);
                    for (int x = bx; x < xEnd; ++x) {
                        final int gx0 = x * step;
                        final int gx1 = Math.min(w - 1, gx0 + step);
                        // A near-vertical 2-cell quad is one long smeared
                        // rectangle: the step is two cells wide and the tile is
                        // stretched across both. Split it into the four cells it
                        // spans, and the step halves, the smear halves, and each
                        // cell gets to draw its own tile.
                        if (cliffShade && cliffSubdivide
                                && quadNy(h, w, ht, gx0, gy0, gx1, gy1)
                                < 1f - CLIFF_HARD && subBudget >= 3) {
                            subBudget -= 3;
                            ++splitQuads;
                            for (int sy = 0; sy < 2; ++sy) {
                                final int ay = gy0 + sy;
                                final int ay1 = Math.min(ht - 1, ay + 1);
                                for (int sx = 0; sx < 2; ++sx) {
                                    final int ax = gx0 + sx;
                                    emitQuad(ax, ay, Math.min(w - 1, ax + 1), ay1,
                                            t, uv, h, w, ht, halfU, halfV, spanU, spanV);
                                }
                            }
                        } else {
                            emitQuad(gx0, gy0, gx1, gy1,
                                    t, uv, h, w, ht, halfU, halfV, spanU, spanV);
                        }
                    }
                }
                terrainChunkCount[chunk] = mesh.position() / FLOATS_PER_VERTEX
                        - terrainChunkFirst[chunk];
                // Bounds come from the cells the block covers, not from the
                // quads: a quad's four corners are sampled at its own grid
                // points, so scanning the cell range is what actually encloses
                // the surface.
                final int cx0 = bx * step;
                final int cz0 = by * step;
                final int cx1 = Math.min(w - 1, xEnd * step);
                final int cz1 = Math.min(ht - 1, yEnd * step);
                float lowY = 1e9f, highY = -1e9f;
                for (int gy = cz0; gy <= cz1; ++gy) {
                    final int rowBase = gy * w;
                    for (int gx = cx0; gx <= cx1; ++gx) {
                        final float yy = mapY(h[rowBase + gx] & 0xffff);
                        if (yy < lowY) lowY = yy;
                        if (yy > highY) highY = yy;
                    }
                }
                final float x0 = mapX(cx0, w, ht);
                final float x1 = mapX(cx1, w, ht);
                final float z0 = mapZ(cz0, w, ht);
                final float z1 = mapZ(cz1, w, ht);
                final int o = chunk * 4;
                terrainChunkSphere[o] = (x0 + x1) * 0.5f;
                terrainChunkSphere[o + 1] = (lowY + highY) * 0.5f;
                terrainChunkSphere[o + 2] = (z0 + z1) * 0.5f;
                terrainChunkSphere[o + 3] = (float) Math.sqrt(
                        (x1 - x0) * (x1 - x0) * 0.25f + (z1 - z0) * (z1 - z0) * 0.25f
                                + (highY - lowY) * (highY - lowY) * 0.25f);
                ++chunk;
            }
        }
        mesh.position(0);
        rowCount = new int[]{quadCount * 6};

        if (a != null && atlasWidth > 0 && atlasHeight > 0) {
            int[] ids = new int[1];
            GLES20.glGenTextures(1, ids, 0);
            textureId = ids[0];
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S,
                    GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T,
                    GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER,
                    GLES20.GL_LINEAR_MIPMAP_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER,
                    GLES20.GL_LINEAR);
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
                    atlasWidth, atlasHeight, 0, GLES20.GL_RGBA,
                    GLES20.GL_UNSIGNED_BYTE, ByteBuffer.wrap(a));
            // A 32x32 atlas block covers roughly two screen pixels per map cell, so
            // without mipmaps the linear filter aliases into diagonal hatching.
            GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D);
            // Anisotropic filtering kills the grazing-angle blur: the camera
            // looks down the map at a shallow pitch, where plain trilinear
            // collapses to the lowest mip and the ground goes mushy.
            final String exts = GLES20.glGetString(GLES20.GL_EXTENSIONS);
            if (exts != null && exts.contains("texture_filter_anisotropic")) {
                // EXT_texture_filter_anisotropic: 0x84FF is both the pname
                // (GL_TEXTURE_MAX_ANISOTROPY_EXT) and the query target
                // (GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT) per the extension spec.
                final int[] maxAniso = new int[1];
                GLES20.glGetIntegerv(0x84FF, maxAniso, 0);
                final float aniso = Math.min(8f, Math.max(1f, (float) maxAniso[0]));
                GLES20.glTexParameterf(GLES20.GL_TEXTURE_2D, 0x84FF, aniso);
            }
            int err = GLES20.glGetError();
            if (err != GLES20.GL_NO_ERROR) status = "atlas upload error " + err;
        }

        final byte[] lut = waterLutPixels;
        if (lut != null && waterLutWidth > 0 && waterLutHeight > 0) {
            if (waterLutId != 0) GLES20.glDeleteTextures(1, new int[]{waterLutId}, 0);
            final int[] ids = new int[1];
            GLES20.glGenTextures(1, ids, 0);
            waterLutId = ids[0];
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, waterLutId);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S,
                    GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T,
                    GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER,
                    GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER,
                    GLES20.GL_LINEAR);
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
                    waterLutWidth, waterLutHeight, 0, GLES20.GL_RGBA,
                    GLES20.GL_UNSIGNED_BYTE, ByteBuffer.wrap(lut));
        }

        // Per-cell blend LUT: one RGBA texel per map cell, read back per pixel
        // by the fragment shader (R = 6-bit BlendDirection, G = 8-bit weight,
        // B/A = 16-bit secondary cell index). Built on the GL thread here
        // because that is where the texture units live; setTerrainBlends may
        // have run before or after this mesh build, so the data is read
        // straight from the volatile fields. A cell index beyond the UV table
        // is clipped, matching what emitQuad does for its vertex attribute.
        final byte[] dirs = blendDirs;
        final byte[] wts = blendWeights;
        final short[] secs = blendTiles;
        final int uvEntries = uv != null ? uv.length / 2 : 0;
        if (dirs != null && wts != null && secs != null
                && dirs.length >= w * ht && wts.length >= w * ht
                && secs.length >= w * ht && uvEntries > 0) {
            final ByteBuffer px = ByteBuffer
                    .allocateDirect(w * ht * 4).order(ByteOrder.nativeOrder());
            for (int i = 0, n = w * ht; i < n; ++i) {
                final int sec = Math.min(secs[i] & 0xffff, uvEntries - 1);
                px.put((byte) (dirs[i] & 0x3f));
                px.put(wts[i]);
                px.put((byte) (sec & 0xff));
                px.put((byte) ((sec >> 8) & 0xff));
            }
            px.position(0);
            if (blendLutId != 0) GLES20.glDeleteTextures(1, new int[]{blendLutId}, 0);
            final int[] ids = new int[1];
            GLES20.glGenTextures(1, ids, 0);
            blendLutId = ids[0];
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, blendLutId);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S,
                    GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T,
                    GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER,
                    GLES20.GL_NEAREST);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER,
                    GLES20.GL_NEAREST);
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
                    w, ht, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, px);
            final int blendCells = countBlendCells(wts, w * ht);
            Log.i("ra3port", String.format(Locale.US,
                    "blend LUT %dx%d, %d weighted cells (%.1f%% of grid)",
                    w, ht, blendCells, 100f * blendCells / Math.max(1, w * ht)));
        }

        // The water plane has to be decided before the objects are stood on the
        // map: a structure placed on a water cell needs to know the surface to
        // stand on. Measuring the placements first breaks that circle.
        buildTriggerAreas(h, w, ht);
        measurePlacements(h, w, ht);
        buildWater(min, span, w, ht);
        buildObjects(h, w, ht, min, span);
        status = String.format(Locale.US,
                "mesh %dx%d quads %d atlas %dx%d tex %d boxes %d/%d models %d water %s fog %s",
                w, ht, quadCount, atlasWidth, atlasHeight, textureId, objectCount,
                objects == null ? 0 : objects.length, instanceCount,
                waterEnabled ? String.format(Locale.US, "on@h%d", waterLevel) : "off",
                fogEnabled ? String.format(Locale.US, "far%.0f", fogFar) : "off");
        Log.i("ra3port", status);
        logTileStats(t, a, uv, w, ht);
        final float q = Math.max(1, builtQuads);
        Log.i("ra3port", String.format(Locale.US,
                "terrain slope: %d quads (%d grid) - flat %.1f%% gentle %.1f%% steep %.1f%% wall %.1f%%"
                        + " (cliff tint %s)",
                builtQuads, quadCount, 100f * statFlat / q, 100f * statGentle / q,
                100f * statSteep / q, 100f * statWall / q,
                cliffShade && cliffTileBase < 0 ? "on" : "off"));
        Log.i("ra3port", cliffTileBase >= 0
                ? String.format(Locale.US, "cliff texture: %s base=%d on %d quads (%.1f%%)",
                        cliffTileName, cliffTileBase, cliffQuads, 100f * cliffQuads / q)
                : "cliff texture: none on this map");
        Log.i("ra3port", String.format(Locale.US,
                "cliff mesh: %d quads split into 4 (+%d quads, %.1f%% more vertices)",
                splitQuads, splitQuads * 3, 300f * splitQuads / quadCount));
        meshPending = false;
        // `heights` is deliberately kept: placing a built unit needs the ground
        // height under an arbitrary point, and the map's own placements are the
        // only place that used to be available. It costs 2 bytes per cell
        // (743 KB on the largest map) against mesh buffers in the tens of MB.
        colors = null;
        tiles = null;
        atlas = null;
        tileUv = null;
        objects = null;
    }

    /**
     * Extrude every object into a rotated box. Footprint and height come from a
     * type-name keyword table; the colour is a stable per-type hue so identical
     * object types share a colour across the whole map.
     */
    private void buildObjects(short[] h, int w, int ht, int min, float span) {
        final String[] list = objects;
        // A rebuild (model pack arriving late) re-runs this; start the economy
        // landmarks over so they don't double up, and the water pads with them.
        oreNodes.clear();
        refineries.clear();
        decks.clear();
        decksDirty = true;
        if (list == null || list.length == 0) {
            objectNames = new String[0];
            objectWorld = new float[0];
            objectRaw = new float[0];
            objectCount = 0;
            return;
        }
        final float cell = 2f / Math.max(w, ht);
        final FloatBuffer verts = ByteBuffer.allocateDirect(
                list.length * BOX_VERTS * FLOATS_PER_VERTEX * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        final ShortBuffer indices = ByteBuffer.allocateDirect(
                list.length * BOX_INDICES * 2).order(ByteOrder.nativeOrder()).asShortBuffer();
        final String[] names = new String[list.length];
        final float[] world = new float[list.length * 3];
        final float[] bases = new float[list.length];
        final float[] raw = new float[list.length * 2];
        final float[] size = new float[3];
        final float[] rgb = new float[3];
        final float[] instData = new float[list.length * 5];
        // oreInst[node] = static instance index carrying that node's mesh;
        // trimmed to the real node count after the loop.
        final int[] oreInst = new int[list.length];
        java.util.Arrays.fill(oreInst, -1);
        int pendingOreNode = -1;
        int pendingRefinery = -1;
        int instCount = 0;
        int kept = 0;
        for (String record : list) {
            String[] parts = record.split("\\|");
            if (parts.length < 4) continue;
            float ox, oy, oz, angle;
            try {
                ox = Float.parseFloat(parts[1]);
                oy = Float.parseFloat(parts[2]);
                oz = parts.length > 3 ? Float.parseFloat(parts[3]) : 0f;
                angle = parts.length > 4 ? Float.parseFloat(parts[4]) : 0f;
            } catch (NumberFormatException ignored) {
                continue;
            }
            final String type = parts[0];
            if (!isDrawableObject(type)) continue;
            final int gx = Math.max(0, Math.min(w - 1, (int) (ox / WORLD_SCALE)));
            final int gy = Math.max(0, Math.min(ht - 1, (int) (oy / WORLD_SCALE)));
            final float px = mapX(gx + 0.5f, w, ht);
            final float pz = mapZ(gy + 0.5f, w, ht);
            // Economy landmarks come straight from the map object list - a node
            // whose mesh is missing must still be a mine the AI can walk to.
            // A refinery placed by the map carries owner -1: the object record
            // has no side field, and the only side that could have put it there
            // is the player's, which is exactly what -1 means here.
            final String lt = type.toLowerCase(Locale.US);
            if (lt.contains("orenode")) {
                oreNodes.add(new float[]{px, pz});
                pendingOreNode = oreNodes.size() - 1;
                pendingRefinery = -1;
            } else {
                pendingOreNode = -1;
                pendingRefinery = -1;
                if (lt.contains("refinery") && !lt.contains("collapse")
                    && !lt.contains("platform") && !lt.contains("hint")
                    && !lt.contains("egg")) {
                    // The fourth slot is the instance index, filled in below
                    // once geometry is queued: a dump site has to be able to
                    // say whether it is still standing (V81), otherwise a truck
                    // keeps unloading into a ruin and an expansion counts a
                    // wreck as a refinery it can reach.
                    refineries.add(new float[]{px, pz, -1f, -1f});
                    pendingRefinery = refineries.size() - 1;
                }
            }
            final float base = mapY(h[gy * w + gx] & 0xffff) - 0.002f;
            // A naval yard the map placed in a harbour stands on its pontoon.
            // Scenery (reeds, rocks, the odd wreck) is left alone - it is
            // supposed to be in the water - and so is every other structure: a
            // land building in the water is a map error, and paving it over
            // only hides it.
            final boolean onWater = underWater(px, pz)
                    && GameData.isWaterStructure(type);
            final float standY = onWater ? waterSurfaceY() + 0.0016f : base;

            final int model = modelIndexFor(type);
            if (model >= 0) {
                // Real geometry: queue an instance and skip the placeholder box.
                final float modelYaw = Math.abs(angle) > 6.3f
                        ? (float) Math.toRadians(angle) : angle;
                final int elevation = h[gy * w + gx] & 0xffff;
                if (lowestPlacement < 0 || elevation < lowestPlacement) {
                    lowestPlacement = elevation;
                }
                final int io = instCount * 5;
                if (io + 4 < instData.length) {
                    instData[io] = model;
                    instData[io + 1] = px;
                    instData[io + 2] = standY;
                    instData[io + 3] = pz;
                    instData[io + 4] = modelYaw;
                    if (onWater) addDeck(px, pz, standY, 0f, modelYaw, instCount);
                    if (pendingOreNode >= 0
                            && pendingOreNode < oreInst.length) {
                        oreInst[pendingOreNode] = instCount;
                    }
                    // Same for a dump site: remember which instance it is, so
                    // its hit points can be asked about later.
                    if (pendingRefinery >= 0) {
                        refineries.get(pendingRefinery)[3] = instCount;
                    }
                    ++instCount;
                }
                continue;
            }

            // Only stand a placeholder where the type is recognised. Unknown
            // props used to get a generic box, which buried the real base under
            // a field of coloured cylinders.
            if (!placeholderBoxes) continue;
            if (!footprint(type, size)) continue;
            final float hw = size[0] * 0.5f * cell;
            final float hd = size[1] * 0.5f * cell;
            final float hh = Math.max(size[2] * cell * VERTICAL_GAIN, 0.004f);
            objectColor(type, rgb);
            // Some chunks store the yaw in degrees; anything past a full turn is degrees.
            final float yawRad = Math.abs(angle) > 6.3f ? (float) Math.toRadians(angle) : angle;
            final float ca = (float) Math.cos(yawRad);
            final float sa = (float) Math.sin(yawRad);

            for (int corner = 0; corner < BOX_VERTS; ++corner) {
                final float lx = ((corner == 1 || corner == 2 || corner == 5 || corner == 6) ? hw : -hw);
                final float lz = ((corner >= 2 && corner <= 3) || corner >= 6 ? hd : -hd);
                final float ly = corner >= 4 ? hh : 0f;
                final float wx = lx * ca - lz * sa;
                final float wz = lx * sa + lz * ca;
                verts.put(px + wx);
                verts.put(base + ly);
                verts.put(pz + wz);
                verts.put(rgb[0]);
                verts.put(rgb[1]);
                verts.put(rgb[2]);
                verts.put(1f);
                verts.put(0f);
                verts.put(0f);
                // Cheap rounded-box shading: aim the normal from the box centre
                // at the corner so the six sides get visibly different light.
                final float nx = lx * 1.4f;
                final float ny = (ly - hh * 0.5f) * 1.1f;
                final float nz = lz * 1.4f;
                final float inv = (float) (1.0 / Math.sqrt(nx * nx + ny * ny + nz * nz + 1e-9));
                verts.put(nx * inv);
                verts.put(ny * inv);
                verts.put(nz * inv);
            }
            final int ibase = kept * BOX_INDICES;
            int q = ibase;
            for (int face = 0; face < 6; ++face) {
                final int a0 = quadCorner(face, 0);
                final int b0 = quadCorner(face, 1);
                final int c0 = quadCorner(face, 2);
                final int d0 = quadCorner(face, 3);
                final int base0 = kept * BOX_VERTS;
                indices.put(q++, (short) (base0 + a0));
                indices.put(q++, (short) (base0 + b0));
                indices.put(q++, (short) (base0 + c0));
                indices.put(q++, (short) (base0 + a0));
                indices.put(q++, (short) (base0 + c0));
                indices.put(q++, (short) (base0 + d0));
            }
            names[kept] = type;
            bases[kept] = base;
            // Picking projects through the same MVP as the vertices, so store the
            // geometry-space position rather than the raw map coordinates.
            world[kept * 3] = px;
            world[kept * 3 + 1] = base;
            world[kept * 3 + 2] = pz;
            raw[kept * 2] = ox;
            raw[kept * 2 + 1] = oy;
            ++kept;
        }
        verts.position(0);
        indices.position(0);
        boxes = verts;
        boxIndices = indices;
        boxIndexCount = kept * BOX_INDICES;
        objectNames = names;

        // Debug gallery: stand the requested model types on the map at true world
        // scale, so geometry, textures and lighting can be judged in context.
        // Instances appended here sit outside the map's own object list.
        final String[] gallery = previewTypes;
        if (gallery != null && gallery.length > 0 && packNames != null) {
            // Lay the grid out in map cells around the map centre and sample the
            // terrain under each slot, otherwise the models sink into the ground.
            final int centreX = w / 2;
            final int centreY = ht / 2;
            // Centre the grid on the requested columns, otherwise a single model
            // would sit one full slot to the left of the camera target.
            final int cols = Math.min(GALLERY_COLUMNS, gallery.length);
            int placed = 0;
            for (int t = 0; t < gallery.length; ++t) {
                int model = -1;
                for (int k = 0; k < packNames.length; ++k) {
                    if (gallery[t].equalsIgnoreCase(packNames[k])) { model = k; break; }
                }
                if (model < 0) {
                    Log.w("ra3port", "gallery: no model named " + gallery[t]);
                    continue;
                }
                final int col = t % cols;
                final int row = t / cols;
                final int gx = Math.max(0, Math.min(w - 1,
                        centreX + Math.round((col - (cols - 1) * 0.5f) * GALLERY_SPACING_CELLS)));
                final int gy = Math.max(0, Math.min(ht - 1,
                        centreY + row * GALLERY_SPACING_CELLS));
                final int io = instCount * 5;
                if (io + 4 >= instData.length) break;
                instData[io] = model;
                instData[io + 1] = mapX(gx + 0.5f, w, ht);
                instData[io + 2] = mapY(h[gy * w + gx] & 0xffff);
                instData[io + 3] = mapZ(gy + 0.5f, w, ht);
                instData[io + 4] = 0f;
                ++instCount;
                ++placed;
                Log.i("ra3port", String.format(Locale.US,
                        "gallery %s at cell %d,%d world %.3f,%.3f,%.3f",
                        gallery[t], gx, gy, instData[io + 1], instData[io + 2],
                        instData[io + 3]));
            }
            Log.i("ra3port", "gallery placed " + placed + "/" + gallery.length + " types");
            // Frame the grid: centred horizontally, pulled back to see every row.
            final int rows = (gallery.length + cols - 1) / cols;
            final float unitsPerCell = 2f / Math.max(w, ht);
            pitch = 0.72f;
            yaw = -0.6f;
            final int midY = Math.max(0, Math.min(ht - 1,
                    centreY + (int) ((rows - 1) * 0.5f * GALLERY_SPACING_CELLS)));
            centerOn(mapX(centreX + 0.5f, w, ht),
                    mapY(h[midY * w + centreX] & 0xffff),
                    mapZ(midY + 0.5f, w, ht));
            distance = galleryDistance > 0f
                    ? galleryDistance
                    : Math.max(0.12f,
                            (rows + 0.5f) * GALLERY_SPACING_CELLS * unitsPerCell * 0.75f);
        }

        // Default framing aims at the middle of the map at its own elevation.
        // The orbit target used to stay at (0,0,0) - the map corner at sea level
        // - which on a tall map (Leningrad: 0..8960) left the camera buried in
        // the ground, so the first thing on screen was the terrain seen from
        // below as a mirrored copy of itself.
        // Once only: a later mesh rebuild (the model pack arriving after the
        // terrain, or a reload) used to snap the camera back to the default
        // framing and throw away the distance the caller asked for.
        if (!framed && pendingFocus == null && pendingDistance <= 0f && previewTypes == null) {
            framed = true;
            final int cx = w / 2;
            final int cy = ht / 2;
            centerOn(mapX(cx + 0.5f, w, ht), mapY(h[cy * w + cx] & 0xffff),
                    mapZ(cy + 0.5f, w, ht));
            // PC framing shows a portion of the map, not the whole thing;
            // the minimap covers the bird's-eye job. The distance is derived
            // from the map's own size rather than fixed: "0.45" on a 585-cell
            // tutorial level is a county, on a 280-cell skirmish map it is a
            // close-up, and the player sees two different games.
            mapSpanCells = Math.max(w, ht);
            distance = defaultDistanceFor(mapSpanCells);
        }

        instanceData = java.util.Arrays.copyOf(instData, instCount * 5);
        instanceCount = instCount;
        propBatchesDirty = true;
        modelScale = cell / WORLD_SCALE;
        // Every node starts full; a rebuilt map resets the reserves with it.
        oreReserve = new float[oreNodes.size()];
        java.util.Arrays.fill(oreReserve, ORE_NODE_VALUE);
        oreNodeInstance = java.util.Arrays.copyOf(oreInst, oreNodes.size());
        oreSunk = new boolean[oreNodes.size()];
        if (!oreNodes.isEmpty() || !refineries.isEmpty()) {
            Log.i("ra3port", "economy: " + oreNodes.size() + " ore nodes, "
                    + refineries.size() + " refineries");
            // Where the money is: a truck that never banks is either not
            // moving or mining from a node nowhere near the base, and the two
            // look identical on screen.
            for (int i = 0; i < oreNodes.size(); ++i) {
                final float[] p = oreNodes.get(i);
                Log.i("ra3port", String.format(Locale.US,
                        "economy: ore node %d at %.3f,%.3f", i, p[0], p[1]));
            }
        }
        if (DEBUG_INSTANCES) {
            for (int i = 0; i + 4 < instCount * 5 && i < 40 * 5; i += 5) {
                final int m = (int) instData[i];
                Log.i("ra3port", String.format(Locale.US,
                        "instance %d -> %s @ %.1f,%.1f yaw %.2f", i / 5,
                        packNames != null && m >= 0 && m < packNames.length ? packNames[m] : "?",
                        instData[i + 1], instData[i + 2], instData[i + 4]));
            }
        }
        objectWorld = world;
        objectBase = bases;
        objectRaw = raw;
        objectCount = kept;
    }

    private static int quadCorner(int face, int slot) {
        switch (face * 4 + slot) {
            case 0: return 4;  // top    a
            case 1: return 5;  // top    b
            case 2: return 6;  // top    c
            case 3: return 7;  // top    d
            case 4: return 0;  // bottom a
            case 5: return 1;  // bottom b
            case 6: return 2;  // bottom c
            case 7: return 3;  // bottom d
            case 8: return 0;  // -z     a
            case 9: return 1;  // -z     b
            case 10: return 5; // -z     c
            case 11: return 4; // -z     d
            case 12: return 2; // +z     a
            case 13: return 3; // +z     b
            case 14: return 7; // +z     c
            case 15: return 6; // +z     d
            case 16: return 3; // -x     a
            case 17: return 0; // -x     b
            case 18: return 4; // -x     c
            case 19: return 7; // -x     d
            case 20: return 1; // +x     a
            case 21: return 2; // +x     b
            case 22: return 6; // +x     c
            case 23: return 5; // +x     d
            default: return 0;
        }
    }

    /** Index of the packed mesh for an object type, or -1 when there is none. */
    private int modelIndexFor(String type) {
        final String[] names = packNames;
        for (int i = 0; i < names.length; ++i) {
            if (names[i].equals(type)) return i;
        }
        return -1;
    }

    /**
     * Case-insensitive variant used by the build bar: the stats table is keyed
     * in lower case while the model pack keeps the map's own capitalisation.
     */
    private int modelIndexForIgnoreCase(String type) {
        final int exact = modelIndexFor(type);
        if (exact >= 0) return exact;
        final String[] names = packNames;
        for (int i = 0; i < names.length; ++i) {
            if (names[i].equalsIgnoreCase(type)) return i;
        }
        return -1;
    }

    /**
     * The ObjectsList also carries logic-only entities: ambient audio emitters
     * (Amb_*, AmbStream_*), waypoints and script zones. They have no geometry,
     * so drawing them would turn the map into confetti.
     */
    private static boolean isDrawableObject(String type) {
        if (type == null || type.isEmpty()) return false;
        final String n = type.toLowerCase(Locale.US);
        if (n.charAt(0) == '*' || n.startsWith("amb")) return false;
        if (n.contains("waypoint") || n.contains("scriptzone") || n.contains("scriptarea")
                || n.contains("triggerarea") || n.contains("playerstart") || n.contains("marker")
                || n.contains("sound") || n.contains("camera") || n.contains("light")
                || n.contains("fx_") || n.contains("emitter") || n.contains("reveal")) {
            return false;
        }
        // Ground decals (roads, sidewalks, markings, scorch marks) are already
        // baked into the terrain blend tiles, so extruding them would double up.
        return !(n.contains("road") || n.contains("sidewalk") || n.contains("streetsegment")
                || n.contains("parkinglines") || n.contains("whiteline") || n.contains("crosswalk")
                || n.contains("footpath") || n.contains("tiremarks") || n.contains("markings")
                || n.contains("trim") || n.contains("scorch") || n.contains("decal"));
    }

    /**
     * Footprint width, depth and height in map cells derived from the type name.
     * Returns false for types we cannot classify, so they are skipped instead of
     * drawn as a generic box.
     */
    private static boolean footprint(String type, float[] out) {
        final String n = type == null ? "" : type.toLowerCase(Locale.US);
        if (n.contains("conyard") || n.contains("construction")) {
            out[0] = 5.5f; out[1] = 5.5f; out[2] = 4.6f;
        } else if (n.contains("refinery")) {
            out[0] = 4.8f; out[1] = 4.8f; out[2] = 3.8f;
        } else if (n.contains("shipyard") || n.contains("naval")) {
            out[0] = 5.0f; out[1] = 5.0f; out[2] = 2.8f;
        } else if (n.contains("airfield")) {
            out[0] = 5.2f; out[1] = 4.2f; out[2] = 2.4f;
        } else if (n.contains("superweapon") || n.contains("ironcurtain")
                || n.contains("vacuum") || n.contains("proton") || n.contains("nuke")) {
            out[0] = 4.0f; out[1] = 4.0f; out[2] = 5.2f;
        } else if (n.contains("powerplant") || n.contains("reactor") || n.contains("power")) {
            out[0] = 3.6f; out[1] = 3.6f; out[2] = 3.2f;
        } else if (n.contains("crane")) {
            out[0] = 4.2f; out[1] = 4.2f; out[2] = 5.4f;
        } else if (n.contains("techstructure") || n.contains("techbuilding")) {
            out[0] = 4.0f; out[1] = 4.0f; out[2] = 3.4f;
        } else if (n.contains("barracks") || n.contains("factory") || n.contains("warfactory")) {
            out[0] = 3.6f; out[1] = 3.6f; out[2] = 2.2f;
        } else if (n.contains("tower") || n.contains("turret") || n.contains("sam")
                || n.contains("gun") || n.contains("defense")) {
            out[0] = 1.6f; out[1] = 1.6f; out[2] = 3.0f;
        } else if (n.contains("wall")) {
            out[0] = 1.0f; out[1] = 1.0f; out[2] = 1.6f;
        } else if (n.contains("infantry") || n.contains("soldier") || n.contains("engineer")
                || n.contains("commando")) {
            out[0] = 0.7f; out[1] = 0.7f; out[2] = 0.9f;
        } else if (n.contains("tank") || n.contains("vehicle") || n.contains("apc")
                || n.contains("ifv") || n.contains("artillery")) {
            out[0] = 1.2f; out[1] = 1.2f; out[2] = 0.7f;
        } else if (n.startsWith("amb_")) {
            out[0] = 1.6f; out[1] = 1.6f; out[2] = 0.8f;
        } else {
            return false;
        }
        return true;
    }

    /**
     * Faction colour for real structures and units, natural scenery tones for
     * props. A per-type shade keeps identical object types identical while
     * different types stay distinguishable.
     */
    private static void objectColor(String type, float[] out) {
        final String n = type == null ? "" : type.toLowerCase(Locale.US);
        float r, g, b;
        // These boxes stand in for objects whose mesh is not in the pack, and
        // there are hundreds of them across a skirmish map. Saturated faction
        // colours turned the whole scene into a field of red and blue pillars,
        // which reads as "the renderer has the colours wrong"; desaturated
        // faction tints keep the sides readable without shouting.
        if (n.startsWith("allied")) {
            r = 0.50f; g = 0.54f; b = 0.60f;
        } else if (n.startsWith("soviet")) {
            r = 0.56f; g = 0.47f; b = 0.43f;
        } else if (n.startsWith("japan")) {
            r = 0.58f; g = 0.56f; b = 0.50f;
        } else if (n.startsWith("tutorial")) {
            r = 0.52f; g = 0.49f; b = 0.36f;
        } else {
            // Scenery props cycle through moss green, dry grass and stone grey.
            final int k = Math.abs(type == null ? 0 : type.hashCode()) % 3;
            if (k == 0) {
                r = 0.34f; g = 0.40f; b = 0.28f;
            } else if (k == 1) {
                r = 0.44f; g = 0.41f; b = 0.30f;
            } else {
                r = 0.44f; g = 0.44f; b = 0.42f;
            }
        }
        final int h = type == null ? 0 : type.hashCode();
        final float shade = 0.86f + 0.28f * ((h & 0xff) / 255f);
        out[0] = Math.min(1f, r * shade);
        out[1] = Math.min(1f, g * shade);
        out[2] = Math.min(1f, b * shade);
    }

    /**
     * Collects the heightmap elevation of every placement, so the water plane
     * can be checked against the whole map instead of its lowest object.
     */
    private void measurePlacements(short[] h, int w, int ht) {
        final String[] list = objects;
        placementElevationCount = 0;
        if (list == null || list.length == 0 || h == null) {
            placementElevations = new int[0];
            return;
        }
        if (placementElevations.length < list.length) {
            placementElevations = new int[list.length];
        }
        for (String record : list) {
            final String[] parts = record.split("\\|");
            if (parts.length < 4) continue;
            final float ox, oy;
            try {
                ox = Float.parseFloat(parts[1]);
                oy = Float.parseFloat(parts[2]);
            } catch (NumberFormatException ignored) {
                continue;
            }
            final int gx = Math.max(0, Math.min(w - 1, (int) (ox / WORLD_SCALE)));
            final int gy = Math.max(0, Math.min(ht - 1, (int) (oy / WORLD_SCALE)));
            placementElevations[placementElevationCount++] = h[gy * w + gx] & 0xffff;
        }
    }

    /** Translucent water plane, only when the map really has water above the sea floor. */
    private void buildWater(int min, float span, int w, int ht) {
        waterQuad = null;
        waterVertexCount = 0;
        // Area-based water comes first and stands on its own: a map that
        // describes its sea as polygons must not fall through to the global
        // plane below, because that plane is exactly what drowned cannes.
        if (waterAreas != null && waterAreas.length > 0) {
            buildWaterAreas(w, ht);
            return;
        }
        if (!waterEnabled || waterHeight <= 0f) return;
        // GlobalWaterSettings stores a world height (200 on the tutorial map)
        // while the heightmap is a 1/32 fixed point, so the two need converting
        // before they can be compared - the old code compared them raw and the
        // plane was always rejected.
        int level = Math.round(waterHeight * HEIGHT_UNIT);
        // Sanity check against the map, not against its lowest object. One prop
        // lying in Leningrad's canal bed used to pull the surface from 6400
        // down to 1010 and drain the canal; the rule now is "if the declared
        // level would drown most of the map's placements, it is a misread".
        if (placementElevationCount > 0) {
            int under = 0;
            for (int i = 0; i < placementElevationCount; ++i) {
                if (placementElevations[i] < level) ++under;
            }
            if (under * 5 > placementElevationCount * 2) {
                final int[] sorted = java.util.Arrays.copyOf(
                        placementElevations, placementElevationCount);
                java.util.Arrays.sort(sorted);
                final int floor = sorted[Math.max(0, placementElevationCount / 20)] - 8;
                if (level > floor) {
                    Log.i("ra3port", "water level " + level + " would drown " + under
                            + "/" + placementElevationCount
                            + " placements; using " + floor);
                    level = floor;
                }
            } else {
                Log.i("ra3port", "water level " + level + " kept: only " + under
                        + "/" + placementElevationCount + " placements below it");
            }
        }
        if (level < min || level > min + span) {
            Log.w("ra3port", "water level " + level + " outside heightmap "
                    + min + ".." + (int) (min + span));
            return;
        }
        waterLevel = level;
        // A hair below the surface so land at the same height occludes it
        // instead of z-fighting with a 0.62 alpha overlay.
        final float y = mapY(level) - 0.001f;
        final float x0 = mapX(0, w, ht), x1 = mapX(w - 1, w, ht);
        final float z0 = mapZ(0, w, ht), z1 = mapZ(ht - 1, w, ht);
        // Same 15-float layout as the ground: uvB and blend are zero because
        // water is drawn untextured, but the stride must match the shader.
        final float[] quad = {
                x0, y, z0, 0.20f, 0.44f, 0.68f, 0.62f, 0.5f, 0f, 0f, 1f, 0f, 0f, 0f, 0f,
                x1, y, z0, 0.20f, 0.44f, 0.68f, 0.62f, 0.5f, 0f, 0f, 1f, 0f, 0f, 0f, 0f,
                x1, y, z1, 0.20f, 0.44f, 0.68f, 0.62f, 0.5f, 0f, 0f, 1f, 0f, 0f, 0f, 0f,
                x0, y, z0, 0.20f, 0.44f, 0.68f, 0.62f, 0.5f, 0f, 0f, 1f, 0f, 0f, 0f, 0f,
                x1, y, z1, 0.20f, 0.44f, 0.68f, 0.62f, 0.5f, 0f, 0f, 1f, 0f, 0f, 0f, 0f,
                x0, y, z1, 0.20f, 0.44f, 0.68f, 0.62f, 0.5f, 0f, 0f, 1f, 0f, 0f, 0f, 0f,
        };
        waterVertexCount = 6;
        waterQuad = ByteBuffer.allocateDirect(quad.length * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        waterQuad.put(quad).position(0);
    }

    /**
     * Triangulates the map's standing water polygons into one buffer.
     *
     * <p>Each area is a simple polygon in map world units, not closed (the last
     * point does not repeat the first). A triangle fan from vertex 0 is enough
     * for the convex-ish shapes RA3 ships for open sea, and it costs one vertex
     * per edge instead of a full ear-clipping pass.
     *
     * <p>The surface height for each area is the u32 stored right after its
     * vertex list - 200 on cannes, the same number GlobalWaterSettings carries.
     * It is used per area rather than globally, which is the whole point: the
     * plane only covers the polygon instead of the entire map.
     */
    private void buildWaterAreas(int w, int ht) {
        final short[] h = heights;
        if (h == null || waterAreas == null) return;
        final int floatCount = FLOATS_PER_VERTEX;
        final int step = 2;
        int total = 0;
        // Two passes so the buffer is exactly sized. A triangle fan over the
        // area polygon gave four depth samples for s01's whole sea; sampling
        // every submerged grid cell instead is what makes LUTDepthTint useful.
        for (Object[] area : waterAreas) {
            if (area == null) continue;
            final int n = ((Number) area[1]).intValue();
            if (n < 3) continue;
            final float surface = ((Number) area[0]).floatValue();
            int minx = w, maxx = 0, miny = ht, maxy = 0;
            for (int i = 0; i < n; ++i) {
                final int gx = (int) (((Number) area[2 + i * 2]).floatValue() / WORLD_SCALE);
                final int gy = (int) (((Number) area[3 + i * 2]).floatValue() / WORLD_SCALE);
                minx = Math.min(minx, gx); maxx = Math.max(maxx, gx);
                miny = Math.min(miny, gy); maxy = Math.max(maxy, gy);
            }
            minx = Math.max(0, minx / step * step);
            miny = Math.max(0, miny / step * step);
            maxx = Math.min(w - 1 - step, maxx / step * step);
            maxy = Math.min(ht - 1 - step, maxy / step * step);
            for (int gy = miny; gy + step <= maxy + step; gy += step) {
                for (int gx = minx; gx + step <= maxx + step; gx += step) {
                    final int cx = Math.min(w - 1, gx + step / 2);
                    final int cy = Math.min(ht - 1, gy + step / 2);
                    if ((h[cy * w + cx] & 0xffff) < surface) total += 6 * floatCount;
                }
            }
        }
        if (total == 0) { waterQuad = null; waterVertexCount = 0; return; }

        final float[] buf = new float[total];
        int at = 0;
        int tris = 0;
        for (Object[] area : waterAreas) {
            if (area == null) continue;
            final int n = ((Number) area[1]).intValue();
            if (n < 3) continue;
            final float surface = ((Number) area[0]).floatValue();
            final float y = mapY(surface) - 0.002f;
            int minx = w, maxx = 0, miny = ht, maxy = 0;
            for (int i = 0; i < n; ++i) {
                final int gx = (int) (((Number) area[2 + i * 2]).floatValue() / WORLD_SCALE);
                final int gy = (int) (((Number) area[3 + i * 2]).floatValue() / WORLD_SCALE);
                minx = Math.min(minx, gx); maxx = Math.max(maxx, gx);
                miny = Math.min(miny, gy); maxy = Math.max(maxy, gy);
            }
            minx = Math.max(0, minx / step * step);
            miny = Math.max(0, miny / step * step);
            maxx = Math.min(w - 1 - step, maxx / step * step);
            maxy = Math.min(ht - 1 - step, maxy / step * step);
            for (int gy = miny; gy + step <= maxy + step; gy += step) {
                for (int gx = minx; gx + step <= maxx + step; gx += step) {
                    final int cx = Math.min(w - 1, gx + step / 2);
                    final int cy = Math.min(ht - 1, gy + step / 2);
                    if ((h[cy * w + cx] & 0xffff) >= surface) continue;
                    final int x1 = Math.min(w - 1, gx + step);
                    final int y1 = Math.min(ht - 1, gy + step);
                    at = putWaterVertex(buf, at, mapX(gx, w, ht), y, mapZ(gy, w, ht),
                            waterDepth(h, w, ht, gx, gy, surface), gx * 0.13f + gy * 0.07f);
                    at = putWaterVertex(buf, at, mapX(x1, w, ht), y, mapZ(gy, w, ht),
                            waterDepth(h, w, ht, x1, gy, surface), x1 * 0.13f + gy * 0.07f);
                    at = putWaterVertex(buf, at, mapX(x1, w, ht), y, mapZ(y1, w, ht),
                            waterDepth(h, w, ht, x1, y1, surface), x1 * 0.13f + y1 * 0.07f);
                    at = putWaterVertex(buf, at, mapX(gx, w, ht), y, mapZ(gy, w, ht),
                            waterDepth(h, w, ht, gx, gy, surface), gx * 0.13f + gy * 0.07f);
                    at = putWaterVertex(buf, at, mapX(x1, w, ht), y, mapZ(y1, w, ht),
                            waterDepth(h, w, ht, x1, y1, surface), x1 * 0.13f + y1 * 0.07f);
                    at = putWaterVertex(buf, at, mapX(gx, w, ht), y, mapZ(y1, w, ht),
                            waterDepth(h, w, ht, gx, y1, surface), gx * 0.13f + y1 * 0.07f);
                    tris += 2;
                }
            }
        }
        if (tris == 0) { waterQuad = null; waterVertexCount = 0; return; }
        waterVertexCount = at / floatCount;
        waterQuad = ByteBuffer.allocateDirect(at * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        waterQuad.put(buf, 0, at).position(0);
        Log.i("ra3port", "water: " + waterAreas.length + " area(s), "
                + tris + " tris, " + waterVertexCount + " verts");
    }

    private float waterDepth(short[] h, int w, int ht, int gx, int gy, float surface) {
        final int cx = Math.max(0, Math.min(w - 1, gx));
        final int cy = Math.max(0, Math.min(ht - 1, gy));
        return Math.max(0f, Math.min(1f, (surface - (h[cy * w + cx] & 0xffff)) / 256f));
    }

    private int putWaterVertex(float[] out, int at, float x, float y, float z,
                               float depthU, float phase) {
        out[at++] = x;
        out[at++] = y;
        out[at++] = z;
        out[at++] = 0.20f;
        out[at++] = 0.44f;
        out[at++] = 0.68f;
        out[at++] = 0.62f;
        out[at++] = depthU;
        out[at++] = phase;
        out[at++] = 0f;
        out[at++] = 1f;
        out[at++] = 0f;
        out[at++] = 0f;  // uvB
        out[at++] = 0f;
        out[at++] = 0f;  // blend
        return at;
    }

    /** Bright outline box drawn around the currently picked object. */
    private void buildSelection() {
        selection = null;
        final int index = pickedIndex;
        final float[] world = objectWorld;
        final String[] names = objectNames;
        if (index < 0 || world == null || names == null || index >= names.length) return;
        if (index * 3 + 2 >= world.length) return;
        final float cell = 2f / Math.max(1, Math.max(gridWidth, gridHeight));
        final float[] size = new float[3];
        footprint(names[index], size);
        // Guarantee a visible marker even for one-cell props such as trees.
        final float markCells = Math.max(Math.max(size[0], size[1]), 2.5f);
        final float hw = markCells * 0.5f * cell * 1.2f;
        final float hd = markCells * 0.5f * cell * 1.2f;
        final float hh = Math.max(Math.max(size[2], 2.5f) * cell * VERTICAL_GAIN, 0.006f) + 0.01f;
        final float[] raw = objectRaw;
        final float mx = raw != null && index * 2 + 1 < raw.length ? raw[index * 2] : 0f;
        final float my = raw != null && index * 2 + 1 < raw.length ? raw[index * 2 + 1] : 0f;
        final int gx = Math.max(0, Math.min(gridWidth - 1, (int) (mx / WORLD_SCALE)));
        final int gy = Math.max(0, Math.min(gridHeight - 1, (int) (my / WORLD_SCALE)));
        final float px = mapX(gx + 0.5f, gridWidth, gridHeight);
        final float pz = mapZ(gy + 0.5f, gridWidth, gridHeight);
        final float[] bases = objectBase;
        final float base = (bases != null && index < bases.length ? bases[index] : -0.25f) - 0.004f;
        final float[] quad = new float[BOX_VERTS * FLOATS_PER_VERTEX];
        for (int corner = 0; corner < BOX_VERTS; ++corner) {
            final float lx = ((corner == 1 || corner == 2 || corner == 5 || corner == 6) ? hw : -hw);
            final float lz = ((corner >= 2 && corner <= 3) || corner >= 6 ? hd : -hd);
            final float ly = corner >= 4 ? hh : 0f;
            int o = corner * FLOATS_PER_VERTEX;
            quad[o++] = px + lx;
            quad[o++] = base + ly;
            quad[o++] = pz + lz;
            quad[o++] = 1f;
            quad[o++] = 0.95f;
            quad[o++] = 0.2f;
            quad[o++] = 1f;
            quad[o++] = 0f;
            quad[o++] = 0f;
            quad[o++] = 0f;
            quad[o++] = 1f;
            quad[o++] = 0f;
        }
        selection = ByteBuffer.allocateDirect(quad.length * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        selection.put(quad).position(0);
    }

    /**
     * Draws a billboarded health bar over every selected unit.
     *
     * <p>Four quads per unit: a black trough the full width, and three rows of
     * fill inside it (highlight, body, shade) that shrink from the right as the
     * unit loses health. The five-row strip is the retail bar's actual shape -
     * see the comment at the fill for the pixel values it was sampled from.
     *
     * <p>The bar is sized in device pixels, not world units: retail holds it at
     * a constant 44 x 6.5 pixel strip whether the unit is two metres or two
     * hundred from the camera. Sizing it in world units is what made it read as
     * "too thick" - on a close-up it grew into a slab wider than the tank.
     *
     * <p>Built per frame like {@link #drawUnitMarkers()}: a patrolling unit
     * moves, and the bar is only ~0.02 world units wide, so it has to follow
     * {@code modelScale} and the live instance position rather than be baked
     * once per selection. The horizontal axis is the camera's right vector.
     */
    /**
     * The placement footprint: a translucent rectangle on the ground, green
     * where the structure may go and red where it may not, with four posts up
     * to the model's own height so a flat square still reads as a volume.
     *
     * <p>Not a ghost of the mesh itself: this program has no alpha for models,
     * and an opaque ghost reads as a building that is already there.
     */
    private void drawPlacementGhost() {
        final String type = placeType;
        if (!placeShow || type == null || modelPass == null || !modelPass.ready()) return;
        final int model = modelIndexForIgnoreCase(type);
        if (model < 0 || modelScale <= 0f) return;
        final float r = Math.max(0.010f, modelPass.radiusOf(model) * modelScale);
        final float hw = r * 1.25f;
        final float hd = r * 1.05f;
        final boolean wet = underWater(placeX, placeZ);
        float ground = wet ? waterSurfaceY() : groundY(placeX, placeZ);
        if (Float.isNaN(ground)) ground = groundY(placeX, placeZ);
        final float y = ground + 0.003f;
        final float tall = Math.max(modelPass.topOf(model) * modelScale, r * 1.4f);
        if (ghostBuffer == null) {
            ghostBuffer = ByteBuffer.allocateDirect(128 * FLOATS_PER_VERTEX * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();
        }
        ghostBuffer.clear();
        final float cr = placeValid ? 0.30f : 1.00f;
        final float cg = placeValid ? 1.00f : 0.26f;
        final float cb = placeValid ? 0.40f : 0.20f;
        final float x0 = placeX - hw, x1 = placeX + hw;
        final float z0 = placeZ - hd, z1 = placeZ + hd;
        // Fill, faint enough to read the ore field through it.
        ghostQuad(x0, y, z0, x1, y, z0, x1, y, z1, x0, y, z1, cr, cg, cb, 0.20f);
        // Border, four strips a tenth of the footprint wide.
        final float t = r * 0.10f;
        ghostQuad(x0, y, z0, x1, y, z0, x1, y, z0 + t, x0, y, z0 + t, cr, cg, cb, 0.85f);
        ghostQuad(x0, y, z1 - t, x1, y, z1 - t, x1, y, z1, x0, y, z1, cr, cg, cb, 0.85f);
        ghostQuad(x0, y, z0, x0 + t, y, z0, x0 + t, y, z1, x0, y, z1, cr, cg, cb, 0.85f);
        ghostQuad(x1 - t, y, z0, x1, y, z0, x1, y, z1, x1 - t, y, z1, cr, cg, cb, 0.85f);
        // Corner posts, billboarded so they show from any camera yaw.
        final float rx = -(float) Math.cos(yaw);
        final float rz = (float) Math.sin(yaw);
        final float post = r * 0.07f;
        final float[] px = {x0, x1, x1, x0};
        final float[] pz = {z0, z0, z1, z1};
        for (int k = 0; k < 4; ++k) {
            ghostPost(px[k], y, y + tall, pz[k], rx, rz, post, cr, cg, cb, 0.55f);
        }
        final int verts = ghostBuffer.position() / FLOATS_PER_VERTEX;
        if (verts == 0) return;
        ghostBuffer.position(0);
        GLES20.glUniform1f(texturedHandle, 0f);
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        GLES20.glDepthMask(false);
        bindVertexLayout(ghostBuffer, 0);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, verts);
        GLES20.glDepthMask(true);
        GLES20.glDisable(GLES20.GL_BLEND);
    }

    private void ghostVert(float x, float y, float z, float r, float g, float b, float a) {
        ghostBuffer.put(x).put(y).put(z);
        ghostBuffer.put(r).put(g).put(b).put(a);
        ghostBuffer.put(0f).put(0f);
        ghostBuffer.put(0f).put(1f).put(0f);
        ghostBuffer.put(0f).put(0f).put(0f);
    }

    private void ghostQuad(float ax, float ay, float az, float bx, float by, float bz,
                           float cx, float cy, float cz, float dx, float dy, float dz,
                           float r, float g, float b, float a) {
        ghostVert(ax, ay, az, r, g, b, a);
        ghostVert(bx, by, bz, r, g, b, a);
        ghostVert(cx, cy, cz, r, g, b, a);
        ghostVert(ax, ay, az, r, g, b, a);
        ghostVert(cx, cy, cz, r, g, b, a);
        ghostVert(dx, dy, dz, r, g, b, a);
    }

    /** One vertical quad standing on a corner of the footprint. */
    private void ghostPost(float cx, float y0, float y1, float cz,
                           float rx, float rz, float half,
                           float r, float g, float b, float a) {
        ghostQuad(cx - rx * half, y0, cz - rz * half,
                cx + rx * half, y0, cz + rz * half,
                cx + rx * half, y1, cz + rz * half,
                cx - rx * half, y1, cz - rz * half, r, g, b, a);
    }

    private void drawHpBars() {
        if (unitHp == null || unitMove == null || modelScale <= 0f) return;
        final int n = Math.min(instanceCount, unitHp.length);
        // Seven quads per unit at most: trough, three fill rows, three chevrons.
        final int maxVerts = Math.min(n, MAX_HP_BARS) * 6 * 7;
        if (maxVerts == 0) return;
        if (hpBars == null || hpBars.capacity() < maxVerts * FLOATS_PER_VERTEX) {
            hpBars = ByteBuffer.allocateDirect(maxVerts * FLOATS_PER_VERTEX * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();
        }
        hpBars.clear();
        final float rx = -(float) Math.cos(yaw);
        final float rz = (float) Math.sin(yaw);
        // Sizing is per unit, from that unit's own distance to the eye. A bar
        // sized off the orbit distance is only correct at the target: the men
        // in front of the camera got a 65-pixel strip while the ones at the
        // back of the same squad got 40. Retail draws the HUD in screen space,
        // so every bar is the same size no matter where it stands.
        final float cp = (float) Math.cos(pitch);
        final float sp = (float) Math.sin(pitch);
        final float ex = targetX + distance * cp * (float) Math.sin(yaw);
        final float ey = eyeHeight(distance, sp);
        final float ez = targetZ + distance * cp * (float) Math.cos(yaw);
        final float kPx = 2f * (float) Math.tan(FOV_Y * 0.5f)
                / Math.max(1, viewportHeight);
        int written = 0;
        int bars = 0;
        for (int i = 0; i < n && bars < MAX_HP_BARS; ++i) {
            if (unitDead[i] || unitHpMax[i] <= 0f || unitHp[i] <= 0f) continue;
            final int rank = unitRank == null || i >= unitRank.length ? 1 : unitRank[i];
            final boolean hurt = unitHp[i] < unitHpMax[i];
            // Selected units always show a bar; anything that has taken a hit
            // shows one too, which is the only feedback a fight has without a
            // projectile model. A promoted unit shows its chevrons even at full
            // health and unselected - otherwise veterancy would be invisible
            // until the squad was shot at.
            if (!unitSelected[i] && !hurt && rank <= 1) continue;
            ++bars;
            final int o = i * 5;
            final float cx = instanceData[o + 1];
            final float cz = instanceData[o + 3];
            final float half = modelPass.radiusOf((int) instanceData[o]) * modelScale;
            // Anchored on the model's own rest-pose height, not on its radius:
            // a tank is taller than it is wide and a barracks is the other way
            // round, so a radius multiple put the tank's bar across its hull
            // and the barracks' bar halfway up its wall.
            final float top = modelPass.topOf((int) instanceData[o]) * modelScale;
            // Distance from the eye to this unit decides how many world units
            // one device pixel covers here.
            final float ddx = cx - ex, ddy = instanceData[o + 2] - ey, ddz = cz - ez;
            final float px = Math.max(0.05f,
                    (float) Math.sqrt(ddx * ddx + ddy * ddy + ddz * ddz)) * kPx;
            final float cy = instanceData[o + 2]
                    + Math.max(top, half * 1.2f) + 8f * px;
            final float hw = HP_BAR_W_PX * 0.5f * px;
            final float hh = HP_BAR_H_PX * 0.5f * px;
            final float frac = Math.max(0f, Math.min(1f, unitHp[i] / unitHpMax[i]));
            // Retail strip (V83). The bar the game actually draws is five
            // pixels tall: a black edge row, a near-white highlight, the body
            // colour, a darker shade of it, and the other black edge. Sampling
            // one off a 1080p screenshot gives black / (205,255,205) /
            // (0,255,0) / (77,180,3) / black, and that is what is reproduced
            // here - a flat red block with a white frame was this port's own
            // invention, not the game's.
            //
            // The colour follows health the way the retail bar does: green
            // while there is more than half left, amber down to a quarter, red
            // under that.
            final float hr, hg, hb;      // highlight row
            final float mr, mg, mb;      // body row
            final float dr, dg, db;      // shade row
            if (frac > 0.5f) {
                hr = 0.804f; hg = 1f;     hb = 0.804f;
                mr = 0f;     mg = 1f;     mb = 0f;
                dr = 0.302f; dg = 0.706f; db = 0.012f;
            } else if (frac > 0.25f) {
                hr = 1f;     hg = 1f;     hb = 0.72f;
                mr = 1f;     mg = 0.80f;  mb = 0f;
                dr = 0.66f;  dg = 0.47f;  db = 0f;
            } else {
                hr = 1f;     hg = 0.78f;  hb = 0.78f;
                mr = 1f;     mg = 0.10f;  mb = 0.08f;
                dr = 0.62f;  dg = 0.03f;  db = 0.03f;
            }
            // The trough is the whole strip and stays full width: what shrinks
            // is the fill inside it, from the right edge leftwards, so the
            // empty part of a bar reads as empty rather than as missing.
            putBarQuad(cx, cy, cz, rx, rz, hw, hh, 0f, 0f, 0f, 0.94f);
            written += 6;
            final float row = hh * 2f / 5f;          // one of the five pixels
            final float fill = hw * frac;
            // Anchored so the bar empties from the right. The offset is
            // measured against +halfW, not -halfW, because (rx,rz) is the
            // camera's *left* vector - the billboard is symmetric, so the
            // sign never mattered until the fill had an end to anchor to.
            final float shift = hw - fill;
            if (fill > 0f) {
                // The three colour rows are each a full row tall and butt
                // together, leaving one black row above and one below: that is
                // the retail strip exactly. They used to be half a row tall
                // with gaps, which read as three hairlines once the bar came
                // down to its real six-pixel height.
                putBarQuad(cx + rx * shift, cy + row, cz + rz * shift,
                        rx, rz, fill, row, hr, hg, hb, 1f);
                putBarQuad(cx + rx * shift, cy, cz + rz * shift,
                        rx, rz, fill, row, mr, mg, mb, 1f);
                putBarQuad(cx + rx * shift, cy - row, cz + rz * shift,
                        rx, rz, fill, row, dr, dg, db, 1f);
                written += 18;
            }
            // Chevrons above the bar, one per rank past the first: one pip is a
            // 老兵, two a 精锐, three a 英雄 - the same count the retail badge
            // uses. Gold on purpose; the health bar underneath is already red.
            if (rank > 1) {
                final int pips = Math.min(rank, 4) - 1;
                final float pw = 2.4f * px;
                // `pw` is a half-width, so the pitch has to clear 2 x pw or the
                // chevrons merge into one gold bar.
                final float gap = pw * 2.6f;
                final float py = cy + hh * 4.2f;
                final float start = -(pips - 1) * gap * 0.5f;
                for (int k = 0; k < pips; ++k) {
                    final float off = start + k * gap;
                    putBarQuad(cx + rx * off, py, cz + rz * off, rx, rz,
                            pw, pw * 0.6f, 1f, 0.80f, 0.22f, 0.98f);
                    written += 6;
                }
            }
        }
        if (written == 0) return;
        hpBars.position(0);
        GLES20.glUniform1f(texturedHandle, 0f);
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        // Depth test off, not just the mask: the trough and the fill rows are
        // coplanar, so with LESS the fill lost every pixel it shared with the
        // trough and the bar rendered as a bare green line with no black
        // surround. Retail draws the bar as an overlay that no hull can hide,
        // and a selected unit's bar is exactly what a player looks at behind a
        // building, so being on top is the behaviour we want anyway.
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
        bindVertexLayout(hpBars, 0);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, written);
        GLES20.glEnable(GLES20.GL_DEPTH_TEST);
        GLES20.glDisable(GLES20.GL_BLEND);
    }

    /** One billboarded quad, centred on (cx, cy, cz), spanning {@code rx}/{@code rz}. */
    private void putBarQuad(float cx, float cy, float cz, float rx, float rz,
                            float hw, float hh, float r, float g, float b, float a) {
        final float[] side = {-hw, hw, hw, -hw, hw, -hw};
        final float[] up = {-hh, -hh, hh, -hh, hh, hh};
        for (int v = 0; v < 6; ++v) {
            hpBars.put(cx + rx * side[v]).put(cy + up[v]).put(cz + rz * side[v]);
            hpBars.put(r).put(g).put(b).put(a);
            hpBars.put(0f).put(0f);
            hpBars.put(0f).put(1f).put(0f);
            hpBars.put(0f).put(0f).put(0f);
        }
    }

    /** 1 on level ground, 0 on a wall, for the quad spanning four grid points. */
    private float quadNy(short[] h, int w, int ht,
                         int gx0, int gy0, int gx1, int gy1) {
        final float y00 = mapY(h[gy0 * w + gx0] & 0xffff);
        final float gdx = (mapY(h[gy0 * w + gx1] & 0xffff) - y00)
                / Math.max(mapX(gx1, w, ht) - mapX(gx0, w, ht), 1e-6f);
        final float gdz = (mapY(h[gy1 * w + gx0] & 0xffff) - y00)
                / Math.max(mapZ(gy1, w, ht) - mapZ(gy0, w, ht), 1e-6f);
        return (float) (1.0 / Math.sqrt(1.0 + gdx * gdx + gdz * gdz));
    }

    /**
     * Emit one ground quad: the cell's tile, the cliff substitution when the
     * quad is a wall, and its six vertices.
     *
     * <p>Height buckets are counted here so the histogram describes the quads
     * actually built, not the grid they came from - on a map with cliffs those
     * are not the same set.
     */
    private void emitQuad(int gx0, int gy0, int gx1, int gy1,
                          short[] t, float[] uv, short[] h, int w, int ht,
                          float halfU, float halfV, float spanU, float spanV) {
        // spanU/spanV are one sub-cell of UV. How many cells this quad covers is
        // not passed in: it is read off the grid coordinates, which is the one
        // place that knows. A quad split down to a single cell then gets a
        // single-cell span without the caller having to recompute it.
        final int cellsX = Math.max(1, gx1 - gx0);
        final int cellsY = Math.max(1, gy1 - gy0);
        emitQuadInner(gx0, gy0, gx1, gy1, t, uv, h, w, ht, halfU, halfV,
                spanU * cellsX, spanV * cellsY);
    }

    private void emitQuadInner(int gx0, int gy0, int gx1, int gy1,
                               short[] t, float[] uv, short[] h, int w, int ht,
                               float halfU, float halfV, float spanU, float spanV) {
        final float qny = quadNy(h, w, ht, gx0, gy0, gx1, gy1);
        ++builtQuads;
        if (qny >= 0.95f) ++statFlat;
        else if (qny >= 1f - CLIFF_SOFT) ++statGentle;
        else if (qny >= 1f - CLIFF_HARD) ++statSteep;
        else ++statWall;
        final int idx = gy0 * w + gx0;
        quadGx0 = gx0;
        quadGy0 = gy0;
        quadCellsX = Math.max(1, gx1 - gx0);
        quadCellsY = Math.max(1, gy1 - gy0);
        // tileValue = position + 64 * textureIndex, verified on all 371475 cells
        // of cannes. The low 6 bits are a positional code, not a cell index: the
        // texture's 256px sheet is laid over an 8x8 cell period (32px per cell)
        // and the code says which cell of that period this is. native builds the
        // UV table with exactly those 64 entries per texture, so the tile value
        // indexes it directly - no modulo, no sub-cell pairing.
        final int uvEntries = uv != null ? uv.length / 2 : 0;
        final int ground = t != null && uvEntries > 0
                ? Math.min((t[idx] & 0xffff), uvEntries - 1) : 0;
        // Keep the position of the original so the cliff face still varies from
        // cell to cell instead of tiling one square across the whole wall.
        final int posMask = 63;
        final int cell = cliffTileBase >= 0 && qny < 1f - CLIFF_HARD
                ? (cliffTileBase & ~posMask) | (ground & posMask) : ground;
        if (cell != ground) ++cliffQuads;
        final float u0 = uv[cell * 2] + halfU;
        final float v0 = uv[cell * 2 + 1] + halfV;
        final float u1 = u0 + spanU;
        final float v1 = v0 + spanV;
        // Second texture for this quad, if the map blends here. The secondary
        // tile value goes through the same UV table, so both samples come from
        // one atlas binding.
        quadBlend = 0f;
        quadUvB[0] = u0;
        quadUvB[1] = v0;
        if (blendWeights != null && blendTiles != null && idx < blendWeights.length
                && idx < blendTiles.length) {
            final int w8 = blendWeights[idx] & 0xff;
            if (w8 > 0) {
                final int sec = blendTiles[idx] & 0xffff;
                final int secCell = Math.min(sec, uvEntries - 1);
                final float bw = w8 / 255f;
                if (secCell != cell) {
                    // Offset by the same half-texel inset as the primary so the
                    // two samples cannot bleed into each other's atlas blocks.
                    quadUvB[0] = uv[secCell * 2] + halfU;
                    quadUvB[1] = uv[secCell * 2 + 1] + halfV;
                    quadBlend = bw;
                }
            }
        }
        emit(mesh, h, w, ht, 0, 1f, gx0, gy0, u0, v0);
        emit(mesh, h, w, ht, 0, 1f, gx1, gy0, u1, v0);
        emit(mesh, h, w, ht, 0, 1f, gx1, gy1, u1, v1);
        emit(mesh, h, w, ht, 0, 1f, gx0, gy0, u0, v0);
        emit(mesh, h, w, ht, 0, 1f, gx1, gy1, u1, v1);
        emit(mesh, h, w, ht, 0, 1f, gx0, gy1, u0, v1);
    }

    /**
     * Append one vertex: position, cliff tint, atlas UV and height-field normal.
     *
     * <p>A quad spans two map cells, so a height drop arrives as a near-vertical
     * face carrying the ground tile of the cell under it, stretched along the
     * slope and lit by whatever the sun happens to do to a wall. Steep cells
     * normally borrow the map's gravel/rock texture (see {@link #pickCliffTile}),
     * but a map without one gets a tint instead: a green that has lost most of
     * its chroma and a third of its value, with blue pulled down harder than
     * red, reads as a dirt bank instead of a lawn standing on edge. The factor
     * is the normal the light already uses, so measuring the slope is free.
     */
    private void emit(FloatBuffer out, short[] h, int w, int ht,
                             int min, float span, int gx, int gy, float u, float v) {
        // Second-texture coordinates and weight for the quad being emitted.
        // Held in fields rather than threaded through six call sites that all
        // pass the same value; quadUvB/quadBlend are set once per quad in
        // emitQuadInner and read by every vertex of it.
        final float uB = quadUvB[0];
        final float vB = quadUvB[1];
        // The weight itself is now resolved per pixel by the fragment shader
        // (blend LUT + BlendDirection mask); the vertex only carries the raw
        // average so quads without any blend skip the whole branch.
        final float blend = quadBlend;
        final int xm = Math.max(0, gx - 1);
        final int xp = Math.min(w - 1, gx + 1);
        final int ym = Math.max(0, gy - 1);
        final int yp = Math.min(ht - 1, gy + 1);
        final float dx = mapX(xp, w, ht) - mapX(xm, w, ht);
        final float dz = mapZ(yp, w, ht) - mapZ(ym, w, ht);
        final float dhx = mapY(h[gy * w + xp] & 0xffff)
                - mapY(h[gy * w + xm] & 0xffff);
        final float dhz = mapY(h[yp * w + gx] & 0xffff)
                - mapY(h[ym * w + gx] & 0xffff);
        final float nx = -dhx / Math.max(dx, 1e-6f);
        final float nz = -dhz / Math.max(dz, 1e-6f);
        final float ny = 1f;
        final float inv = (float) (1.0 / Math.sqrt(nx * nx + ny * ny + nz * nz));
        // 1 on level ground, 0 on a wall. The band starts where a bank is
        // steep enough to stretch its tile into stripes and ends where the face
        // is close to the drop itself.
        // When the map has a rock texture to lend a wall, swapping the tile is
        // the better answer and the tint stays out of the way; the tint is what
        // is left for maps that have none.
        final float cliff = cliffShade && cliffTileBase < 0
                ? smoothstep(CLIFF_SOFT, CLIFF_HARD, 1f - inv) : 0f;
        final float shade = 1f - 0.30f * cliff;
        out.put(mapX(gx, w, ht));
        out.put(mapY(h[gy * w + gx] & 0xffff));
        out.put(mapZ(gy, w, ht));
        out.put(shade);
        out.put(shade * (1f - 0.22f * cliff));
        out.put(shade * (1f - 0.32f * cliff));
        out.put(1f);
        out.put(u);
        out.put(v);
        out.put(nx * inv);
        out.put(ny * inv);
        out.put(nz * inv);
        out.put(uB);
        out.put(vB);
        out.put(blend);
    }

    /**
     * The map's own rock or gravel texture as an atlas base ({@code index * 64}),
     * or -1 when the map has neither.
     */
    private int pickCliffTile(float[] uv) {
        final String[] names = terrainTextureNames;
        if (names == null || names.length == 0 || uv == null || uv.length < 2) return -1;
        final String[] order = {"cliff", "rock", "stone", "gravel", "boulder", "rubble"};
        final int blocks = uv.length / 2;
        // Entries per texture comes from the data, not from a constant: it is
        // blocks / numberOfTextures, which is 64 (the position-code space) for
        // the 8x8 layout native now writes.
        final int perTexture = Math.max(1, blocks / names.length);
        for (String want : order) {
            for (int i = 0; i < names.length; ++i) {
                final String name = names[i];
                if (name == null || !name.toLowerCase(Locale.US).contains(want)) continue;
                final int base = i * perTexture;
                if (base + perTexture > blocks) continue;
                cliffTileName = name;
                return base;
            }
        }
        return -1;
    }

    private static float smoothstep(float edge0, float edge1, float x) {
        final float t = Math.max(0f, Math.min(1f, (x - edge0) / (edge1 - edge0)));
        return t * t * (3f - 2f * t);
    }

    private static int countBlendCells(byte[] wts, int n) {
        int c = 0;
        for (int i = 0; i < n && i < wts.length; ++i) {
            if ((wts[i] & 0xff) > 0) ++c;
        }
        return c;
    }

    /**
     * How many of the atlas blocks a map uses, and how many of those are flat.
     *
     * <p>A block that is one colour carries no detail, so a shelf of it reads as
     * a painted rectangle - the lavender ledge north of `tutorial_advanced` was
     * four textures that had fallen through to the palette and been given a
     * hash colour, and nothing in the frame said so. The count is what says so:
     * a flat block that covers a percent of the map is a texture the atlas
     * filled instead of loaded.
     */
    private void logTileStats(short[] t, byte[] a, float[] uv, int w, int ht) {
        if (t == null || a == null || uv == null || atlasWidth <= 0 || atlasHeight <= 0) return;
        final int blocks = uv.length / 2;
        final int[] cells = new int[blocks];
        for (int i = 0, n = Math.min(t.length, w * ht); i < n; ++i) {
            final int v = t[i] & 0xffff;
            if (v < blocks) ++cells[v];
        }
        final int total = Math.max(1, w * ht);
        int used = 0, flat = 0, flatCells = 0, worst = -1;
        float worstSd = 1e9f;
        for (int b = 0; b < blocks; ++b) {
            if (cells[b] == 0) continue;
            ++used;
            final int x0 = Math.round(uv[b * 2] * atlasWidth);
            final int y0 = Math.round(uv[b * 2 + 1] * atlasHeight);
            long sr = 0, sg = 0, sb = 0, sq = 0;
            int n = 0;
            for (int y = y0; y < Math.min(y0 + 32, atlasHeight); y += 2) {
                for (int x = x0; x < Math.min(x0 + 32, atlasWidth); x += 2) {
                    final int o = (y * atlasWidth + x) * 4;
                    final int r = a[o] & 0xff, g = a[o + 1] & 0xff, bl = a[o + 2] & 0xff;
                    sr += r; sg += g; sb += bl;
                    final int l = (r * 77 + g * 151 + bl * 28) >> 8;
                    sq += l * l;
                    ++n;
                }
            }
            if (n == 0) continue;
            final int ml = (int) (((sr / n) * 77 + (sg / n) * 151 + (sb / n) * 28) >> 8);
            final float sd = (float) Math.sqrt(Math.max(0f, sq / (float) n - (float) ml * ml));
            if (sd >= 5f) continue;
            ++flat;
            flatCells += cells[b];
            if (sd < worstSd && cells[b] * 200 > total) {
                worstSd = sd;
                worst = b;
            }
        }
        String name = "";
        if (worst >= 0 && terrainTextureNames != null) {
            final int tex = worst / 64;
            if (tex < terrainTextureNames.length && terrainTextureNames[tex] != null) {
                name = " (" + terrainTextureNames[tex] + ")";
            }
        }
        Log.i("ra3port", String.format(Locale.US,
                "terrain tiles: %d of %d blocks used, %d flat covering %.1f%% of cells%s",
                used, blocks, flat, 100f * flatCells / total, name));
    }

    private static float[] multiply(float[] a, float[] b) {
        float[] out = new float[16];
        for (int c = 0; c < 4; ++c) {
            for (int r = 0; r < 4; ++r) {
                float sum = 0;
                for (int k = 0; k < 4; ++k) sum += a[k * 4 + r] * b[c * 4 + k];
                out[c * 4 + r] = sum;
            }
        }
        return out;
    }

    private static float[] perspective(float fovy, float aspect, float near, float far) {
        float f = 1f / (float) Math.tan(fovy / 2f);
        float[] m = new float[16];
        m[0] = f / aspect; m[5] = f;
        m[10] = (far + near) / (near - far); m[11] = -1f;
        m[14] = 2f * far * near / (near - far);
        return m;
    }

    private static float[] rotateX(float a) {
        float[] m = new float[16];
        float c = (float) Math.cos(a), s = (float) Math.sin(a);
        m[0] = 1f; m[5] = c; m[6] = s; m[9] = -s; m[10] = c; m[15] = 1f;
        return m;
    }

    private static float[] rotateY(float a) {
        float[] m = new float[16];
        float c = (float) Math.cos(a), s = (float) Math.sin(a);
        m[0] = c; m[2] = -s; m[5] = 1f; m[8] = s; m[10] = c; m[15] = 1f;
        return m;
    }

    private static float[] translate(float x, float y, float z) {
        float[] m = new float[16];
        m[0] = m[5] = m[10] = m[15] = 1f;
        m[12] = x; m[13] = y; m[14] = z;
        return m;
    }

    /** Invert an affine column-major matrix (last row 0,0,0,1). */
    private static float[] invertAffine(float[] m) {
        final float a00 = m[0], a01 = m[4], a02 = m[8];
        final float a10 = m[1], a11 = m[5], a12 = m[9];
        final float a20 = m[2], a21 = m[6], a22 = m[10];
        final float det = a00 * (a11 * a22 - a12 * a21)
                - a01 * (a10 * a22 - a12 * a20)
                + a02 * (a10 * a21 - a11 * a20);
        final float inv = Math.abs(det) < 1e-9f ? 0f : 1f / det;
        float[] o = new float[16];
        o[0] = (a11 * a22 - a12 * a21) * inv;
        o[4] = (a02 * a21 - a01 * a22) * inv;
        o[8] = (a01 * a12 - a02 * a11) * inv;
        o[1] = (a12 * a20 - a10 * a22) * inv;
        o[5] = (a00 * a22 - a02 * a20) * inv;
        o[9] = (a02 * a10 - a00 * a12) * inv;
        o[2] = (a10 * a21 - a11 * a20) * inv;
        o[6] = (a01 * a20 - a00 * a21) * inv;
        o[10] = (a00 * a11 - a01 * a10) * inv;
        final float tx = m[12], ty = m[13], tz = m[14];
        o[12] = -(o[0] * tx + o[4] * ty + o[8] * tz);
        o[13] = -(o[1] * tx + o[5] * ty + o[9] * tz);
        o[14] = -(o[2] * tx + o[6] * ty + o[10] * tz);
        o[15] = 1f;
        return o;
    }

    @Override
    public void onSurfaceChanged(GL10 gl, int width, int height) {
        viewportWidth = Math.max(1, width);
        viewportHeight = Math.max(1, height);
        applyViewport();
    }

    /**
     * Render scale: the scene is rasterised into the bottom-left corner of the
     * surface at {@code width*scale x height*scale}, with the projection aspect
     * left alone. A diagnostic, not a feature - shading a quarter of the pixels
     * tells the fill cost apart from the submission cost, which frame time on
     * its own cannot, because a vsync-locked frame is rounded up to the next
     * refresh and 17 ms and 33 ms both read as 33.3.
     */
    public void setRenderScale(float scale) {
        renderScale = scale <= 0f ? 1f : Math.min(1f, scale);
        applyViewport();
        Log.i("ra3port", String.format(Locale.US, "render scale: %.2f -> %dx%d of %dx%d",
                renderScale, (int) (viewportWidth * renderScale),
                (int) (viewportHeight * renderScale), viewportWidth, viewportHeight));
    }

    /** Diagnostic: wait for the GPU before the frame is timed. */
    public void setGpuFinish(boolean on) {
        gpuFinish = on;
        if (on) Log.i("ra3port", "gpu finish: frame time now includes the GPU");
    }

    private void applyViewport() {
        GLES20.glViewport(0, 0, Math.max(1, (int) (viewportWidth * renderScale)),
                Math.max(1, (int) (viewportHeight * renderScale)));
    }

    // Units. An instance whose model carries a locomotion clip is allowed to
    // travel; everything else stays where the map put it. This is not a game
    // simulation, it exists so the move segments can be judged on the device:
    // each unit walks a small circle around its spawn and ModelPass picks the
    // clip from the movement it observes.
    private boolean[] unitMove;
    private float[] unitHome;          // per instance x,z
    private float[] unitPhase;         // radians, spreads the starts out
    // Ordered waypoints are stored flat: unit i owns entries i*MAX_PATH_POINTS
    // .. (i+1)*MAX_PATH_POINTS-1. A head index avoids shifting the array on
    // every completed leg, so a long queue costs one int per consumed point.
    private float[] unitPathX;
    private float[] unitPathZ;
    private int[] unitPathCount;
    private int[] unitPathHead;
    private boolean[] unitSelected;
    private int[] selectedList = new int[0];
    private int selectedCount;
    private float unitClock;
    private boolean unitsPatrol = true;
    private boolean animationOn = true;
    private boolean patrolOn = true;
    private int modelPackCull = 0;
    private boolean modelPackAlphaTest = false;

    // --- combat ---------------------------------------------------------------
    // Per-instance state, grown alongside `instanceData`. A unit that dies is
    // dropped below the terrain instead of being spliced out of the instance
    // array: the arrays are indexed by instance everywhere (selection list,
    // patrol homes, paths) and compacting them mid-frame would invalidate all
    // of those indices.
    private float[] unitHp;
    private float[] unitHpMax;
    /** Health before any rank bonus, so a promotion scales the max cleanly. */
    private float[] unitHpBase;
    private byte[] unitTeam;           // 0 Allied, 1 Soviet, 2 Japan, -1 neutral
    /**
     * Side the player commands, -1 until it is known. Everything else on the
     * map is a target: tapping it issues an attack instead of selecting it.
     */
    private int playerTeam = -1;
    /** Majority side of the map's instances, -1 when nothing on it is sided. */
    private int mapSide = -1;
    /** True once the side came from setup (launch option or a sidebar long
     * press), which outranks anything the map implies. */
    private boolean sidePinned;
    /**
     * Team group per faction, index 0 allied / 1 soviet / 2 japan. The default
     * puts every faction on its own team, which is a free-for-all and what the
     * engine did before the lobby had a 队伍 column. When two sides share a
     * team the room says they are allies, and they stop firing at each other.
     * Ownership in this port is per faction, so allies are allied everywhere -
     * two players of the same faction cannot be on opposing teams.
     */
    private int[] factionTeam = {0, 1, 2};

    /**
     * Lobby 队伍 column: {@code teamOfFaction[faction]} is the team group.
     * Entries outside 0..2 are ignored, so a malformed intent cannot leave a
     * side with no team at all.
     */
    public void setFactionTeams(int[] teamOfFaction) {
        if (teamOfFaction == null || teamOfFaction.length < 3) return;
        final int[] copy = new int[3];
        for (int i = 0; i < 3; ++i) {
            final int t = teamOfFaction[i];
            copy[i] = t >= 0 && t <= 3 ? t : i;
        }
        factionTeam = copy;
        Log.i("ra3port", String.format(Locale.US,
                "teams: allied=%d soviet=%d japan=%d", copy[0], copy[1], copy[2]));
    }

    /**
     * Whether two sides shoot at each other. Neutral (-1) is nobody's enemy,
     * a side is never its own enemy, and two sides on one team are allies.
     * This is the single place the answer lives: combat, splash, radiation
     * fields and the disarm/disable powers all read it, so the 队伍 column
     * means the same thing everywhere instead of only where someone remembered
     * to check.
     */
    private boolean hostile(int a, int b) {
        if (a < 0 || b < 0) return false;
        if (a == b) return false;
        return factionTeam[a] != factionTeam[b];
    }
    /** Raised by {@link #pinPlayerTeam} so the render thread drops the group. */
    private volatile boolean dropSelection;
    /** Set from the UI thread, fired on the GL thread when the map wins. */
    private volatile SideAdoptListener sideAdoptListener;
    private float[] unitCool;          // seconds until the next shot
    private float[] unitStun;          // seconds of freeze left (skill effect)
    private float[] unitShield;        // seconds of invulnerability left
    private boolean[] unitDead;
    // --- veterancy ------------------------------------------------------------
    // Experience earned per unit and the rank it bought, 1..4. The thresholds
    // and what each rank is worth come from the game's own ExperienceLevel
    // records; the bonus itself from the Unit_Veteran/Elite/Heroic modifiers.
    // See {@link com.qzrsa.ra3port.Veteran}.
    private float[] unitXp;
    private byte[] unitRank;

    // --- commander-power fields ----------------------------------------------
    // A desolator bomb is the only power whose effect outlives the cast: the
    // patch stays on the ground and keeps burning whatever walks through it.
    // Four is plenty - a player can only keep a couple charged at once - and a
    // fixed ring means no allocation inside the combat tick.
    private static final int MAX_ZONES = 4;
    private final float[] zoneX = new float[MAX_ZONES];
    private final float[] zoneZ = new float[MAX_ZONES];
    private final float[] zoneR = new float[MAX_ZONES];
    private final float[] zoneDps = new float[MAX_ZONES];
    private final float[] zoneLeft = new float[MAX_ZONES];
    private final byte[] zoneTeam = new byte[MAX_ZONES];
    private int zoneCount;

    // --- economy ---------------------------------------------------------------
    // Harvesters earn the money the build bar spends. Map-placed OreNode
    // objects are finite mines ($10000 each, the value gamedata gives them);
    // refinery objects are the dump sites. Miner units run a five-state loop:
    // seek ore -> travel -> mine -> travel back -> dump into Economy.
    private static final float ORE_MINE_RATE = 50f;  // $ per second at a node
    private static final float ORE_LOAD_MAX = 500f;  // a full hold
    private static final float ORE_NODE_VALUE = 10000f;
    private static final int HARV_IDLE = 0, HARV_TO_ORE = 1, HARV_MINING = 2,
            HARV_TO_REF = 3;
    private final java.util.List<float[]> oreNodes = new java.util.ArrayList<>();
    private final java.util.List<float[]> refineries = new java.util.ArrayList<>();
    private float[] oreReserve;        // remaining $ per ore node, parallel to oreNodes
    private float[] minimapScratch;    // reused between minimap snapshots
    private int[] oreNodeInstance;     // static instance index of each ore node, -1 = no mesh
    private boolean[] oreSunk;         // a dry node's mesh is sunk below the terrain once
    private byte[] unitHarvState;      // HARV_* per miner instance, -1 = not a miner
    private boolean[] harvNoOre;       // logged once per truck: the map has no ore
    private float[] unitHarvLoad;      // $ in the hold
    private int[] unitHarvNode;        // index into oreNodes while travelling/mining
    private float[] unitHarvHold;      // time accumulator for mining ticks
    private int combatClockTicks;
    private boolean combatOn = true;
    private int kills;
    /** Kills credited to each side, index 0 allied / 1 soviet / 2 japan. */
    private final int[] killsByTeam = new int[3];
    private int shotsLogged;
    /**
     * Instance index each unit was told to attack, or -1 for "pick your own".
     * A tap on an enemy writes this for the whole selection, which is what
     * turns the sandbox from a spectator fight into something you can steer.
     */
    private int[] unitTarget;
    /** Active tracers: x0,y0,z0,x1,y1,z1,secondsLeft per shot. */
    private float[] tracers = new float[0];
    private int tracerCount;
    private FloatBuffer tracerBuf;
    private static final int MAX_TRACERS = 64;
    /** How often target acquisition runs; 5 Hz is plenty for a viewer. */
    /**
     * Combat arbitration runs every 6 ticks (5 Hz at 30 Hz logic).
     *
     * <p>Counted in ticks, not in seconds. A float accumulator would be fine
     * on one device, but {@code clock += dt} with dt = 1/30 does not land on
     * exactly 0.2, so the tick on which a shot is arbitrated can come out one
     * step earlier or later depending on rounding. Two peers then fire on
     * different ticks and the match diverges. An integer counter has no such
     * question: 6 ticks is 6 ticks.
     */
    private static final int COMBAT_STEP_TICKS = Math.max(1, Math.round(0.2f * TICK_HZ));
    /** How long a shot stays on screen; `--ei tracerms` overrides it. */
    private float tracerLife = 0.35f;

    /** Retail sound effects, or null when the sfx folder was never pushed.
     * Every call site null-checks: a missing WAV must never cost a frame. */
    private Sfx sfx;

    void setSfx(Sfx sounds) {
        sfx = sounds;
    }

    /** Speak an EVA line for a faction; no-op when the sfx folder is absent. */
    void playEva(int team, String event) {
        if (sfx != null) sfx.eva(team, event);
    }

    /** Retail action fragment for a weapon, so a machine gun and a tank cannon
     * do not share one report. Keyed off the damage type the warhead already
     * carries; anything unrecognised falls back to "cannon". The sound layer
     * tries the remaining fragments in turn, so a wrong guess costs a fallback
     * rather than silence. */
    private static String actionFor(WeaponData.Weapon w) {
        if (w == null) return "cannon";
        switch (w.damageType) {
            case 0x15: return "mgfire";       // small arms
            case 0x18: return "mgfire";       // sniper
            case 0x14: return "rocketfire";   // rockets
            case 0x21: return "rocketfire";   // fragmentation launchers
            case 0x22: return "beamend";      // spectrum / prism
            case 0x1E: return "beamend";
            case 0x23: return "beamend";      // electric discharges
            case 0x20: return "torpedofire";
            case 0x1F: return "cannon";       // bombs
            default:   return "cannon";
        }
    }

    /** How wide the camera's view is in cells, for distance attenuation. */
    private float viewSpan() {
        final float span = distance * mapSpanCells;
        return span < 1f ? 1f : span;
    }
    /** Lobby game speed; multiplies the frame delta (see {@link #setTimeScale}). */
    private float timeScale = 1f;
    /**
     * Difficulty, as a damage multiplier for every shot that is not the
     * player's. Easy 0.75, normal 1, hard 1.25, brutal 1.5. It only scales
     * damage aimed at the player's side - the map's own armies fighting each
     * other stay at retail numbers.
     */
    private float enemyDamageMul = 1f;
    /** Throttles the tracer diagnostic line to one per second. */
    private long tracerLogAt;

    // ---------------------------------------------------------- match outcome

    /**
     * The room's 胜利条件: 0 = 摧毁基地 (every enemy building), 1 = 全歼
     * (every enemy unit and building), 2 = 斩首 (the enemy construction yard).
     *
     * <p>Retail's own label is in {@code gamestrings.csf}; the option names it
     * offers are not, so the three here are the ones this engine can actually
     * arbitrate and nothing more.
     */
    private int victoryCondition;
    /**
     * "This side once had something", per faction.
     *
     * <p>Without these a side that starts with no buildings - a tutorial, or a
     * skirmish where the player owns only units - would be declared defeated
     * on the first tick. With them, a condition can only fire for a side that
     * has been on the map, so the trigger means "lost what it had" rather than
     * "never had any".
     */
    private final boolean[] hadStructure = new boolean[3];
    private final boolean[] hadUnit = new boolean[3];
    private final boolean[] hadYard = new boolean[3];
    /** Census taken when the map was seeded - the "of N" on the result card. */
    private final int[] startStructs = new int[3];
    private final int[] startUnits = new int[3];
    /** 0 = still running, 1 = the player won, 2 = the player lost. */
    private int matchResult;
    /** Seconds since the map finished loading, the clock the panel reports. */
    private float matchSeconds;
    /** One line telling the player why the match ended. */
    private String matchReason = "";
    /** Throttles the arbiter to twice a second. */
    private float victoryClock;
    /** Buildings are told apart from units once, at load, not per tick. */
    private boolean[] unitStructure;
    private boolean[] unitYard;

    // --- putting a structure up ----------------------------------------------
    // The three sides do not build the same way, and the pack carries a mesh
    // for each style: the Allies' `_BLD` body (parts rise out of the ground
    // through its clip), the Soviets' `_SCAFFOLD` cage, and the Empire's `_EGG`
    // pod that stands in until the structure unpacks. `unitBuildStyle` says
    // which sequence an instance is running, `unitBuildAge` how long it has
    // run, and `unitBuildExtra` which extra mesh to draw while it does.
    private static final byte BUILD_NONE = 0;
    private static final byte BUILD_ALLIED = 1;
    private static final byte BUILD_SOVIET = 2;
    private static final byte BUILD_JAPAN = 3;
    /** Seconds the Soviet scaffold cage stays around the new building. */
    private static final float SOVIET_SCAFFOLD_SECONDS = 3.4f;
    /** Seconds the imperial egg pod stands before it unpacks. */
    private static final float JAPAN_EGG_SECONDS = 1.6f;
    /** Seconds the imperial building takes to grow out of the pod. */
    private static final float JAPAN_UNPACK_SECONDS = 0.8f;
    /** Seconds an Allied body spends rising; only used to clear the flag. */
    private static final float ALLIED_RISE_SECONDS = 2.4f;
    private byte[] unitBuildStyle;
    private float[] unitBuildAge;
    private int[] unitBuildExtra;
    /** Scratch handed to the model pass once per frame. */
    private float[] buildScaleBuf;
    private int[] buildExtraBuf;
    /** How much of the body / of the extra mesh is standing, 0..1, -1 = all. */
    private float[] buildCutBuf;
    private float[] buildCutExtraBuf;
    /** Debug: stretches the sequence so each phase can be photographed. */
    private float buildTimeScale = 1f;
    /** Debug: one line a second saying how far each build sequence has got. */
    private boolean buildTrace;
    private int buildTraceClock;

    /**
     * Room 颜色 as a per-side multiplier over the baked colour. Three floats
     * per side, black = leave that side alone (the model pass reads black as
     * "disabled").
     */
    private final float[] teamTint = new float[9];
    /** What each faction's sheets were painted in; the divisor for 颜色. */
    private static final float[][] SIDE_COLOR = {
            {0.34f, 0.53f, 0.86f},   // allied blue
            {0.79f, 0.24f, 0.20f},   // soviet red
            {0.86f, 0.72f, 0.36f},   // japan gold
    };

    /** No arbitration before this many seconds: spawn and parse must settle. */
    private static final float VICTORY_GRACE = 6f;
    private static final String[] VICTORY_NAMES = {"摧毁基地", "全歼", "斩首"};

    /** Room 颜色 as picked, and whether the room picked one at all. */
    private final float[] houseRgb = {1f, 1f, 1f};
    private boolean houseSet;


    /** Diagnostic switch: draw the pack's own vertices and stop the unit demo. */
    public void setAnimationEnabled(boolean on) {
        modelPass.setAnimationEnabled(on);
        animationOn = on;
        unitsPatrol = animationOn && patrolOn;
    }

    /** Freezes animation on one frame (debug), -1 plays normally. */
    public void setFixedFrame(int frame) {
        modelPass.setFixedFrame(frame);
    }

    /** --ez stagger false keeps every instance of a model on the same frame. */
    public void setStaggerAnimation(boolean on) {
        modelPass.setStaggerAnimation(on);
    }

    /** --ez staggerlog true dumps each slot's position-derived phase once. */
    public void setStaggerLog(boolean on) {
        modelPass.setStaggerLog(on);
    }

    /**
     * Lobby game speed, as a multiple of the normal tick rate.
     *
     * <p>1.0 is the pace every earlier build ran at. It scales how much real
     * time goes into the tick accumulator, so movement, mining, cooldowns and
     * animation sampling all speed up together while no single step grows.
     * The camera is driven by pointer events rather than dt, so panning stays
     * finger-accurate.
     */
    /**
     * Turns elapsed real time into whole simulation ticks.
     *
     * <p>Returns the amount of time the simulation should advance by this
     * frame: always an exact multiple of {@link #TICK_SECONDS}, never a raw
     * frame delta. That property is what makes two devices agree, and it is
     * also why {@code timeScale} cannot simply multiply the delta - a 2x match
     * that ran each step at twice the length would produce different physics
     * from a 1x match. Instead the scale decides how much real time is fed to
     * the accumulator, so a step is always the same size and only the number
     * of steps per second changes.
     */
    private float advanceSimClock(long elapsedNanos) {
        // A frame that took longer than half a second is a pause (app switch,
        // shader compile, debugger), not 500 ms of game time: dropping it is
        // both the honest reading and what keeps catch-up from snowballing.
        if (elapsedNanos > 500_000_000L) elapsedNanos = 500_000_000L;
        tickAccumNanos += (long) (elapsedNanos * timeScale);
        final long tickNanos = (long) (TICK_SECONDS * 1.0e9f);
        int ticks = 0;
        while (tickAccumNanos >= tickNanos) {
            tickAccumNanos -= tickNanos;
            ++ticks;
            if (ticks >= MAX_TICKS_PER_FRAME) {
                // Keep at most one tick of debt; the rest is dropped so a
                // device that cannot keep up falls behind in time rather than
                // spiralling into an ever-growing catch-up queue.
                if (tickAccumNanos > tickNanos) {
                    tickAccumNanos = tickNanos;
                    ++tickClampCount;
                }
                break;
            }
        }
        ticksThisFrame = ticks;
        simTick += ticks;
        return ticks * TICK_SECONDS;
    }

    /** Simulation ticks since the match started: the number the netcode uses. */
    public int simTick() {
        return simTick;
    }

    /**
     * A fingerprint of the simulation state, for comparing two peers.
     *
     * <p>This is the one tool that makes a desync debuggable. Two devices that
     * disagree about tick 400 of the same match will otherwise only show it as
     * "his tanks were somewhere else", which is useless. With a hash per tick
     * the first divergent tick names itself and the search collapses to a
     * hundred lines of code.
     *
     * <p>Positions are quantised before hashing. {@code Math.sin} and friends
     * are allowed to differ in the last bit between ARM and x86 — the Java
     * spec asks for 1 ulp, not for bit-exactness — so hashing raw floats would
     * report a desync on two machines that are actually in agreement to
     * 1e-7. Quantising to 1/1024 of a world unit (a unit is ~0.015 world
     * units tall, so this is a fraction of a pixel) absorbs that while still
     * catching anything that would matter.
     *
     * <p>Only integer and quantised state is folded in: no absolute time, no
     * frame counters, nothing that legitimately differs between peers.
     */
    public long stateHash() {
        long h = 0xCBF29CE484222325L;   // FNV-1a, 64 bit
        h = (h ^ simTick) * 0x100000001B3L;
        if (instanceData != null && unitTeam != null) {
            final int n = instanceCount;
            h = (h ^ n) * 0x100000001B3L;
            for (int i = 0; i < n; ++i) {
                final int o = i * 5;
                h = (h ^ Math.round(instanceData[o + 1] * 1024f)) * 0x100000001B3L;
                h = (h ^ Math.round(instanceData[o + 3] * 1024f)) * 0x100000001B3L;
                h = (h ^ unitTeam[i]) * 0x100000001B3L;
                if (unitHp != null) {
                    // Health to 1/64: enough to catch a missed shot, coarse
                    // enough to survive float summation order.
                    h = (h ^ Math.round(unitHp[i] * 64f)) * 0x100000001B3L;
                }
            }
        }
        return h;
    }

    /**
     * Lobby game speed, as a multiple of the normal tick rate.
     *
     * <p>It changes how many ticks a second of real time buys, not the size of
     * a tick. See {@link #advanceSimClock} for why that distinction matters.
     */
    public void setTimeScale(float scale) {
        timeScale = scale <= 0.1f ? 1f : Math.min(2f, scale);
        Log.i("ra3port", "time scale " + timeScale);
    }

    /** 0 = two sided, 1 = keep CCW, 2 = keep CW. See ModelPass#setCullMode. */
    public void setCullMode(int mode) {
        modelPackCull = mode;
        modelPass.setCullMode(mode);
    }

    /** Drops texels with alpha < 0.5 instead of painting them black. */
    public void setAlphaTest(boolean on) {
        modelPackAlphaTest = on;
        modelPass.setAlphaTest(on);
    }

    /** Debug: `--ez nocull true` draws every instance, on screen or not. */
    public void setCullInstances(boolean on) {
        modelPass.setCullInstances(on);
    }

    /** Debug: `--ez culldebug true` prints the planes and the first rejection. */
    public void setCullDebug(boolean on) {
        modelPass.setCullDebug(on);
    }

    /**
     * Debug: `--ez nopropbatch true` keeps the per-instance path, which is the
     * only way to tell a batching bug from a batching win on the device.
     */
    public void setPropBatching(boolean on) {
        modelPass.setPropBatching(on);
        propBatchesDirty = true;
    }

    /**
     * Far prop boxes. Off means every prop keeps its mesh, which is what the
     * A/B against the default needs; the merge has to be rebuilt because the
     * boxes are baked alongside it.
     */
    public void setPropLod(boolean on) {
        modelPass.setLodEnabled(on);
        propBatchesDirty = true;
    }

    /**
     * `--ez novbo true` puts static geometry back on client-side arrays.
     *
     * <p>Off is the only honest control: it draws the same vertices through the
     * path that existed before, so a screenshot difference would be a bug and a
     * frame-time difference is the whole claim.
     */
    public void setUseVbo(boolean on) {
        useVbo = on;
        modelPass.setUseVbo(on);
        propBatchesDirty = true;
        if (!on && terrainVbo != 0) {
            GLES20.glDeleteBuffers(1, new int[]{terrainVbo}, 0);
            terrainVbo = 0;
            terrainVboSrc = null;
        }
    }

    /**
     * `--ez noterrain true` drops the ground from the frame entirely.
     *
     * <p>Not a mode anyone should play in - the map becomes floating props on
     * the clear colour. It exists to price the ground: the terrain is half a
     * million vertices in one draw, and the only way to know what that costs is
     * to take it out and diff two frames timed with glFinish.
     */
    public void setSkipTerrain(boolean on) {
        skipTerrain = on;
    }

    /**
     * `--ez noterraincull true` draws every ground chunk, the way the map was
     * drawn before V104. Same vertices in the same order, so the two frames are
     * comparable and any difference is a culling bug rather than a look.
     */
    public void setTerrainCull(boolean on) {
        terrainCull = on;
    }

    /**
     * `--ez nocliffshade true` puts the old white tint back on the ground.
     *
     * <p>Cliff tinting is a look, not a speed-up, so the control is the same
     * mesh with the same vertices and the same draw calls - every pixel that
     * differs is the tint and nothing else.
     */
    public void setCliffShade(boolean on) {
        cliffShade = on;
    }

    /**
     * `--ez nosubdiv true` keeps the 2-cell mesh while leaving the cliff
     * texture and tint alone, so a screenshot pair isolates the subdivision.
     */
    public void setCliffSubdivide(boolean on) {
        cliffSubdivide = on;
    }

    /** `--ei skinthreads N` sets the CPU threads used for animation poses. */
    public void setSkinThreads(int n) {
        modelPass.setSkinThreads(n);
    }

    /**
     * `--ez nofarpose true` skinned every distant unit every frame again, which
     * is what the whole-map camera did before V104 and costs 20 ms for poses
     * that are a couple of pixels wide.
     */
    public void setFreezeFarPoses(boolean on) {
        modelPass.setFreezeFarPoses(on);
    }

    /**
     * `--ez noprops true` keeps the scenery and the units out of the frame.
     *
     * <p>With {@link #setSkipTerrain} this leaves the water plane, the HUD
     * quads and the clear colour - the frame nothing else can hide behind. The
     * difference between a full frame and this one is what the map itself
     * costs, and until that split was measured every guess about where it went
     * was a guess.
     */
    public void setSkipProps(boolean on) {
        skipProps = on;
    }

    /**
     * `--ez nologic true` stops the simulation but keeps drawing it.
     *
     * <p>Ticks, AI, combat and the build queue all run before the draw and none
     * of them touch the GPU, so on a frame timed with glFinish they can only be
     * separated by taking them out.
     */
    public void setSkipLogic(boolean on) {
        skipLogic = on;
    }

    /**
     * `--ez noalpha true` removes every model's cut-out, which squares off the
     * leaves. It is the overdraw experiment: a discard costs the driver its
     * early depth test, so if frames get much cheaper without it, the props are
     * shading pixels the camera never keeps.
     */
    public void setNoAlphaTest(boolean on) {
        modelPass.setNoAlphaTest(on);
        propBatchesDirty = true;
    }

    /**
     * `--ez nolightyaw true` restores the old lighting, where the sun ignored an
     * instance's yaw. The merge is rebuilt either way: the baked normals carry
     * the choice.
     */
    public void setLightWithYaw(boolean on) {
        modelPass.setLightWithYaw(on);
        propBatchesDirty = true;
    }

    /**
     * Turns the wandering demo on or off. An explicit order still moves the unit:
     * this only decides what a unit does when nobody has told it anything.
     */
    public void setUnitsPatrol(boolean on) {
        patrolOn = on;
        unitsPatrol = animationOn && patrolOn;
    }

    /**
     * Whether this instance may be ordered to walk.
     *
     * <p>"Is a unit" is not a flag in the map data we parse, so it is derived
     * from the asset. Until now that meant "carries a locomotion clip", which
     * quietly turned half the game into statues: {@code tutorial_anim.pak}
     * ships no walk segment for anyone, so the log said
     * {@code unit pass: 0 of 24 instances can travel} and neither the player's
     * orders nor an opponent's attack wave moved a single man. The clip decides
     * how a unit walks, not whether it may: an infantryman or a tank from the
     * stats table can always be driven, and a model with a walk clip but no
     * stats entry (scenery, a rig) still cannot.
     */
    private boolean travels(String type, int model) {
        if (type == null || GameData.isStructure(type)) return false;
        if (model >= 0 && modelPass.hasMoveClip(model)) return true;
        final GameData.Row row = GameData.row(type);
        if (row == null) return false;
        return "infantry".equals(row.kind) || "vehicle".equals(row.kind);
    }

    /**
     * Marks which instances may travel, once the pack's clip tables are known.
     */
    private void initUnits() {
        if (instanceData == null || instanceCount == 0) return;
        final int n = instanceCount;
        unitMove = new boolean[n];
        unitHome = new float[n * 2];
        unitPhase = new float[n];
        unitPathX = new float[n * MAX_PATH_POINTS];
        unitPathZ = new float[n * MAX_PATH_POINTS];
        unitPathCount = new int[n];
        unitPathHead = new int[n];
        unitSelected = new boolean[n];
        selectedList = new int[n];
        selectedCount = 0;
        int units = 0;
        for (int i = 0; i < n; ++i) {
            final int o = i * 5;
            if (!travels(unitTypeName(i), (int) instanceData[o])) continue;
            unitMove[i] = true;
            unitHome[i * 2] = instanceData[o + 1];
            unitHome[i * 2 + 1] = instanceData[o + 3];
            unitPhase[i] = i * 2.399f;         // golden angle: no two in step
            ++units;
        }
        Log.i("ra3port", "unit pass: " + units + " of " + n + " instances can travel");
        initCombat(n);
        // Deck radii were queued before the pack was loaded, so they are still
        // "ask the model"; now the model pass can answer.
        decksDirty = true;
    }

    // --- combat ---------------------------------------------------------------

    /** Side of a type from its name; RA3 names every object after its owner. */
    private static int teamOf(String type) {
        if (type == null) return -1;
        if (type.startsWith("Allied") || type.startsWith("allied")) return 0;
        if (type.startsWith("Soviet") || type.startsWith("soviet")) return 1;
        if (type.startsWith("Japan") || type.startsWith("japan")) return 2;
        return -1;
    }

    /**
     * Pins the side the player commands - the port's stand-in for the faction
     * picker in a retail skirmish lobby.
     *
     * <p>Retail never guesses: the side is chosen when the match is set up (a
     * skirmish lobby) or shipped with the level (a campaign mission). This port
     * had no lobby, so ownership was inferred from the map on every gesture -
     * which quietly overruled the one thing the player had actually said. A pin
     * makes the answer explicit and final, whatever the map holds.
     *
     * <p>Called from the launch option ({@code --es player <side>}) and from a
     * long press on a sidebar tab. Switching sides drops the current selection:
     * it was built against the old side and would otherwise name the new side's
     * enemies as its own.
     *
     * @return how many instances on the map belong to that side - zero means
     *         the pick is legal but there is nothing to command, which the
     *         caller should say out loud rather than leave to silence
     */
    public int pinPlayerTeam(int team) {
        if (team < 0 || team >= com.qzrsa.ra3port.Player.SIDES.length) return 0;
        sidePinned = true;
        final boolean loaded = unitTeam != null;
        final int own = countOnMap(team);
        if (team != playerTeam) {
            playerTeam = team;
            dropSelection = true;
        }
        // Before the map loads there is nothing to count, and saying "0 units"
        // there reads like an empty army when it only means "not yet".
        Log.i("ra3port", loaded
                ? String.format(Locale.US, "player team %d pinned (%d units of that side)%s",
                team, own, own == 0
                        ? " - nothing selectable until the map gives you some" : "")
                : "player team " + team + " pinned (map not loaded yet)");
        return own;
    }

    /** Instances on the map that belong to {@code team}. */
    private int countOnMap(int team) {
        if (unitTeam == null) return 0;
        int n = 0;
        for (int i = 0; i < instanceCount && i < unitTeam.length; ++i) {
            if (unitTeam[i] == team) ++n;
        }
        return n;
    }

    /**
     * Works out whose units the player may select, once, when the map loads.
     *
     * <p>A pin wins outright: it came from the launch options or from the
     * player, and is not something to re-derive later. With no pin the port
     * behaves like a campaign level, where the mission hands you one army: the
     * map's majority side is adopted, because the launch default (Allied) is
     * otherwise arbitrary and would leave the player with an empty selection in
     * a level that ships only Soviet troops.
     *
     * <p>Adoption is written back to {@code Player} and announced through
     * {@link SideAdoptListener}: ownership and the sidebar have to name the same
     * army, or the strip offers one side's protocols while the other side's
     * units take orders.
     */
    private void resolvePlayerTeam() {
        final int hud = com.qzrsa.ra3port.Player.team();
        final boolean hudOnMap = countOnMap(hud) > 0;
        final int resolved = sidePinned || hudOnMap || mapSide < 0 ? hud : mapSide;
        final boolean adopted = resolved != hud;
        if (sidePinned || resolved != playerTeam) {
            playerTeam = resolved;
            Log.i("ra3port", String.format(Locale.US,
                    "player team %d (%s, hud %d, map majority %d)", resolved,
                    sidePinned ? "pinned" : hudOnMap ? "on the map" : "adopted from the map",
                    hud, mapSide));
        }
        applyHouseTint();
        if (!adopted || sidePinned) return;
        // Ownership came from the map, so the HUD has to be told. Without this
        // the sidebar keeps painting the launch default's protocols, badges and
        // credit permission over an army of a different side - the player sees
        // Allied powers while commanding Soviet troops.
        final boolean moved =
                com.qzrsa.ra3port.Player.setSide(com.qzrsa.ra3port.Player.SIDES[resolved]);
        // The write-back is the HUD's new side; there is no per-gesture
        // re-resolution any more, so nothing can read it as a player change.
        final SideAdoptListener l = sideAdoptListener;
        if (moved && l != null) l.onSideAdopted(resolved, com.qzrsa.ra3port.Player.label());
        Log.i("ra3port", "side adopted from map: " + com.qzrsa.ra3port.Player.side()
                + " (team " + resolved + ")" + (moved ? ", sidebar rebuilt" : ", already shown"));
    }

    /**
     * Counts the map's own army: a single-player level puts every unit on one
     * side, so the majority is the answer the file itself gives.
     */
    private void votePlayerTeam(int n) {
        final int[] votes = new int[8];
        if (unitTeam != null) {
            for (int i = 0; i < n && i < unitTeam.length; ++i) {
                final int t = unitTeam[i];
                if (t >= 0 && t < votes.length) ++votes[t];
            }
        }
        int best = -1;
        int bestVotes = 0;
        int total = 0;
        for (int t = 0; t < votes.length; ++t) {
            total += votes[t];
            if (votes[t] > bestVotes) {
                bestVotes = votes[t];
                best = t;
            }
        }
        mapSide = total == 0 ? -1 : best;
        Log.i("ra3port", String.format(Locale.US,
                "map majority side %d (%d of %d sided instances)", mapSide, bestVotes, total));
        resolvePlayerTeam();
        // Retail opens a match with a base already in hand - an MCV on the
        // field, or the yard it unpacked into. This port used to open with the
        // build list unlocked over an empty patch of ground.
        ensureStartingBase(playerTeam);
    }

    /** Allocates hp/team/cooldown for {@code n} instances and fills them. */
    private void initCombat(int n) {
        unitHp = new float[n];
        unitHpMax = new float[n];
        unitHpBase = new float[n];
        unitTeam = new byte[n];
        unitCool = new float[n];
        unitStun = new float[n];
        unitShield = new float[n];
        unitDead = new boolean[n];
        unitStructure = new boolean[n];
        unitYard = new boolean[n];
        unitXp = new float[n];
        unitRank = new byte[n];
        java.util.Arrays.fill(unitRank, (byte) 1);
        unitTarget = new int[n];
        unitHarvState = new byte[n];
        unitHarvLoad = new float[n];
        unitHarvNode = new int[n];
        unitHarvHold = new float[n];
        kills = 0;
        java.util.Arrays.fill(killsByTeam, 0);
        tracerCount = 0;
        for (int i = 0; i < n; ++i) {
            resetCombatSlot(i);
            unitHarvState[i] = (byte) (isMinerType(unitTypeName(i)) ? HARV_IDLE : -1);
        }
        votePlayerTeam(n);
        int armed = 0;
        for (int i = 0; i < n; ++i) {
            if (WeaponData.weapon(unitTypeName(i)) != null) ++armed;
        }
        Log.i("ra3port", "combat: " + armed + " of " + n + " instances armed");
        seedPresence(n);
        // The first few instances are the only way to aim a scripted tap at a
        // preplaced unit: type, team, world position, index as the picker sees
        // it. Capped, because a full map carries hundreds of buildings.
        for (int i = 0; i < Math.min(n, 24); ++i) {
            Log.i("ra3port", String.format(Locale.US, "unit %d %s team %d at %.3f,%.3f",
                    i, unitTypeName(i), unitTeam[i], instanceData[i * 5 + 1], instanceData[i * 5 + 3]));
        }
    }

    /**
     * Records which sides the map actually fields, before any fighting starts.
     *
     * <p>Without this the latch would only fill once the arbitration tick had
     * run, so a side wiped out during the grace period would look like a side
     * that never existed - and an absent side must not count as an enemy, or
     * a two-faction map could never be won because the third faction had
     * nothing to destroy.
     */
    private void seedPresence(int n) {
        for (int i = 0; i < n; ++i) {
            if (unitDead[i] || unitHp[i] <= 0f) continue;
            final int t = unitTeam[i];
            if (t < 0 || t > 2) continue;
            if (unitStructure != null && unitStructure[i]) {
                hadStructure[t] = true;
                ++startStructs[t];
            } else {
                hadUnit[t] = true;
                ++startUnits[t];
            }
            if (unitYard != null && unitYard[i]) hadYard[t] = true;
        }
        Log.i("ra3port", "present on the map: allied " + presence(0)
                + ", soviet " + presence(1) + ", japan " + presence(2));
    }

    /**
     * End-of-match numbers for the result card: what each side started with and
     * what is left of it, buildings and units apart.
     *
     * <p>"Started with" is the count taken when the map was seeded, not a
     * running total - nothing in this port builds on its own yet, and counting
     * from zero would print a loss for every unit the map was born with. A side
     * that gained buildings during the match is clamped at zero losses rather
     * than printing a negative.
     */
    public String tallyLine() {
        if (unitDead == null || unitTeam == null || playerTeam < 0 || playerTeam > 2) {
            return "";
        }
        final int[] s = new int[3];
        final int[] u = new int[3];
        for (int i = 0; i < instanceCount; ++i) {
            if (unitDead[i] || unitHp[i] <= 0f) continue;
            final int t = unitTeam[i];
            if (t < 0 || t > 2) continue;
            if (unitStructure != null && unitStructure[i]) ++s[t];
            else ++u[t];
        }
        int mineS = 0, mineU = 0, mineS0 = 0, mineU0 = 0;
        int foeS = 0, foeU = 0, foeS0 = 0, foeU0 = 0;
        for (int t = 0; t < 3; ++t) {
            if (factionTeam[t] == factionTeam[playerTeam]) {
                mineS += s[t]; mineU += u[t];
                mineS0 += startStructs[t]; mineU0 += startUnits[t];
            } else {
                foeS += s[t]; foeU += u[t];
                foeS0 += startStructs[t]; foeU0 += startUnits[t];
            }
        }
        final int lostS = Math.max(0, mineS0 - mineS);
        final int lostU = Math.max(0, mineU0 - mineU);
        final int killedS = Math.max(0, foeS0 - foeS);
        final int killedU = Math.max(0, foeU0 - foeU);
        return String.format(Locale.US,
                "我方 建筑 %s · 部队 %s · 损失 建筑 %d 部队 %d\n"
                        + "敌方 建筑 %s · 部队 %s · 歼灭 建筑 %d 部队 %d",
                tallySide(mineS, mineS0), tallySide(mineU, mineU0), lostS, lostU,
                tallySide(foeS, foeS0), tallySide(foeU, foeU0), killedS, killedU);
    }

    /**
     * "4/12" for a side that is being ground down, "5(+5)" for one that has
     * built past where it started.
     *
     * <p>The second half of the pair is the count at the opening bell, and an
     * opponent that arrives with nothing and assembles a base then reads "5/0"
     * - five buildings out of none. The sign says which way the number went and
     * spares the reader the algebra.
     */
    private static String tallySide(int now, int start) {
        if (now > start) return now + "(+" + (now - start) + ")";
        return now + "/" + start;
    }

    /** "S+U", "S", "U" or "-" - what one side has on the map, for the log. */
    private String presence(int t) {
        if (hadStructure[t] && hadUnit[t]) return "S+U";
        if (hadStructure[t]) return "S";
        if (hadUnit[t]) return "U";
        return "-";
    }

    private void resetCombatSlot(int i) {
        final String name = unitTypeName(i);
        final float hp = GameData.hp(name);
        if (unitHpBase != null) unitHpBase[i] = hp;
        unitHpMax[i] = hp;
        unitHp[i] = hp;
        if (unitXp != null) unitXp[i] = 0f;
        if (unitRank != null) unitRank[i] = 1;
        unitTeam[i] = (byte) teamOf(name);
        // Once per instance, not once per arbitration tick: telling a building
        // from a unit means a string lookup, and a full map carries thousands.
        if (unitStructure != null) unitStructure[i] = GameData.isStructure(name);
        if (unitYard != null) unitYard[i] = GameData.isConstructionYard(name);
        if (unitTarget != null && i < unitTarget.length) unitTarget[i] = -1;
        // Deterministic, not Math.random(): a unit spawns with a random amount
        // of its weapon cadence already elapsed, and if that number differed
        // between peers the two simulations would desync on the very first
        // frame that unit fires. Seeded by the match seed plus the instance
        // index, so the same spawn order draws the same numbers everywhere.
        unitCool[i] = (float) (unitRandomAt(i)
                * WeaponData.cadence(WeaponData.weapon(name)));
    }

    // --- deterministic randomness ----------------------------------------
    // Every random number the simulation consumes has to be reproducible from
    // the match seed alone. A splitmix64 step over (seed, stream) gives that:
    // it is exact integer arithmetic, so it is bit-identical on any JVM, ARM
    // or x86 target, unlike Math.random() which draws from a global stream
    // whose position nobody can reproduce.
    private long matchSeed = 0x9E3779B97F4A7C15L;

    /** Sets the seed every simulated random draw derives from. */
    public void setMatchSeed(long seed) {
        matchSeed = seed;
        Log.i("ra3port", "match seed " + Long.toHexString(seed));
    }

    public long matchSeed() {
        return matchSeed;
    }

    /** {@code --ez nohash true}: turns off the once-a-second state fingerprint. */
    public void setStateHash(boolean on) {
        hashEveryTicks = on ? TICK_HZ : 0;
    }

    /**
     * The draw for spawn slot {@code index}: a pure function of seed and slot.
     *
     * <p>Indexed rather than streamed on purpose. A sequential PRNG would make
     * the value a unit gets depend on how many other random numbers were
     * consumed before it - spawn order, deploy timing - so a replay that
     * skipped one draw would shift every later number. Deriving it from the
     * index keeps each draw independent.
     */
    private float unitRandomAt(int index) {
        long z = matchSeed + (index + 1L) * 0x9E3779B97F4A7C15L;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        z = z ^ (z >>> 31);
        // Top 24 bits: exactly representable, so no rounding differences.
        return (float) ((z >>> 40) / (float) (1 << 24));
    }

    /** Debug: stretches the shot flash so it survives a screenshot. */
    public void setTracerLife(float seconds) {
        if (seconds > 0.02f) tracerLife = seconds;
    }

    /** Turns automatic engagement on or off ({@code --ez combat false}). */
    public void setCombat(boolean on) {
        combatOn = on;
    }

    // ------------------------------------------------------------ the room

    /** Room 胜利条件: 0 摧毁基地, 1 全歼, 2 斩首. */
    public void setVictoryCondition(int condition) {
        // -1 keeps the match open forever. A capture of a tutorial map has no
        // hostile side at all, so the six-second grace ran out and the victory
        // panel covered the thing the shot was for.
        victoryCondition = condition < 0 ? -1 : Math.min(2, condition);
        Log.i("ra3port", "victory condition: "
                + (victoryCondition < 0 ? "off" : VICTORY_NAMES[victoryCondition])
                + " (index " + victoryCondition + ")");
    }

    /**
     * Room 颜色 for the player's own side.
     *
     * <p>Faction colours are baked into the model sheets, so the only honest
     * way to honour a house colour is to modulate what is already there: the
     * ratio between the chosen colour and the faction's palette colour is
     * multiplied into the fragment, which moves the hue while keeping the
     * texture's own shading. Buildings, vehicles and infantry all shift; an
     * opponent's side is untouched.
     */
    public void setHouseColor(float r, float g, float b) {
        houseRgb[0] = clamp01(r);
        houseRgb[1] = clamp01(g);
        houseRgb[2] = clamp01(b);
        houseSet = true;
        applyHouseTint();
        Log.i("ra3port", String.format(Locale.US,
                "house colour %.2f,%.2f,%.2f for side %d", houseRgb[0], houseRgb[1], houseRgb[2],
                playerTeam));
    }

    /**
     * Debug hook for the arbiter: {@code --ei wipe <team+1>} asks the next
     * frame to kill every live instance of one side, which is the only way to
     * reach a decided match without playing one out. Held as a flag rather
     * than done on the caller's thread because a wipe touches the same arrays
     * the simulation does.
     */
    private volatile int wipeTeam;

    /** 0 while the match runs, 1 when the player won, 2 when the player lost. */
    public int matchResult() {
        return matchResult;
    }

    /** One line saying why the match ended, empty while it runs. */
    public String matchReason() {
        return matchReason;
    }

    public float matchSeconds() {
        return matchSeconds;
    }

    /** Debug: wipe a side on the next frame (see {@link #wipeTeam}). */
    public void requestWipe(int team) {
        wipeTeam = team + 1;
    }

    private void wipeSide(int team) {
        if (unitHp == null || unitDead == null) return;
        int n = 0;
        for (int i = 0; i < instanceCount; ++i) {
            if (unitDead[i] || unitHp[i] <= 0f) continue;
            if (unitTeam[i] != team) continue;
            unitHp[i] = 0f;
            unitDead[i] = true;
            if (unitSelected != null) unitSelected[i] = false;
            ++n;
        }
        selectedCount = 0;
        Log.i("ra3port", "debug wipe: " + n + " instances of side " + team + " removed");
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    private void applyHouseTint() {
        java.util.Arrays.fill(teamTint, 0f);
        if (!houseSet || playerTeam < 0 || playerTeam > 2) return;
        // Channel ratios, then scaled so the strongest channel is 1.0: a
        // multiplier above 1 would clip every lit face to a flat colour, and
        // the shader pays the lost light back with a luminance gain.
        final float[] ratio = new float[3];
        float brightest = 0f;
        for (int c = 0; c < 3; ++c) {
            ratio[c] = houseRgb[c] / SIDE_COLOR[playerTeam][c];
            brightest = Math.max(brightest, ratio[c]);
        }
        if (brightest <= 0.01f) return;
        for (int c = 0; c < 3; ++c) {
            teamTint[playerTeam * 3 + c] = ratio[c] / brightest;
        }
        Log.i("ra3port", String.format(Locale.US,
                "house tint: side %d drawn in %.2f,%.2f,%.2f (ratios %.2f,%.2f,%.2f)",
                playerTeam, houseRgb[0], houseRgb[1], houseRgb[2],
                teamTint[playerTeam * 3], teamTint[playerTeam * 3 + 1],
                teamTint[playerTeam * 3 + 2]));
    }

    /**
     * Told, on the GL thread, when the map overrode the launch faction. The
     * listener must hand the work to the UI thread itself - the sidebar views
     * are being read here, not written.
     */
    public interface SideAdoptListener {
        void onSideAdopted(int team, String label);
    }

    public void setSideAdoptListener(SideAdoptListener l) {
        sideAdoptListener = l;
    }

    /** One line for the status bar: who is fighting and how many died. */
    public String combatStats() {
        if (unitHp == null) return "";
        int alive = 0, hurt = 0;
        for (int i = 0; i < instanceCount; ++i) {
            if (unitDead[i] || unitHpMax[i] <= 0f || unitTeam[i] < 0) continue;
            ++alive;
            if (unitHp[i] < unitHpMax[i]) ++hurt;
        }
        return String.format(Locale.US, "交战中 %d · 带伤 %d · 击毁 %d", alive, hurt, kills);
    }

    /** Current/max HP of one instance, for the info panel. */
    private String hpText(int i) {
        if (unitHp == null || i < 0 || i >= unitHp.length || unitHpMax[i] <= 0f) return "";
        return String.format(Locale.US, "%.0f/%.0f", unitHp[i], unitHpMax[i]);
    }

    /** Kills credited to one side, for the commander's experience. */
    public int killsOf(int team) {
        return team >= 0 && team < killsByTeam.length ? killsByTeam[team] : 0;
    }

    /**
     * Supply and demand of one side's standing structures, in the guide's
     * power units, as {@code {provided, consumed}}.
     *
     * <p>Read from the instances rather than tracked as a counter: a structure
     * that is destroyed or a plant still in the queue then cannot leave the
     * grid out of step with the battlefield.
     */
    public int[] powerOf(int team) {
        int provided = 0;
        int consumed = 0;
        if (unitHp != null && unitTeam != null) {
            for (int i = 0; i < instanceCount; ++i) {
                if (unitDead[i] || unitHp[i] <= 0f || unitTeam[i] != team) continue;
                final int p = com.qzrsa.ra3port.Power.of(unitTypeName(i));
                if (p > 0) provided += p;
                else consumed -= p;
            }
        }
        return new int[]{provided, consumed};
    }

    /** True when the loaded model pack can draw this type. */
    public boolean hasMesh(String type) {
        return type != null && modelIndexForIgnoreCase(type) >= 0;
    }

    /**
     * First candidate the pack can actually draw.
     *
     * <p>Commander powers spawn real objects, and a campaign pack only ships
     * the models its map needs - a paradrop of a type with no mesh would
     * silently deliver nothing, so the caller asks first.
     */
    public String firstWithMesh(String[] types) {
        if (types == null) return null;
        for (String t : types) {
            if (hasMesh(t)) return t;
        }
        return null;
    }

    /** World point under a screen pixel, or null when the ray misses the map. */
    public float[] groundAt(float screenX, float screenY) {
        return groundPoint(screenX, screenY);
    }

    /** Ticks the freeze and shield clocks down, and burns any live fields. */
    private void decayPowerTimers(float dt) {
        if (unitStun != null) {
            for (int i = 0; i < unitStun.length; ++i) {
                if (unitStun[i] > 0f) unitStun[i] = Math.max(0f, unitStun[i] - dt);
            }
        }
        if (unitShield != null) {
            for (int i = 0; i < unitShield.length; ++i) {
                if (unitShield[i] > 0f) {
                    unitShield[i] = Math.max(0f, unitShield[i] - dt);
                }
            }
        }
        tickZones(dt);
    }

    /**
     * Applies one tick of every radiation field. Damage per second rather than
     * per shot is what makes a desolator bomb a different weapon from a
     * strike: a column that walks through keeps paying, one that stops short
     * pays nothing.
     */
    private void tickZones(float dt) {
        if (zoneCount == 0 || unitHp == null) return;
        for (int z = 0; z < zoneCount; ++z) {
            if (zoneLeft[z] <= 0f) continue;
            zoneLeft[z] -= dt;
            final float r2 = zoneR[z] * zoneR[z];
            final float dmg = zoneDps[z] * dt;
            for (int i = 0; i < instanceCount && i < unitHp.length; ++i) {
                if (unitDead[i] || unitHp[i] <= 0f) continue;
                if (!hostile(unitTeam[i], zoneTeam[z])) continue;
                final float dx = instanceData[i * 5 + 1] - zoneX[z];
                final float dz = instanceData[i * 5 + 3] - zoneZ[z];
                if (dx * dx + dz * dz > r2) continue;
                applyDamage(i, dmg, zoneTeam[z]);
            }
        }
        // A spent field frees its slot; the ring is tiny and reused.
        for (int z = zoneCount - 1; z >= 0; --z) {
            if (zoneLeft[z] > 0f) continue;
            final int last = zoneCount - 1;
            zoneX[z] = zoneX[last];
            zoneZ[z] = zoneZ[last];
            zoneR[z] = zoneR[last];
            zoneDps[z] = zoneDps[last];
            zoneLeft[z] = zoneLeft[last];
            zoneTeam[z] = zoneTeam[last];
            --zoneCount;
        }
    }

    /**
     * Commander power: freezes every unit of another side inside
     * {@code radius}. Frozen units neither walk nor fire; the shell wears off
     * after {@code seconds}. Returns how many were caught.
     */
    public int freezeAt(float x, float z, float radius, float seconds,
                        int byTeam) {
        int hits = 0;
        if (unitHp == null || unitStun == null) return 0;
        final float r2 = radius * radius;
        for (int i = 0; i < instanceCount && i < unitHp.length; ++i) {
            if (unitDead[i] || unitHp[i] <= 0f) continue;
            if (!hostile(unitTeam[i], byTeam)) continue;
            final float dx = instanceData[i * 5 + 1] - x;
            final float dz = instanceData[i * 5 + 3] - z;
            if (dx * dx + dz * dz > r2) continue;
            unitStun[i] = Math.max(unitStun[i], seconds);
            unitCool[i] = Math.max(unitCool[i], seconds * 0.5f);
            ++hits;
        }
        Log.i("ra3port", String.format(Locale.US,
                "power freeze %.3f,%.3f r %.3f %.0fs -> %d units",
                x, z, radius, seconds, hits));
        return hits;
    }

    /**
     * Commander power: a temporary shell over friendly units inside
     * {@code radius}. Hits land but do nothing until it wears off.
     */
    public int shieldAt(float x, float z, float radius, float seconds, int team) {
        int hits = 0;
        if (unitHp == null || unitShield == null) return 0;
        final float r2 = radius * radius;
        for (int i = 0; i < instanceCount && i < unitHp.length; ++i) {
            if (unitDead[i] || unitHp[i] <= 0f || unitTeam[i] != team) continue;
            final float dx = instanceData[i * 5 + 1] - x;
            final float dz = instanceData[i * 5 + 3] - z;
            if (dx * dx + dz * dz > r2) continue;
            unitShield[i] = Math.max(unitShield[i], seconds);
            ++hits;
        }
        Log.i("ra3port", String.format(Locale.US,
                "power shield %.3f,%.3f r %.3f %.0fs -> %d units",
                x, z, radius, seconds, hits));
        return hits;
    }

    /**
     * Commander power: hits every unit of another side inside {@code radius}.
     * Returns how many were caught, which is what the toast reports.
     */
    public int strikeAt(float x, float z, float radius, float damage, int byTeam) {
        int hits = 0;
        if (unitHp == null) return 0;
        final float r2 = radius * radius;
        for (int i = 0; i < instanceCount; ++i) {
            if (unitDead[i] || unitHp[i] <= 0f) continue;
            if (!hostile(unitTeam[i], byTeam)) continue;
            final float dx = instanceData[i * 5 + 1] - x;
            final float dz = instanceData[i * 5 + 3] - z;
            if (dx * dx + dz * dz > r2) continue;
            applyDamage(i, damage, byTeam);
            ++hits;
        }
        Log.i("ra3port", String.format(Locale.US,
                "power strike %.3f,%.3f r %.3f -> %d hits", x, z, radius, hits));
        return hits;
    }

    /** Commander power: repairs friendly units inside {@code radius}. */
    public int healAt(float x, float z, float radius, float amount, int team) {
        int healed = 0;
        if (unitHp == null) return 0;
        final float r2 = radius * radius;
        for (int i = 0; i < instanceCount; ++i) {
            if (unitDead[i] || unitHp[i] <= 0f || unitTeam[i] != team) continue;
            if (unitHp[i] >= unitHpMax[i]) continue;
            final float dx = instanceData[i * 5 + 1] - x;
            final float dz = instanceData[i * 5 + 3] - z;
            if (dx * dx + dz * dz > r2) continue;
            unitHp[i] = Math.min(unitHpMax[i], unitHp[i] + amount);
            ++healed;
        }
        Log.i("ra3port", String.format(Locale.US,
                "power repair %.3f,%.3f -> %d units", x, z, healed));
        return healed;
    }

    /** Delivery that lands at a chosen point instead of the camera target. */
    public void requestSpawnAt(String type, int team, float x, float z) {
        if (type == null || type.isEmpty()) return;
        synchronized (pendingSpawns) {
            pendingSpawns.add(team + "|" + type.toLowerCase(Locale.US)
                    + "|" + x + "|" + z);
        }
    }

    /**
     * Chrono rift: moves the current selection to a point.
     *
     * <p>Retail splits this into a select cast and a teleport cast (the
     * {@code ChronoRiftSelect*} / {@code ChronoRiftTeleport*} template pair);
     * a phone has no hover, so the selection the player already made is the
     * first half. Structures stay put - they are in the selection for the sell
     * and repair keys, and a barracks should not jump.
     *
     * @return how many units actually moved
     */
    public int warpSelectedTo(float x, float z) {
        if (selectedCount <= 0 || selectedList == null || unitHp == null) return 0;
        final int team = com.qzrsa.ra3port.Player.team();
        int moved = 0;
        for (int s = 0; s < selectedCount; ++s) {
            final int i = selectedList[s];
            if (i < 0 || i >= instanceCount) continue;
            if (unitDead[i] || unitHp[i] <= 0f) continue;
            if (unitTeam[i] != team) continue;
            if (structureType(unitTypeName(i))) continue;
            // Arrive in a small ring so a squad does not land on one point.
            final double a = moved * 0.7854;
            final float ring = moved == 0 ? 0f : 0.02f;
            final float nx = x + (float) Math.cos(a) * ring;
            final float nz = z + (float) Math.sin(a) * ring;
            final int o = i * 5;
            instanceData[o + 1] = nx;
            instanceData[o + 2] = groundY(nx, nz) + SPAWN_LIFT;
            instanceData[o + 3] = nz;
            // The route they were walking belongs to where they used to be.
            if (unitPathCount != null && i < unitPathCount.length) {
                unitPathCount[i] = 0;
                unitPathHead[i] = 0;
            }
            if (unitHome != null && i * 2 + 1 < unitHome.length) {
                unitHome[i * 2] = nx;
                unitHome[i * 2 + 1] = nz;
            }
            ++moved;
        }
        Log.i("ra3port", String.format(Locale.US,
                "power warp %.3f,%.3f -> %d units", x, z, moved));
        return moved;
    }

    /**
     * Magnetic singularity: drags hostile units toward {@code x,z}, then hits
     * them. The pull is relative (each unit keeps a third of its distance) so
     * a tight group stays tight and a wide one closes up, which is what makes
     * the follow-up shot worth aiming.
     */
    public int pullAt(float x, float z, float radius, float damage, int byTeam) {
        int hits = 0;
        if (unitHp == null) return 0;
        final float r2 = radius * radius;
        for (int i = 0; i < instanceCount && i < unitHp.length; ++i) {
            if (unitDead[i] || unitHp[i] <= 0f) continue;
            if (!hostile(unitTeam[i], byTeam)) continue;
            final int o = i * 5;
            final float dx = instanceData[o + 1] - x;
            final float dz = instanceData[o + 3] - z;
            if (dx * dx + dz * dz > r2) continue;
            final float nx = x + dx * 0.34f;
            final float nz = z + dz * 0.34f;
            instanceData[o + 1] = nx;
            instanceData[o + 2] = groundY(nx, nz) + SPAWN_LIFT;
            instanceData[o + 3] = nz;
            if (unitPathCount != null && i < unitPathCount.length) {
                unitPathCount[i] = 0;
                unitPathHead[i] = 0;
            }
            applyDamage(i, damage, byTeam);
            ++hits;
        }
        Log.i("ra3port", String.format(Locale.US,
                "power pull %.3f,%.3f r %.3f -> %d units", x, z, radius, hits));
        return hits;
    }

    /**
     * Desolator bomb: leaves a field on the ground that burns hostiles for
     * {@code seconds}. Returns the number caught by the first tick, which is
     * what the status line reports.
     */
    public int irradiateAt(float x, float z, float radius, float dps,
                           float seconds, int byTeam) {
        if (zoneCount >= MAX_ZONES) {
            // Oldest field gives way; a fifth cast is a corner case, not a
            // reason to grow an array inside the combat loop.
            for (int i = 1; i < zoneCount; ++i) {
                zoneX[i - 1] = zoneX[i];
                zoneZ[i - 1] = zoneZ[i];
                zoneR[i - 1] = zoneR[i];
                zoneDps[i - 1] = zoneDps[i];
                zoneLeft[i - 1] = zoneLeft[i];
                zoneTeam[i - 1] = zoneTeam[i];
            }
            --zoneCount;
        }
        final int slot = zoneCount++;
        zoneX[slot] = x;
        zoneZ[slot] = z;
        zoneR[slot] = radius;
        zoneDps[slot] = dps;
        zoneLeft[slot] = seconds;
        zoneTeam[slot] = (byte) byTeam;
        int hits = 0;
        if (unitHp != null) {
            final float r2 = radius * radius;
            for (int i = 0; i < instanceCount && i < unitHp.length; ++i) {
                if (unitDead[i] || unitHp[i] <= 0f) continue;
                if (!hostile(unitTeam[i], byTeam)) continue;
                final float dx = instanceData[i * 5 + 1] - x;
                final float dz = instanceData[i * 5 + 3] - z;
                if (dx * dx + dz * dz > r2) continue;
                ++hits;
            }
        }
        Log.i("ra3port", String.format(Locale.US,
                "power field %.3f,%.3f r %.3f %.0f dps %.0fs -> %d units",
                x, z, radius, dps, seconds, hits));
        return hits;
    }

    // ---- command keys ------------------------------------------------------
    //
    // The repair and sell keys at the foot of the sidebar act on whatever is
    // currently selected. Both are two-step in this port - pick the structure,
    // then hit the key - because the phone has no hover cursor to show a
    // "sell mode" before the second tap.

    /** First live entry of the selection, or -1. */
    private int commandTarget() {
        if (selectedCount <= 0 || selectedList == null || unitHp == null) return -1;
        final int i = selectedList[0];
        if (i < 0 || i >= instanceCount) return -1;
        if (unitDead[i] || unitHp[i] <= 0f) return -1;
        return i;
    }

    /** True when a type is a standing structure rather than a mobile unit. */
    private static boolean structureType(String type) {
        final GameData.Row row = GameData.row(type);
        return row != null && "structure".equals(row.kind);
    }

    /**
     * True when {@code team} still has a live structure of this type standing.
     *
     * <p>This is the retail gate on the commander strip: five of the sixteen
     * powers are the click of a superweapon building (Proton Collider, Iron
     * Curtain, Vacuum Imploder, Psionic Decimator, Nanoswarm Hive), so they
     * stay dark until the building exists and go dark again the moment it is
     * sold or shelled flat.
     * Reading it live rather than latching an "unlocked" flag is deliberate -
     * the sell key would otherwise leave a power usable forever.
     *
     * @param type lower-case type id as it appears in the data table
     * @param team allegiance to check, or a negative value for any team
     */
    public boolean ownsStructure(String type, int team) {
        if (type == null || unitHp == null || unitDead == null) return false;
        final String want = type.toLowerCase(Locale.US);
        for (int i = 0; i < instanceCount; ++i) {
            if (unitDead[i] || unitHp[i] <= 0f) continue;
            if (team >= 0 && unitTeam != null && unitTeam[i] != team) continue;
            // Pack names keep the retail casing ("AlliedBarracks") while the
            // data table is all lower case, so this has to fold case.
            if (want.equalsIgnoreCase(unitTypeName(i))) return true;
        }
        return false;
    }

    /**
     * How many of the selected units a chrono rift could actually move: live,
     * ours, and not a structure. The rift asks this before spending its
     * recharge, so an empty order costs nothing.
     */
    public int selectedMobileCount() {
        if (selectedCount <= 0 || selectedList == null || unitHp == null) return 0;
        final int team = com.qzrsa.ra3port.Player.team();
        int n = 0;
        for (int s = 0; s < selectedCount; ++s) {
            final int i = selectedList[s];
            if (i < 0 || i >= instanceCount) continue;
            if (unitDead[i] || unitHp[i] <= 0f) continue;
            if (unitTeam[i] != team) continue;
            if (structureType(unitTypeName(i))) continue;
            ++n;
        }
        return n;
    }

    /** Team index of the current selection, or -1 when nothing is selected. */
    public int selectedTeam() {
        final int i = commandTarget();
        return i < 0 || unitTeam == null ? -1 : unitTeam[i];
    }

    /** Display name of the current selection, empty when nothing is selected. */
    public String selectedName() {
        final int i = commandTarget();
        return i < 0 ? "" : GameData.display(unitTypeName(i));
    }

    /** True when the selection is a structure - the only thing the retail
     * sell key applies to. */
    public boolean selectedIsStructure() {
        final int i = commandTarget();
        return i >= 0 && structureType(unitTypeName(i));
    }

    /**
     * Sells the selected friendly structure for half its build cost and
     * retires the instance the same way a kill does.
     *
     * @return a line for the status toast, or null when nothing sellable is
     *         selected (the caller then prints its own hint)
     */
    public String sellSelected(int team) {
        final int i = commandTarget();
        if (i < 0) return null;
        final String type = unitTypeName(i);
        if (!structureType(type)) return null;
        if (team >= 0 && unitTeam[i] != team) return "只能处置本方建筑";
        final int refund = Math.max(0, Math.round(GameData.cost(type) * 0.5f));
        retire(i);
        clearUnitSelection();
        com.qzrsa.ra3port.Economy.add(refund);
        Log.i("ra3port", "sold " + type + " for " + refund);
        return "已出售 " + GameData.display(type) + "  +$" + refund;
    }

    /**
     * Repairs the selected friendly object to full health, charging 40% of its
     * build cost for a repair from scratch - the retail ratio.
     *
     * @return a line for the status toast, or null when nothing repairable is
     *         selected
     */
    public String repairSelected(int team) {
        final int i = commandTarget();
        if (i < 0) return null;
        final String type = unitTypeName(i);
        if (team >= 0 && unitTeam[i] != team) return "只能维修本方单位";
        final float max = unitHpMax[i];
        if (max <= 0f) return null;
        if (unitHp[i] >= max) return "完好，无需维修";
        final int cost = Math.max(1, Math.round(
                GameData.cost(type) * 0.4f * (max - unitHp[i]) / max));
        if (!com.qzrsa.ra3port.Economy.spend(cost)) {
            return "资金不足，需 $" + cost;
        }
        unitHp[i] = max;
        Log.i("ra3port", "repaired " + type + " for " + cost);
        return "已修复 " + GameData.display(type) + "  -$" + cost;
    }

    /** Drops an instance below the terrain, as a kill does. */
    private void retire(int idx) {
        unitHp[idx] = 0f;
        unitDead[idx] = true;
        instanceData[idx * 5 + 2] = -50f;
        if (unitSelected != null) unitSelected[idx] = false;
        if (unitTarget != null) unitTarget[idx] = -1;
    }

    /**
     * Debug hook ({@code --ef damage 0.4}): knocks a fraction off the health of
     * the first friendly structure on the map, so the repair key can be
     * exercised without waiting for an enemy to walk into range.
     *
     * <p>With no structure standing it falls back to the first friendly unit
     * (V83): the health bar's colour and its left-anchored shrink can only be
     * photographed on something that is actually hurt, and a tutorial map has
     * a couple of men before it has a yard.
     *
     * @return "type hp/max" when something was hit, null when there is nothing
     *         of this side on the map yet
     */
    public String debugDamageOwn(float fraction) {
        if (unitHp == null) return null;
        for (int i = 0; i < instanceCount; ++i) {
            if (unitDead[i] || unitHp[i] <= 0f || unitTeam[i] != 0) continue;
            if (!structureType(unitTypeName(i))) continue;
            unitHp[i] = Math.max(1f, unitHp[i] * (1f - fraction));
            return unitTypeName(i) + " " + Math.round(unitHp[i])
                    + "/" + Math.round(unitHpMax[i]);
        }
        for (int i = 0; i < instanceCount; ++i) {
            if (unitDead[i] || unitHp[i] <= 0f || unitTeam[i] != 0) continue;
            if (structureType(unitTypeName(i))) continue;
            unitHp[i] = Math.max(1f, unitHp[i] * (1f - fraction));
            return unitTypeName(i) + " " + Math.round(unitHp[i])
                    + "/" + Math.round(unitHpMax[i]);
        }
        return null;
    }

    /**
     * Debug: drops {@code count} hostiles beside the first own structure, so
     * the freeze and shield powers have live targets without waiting for an
     * assault wave. Returns how many were queued.
     */
    public int debugSpawnFoes(int count, int ownTeam) {
        if (unitHp == null || instanceCount == 0) return 0;
        int anchor = -1;
        for (int i = 0; i < instanceCount; ++i) {
            if (unitDead[i] || unitTeam[i] != ownTeam) continue;
            if (structureType(unitTypeName(i))) { anchor = i; break; }
        }
        if (anchor < 0) {
            for (int i = 0; i < instanceCount; ++i) {
                if (!unitDead[i] && unitTeam[i] == ownTeam) { anchor = i; break; }
            }
        }
        final int foeTeam = ownTeam == 0 ? 1 : 0;
        // Prefer an infantry mesh that actually belongs to the hostile side:
        // a Japanese soldier labelled team 0 makes every ownership check read
        // like a bug when the log says "team 0" and the model says "帝国".
        final String[] sameSide = foeTeam == 0
                ? new String[]{"alliedantiinfantryinfantry", "alliedantivehicleinfantry"}
                : foeTeam == 2
                ? new String[]{"japanantiinfantryinfantry", "japanantivehicleinfantry"}
                : new String[]{"sovietantiinfantryinfantry", "sovietantivehicleinfantry"};
        String type = firstWithMesh(sameSide);
        final boolean standIn = type == null;
        if (standIn) {
            type = firstWithMesh(new String[]{
                    "alliedantiinfantryinfantry", "sovietantiinfantryinfantry",
                    "japanantiinfantryinfantry", "sovietantivehicleinfantry"});
        }
        if (type == null) return 0;
        // No own structure yet (a fresh tutorial map): land them where the
        // camera is looking instead, so they are on screen either way.
        final float ax = anchor >= 0 ? instanceData[anchor * 5 + 1] : camTargetX();
        final float az = anchor >= 0 ? instanceData[anchor * 5 + 3] : camTargetZ();
        for (int k = 0; k < count; ++k) {
            final double a = k * (6.2832 / Math.max(1, count));
            requestSpawnAt(type, foeTeam,
                    ax + (float) Math.cos(a) * 0.05f,
                    az + (float) Math.sin(a) * 0.05f);
        }
        Log.i("ra3port", "debug spawn " + count + " x " + type
                + " team " + foeTeam + " at " + ax + "," + az
                + (anchor >= 0 ? " near " + unitTypeName(anchor) : " (camera)")
                + (standIn ? " (no " + (foeTeam == 0 ? "Allied" : foeTeam == 2
                        ? "Japan" : "Soviet") + " infantry mesh in this pack, stand-in)"
                        : ""));
        return count;
    }

    /** Infantry a lobby squad can be built from, best first, per side. */
    private static final String[][] SQUAD_INFANTRY = {
            {"alliedantiinfantryinfantry", "alliedantivehicleinfantry"},
            {"sovietantiinfantryinfantry", "sovietantivehicleinfantry"},
            {"japanantiinfantryinfantry", "japanantivehicleinfantry"},
    };

    /** Every infantry mesh the tutorial pack is known to carry, as a last resort. */
    private static final String[] ANY_INFANTRY = {
            "alliedantiinfantryinfantry", "sovietantiinfantryinfantry",
            "japanantiinfantryinfantry", "sovietantivehicleinfantry"};

    /**
     * Places the lobby's AI opponents as one squad per slot.
     *
     * <p>{@code spec} is what the setup screen builds: comma-separated
     * {@code faction:count} pairs, e.g. {@code "soviet:3,japan:2"}. A squad
     * lands on a ring around the player's first structure - or around the
     * camera target on a map that ships no structure of ours - one ring per
     * squad, so two opponents do not stack into one pile.
     *
     * <p>Squads are infantry. A skirmish opponent in retail brings a base and
     * an economy; this port can spawn units but cannot yet build an AI base,
     * so an opponent is a live hostile force rather than a full player. That
     * limits what the count means, not whether it is honoured: the units are
     * real, sized by difficulty, and fight.
     *
     * @return units queued; 0 while the map is still loading
     */
    public int spawnOpponents(String spec, int ownTeam) {
        return spawnOpponents(spec, ownTeam, 8000);
    }

    /**
     * @param credits the room's starting balance, spent by each computer the
     *                same way the sidebar spends the player's
     */
    public int spawnOpponents(String spec, int ownTeam, int credits) {
        if (spec == null || spec.isEmpty()) return 0;
        if (unitHp == null || instanceCount == 0) return 0;
        int anchor = -1;
        for (int i = 0; i < instanceCount; ++i) {
            if (unitDead[i] || unitTeam[i] != ownTeam) continue;
            if (structureType(unitTypeName(i))) { anchor = i; break; }
        }
        if (anchor < 0) {
            for (int i = 0; i < instanceCount; ++i) {
                if (!unitDead[i] && unitTeam[i] == ownTeam) { anchor = i; break; }
            }
        }
        final float ax = anchor >= 0 ? instanceData[anchor * 5 + 1] : camTargetX();
        final float az = anchor >= 0 ? instanceData[anchor * 5 + 3] : camTargetZ();

        int queued = 0;
        int squad = 0;
        final boolean[] seats = new boolean[3];
        final StringBuilder done = new StringBuilder();
        for (String part : spec.split(",")) {
            final String[] bits = part.trim().split(":");
            if (bits.length != 2) continue;
            final int team;
            switch (bits[0].toLowerCase(Locale.US)) {
                case "allied": team = 0; break;
                case "soviet": team = 1; break;
                case "japan": team = 2; break;
                default: continue;
            }
            final int count;
            try {
                count = Math.max(0, Math.min(12, Integer.parseInt(bits[1].trim())));
            } catch (NumberFormatException e) {
                continue;
            }
            if (count == 0) continue;
            seats[team] = true;
            final float ring = 0.055f + 0.022f * squad;
            for (int k = 0; k < count; ++k) {
                String type = firstWithMesh(
                        new String[]{SQUAD_INFANTRY[team][k % SQUAD_INFANTRY[team].length]});
                if (type == null) type = firstWithMesh(SQUAD_INFANTRY[team]);
                if (type == null) type = firstWithMesh(ANY_INFANTRY);
                if (type == null) return queued;
                // Squads fan out from their own angle, units inside a squad
                // tighter still, so the drop reads as a formation instead of
                // a line of coincident spawns.
                final double a = squad * (6.2832 / 3.0) + k * (6.2832 / Math.max(1, count * 2));
                requestSpawnAt(type, team,
                        ax + (float) Math.cos(a) * ring,
                        az + (float) Math.sin(a) * ring);
                ++queued;
            }
            done.append(done.length() == 0 ? "" : ", ").append(bits[0]).append(":").append(count);
            ++squad;
        }
        Log.i("ra3port", "opponents: " + queued + " units in " + squad + " squads ("
                + done + ") around " + String.format(Locale.US, "%.3f,%.3f", ax, az)
                + (anchor >= 0 ? " (own structure)" : " (camera)")
                + ", enemy damage x" + enemyDamageMul);
        // A squad is a raid, not an opponent: the lobby's seats also get a base
        // and an income, so the fight has something behind it to break.
        for (int t = 0; t < 3; ++t) {
            if (seats[t]) startAi(t, ownTeam, credits);
        }
        return queued;
    }

    /** Difficulty scaling for non-player shots (see {@link #enemyDamageMul}). */
    public void setEnemyDamageMul(float mul) {
        enemyDamageMul = Math.max(0.2f, Math.min(4f, mul));
        Log.i("ra3port", "enemy damage x" + enemyDamageMul);
    }

    // --- the computer's half of the match --------------------------------------
    //
    // Up to V77 a lobby opponent was one squad that stood where it was dropped
    // and fought whatever came near. A base changes what the match is: there is
    // an economy to cut, a yard to destroy (which is what 摧毁基地 asks for), and
    // reinforcements that make the first win a position rather than a skirmish.
    //
    // The computer plays by the same rules as the sidebar, in the same order a
    // player would: a yard first, then power, then a refinery for income, then
    // the two production buildings, then units. It is deliberately not a
    // planner - no expansions across the map, no scouting, no retreat - but
    // every credit it spends is a real object on the map with real hit points,
    // placed in a spot the map can hold, and killed the same way as anything
    // else.

    /** What a computer's build order is made of, in the order it buys them. */
    private static final int AI_YARD = 0, AI_POWER = 1, AI_REFINERY = 2,
            AI_BARRACKS = 3, AI_FACTORY = 4, AI_DEFENSE = 5;

    /** Seconds between two decisions; the sidebar polls at 100 ms, a base does not need to. */
    private static final int AI_TICK_TICKS = TICK_HZ;
    /**
     * Credits per second with no refinery. This is the floor a base cannot
     * lose - enough to put a yard back up after a raid - and deliberately not
     * enough to run a war: everything above it comes out of the ground (V79).
     */
    private static final float AI_BASE_INCOME = 6f;
    /**
     * Credits per second per refinery before its miner hauls anything. A drip,
     * not the main line: it keeps a base alive on a pack that ships no miner
     * model at all, and pays the building's price back over a few minutes.
     */
    private static final float AI_REFINERY_INCOME = 6f;
    /** Field units it will keep; above this it banks for buildings instead. */
    private static final int AI_UNIT_CAP = 24;
    /** Field units the base wants before it goes back to buying buildings. */
    private static final int AI_EARLY_ARMY = 6;
    /** How many units make a push, and how long it waits for them. */
    private static final int AI_WAVE_MIN = 3;
    private static final float AI_WAVE_FIRST = 70f;
    private static final float AI_WAVE_GAP = 55f;
    /** Structures carry no decoded build time in gamedata, so price them instead. */
    private static final float AI_STRUCT_SECONDS = 8f;
    private static final float AI_STRUCT_SECONDS_PER_1000 = 3f;
    /**
     * How close a hostile has to come to the yard before the computer calls it
     * a raid rather than a passing column. The building spiral reaches about
     * 0.10 from the centre and a model adds its own radius on top, so this is
     * the footprint of the base plus a step - not a share of the map. An
     * earlier 0.34 read a tutorial's idle Japanese rifleman (0.24 away, on a
     * map 2.0 by 0.92) as an assault and kept the opening squad pinned home.
     */
    private static final float AI_RAID_RADIUS = 0.15f;
    /**
     * Seconds a single hit keeps the base "under attack". A raid is not one
     * event - the first lorry that dies does not end it - and the army needs
     * longer than a frame to walk home, so the flag has to outlive the shot.
     */
    private static final float AI_RAID_MEMORY = 8f;
    /** Seconds between two recalls, so a unit is not re-ordered every tick. */
    private static final float AI_RECALL_GAP = 14f;
    /** Men held back in the yard once the army is big enough to spare them. */
    private static final int AI_GARRISON = 3;
    /** Field units the base wants before it keeps any of them at home. */
    private static final int AI_GARRISON_FROM = 9;
    /** A unit closer than this to the base centre counts as already home. */
    private static final float AI_HOME_RADIUS = 0.075f;
    /**
     * How many men answer a raid, by its size (V82). Pulling every man on the
     * map home for a two-man probe is a free win for the player: he parks a
     * pair of riflemen at the fence, the column walks back, and the field he
     * was losing is his again. The answer now scales - the raiders plus a
     * pair of spares, never fewer than three - and only the men nearest the
     * fire go, so the far half of the army keeps its ground.
     */
    private static final int AI_DEFEND_MIN = 3;
    /** A raid this big is answered by everyone; there is no field left to hold. */
    private static final int AI_DEFEND_ALL = 6;
    /**
     * Radius around the alarm point inside which hostiles count as the raid.
     * Wider than {@link #AI_RAID_RADIUS} because the men shelling a building
     * stand outside the base ring, and the alarm point is the building, not
     * the guns.
     */
    private static final float AI_THREAT_RADIUS = 0.20f;
    /**
     * How far an ore node has to sit from every refinery this side already has
     * before it is worth a refinery of its own. About twice the base footprint:
     * anything closer is ore a truck already reaches from home, and putting a
     * building on it earns one dump and loses one field.
     */
    private static final float AI_FIELD_REACH = 0.22f;
    /** Ore a node must still hold to be worth a base; a nearly dry one is not. */
    private static final float AI_FIELD_MIN_ORE = 2500f;
    /** How far from the outpost centre a turret still counts as guarding it. */
    private static final float AI_OUTPOST_GUARD = 0.13f;
    /**
     * A wave that has lost this share of the men it ever had out is a wave
     * that lost the fight (V84). The survivors are ordered home instead of
     * walking on: a squad that is down to two men out of seven does not take
     * a base, it donates experience - and every one of those kills is a body
     * the yard will not have when the player comes calling.
     */
    private static final float AI_ROUT_SHARE = 0.4f;
    /**
     * ... but only a wave counts as a wave above this size. The opening three
     * men die one by one on most maps, and pausing the build-up for that
     * would make the computer slower than it was before it learned to retreat.
     */
    private static final int AI_ROUT_FROM = 4;
    /** Seconds a broken wave is given before the next push may gather. */
    private static final float AI_REGROUP = 20f;
    /** A man this hurt will not stay in a fight he is losing; see below. */
    private static final float AI_WOUND_HP = 0.35f;
    /**
     * Radius of the local head count that decides whether a wounded man is
     * alone. Combat bunches a squad into about a tenth of the yard, so this is
     * "the men he is actually standing with", not the whole map.
     */
    private static final float AI_WOUND_ODDS = 0.06f;

    private final boolean[] aiOn = new boolean[3];
    private final float[] aiBank = new float[3];
    private final int[] aiThinkClock = new int[3];
    private final float[] aiWaveClock = new float[3];
    private final float[] aiStatusClock = new float[3];
    private final boolean[] aiPushed = new boolean[3];
    private final float[] aiBaseX = new float[3];
    private final float[] aiBaseZ = new float[3];
    private final String[] aiJob = new String[3];
    private final float[] aiJobLeft = new float[3];
    private final int[] aiCycle = new int[3];
    private final int[] aiPlaced = new int[3];
    private final int[] aiSpent = new int[3];
    /** Units already sent out, so a push does not re-order the same men forever. */
    private final java.util.BitSet aiSent = new java.util.BitSet();
    /**
     * Men walking home from a lost fight (V84). They keep this bit until they
     * reach the yard: it is what stops the next push from picking up a man who
     * is already limping back and sending him out again.
     */
    private final java.util.BitSet aiRetreat = new java.util.BitSet();
    /** Alive men still out on the current push, and the most it ever had. */
    private final int[] aiWaveAlive = new int[3];
    private final int[] aiWavePeak = new int[3];
    /** Seconds left before the next push may gather, after a rout. */
    private final float[] aiRegroupClock = new float[3];
    /** Logged once per team: the pack cannot draw a construction yard. */
    private final boolean[] aiNoYard = new boolean[3];
    /** Logged once per team: the base is using another faction's meshes. */
    private final boolean[] aiBorrowLogged = new boolean[3];
    /** Where this match's computers have already put a building down. */
    private final java.util.List<float[]> aiReserved = new java.util.ArrayList<>();
    /** -1 unknown, 1 water plane believable, 0 not. Cached after the first probe. */
    private int aiWaterOk = -1;
    /** True once the base position is tied to a yard the map gave this side. */
    private final boolean[] aiAnchored = new boolean[3];
    /** Field-unit roster per computer, built on first order. */
    private final String[][] aiRosterCache = new String[3][];
    /** Hauler this side can field, resolved once per map; null = the pack has none. */
    private final String[] aiMinerType = new String[3];
    private final boolean[] aiMinerProbed = new boolean[3];
    /** Credits this base's trucks have carried home, for the status line only. */
    private final float[] aiMined = new float[3];
    /** Seconds of "under attack" left per side; see {@link #AI_RAID_MEMORY}. */
    private final float[] aiRaidHeat = new float[3];
    /** Counts up to {@link #AI_RECALL_GAP} while a raid is live. */
    private final float[] aiRaidClock = new float[3];
    /**
     * Hit points of every instance as of the last look, indexed like the other
     * per-unit arrays. A drop in this array is damage; 0 means "never seen",
     * which is why a map's own half-wrecked base does not read as an attack -
     * the first look only records what is already there.
     */
    private float[] aiHpSeen;
    /** Scratch list of the men a recall may take, reused so a raid allocates nothing. */
    private int[] aiDefendBuf;
    /** Where the last hit landed: the army walks to the fire, not to the flag. */
    private final float[] aiAlarmX = new float[3];
    private final float[] aiAlarmZ = new float[3];
    private final boolean[] aiAlarmSet = new boolean[3];
    /** Where the next finished building should go; NaN means the base spiral. */
    private final float[] aiOrderX = {Float.NaN, Float.NaN, Float.NaN};
    private final float[] aiOrderZ = {Float.NaN, Float.NaN, Float.NaN};
    /**
     * Centres of the far ore fields this side has expanded to; NaN = empty
     * slot. Three of them, because a side that stopped at one expansion spent
     * the rest of the match with a single dump site while the player's economy
     * grew - the home field runs down, the trucks walk further every trip, and
     * nothing in the plan ever asked for a second forward refinery.
     */
    private static final int AI_OUTPOST_MAX = 3;
    /**
     * How far a map spawn must sit from the player's base to be used as one.
     * Below this the spawn and the base share a courtyard - true on campaign
     * levels whose second seat is a scripted ally - and a computer placed there
     * would build its yard inside the player's.
     */
    private static final float AI_SPAWN_MIN_APART = 0.22f;
    private final float[][] aiOutpostX = new float[3][AI_OUTPOST_MAX];
    private final float[][] aiOutpostZ = new float[3][AI_OUTPOST_MAX];
    /** Edge detector for the raid log line: one entry per raid, not per second. */
    private final boolean[] aiRaidOn = new boolean[3];
    /** Once per side: which hostile was close enough to be called a raid. */
    private final boolean[] aiYardLogged = new boolean[3];
    /** Once per raid: the yard answered a probe without calling the column in. */
    private final boolean[] aiGarrisonLogged = new boolean[3];
    /** Once per raid: which building was the first to be hit, and where. */
    private final boolean[] aiHitLogged = new boolean[3];

    private static final String[] AI_SIDE = {"allied", "soviet", "japan"};
    private static final String[] AI_SIDE_LABEL = {"盟军", "苏联", "帝国"};

    /**
     * Starts a base for one lobby seat.
     *
     * <p>The spot is the spawn the map names for this seat ({@code
     * Player_2_Start} for the first computer, {@code Player_3_Start} for the
     * second). Only a map without spawn points, or a spawn standing in water or
     * inside a building, falls back to geometry: as far from the player's base
     * as the map allows, on dry ground, with room around it. The log says which
     * of the two happened and where it landed.
     */
    private void startAi(int team, int ownTeam, int credits) {
        if (aiOn[team]) return;
        aiOn[team] = true;
        aiBank[team] = Math.max(1500, credits);
        aiWaveClock[team] = 0f;
        aiJob[team] = null;
        // Nobody is shooting yet, and the first shot should be answered on the
        // second it lands rather than fourteen seconds later.
        aiRaidHeat[team] = 0f;
        aiRaidClock[team] = AI_RECALL_GAP;
        aiAlarmSet[team] = false;
        for (int s = 0; s < AI_OUTPOST_MAX; ++s) {
            aiOutpostX[team][s] = Float.NaN;
            aiOutpostZ[team][s] = Float.NaN;
        }
        aiOrderX[team] = Float.NaN;
        aiOrderZ[team] = Float.NaN;
        aiRaidOn[team] = false;
        aiWaveAlive[team] = 0;
        aiWavePeak[team] = 0;
        aiRegroupClock[team] = 0f;
        aiRetreat.clear();
        // Where the player is: the centroid of their structures, or the camera
        // target on a map that ships none of theirs.
        float px = 0f, pz = 0f;
        int n = 0;
        for (int i = 0; i < instanceCount; ++i) {
            if (unitDead[i] || unitHp[i] <= 0f || unitTeam[i] != ownTeam) continue;
            if (unitStructure == null || !unitStructure[i]) continue;
            px += instanceData[i * 5 + 1];
            pz += instanceData[i * 5 + 3];
            ++n;
        }
        if (n == 0) { px = targetX; pz = targetZ; }
        else { px /= n; pz /= n; }
        // What the map gave each side, once - the answer to "why is there no
        // Soviet yard in a Soviet pack" is usually "the map ships a crane".
        for (int t = 0; t < 3; ++t) {
            final StringBuilder kinds = new StringBuilder();
            for (int i = 0; i < instanceCount && kinds.length() < 120; ++i) {
                if (unitDead[i] || unitHp[i] <= 0f || unitTeam[i] != t) continue;
                if (unitStructure == null || !unitStructure[i]) continue;
                final String name = unitTypeName(i);
                if (kinds.indexOf(name) >= 0) continue;
                if (kinds.length() > 0) kinds.append(' ');
                kinds.append(name);
            }
            if (kinds.length() > 0) {
                Log.i("ra3port", "map base " + AI_SIDE_LABEL[t] + ": " + kinds);
            }
        }

        // A seat the map wrote down beats a ring the code invented. The player
        // opens on Player_1_Start, so the first computer opens on Player_2 and
        // the second on Player_3 - the same order the level itself expects.
        // The point is only rejected when it is under water or inside a
        // building, and then it is nudged rather than thrown away: a spawn a
        // few units off is still the right corner of the map, while the ring
        // search can land on the wrong side of a river.
        final int seat = aiSeatsOpened();
        aiStartSeat[team] = Math.min(seat + 1, startName.length);
        // A campaign map can put both spawns in the same corner: Cannes writes
        // Player_1 and Player_2 forty cells apart, because the level's second
        // seat is a scripted ally. Taking that spawn would drop a computer's
        // yard inside the player's base, so a spawn this close to the player
        // is refused and the ring search decides instead.
        final boolean tooClose = seat < startName.length
                && startName[seat] != null
                && Math.hypot(startX[seat] - px, startZ[seat] - pz) < AI_SPAWN_MIN_APART;
        if (seat < startName.length && startName[seat] != null && !tooClose) {
            float sx = startX[seat], sz = startZ[seat];
            if (aiWet(sx, sz) || aiClearance(sx, sz) < 0.02f) {
                final float ox = sx, oz = sz;
                float bestClear = aiClearance(ox, oz);
                for (int k = 0; k < 8; ++k) {
                    final double a = k * (6.2832 / 8.0);
                    final float r = (k < 4) ? 0.025f : 0.06f;
                    final float tx = clampWorldX(ox + (float) Math.cos(a) * r);
                    final float tz = clampWorldZ(oz + (float) Math.sin(a) * r);
                    if (aiWet(tx, tz)) continue;
                    final float c = aiClearance(tx, tz);
                    if (c > bestClear) { bestClear = c; sx = tx; sz = tz; }
                }
                Log.i("ra3port", String.format(Locale.US,
                        "ai %s: %s is wet or built on, moved %.3f,%.3f to %.3f,%.3f",
                        AI_SIDE_LABEL[team], startName[seat], ox, oz, sx, sz));
            }
            aiBaseX[team] = clampWorldX(sx);
            aiBaseZ[team] = clampWorldZ(sz);
            Log.i("ra3port", String.format(Locale.US,
                    "ai %s base at %.3f,%.3f on the map's %s (player base %.3f,%.3f), bank %d",
                    AI_SIDE_LABEL[team], aiBaseX[team], aiBaseZ[team], startName[seat],
                    px, pz, (int) aiBank[team]));
            return;
        }
        final String why = seat >= startName.length || startName[seat] == null
                ? "this map has no Player_" + (seat + 1) + "_Start"
                : startName[seat] + " is only "
                        + String.format(Locale.US, "%.2f",
                                (float) Math.hypot(startX[seat] - px, startZ[seat] - pz))
                        + " from the player's base";

        // How far the map actually reaches. The scene is not a fixed square:
        // one cell is 2/max(w, h) render units, so a 585x635 map spans
        // -0.92..0.92 in x and -1..1 in z. Placing a base on a guessed 0.42 ring
        // put it in the map's lap on a small level and off the ground on a big
        // one, so the ring follows the heightmap.
        final float hx = aiHalfX();
        final float hz = aiHalfZ();
        float bestX = clampWorldX(-px), bestZ = clampWorldZ(-pz);
        float bestScore = -1e9f;
        int wet = 0, crowded = 0;
        for (int k = 0; k < 24; ++k) {
            final double a = k * (6.2832 / 24.0);
            final float r = k % 2 == 0 ? 0.66f : 0.50f;
            final float x = clampWorldX((float) (Math.cos(a) * r * hx));
            final float z = clampWorldZ((float) (Math.sin(a) * r * hz));
            // Water and crowds are penalties rather than vetoes. A heightmap
            // whose water plane cannot be trusted (see waterUsable) would
            // otherwise rule out every point on the map and drop the base on
            // the player's doorstep, which is exactly what it did the first
            // time this ran.
            float score = (float) Math.hypot(x - px, z - pz);
            if (aiWet(x, z)) { ++wet; score -= 100f; }
            final float clear = aiClearance(x, z);
            if (clear < 0.035f) { ++crowded; score -= 40f * (1f - clear / 0.035f); }
            // Two computers on one map should not build on top of each other.
            for (int o = 0; o < 3; ++o) {
                if (o == team || !aiOn[o]) continue;
                score -= Math.max(0f, 0.30f - (float) Math.hypot(x - aiBaseX[o], z - aiBaseZ[o]));
            }
            if (score > bestScore) {
                bestScore = score;
                bestX = x;
                bestZ = z;
            }
        }
        aiBaseX[team] = bestX;
        aiBaseZ[team] = bestZ;
        Log.i("ra3port", String.format(Locale.US,
                "ai %s base at %.3f,%.3f (%s from player base %.3f,%.3f; %d wet, %d crowded,"
                        + " map %.2fx%.2f; %s), bank %d",
                AI_SIDE_LABEL[team], bestX, bestZ,
                String.format(Locale.US, "%.3f", bestScore), px, pz,
                wet, crowded, hx, hz, why, (int) aiBank[team]));
    }

    /** How many computer seats are open, i.e. the seat number of the last one. */
    private int aiSeatsOpened() {
        int n = 0;
        for (int t = 0; t < 3; ++t) if (aiOn[t]) ++n;
        return n;
    }

    /** Half-extent of the drawn map on x: one cell is 2/max(w, h) render units. */
    private float aiHalfX() {
        final int w = gridWidth, ht = gridHeight;
        final float m = Math.max(w, ht);
        return m <= 0 ? 0.5f : w / m;
    }

    private float aiHalfZ() {
        final int w = gridWidth, ht = gridHeight;
        final float m = Math.max(w, ht);
        return m <= 0 ? 0.5f : ht / m;
    }

    /** Keeps a point on the drawn map, with a margin so a base is not on the rim. */
    private float clampWorldX(float v) {
        final float lim = aiHalfX() * 0.92f;
        return Math.max(-lim, Math.min(lim, v));
    }

    private float clampWorldZ(float v) {
        final float lim = aiHalfZ() * 0.92f;
        return Math.max(-lim, Math.min(lim, v));
    }

    /**
     * Whether the map's water plane can be believed.
     *
     * <p>The level comes from the water chunk and is clamped to the lowest
     * placed object - but only when the map placed objects at all. On a level
     * with nothing preplaced (a build-your-base tutorial) the raw canal height
     * survives, and it can sit above almost every cell; treating that as a sea
     * turned every candidate base site into "wet" and the computer built in the
     * middle of the player's start position. So the plane is sampled once: if
     * most of the map reads as underwater, the reading is the problem, not the
     * map.
     */
    private boolean waterUsable() {
        if (aiWaterOk >= 0) return aiWaterOk == 1;
        final short[] h = heights;
        final int w = gridWidth, ht = gridHeight;
        if (h == null || w < 2 || ht < 2 || !waterEnabled || waterLevel < 0) {
            aiWaterOk = 0;
            return false;
        }
        final float surface = mapY(waterLevel);
        int under = 0, seen = 0;
        final int stride = Math.max(1, (w * ht) / 4096);
        for (int i = 0; i < h.length; i += stride) {
            ++seen;
            if (mapY(h[i] & 0xffff) < surface) ++under;
        }
        aiWaterOk = (seen > 0 && under * 2 < seen) ? 1 : 0;
        if (aiWaterOk == 0) {
            Log.i("ra3port", "water plane ignored for placement: " + under + "/" + seen
                    + " cells would be underwater");
        }
        return aiWaterOk == 1;
    }

    /** True where the ground is under the water plane, so nothing can stand there. */
    private boolean aiWet(float x, float z) {
        final short[] h = heights;
        final int w = gridWidth, ht = gridHeight;
        if (h == null || w < 2 || ht < 2 || h.length < w * ht) return false;
        if (!waterUsable()) return false;
        final float half = Math.max(w, ht) / 2f;
        int gx = Math.round(x * half + w / 2f);
        int gy = Math.round(z * half + ht / 2f);
        gx = Math.max(0, Math.min(w - 1, gx));
        gy = Math.max(0, Math.min(ht - 1, gy));
        // Deep enough to be water, not merely "not above it". The tutorial
        // map's plaza sits *exactly* at the declared water height, so the old
        // "< surface + 0.004" made the whole base a lake: every structure order
        // in the middle of the city was refused as an amphibious assault.
        return mapY(waterLevel) - mapY(h[gy * w + gx] & 0xffff) > 0.0016f;
    }

    /** Distance from a point to the nearest spot this or another computer reserved. */
    private float aiReservedClearance(float x, float z) {
        float best = 9f;
        for (int i = 0; i < aiReserved.size(); ++i) {
            final float[] p = aiReserved.get(i);
            final float d = (float) Math.hypot(p[0] - x, p[1] - z);
            if (d < best) best = d;
        }
        return best;
    }

    /** Distance from a point to the nearest standing structure of any side. */
    private float aiClearance(float x, float z) {
        float best = 9f;
        if (instanceData == null || unitStructure == null) return best;
        for (int i = 0; i < instanceCount; ++i) {
            if (unitDead[i] || unitHp[i] <= 0f || !unitStructure[i]) continue;
            final float dx = instanceData[i * 5 + 1] - x;
            final float dz = instanceData[i * 5 + 3] - z;
            final float d = (float) Math.sqrt(dx * dx + dz * dz);
            if (d < best) best = d;
        }
        return best;
    }

    /** Role of a type in the build order, or -1 for things a base does not plan. */
    private static int aiRole(String type) {
        if (type == null) return -1;
        final String t = type.toLowerCase(Locale.US);
        if (GameData.isConstructionYard(t) || t.endsWith("crane")) return AI_YARD;
        if (t.contains("powerplant")) return AI_POWER;
        if (t.contains("refinery")) return AI_REFINERY;
        if (t.contains("barracks")) return AI_BARRACKS;
        if (t.contains("warfactory")) return AI_FACTORY;
        if (t.contains("basedefense")) return AI_DEFENSE;
        return -1;
    }

    /** Centre of the first live structure this side owns in that role. */
    private float[] aiStructureSpot(int team, int role) {
        for (int i = 0; i < instanceCount; ++i) {
            if (unitDead[i] || unitHp[i] <= 0f || unitTeam[i] != team) continue;
            if (unitStructure == null || !unitStructure[i]) continue;
            if (aiRole(unitTypeName(i)) != role) continue;
            return new float[]{instanceData[i * 5 + 1], instanceData[i * 5 + 3]};
        }
        return null;
    }

    /** How many of a role this side still holds; dead buildings do not count. */
    private int aiCount(int team, int role) {
        int n = 0;
        for (int i = 0; i < instanceCount; ++i) {
            if (unitDead[i] || unitHp[i] <= 0f || unitTeam[i] != team) continue;
            if (unitStructure == null || !unitStructure[i]) continue;
            if (aiRole(unitTypeName(i)) == role) ++n;
        }
        return n;
    }

    /** How many of a role stand within {@code radius} of a point. */
    private int aiCountNear(int team, int role, float x, float z, float radius) {
        final float r2 = radius * radius;
        int n = 0;
        for (int i = 0; i < instanceCount; ++i) {
            if (unitDead[i] || unitHp[i] <= 0f || unitTeam[i] != team) continue;
            if (unitStructure == null || !unitStructure[i]) continue;
            if (aiRole(unitTypeName(i)) != role) continue;
            final float dx = instanceData[i * 5 + 1] - x;
            final float dz = instanceData[i * 5 + 3] - z;
            if (dx * dx + dz * dz <= r2) ++n;
        }
        return n;
    }

    /** Field units this side has, ignoring buildings. */
    private int aiFieldUnits(int team) {
        int n = 0;
        for (int i = 0; i < instanceCount; ++i) {
            if (unitDead[i] || unitHp[i] <= 0f || unitTeam[i] != team) continue;
            if (unitStructure != null && unitStructure[i]) continue;
            // A truck is income, not a soldier: counting it here would put it
            // in a wave and stop the base short of the army it wanted.
            if (isMinerType(unitTypeName(i))) continue;
            ++n;
        }
        return n;
    }

    /** True when the computer's own grid is over-drawn, so production crawls. */
    private boolean aiBrownout(int team) {
        final int[] grid = powerOf(team);
        return grid[1] > grid[0];
    }

    /** One tick per second per computer: income, one build, and the occasional push. */
    private void stepAi(float dt) {
        if (matchResult != 0 || unitHp == null) return;
        for (int t = 0; t < 3; ++t) {
            if (!aiOn[t]) continue;
            aiThinkClock[t] += 1;
            if (aiThinkClock[t] < AI_TICK_TICKS) continue;
            aiThinkClock[t] = 0;
            // The AI still reasons in seconds internally; what changed is only
            // when it is allowed to run, so income and cooldowns keep their
            // old meaning.
            aiThink(t, AI_TICK_TICKS * TICK_SECONDS);
        }
    }

    private void aiThink(int team, float dt) {
        // The floor income plus the drip from each refinery. The real money is
        // hauled in by the trucks: updateHarvester banks into aiBank for any
        // instance that is not the player's, so a miner on the road is now
        // worth killing and an ore field is worth taking.
        final int refs = aiCount(team, AI_REFINERY);
        aiBank[team] += (AI_BASE_INCOME + AI_REFINERY_INCOME * refs) * dt;

        // A raid, noticed two ways. Something hostile standing in the ring is
        // the obvious one; the other is a building that just lost hit points,
        // which is what catches a player who parks tanks just outside the ring
        // and shells the yard from there. Damage is the only thing a base can
        // be certain to feel, so it is the one both paths end in.
        aiRaidHeat[team] = Math.max(0f, aiRaidHeat[team] - dt);
        final int raiders = aiHostilesInYard(team);
        if (raiders > 0) {
            aiRaidHeat[team] = AI_RAID_MEMORY;
            aiAlarmX[team] = aiBaseX[team];
            aiAlarmZ[team] = aiBaseZ[team];
            aiAlarmSet[team] = true;
        }
        if (aiScanDamage(team)) aiRaidHeat[team] = AI_RAID_MEMORY;
        final boolean raided = aiRaidHeat[team] > 0f;
        if (raided != aiRaidOn[team]) {
            aiRaidOn[team] = raided;
            Log.i("ra3port", "ai " + AI_SIDE_LABEL[team] + (raided
                    ? ": base under attack, calling the army home"
                    : ": the raid is over, back to the plan"));
            // Only the player's own base gets an EVA alert; hearing the enemy
            // announce their own raid would be wrong and confusing.
            if (raided && team == playerTeam) playEva(team, "baseundattack");
            if (!raided) {
                // Forget the alarm with the raid: the next one may land on the
                // other side of the map, and the once-per-raid logs have to be
                // allowed to speak again.
                aiAlarmSet[team] = false;
                aiHitLogged[team] = false;
                aiYardLogged[team] = false;
                aiGarrisonLogged[team] = false;
            }
        }

        // One line every thirteen seconds: the only way to tell "waiting for
        // an army" from "waiting for nothing" from a logcat.
        aiStatusClock[team] += dt;
        if (aiStatusClock[team] >= 13f) {
            aiStatusClock[team] = 0f;
            int buildings = 0;
            for (int i = 0; i < instanceCount; ++i) {
                if (unitDead[i] || unitHp[i] <= 0f || unitTeam[i] != team) continue;
                if (unitStructure != null && unitStructure[i]) ++buildings;
            }
            Log.i("ra3port", String.format(Locale.US,
                    "ai %s: %d units (%d in the yard), %d miners, %d buildings, %d base(s),"
                            + " bank %d, mined %d, %s, push clock %.0f/%.0f",
                    AI_SIDE_LABEL[team], aiFieldUnits(team), aiHomeCount(team),
                    aiMinerCount(team), buildings,
                    1 + aiOutpostCount(team),
                    (int) aiBank[team], (int) aiMined[team],
                    raided ? "under attack"
                            : (aiRegroupClock[team] > 0f
                                    ? String.format(Locale.US, "regrouping %.0fs",
                                            aiRegroupClock[team])
                                    : "quiet"),
                    aiWaveClock[team],
                    aiPushed[team] ? AI_WAVE_GAP : AI_WAVE_FIRST));
        }

        // The push clock runs whether or not the base is busy. It used to tick
        // only between orders, and a base that queued the next building on the
        // same second it finished the last one never accumulated the 70 seconds
        // a first attack needs - it built a whole town and never left it.
        aiWaveClock[team] += dt;
        aiRaidClock[team] += dt;
        if (aiRegroupClock[team] > 0f) {
            aiRegroupClock[team] = Math.max(0f, aiRegroupClock[team] - dt);
        }
        if (raided) {
            // A base that is being shot at pulls, it does not push. The two
            // cannot run together: a push would send the same men out of the
            // gate they are walking in through, one order after the next.
            if (aiRaidClock[team] >= AI_RECALL_GAP) {
                aiRaidClock[team] = 0f;
                // A two-man probe is what a garrison is for. Pulling a whole
                // column off the map to answer it hands the player the field
                // for nothing, so the yard answers this one itself whenever it
                // is holding enough men to outnumber the raiders.
                final int home = aiHomeCount(team);
                if (raiders > 0 && home >= raiders + 2) {
                    if (!aiGarrisonLogged[team]) {
                        aiGarrisonLogged[team] = true;
                        Log.i("ra3port", String.format(Locale.US,
                                "ai %s: %d raiders against %d men in the yard -"
                                        + " the garrison takes it, the column stays out",
                                AI_SIDE_LABEL[team], raiders, home));
                    }
                } else {
                    aiGarrisonLogged[team] = false;
                    aiDefend(team, raiders);
                }
            }
        } else {
            // Before asking for a new push: check the one that is already out.
            // A wave can be beaten without the base ever being touched, and
            // nothing else in the AI ever looks at a man once he is sent.
            aiFallingBack(team);
            maybePush(team);
        }

        // One order at a time, exactly like the sidebar: finish, then choose.
        if (aiJob[team] != null) {
            aiJobLeft[team] -= dt * (aiBrownout(team) ? 0.6f : 1f);
            if (aiJobLeft[team] > 0f) return;
            final String done = aiJob[team];
            aiJob[team] = null;
            aiPlace(team, done);
            return;
        }

        // A map can ship a base of its own (the Leningrad canals come with a
        // Japanese one). Inheriting it is the whole point of the seat, so the
        // build order grows from that yard rather than from a spot chosen on the
        // other side of the map.
        if (!aiAnchored[team] && aiCount(team, AI_YARD) > 0) {
            final float[] yard = aiStructureSpot(team, AI_YARD);
            if (yard != null) {
                aiAnchored[team] = true;
                aiBaseX[team] = yard[0];
                aiBaseZ[team] = yard[1];
                Log.i("ra3port", String.format(Locale.US,
                        "ai %s inherits a base on the map, yard at %.3f,%.3f",
                        AI_SIDE_LABEL[team], yard[0], yard[1]));
            }
        }
        for (int s = 0; s < AI_OUTPOST_MAX; ++s) {
            if (Float.isNaN(aiOutpostX[team][s])) continue;
            if (aiCountNear(team, AI_REFINERY, aiOutpostX[team][s], aiOutpostZ[team][s],
                    AI_OUTPOST_GUARD) > 0) {
                continue;
            }
            // That far refinery is gone. Clearing the slot does two things: the
            // turret line stops sending buildings to a dead field, and the slot
            // is open again, so a base that loses an outpost rebuilds one
            // instead of spending the rest of the match a dump site short.
            Log.i("ra3port", String.format(Locale.US,
                    "ai %s: outpost %d at %.3f,%.3f is gone, that slot is open again",
                    AI_SIDE_LABEL[team], s + 1, aiOutpostX[team][s], aiOutpostZ[team][s]));
            aiOutpostX[team][s] = Float.NaN;
            aiOutpostZ[team][s] = Float.NaN;
        }
        final String type = aiNextOrder(team);
        if (type == null) return;
        final float cost = Math.max(0f, GameData.cost(type));
        if (aiBank[team] < cost) return;
        aiBank[team] -= cost;
        aiSpent[team] += (int) cost;
        aiJob[team] = type;
        final float time = structureType(type)
                ? AI_STRUCT_SECONDS + cost / 1000f * AI_STRUCT_SECONDS_PER_1000
                : Math.max(2f, GameData.buildTime(type));
        aiJobLeft[team] = time;
        Log.i("ra3port", String.format(Locale.US,
                "ai %s orders %s ($%d, %.0f s, bank %d)",
                AI_SIDE_LABEL[team], type, (int) cost, time, (int) aiBank[team]));
    }

    /**
     * The next thing this base wants, or null when it wants nothing it can draw.
     *
     * <p>A role whose model the pack lacks is skipped rather than waited on: a
     * tutorial pack has no war factory, and a base that stops to sulk about it
     * never fields another unit.
     */
    /** Clears every outpost slot, for a map reload or a fresh seat. */
    private void resetOutposts() {
        for (int t = 0; t < 3; ++t) {
            for (int s = 0; s < AI_OUTPOST_MAX; ++s) {
                aiOutpostX[t][s] = Float.NaN;
                aiOutpostZ[t][s] = Float.NaN;
            }
        }
    }

    /** How many far fields this side is working, 0..{@link #AI_OUTPOST_MAX}. */
    private int aiOutpostCount(int team) {
        int n = 0;
        for (int s = 0; s < AI_OUTPOST_MAX; ++s) {
            if (!Float.isNaN(aiOutpostX[team][s])) ++n;
        }
        return n;
    }

    /** First unused outpost slot, or -1 when the side already runs all three. */
    private int aiOutpostFree(int team) {
        for (int s = 0; s < AI_OUTPOST_MAX; ++s) {
            if (Float.isNaN(aiOutpostX[team][s])) return s;
        }
        return -1;
    }

    /**
     * True while a field this side already took is still short of its pair of
     * turrets.
     *
     * <p>Expansion waits on this. A forward refinery pays nothing while a
     * raider parks next to it, and the second field would compete for the same
     * credits as the guns that make the first one earn - so the side finishes
     * arming what it has before it opens the next thing it cannot defend.
     */
    private boolean aiOutpostsUnderGunned(int team) {
        for (int s = 0; s < AI_OUTPOST_MAX; ++s) {
            if (Float.isNaN(aiOutpostX[team][s])) continue;
            if (aiCountNear(team, AI_DEFENSE, aiOutpostX[team][s], aiOutpostZ[team][s],
                    AI_OUTPOST_GUARD) < 2) {
                return true;
            }
        }
        return false;
    }

    private String aiNextOrder(int team) {
        // A new decision supersedes any spot the last one asked for. Without
        // this, a plan that was never paid for would leave its coordinates
        // behind and the next unit would be stood down at a far ore field.
        aiOrderX[team] = Float.NaN;
        aiOrderZ[team] = Float.NaN;
        if (aiCount(team, AI_YARD) == 0) {
            final String yard = aiStructFor(team, "constructionyard", "crane");
            if (yard == null) {
                if (!aiNoYard[team]) {
                    aiNoYard[team] = true;
                    Log.w("ra3port", "ai " + AI_SIDE_LABEL[team]
                            + ": this pack carries no construction yard at all,"
                            + " staying a raiding force");
                }
                return null;
            }
            return yard;
        }
        if (aiCount(team, AI_POWER) == 0) {
            final String p = aiStructFor(team, "powerplant");
            if (p != null) return p;
        }
        if (aiCount(team, AI_REFINERY) == 0) {
            final String r = aiStructFor(team, "refinery");
            if (r != null) return r;
        }
        if (aiCount(team, AI_BARRACKS) == 0) {
            final String b = aiStructFor(team, "barracks", "barracksegg");
            if (b != null) return b;
        }
        if (aiCount(team, AI_FACTORY) == 0) {
            final String f = aiStructFor(team, "warfactory");
            if (f != null) return f;
        }
        // A refinery with no truck is a drip; one with a truck is an economy.
        // One hauler before the first army - a single $500 order that turns the
        // refinery into a real income - and the second once six men are up.
        // An outpost is worth one more truck than that: standing a refinery on
        // a far field and never sending a truck to it is a building, not an
        // expansion (V81). Three of them are worth three, which is also what
        // keeps a wide base's ore moving instead of queueing at one dump.
        if (aiCount(team, AI_REFINERY) > 0) {
            final int want = (aiFieldUnits(team) >= AI_EARLY_ARMY ? 2 : 1)
                    + aiOutpostCount(team);
            if (aiMinerCount(team) < want) {
                final String m = aiMinerFor(team);
                if (m != null) return m;
            }
        }
        // An army before any more buildings. The opening squad is not a reserve:
        // it is three men standing where they were dropped, and they are usually
        // gone by the time the first refinery finishes. A base that kept buying
        // structures - a second refinery, two turrets - reached the end of its
        // shopping list with nothing to march, and the match sat there.
        if (aiFieldUnits(team) < AI_EARLY_ARMY && aiCount(team, AI_BARRACKS) > 0) {
            final String u = aiNextUnit(team);
            if (u != null) return u;
        }
        // Brown-out repair, then a second refinery (which is the expansion: one
        // more income stream and one more thing to defend), then a turret.
        if (aiBrownout(team) && aiCount(team, AI_POWER) < 3) {
            final String p = aiStructFor(team, "powerplant");
            if (p != null) return p;
        }
        // A raid is an argument for a gun on the wall before a second refinery:
        // a refinery pays over minutes, a turret is what keeps the third raid
        // from being the last one. Only while the shooting lasts, so a quiet
        // base goes back to building an economy.
        if (aiRaidHeat[team] > 0f && aiCount(team, AI_DEFENSE) < 2) {
            final String d = aiStructFor(team, "basedefenseground");
            if (d != null) return d;
        }
        if (aiCount(team, AI_REFINERY) < 2) {
            final String r = aiStructFor(team, "refinery");
            if (r != null) return r;
        }
        if (aiCount(team, AI_DEFENSE) < 2) {
            final String d = aiStructFor(team, "basedefenseground");
            if (d != null) return d;
        }
        // Expansion, once the home economy is complete: a refinery at a far
        // field. Only proposed when it can be paid for with a margin, because
        // this order sits in front of the unit line - a base that wanted a
        // refinery it could not afford would stop buying army entirely while it
        // saved, which is how a computer "stops playing" halfway through.
        //
        // Up to three of these, one at a time and only while every field
        // already taken is armed (V94). The home field runs dry and the trucks
        // walk further every trip, so a side that stopped at one forward dump
        // watched its income shrink for the rest of the match.
        final int outpostSlot = aiOutpostFree(team);
        if (aiCount(team, AI_REFINERY) >= 2 && outpostSlot >= 0
                && !aiOutpostsUnderGunned(team)) {
            final String r = aiStructFor(team, "refinery");
            if (r != null && aiBank[team] >= GameData.cost(r) + 600f) {
                final int field = aiExpandField(team);
                if (field >= 0) {
                    final float[] p = oreNodes.get(field);
                    // Off the node by one building step, on the home side: a
                    // refinery standing on the ore would bury the field it is
                    // there to work, and the truck has to reach the node.
                    float dx = aiBaseX[team] - p[0], dz = aiBaseZ[team] - p[1];
                    final float d = (float) Math.hypot(dx, dz);
                    if (d < 1e-3f) { dx = 0f; dz = 1f; } else { dx /= d; dz /= d; }
                    aiOrderX[team] = clampWorldX(p[0] + dx * 0.06f);
                    aiOrderZ[team] = clampWorldZ(p[1] + dz * 0.06f);
                    Log.i("ra3port", String.format(Locale.US,
                            "ai %s plans expansion %d of %d: ore node %d at %.3f,%.3f still"
                                    + " holds %.0f, no refinery within %.2f",
                            AI_SIDE_LABEL[team], outpostSlot + 1, AI_OUTPOST_MAX, field,
                            p[0], p[1], oreReserve[field], AI_FIELD_REACH));
                    return r;
                }
            }
        }
        // Guns for the outposts. Each is a long way from the yard and gets no
        // garrison, so the two turrets by the refinery are what it has; without
        // them a single raider parks next to the far field and the expansion
        // pays the player back. Slots are served in order, so the first field
        // taken is the first one armed.
        for (int s = 0; s < AI_OUTPOST_MAX; ++s) {
            if (Float.isNaN(aiOutpostX[team][s])) continue;
            if (aiCountNear(team, AI_DEFENSE, aiOutpostX[team][s], aiOutpostZ[team][s],
                    AI_OUTPOST_GUARD) >= 2) {
                continue;
            }
            final String d = aiStructFor(team, "basedefenseground");
            if (d != null && aiBank[team] >= GameData.cost(d) + 400f) {
                aiOrderX[team] = clampWorldX(aiOutpostX[team][s] + 0.035f);
                aiOrderZ[team] = clampWorldZ(aiOutpostZ[team][s] + 0.035f);
                return d;
            }
            break;
        }
        return aiNextUnit(team);
    }

    /**
     * A building of this role, preferring the computer's own faction.
     *
     * <p>A match here loads exactly one model pack - whichever the map shipped
     * with - and a campaign pack carries its own army's buildings, not all
     * three. On the Leningrad canals the pack is Soviet, so an Allied computer
     * has no Allied construction yard to place. Rather than sit in a corner and
     * sulk, it borrows the architecture that is actually in the file: the mesh
     * is a stand-in, and the team tint (see {@code ModelPass.setTeamTint}) is
     * what says whose it is. The substitution is logged once per side.
     */
    private String aiStructFor(int team, String... suffixes) {
        for (int pass = 0; pass < 3; ++pass) {
            final int side = (team + pass) % 3;
            for (int i = 0; i < suffixes.length; ++i) {
                final String type = AI_SIDE[side] + suffixes[i];
                if (!hasMesh(type)) continue;
                if (side != team && !aiBorrowLogged[team]) {
                    aiBorrowLogged[team] = true;
                    Log.i("ra3port", "ai " + AI_SIDE_LABEL[team] + ": no "
                            + AI_SIDE_LABEL[team] + " " + suffixes[0] + " in this pack, using "
                            + AI_SIDE_LABEL[side] + "'s (drawn in the enemy colour)");
                }
                return type;
            }
        }
        return null;
    }

    /**
     * One field unit, rotated through what this side can actually make.
     *
     * <p>Cheapest-first would spam riflemen forever and never show a tank, so
     * the picker keeps a cursor over the roster and takes the next affordable
     * entry. Aircraft and ships are left out: this port's units walk.
     */
    private String aiNextUnit(int team) {
        if (aiFieldUnits(team) >= AI_UNIT_CAP) return null;
        final String[] roster = aiRoster(team);
        for (int pass = 0; pass < roster.length; ++pass) {
            final int at = (aiCycle[team] + pass) % roster.length;
            final String type = roster[at];
            final float cost = GameData.cost(type);
            if (cost <= 0f || cost > aiBank[team]) continue;
            aiCycle[team] = (at + 1) % roster.length;
            return type;
        }
        return null;
    }

    /**
     * The hauler this side can field, or null when the pack carries none.
     *
     * <p>Resolved once per map: gamedata has one truck per faction
     * ({@code alliedminer}, {@code sovietminer}, {@code japanminer}) and a
     * campaign pack usually ships only its own. The other two are tried in
     * turn, the same way {@link #aiStructFor} borrows architecture - the mesh
     * is a stand-in and the team tint says whose it is.
     */
    private String aiMinerFor(int team) {
        if (aiMinerProbed[team]) return aiMinerType[team];
        aiMinerProbed[team] = true;
        for (int pass = 0; pass < 3; ++pass) {
            final int side = (team + pass) % 3;
            for (GameData.Row r : GameData.buildList(AI_SIDE[side])) {
                if (r.cost <= 0f || !isMinerType(r.type) || !hasMesh(r.type)) continue;
                if (!("vehicle".equals(r.kind) || "infantry".equals(r.kind))) continue;
                aiMinerType[team] = r.type;
                Log.i("ra3port", "ai " + AI_SIDE_LABEL[team] + " mines with " + r.type
                        + (side == team ? "" : " (borrowed from " + AI_SIDE_LABEL[side] + ")"));
                return r.type;
            }
        }
        Log.i("ra3port", "ai " + AI_SIDE_LABEL[team]
                + ": this pack ships no miner model, income stays a drip");
        return null;
    }

    /** Live trucks of this side. */
    private int aiMinerCount(int team) {
        int n = 0;
        for (int i = 0; i < instanceCount; ++i) {
            if (unitDead[i] || unitHp[i] <= 0f || unitTeam[i] != team) continue;
            if (isMinerType(unitTypeName(i))) ++n;
        }
        return n;
    }

    /**
     * Field units standing in the yard. The number the garrison rule works on
     * and the one worth printing: a base with 9 units and 0 at home is a base
     * about to be walked into.
     */
    private int aiHomeCount(int team) {
        final float bx = aiBaseX[team], bz = aiBaseZ[team];
        final float r2 = AI_HOME_RADIUS * AI_HOME_RADIUS;
        int n = 0;
        for (int i = 0; i < instanceCount; ++i) {
            if (unitDead[i] || unitHp[i] <= 0f || unitTeam[i] != team) continue;
            if (unitStructure != null && unitStructure[i]) continue;
            if (isMinerType(unitTypeName(i))) continue;
            final float dx = instanceData[i * 5 + 1] - bx;
            final float dz = instanceData[i * 5 + 3] - bz;
            if (dx * dx + dz * dz <= r2) ++n;
        }
        return n;
    }

    /**
     * Field units this side can draw, its own roster first and the other two
     * factions' after it - one pack per match again: a Soviet pack has no
     * Allied tank in it, and a computer with no army at all is not an opponent.
     * The roster is built once per side and reused; a single pack cannot change
     * mid-match.
     */
    private String[] aiRoster(int team) {
        if (aiRosterCache[team] != null) return aiRosterCache[team];
        final java.util.ArrayList<String> out = new java.util.ArrayList<>();
        for (int pass = 0; pass < 3; ++pass) {
            final int side = (team + pass) % 3;
            for (GameData.Row r : GameData.buildList(AI_SIDE[side])) {
                if (!("infantry".equals(r.kind) || "vehicle".equals(r.kind))) continue;
                if (r.cost <= 0f || !hasMesh(r.type)) continue;
                // A truck is bought by name, not drawn from the roster: it
                // should never turn up in a wave (see aiMinerFor).
                if (isMinerType(r.type)) continue;
                if (out.contains(r.type)) continue;
                out.add(r.type);
            }
        }
        aiRosterCache[team] = out.toArray(new String[0]);
        Log.i("ra3port", "ai " + AI_SIDE_LABEL[team] + " roster: " + out.size()
                + " types this pack can field ("
                + (out.isEmpty() ? "none" : out.get(0) + " .. " + out.get(out.size() - 1)) + ")");
        return aiRosterCache[team];
    }

    /**
     * Stands a finished building down, clear of what is already there.
     *
     * <p>The spot walks a golden-angle spiral out from a centre and takes the
     * first ring position with room; the model's own radius is added by
     * {@link #spawnUnit}, so two neighbouring buildings do not intersect.
     *
     * <p>The centre is the base - unless {@link #aiNextOrder} asked for this
     * order by name, which is how the expansion refinery and the outpost's
     * turret end up at a far ore field instead of in the home yard (V81).
     */
    private void aiPlace(int team, String type) {
        float bx = aiBaseX[team], bz = aiBaseZ[team];
        // The order remembered a spot, or the spot is the base spiral. Read it
        // before clearing: a truck is placed by its dump, not by this point.
        final boolean forward = !Float.isNaN(aiOrderX[team]);
        if (forward) {
            bx = aiOrderX[team];
            bz = aiOrderZ[team];
        }
        aiOrderX[team] = Float.NaN;
        aiOrderZ[team] = Float.NaN;
        // A truck parks beside the dump it unloads into, not on the building
        // spiral: the ore run starts and ends there, and a hauler inside the
        // base wall means a slow first trip.
        if (isMinerType(type)) {
            float x = bx, z = bz;
            final int ref = aiMinerDump(team);
            if (ref >= 0) {
                final float[] p = refineries.get(ref);
                // Between the dump and the base, one building radius clear of
                // the refinery so the truck does not start inside its wall.
                float dx = bx - p[0], dz = bz - p[1];
                final float d = (float) Math.sqrt(dx * dx + dz * dz);
                if (d < 1e-3f) { dx = 0f; dz = 1f; } else { dx /= d; dz /= d; }
                x = clampWorldX(p[0] + dx * 0.05f);
                z = clampWorldZ(p[1] + dz * 0.05f);
            }
            requestSpawnAt(type, team, x, z);
            Log.i("ra3port", String.format(Locale.US,
                    "ai %s placed a miner at %.3f,%.3f (refinery %d, bank %d)",
                    AI_SIDE_LABEL[team], x, z, ref, (int) aiBank[team]));
            return;
        }
        float x = bx, z = bz;
        float bestClear = -1f;
        float bestScore = -1e9f;
        for (int k = 0; k < 16; ++k) {
            final int step = aiPlaced[team] + k;
            final double a = step * 2.399;
            final float r = 0.030f + 0.016f * (step % 5);
            final float cx = clampWorldX(bx + (float) Math.cos(a) * r);
            final float cz = clampWorldZ(bz + (float) Math.sin(a) * r);
            // Against what stands there and against what was already ordered
            // but has not finished landing: a delivery is offset by the model's
            // own radius, so two orders would otherwise pick the same best slot
            // and end up as one building inside another.
            final float clear = Math.min(0.06f, Math.min(aiClearance(cx, cz),
                    aiReservedClearance(cx, cz)));
            float score = clear * 10f;
            if (aiWet(cx, cz)) score -= 5f;
            if (clear > 0.028f) { score += 10f; }
            if (score > bestScore) {
                bestScore = score;
                bestClear = clear;
                x = cx;
                z = cz;
            }
        }
        aiReserved.add(new float[]{x, z});
        ++aiPlaced[team];
        requestSpawnAt(type, team, x, z);
        // A refinery put down away from the base is an outpost: it is the dump
        // that makes the far field a round trip instead of a march, and its
        // position is what later turret orders and the alarm use. It takes the
        // lowest free slot, so a field that was lost is refilled by the next
        // expansion rather than growing the list.
        if (forward && aiRole(type) == AI_REFINERY) {
            final int slot = aiOutpostFree(team);
            if (slot >= 0) {
                aiOutpostX[team][slot] = x;
                aiOutpostZ[team][slot] = z;
                Log.i("ra3port", String.format(Locale.US,
                        "ai %s expands: outpost %d of %d refinery stood at %.3f,%.3f,"
                                + " %.3f from the base, to work the field out there",
                        AI_SIDE_LABEL[team], slot + 1, AI_OUTPOST_MAX, x, z,
                        (float) Math.hypot(x - aiBaseX[team], z - aiBaseZ[team])));
            }
        }
        Log.i("ra3port", String.format(Locale.US,
                "ai %s placed %s at %.3f,%.3f (clearance %.3f, bank %d, spent %d)",
                AI_SIDE_LABEL[team], type, x, z, bestClear,
                (int) aiBank[team], aiSpent[team]));
    }

    /** Friendlies of this side standing within {@code radius} of a point. */
    private int aiFriendsAt(int team, float x, float z, float radius) {
        final float r2 = radius * radius;
        int n = 0;
        for (int i = 0; i < instanceCount; ++i) {
            if (unitDead[i] || unitHp[i] <= 0f || unitTeam[i] != team) continue;
            if (unitStructure != null && unitStructure[i]) continue;
            if (aiDist2(i, x, z) <= r2) ++n;
        }
        return n;
    }

    /**
     * Watches the wave that is already out and pulls back what is left of it.
     *
     * <p>A push is a one-way order (V84): {@link #maybePush} marks a man as
     * sent and nothing ever looked at him again, so a squad that ran into a
     * player who was ready for it kept walking until it was dead. Two things
     * happen here, and both of them are about not donating experience:
     *
     * <p>1. A wounded man alone in the fight walks home. "Wounded" alone is
     * not enough - a hurt man standing shoulder to shoulder with five others
     * is still winning - so the local head count decides: hostiles within
     * {@link #AI_WOUND_ODDS} of him against friends within the same circle.
     * Outnumbered and below {@link #AI_WOUND_HP}, he leaves. He keeps
     * {@code aiRetreat} until he is back in the yard, which is what stops the
     * next push from picking him up halfway.
     *
     * <p>2. A wave that has shrunk to {@link #AI_ROUT_SHARE} of its own peak
     * is broken, whatever the survivors think. They are all ordered home and
     * the base is given {@link #AI_REGROUP} seconds before it forms the next
     * one - a squad of two is not a wave, and sending it out alone is how the
     * army ends up dying in instalments.
     */
    private void aiFallingBack(int team) {
        final float bx = aiBaseX[team], bz = aiBaseZ[team];
        final float r2 = AI_HOME_RADIUS * AI_HOME_RADIUS;
        int out = 0;
        for (int i = 0; i < instanceCount; ++i) {
            if (unitDead[i] || unitHp[i] <= 0f || unitTeam[i] != team) continue;
            if (unitStructure != null && unitStructure[i]) continue;
            if (isMinerType(unitTypeName(i))) continue;
            final float x = instanceData[i * 5 + 1];
            final float z = instanceData[i * 5 + 3];
            final float dx = x - bx, dz = z - bz;
            if (dx * dx + dz * dz <= r2) {
                // Back in the yard: he is not running any more, and the next
                // wave may take him again - that is what retreating is for.
                aiRetreat.clear(i);
                continue;
            }
            if (!aiSent.get(i)) continue;
            if (unitMove == null || !unitMove[i]) continue;
            ++out;
            if (aiRetreat.get(i)) continue;
            if (unitHp[i] > unitHpMax[i] * AI_WOUND_HP) continue;
            final int friends = aiFriendsAt(team, x, z, AI_WOUND_ODDS);
            final int foes = aiThreatAt(team, x, z, AI_WOUND_ODDS);
            if (friends - 1 >= foes) continue;
            clearPath(i);
            final double a = i * 0.7;
            appendWaypoint(i,
                    clampWorldX(bx + (float) Math.cos(a) * AI_HOME_RADIUS * 0.6f),
                    clampWorldZ(bz + (float) Math.sin(a) * AI_HOME_RADIUS * 0.6f));
            aiRetreat.set(i);
            aiSent.clear(i);
            Log.i("ra3port", String.format(Locale.US,
                    "ai %s: %s is down to %d/%d at %.3f,%.3f, %d against %d -"
                            + " falling back",
                    AI_SIDE_LABEL[team], unitTypeName(i),
                    Math.round(unitHp[i]), Math.round(unitHpMax[i]), x, z,
                    foes, friends - 1));
        }
        aiWaveAlive[team] = out;
        if (out > aiWavePeak[team]) aiWavePeak[team] = out;
        // Integer comparison on purpose: a float share read as "0.4 of seven"
        // is 2.8 men, and rounding that either way decides a fight.
        if (aiWavePeak[team] >= AI_ROUT_FROM && out * 5 <= aiWavePeak[team] * 2) {
            aiRout(team);
        }
    }

    /** Everyone still out walks home; the next push waits {@link #AI_REGROUP}. */
    private void aiRout(int team) {
        final int peak = aiWavePeak[team];
        final float bx = aiBaseX[team], bz = aiBaseZ[team];
        final float r2 = AI_HOME_RADIUS * AI_HOME_RADIUS;
        int sent = 0;
        for (int i = 0; i < instanceCount; ++i) {
            if (unitDead[i] || unitHp[i] <= 0f || unitTeam[i] != team) continue;
            if (unitStructure != null && unitStructure[i]) continue;
            if (isMinerType(unitTypeName(i))) continue;
            if (!aiSent.get(i)) continue;
            if (unitMove == null || !unitMove[i]) continue;
            final float dx = instanceData[i * 5 + 1] - bx;
            final float dz = instanceData[i * 5 + 3] - bz;
            if (dx * dx + dz * dz <= r2) { aiSent.clear(i); continue; }
            clearPath(i);
            final double a = sent * 1.1;
            appendWaypoint(i,
                    clampWorldX(bx + (float) Math.cos(a) * AI_HOME_RADIUS * 0.6f),
                    clampWorldZ(bz + (float) Math.sin(a) * AI_HOME_RADIUS * 0.6f));
            aiRetreat.set(i);
            aiSent.clear(i);
            ++sent;
        }
        Log.i("ra3port", String.format(Locale.US,
                "ai %s: the push is broken, %d of %d left standing, %d walking home,"
                        + " regrouping for %.0f s",
                AI_SIDE_LABEL[team], aiWaveAlive[team], peak, sent, AI_REGROUP));
        aiWavePeak[team] = 0;
        aiWaveAlive[team] = 0;
        aiWaveClock[team] = 0f;
        aiRegroupClock[team] = AI_REGROUP;
    }

    /**
     * Sends everyone who has not been sent yet at the nearest thing the player
     * still holds.
     *
     * <p>Combat already makes a unit fire at whatever comes into range, so a
     * push is only a walk: one waypoint each, fanned out around the target so a
     * wave arrives as a line. Units that already went are not re-ordered - a
     * man standing at the enemy wall does not need to be told twice, and
     * re-issuing the order every second would keep resetting the ones who
     * wandered into range on the way.
     */
    private void maybePush(int team) {
        // A base that just lost a wave spends a moment rebuilding it rather
        // than feeding the next three men in one at a time (V84).
        if (aiRegroupClock[team] > 0f) return;
        // The first push waits long enough for the base to exist; after that
        // the gap is shorter, because there is something to defend by then.
        final float gap = aiPushed[team] ? AI_WAVE_GAP : AI_WAVE_FIRST;
        if (aiWaveClock[team] < gap) return;
        final int field = aiFieldUnits(team);
        if (field < AI_WAVE_MIN) return;
        // Men left in the yard. Only once the army is worth splitting - an
        // opening squad of three that leaves one behind never takes anything -
        // and never below the wave minimum, so the push is still a push.
        final int keep = field >= AI_GARRISON_FROM ? AI_GARRISON : 0;
        final int sendable = Math.max(AI_WAVE_MIN, field - keep);
        final float[] target = new float[2];
        if (!aiNearestPlayerTarget(team, target)) {
            if (aiWaveClock[team] > gap + 30f) {
                Log.i("ra3port", "ai " + AI_SIDE_LABEL[team]
                        + ": ready to push but the player has nothing standing to push at");
                aiWaveClock[team] = gap;
            }
            return;
        }
        int sent = 0;
        int still = 0;
        int already = 0;
        int home = 0;
        for (int i = 0; i < instanceCount; ++i) {
            if (unitDead[i] || unitHp[i] <= 0f || unitTeam[i] != team) continue;
            if (unitStructure != null && unitStructure[i]) continue;
            // Trucks stay on the ore run; a wave that drags the economy with it
            // comes home to a dead base.
            if (isMinerType(unitTypeName(i))) continue;
            // Walking home from a fight he lost: not a candidate for this one.
            if (aiRetreat.get(i)) continue;
            if (aiSent.get(i)) { ++already; continue; }
            // A unit without a locomotion clip is scenery that happens to carry
            // a rifle - the tutorial maps are full of them - and ordering it to
            // march would only set a waypoint nothing can walk.
            if (!unitMove[i]) { ++still; continue; }
            // Everything that can march, up to the number this wave is allowed
            // to take: the rest are the garrison.
            if (sent + already >= sendable) { ++home; continue; }
            final double a = sent * 0.8;
            appendWaypoint(i,
                    clampWorldX(target[0] + (float) Math.cos(a) * 0.018f),
                    clampWorldZ(target[1] + (float) Math.sin(a) * 0.018f));
            aiSent.set(i);
            ++sent;
        }
        if (sent == 0) {
            // Nothing new to send. If men are already out, the wave is running
            // and these are the garrison - leave the clock alone rather than
            // burning a whole interval on a base that is holding three men.
            if (already > 0) return;
            // Otherwise: try again in ten seconds rather than burn a whole wave
            // interval on a base whose army is all statues.
            Log.i("ra3port", "ai " + AI_SIDE_LABEL[team] + ": target at "
                    + String.format(Locale.US, "%.3f,%.3f", target[0], target[1])
                    + " but no unit could march (" + still + " without a walk clip, "
                    + already + " already sent)");
            aiWaveClock[team] = gap - 10f;
            return;
        }
        aiWaveClock[team] = 0f;
        aiPushed[team] = true;
        if (sent > 0) {
            Log.i("ra3port", String.format(Locale.US,
                    "ai %s pushes %d units at %.3f,%.3f (%d out already, %d held in the yard,"
                            + " bank %d)",
                    AI_SIDE_LABEL[team], sent, target[0], target[1], already, home,
                    (int) aiBank[team]));
        }
    }

    /**
     * Calls the army home.
     *
     * <p>A push is a one-way order: {@link #maybePush} marks each man as sent
     * and never looks at him again, so a base whose army has marched off stays
     * empty. Walking round the wave and flattening the yard was the whole
     * counter to the computer, and it is what this answers. Every man alive,
     * outside the yard, with a locomotion clip gets one waypoint at the base
     * and his "sent" bit cleared - cleared so the next push can send him out
     * again once the shooting stops, instead of the base sitting on an army it
     * thinks is already deployed.
     *
     * <p>Trucks are left alone. Their state machine re-paths to the ore field
     * on the very next tick, so a recall would last exactly one frame; the
     * hauler keeps working and the base keeps earning through the fight.
     *
     * <p>They walk to the alarm point, not to the flag (V81). A computer with
     * an outpost has two places to be shot at, and sending the army to the yard
     * while the far refinery burns is a recall that answers nothing.
     */
    private int aiDefend(int team, int raiders) {
        float bx = aiBaseX[team], bz = aiBaseZ[team];
        if (aiAlarmSet[team]) {
            bx = aiAlarmX[team];
            bz = aiAlarmZ[team];
        }
        // How big the raid actually is (V82). Two counts, whichever is larger:
        // hostiles inside the yard ring, and hostiles around the building that
        // was hit - the second is what catches guns standing outside the ring.
        final int threat = Math.max(raiders, aiThreatAt(team, bx, bz, AI_THREAT_RADIUS));
        final int need = threat >= AI_DEFEND_ALL
                ? Integer.MAX_VALUE
                : Math.max(AI_DEFEND_MIN, threat + 2);
        if (aiDefendBuf == null || aiDefendBuf.length < instanceCount) {
            aiDefendBuf = new int[Math.max(16, instanceCount)];
        }
        final float r2 = AI_HOME_RADIUS * AI_HOME_RADIUS;
        int home = 0, stuck = 0, n = 0;
        for (int i = 0; i < instanceCount; ++i) {
            if (unitDead[i] || unitHp[i] <= 0f || unitTeam[i] != team) continue;
            if (unitStructure != null && unitStructure[i]) continue;
            if (isMinerType(unitTypeName(i))) continue;
            if (!unitMove[i]) { ++stuck; continue; }
            final float dx = instanceData[i * 5 + 1] - bx;
            final float dz = instanceData[i * 5 + 3] - bz;
            if (dx * dx + dz * dz <= r2) {
                ++home;
                aiSent.clear(i);   // he is here: the next wave may take him
                continue;
            }
            aiDefendBuf[n++] = i;
        }
        // Closest to the alarm first: a man already in the middle of the map
        // gets there long before the one still in the yard, and the men left
        // out keep their "sent" bit, so neither a recall nor the next push
        // re-orders them twice.
        final int take = Math.min(need, n);
        for (int k = 0; k < take; ++k) {
            int best = k;
            float bd = aiDist2(aiDefendBuf[k], bx, bz);
            for (int m = k + 1; m < n; ++m) {
                final float d = aiDist2(aiDefendBuf[m], bx, bz);
                if (d < bd) { bd = d; best = m; }
            }
            final int tmp = aiDefendBuf[k];
            aiDefendBuf[k] = aiDefendBuf[best];
            aiDefendBuf[best] = tmp;
        }
        int sent = 0;
        for (int k = 0; k < take; ++k) {
            final int i = aiDefendBuf[k];
            clearPath(i);
            final double a = sent * 0.7;
            appendWaypoint(i,
                    clampWorldX(bx + (float) Math.cos(a) * AI_HOME_RADIUS * 0.6f),
                    clampWorldZ(bz + (float) Math.sin(a) * AI_HOME_RADIUS * 0.6f));
            aiSent.clear(i);
            ++sent;
        }
        Log.i("ra3port", String.format(Locale.US,
                "ai %s recalls %d units to %.3f,%.3f (%s, a threat of %d,"
                        + " %d already home, %d hold the field, %d cannot walk)",
                AI_SIDE_LABEL[team], sent, bx, bz,
                aiAlarmSet[team] ? "the alarm" : "the base", threat, home,
                n - sent, stuck));
        return sent;
    }

    /** Squared distance from one instance to a point on the ground. */
    private float aiDist2(int i, float x, float z) {
        final float dx = instanceData[i * 5 + 1] - x;
        final float dz = instanceData[i * 5 + 3] - z;
        return dx * dx + dz * dz;
    }

    /**
     * Hostile units within {@code radius} of a point.
     *
     * <p>The yard counter only sees what is inside the ring. A player who parks
     * his tanks one step outside it and shells a refinery never trips that
     * counter, so the recall used to answer a six-tank battery with the
     * minimum squad. Buildings are skipped: a turret across the road is not
     * something a squad can walk up to and kill.
     */
    private int aiThreatAt(int team, float x, float z, float radius) {
        final float r2 = radius * radius;
        int n = 0;
        for (int i = 0; i < instanceCount; ++i) {
            if (unitDead[i] || unitHp[i] <= 0f) continue;
            if (unitTeam[i] < 0 || !hostile(unitTeam[i], team)) continue;
            if (unitStructure != null && unitStructure[i]) continue;
            if (aiDist2(i, x, z) <= r2) ++n;
        }
        return n;
    }

    /**
     * How many hostiles stand inside the base ring.
     *
     * <p>A count, not a flag (V81): the number is what decides whether the yard
     * can answer a probe on its own or the column has to come home, and it is
     * what the log line should say.
     */
    private int aiHostilesInYard(int team) {
        final float bx = aiBaseX[team], bz = aiBaseZ[team];
        final float r2 = AI_RAID_RADIUS * AI_RAID_RADIUS;
        int n = 0;
        for (int i = 0; i < instanceCount; ++i) {
            if (unitDead[i] || unitHp[i] <= 0f) continue;
            if (unitTeam[i] < 0 || !hostile(unitTeam[i], team)) continue;
            final float dx = instanceData[i * 5 + 1] - bx;
            final float dz = instanceData[i * 5 + 3] - bz;
            if (dx * dx + dz * dz > r2) continue;
            ++n;
            // Once per side: whose unit was close enough to count as a raid.
            // Without this line "the computer panicked at t=1" has no answer in
            // the log at all.
            if (!aiYardLogged[team]) {
                aiYardLogged[team] = true;
                Log.i("ra3port", String.format(Locale.US,
                        "ai %s: %s (team %d) is inside the yard ring at %.3f,%.3f",
                        AI_SIDE_LABEL[team], unitTypeName(i), unitTeam[i],
                        instanceData[i * 5 + 1], instanceData[i * 5 + 3]));
            }
        }
        return n;
    }

    /**
     * Looks for a building of this side that just lost hit points, and remembers
     * where the hit landed.
     *
     * <p>Per instance, not as a sum (V81). The sum answered "is the base being
     * shot at" but never "which half of it", so a computer with an outpost sent
     * its army to the wrong building; and it needed a sentinel to avoid reading
     * a map's own half-wrecked base as permanent damage. Both go away with a
     * per-instance memory: an entry of 0 means "never looked at yet", so the
     * first look only records what is already standing there, however broken it
     * is.
     *
     * @return true when at least one building lost hit points this tick
     */
    private boolean aiScanDamage(int team) {
        if (unitHp == null || instanceData == null || unitStructure == null) return false;
        if (aiHpSeen == null || aiHpSeen.length < instanceCount) {
            aiHpSeen = java.util.Arrays.copyOf(
                    aiHpSeen == null ? new float[0] : aiHpSeen, instanceCount);
        }
        boolean hit = false;
        for (int i = 0; i < instanceCount; ++i) {
            if (unitTeam[i] != team || !unitStructure[i]) continue;
            // A dead building has nothing to compare against; clear the slot so
            // a later reuse of it cannot inherit the old ceiling.
            if (unitDead[i] || unitHp[i] <= 0f) {
                aiHpSeen[i] = 0f;
                continue;
            }
            final float hp = unitHp[i];
            final float was = aiHpSeen[i];
            aiHpSeen[i] = hp;
            if (was <= 0f || hp >= was - 0.5f) continue;
            hit = true;
            // The newest hit wins: if two buildings are under fire, the army is
            // sent to the one being shot at right now, not the first of the two.
            aiAlarmX[team] = instanceData[i * 5 + 1];
            aiAlarmZ[team] = instanceData[i * 5 + 3];
            aiAlarmSet[team] = true;
            if (!aiHitLogged[team]) {
                aiHitLogged[team] = true;
                Log.i("ra3port", String.format(Locale.US,
                        "ai %s: %s is taking hits at %.3f,%.3f (%.0f -> %.0f hp)",
                        AI_SIDE_LABEL[team], unitTypeName(i),
                        aiAlarmX[team], aiAlarmZ[team], was, hp));
            }
        }
        return hit;
    }

    /**
     * Nearest standing thing of the player's team: a building first (a push
     * that walks past the base to chase a soldier has not understood its job),
     * units only when the base is already rubble.
     */
    private boolean aiNearestPlayerTarget(int team, float[] out) {
        if (playerTeam < 0 || playerTeam > 2) return false;
        int best = -1;
        float bestD = Float.MAX_VALUE;
        for (int pass = 0; pass < 2 && best < 0; ++pass) {
            for (int i = 0; i < instanceCount; ++i) {
                if (unitDead[i] || unitHp[i] <= 0f) continue;
                if (!hostile(unitTeam[i], team)) continue;
                final boolean building = unitStructure != null && unitStructure[i];
                if (pass == 0 && !building) continue;
                final float dx = instanceData[i * 5 + 1] - aiBaseX[team];
                final float dz = instanceData[i * 5 + 3] - aiBaseZ[team];
                final float d = dx * dx + dz * dz;
                if (d < bestD) { bestD = d; best = i; }
            }
        }
        if (best < 0) return false;
        out[0] = instanceData[best * 5 + 1];
        out[1] = instanceData[best * 5 + 3];
        return true;
    }

    /**
     * Runs one combat tick: every armed unit picks the nearest hostile inside
     * its own AttackRange and fires when its cooldown is up.
     *
     * <p>Damage is {@code weapon damage x the target's armour multiplier}, both
     * decoded from the payloads (see {@link WeaponData}). A weapon with a
     * splash radius also hurts every other hostile inside that radius for full
     * damage - RA3 falls the damage off with distance, which needs the curve
     * from the warhead and is not decoded yet.
     */
    /**
     * One arbitration tick: how much each side still holds, and whether that
     * ends the match.
     *
     * <p>The room's 胜利条件 decides what "still holding" means. Teams are
     * honoured - two factions on one team are one force, so a team is out only
     * when every faction on it is - which is what makes 队伍 mean something
     * after the shooting starts rather than only in the lobby summary.
     *
     * <p>A condition can only fire for a side that has been on the map (see
     * {@link #hadStructure}), so a level that gives a side no buildings at all
     * does not end the match on its first tick. Where the condition's target
     * class never existed for that side, it falls back to the side's units:
     * otherwise 摧毁基地 could never end a skirmish against a computer whose
     * whole army is one squad, and 斩首 could never end a campaign level.
     */
    private void checkVictory(float dt) {
        if (victoryCondition < 0) return;
        if (unitHp == null || unitTeam == null || instanceCount == 0) return;
        matchSeconds += dt;
        if (matchResult != 0) return;
        victoryClock += dt;
        if (matchSeconds < VICTORY_GRACE || victoryClock < 0.5f) return;
        victoryClock = 0f;

        final int[] structs = new int[3];
        final int[] units = new int[3];
        final int[] yards = new int[3];
        for (int i = 0; i < instanceCount; ++i) {
            if (unitDead[i] || unitHp[i] <= 0f) continue;
            final int t = unitTeam[i];
            if (t < 0 || t > 2) continue;
            if (unitStructure != null && unitStructure[i]) {
                ++structs[t];
                if (unitYard != null && unitYard[i]) ++yards[t];
            } else {
                ++units[t];
            }
        }
        for (int t = 0; t < 3; ++t) {
            if (structs[t] > 0) hadStructure[t] = true;
            if (units[t] > 0) hadUnit[t] = true;
            if (yards[t] > 0) hadYard[t] = true;
        }
        if (playerTeam < 0 || playerTeam > 2) return;

        // A faction that is in the room but not on the map (the third faction
        // of a two-faction level) is not an enemy: counting it would leave a
        // match that can never be won.
        if (!hadStructure[playerTeam] && !hadUnit[playerTeam]) return;
        boolean mineLeft = false;
        boolean foeLeft = false;
        for (int t = 0; t < 3; ++t) {
            if (!hadStructure[t] && !hadUnit[t]) continue;
            if (beaten(t, structs, units, yards)) continue;
            if (factionTeam[t] == factionTeam[playerTeam]) mineLeft = true;
            else foeLeft = true;
        }
        if (mineLeft && foeLeft) return;

        final String tally = String.format(Locale.US,
                "buildings/units allied %d/%d, soviet %d/%d, japan %d/%d",
                structs[0], units[0], structs[1], units[1], structs[2], units[2]);
        matchResult = mineLeft ? 1 : 2;
        matchReason = mineLeft ? "所有敌方部队已被消灭" : "你的部队已被消灭";
        Log.i("ra3port", String.format(Locale.US,
                "match over: %s after %.0f s (%s, %s); %s",
                mineLeft ? "victory" : "defeat", matchSeconds,
                VICTORY_NAMES[victoryCondition],
                mineLeft ? "no hostile side left" : "player's team wiped out", tally));
    }

    /** Whether this side has lost, under the room's condition. */
    private boolean beaten(int t, int[] structs, int[] units, int[] yards) {
        switch (victoryCondition) {
            case 1:
                return (hadStructure[t] || hadUnit[t]) && structs[t] == 0 && units[t] == 0;
            case 2:
                if (hadYard[t]) return yards[t] == 0;
                return (hadStructure[t] || hadUnit[t]) && structs[t] == 0 && units[t] == 0;
            default:
                if (hadStructure[t]) return structs[t] == 0;
                return hadUnit[t] && units[t] == 0;
        }
    }

    /**
     * Combat arbitration. Takes no delta: it is gated by {@link
     * #COMBAT_STEP_TICKS} and always advances by exactly one step, which is
     * what makes two peers agree on which tick a shot lands.
     */
    private void stepCombat() {
        if (matchResult != 0) return;
        if (!combatOn || unitHp == null || modelScale <= 0f) return;
        combatClockTicks += 1;
        if (combatClockTicks < COMBAT_STEP_TICKS) return;
        combatClockTicks = 0;
        final float step = COMBAT_STEP_TICKS * TICK_SECONDS;
        decayPowerTimers(step);

        final int n = instanceCount;
        for (int i = 0; i < n; ++i) {
            if (unitDead[i] || unitHp[i] <= 0f) continue;
            if (unitCool[i] > 0f) unitCool[i] -= step;
            // Frozen: no weapon cycle at all. The cooldown keeps running, so a
            // unit thawed mid-cycle resumes rather than restarting.
            if (unitStun != null && i < unitStun.length && unitStun[i] > 0f) continue;
            final String atkType = unitTypeName(i);
            final WeaponData.Weapon w = WeaponData.weapon(atkType);
            if (w == null || w.damage <= 0f || w.range <= 0f) continue;
            if (unitCool[i] > 0f) continue;
            // Veteran rank, 1..4. It scales damage, range and the weapon cycle;
            // health was already applied when the rank was earned.
            final int rank = unitRank == null || i >= unitRank.length ? 1 : unitRank[i];
            final float range = w.range * modelScale
                    * com.qzrsa.ra3port.Veteran.rangeMul(rank);
            final float ax = instanceData[i * 5 + 1];
            final float ay = instanceData[i * 5 + 2];
            final float az = instanceData[i * 5 + 3];
            int best = -1;
            float bestD2 = range * range;
            final int order = unitTarget == null || i >= unitTarget.length
                    ? -1 : unitTarget[i];
            if (order >= 0) {
                if (order >= n || unitDead[order] || unitHp[order] <= 0f) {
                    unitTarget[i] = -1;          // target gone: back to auto
                } else {
                    final float dx = instanceData[order * 5 + 1] - ax;
                    final float dz = instanceData[order * 5 + 3] - az;
                    final float d2 = dx * dx + dz * dz;
                    if (d2 <= range * range) {
                        best = order;
                        bestD2 = d2;
                    } else {
                        // Out of range: walk at it. Re-issuing the order every
                        // combat tick is what makes the chase track a moving
                        // target; a stale waypoint queue would keep marching to
                        // where the enemy used to be.
                        clearPath(i);
                        appendWaypoint(i, instanceData[order * 5 + 1],
                                instanceData[order * 5 + 3]);
                        continue;
                    }
                }
            }
            if (best < 0) {
                // Auto-acquire: the nearest hostile already inside weapon
                // range. Failing that, one inside four times the range is
                // worth walking at - a unit that only ever fires at what is
                // already in reach never closes, so a sandbox drop of enemies
                // 30 m away used to stand there for the whole session.
                int chase = -1;
                float chaseD2 = range * range * 16f;
                for (int j = 0; j < n; ++j) {
                    if (j == i || unitDead[j] || unitHp[j] <= 0f) continue;
                    if (!hostile(unitTeam[i], unitTeam[j])) continue;
                    final float dx = instanceData[j * 5 + 1] - ax;
                    final float dz = instanceData[j * 5 + 3] - az;
                    final float d2 = dx * dx + dz * dz;
                    if (d2 < bestD2) {
                        bestD2 = d2;
                        best = j;
                    } else if (d2 < chaseD2) {
                        chaseD2 = d2;
                        chase = j;
                    }
                }
                if (best < 0) {
                    if (chase < 0) continue;
                    clearPath(i);
                    appendWaypoint(i, instanceData[chase * 5 + 1],
                            instanceData[chase * 5 + 3]);
                    continue;
                }
            }

            // A heroic weapon cycle is 20% shorter, so a rank-4 unit walks the
            // same cadence down rather than firing a second stream of shots.
            unitCool[i] = (float) (WeaponData.cadence(w)
                    / com.qzrsa.ra3port.Veteran.rofMul(rank));
            final String tgtType = unitTypeName(best);
            // Difficulty only bends the shots aimed at us. A map's own armies
            // slugging it out stay at retail numbers, so choosing "brutal"
            // makes the match harder rather than making every skirmish on the
            // map more lethal to both sides.
            final float baseDmg = w.damage * com.qzrsa.ra3port.Veteran.damageMul(rank)
                    * WeaponData.multiplier(tgtType, w.damageType);
            final float dmg = playerTeam >= 0 && unitTeam[i] != playerTeam
                    ? baseDmg * enemyDamageMul : baseDmg;
            if (kills == 0 && shotsLogged < 12) {
                ++shotsLogged;
                Log.i("ra3port", String.format(Locale.US,
                        "shot %s%s -> %s dmg %.0f at %.4f", atkType,
                        rank > 1 ? "[" + com.qzrsa.ra3port.Veteran.name(rank) + "]" : "",
                        tgtType, dmg, Math.sqrt(bestD2)));
            }
            // Fired from turret height, not from the ground plane: a flat line
            // under the hull gets eaten by the terrain's depth test.
            if (sfx != null) {
                final float g = Sfx.gainAt(ax, az, targetX, targetZ, viewSpan());
                sfx.fire(atkType, actionFor(w), g);
                // One in six shots gets an attack acknowledgement, which is
                // roughly how often retail units speak up.
                if ((kills + shotsLogged) % 6 == 0) sfx.attackVoice(atkType, g);
            }
            addTracer(ax, ay + 0.030f, az,
                    instanceData[best * 5 + 1], instanceData[best * 5 + 2] + 0.030f,
                    instanceData[best * 5 + 3]);
            applyDamage(best, dmg, unitTeam[i], i);
            if (w.radius > 0f) {
                final float r2 = (w.radius * modelScale) * (w.radius * modelScale);
                for (int j = 0; j < n; ++j) {
                    if (j == best || unitDead[j] || unitHp[j] <= 0f) continue;
                    if (!hostile(unitTeam[i], unitTeam[j])) continue;
                    final float dx = instanceData[j * 5 + 1] - instanceData[best * 5 + 1];
                    final float dz = instanceData[j * 5 + 3] - instanceData[best * 5 + 3];
                    if (dx * dx + dz * dz <= r2) {
                        final float splash = w.damage
                                * com.qzrsa.ra3port.Veteran.damageMul(rank)
                                * WeaponData.multiplier(unitTypeName(j), w.damageType);
                        applyDamage(j, playerTeam >= 0 && unitTeam[i] != playerTeam
                                        ? splash * enemyDamageMul : splash,
                                unitTeam[i], i);
                    }
                }
            }
        }
    }

    private void applyDamage(int idx, float dmg) {
        applyDamage(idx, dmg, -1, -1);
    }

    /**
     * @param byTeam side that pulled the trigger (0/1/2), or -1 for damage the
     *               map itself dealt - the per-side tally is what the commander
     *               earns experience from, so it must not credit neutral kills.
     */
    private void applyDamage(int idx, float dmg, int byTeam) {
        applyDamage(idx, dmg, byTeam, -1);
    }

    /**
     * @param src instance index of the shooter, or -1 when nothing on the map
     *            fired (a commander power, a lingering zone, a trigger). Only a
     *            unit can earn veterancy from its own kill.
     */
    private void applyDamage(int idx, float dmg, int byTeam, int src) {
        if (unitHp == null || idx < 0 || idx >= unitHp.length || dmg <= 0f) return;
        if (unitDead[idx] || unitHp[idx] <= 0f) return;
        if (unitShield != null && idx < unitShield.length && unitShield[idx] > 0f) {
            // Iron Curtain / chrono barrier: the shell eats the hit whole.
            return;
        }
        unitHp[idx] -= dmg;
        if (unitHp[idx] > 0f) return;
        // What the kill is worth is read before the victim is marked dead, and
        // it scales with the victim's rank: a heroic tank hands over four times
        // what a green one does.
        final String deadType = unitTypeName(idx);
        final int deadRank = unitRank == null || idx >= unitRank.length ? 1 : unitRank[idx];
        unitHp[idx] = 0f;
        unitDead[idx] = true;
        ++kills;
        if (byTeam >= 0 && byTeam < killsByTeam.length) ++killsByTeam[byTeam];
        if (src >= 0 && src != idx && unitXp != null && src < unitXp.length) {
            awardExperience(src, com.qzrsa.ra3port.Veteran.worth(deadType, deadRank));
        }
        // Drop it below the map: cheaper than splicing the instance array and
        // it stays culled by the terrain.
        if (sfx != null) {
            final int o = idx * 5;
            sfx.die(deadType, Sfx.gainAt(instanceData[o + 1], instanceData[o + 3],
                    targetX, targetZ, viewSpan()));
        }
        instanceData[idx * 5 + 2] = -50f;
        unitSelected[idx] = false;
        Log.i("ra3port", "destroyed " + deadType);
    }

    /**
     * Banks experience on one unit and promotes it as far as the total carries.
     *
     * <p>A promotion is not just a label: max health grows with rank, so the
     * damage the unit has already taken is preserved as an absolute number
     * rather than a fraction. Recomputing the fraction would silently heal a
     * wounded unit to full at the moment it earns the rank.
     */
    private void awardExperience(int unit, int amount) {
        if (amount <= 0 || unitXp == null || unit < 0 || unit >= unitXp.length) return;
        if (unitRank == null || unit >= unitRank.length || unitDead[unit]) return;
        final String type = unitTypeName(unit);
        if (com.qzrsa.ra3port.Veteran.value(type) <= 0) return;   // cannot rank
        unitXp[unit] += amount;
        int rank = unitRank[unit];
        while (rank < com.qzrsa.ra3port.Veteran.MAX_RANK
                && unitXp[unit] >= com.qzrsa.ra3port.Veteran.need(type, rank + 1)) {
            ++rank;
        }
        if (rank == unitRank[unit]) return;
        final int was = unitRank[unit];
        unitRank[unit] = (byte) rank;
        final float lost = Math.max(0f, unitHpMax[unit] - unitHp[unit]);
        final float base = unitHpBase != null && unit < unitHpBase.length
                ? unitHpBase[unit] : unitHpMax[unit];
        unitHpMax[unit] = base * com.qzrsa.ra3port.Veteran.healthMul(rank);
        unitHp[unit] = Math.max(1f, unitHpMax[unit] - lost);
        Log.i("ra3port", String.format(Locale.US,
                "promote %s %s -> %s (xp %.0f, hp %.0f)",
                type, com.qzrsa.ra3port.Veteran.name(was),
                com.qzrsa.ra3port.Veteran.name(rank), unitXp[unit], unitHpMax[unit]));
    }

    /** Heroic units march 25% faster (attribute 21); every other rank walks. */
    private float speedMulOf(int unit) {
        final int rank = unitRank == null || unit >= unitRank.length ? 1 : unitRank[unit];
        return com.qzrsa.ra3port.Veteran.speedMul(rank);
    }

    /**
     * Debug: promotes every promotable unit to {@code rank} so a screenshot can
     * show the chevrons without waiting for a fight ({@code --ei vet 4}).
     * Health is refilled, because the point is to photograph the badge.
     */
    public void setVeterancy(int rank) {
        if (unitRank == null || unitHp == null || rank < 1) return;
        final int r = Math.min(rank, com.qzrsa.ra3port.Veteran.MAX_RANK);
        int n = 0;
        int sample = -1;
        for (int i = 0; i < instanceCount && i < unitRank.length && i < unitHp.length; ++i) {
            if (unitDead[i] || unitHp[i] <= 0f) continue;
            final String type = unitTypeName(i);
            if (com.qzrsa.ra3port.Veteran.value(type) <= 0) continue;
            unitRank[i] = (byte) r;
            unitXp[i] = com.qzrsa.ra3port.Veteran.need(type, r);
            final float base = unitHpBase != null && i < unitHpBase.length
                    ? unitHpBase[i] : unitHpMax[i];
            unitHpMax[i] = base * com.qzrsa.ra3port.Veteran.healthMul(r);
            unitHp[i] = unitHpMax[i];
            if (sample < 0) sample = i;
            ++n;
        }
        Log.i("ra3port", "veterancy: " + n + " units set to "
                + com.qzrsa.ra3port.Veteran.name(r)
                + (sample < 0 ? "" : String.format(Locale.US, " (%s hp %.0f/%.0f)",
                unitTypeName(sample), unitHp[sample], unitHpMax[sample])));
    }

    private void addTracer(float x0, float y0, float z0, float x1, float y1, float z1) {
        if (tracers.length < MAX_TRACERS * 7) {
            tracers = java.util.Arrays.copyOf(tracers, MAX_TRACERS * 7);
        }
        if (tracerCount >= MAX_TRACERS) {
            System.arraycopy(tracers, 7, tracers, 0, (MAX_TRACERS - 1) * 7);
            tracerCount = MAX_TRACERS - 1;
        }
        final int o = tracerCount * 7;
        tracers[o] = x0;
        tracers[o + 1] = y0;
        tracers[o + 2] = z0;
        tracers[o + 3] = x1;
        tracers[o + 4] = y1;
        tracers[o + 5] = z1;
        tracers[o + 6] = tracerLife;
        ++tracerCount;
    }

    private void ageTracers(float dt) {
        int w = 0;
        for (int i = 0; i < tracerCount; ++i) {
            final int o = i * 7;
            final float left = tracers[o + 6] - dt;
            if (left <= 0f) continue;
            if (w != i) System.arraycopy(tracers, o, tracers, w * 7, 7);
            tracers[w * 7 + 6] = left;
            ++w;
        }
        tracerCount = w;
    }

    /**
     * Draws each live tracer as a thin ribbon between the two units.
     *
     * <p>Same vertex layout and program as the health bars, so it costs nothing
     * to slot in next to them: a quad whose side vector is the horizontal
     * perpendicular of the shot direction. Every vertex must carry exactly
     * {@link #FLOATS_PER_VERTEX} floats (pos3 + colour4 + uv2 + normal3) or the
     * stride desynchronises and the ribbon collapses into garbage triangles.
     */
    private void drawTracers() {
        if (tracerCount == 0) return;
        final int maxVerts = tracerCount * 6;
        if (tracerBuf == null || tracerBuf.capacity() < maxVerts * FLOATS_PER_VERTEX) {
            tracerBuf = ByteBuffer.allocateDirect(maxVerts * FLOATS_PER_VERTEX * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();
        }
        tracerBuf.clear();
        // Thicker than a real bullet: at this camera distance a 1:1 ribbon is
        // sub-pixel and the fight reads as if nothing is happening. Capped so a
        // point-blank shot does not turn into a fat stripe.
        final float hw = Math.min(Math.max(modelScale * 14f, 0.0012f), modelScale * 60f);
        int quads = 0;
        for (int i = 0; i < tracerCount; ++i) {
            final int o = i * 7;
            final float dx = tracers[o + 3] - tracers[o];
            final float dz = tracers[o + 5] - tracers[o + 2];
            final float len = (float) Math.hypot(dx, dz);
            if (len < 1e-6f) continue;
            final float px = -dz / len * hw;
            final float pz = dx / len * hw;
            final float a = Math.min(1f, tracers[o + 6] / tracerLife);
            final float[] sx = {tracers[o] - px, tracers[o] + px, tracers[o] + px,
                    tracers[o] - px, tracers[o] + px, tracers[o] - px};
            final float[] sz = {tracers[o + 2] - pz, tracers[o + 2] + pz, tracers[o + 2] + pz,
                    tracers[o + 2] - pz, tracers[o + 2] + pz, tracers[o + 2] - pz};
            final float[] sy = {tracers[o + 1], tracers[o + 1], tracers[o + 4],
                    tracers[o + 1], tracers[o + 4], tracers[o + 4]};
            for (int v = 0; v < 6; ++v) {
                tracerBuf.put(sx[v]).put(sy[v]).put(sz[v]);
                tracerBuf.put(1f).put(0.95f).put(0.55f).put(a);
                tracerBuf.put(0f).put(0f);
                tracerBuf.put(0f).put(1f).put(0f);
                tracerBuf.put(0f).put(0f).put(0f);
            }
            ++quads;
        }
        if (quads == 0) return;
        tracerBuf.position(0);
        GLES20.glUniform1f(texturedHandle, 0f);
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        // Drawn on top: a long shot on hilly ground spends most of its length
        // inside a hill and would otherwise be clipped away by the depth test.
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
        GLES20.glDepthMask(false);
        bindVertexLayout(tracerBuf, 0);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, quads * 6);
        GLES20.glDepthMask(true);
        GLES20.glEnable(GLES20.GL_DEPTH_TEST);
        GLES20.glDisable(GLES20.GL_BLEND);
        tracerBuf.position(0);
        if (tracerLogAt == 0L || SystemClock.uptimeMillis() - tracerLogAt > 1000L) {
            tracerLogAt = SystemClock.uptimeMillis();
            Log.i("ra3port", String.format(Locale.US,
                    "tracers %d quads=%d hw=%.5f life=%.2fs first=%.4f,%.4f -> %.4f,%.4f",
                    tracerCount, quads, hw, tracerLife,
                    tracers[0], tracers[2], tracers[3], tracers[5]));
        }
    }

    /** Queues one unit of {@code type} for delivery on the next drawn frame. */
    public void requestSpawn(String type) {
        requestSpawn(type, -1);
    }

    /**
     * Queues a delivery owned by {@code team} (0 Allied, 1 Soviet, 2 Japan).
     * Units of different sides fight automatically once armed.
     *
     * <p>This is the paid path - the sidebar spends the credits when the order
     * starts, so a delivery the model pack cannot draw has to hand them back.
     * The trailing "p" marks the queue entry as a purchase.
     */
    public void requestSpawn(String type, int team) {
        if (type == null || type.isEmpty()) return;
        synchronized (pendingSpawns) {
            pendingSpawns.add(team + "p|" + type.toLowerCase(Locale.US));
        }
    }

    /** Queues a delivery whose side is taken from its type name. Debug only,
     * so nothing was paid and nothing is refunded on a missing mesh. */
    public void requestSpawnAuto(String type) {
        if (type == null || type.isEmpty()) return;
        synchronized (pendingSpawns) {
            pendingSpawns.add(teamOf(type) + "|" + type.toLowerCase(Locale.US));
        }
    }

    // --- the base: an MCV, its deployment, and who may build --------------

    private static final String[] MCV_TYPES = {"alliedmcv", "sovietmcv", "japanmcv"};
    private static final String[] YARD_TYPES = {
            "alliedconstructionyard", "sovietconstructionyard", "japanconstructionyard"};
    /** The Soviet yard's second form: a crane builds without a deployed MCV. */
    private static final String SOVIET_CRANE = "sovietcrane";

    /**
     * A one-shot line for the HUD, written on the GL thread and collected by
     * the activity's tick. Opening the match with a base is something the
     * player has to be told: a lorry that appears beside the ore trucks looks
     * like scenery until someone says it can be unpacked.
     */
    private volatile String baseHint = "";
    /** Set when the map pack carries no base mesh at all, so the gate opens. */
    private volatile boolean baseFreeBuild;
    /** Debug: open the match with no base at all. */
    public volatile boolean skipStartingBase;

    /** Takes the pending base line, or "" when there is none. */
    public String takeBaseHint() {
        final String s = baseHint;
        baseHint = "";
        return s;
    }

    private static boolean isMcv(String type) {
        return type != null && type.toLowerCase(Locale.US).contains("mcv");
    }

    /** The side's construction vehicle, or "" when this pack has no mesh. */
    private String mcvTypeFor(int team) {
        if (team < 0 || team >= MCV_TYPES.length) return "";
        return modelIndexForIgnoreCase(MCV_TYPES[team]) >= 0 ? MCV_TYPES[team] : "";
    }

    /** The side's deployed yard, falling back to the Soviet crane. */
    private String yardTypeFor(int team) {
        if (team < 0 || team >= YARD_TYPES.length) return "";
        if (modelIndexForIgnoreCase(YARD_TYPES[team]) >= 0) return YARD_TYPES[team];
        if (team == 1 && modelIndexForIgnoreCase(SOVIET_CRANE) >= 0) return SOVIET_CRANE;
        return "";
    }

    /**
     * True when a side has a standing construction yard (or the Soviet crane).
     *
     * <p>Retail's rule, and the one this port was missing: the sidebar builds
     * nothing until a yard exists. Without it a match opens with an empty
     * field and a full build list, which reads as the base assembling itself.
     */
    public boolean hasYard(int team) {
        if (unitYard == null || unitDead == null || unitHp == null) return false;
        for (int i = 0; i < instanceCount && i < unitYard.length; ++i) {
            if (unitYard[i] && !unitDead[i] && unitHp[i] > 0f && unitTeam[i] == team) return true;
        }
        return false;
    }

    /** True when this pack carries a construction vehicle for the side. */
    public boolean hasMcvMesh(int team) {
        return !mcvTypeFor(team).isEmpty();
    }

    /** True when structures may be ordered at all - see {@link #baseFreeBuild}. */
    public boolean canBuildStructures(int team) {
        return baseFreeBuild || hasYard(team);
    }

    /** True when the player's selection holds a construction vehicle. */
    public boolean mcvSelected(int team) {
        if (unitSelected == null || unitDead == null || unitHp == null) return false;
        for (int i = 0; i < instanceCount && i < unitSelected.length; ++i) {
            if (!unitSelected[i] || unitDead[i] || unitHp[i] <= 0f) continue;
            if (unitTeam[i] == team && isMcv(unitTypeName(i))) return true;
        }
        return false;
    }

    private final java.util.ArrayDeque<Integer> pendingDeploys = new java.util.ArrayDeque<>();

    /** Queues "unpack the selected MCV" for the GL thread. */
    public void requestDeploy(int team) {
        pendingDeploys.add(team);
    }

    /**
     * Unpacks a construction vehicle into its yard on the spot.
     *
     * <p>Retail does this with the deploy key on the selected MCV: the vehicle
     * sinks and the building rises where it stood. The cell is checked with
     * the same water and overlap rules as the placement cursor, but not the
     * "near your own buildings" one - the first yard is what makes that rule
     * possible in the first place.
     */
    private void drainDeploys() {
        for (;;) {
            final Integer entry;
            synchronized (pendingDeploys) {
                entry = pendingDeploys.poll();
            }
            if (entry == null) return;
            deployNow(entry);
        }
    }

    private void deployNow(int team) {
        if (unitDead == null || unitSelected == null) return;
        final String yard = yardTypeFor(team);
        if (yard.isEmpty()) {
            status = "本图没有建造厂模型";
            baseHint = status;
            return;
        }
        // The selection is a hint, not a requirement: on a phone the vehicle is
        // a few dozen pixels wide and a tap that misses it leaves the chip
        // dead. Fall back to the side's first standing MCV.
        int pick = -1;
        for (int i = 0; i < instanceCount && i < unitSelected.length; ++i) {
            if (!unitSelected[i] || unitDead[i] || unitHp[i] <= 0f) continue;
            if (unitTeam[i] == team && isMcv(unitTypeName(i))) { pick = i; break; }
        }
        if (pick < 0) {
            // Nearest to what the player is looking at: a campaign map can
            // carry its own MCV parked in a corner, and unpacking that one
            // while the screen shows another reads as the base teleporting.
            float best = Float.MAX_VALUE;
            for (int i = 0; i < instanceCount && i < unitTeam.length; ++i) {
                if (unitDead[i] || unitHp[i] <= 0f) continue;
                if (unitTeam[i] != team || !isMcv(unitTypeName(i))) continue;
                final float dx = instanceData[i * 5 + 1] - targetX;
                final float dz = instanceData[i * 5 + 3] - targetZ;
                final float d2 = dx * dx + dz * dz;
                if (d2 < best) { best = d2; pick = i; }
            }
        }
        for (int i = pick; i >= 0 && i < instanceCount && i < unitSelected.length; ) {
            final int model = modelIndexForIgnoreCase(yard);
            final float r = Math.max(0.012f, modelPass == null ? 0.02f
                    : modelPass.radiusOf(model) * modelScale);
            final float x = instanceData[i * 5 + 1];
            final float z = instanceData[i * 5 + 3];
            if (underWater(x, z)) {
                status = "基地车不能在水上展开";
                baseHint = status;
                return;
            }
            if (blockedByBuilding(x, z, r * 0.85f)) {
                status = "这里太挤，基地车展不开";
                baseHint = status;
                return;
            }
            // The vehicle is gone, the building takes its cell. Sinking the
            // instance rather than leaving a corpse keeps the census honest:
            // a dead yard still counts as a structure for the victory arbiter.
            unitDead[i] = true;
            unitHp[i] = 0f;
            instanceData[i * 5 + 2] = -50f;
            unitSelected[i] = false;
            selectedCount = 0;
            for (int k = 0; k < instanceCount && k < unitSelected.length; ++k) {
                if (unitSelected[k] && !unitDead[k]) selectedList[selectedCount++] = k;
            }
            requestSpawnAt(yard, team, x, z);
            status = "基地车已展开";
            baseHint = "基地车已展开：现在可以建造建筑";
            Log.i("ra3port", String.format(Locale.US, "deploy: %s -> %s at %.3f,%.3f",
                    unitTypeName(i), yard, x, z));
            return;
        }
        status = "先选中基地车";
        baseHint = status;
    }

    /** Centre of what a side already owns, so a fresh base lands beside it. */
    private float[] baseAnchor(int team) {
        double sx = 0, sz = 0;
        int n = 0;
        if (instanceData != null && unitTeam != null && unitDead != null) {
            for (int i = 0; i < instanceCount && i < unitTeam.length; ++i) {
                if (unitTeam[i] != team || unitDead[i]) continue;
                sx += instanceData[i * 5 + 1];
                sz += instanceData[i * 5 + 3];
                ++n;
            }
        }
        if (n > 0) return new float[]{(float) (sx / n), (float) (sz / n)};
        // A side the map gave nothing still has a place to open: its spawn.
        // Without this the first yard on a skirmish map was delivered to the
        // map centre, which on a two-player map is the contested middle.
        final int seat = startSeatFor(team);
        if (seat >= 0 && seat < startName.length && startName[seat] != null) {
            return new float[]{startX[seat], startZ[seat]};
        }
        return new float[]{targetX, targetZ};
    }

    /** Seat a side opens on, 0-based; -1 when the map names none for it. */
    private int startSeatFor(int team) {
        if (team < 0 || team >= 3) return -1;
        if (aiStartSeat[team] > 0) return aiStartSeat[team] - 1;
        return aiOn[team] ? -1 : 0;
    }

    /**
     * Hands a side the base a retail match opens with.
     *
     * <p>Called once, after the map's own objects have been seeded. A map that
     * already carries a yard is left alone; otherwise the side gets its MCV,
     * or - on a tutorial pack that only ships a crane - the yard itself, so
     * the build list never sits unlocked over an empty field.
     */
    /**
     * How far from the map edge the opening camera may aim, in normalised
     * (-1..1) map coordinates.
     *
     * <p>The opening shot aims at your own base, but a corner base (s01's
     * player starts at -0.86,-0.93) used to be fed to {@link #centerOn}
     * verbatim. That method is a pure setter, unlike the minimap's
     * {@link #centerOnWorld} which clamps to ±0.98 - so the target landed at
     * -0.998 and the camera sat right on the map edge. At the opening distance
     * of ~0.21 the view cone then fell mostly *outside* the heightmap: seven
     * of the eight visible terrain chunks were culled and the rest of the
     * screen was cleared to the pale sky colour, which read as a rendering
     * bug. Pulling the aim point in to ±0.66 keeps the base on screen (it sits
     * low and to one side) while the bulk of the cone covers real terrain.
     */
    private static final float OPENING_AIM_LIMIT = 0.82f;

    /** Clamp a start-of-match aim axis so the view cone stays on the map. */
    private static float openingAim(float v) {
        return Math.max(-OPENING_AIM_LIMIT, Math.min(OPENING_AIM_LIMIT, v));
    }

    /** Camera distance used at match open when the base sits near a map edge. */
    private static final float OPENING_EDGE_DISTANCE = 0.32f;

    public void ensureStartingBase(int team) {
        if (team < 0 || skipStartingBase) return;
        final float[] at = baseAnchor(team);
        // The opening shot looks at your own base, the way every RTS does. The
        // default framing aimed at the middle of the map, which on a tutorial
        // level is an empty parade ground - so the new yard stood off-screen
        // and the match still read as "there is no base". A standing yard is
        // the better anchor than the centroid: the centroid of a built-up base
        // lands inside a wall, and the first frame is then a close-up of brick.
        if (instanceCount > 0) {
            float cx = at[0];
            float cz = at[1];
            for (int i = 0; i < instanceCount && i < unitYard.length; ++i) {
                if (unitYard[i] && !unitDead[i] && unitTeam[i] == team) {
                    cx = instanceData[i * 5 + 1];
                    cz = instanceData[i * 5 + 3];
                    break;
                }
            }
            final float ax = openingAim(cx), az = openingAim(cz);
            // A corner base gets its aim pulled in; widen the view so the base
            // itself stays on screen beside the terrain that fills the cone.
            if (ax != cx || az != cz) {
                distance = Math.max(distance, OPENING_EDGE_DISTANCE);
            }
            Log.i("ra3port", String.format(Locale.US,
                    "base opening aim from %.3f,%.3f -> %.3f,%.3f dist %.3f",
                    cx, cz, ax, az, distance));
            centerOn(ax, groundY(ax, az), az);
        }
        if (hasYard(team)) {
            Log.i("ra3port", "base: side " + team + " already has a yard");
            return;
        }
        final String mcv = mcvTypeFor(team);
        final String yard = yardTypeFor(team);
        if (!mcv.isEmpty()) {
            requestSpawnAt(mcv, team, at[0], at[1]);
            centerOn(openingAim(at[0]), groundY(at[0], at[1]), openingAim(at[1]));
            baseHint = "基地车已就位：点顶栏「展开基地车」建立基地";
            Log.i("ra3port", String.format(Locale.US,
                    "base: no yard - delivering %s to %.3f,%.3f", mcv, at[0], at[1]));
        } else if (!yard.isEmpty()) {
            requestSpawnAt(yard, team, at[0], at[1]);
            baseFreeBuild = false;
            baseHint = "本图没有基地车，已直接部署 " + yard;
            Log.i("ra3port", String.format(Locale.US,
                    "base: no MCV mesh - standing %s at %.3f,%.3f", yard, at[0], at[1]));
        } else {
            baseFreeBuild = true;
            baseHint = "本图缺少基地模型，建筑不设前置";
            Log.w("ra3port", "base: side " + team + " has neither MCV nor yard mesh");
        }
    }

    /** True when this map's model pack can draw {@code type}. */
    public boolean hasModel(String type) {
        return type != null && modelIndexForIgnoreCase(type) >= 0;
    }

    /** Debug: puts a construction vehicle on the field even if a yard stands. */
    public void debugDeliverMcv(int team) {
        final float[] at = baseAnchor(team);
        final String mcv = mcvTypeFor(team);
        if (mcv.isEmpty()) {
            baseHint = "本图没有基地车模型";
            return;
        }
        requestSpawnAt(mcv, team, at[0] + 0.05f, at[1]);
        baseHint = "调试：基地车已送达";
        Log.i("ra3port", "debug mcv: " + mcv + " at " + at[0] + "," + at[1]);
    }

    // --- placing a structure ----------------------------------------------

    /**
     * Holds a finished structure until the player picks the cell for it.
     *
     * <p>Retail's loop is "order it, then put it down": the sidebar only runs
     * the clock, and the placement cursor does the rest - a green footprint on
     * legal ground, red on water or on top of something. This port skipped that
     * half of the loop entirely and stood every finished building next to the
     * camera, which is why the base looked as if it were assembling itself.
     *
     * @return false when the type is not a structure, already placing, or has
     *         no mesh in this map's pack - the caller then falls back to a
     *         delivery, which refunds a missing mesh
     */
    public boolean beginPlacement(String type, int team) {
        if (type == null || placeType != null) return false;
        if (!GameData.isStructure(type)) return false;
        if (modelIndexForIgnoreCase(type) < 0) return false;
        final String lower = type.toLowerCase(Locale.US);
        placeType = lower;
        placeTeam = team;
        // Start the ghost under the camera: that is the part of the map the
        // player is looking at, and on a phone the first valid cell is usually
        // right there.
        placeX = clampWorldX(targetX);
        placeZ = clampWorldZ(targetZ);
        placeShow = true;
        placeWhy = placementProblem(lower, placeX, placeZ);
        placeValid = placeWhy == null;
        if (placeWhy == null) placeWhy = "";
        Log.i("ra3port", String.format(Locale.US, "place: holding %s at %.3f,%.3f (%s)",
                lower, placeX, placeZ, placeValid ? "ok" : placeWhy));
        return true;
    }

    /** True while a finished structure is waiting for a cell. */
    public boolean placing() {
        return placeType != null;
    }

    /** Type of the structure in hand, or null. */
    public String placingType() {
        return placeType;
    }

    /** Why the held structure cannot go under the camera, or "" when it can. */
    public String placementHint() {
        return placeWhy;
    }

    /** Drags the placement ghost; the footprint turns red where it may not go. */
    public void moveGhostTo(float x, float z) {
        final String type = placeType;
        if (type == null) return;
        placeX = clampWorldX(x);
        placeZ = clampWorldZ(z);
        placeShow = true;
        placeWhy = placementProblem(type, placeX, placeZ);
        placeValid = placeWhy == null;
        if (placeWhy == null) placeWhy = "";
    }

    /**
     * Puts the held structure down at a point.
     *
     * @return null when it was placed, otherwise the reason it was refused -
     *         the structure stays in hand, so the player just taps elsewhere
     */
    public String placeAt(float x, float z) {
        final String type = placeType;
        if (type == null) return "没有等待放置的建筑";
        final String why = placementProblem(type, x, z);
        moveGhostTo(x, z);
        if (why != null) {
            Log.i("ra3port", "place refused at " + x + "," + z + ": " + why);
            return why;
        }
        placeType = null;
        placeShow = false;
        placeWhy = "";
        // Through the queue: the instance arrays are only grown on the GL
        // thread, which is also where a missing mesh gets refunded.
        requestSpawnAt(type, placeTeam, placeX, placeZ);
        Log.i("ra3port", String.format(Locale.US, "place: %s down at %.3f,%.3f",
                type, placeX, placeZ));
        return null;
    }

    /**
     * Abandons a held structure, price included - it was charged when the order
     * went in, and nothing was delivered.
     *
     * @return the type that was dropped, or null when nothing was held
     */
    public String cancelPlacement() {
        final String type = placeType;
        if (type == null) return null;
        placeType = null;
        placeShow = false;
        placeWhy = "";
        final int cost = Math.round(GameData.cost(type));
        if (cost > 0 && placeTeam == com.qzrsa.ra3port.Player.team()) {
            com.qzrsa.ra3port.Economy.add(cost);
        }
        Log.i("ra3port", "place: cancelled " + type + " (refunded " + cost + ")");
        return type;
    }

    /**
     * The retail rules for a footprint, in the order a player meets them.
     *
     * @return null when the cell is legal, otherwise the line to show
     */
    private String placementProblem(String type, float x, float z) {
        if (Math.abs(x) > 0.985f || Math.abs(z) > 0.985f) return "超出地图边界";
        final boolean wet = underWater(x, z);
        final boolean naval = GameData.isWaterStructure(type);
        // Retail refuses the order rather than paving a river: a barracks on a
        // canal only ever existed because this port stood buildings on the bed
        // and then put a slab under them.
        if (wet && !naval) return "陆地建筑不能建在水上";
        if (!wet && naval) return "海军船坞只能建在水上";
        final int model = modelIndexForIgnoreCase(type);
        final float r = Math.max(0.008f,
                modelPass == null ? 0.012f : modelPass.radiusOf(model) * modelScale);
        if (blockedByBuilding(x, z, r)) return "这里已经有建筑了";
        if (!nearOwnBuilding(x, z, placeTeam, BUILD_REACH)) return "要建在自己建筑附近";
        return null;
    }

    /** True when another standing structure's footprint overlaps this one. */
    private boolean blockedByBuilding(float x, float z, float r) {
        if (instanceData == null || unitStructure == null) return false;
        for (int i = 0; i < instanceCount && i < unitStructure.length; ++i) {
            if (!unitStructure[i] || unitDead[i] || unitHp[i] <= 0f) continue;
            final float other = Math.max(0.004f,
                    modelPass.radiusOf((int) instanceData[i * 5]) * modelScale);
            final float dx = instanceData[i * 5 + 1] - x;
            final float dz = instanceData[i * 5 + 3] - z;
            final float reach = (r + other) * 0.85f;
            if (dx * dx + dz * dz < reach * reach) return true;
        }
        return false;
    }

    /**
     * True when {@code x,z} is inside {@code reach} of one of {@code team}'s
     * standing buildings - or when that side has no buildings at all, so a
     * sandbox map with nothing on it can still be built in.
     */
    private boolean nearOwnBuilding(float x, float z, int team, float reach) {
        if (instanceData == null || unitStructure == null) return true;
        boolean any = false;
        final float r2 = reach * reach;
        for (int i = 0; i < instanceCount && i < unitStructure.length; ++i) {
            if (!unitStructure[i] || unitDead[i] || unitHp[i] <= 0f) continue;
            if (team >= 0 && unitTeam[i] != team) continue;
            any = true;
            final float dx = instanceData[i * 5 + 1] - x;
            final float dz = instanceData[i * 5 + 3] - z;
            if (dx * dx + dz * dz <= r2) return true;
        }
        return !any;
    }


    /**
     * Where the first computer anchored its base, or null before it has one.
     *
     * <p>For {@code --es lookat ai}: the base is picked by geometry when the
     * scene is built, so its coordinates are not known on the command line and
     * differ from run to run. This is the only way to aim the camera at it
     * without reading the log first and launching a second time.
     */
    public float[] firstAiBase() {
        for (int t = 0; t < 3; ++t) {
            if (!aiOn[t]) continue;
            return new float[]{aiBaseX[t], aiBaseZ[t]};
        }
        return null;
    }

    /**
     * Debug only ({@code --ei aiarmy 9}): puts that many of the first
     * computer's own men on the ground just outside its yard.
     *
     * <p>For the defence tests. A tutorial computer's army is whatever its
     * three-minute build order produced, which is two or three men - enough to
     * show a recall, not enough to show that a recall leaves anybody behind.
     * Fielding the army directly makes "two raiders pull four men, six pull
     * the lot" measurable in ninety seconds instead of four.
     *
     * <p>They stand out on the map at {@code AI_FIELD_REACH - 0.02}, which is
     * the case the recall is actually for: the column is away, the base is hit,
     * and only part of the army can come back. Filed at the fence instead they
     * kill a two-man probe in a second and the recall never fires at all - the
     * garrison has already answered it.
     *
     * @return how many were queued; 0 when no computer has a base yet
     */
    public int debugFieldAiArmy(int n) {
        if (n <= 0) return 0;
        int team = -1;
        for (int t = 0; t < 3; ++t) {
            if (aiOn[t]) { team = t; break; }
        }
        if (team < 0) return 0;
        final String[] roster = aiRoster(team);
        if (roster.length == 0) return 0;
        final float lead = AI_FIELD_REACH - 0.02f;
        for (int k = 0; k < n; ++k) {
            final double a = k * 0.9;
            requestSpawnAt(roster[k % roster.length], team,
                    clampWorldX(aiBaseX[team] + (float) Math.cos(a) * lead),
                    clampWorldZ(aiBaseZ[team] + (float) Math.sin(a) * lead));
        }
        Log.i("ra3port", String.format(Locale.US,
                "debug: fielded %d units for %s at %.3f,%.3f",
                n, AI_SIDE_LABEL[team], aiBaseX[team], aiBaseZ[team]));
        return n;
    }

    /**
     * Debug only ({@code --es raid "type,type"}): drops those types into the
     * yard of the first computer that has anchored a base, so a raid can be
     * watched - and the defence against it measured - without playing one by
     * hand over adb.
     *
     * <p>They are spawned on the <em>player's</em> side whatever the type says,
     * and {@code --es raid auto} borrows the computer's own roster. A pack
     * carries one faction's meshes (the tutorial pack is Soviet), so a raider
     * named after the player's faction has no model to draw at all; the team
     * tint is what says whose it is, the same stand-in the computer's own
     * buildings use.
     *
     * @return how many units were queued; 0 when no computer has a base yet
     */
    public int debugRaidAiBase(String csv) {
        return debugRaidAt(csv, Float.NaN, Float.NaN);
    }

    /**
     * Same drop, at a chosen point ({@code --es raidat "x,z"}).
     *
     * <p>The yard is not the only thing worth raiding: an outpost 0.3 away is
     * where "the army walks to the building being hit, not to the flag" has to
     * be shown, and its coordinates come out of the expansion log rather than
     * from anything this harness can compute.
     */
    public int debugRaidAt(String csv, float atX, float atZ) {
        return debugRaidAt(csv, atX, atZ, -1);
    }

    /**
     * Debug ({@code --es waterbuild "type"}): stands a structure on the widest
     * open water this map has, so the pad under it can be looked at without
     * hunting for a canal by hand and building there with the sidebar.
     *
     * @return "x,z" of the spot, or {@code null} when the map has no open water
     */
    public String debugBuildOnWater(String type) {
        final short[] h = heights;
        final int w = gridWidth, ht = gridHeight;
        if (h == null || w < 8 || ht < 8 || !waterUsable() || type == null) return null;
        final int team = playerTeam >= 0 ? playerTeam : 1;
        float bestX = Float.NaN, bestZ = Float.NaN;
        int bestScore = 0;
        // Three cells of clear water in every direction: the spawn ring puts a
        // new instance a model-radius off the point, and a pad half on the bank
        // would prove nothing.
        for (int gy = 4; gy < ht - 4; gy += 2) {
            for (int gx = 4; gx < w - 4; gx += 2) {
                if (!aiWet(mapX(gx, w, ht), mapZ(gy, w, ht))) continue;
                int score = 0;
                boolean clear = true;
                for (int dy = -3; dy <= 3 && clear; ++dy) {
                    for (int dx = -3; dx <= 3; ++dx) {
                        if (aiWet(mapX(gx + dx, w, ht), mapZ(gy + dy, w, ht))) {
                            ++score;
                        } else {
                            clear = false;
                            break;
                        }
                    }
                }
                if (clear && score > bestScore) {
                    bestScore = score;
                    bestX = mapX(gx, w, ht);
                    bestZ = mapZ(gy, w, ht);
                }
            }
        }
        if (Float.isNaN(bestX)) {
            Log.i("ra3port", "waterbuild: no open water on this map");
            return null;
        }
        requestSpawnAt(type, team, bestX, bestZ);
        final String where = String.format(Locale.US, "%.3f,%.3f", bestX, bestZ);
        Log.i("ra3port", "waterbuild " + type + " at " + where
                + " (score " + bestScore + ")");
        return where;
    }

    /**
     * @param forceTeam side the raiders are put on, or -1 to pick one. The
     *                  picked side is deliberately never the player's (see
     *                  below); {@code --ei raidteam} overrides that for the one
     *                  test it cannot serve - a wave that has to lose, where
     *                  the opposing army must take retail damage rather than
     *                  the difficulty multiplier, or it dies in three seconds
     *                  and the fight being measured never happens.
     */
    public int debugRaidAt(String csv, float atX, float atZ, int forceTeam) {
        if (csv == null || csv.isEmpty()) return 0;
        int owner = -1;
        for (int t = 0; t < 3; ++t) {
            if (aiOn[t]) { owner = t; break; }
        }
        if (owner < 0) return 0;
        float bx = aiBaseX[owner], bz = aiBaseZ[owner];
        if (!Float.isNaN(atX) && !Float.isNaN(atZ)) {
            bx = atX;
            bz = atZ;
        }
        // A third side when the map has one, the player's when it does not.
        // Never the player's if it can be helped: raiders dropped on team 0
        // become the player's last units, and their death ends the match as a
        // "player's team wiped out" - a test harness that changes the outcome
        // it is measuring.
        int raider = forceTeam >= 0 && forceTeam < 3 ? forceTeam : -1;
        for (int t = 0; t < 3 && raider < 0; ++t) {
            if (t == owner) continue;
            if (playerTeam >= 0 && factionTeam[t] == factionTeam[playerTeam]) continue;
            raider = t;
            break;
        }
        if (raider < 0) raider = (owner + 1) % 3;
        final java.util.ArrayList<String> types = new java.util.ArrayList<>();
        if ("auto".equalsIgnoreCase(csv.trim())) {
            final String[] roster = aiRoster(owner);
            for (int i = 0; i < Math.min(3, roster.length); ++i) types.add(roster[i]);
        } else {
            for (String raw : csv.split(",")) {
                final String type = raw.trim();
                if (!type.isEmpty()) types.add(type);
            }
        }
        for (int n = 0; n < types.size(); ++n) {
            final double a = n * 0.9;
            // The ring grows with the drop (V84). It was a fixed 0.06 because
            // the harness was written for two- and three-man probes; twenty
            // vehicles packed into that circle overlap so completely that one
            // splash round removes the lot, and a "lost fight" staged that way
            // measures the drop, not the army.
            final float ring = 0.05f + 0.004f * types.size();
            requestSpawnAt(types.get(n), raider,
                    clampWorldX(bx + (float) Math.cos(a) * ring),
                    clampWorldZ(bz + (float) Math.sin(a) * ring));
        }
        Log.i("ra3port", String.format(Locale.US,
                "debug: dropping %d raiders on the computer base at %.3f,%.3f as team %d",
                types.size(), bx, bz, raider));
        return types.size();
    }

    /** Type of the most recent delivery, shown in the status line. */
    public String getLastSpawn() {
        return lastSpawn;
    }

    /** Number of instances currently in the scene. */
    public int getInstanceCount() {
        return instanceCount;
    }

    private void drainSpawns() {
        for (;;) {
            final String entry;
            synchronized (pendingSpawns) {
                entry = pendingSpawns.poll();
            }
            if (entry == null) return;
            final String[] parts = entry.split("\\|", 4);
            if (parts.length < 2) {
                spawnUnit(entry, -1, Float.NaN, Float.NaN, false);
                continue;
            }
            String head = parts[0];
            // "0p" is a purchase: the credits are already spent, so a missing
            // mesh has to be refunded rather than swallowed.
            final boolean paid = head.endsWith("p");
            if (paid) head = head.substring(0, head.length() - 1);
            int team = -1;
            try {
                team = Integer.parseInt(head);
            } catch (NumberFormatException ignored) {
                team = -1;
            }
            if (parts.length >= 4) {
                try {
                    spawnUnit(parts[1], team,
                            Float.parseFloat(parts[2]), Float.parseFloat(parts[3]), paid);
                    continue;
                } catch (NumberFormatException ignored) {
                    // fall through to the camera-centred drop
                }
            }
            spawnUnit(parts[1], team, Float.NaN, Float.NaN, paid);
        }
    }

    /**
     * The point just outside the door of the building that makes {@code type},
     * or null when that building is not standing.
     *
     * <p>The side is chosen toward the camera target: the player is looking at
     * the base when the order lands, and a rifleman who walks out the far wall
     * is behind the barracks for the whole delivery.
     */
    private float[] factoryDoor(String type, int team) {
        String want;
        switch (GameData.kind(type)) {
            case "infantry": want = "barracks"; break;
            case "vehicle": want = "warfactory"; break;
            case "aircraft": want = "airfield"; break;
            case "naval": want = "navalyard"; break;
            default: return null;
        }
        if (instanceData == null || unitStructure == null) return null;
        int best = -1;
        float bestD = Float.MAX_VALUE;
        for (int i = 0; i < instanceCount && i < unitStructure.length; ++i) {
            if (!unitStructure[i] || unitDead[i] || unitHp[i] <= 0f) continue;
            if (team >= 0 && unitTeam[i] != team) continue;
            final String name = unitTypeName(i);
            if (name == null || !name.toLowerCase(Locale.US).contains(want)) continue;
            final float dx = instanceData[i * 5 + 1] - targetX;
            final float dz = instanceData[i * 5 + 3] - targetZ;
            final float d = dx * dx + dz * dz;
            if (d < bestD) {
                bestD = d;
                best = i;
            }
        }
        if (best < 0) return null;
        final float bx = instanceData[best * 5 + 1];
        final float bz = instanceData[best * 5 + 3];
        final float r = Math.max(0.012f,
                modelPass.radiusOf((int) instanceData[best * 5]) * modelScale);
        float dx = targetX - bx, dz = targetZ - bz;
        final float len = (float) Math.sqrt(dx * dx + dz * dz);
        if (len < 1e-4f) {
            dx = 0f;
            dz = 1f;
        } else {
            dx /= len;
            dz /= len;
        }
        return new float[]{clampWorldX(bx + dx * r * 1.35f),
                clampWorldZ(bz + dz * r * 1.35f)};
    }

    /**
     * Stands one freshly built unit on the map.
     *
     * <p>Deliveries land in a small ring around the camera target, which is the
     * only point guaranteed to be both on screen and on the map. The instance
     * and gameplay arrays are grown by one each time: they were sized to the
     * map's own object list, so a build order has to extend them rather than
     * reuse a slot.
     */
    /**
     * @param ox   landing point, {@code NaN} to drop on the camera target
     * @param paid true for a sidebar order, so a missing mesh can be refunded
     */
    /** Debug: slows the construction sequences down so a frame can be caught. */
    public void setBuildTimeScale(float scale) {
        if (scale <= 0f) return;
        buildTimeScale = scale;
        if (modelPass != null) modelPass.setClipTimeScale(scale);
    }

    /** Debug: logs each construction sequence's age and reveal once a second. */
    public void setBuildTrace(boolean on) {
        buildTrace = on;
    }

    /** Debug: drops a type a little left or right of the camera target. */
    public void spawnAtCameraOffset(String type, float offset) {
        requestSpawnAt(type, com.qzrsa.ra3port.Player.team(),
                clampWorldX(targetX + offset), clampWorldZ(targetZ));
    }

    // --- the three ways of putting a structure up ----------------------------

    /**
     * Starts a faction's construction sequence on a freshly placed structure.
     *
     * <p>Retail builds the three sides differently and ships a mesh for each:
     * an Allied structure is packed as a `_BLD` body whose own clip lifts the
     * parts out of the ground, a Soviet one is assembled inside a `_SCAFFOLD`
     * cage, and an imperial one arrives as a `_EGG` pod that unpacks into the
     * building. Those assets sit next to the buildings in the static stream -
     * `SBBARRACKS_SCAFFOLD.{NEWSKIN,NEWSKIN_WALL,ADDITIONAL}`, `JUEGG.EGGBASE01`
     * - and are packed as `<Type>Scaffold` / `<Type>Egg` entries, so the shape
     * of the sequence comes from the game's data rather than from a guess.
     */
    private void startBuildSequence(int index, String type) {
        final String t = type.toLowerCase(Locale.US);
        final byte style = t.startsWith("allied") ? BUILD_ALLIED
                : t.startsWith("soviet") ? BUILD_SOVIET
                : t.startsWith("japan") ? BUILD_JAPAN : BUILD_NONE;
        if (style == BUILD_NONE || modelPass == null) return;
        unitBuildStyle[index] = style;
        unitBuildAge[index] = 0f;
        if (style == BUILD_ALLIED) {
            // The rise is the building's own `_BLD` clip, and that clip had
            // already run once against the pack's load clock - by the time the
            // player puts the structure down it was sitting on its last frame,
            // which is why every Allied building used to arrive finished.
            final int body = modelIndexForIgnoreCase(type);
            modelPass.restartClip(body);
            // ... and the clip is short: the naval yard's is 45 frames at 24 fps,
            // 1.9 s, while the sequence is given 2.4 s. Left alone it reaches its
            // last frame and the structure stands finished waiting out the rest.
            modelPass.stretchClip(body, ALLIED_RISE_SECONDS);
        } else if (style == BUILD_SOVIET) {
            final int cage = modelIndexForIgnoreCase(type + "Scaffold");
            if (cage >= 0) {
                unitBuildExtra[index] = cage;
                modelPass.restartClip(cage);
                // The cage clip is 500 frames of a crane hook at 24 fps - about
                // twenty seconds of asset time for a three-and-a-bit second
                // sequence. Stretch it over the window it is actually on screen
                // for, so the hook lowers once and lifts once instead of
                // standing still.
                modelPass.stretchClip(cage, SOVIET_SCAFFOLD_SECONDS);
            }
        } else if (style == BUILD_JAPAN) {
            final int egg = modelIndexForIgnoreCase(type + "Egg");
            if (egg >= 0) {
                unitBuildExtra[index] = egg;
                modelPass.restartClip(egg);
            }
        }
        Log.i("ra3port", String.format(Locale.US, "build %s: style %d, extra %d",
                type, style, unitBuildExtra[index]));
    }

    /** Ages every construction sequence; the visuals are derived per frame. */
    private void stepBuilds(float dt) {
        if (unitBuildStyle == null) return;
        for (int i = 0; i < instanceCount; ++i) {
            final byte style = unitBuildStyle[i];
            if (style == BUILD_NONE) continue;
            // The scale divides: 6 makes the sequence six times longer, which is
            // what a screenshot pass needs, not six times faster.
            unitBuildAge[i] += dt / buildTimeScale;
            final float done = style == BUILD_SOVIET ? SOVIET_SCAFFOLD_SECONDS
                    : style == BUILD_JAPAN ? JAPAN_EGG_SECONDS + JAPAN_UNPACK_SECONDS
                    : ALLIED_RISE_SECONDS;
            if (unitBuildAge[i] >= done) unitBuildStyle[i] = BUILD_NONE;
        }
    }

    /**
     * Turns the per-instance build clock into what the model pass draws: a
     * scale multiplier, an extra mesh, and how much of each is standing.
     *
     * <p>Allied structures need only the clip - their `_BLD` body lifts its own
     * parts out of the ground. The other two sides have no such clip in the
     * data (V91 looked), so both are staged here instead of appearing whole:
     *
     * <ul>
     * <li>Soviet - the cage goes up from the ground (0-1.2 s) as if being
     * erected, the building assembles inside it (0.5-2.7 s), then the cage is
     * taken down from the top (2.7-3.4 s).</li>
     * <li>Imperial - the pod stands complete, then the building pushes out of
     * it from the bottom up while the pod peels away from the top down.</li>
     * </ul>
     */
    private void prepareBuildVisuals() {
        if (unitBuildStyle == null) return;
        if (buildScaleBuf == null || buildScaleBuf.length < instanceCount) {
            final int n = Math.max(32, instanceCount);
            buildScaleBuf = new float[n];
            buildExtraBuf = new int[n];
            buildCutBuf = new float[n];
            buildCutExtraBuf = new float[n];
        }
        for (int i = 0; i < instanceCount; ++i) {
            float s = 1f;
            int extra = -1;
            float cutBody = -1f;
            float cutExtra = -1f;
            final byte style = unitBuildStyle[i];
            final float age = unitBuildAge[i];
            if (style == BUILD_SOVIET) {
                extra = unitBuildExtra[i];
                // Erect the cage, then take it down again. The dismantle is
                // subtracted from the top rather than the rise, so the net cut
                // never goes back up through the middle of the sequence.
                final float up = sweep(age, 0f, SOVIET_SCAFFOLD_SECONDS * 0.35f);
                final float down = sweep(age, SOVIET_SCAFFOLD_SECONDS * 0.79f,
                        SOVIET_SCAFFOLD_SECONDS);
                cutExtra = down > 0f ? 1f - down : up;
                cutBody = sweep(age, SOVIET_SCAFFOLD_SECONDS * 0.15f,
                        SOVIET_SCAFFOLD_SECONDS * 0.79f);
            } else if (style == BUILD_JAPAN) {
                extra = unitBuildExtra[i];
                if (age < JAPAN_EGG_SECONDS) {
                    s = 0.0006f;   // the pod is the structure until it opens
                    cutExtra = 1f;
                } else {
                    final float p = Math.min(1f,
                            (age - JAPAN_EGG_SECONDS) / JAPAN_UNPACK_SECONDS);
                    // The building grows out of the pod; the pod shell is
                    // removed from the top down as it does. Scaling the body up
                    // from 0.55 read as a balloon inflating, not as unpacking.
                    cutBody = p;
                    cutExtra = 1f - p;
                    if (p >= 1f) extra = -1;
                }
            }
            buildScaleBuf[i] = s;
            buildExtraBuf[i] = extra;
            buildCutBuf[i] = cutBody;
            buildCutExtraBuf[i] = cutExtra;
            if (buildTrace && style != BUILD_NONE
                    && (buildTraceClock -= 1) <= 0) {
                Log.i("ra3port", String.format(Locale.US,
                        "build #%d style %d age %.2f cut body %.2f extra %.2f",
                        i, style, age, cutBody, cutExtra));
                buildTraceClock = 60;
            }
        }
        modelPass.setBuildVisuals(buildScaleBuf, buildExtraBuf);
        modelPass.setBuildCuts(buildCutBuf, buildCutExtraBuf);
    }

    /** Normalised position of {@code age} inside [from, to], clamped to 0..1. */
    private static float sweep(float age, float from, float to) {
        if (to <= from) return 1f;
        if (age <= from) return 0f;
        if (age >= to) return 1f;
        return (age - from) / (to - from);
    }

    private void spawnUnit(String type, int team, float ox, float oz, boolean paid) {
        if (instanceData == null || modelPass == null || !modelPass.ready()) return;
        final int model = modelIndexForIgnoreCase(type);
        if (model < 0) {
            // The pack for this map does not carry the mesh (a tutorial pack
            // has no superweapon, say). Refund rather than bank the credits:
            // the order silently vanishing is the worst of the three options,
            // and it is what used to happen to a $3000 structure.
            final int cost = paid ? Math.round(GameData.cost(type)) : 0;
            if (cost > 0 && team == com.qzrsa.ra3port.Player.team()) {
                com.qzrsa.ra3port.Economy.add(cost);
                status = "本图缺少模型，已退款: " + type;
            } else {
                status = "单位模型缺失: " + type;
            }
            Log.w("ra3port", "spawn: no mesh for " + type + " (refunded " + cost + ")");
            return;
        }
        final float angle = spawnCounter * 2.399f;
        // Ring radius follows the model: soldiers can stand close enough to be
        // inside each other's AttackRange, buildings get a berth wide enough
        // not to intersect.
        //
        // A structure gets no ring at all. The ring exists so three riflemen
        // ordered at once do not stack; a building is ordered one at a time and
        // the player picked the cell with a finger, so a 2.5-radius offset put
        // the barracks a fifth of a screen away from the tap - and on a canal
        // bank, straight into the water.
        final boolean isStructure = GameData.isStructure(type);
        final float radius = isStructure ? 0f
                : Math.max(0.012f, modelPass.radiusOf(model) * modelScale * 2.5f);
        float cx = Float.isNaN(ox) ? targetX : ox;
        float cz = Float.isNaN(oz) ? targetZ : oz;
        // A bought unit walks out of the building that makes it. It used to
        // appear in a ring around the camera target, which read as the game
        // conjuring tanks out of the ground - retail's loop is "the barracks
        // makes men, the men come out of the door".
        boolean fromDoor = false;
        if (!isStructure && paid && Float.isNaN(ox)) {
            final float[] door = factoryDoor(type, team);
            if (door != null) {
                cx = door[0];
                cz = door[1];
                fromDoor = true;
            }
        }
        final float x = Math.max(-0.995f, Math.min(0.995f,
                cx + (float) Math.cos(angle) * radius));
        final float z = Math.max(-0.995f, Math.min(0.995f,
                cz + (float) Math.sin(angle) * radius));
        // A naval yard ordered into a harbour floats on its own pontoon. Every
        // other structure refuses water at the placement cursor, so this is the
        // only branch that lifts anything onto the surface - a barracks that
        // somehow arrives wet stands on the bed, which reads as a map bug
        // rather than as a pad that was never in the game.
        final boolean decked = isStructure && GameData.isWaterStructure(type)
                && underWater(x, z);
        final float y = decked ? waterSurfaceY() + 0.0016f
                : groundY(x, z) + SPAWN_LIFT;
        Log.i("ra3port", String.format(Locale.US, "delivery %s -> %.3f,%.3f %s",
                type, x, z, fromDoor ? "at the factory door" : "beside the camera"));
        final int old = instanceCount;
        ensureUnitArrays(old);
        instanceData = java.util.Arrays.copyOf(instanceData, (old + 1) * 5);
        final int o = old * 5;
        instanceData[o] = model;
        instanceData[o + 1] = x;
        instanceData[o + 2] = y;
        instanceData[o + 3] = z;
        instanceData[o + 4] = angle;
        if (decked) {
            addDeck(x, z, y, modelPass.radiusOf(model) * modelScale * 1.35f, angle, old);
        }
        // instanceCount is published last, at the end of this method. Bumping it
        // here opened a window in which the map said "one more instance than the
        // gameplay arrays have" - and the HUD thread, the AI and the side panel
        // all read those arrays against this count. It crashed the AI's base
        // pick with an index out of range on exactly that window.

        unitMove = java.util.Arrays.copyOf(unitMove, old + 1);
        unitHome = java.util.Arrays.copyOf(unitHome, (old + 1) * 2);
        unitPhase = java.util.Arrays.copyOf(unitPhase, old + 1);
        unitPathX = java.util.Arrays.copyOf(unitPathX, (old + 1) * MAX_PATH_POINTS);
        unitPathZ = java.util.Arrays.copyOf(unitPathZ, (old + 1) * MAX_PATH_POINTS);
        unitPathCount = java.util.Arrays.copyOf(unitPathCount, old + 1);
        unitPathHead = java.util.Arrays.copyOf(unitPathHead, old + 1);
        unitSelected = java.util.Arrays.copyOf(unitSelected, old + 1);
        selectedList = java.util.Arrays.copyOf(selectedList, old + 1);
        unitMove[old] = travels(type, model);
        unitHome[old * 2] = x;
        unitHome[old * 2 + 1] = z;
        unitPhase[old] = old * 2.399f;
        // A delivery selects itself so the player can place it at once, but an
        // enemy drop (the debug hostile wave) must not join the player's group.
        final boolean ownSpawn = playerTeam < 0 || team < 0 || team == playerTeam;
        unitSelected[old] = ownSpawn;
        if (ownSpawn) selectedList[selectedCount++] = old;
        // Combat state grows with the instance array. A delivery inherits the
        // side that ordered it, which is what makes two built units fight when
        // they come from different tabs.
        unitHp = java.util.Arrays.copyOf(unitHp == null ? new float[0] : unitHp, old + 1);
        unitHpMax = java.util.Arrays.copyOf(unitHpMax == null ? new float[0] : unitHpMax, old + 1);
        unitTeam = java.util.Arrays.copyOf(unitTeam == null ? new byte[0] : unitTeam, old + 1);
        unitCool = java.util.Arrays.copyOf(unitCool == null ? new float[0] : unitCool, old + 1);
        unitStun = java.util.Arrays.copyOf(unitStun == null ? new float[0] : unitStun, old + 1);
        unitShield = java.util.Arrays.copyOf(
                unitShield == null ? new float[0] : unitShield, old + 1);
        unitDead = java.util.Arrays.copyOf(unitDead == null ? new boolean[0] : unitDead, old + 1);
        unitTarget = java.util.Arrays.copyOf(unitTarget == null ? new int[0] : unitTarget, old + 1);
        unitHpBase = java.util.Arrays.copyOf(
                unitHpBase == null ? new float[0] : unitHpBase, old + 1);
        unitXp = java.util.Arrays.copyOf(unitXp == null ? new float[0] : unitXp, old + 1);
        unitRank = java.util.Arrays.copyOf(unitRank == null ? new byte[0] : unitRank, old + 1);
        unitStructure = java.util.Arrays.copyOf(
                unitStructure == null ? new boolean[0] : unitStructure, old + 1);
        unitYard = java.util.Arrays.copyOf(
                unitYard == null ? new boolean[0] : unitYard, old + 1);
        unitBuildStyle = java.util.Arrays.copyOf(
                unitBuildStyle == null ? new byte[0] : unitBuildStyle, old + 1);
        unitBuildAge = java.util.Arrays.copyOf(
                unitBuildAge == null ? new float[0] : unitBuildAge, old + 1);
        unitBuildExtra = java.util.Arrays.copyOf(
                unitBuildExtra == null ? new int[0] : unitBuildExtra, old + 1);
        unitBuildExtra[old] = -1;
        resetCombatSlot(old);
        if (team >= 0) unitTeam[old] = (byte) team;
        if (unitStructure[old]) startBuildSequence(old, type);
        // Economy state grows with the instance array. A built refinery joins
        // the dump-site list; a miner starts the harvest loop immediately.
        unitHarvState = java.util.Arrays.copyOf(
                unitHarvState == null ? new byte[0] : unitHarvState, old + 1);
        harvNoOre = java.util.Arrays.copyOf(
                harvNoOre == null ? new boolean[0] : harvNoOre, old + 1);
        unitHarvLoad = java.util.Arrays.copyOf(
                unitHarvLoad == null ? new float[0] : unitHarvLoad, old + 1);
        unitHarvNode = java.util.Arrays.copyOf(
                unitHarvNode == null ? new int[0] : unitHarvNode, old + 1);
        unitHarvHold = java.util.Arrays.copyOf(
                unitHarvHold == null ? new float[0] : unitHarvHold, old + 1);
        final String lower = type.toLowerCase(Locale.US);
        // Every refinery is a dump site, but only for its own side (V79): the
        // list carries the owner so a player's truck never drives into an
        // enemy base to unload and a computer's truck never pays the player.
        // Entries from the map itself carry -1, which reads as the player's.
        if (lower.contains("refinery") && !lower.contains("collapse")) {
            refineries.add(new float[]{x, z, team, old});
            Log.i("ra3port", "economy: refinery built at "
                    + String.format(Locale.US, "%.3f,%.3f", x, z)
                    + " for team " + team);
        }
        unitHarvState[old] = (byte) (isMinerType(type) ? HARV_IDLE : -1);
        // Every array covers the new slot now, so it is safe to announce it.
        instanceCount = old + 1;
        final WeaponData.Weapon w = WeaponData.weapon(type);
        ++spawnCounter;
        lastSpawn = type;
        Log.i("ra3port", "spawn " + type + " model=" + model + " team=" + team + " at "
                + String.format(Locale.US, "%.3f,%.3f,%.3f", x, y, z)
                + (w == null ? " (unarmed)" : String.format(Locale.US,
                        " (dmg %.0f %s, range %.0f)", w.damage, w.typeName, w.range))
                + (paid ? " (paid)" : "")
                + " (instances " + instanceCount + ")");
    }

    /** Makes sure the per-instance gameplay arrays cover {@code n} slots. */
    private void ensureUnitArrays(int n) {
        if (unitMove != null && unitMove.length >= n) return;
        unitMove = new boolean[n];
        unitHome = new float[n * 2];
        unitPhase = new float[n];
        unitPathX = new float[n * MAX_PATH_POINTS];
        unitPathZ = new float[n * MAX_PATH_POINTS];
        unitPathCount = new int[n];
        unitPathHead = new int[n];
        unitSelected = new boolean[n];
        selectedList = new int[n];
        selectedCount = 0;
        if (instanceData == null) return;
        for (int i = 0; i < Math.min(n, instanceCount); ++i) {
            final int o = i * 5;
            if (!travels(unitTypeName(i), (int) instanceData[o])) continue;
            unitMove[i] = true;
            unitHome[i * 2] = instanceData[o + 1];
            unitHome[i * 2 + 1] = instanceData[o + 3];
            unitPhase[i] = i * 2.399f;
        }
    }

    /** Render-space ground height under a world x/z pair. */
    private float groundY(float x, float z) {
        final short[] h = heights;
        final int w = gridWidth;
        final int ht = gridHeight;
        if (h == null || w < 2 || ht < 2 || h.length < w * ht) return targetY;
        final float half = Math.max(w, ht) / 2f;
        int gx = Math.round(x * half + w / 2f);
        int gy = Math.round(z * half + ht / 2f);
        gx = Math.max(0, Math.min(w - 1, gx));
        gy = Math.max(0, Math.min(ht - 1, gy));
        return mapY(h[gy * w + gx] & 0xffff);
    }

    /** Water surface in render space, {@code NaN} when the map has no water. */
    private float waterSurfaceY() {
        if (!waterEnabled || waterLevel < 0 || waterHeight <= 0f) return Float.NaN;
        return mapY(waterLevel);
    }

    /** True when the ground at this point is under the water plane. */
    private boolean underWater(float x, float z) {
        if (!waterEnabled || waterLevel < 0) return false;
        return aiWet(x, z);
    }

    /**
     * Records the pontoon a naval yard floats on.
     *
     * @param radius half the hull's long axis, or 0 to derive it from the mesh
     * @param yaw    the hull's heading, so the rectangle follows the model
     * @param inst   the instance it belongs to, or -1 while unknown
     */
    private void addDeck(float x, float z, float y, float radius, float yaw, int inst) {
        decks.add(new float[]{x, z, y, radius, yaw, inst});
        decksDirty = true;
        Log.i("ra3port", String.format(Locale.US,
                "pontoon %.3f,%.3f at y %.4f r %.3f yaw %.2f inst %d",
                x, z, y, radius, yaw, inst));
    }

    /**
     * Emits the pontoons: a deck, a rim and four piles down to the bed.
     * Rebuilt only when one appears - there are a handful per map, so the cost
     * never shows up in a frame profile.
     */
    private void drawDecks() {
        if (decks.isEmpty()) return;
        if (decksDirty || deckBuffer == null) {
            buildDecks();
            if (deckBuffer == null || deckVertexCount == 0) return;
        }
        GLES20.glUniform1f(texturedHandle, 0f);
        bindVertexLayout(deckBuffer, 0);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, deckVertexCount);
    }

    /**
     * Geometry of one pontoon, in the hull's own frame.
     *
     * <p>A rectangle, not a disc. The first version drew a 26-sided slab nearly
     * twice the building's width, so a barracks on a canal looked like it had
     * been parked on a manhole cover - and it went under every structure, which
     * was the real mistake: retail only ever floats the naval yard.
     */
    private void buildDecks() {
        decksDirty = false;
        // Per pontoon: 2 deck triangles, 4 rim quads, 4 piles x 4 faces.
        final int per = 6 + 4 * 6 + 4 * 4 * 6;
        final int total = decks.size() * per * 12;   // floats
        if (deckBuffer == null || deckBuffer.capacity() < total) {
            deckBuffer = ByteBuffer.allocateDirect(total * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();
        }
        deckBuffer.clear();
        int v = 0;
        for (int d = 0; d < decks.size(); ++d) {
            final float[] deck = decks.get(d);
            final float x = deck[0], z = deck[1], y = deck[2];
            float r = deck[3];
            if (r <= 0f) {
                final int inst = (int) deck[5];
                r = inst >= 0 && inst < instanceCount && instanceData != null
                        ? Math.max(0.011f, modelPass.radiusOf((int) instanceData[inst * 5])
                                * modelScale * 1.30f)
                        : 0.017f;
            }
            final float yaw = deck[4];
            final float c = (float) Math.cos(yaw), s = (float) Math.sin(yaw);
            // Long axis along the hull, beam across it. 1.22 / 0.95 of the
            // model's half extent leaves the rim a hand's width of walkway.
            final float hw = r * 1.22f;
            final float hd = r * 0.95f;
            final float[] uu = {-hw, hw, hw, -hw};
            final float[] ww = {-hd, -hd, hd, hd};
            final float[] px = new float[4], pz = new float[4];
            for (int k = 0; k < 4; ++k) {
                px[k] = x + uu[k] * c - ww[k] * s;
                pz[k] = z + uu[k] * s + ww[k] * c;
            }
            final float deckTop = y;
            final float bed = Math.min(groundY(x, z), deckTop - DECK_SKIRT);
            final float skirtBottom = Math.max(bed, deckTop - DECK_SKIRT);
            // Deck: two triangles of wet concrete.
            for (int k = 1; k < 3; ++k) {
                deckVert(px[0], deckTop, pz[0], 0f, 0f, 0f, 0.46f, 0.45f, 0.41f); ++v;
                deckVert(px[k], deckTop, pz[k], 0f, 0f, 0f, 0.46f, 0.45f, 0.41f); ++v;
                deckVert(px[k + 1], deckTop, pz[k + 1], 0f, 0f, 0f, 0.46f, 0.45f, 0.41f); ++v;
            }
            // Rim: the edge you see from the shore.
            final float rimH = deckTop - skirtBottom;
            for (int k = 0; k < 4; ++k) {
                final int n = (k + 1) & 3;
                final float ex = px[n] - px[k], ez = pz[n] - pz[k];
                final float len = Math.max(1e-5f, (float) Math.sqrt(ex * ex + ez * ez));
                final float nx = ez / len, nz = -ex / len;
                deckSide(px[k], deckTop, pz[k], px[n], deckTop, pz[n],
                        rimH, nx, nz, 0.42f); ++v;
            }
            // Piles: four square columns from the rim down to the bed.
            for (int p = 0; p < 4; ++p) {
                final float pu = uu[p] * 0.84f, pw = ww[p] * 0.84f;
                final float cx0 = x + pu * c - pw * s;
                final float cz0 = z + pu * s + pw * c;
                final float pr = Math.max(0.0015f, r * 0.13f);
                final float h = skirtBottom - bed + 0.002f;
                if (h <= 0f) continue;
                for (int side = 0; side < 4; ++side) {
                    final double sa = side * Math.PI * 0.5 + 0.7854;
                    final float ux = (float) Math.cos(sa), uz = (float) Math.sin(sa);
                    final float ax = cx0 + (ux - uz) * pr, az = cz0 + (uz + ux) * pr;
                    final float bx = cx0 + (ux + uz) * pr, bz = cz0 + (uz - ux) * pr;
                    deckSide(ax, skirtBottom + h, az, bx, skirtBottom + h, bz,
                            h, ux, uz, 0.30f); ++v;
                }
            }
        }
        deckVertexCount = v;
        deckBuffer.position(0);
    }

    /** One triangle fan vertex of the slab: position, colour, dummy uv, up normal. */
    private void deckVert(float cx, float y, float cz, float ox, float oy, float oz,
                          float r, float g, float b) {
        deckBuffer.put(cx + ox).put(y + oy).put(cz + oz);
        deckBuffer.put(r).put(g).put(b).put(1f);
        deckBuffer.put(0f).put(0f);
        deckBuffer.put(0f).put(1f).put(0f);
        deckBuffer.put(0f).put(0f).put(0f);
    }

    /** One quad of a vertical skirt or pile face, wound outward. */
    private void deckSide(float ax, float ay, float az, float bx, float by, float bz,
                          float h, float nx, float nz, float shade) {
        final float ar = shade * 0.62f + 0.30f, ag = shade * 0.60f + 0.30f, ab = shade * 0.55f + 0.29f;
        final float[] xs = {ax, bx, bx, ax, bx, ax};
        final float[] ys = {ay, by, by - h, ay, by - h, ay - h};
        final float[] zs = {az, bz, bz, az, bz, az};
        for (int i = 0; i < 6; ++i) {
            deckBuffer.put(xs[i]).put(ys[i]).put(zs[i]);
            deckBuffer.put(ar).put(ag).put(ab).put(1f);
            deckBuffer.put(0f).put(0f);
            deckBuffer.put(nx).put(0f).put(nz);
            deckBuffer.put(0f).put(0f).put(0f);
        }
    }

    /**
     * Walks every unit around a small circle.
     *
     * <p>{@link ModelPass} watches the instance positions and picks the idle or
     * the move segment on its own, so a wrong radius or heading shows up
     * immediately as feet sliding on the ground.
     */
    private void updateUnits(float dt) {
        if (unitMove == null || dt <= 0f) return;
        if (unitsPatrol) unitClock += dt;
        for (int i = 0; i < instanceCount; ++i) {
            if (!unitMove[i]) continue;
            if (unitStun != null && i < unitStun.length && unitStun[i] > 0f) continue;
            // Miners run the harvest loop instead of wandering; their income
            // is what makes the build bar's balance move.
            if (unitHarvState != null && i < unitHarvState.length
                    && unitHarvState[i] >= 0) {
                updateHarvester(i, dt);
                continue;
            }
            final int o = i * 5;
            final int head = unitPathHead[i];
            if (head < unitPathCount[i]) {
                // Ordered: drive to the head of the queue, then advance to the
                // next waypoint. Ground taps append, so a group can be sent down
                // a route before the first leg is finished.
                final int pi = i * MAX_PATH_POINTS + head;
                final float dx = unitPathX[pi] - instanceData[o + 1];
                final float dz = unitPathZ[pi] - instanceData[o + 3];
                final float d = (float) Math.sqrt(dx * dx + dz * dz);
                final float step = UNIT_SPEED * dt * speedMulOf(i);
                if (d <= step || d < 1e-4f) {
                    instanceData[o + 1] = unitPathX[pi];
                    instanceData[o + 3] = unitPathZ[pi];
                    unitPathHead[i] = head + 1;
                } else {
                    instanceData[o + 1] += dx / d * step;
                    instanceData[o + 3] += dz / d * step;
                    // Forward is -Z before any rotation and draw() rotates by
                    // -yaw, so the heading that looks along (dx, dz) is
                    // atan2(dx, -dz).
                    instanceData[o + 4] = (float) Math.atan2(dx, -dz);
                }
                continue;
            }
            // No order: wander, unless the demo is frozen.
            if (!unitsPatrol) continue;
            final double a = unitPhase[i] + unitClock * UNIT_PATROL_RATE;
            final float ca = (float) Math.cos(a);
            final float sa = (float) Math.sin(a);
            instanceData[o + 1] = unitHome[i * 2] + ca * UNIT_PATROL_RADIUS;
            instanceData[o + 3] = unitHome[i * 2 + 1] + sa * UNIT_PATROL_RADIUS;
            // skinned vertices are Y-up with the model's front on -Z, and draw()
            // rotates by -yaw, so the heading that points along the tangent
            // (-sin a, cos a) is yaw = a - pi.
            instanceData[o + 4] = (float) (a - Math.PI);
        }
    }

    /**
     * Harvester state machine. Idle miners look for the nearest node with ore
     * left, walk to it (a single straight-line waypoint - the walker already
     * handles the leg and snaps onto its end), hold there while the load fills
     * at {@link #ORE_MINE_RATE}, then carry {@link #ORE_LOAD_MAX} to the
     * nearest refinery and bank it in {@link Economy}. Nodes deplete: a dry
     * node is skipped and mining stops early when the reserve runs out.
     */
    private void updateHarvester(int i, float dt) {
        if (unitDead != null && i < unitDead.length && unitDead[i]) return;
        final int o = i * 5;
        final float x = instanceData[o + 1];
        final float z = instanceData[o + 3];
        switch (unitHarvState[i]) {
            case HARV_IDLE: {
                final int node = nearestOre(x, z);
                if (node < 0) {
                    // No ore on this map, or every node is dry. Standing still
                    // is right, but silent: a truck that neither moves nor
                    // banks looks like a broken truck in a logcat.
                    if (harvNoOre != null && i < harvNoOre.length && !harvNoOre[i]) {
                        harvNoOre[i] = true;
                        Log.i("ra3port", "harvester " + i
                                + ": no ore left on this map, standing by");
                    }
                    return;
                }
                if (harvNoOre != null && i < harvNoOre.length) harvNoOre[i] = false;
                unitHarvNode[i] = node;
                final float[] p = oreNodes.get(node);
                setHarvPath(i, p[0], p[1]);
                unitHarvState[i] = HARV_TO_ORE;
                Log.i("ra3port", "harvester " + i + " -> ore node " + node);
                return;
            }
            case HARV_TO_ORE: {
                // The branch in updateUnits skips the shared walker, so the
                // harvest loop advances its own legs.
                if (walkStep(i, dt)) unitHarvState[i] = HARV_MINING;
                return;
            }
            case HARV_MINING: {
                if (unitHarvNode[i] >= oreReserve.length) {
                    unitHarvState[i] = HARV_IDLE;
                    return;
                }
                final float take = Math.min(ORE_MINE_RATE * dt,
                        Math.min(oreReserve[unitHarvNode[i]],
                                ORE_LOAD_MAX - unitHarvLoad[i]));
                oreReserve[unitHarvNode[i]] -= take;
                unitHarvLoad[i] += take;
                if (oreReserve[unitHarvNode[i]] <= 0f) sinkOreNode(unitHarvNode[i]);
                if (unitHarvLoad[i] >= ORE_LOAD_MAX - 1e-3f
                        || oreReserve[unitHarvNode[i]] <= 0f) {
                    final int ref = nearestRefinery(x, z, harvTeam(i));
                    if (ref < 0) return;   // nothing to dump into yet: hold
                    final float[] p = refineries.get(ref);
                    setHarvPath(i, p[0], p[1]);
                    unitHarvState[i] = HARV_TO_REF;
                }
                return;
            }
            case HARV_TO_REF: {
                if (walkStep(i, dt)) {
                    final int banked = Math.round(unitHarvLoad[i]);
                    unitHarvLoad[i] = 0f;
                    unitHarvState[i] = HARV_IDLE;
                    final int team = harvTeam(i);
                    final boolean own = team < 0 || playerTeam < 0 || team == playerTeam;
                    if (own) {
                        Economy.add(banked);
                        Log.i("ra3port", "harvester " + i + " banked $" + banked
                                + " (balance " + Economy.get() + ")");
                    } else {
                        // A computer's truck pays the computer. This is the
                        // income V78 faked with a flat rate, now a real load
                        // on a road the player can cut.
                        aiBank[team] += banked;
                        aiMined[team] += banked;
                        Log.i("ra3port", "harvester " + i + " banked $" + banked
                                + " for " + AI_SIDE_LABEL[team]
                                + " (bank " + (int) aiBank[team]
                                + ", mined " + (int) aiMined[team] + ")");
                    }
                }
                return;
            }
            default:
                return;
        }
    }

    /** A miner is any unit whose type name carries the miner keyword. */
    private static boolean isMinerType(String type) {
        return type != null && type.toLowerCase(Locale.US).contains("miner");
    }

    /** The side a truck belongs to; -1 for the player's side. */
    private int harvTeam(int unit) {
        return unitTeam != null && unit < unitTeam.length ? unitTeam[unit] : -1;
    }

    /**
     * Nearest dump this side may unload into.
     *
     * <p>An entry carrying -1 came with the map and belongs to the player - the
     * object record has no owner field, and the only hand that could have put a
     * refinery down before the match started is the one playing. A computer
     * therefore only ever unloads into a refinery it built itself, which is why
     * it buys one before it buys a truck.
     */
    private int nearestRefinery(float x, float z, int team) {
        final boolean playerSide = team < 0 || playerTeam < 0 || team == playerTeam;
        int best = -1;
        float bestD = Float.MAX_VALUE;
        for (int i = 0; i < refineries.size(); ++i) {
            final float[] p = refineries.get(i);
            final int owner = p.length > 2 ? (int) p[2] : -1;
            final boolean usable = playerSide ? (owner < 0 || owner == team)
                    : owner == team;
            if (!usable) continue;
            if (!refineryAlive(i)) continue;
            final float d = (p[0] - x) * (p[0] - x) + (p[1] - z) * (p[1] - z);
            if (d < bestD) { bestD = d; best = i; }
        }
        return best;
    }

    /**
     * Which dump a newly built truck should start from.
     *
     * <p>Nearest-to-base would send every truck ever bought into the home
     * field - which is exactly the field that runs dry first - and leave a
     * freshly built outpost refinery standing idle with its ore untouched.
     *
     * <p>So the choice is by work, not by distance: each dump is credited the
     * ore of every node it is the nearest dump to, divided by the trucks it
     * already has. A rich field with no truck scores highest and gets the new
     * hauler; a field that has been mined out scores nothing and loses it.
     *
     * <p>Two simpler rules were tried first and both kept the truck at home
     * (V81): "fewest trucks parked at the wall" scores zero for every dump,
     * because a working hauler is out at the ore face 0.2-0.3 away; and "fewest
     * trucks, tie to the nearest dump" hands the tie to the home yard every
     * time, which is the one dump that needed the truck least.
     */
    private int aiMinerDump(int team) {
        int dumps = 0;
        for (int i = 0; i < refineries.size(); ++i) {
            final float[] p = refineries.get(i);
            if (p.length <= 2 || (int) p[2] != team || !refineryAlive(i)) continue;
            ++dumps;
        }
        if (dumps == 0) return -1;
        final float[] px = new float[dumps];
        final float[] pz = new float[dumps];
        final int[] entry = new int[dumps];
        int n = 0;
        for (int i = 0; i < refineries.size(); ++i) {
            final float[] p = refineries.get(i);
            if (p.length <= 2 || (int) p[2] != team || !refineryAlive(i)) continue;
            px[n] = p[0];
            pz[n] = p[1];
            entry[n] = i;
            ++n;
        }
        final float[] ore = new float[n];
        if (oreNodes != null && oreReserve != null) {
            for (int i = 0; i < oreNodes.size() && i < oreReserve.length; ++i) {
                if (oreReserve[i] <= 0f) continue;
                final float[] node = oreNodes.get(i);
                int near = 0;
                float nearD = Float.MAX_VALUE;
                for (int d = 0; d < n; ++d) {
                    final float dd = (px[d] - node[0]) * (px[d] - node[0])
                            + (pz[d] - node[1]) * (pz[d] - node[1]);
                    if (dd < nearD) { nearD = dd; near = d; }
                }
                ore[near] += oreReserve[i];
            }
        }
        final int[] trucks = new int[n];
        for (int u = 0; u < instanceCount; ++u) {
            if (unitDead[u] || unitHp[u] <= 0f || unitTeam[u] != team) continue;
            if (!isMinerType(unitTypeName(u))) continue;
            final float ux = instanceData[u * 5 + 1];
            final float uz = instanceData[u * 5 + 3];
            int near = 0;
            float nearD = Float.MAX_VALUE;
            for (int d = 0; d < n; ++d) {
                final float dd = (px[d] - ux) * (px[d] - ux) + (pz[d] - uz) * (pz[d] - uz);
                if (dd < nearD) { nearD = dd; near = d; }
            }
            ++trucks[near];
        }
        int best = 0;
        float bestScore = -1f;
        for (int d = 0; d < n; ++d) {
            final float score = ore[d] / (trucks[d] + 1f);
            if (score > bestScore) {
                bestScore = score;
                best = d;
            }
        }
        return entry[best];
    }

    /**
     * Whether a dump site is still standing.
     *
     * <p>Entries carry the instance they were built as (see {@code spawnUnit}),
     * so this is a hit-point question rather than a list-maintenance one.
     * An entry with no instance - a map refinery whose mesh never resolved -
     * stays valid: it is a landmark and a dump in the object list, and nothing
     * in this engine can destroy something that has no hit points.
     */
    private boolean refineryAlive(int ref) {
        if (ref < 0 || ref >= refineries.size()) return false;
        final float[] p = refineries.get(ref);
        final int inst = p.length > 3 ? (int) p[3] : -1;
        if (inst < 0) return true;
        if (unitDead == null || unitHp == null || inst >= instanceCount) return false;
        return !unitDead[inst] && unitHp[inst] > 0f;
    }

    /**
     * The ore field this side should expand to, or -1 when there is none.
     *
     * <p>"Expanding" in this port is one building on a different spot: the
     * refineries this side owns are the only places its trucks may unload, so a
     * field far from every one of them is a field its trucks cannot work
     * profitably - they spend the load's worth of time on the road. Standing a
     * refinery next to that field turns the same drive into a short one.
     *
     * <p>The score is reserve over distance: ore is shared between sides (one
     * reserve per node for the whole match), so a rich field across the map is
     * worth less than a decent one a little way out. Fields the home refinery
     * already reaches are not candidates at all - a building on top of them
     * costs a dump-site's worth of space and buys nothing.
     */
    private int aiExpandField(int team) {
        if (oreNodes.isEmpty() || oreReserve == null) return -1;
        // The map's own refineries carry owner -1 and belong to the player, so
        // they cannot serve as evidence that this side already has a dump: with
        // no refinery of its own the computer has nowhere to unload at all, and
        // the answer to that is a first refinery, not an expansion.
        int mine = 0;
        for (int i = 0; i < refineries.size(); ++i) {
            final float[] p = refineries.get(i);
            if (p.length > 2 && (int) p[2] == team && refineryAlive(i)) ++mine;
        }
        if (mine == 0) return -1;
        int best = -1;
        float bestScore = 0f;
        for (int i = 0; i < oreNodes.size() && i < oreReserve.length; ++i) {
            if (oreReserve[i] < AI_FIELD_MIN_ORE) continue;
            final float[] p = oreNodes.get(i);
            float near = Float.MAX_VALUE;
            for (int r = 0; r < refineries.size(); ++r) {
                final float[] q = refineries.get(r);
                if (q.length <= 2 || (int) q[2] != team || !refineryAlive(r)) continue;
                final float d = (float) Math.hypot(q[0] - p[0], q[1] - p[1]);
                if (d < near) near = d;
            }
            if (near < AI_FIELD_REACH) continue;
            final float score = oreReserve[i] / (near + 0.15f);
            if (score > bestScore) {
                bestScore = score;
                best = i;
            }
        }
        return best;
    }

    /** Nearest ore node that still holds ore, or -1 when all nodes are dry. */
    private int nearestOre(float x, float z) {
        int best = -1;
        float bestD = Float.MAX_VALUE;
        for (int i = 0; i < oreNodes.size(); ++i) {
            if (oreReserve == null || i >= oreReserve.length || oreReserve[i] <= 0f) {
                continue;
            }
            final float[] p = oreNodes.get(i);
            final float d = (p[0] - x) * (p[0] - x) + (p[1] - z) * (p[1] - z);
            if (d < bestD) { bestD = d; best = i; }
        }
        return best;
    }

    /**
     * A dry node drops its mesh below the terrain, the way the crystals are
     * gone once the field is mined out. The instance Y is only written here
     * and in buildObjects, so one sink sticks.
     */
    private void sinkOreNode(int node) {
        if (oreSunk == null || node < 0 || node >= oreSunk.length || oreSunk[node]) return;
        oreSunk[node] = true;
        if (oreNodeInstance == null || node >= oreNodeInstance.length) return;
        final int inst = oreNodeInstance[node];
        final int o = inst * 5;
        if (inst < 0 || instanceData == null || o + 4 >= instanceData.length) return;
        instanceData[o + 2] -= 0.5f;
        Log.i("ra3port", "ore node " + node + " depleted, mesh sunk");
    }

    /**
     * Roads and dump sites are filtered by owner now ({@link #nearestRefinery}),
     * so the plain "nearest entry" helper went with them: a lookup that ignores
     * the side is exactly the bug V79 fixed.
     */

    /** Replaces a unit's queue with one straight-line leg. */
    private void setHarvPath(int unit, float x, float z) {
        clearPath(unit);
        appendWaypoint(unit, x, z);
    }

    /** Straight-line arrival: the walker snaps onto the last waypoint. */
    private boolean pathDone(int unit) {
        return unitPathCount[unit] == 0 || unitPathHead[unit] >= unitPathCount[unit];
    }

    /**
     * Advances a unit one straight-line leg of its waypoint queue, mirroring
     * the walker in {@link #updateUnits} (which the harvester branch skips).
     *
     * @return true when the queue is exhausted (the unit stands on its target)
     */
    private boolean walkStep(int unit, float dt) {
        final int head = unitPathHead[unit];
        if (head >= unitPathCount[unit]) return true;
        final int o = unit * 5;
        final int pi = unit * MAX_PATH_POINTS + head;
        final float dx = unitPathX[pi] - instanceData[o + 1];
        final float dz = unitPathZ[pi] - instanceData[o + 3];
        final float d = (float) Math.sqrt(dx * dx + dz * dz);
        final float step = UNIT_SPEED * dt * speedMulOf(unit);
        if (d <= step || d < 1e-4f) {
            instanceData[o + 1] = unitPathX[pi];
            instanceData[o + 3] = unitPathZ[pi];
            unitPathHead[unit] = head + 1;
            return unitPathHead[unit] >= unitPathCount[unit];
        }
        instanceData[o + 1] += dx / d * step;
        instanceData[o + 3] += dz / d * step;
        // Same heading convention as updateUnits: forward is -Z before the
        // draw() rotation, so (dx, dz) maps to atan2(dx, -dz).
        instanceData[o + 4] = (float) Math.atan2(dx, -dz);
        return false;
    }

    /**
     * Projects every unit instance to the screen and returns the closest one.
     *
     * <p>Only instances that own a locomotion clip are candidates, so tapping a
     * building still goes through {@link #pickAt}.
     */
    /**
     * Anything that takes part in the fight can be clicked, not just units
     * with a move clip: buildings and clip-less models (the Tsunami has no
     * walk animation in this pack) would otherwise be unselectable. Moving is
     * still gated on {@link #unitMove}, only selection is not.
     */
    private boolean pickable(int i) {
        if (unitTeam == null || i >= unitTeam.length || unitTeam[i] < 0) return false;
        return unitDead == null || i >= unitDead.length || !unitDead[i];
    }

    /**
     * Same as {@link #pickable} plus ownership: only the player's own side can
     * join a selection. Retail never hands you the enemy - selecting one would
     * let the player walk it around and spend its weapons - so an enemy under
     * the finger is a target, not a unit of yours.
     */
    private boolean selectable(int i) {
        if (!pickable(i)) return false;
        return playerTeam < 0 || unitTeam[i] == playerTeam;
    }

    /**
     * Screen footprint of one instance: the axis running from its feet to the
     * top of its model, plus how far the body reaches out from that axis, all
     * in pixels.
     *
     * <p>This is the single geometric definition of "where the unit is on
     * screen". Tapping and box selection both consume it, so the two gestures
     * cannot disagree about which pixels belong to a unit - which is exactly
     * what happened while the box compared the foot point alone and the tap
     * measured to the body.
     *
     * @param minHalfPx floor for the half width; a fingertip needs a generous
     *                  one, a marquee should follow the silhouette
     * @return half width in pixels, or -1 when the instance is behind the eye
     */
    private float projectUnitFootprint(float[] mvp, int i, float minHalfPx,
            float[] base, float[] top) {
        final int o = i * 5;
        final int model = (int) instanceData[o];
        final float x = instanceData[o + 1];
        final float y = instanceData[o + 2];
        final float z = instanceData[o + 3];
        if (!projectToScreen(mvp, x, y, z, base)) return -1f;
        // The model stands up from its ground point: a soldier's chest is
        // drawn well above the feet the instance is placed at.
        final float h = Math.max(0f, modelPass.topOf(model)) * modelScale;
        if (h <= 0f || !projectToScreen(mvp, x, y + h, z, top)) {
            top[0] = base[0];
            top[1] = base[1];
        }
        // Nor is a tank a dot: the radius follows the model's on-screen
        // half-width, so a fingertip on the hull counts as on the tank.
        float half = minHalfPx;
        final float worldR = Math.max(0f, modelPass.radiusOf(model)) * modelScale;
        if (worldR > 0f) {
            final float[] side = viewScratch;
            if (projectToScreen(mvp, x + worldR, y, z, side)) {
                half = Math.min(TAP_RADIUS_MAX_PX, Math.max(half,
                        (float) Math.hypot(side[0] - base[0], side[1] - base[1]) * 0.9f));
            }
        }
        return half;
    }

    public int pickUnitAt(float screenX, float screenY) {
        final float[] mvp = lastMvp;
        if (mvp == null || unitMove == null) return -1;
        int best = -1;
        float bestDist = Float.MAX_VALUE;
        float bestW = Float.MAX_VALUE;
        int nearest = -1;
        float nearestDist = Float.MAX_VALUE;
        float nearestSx = 0f, nearestSy = 0f;
        final float[] base = new float[2];
        final float[] top = new float[2];
        for (int i = 0; i < instanceCount; ++i) {
            if (!pickable(i)) continue;
            final int o = i * 5;
            final float x = instanceData[o + 1];
            final float y = instanceData[o + 2];
            final float z = instanceData[o + 3];
            final float limit = projectUnitFootprint(mvp, i, TAP_RADIUS_PX, base, top);
            if (limit < 0f) continue;
            final float dist = pointToSegment(screenX, screenY, base, top);
            if (dist < nearestDist) {
                nearestDist = dist;
                nearest = i;
                nearestSx = base[0];
                nearestSy = base[1];
            }
            if (dist > limit) continue;
            // Two units under one fingertip: the one nearer the camera wins.
            final float w = Math.abs(mvp[3] * x + mvp[7] * y + mvp[11] * z + mvp[15]);
            if (dist < bestDist - 6f || (dist <= bestDist + 6f && w < bestW)) {
                bestDist = Math.min(dist, bestDist);
                bestW = w;
                best = i;
            }
        }
        // A miss is the interesting case: it says how far the nearest candidate
        // projected from the finger, which is what tells a stale matrix apart
        // from a genuinely empty patch of ground.
        if (best < 0 && nearest >= 0 && nearestDist < MISS_LOG_PX) {
            final int no = nearest * 5;
            final int nm = (int) instanceData[no];
            Log.i("ra3port", String.format(Locale.US,
                    "pick miss at %.0f,%.0f (vp %dx%d): nearest %d %s at %.0f,%.0f = %.0f px"
                            + " cam t %.3f,%.3f yaw %.2f pitch %.2f d %.2f"
                            + " model %d top %.3f r %.3f world %.4f,%.4f,%.4f scale %.5f",
                    screenX, screenY, viewportWidth, viewportHeight,
                    nearest, unitTypeName(nearest), nearestSx, nearestSy, nearestDist,
                    targetX, targetZ, yaw, pitch, distance,
                    nm, modelPass.topOf(nm), modelPass.radiusOf(nm),
                    instanceData[no + 1], instanceData[no + 2], instanceData[no + 3],
                    modelScale));
        }
        return best;
    }

    /** Screen pixel of a world point, or false when it falls behind the eye. */
    private boolean projectToScreen(float[] mvp, float x, float y, float z, float[] out) {
        final float cw = mvp[3] * x + mvp[7] * y + mvp[11] * z + mvp[15];
        if (cw <= 1e-5f) return false;
        final float cx = mvp[0] * x + mvp[4] * y + mvp[8] * z + mvp[12];
        final float cy = mvp[1] * x + mvp[5] * y + mvp[9] * z + mvp[13];
        out[0] = (cx / cw * 0.5f + 0.5f) * viewportWidth;
        out[1] = (1f - (cy / cw * 0.5f + 0.5f)) * viewportHeight;
        return true;
    }

    /** Distance from a point to a screen-space segment (a degenerate one is a dot). */
    private static float pointToSegment(float px, float py, float[] a, float[] b) {
        final float vx = b[0] - a[0];
        final float vy = b[1] - a[1];
        final float wx = px - a[0];
        final float wy = py - a[1];
        final float len2 = vx * vx + vy * vy;
        float t = len2 > 1e-6f ? (wx * vx + wy * vy) / len2 : 0f;
        t = Math.max(0f, Math.min(1f, t));
        final float dx = wx - vx * t;
        final float dy = wy - vy * t;
        return (float) Math.hypot(dx, dy);
    }

    /**
     * Nearest live unit to a world point, used by minimap taps. The radius is
     * in world units (the scene spans -1..1), so the caller converts its
     * fingertip tolerance through the same map rect it drew with.
     */
    public int pickUnitNearWorld(float wx, float wz, float radius) {
        if (instanceData == null || unitMove == null) return -1;
        int best = -1;
        float bestSq = radius * radius;
        for (int i = 0; i < instanceCount; ++i) {
            if (!selectable(i)) continue;
            final int o = i * 5;
            final float dx = instanceData[o + 1] - wx;
            final float dz = instanceData[o + 3] - wz;
            final float d = dx * dx + dz * dz;
            if (d <= bestSq) {
                bestSq = d;
                best = i;
            }
        }
        return best;
    }

    /** Selects exactly one unit by index; returns the status line or null. */
    public String selectUnit(int unit) {
        if (unit < 0 || unit >= instanceCount || !selectable(unit)) return null;
        setSingleSelection(unit);
        Log.i("ra3port", String.format(Locale.US, "minimap tap selects %d (%s)",
                unit, unitTypeName(unit)));
        return getUnitSelectionInfo();
    }

    /**
     * Rubber band from the minimap: every live unit whose ground point falls
     * inside the world rectangle. Same selection semantics as the battlefield
     * box, so a minimap sweep and a screen sweep agree on the group.
     */
    public String selectWorldRect(float x0, float z0, float x1, float z1) {
        if (unitSelected == null || selectedList == null) return null;
        final float left = Math.min(x0, x1);
        final float right = Math.max(x0, x1);
        final float near = Math.min(z0, z1);
        final float far = Math.max(z0, z1);
        java.util.Arrays.fill(unitSelected, false);
        selectedCount = 0;
        for (int i = 0; i < instanceCount; ++i) {
            if (!selectable(i)) continue;
            final int o = i * 5;
            final float x = instanceData[o + 1];
            final float z = instanceData[o + 3];
            if (x < left || x > right || z < near || z > far) continue;
            unitSelected[i] = true;
            selectedList[selectedCount++] = i;
        }
        Log.i("ra3port", "minimap box -> " + selectedCount + " units");
        // An empty sweep keeps the previous group: a fat fingertip should not
        // wipe a selection the player just made.
        if (selectedCount == 0) return "";
        return getUnitSelectionInfo();
    }

    /**
     * Ground point under a screen position, on the plane the camera target sits
     * on. Derived from the orbit state instead of inverting the MVP: the eye and
     * the basis are already known, so the ray is three cross products.
     */
    private float[] groundPoint(float screenX, float screenY) {
        final float cp = (float) Math.cos(pitch);
        final float sp = (float) Math.sin(pitch);
        final float ex = targetX + distance * cp * (float) Math.sin(yaw);
        final float ey = eyeHeight(distance, sp);
        final float ez = targetZ + distance * cp * (float) Math.cos(yaw);
        float fx = targetX - ex, fy = targetY - ey, fz = targetZ - ez;
        final float fl = (float) Math.sqrt(fx * fx + fy * fy + fz * fz);
        if (fl < 1e-6f) return null;
        fx /= fl; fy /= fl; fz /= fl;
        // right = forward x up(0,1,0); up' = right x forward
        float rx = -fz, ry = 0f, rz = fx;
        final float rl = (float) Math.sqrt(rx * rx + rz * rz);
        if (rl < 1e-6f) return null;
        rx /= rl; rz /= rl;
        final float ux = ry * fz - rz * fy;
        final float uy = rz * fx - rx * fz;
        final float uz = rx * fy - ry * fx;
        final float aspect = viewportHeight > 0
                ? (float) viewportWidth / viewportHeight : 1f;
        // Half the vertical FOV, from the same constant the projection uses. It
        // was hard-coded to tan(0.45) - the 0.9 rad FOV this camera had three
        // versions ago - so every pick was made with a 12-degree-narrower cone
        // than the one the frame was drawn with, and the error grew with the
        // distance from the screen centre.
        final float tanHalf = (float) Math.tan(FOV_Y * 0.5f);
        final float ndcX = 2f * screenX / viewportWidth - 1f;
        final float ndcY = 1f - 2f * screenY / viewportHeight;
        final float dx = fx + rx * ndcX * tanHalf * aspect + ux * ndcY * tanHalf;
        final float dy = fy + ry * ndcX * tanHalf * aspect + uy * ndcY * tanHalf;
        final float dz = fz + rz * ndcX * tanHalf * aspect + uz * ndcY * tanHalf;
        // March the ray against the height field rather than dropping it on the
        // plane through the camera target. On flat ground the two agree; on the
        // terraces and canal banks this port is full of they do not, and the
        // plane hit landed a fifth of a screen away from the finger - which is
        // how a footprint could turn red over a patch of grass the player had
        // clearly not tapped.
        if (dy < -1e-6f) {
            float lo = 0f;
            for (float t = 0.02f; t < 12f; t += 0.02f) {
                final float px = ex + dx * t, py = ey + dy * t, pz = ez + dz * t;
                if (Math.abs(px) > 1.0f || Math.abs(pz) > 1.0f) break;
                if (py <= groundY(px, pz)) {
                    float a = lo, b = t;
                    for (int k = 0; k < 10; ++k) {
                        final float mid = (a + b) * 0.5f;
                        if (ey + dy * mid <= groundY(ex + dx * mid, ez + dz * mid)) b = mid;
                        else a = mid;
                    }
                    return new float[]{ex + dx * b, ez + dz * b};
                }
                lo = t;
            }
        }
        if (Math.abs(dy) < 1e-6f) return null;
        final float t = (targetY - ey) / dy;
        if (t <= 0f) return null;
        final float px = ex + dx * t, pz = ez + dz * t;
        // The plane is only a fallback for a ray that grazes past the edge of
        // the height field; outside the map there is nothing to point at.
        if (Math.abs(px) > 1.02f || Math.abs(pz) > 1.02f) return null;
        return new float[]{px, pz};
    }

    /** Clears the current unit group; double-tap reset uses this. */
    public void clearUnitSelection() {
        if (unitSelected != null) java.util.Arrays.fill(unitSelected, false);
        selectedCount = 0;
    }

    /** Human readable summary of the current unit group. */
    public String getUnitSelectionInfo() {
        if (selectedCount == 0) return "";
        if (selectedCount == 1) {
            final int unit = selectedList[0];
            final String type = unitTypeName(unit);
            final String hp = hpText(unit);
            final String desc = GameData.description(type);
            return String.format(Locale.US, "选中 #%d %s%s%s%s%s", unit,
                    GameData.display(type), rankTag(unit),
                    hp.isEmpty() ? "" : " · HP " + hp, unitStats(type),
                    desc.isEmpty() ? "" : "\n" + desc);
        }
        final java.util.LinkedHashMap<String, Integer> counts = new java.util.LinkedHashMap<>();
        float totalHp = 0f;
        int promoted = 0;
        for (int j = 0; j < selectedCount; ++j) {
            final int u = selectedList[j];
            final String name = unitTypeName(u);
            counts.put(name, counts.containsKey(name) ? counts.get(name) + 1 : 1);
            totalHp += GameData.hp(name);
            if (unitRank != null && u < unitRank.length && unitRank[u] > 1) ++promoted;
        }
        final StringBuilder sb = new StringBuilder();
        sb.append("框选 ").append(selectedCount).append(" 个：");
        int shown = 0;
        for (java.util.Map.Entry<String, Integer> e : counts.entrySet()) {
            if (shown++ >= 3) break;
            if (shown > 1) sb.append("、");
            sb.append(GameData.display(e.getKey())).append('×').append(e.getValue());
        }
        if (counts.size() > 3) sb.append("…");
        if (totalHp > 0f) {
            sb.append(String.format(Locale.US, "（总 HP %.0f）", totalHp));
        }
        if (promoted > 0) {
            sb.append(" 含 ").append(promoted).append(" 名已晋升");
        }
        return sb.toString();
    }

    /** " · 老兵" for a promoted unit, empty for a green one. */
    private String rankTag(int unit) {
        if (unitRank == null || unit < 0 || unit >= unitRank.length) return "";
        final int rank = unitRank[unit];
        return rank <= 1 ? "" : " · " + com.qzrsa.ra3port.Veteran.name(rank);
    }

    /** Health / cost / build time, appended to a type name when it is known. */
    private String unitStats(String type) {
        if (!GameData.known(type)) return "";
        final float hp = GameData.hp(type);
        final float cost = GameData.cost(type);
        final float time = GameData.buildTime(type);
        final StringBuilder sb = new StringBuilder();
        if (hp > 0f) sb.append(String.format(Locale.US, " · HP %.0f", hp));
        if (cost > 0f) sb.append(String.format(Locale.US, " · $%.0f", cost));
        if (time > 0f) sb.append(String.format(Locale.US, " · %.0fs", time));
        // Weapon names come from the manifest's own `WeaponTemplate` list, matched
        // by the `<unit><role>` naming rule. The first one is the primary weapon.
        final String weapons = GameData.weapons(type);
        if (!weapons.isEmpty()) {
            final int comma = weapons.indexOf(',');
            sb.append(" · 武器 ").append(shortWeapon(comma < 0 ? weapons : weapons.substring(0, comma)));
        }
        // Decoded firepower: the strongest weapon's damage after the target's
        // own armour, against the three armour families the sidebar mixes.
        final WeaponData.Weapon w = WeaponData.weapon(type);
        if (w != null) {
            sb.append(String.format(Locale.US, " · 伤害 %.0f(%s) 射程 %.0f", w.damage, w.typeName, w.range));
            final String[] probe = {"AlliedAntiInfantryInfantry", "AlliedAntiVehicleVehicleTech1",
                    "AlliedBarracks"};
            final StringBuilder vs = new StringBuilder();
            for (String p : probe) {
                if (vs.length() > 0) vs.append('/');
                vs.append(String.format(Locale.US, "%.0f", w.damage
                        * WeaponData.multiplier(p, w.damageType)));
            }
            sb.append(" 对步/车/建 ").append(vs);
        }
        return sb.toString();
    }

    /** `SovietAntiInfantryInfantryAK47` -> "AK47": the role suffix is the useful part. */
    private static String shortWeapon(String weapon) {
        String tail = weapon;
        for (String s : new String[]{"Allied", "Soviet", "Japan"}) {
            if (tail.startsWith(s)) {
                tail = tail.substring(s.length());
                break;
            }
        }
        // Last camel-case word: an upper-case letter after a lower-case letter,
        // a digit or an underscore. `AK47` therefore stays whole, while
        // `AVT1_MachineGun` reduces to `MachineGun`.
        int word = 0;
        for (int i = 1; i < tail.length(); ++i) {
            if (!Character.isUpperCase(tail.charAt(i))) continue;
            final char prev = tail.charAt(i - 1);
            if (Character.isLowerCase(prev) || Character.isDigit(prev) || prev == '_') {
                word = i;
            }
        }
        final String out = tail.substring(word);
        return out.isEmpty() ? tail : out;
    }

    private String unitTypeName(int index) {
        // Bounded by the array, not by instanceCount: a delivery fills in its
        // slot before the count is published, and naming that slot is the first
        // thing a new instance is asked for.
        final int model = instanceData != null && index >= 0
                && index < instanceData.length / 5
                ? (int) instanceData[index * 5] : -1;
        return packNames != null && model >= 0 && model < packNames.length
                ? packNames[model] : "?";
    }

    private void setSingleSelection(int unit) {
        // One choke point for "this one is now my group": an enemy index can
        // never get here (a tap on the enemy is an attack), but a stale caller
        // must not be able to smuggle one in either.
        if (unitSelected == null || unit < 0 || unit >= instanceCount || !selectable(unit)) {
            clearUnitSelection();
            return;
        }
        java.util.Arrays.fill(unitSelected, false);
        unitSelected[unit] = true;
        selectedList[0] = unit;
        selectedCount = 1;
        clearPath(unit);
        // "select" covers both naming schemes in the retail audio: units use
        // VoiSelecta..g, structures use _selectA. A box select does not come
        // through here, so sweeping 20 units does not shout 20 times.
        if (sfx != null) sfx.selectVoice(unitTypeName(unit), 1f);
    }

    private void clearPath(int unit) {
        if (unitPathCount == null || unit < 0 || unit >= unitPathCount.length) return;
        unitPathCount[unit] = 0;
        unitPathHead[unit] = 0;
    }

    private void appendWaypoint(int unit, float x, float z) {
        if (unitPathCount == null || unit < 0 || unit >= unitPathCount.length) return;
        int head = unitPathHead[unit];
        int count = unitPathCount[unit];
        // Drop already travelled points before appending so a long route can be
        // extended indefinitely without losing the new tail.
        if (head > 0) {
            final int base = unit * MAX_PATH_POINTS;
            System.arraycopy(unitPathX, base + head, unitPathX, base, count - head);
            System.arraycopy(unitPathZ, base + head, unitPathZ, base, count - head);
            count -= head;
            head = 0;
        }
        if (count >= MAX_PATH_POINTS) {
            final int base = unit * MAX_PATH_POINTS;
            System.arraycopy(unitPathX, base + 1, unitPathX, base, count - 1);
            System.arraycopy(unitPathZ, base + 1, unitPathZ, base, count - 1);
            count = MAX_PATH_POINTS - 1;
        }
        final int pi = unit * MAX_PATH_POINTS + count;
        unitPathX[pi] = x;
        unitPathZ[pi] = z;
        unitPathCount[unit] = count + 1;
        unitPathHead[unit] = head;
    }

    /** Long-press drag entry points; the Activity owns the touch timer and overlay. */
    public void beginBoxSelection(float x, float y) {
        // Nothing to store until the drag ends; the overlay draws the rectangle.
        Log.i("ra3port", String.format(Locale.US, "box select begin %.0f,%.0f", x, y));
    }

    /**
     * Selects everything whose <em>body</em> the marquee touches.
     *
     * <p>The box used to keep the foot point alone, so a unit whose feet fell
     * just outside the rectangle - the usual case for a soldier near the edge,
     * whose visible body sits a hundred pixels above the ground point - was
     * left out even though the player had clearly lassoed it. Both gestures now
     * share {@link #projectUnitFootprint}, so "inside the box" and "under the
     * fingertip" mean the same thing.
     */
    public String endBoxSelection(float x0, float y0, float x1, float y1) {
        final float[] mvp = lastMvp;
        if (mvp == null || unitMove == null) return getUnitSelectionInfo();
        if (Math.abs(x1 - x0) < 14f && Math.abs(y1 - y0) < 14f) {
            setSingleSelection(pickUnitAt((x0 + x1) * 0.5f, (y0 + y1) * 0.5f));
            return getUnitSelectionInfo();
        }
        final float left = Math.min(x0, x1);
        final float right = Math.max(x0, x1);
        final float top = Math.min(y0, y1);
        final float bottom = Math.max(y0, y1);
        java.util.Arrays.fill(unitSelected, false);
        selectedCount = 0;
        final float[] base = new float[2];
        final float[] topPt = new float[2];
        // Depth of each hit as it is inserted. The list is kept sorted by it so
        // the first entry - the unit that leads a group order - is the one
        // nearest the viewer, the same rule a tap uses when units overlap.
        final float[] hitW = new float[Math.max(1, selectedList.length)];
        int bodyOnly = 0;
        int foesInBox = 0;
        int nearMiss = -1;
        float nearMissPx = Float.MAX_VALUE;
        final StringBuilder detail = new StringBuilder();
        for (int i = 0; i < instanceCount; ++i) {
            if (!pickable(i)) continue;
            final boolean own = selectable(i);
            // A marquee follows the silhouette, so no fingertip floor here.
            final float half = projectUnitFootprint(mvp, i, 0f, base, topPt);
            if (half < 0f) continue;
            final boolean feetIn = base[0] >= left && base[0] <= right
                    && base[1] >= top && base[1] <= bottom;
            final boolean hit = feetIn || footprintInBox(base, topPt, half,
                    left, top, right, bottom);
            if (hit && !own) {
                // The enemy is under the box, which is worth saying out loud:
                // a sweep that visibly covers six tanks but reports two is
                // otherwise indistinguishable from a broken hit test.
                ++foesInBox;
                continue;
            }
            if (hit) {
                unitSelected[i] = true;
                final int o = i * 5;
                final float w = Math.abs(mvp[3] * instanceData[o + 1]
                        + mvp[7] * instanceData[o + 2]
                        + mvp[11] * instanceData[o + 3] + mvp[15]);
                int at = selectedCount;
                while (at > 0 && hitW[at - 1] > w) {
                    hitW[at] = hitW[at - 1];
                    selectedList[at] = selectedList[at - 1];
                    --at;
                }
                hitW[at] = w;
                selectedList[at] = i;
                ++selectedCount;
                if (!feetIn) {
                    ++bodyOnly;
                    if (bodyOnly <= 4) {
                        detail.append(String.format(Locale.US, " body#%d %s feet %.0f,%.0f half %.0f;",
                                i, unitTypeName(i), base[0], base[1], half));
                    }
                }
                continue;
            }
            // Closest thing the box just missed: the line that tells "the box
            // is drawn where I think it is" apart from "the test is wrong".
            final float gap = boxGapPx(base, topPt, half, left, top, right, bottom);
            if (gap < nearMissPx) {
                nearMissPx = gap;
                nearMiss = i;
            }
        }
        // A box that caught nothing is the puzzling case, so it also reports
        // where the nearby bodies actually projected: that tells "the box was
        // drawn in the wrong place" apart from "the hit test is wrong".
        if (selectedCount == 0) {
            int dumped = 0;
            for (int i = 0; i < instanceCount && dumped < 8; ++i) {
                if (!selectable(i)) continue;
                final float half = projectUnitFootprint(mvp, i, 0f, base, topPt);
                if (half < 0f) continue;
                if (Math.max(base[0], topPt[0]) < left - 200f
                        || Math.min(base[0], topPt[0]) > right + 200f
                        || Math.max(base[1], topPt[1]) < top - 200f
                        || Math.min(base[1], topPt[1]) > bottom + 200f) continue;
                Log.i("ra3port", String.format(Locale.US,
                        "  box cand #%d %s feet %.0f,%.0f head %.0f,%.0f half %.0f",
                        i, unitTypeName(i), base[0], base[1], topPt[0], topPt[1], half));
                ++dumped;
            }
        }
        Log.i("ra3port", String.format(Locale.US,
                "box select %.0fx%.0f -> %d units (%d by body%s)%s%s",
                right - left, bottom - top, selectedCount, bodyOnly,
                detail.length() > 0 ? ":" + detail : "",
                foesInBox > 0 ? String.format(Locale.US, ", %d enemy left alone", foesInBox) : "",
                nearMiss >= 0 && nearMissPx < 120f
                        ? String.format(Locale.US, " nearest miss %d %s %.0f px",
                                nearMiss, unitTypeName(nearMiss), nearMissPx)
                        : ""));
        return getUnitSelectionInfo();
    }

    /** True when the unit's screen footprint (axis plus body half width) meets the box. */
    private static boolean footprintInBox(float[] base, float[] top, float half,
            float left, float topY, float right, float bottom) {
        final float minX = Math.min(base[0], top[0]) - half;
        if (minX > right) return false;
        final float maxX = Math.max(base[0], top[0]) + half;
        if (maxX < left) return false;
        final float minY = Math.min(base[1], top[1]);
        if (minY > bottom) return false;
        final float maxY = Math.max(base[1], top[1]);
        return maxY >= topY;
    }

    /** How far, in pixels, a footprint lies outside the box (0 when it overlaps). */
    private static float boxGapPx(float[] base, float[] top, float half,
            float left, float topY, float right, float bottom) {
        final float minX = Math.min(base[0], top[0]) - half;
        final float maxX = Math.max(base[0], top[0]) + half;
        final float minY = Math.min(base[1], top[1]);
        final float maxY = Math.max(base[1], top[1]);
        final float dx = minX > right ? minX - right : (maxX < left ? left - maxX : 0f);
        final float dy = minY > bottom ? minY - bottom : (maxY < topY ? topY - maxY : 0f);
        return (float) Math.hypot(dx, dy);
    }

    /** True when {@code unit} is not on the same side as anything selected. */
    private boolean isEnemyOfSelection(int unit) {
        if (unitTeam == null || unit >= unitTeam.length) return false;
        for (int j = 0; j < selectedCount; ++j) {
            final int sel = selectedList[j];
            if (sel == unit || sel >= unitTeam.length) continue;
            // Same predicate the combat tick uses: an ally is not an attack
            // target, so tapping one cannot send the group at a unit that will
            // never shoot back.
            if (hostile(unitTeam[sel], unitTeam[unit])) return true;
        }
        return false;
    }

    /**
     * Sends the whole selection at {@code target}. Armed units close to their
     * own range and then fire; unarmed ones just walk there, which is the same
     * thing the auto-acquire path does minus the shooting.
     */
    public String orderAttack(int target) {
        if (target < 0 || target >= instanceCount || unitTarget == null) return null;
        final String tgtType = unitTypeName(target);
        int sent = 0;
        for (int j = 0; j < selectedCount; ++j) {
            final int sel = selectedList[j];
            if (sel == target || sel >= unitTarget.length || unitDead[sel]) continue;
            unitTarget[sel] = target;
            ++sent;
        }
        if (sent == 0) return null;
        final boolean armed = WeaponData.weapon(unitTypeName(selectedList[0])) != null;
        Log.i("ra3port", String.format(Locale.US, "order: %d units attack %s (instance %d)",
                sent, tgtType, target));
        return String.format(Locale.US, "攻击 %s ×%d%s", GameData.display(tgtType), sent,
                armed ? "" : "（无武器，仅接近）");
    }

    /**
     * One tap, two meanings: on a unit it selects just that unit, anywhere else
     * it appends a formation waypoint to every selected unit. Returns a line for
     * the status bar, or null when the tap was not about units at all.
     */
    public String commandAt(float screenX, float screenY) {
        final int unit = pickUnitAt(screenX, screenY);
        Log.i("ra3port", String.format(Locale.US, "tap %.0f,%.0f of %dx%d -> unit %d (group %d)",
                screenX, screenY, viewportWidth, viewportHeight, unit, selectedCount));
        if (unit >= 0) {
            // Not yours: with a group selected this is the attack order, with
            // nothing selected it is only a look. Retail never lets the player
            // take the enemy's units, so the selection stays untouched - the
            // old code happily selected an enemy tank and let it be driven.
            if (!selectable(unit)) {
                final String enemyType = unitTypeName(unit);
                if (selectedCount > 0 && isEnemyOfSelection(unit)) {
                    final String line = orderAttack(unit);
                    if (line != null) return line;
                }
                Log.i("ra3port", String.format(Locale.US,
                        "tap %.0f,%.0f -> enemy %d %s (team %d), not selectable",
                        screenX, screenY, unit, enemyType, unitTeam[unit]));
                return String.format(Locale.US, "敌方 %s%s（不可选中，选中本方单位后点击即攻击）",
                        GameData.display(enemyType), unitStats(enemyType));
            }
            // With units selected, a tap on the other side is an attack order,
            // not a change of selection - otherwise a fight can only be watched.
            if (selectedCount > 0 && isEnemyOfSelection(unit)) {
                final String line = orderAttack(unit);
                if (line != null) return line;
            }
            setSingleSelection(unit);
            Log.i("ra3port", "order: selected instance " + unit + " (" + unitTypeName(unit) + ")");
            final String type = unitTypeName(unit);
            final String desc = GameData.description(type);
            return String.format(Locale.US, "选中 #%d %s%s%s", unit,
                    GameData.display(type), unitStats(type),
                    desc.isEmpty() ? "" : "\n" + desc);
        }
        if (selectedCount == 0) return null;
        final float[] ground = groundPoint(screenX, screenY);
        if (ground == null) return null;
        // The scene spans -1..1; a tap on the horizon must not send a unit off
        // the edge of the map.
        final float gx = Math.max(-0.98f, Math.min(0.98f, ground[0]));
        final float gz = Math.max(-0.98f, Math.min(0.98f, ground[1]));
        final int cols = (int) Math.ceil(Math.sqrt(selectedCount));
        final int rows = (int) Math.ceil(selectedCount / (float) cols);
        for (int j = 0; j < selectedCount; ++j) {
            final int sel = selectedList[j];
            // A move order overrides "attack that one": the player asked for a
            // position, so stop chasing whatever was clicked before.
            if (unitTarget != null && sel < unitTarget.length) unitTarget[sel] = -1;
            final float col = j % cols - (cols - 1) * 0.5f;
            final float row = j / cols - (rows - 1) * 0.5f;
            appendWaypoint(sel,
                    Math.max(-0.98f, Math.min(0.98f, gx + col * WAYPOINT_SPACING)),
                    Math.max(-0.98f, Math.min(0.98f, gz + row * WAYPOINT_SPACING)));
        }
        final int first = selectedList[0];
        Log.i("ra3port", String.format(Locale.US,
                "order: group %d -> %.3f,%.3f; unit %d has %d waypoints",
                selectedCount, gx, gz, first, unitPathCount[first]));
        return String.format(Locale.US, "路径 ×%d → %.0f,%.0f（第%d段）",
                selectedCount, gx * 100, gz * 100, unitPathCount[first]);
    }

    /**
     * Draws a ring under every selected unit plus a polyline/cross for each
     * queued waypoint.
     *
     * <p>Reuses the terrain program with per-vertex colours; the ring is built
     * in world space every frame because a unit is ~0.015 world units wide, so
     * the marker has to follow {@code modelScale} rather than a fixed size.
     */
    private void drawUnitMarkers() {
        if (selectedCount == 0 || unitMove == null || modelScale <= 0f) return;
        // A ground tap appends waypoints from the UI thread while the GL thread
        // is drawing. Sizing the buffer from the queue length read at the top of
        // the frame raced with that append and could overflow a frame later, so
        // reserve the worst case and count what was actually written.
        final int maxVerts = selectedCount * (MARK_SEGMENTS * 2 + MAX_PATH_POINTS * 6);
        if (markBuffer == null || markBuffer.capacity() < maxVerts * FLOATS_PER_VERTEX) {
            markBuffer = ByteBuffer.allocateDirect(maxVerts * FLOATS_PER_VERTEX * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();
        }
        markBuffer.clear();
        int written = 0;
        for (int j = 0; j < selectedCount; ++j) {
            final int i = selectedList[j];
            final int o = i * 5;
            final float cx = instanceData[o + 1];
            final float cz = instanceData[o + 3];
            final float cy = instanceData[o + 2] + 0.0012f;
            final float half = modelPass.radiusOf((int) instanceData[o]) * modelScale;
            final float ring = Math.max(half * 1.15f, 6f * modelScale);
            final float cross = Math.max(half * 0.5f, 4f * modelScale);
            for (int k = 0; k < MARK_SEGMENTS; ++k) {
                final double a0 = k * 2.0 * Math.PI / MARK_SEGMENTS;
                final double a1 = (k + 1) * 2.0 * Math.PI / MARK_SEGMENTS;
                putMarkVertex(cx + (float) Math.cos(a0) * ring, cy,
                        cz + (float) Math.sin(a0) * ring, 0.35f, 1.0f, 0.45f);
                putMarkVertex(cx + (float) Math.cos(a1) * ring, cy,
                        cz + (float) Math.sin(a1) * ring, 0.35f, 1.0f, 0.45f);
                written += 2;
            }
            float px = cx, pz = cz;
            for (int k = unitPathHead[i]; k < unitPathCount[i]; ++k) {
                final int pi = i * MAX_PATH_POINTS + k;
                final float tx = unitPathX[pi];
                final float tz = unitPathZ[pi];
                putMarkVertex(px, cy + 0.0002f, pz, 1.0f, 0.78f, 0.25f);
                putMarkVertex(tx, cy + 0.0002f, tz, 1.0f, 0.78f, 0.25f);
                putMarkVertex(tx - cross, cy, tz, 1.0f, 0.85f, 0.3f);
                putMarkVertex(tx + cross, cy, tz, 1.0f, 0.85f, 0.3f);
                putMarkVertex(tx, cy, tz - cross, 1.0f, 0.85f, 0.3f);
                putMarkVertex(tx, cy, tz + cross, 1.0f, 0.85f, 0.3f);
                written += 6;
                px = tx;
                pz = tz;
            }
        }
        markBuffer.position(0);
        bindVertexLayout(markBuffer, 0);
        // Depth tested: the ring is sized to enclose the unit, so the hull
        // hides its far half the way a painted circle on the ground would.
        GLES20.glDrawArrays(GLES20.GL_LINES, 0, written);
    }

    /** Position + flat colour in the terrain vertex layout, uv and normal zeroed. */
    private void putMarkVertex(float x, float y, float z, float r, float g, float b) {
        markBuffer.put(x).put(y).put(z);
        markBuffer.put(r).put(g).put(b).put(1f);
        markBuffer.put(0f).put(0f);
        markBuffer.put(0f).put(1f).put(0f);
        markBuffer.put(0f).put(0f).put(0f);
    }

    @Override
    public void onDrawFrame(GL10 gl) {
        final long frameStart = System.nanoTime();
        // A side switch comes from the UI thread and must not touch the
        // selection arrays the render thread is reading; it only raises the
        // flag, and the drop happens here.
        if (dropSelection) {
            dropSelection = false;
            if (selectedCount > 0) {
                Log.i("ra3port", "selection dropped (" + selectedCount + " units): side changed");
            }
            clearUnitSelection();
        }
        float dt = 0f;
        ticksThisFrame = 0;
        if (lastFrameNanos != 0) {
            final long elapsed = frameStart - lastFrameNanos;
            frameNanos += elapsed;
            ++frameCount;
            // Accumulate real time, then spend it in whole ticks. `dt` below is
            // the number of ticks times TICK_SECONDS, so the simulation only
            // ever advances in exact multiples of one step regardless of the
            // frame rate.
            dt = advanceSimClock(elapsed);
        }
        lastFrameNanos = frameStart;
        // Sky reads off the map's own ambient: the clear colour used to be a
        // fixed dark navy, which under a daylight terrain looked like a night
        // sky pasted over a sunny map. Night maps keep their dark clear because
        // their ambient is low.
        final float sky = Math.min(0.78f, 0.26f + ambient[0] * 0.88f);
        GLES20.glClearColor(sky * 0.84f, sky * 0.93f, sky * 1.06f, 1.0f);
        // glClear on a tile GPU blocks until the previous frame's draws have
        // retired, so this interval is really "how far behind the GPU am I".
        final long tHead = System.nanoTime();
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT | GLES20.GL_DEPTH_BUFFER_BIT);
        segHeadNanos += System.nanoTime() - tHead;
        if (program == 0) return;
        if (meshPending) buildMesh();
        if (pendingFocus != null && instanceCount > 0) {
            focusOnType(pendingFocus, pendingFocusIndex);
            pendingFocus = null;
        }
        if (pendingDistance > 0f && instanceCount > 0) {
            distance = pendingDistance;
            pendingDistance = 0f;
            framed = true;
        }
        if (!Float.isNaN(pendingPitch) && instanceCount > 0) {
            pitch = pendingPitch;
            pendingPitch = Float.NaN;
        }
        if (mesh == null) return;

        GLES20.glUseProgram(program);
        final float aspect = (float) viewportWidth / viewportHeight;
        float[] view = buildView();
        // Near plane follows the orbit distance so a close-up on a soldier (who
        // is ~0.015 world units tall) does not get clipped away entirely.
        final float near = Math.min(0.05f, Math.max(0.004f, distance * 0.12f));
        float[] mvp = multiply(perspective(FOV_Y, aspect, near, 30f), view);
        lastMvp = mvp;
        GLES20.glUniformMatrix4fv(mvpHandle, 1, false, mvp, 0);

        final float[] inv = invertAffine(view);
        GLES20.glUniform3f(camPosHandle, inv[12], inv[13], inv[14]);
        // How many pixels one world unit spans at unit distance: that is all
        // ModelPass needs to decide whether a prop is a few pixels wide, and so
        // whether its mesh or its box is the honest thing to draw.
        modelPass.setViewParams(inv[12], inv[13], inv[14],
                viewportHeight * renderScale / (2f * (float) Math.tan(FOV_Y * 0.5f)));
        GLES20.glUniform3f(lightDirHandle, lightDir[0], lightDir[1], lightDir[2]);
        GLES20.glUniform3f(ambientHandle, ambient[0], ambient[1], ambient[2]);
        GLES20.glUniform3f(diffuseHandle, diffuse[0], diffuse[1], diffuse[2]);
        GLES20.glUniform3f(fogColorHandle, fogColor[0], fogColor[1], fogColor[2]);
        GLES20.glUniform1f(fogNearHandle, distance * 0.55f);
        GLES20.glUniform1f(fogFarHandle, fogEnabled && fogFar > 0f
                ? Math.max(distance * 1.4f, fogFar / 2600f) : 1e6f);
        GLES20.glUniform1f(fogOnHandle, fogEnabled ? 1f : 0f);

        GLES20.glUniform1i(texHandle, 0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId);
        GLES20.glUniform1f(texturedHandle, textureId != 0 ? 1f : 0f);
        GLES20.glUniform1f(waterModeHandle, 0f);
        GLES20.glUniform1f(timeHandle, (float) (System.nanoTime() * 1e-9));
        GLES20.glUniform1i(lutHandle, 1);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, waterLutId);
        // Per-cell blend LUT on unit 2. uGrid = (w/2, ht/2, max(w,ht)/2, ht):
        // world -> cell is world * max(w,ht)/2 + half, and the sampler divides
        // by the grid span to land on the texel centre. uAtlas carries the
        // atlas layout the shader needs to turn the 16-bit secondary cell
        // index into a UV: (texturesPerRow, textureSizePx, subCellPx,
        // atlasWidth). No blend LUT yet (a map without a BlendInfo table)
        // binds unit 2 anyway - black decodes to dir 0 / weight 0 / sec 0.
        if (blendLutHandle != -1 && gridHandle != -1 && atlasHandle != -1) {
            final int wG = Math.max(1, gridWidth);
            final int htG = Math.max(1, gridHeight);
            GLES20.glUniform1i(blendLutHandle, 2);
            GLES20.glUniform4f(gridHandle,
                    wG / 2f, htG / 2f, Math.max(wG, htG) / 2f, htG);
            GLES20.glUniform4f(atlasHandle,
                    atlasWidth > 0 ? atlasWidth / (8f * TILE_PX) : 1f,
                    8f * TILE_PX, TILE_PX,
                    atlasWidth > 0 ? atlasWidth : 1f);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE2);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, blendLutId);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        // --- terrain -------------------------------------------------------
        final long tTerrain = System.nanoTime();
        if (skipTerrain) {
            terrainVertsDrawn = 0;
            terrainChunksDrawn = 0;
        } else {
            final boolean chunked = terrainCull && terrainChunkFirst.length > 0;
            if (chunked) buildTerrainPlanes(mvp);
            if (useVbo) {
                if (terrainVboSrc != mesh) uploadTerrain();
                if (terrainVbo != 0) {
                    bindVertexLayoutVbo(terrainVbo);
                    terrainChunksDrawn = drawTerrainChunks(chunked);
                    // The passes below hand the driver client memory again, and a
                    // bound buffer would turn those pointers into offsets.
                    GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
                } else {
                    bindVertexLayout(mesh, 0);
                    terrainChunksDrawn = drawTerrainChunks(chunked);
                }
            } else {
                bindVertexLayout(mesh, 0);
                terrainChunksDrawn = drawTerrainChunks(chunked);
            }
        }

        // --- trigger area outlines --------------------------------------------
        drawTriggerAreas();

    // --- objects -------------------------------------------------------
        segTerrainNanos += System.nanoTime() - tTerrain;
        final long tTail = System.nanoTime();
        if (boxes != null && boxIndexCount > 0) {
            GLES20.glUniform1f(texturedHandle, 0f);
            bindVertexLayout(boxes, 0);
            boxIndices.position(0);
            GLES20.glDrawElements(GLES20.GL_TRIANGLES, boxIndexCount,
                    GLES20.GL_UNSIGNED_SHORT, boxIndices);
        }

        // --- real building meshes -------------------------------------------
        if (packPending) {
            packPending = false;
            if (packVerts != null) {
                modelPass.setCullMode(modelPackCull);
                modelPass.setAlphaTest(modelPackAlphaTest);
                modelPass.setModelNames(packNames);
                modelPass.setModels(packPath, packVerts, packIndices, packTexSize,
                        packTexPixels);
                initUnits();
            }
        }
        if (modelPass.ready()) {
            drainDeploys();
            drainSpawns();
        }
        if (instanceCount > 0 && modelPass.ready()) {
            GLES20.glUniform1f(texturedHandle, 0f);
            final long tLogic = System.nanoTime();
            if (!skipLogic) {
                updateUnits(dt);
                stepBuilds(dt);
                if (wipeTeam > 0) {
                    wipeSide(wipeTeam - 1);
                    wipeTeam = 0;
                }
                stepAi(dt);
                stepCombat();
                checkVictory(dt);
                ageTracers(dt);
                // Once a second of game time, publish the state fingerprint.
                // Keyed on the absolute tick, not on "30 ticks since the last
                // log": the latter starts wherever the first frame landed, so
                // two runs end up reporting tick 571 and tick 570 and there is
                // nothing to compare. Aligned to a multiple, the same tick is
                // reported on every machine and the strings can be diffed.
                if (hashEveryTicks > 0 && simTick > 0 && simTick % hashEveryTicks == 0) {
                    Log.i("ra3port", String.format(Locale.US,
                            "state tick=%d hash=%016x units=%d",
                            simTick, stateHash(), instanceCount));
                }
            }
            modelPass.setTeamTint(teamTint, unitTeam);
            // Merge the scenery once per map, here: the teams are known by now
            // and nothing below changes an unsided prop's transform.
            if (propBatchesDirty) {
                propBatchesDirty = false;
                Log.i("ra3port", modelPass.buildStaticBatches(
                        instanceData, instanceCount, modelScale, unitMove, unitStructure));
            }
            if (!skipProps) {
                // Pads go down before the models they carry, so the depth
                // buffer lets a building stand on its deck rather than through
                // it.
                final long tModel = System.nanoTime();
                segLogicNanos += tModel - tLogic;
                drawDecks();
                prepareBuildVisuals();
                modelPass.draw(mvp, instanceData, instanceCount, modelScale,
                        lightDir, modelAmbient, modelDiffuse);
                // The model pass owns its own program and attribute state.
                GLES20.glUseProgram(program);
                GLES20.glUniformMatrix4fv(mvpHandle, 1, false, mvp, 0);
                GLES20.glUniform1f(texturedHandle, 0f);
                drawUnitMarkers();
                drawHpBars();
                drawTracers();
                segModelNanos += System.nanoTime() - tModel;
            } else {
                segLogicNanos += System.nanoTime() - tLogic;
            }
        }
        if (frameCount >= 120) {
            final float segDiv = 1.0e6f * frameCount;
            Log.i("ra3port", String.format(Locale.US,
                    "frame %.1f ms (%.0f fps) animated=%d skin=%.0f us skinned=%d drawn=%d/%d"
                            + " verts=%d+%d (@%.2f res) chunks=%d/%d held=%d/%d"
                            + " smt=%d/%.0fus %s n=%d/%.0fus"
                            + " tick=%d/%d%s"
                            + " seg=%.1f/%.1f/%.1f/%.1f head=%.1f mcpu=%d/gl=%d/bat=%d%s%s",
                    frameNanos / 1.0e6 / frameCount, 1.0e9 * frameCount / frameNanos,
                    modelPass.animatedCount(), modelPass.skinMicros(),
                    modelPass.animationFrames(), modelPass.instanceCount(), instanceCount,
                    modelPass.drawnVerts(), terrainVertsDrawn, renderScale,
                    terrainChunksDrawn, terrainChunkFirst.length,
                    modelPass.frozenPoseCount(), modelPass.heldPoseGpuCount(),
                    modelPass.skinThreads(), modelPass.skinWallMicros(),
                    modelPass.skinPathReport(),
                    modelPass.skinCallsFrame(), modelPass.skinTotalMicros(),
                    ticksThisFrame, simTick,
                    tickClampCount > 0 ? " clamp" : "",
                    segLogicNanos / segDiv, segTerrainNanos / segDiv,
                    segModelNanos / segDiv, segTailNanos / segDiv,
                    segHeadNanos / segDiv,
                    modelPass.drawCpuMicros(), modelPass.drawGlMicros(),
                    modelPass.drawBatchMicros(),
                    modelPass.batchSplitReport(),
                    modelPass.batchReport()));
            frameNanos = 0;
            frameCount = 0;
            segLogicNanos = 0;
            segTerrainNanos = 0;
            segModelNanos = 0;
            segTailNanos = 0;
            segHeadNanos = 0;
            modelPass.resetDrawSplit();
            modelPass.resetSkinFrameStats();
        }

        // --- water ---------------------------------------------------------
        if (waterQuad != null) {
            GLES20.glUniform1f(texturedHandle, 0f);
            if (waterLutId != 0) GLES20.glUniform1f(waterModeHandle, 1f);
            GLES20.glEnable(GLES20.GL_BLEND);
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA);
            GLES20.glDepthMask(false);
            bindVertexLayout(waterQuad, 0);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, waterVertexCount);
            GLES20.glDepthMask(true);
            GLES20.glDisable(GLES20.GL_BLEND);
            GLES20.glUniform1f(waterModeHandle, 0f);
        }

        // --- placement ghost -----------------------------------------------
        // After the water plane, or the translucent surface tints the footprint
        // blue and a green "you can build here" reads as a pond.
        drawPlacementGhost();

        // --- selection highlight -------------------------------------------
        if (selection != null) {
            GLES20.glUniform1f(texturedHandle, 0f);
            bindVertexLayout(selection, 0);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, BOX_VERTS);
        }

        // Diagnostic only: wait for the GPU here, so the interval the next
        // frame measures is real work rather than the next vsync.
        segTailNanos += System.nanoTime() - tTail;
        if (gpuFinish) GLES20.glFinish();
    }

    private void bindVertexLayout(FloatBuffer buffer, int offsetFloats) {
        buffer.position(offsetFloats);
        GLES20.glVertexAttribPointer(posHandle, 3, GLES20.GL_FLOAT, false, STRIDE, buffer);
        GLES20.glEnableVertexAttribArray(posHandle);
        buffer.position(offsetFloats + 3);
        GLES20.glVertexAttribPointer(colorHandle, 4, GLES20.GL_FLOAT, false, STRIDE, buffer);
        GLES20.glEnableVertexAttribArray(colorHandle);
        buffer.position(offsetFloats + 7);
        GLES20.glVertexAttribPointer(uvHandle, 2, GLES20.GL_FLOAT, false, STRIDE, buffer);
        GLES20.glEnableVertexAttribArray(uvHandle);
        buffer.position(offsetFloats + 9);
        GLES20.glVertexAttribPointer(normalHandle, 3, GLES20.GL_FLOAT, false, STRIDE, buffer);
        GLES20.glEnableVertexAttribArray(normalHandle);
        buffer.position(offsetFloats + 12);
        GLES20.glVertexAttribPointer(uvBHandle, 2, GLES20.GL_FLOAT, false, STRIDE, buffer);
        GLES20.glEnableVertexAttribArray(uvBHandle);
        buffer.position(offsetFloats + 14);
        GLES20.glVertexAttribPointer(blendHandle, 1, GLES20.GL_FLOAT, false, STRIDE, buffer);
        GLES20.glEnableVertexAttribArray(blendHandle);
    }

        /**
     * Builds the GL_LINES vertices for the trigger-area polygons. Points come
     * in SAGE world units (10 per heightmap cell), so each is divided by 10,
     * clamped into the grid, bilinearly sampled against the heightmap and
     * lifted a hair so the outline rides on the ground instead of inside it.
     */
    private void buildTriggerAreas(short[] h, int w, int ht) {
        areaBuffer = null;
        areaVertCount = 0;
        final float[] packed = areaPacked;
        if (packed == null || packed.length < 5 || h == null) return;
        final int count = (int) packed[0];
        // First pass: measure each polygon. Concave periphery shapes (cannes'
        // "Intro - Reveal Shroud" wraps the whole map edge) would fan-fill
        // their entire convex hull over the map, so only compact polygons
        // get a translucent fill; outlines always draw.
        final int[] ptsOf = new int[count];
        final boolean[] fillOk = new boolean[count];
        final float[][] ax = new float[count][];
        final float[][] az = new float[count][];
        int edges = 0;
        int fillTris = 0;
        int o = 1;
        for (int a = 0; a < count && o + 3 <= packed.length; ++a) {
            final int npts = (int) packed[o++];
            ptsOf[a] = npts;
            o += 2;  // flag, unk
            float gxMin = 1e9f, gxMax = -1e9f, gzMin = 1e9f, gzMax = -1e9f;
            boolean ok = npts >= 3 && o + npts * 2 <= packed.length;
            final float[] px = ok ? new float[npts] : null;
            final float[] pz = ok ? new float[npts] : null;
            for (int k = 0; k < npts && ok; ++k) {
                final float gx = Math.max(0f, Math.min(w - 1f, packed[o++] / 10f));
                final float gz = Math.max(0f, Math.min(ht - 1f, packed[o++] / 10f));
                px[k] = gx;
                pz[k] = gz;
                gxMin = Math.min(gxMin, gx);
                gxMax = Math.max(gxMax, gx);
                gzMin = Math.min(gzMin, gz);
                gzMax = Math.max(gzMax, gz);
            }
            ax[a] = px;
            az[a] = pz;
            edges += npts;
            // Fan fills only tile the polygon exactly when it is convex; on a
            // concave outline the fan triangles overlap, and since each layer
            // blends at 0.30 the overlaps stack to opaque. A custom map with a
            // handful of big concave regions painted half the screen flat
            // magenta that way. Concave shapes now keep just their outline.
            //
            // The size cap is the second half of the same problem: cannes'
            // 170x186-cell region is a perfectly convex triangle, so convexity
            // alone would still let it tint half the screen at a far camera.
            // Only regions small enough to read as a patch get a fill; big ones
            // are outline-only.
            if (ok && gxMax - gxMin < 80f && gzMax - gzMin < 80f
                    && isConvexPolygon(px, pz, npts)) {
                fillOk[a] = true;
                fillTris += Math.max(0, npts - 2);
            }
            Log.i("ra3port", String.format(Locale.US,
                    "area[%d] bbox grid x %.0f..%.0f z %.0f..%.0f pts %d fill %b",
                    a, gxMin, gxMax, gzMin, gzMax, npts, fillOk[a]));
        }
        if (edges == 0 || count == 0) return;
        areaBuffer = ByteBuffer.allocateDirect(
                        (edges * 2 + fillTris * 3) * FLOATS_PER_VERTEX * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        o = 1;
        int built = 0;
        for (int a = 0; a < count && o + 3 <= packed.length; ++a) {
            final int npts = (int) packed[o++];
            o += 2;  // flag, unk
            if (npts < 2 || o + npts * 2 > packed.length) break;
            final float[] xs = new float[npts];
            final float[] zs = new float[npts];
            final float[] ys = new float[npts];
            for (int k = 0; k < npts; ++k) {
                final float gx = Math.max(0f, Math.min(w - 1f, packed[o++] / 10f));
                final float gz = Math.max(0f, Math.min(ht - 1f, packed[o++] / 10f));
                xs[k] = mapX(gx, w, ht);
                zs[k] = mapZ(gz, w, ht);
                ys[k] = mapY(sampleHeight(h, w, ht, gx, gz)) + 0.0045f;
            }
            for (int k = 0; k < npts; ++k) {
                final int k2 = (k + 1) % npts;
                putAreaVertex(xs[k], ys[k], zs[k]);
                putAreaVertex(xs[k2], ys[k2], zs[k2]);
            }
            if (fillOk[a]) {
                for (int k = 1; k + 1 < npts; ++k) {
                    putAreaFillVertex(xs[0], ys[0], zs[0]);
                    putAreaFillVertex(xs[k], ys[k], zs[k]);
                    putAreaFillVertex(xs[k + 1], ys[k + 1], zs[k + 1]);
                }
            }
            ++built;
        }
        areaVertCount = edges * 2;
        areaFillVerts = fillTris * 3;
        areaBuffer.position(0);
        Log.i("ra3port", String.format(Locale.US,
                "trigger areas: %d polygons, %d line verts", built, areaVertCount));
    }

    /** Bilinear heightmap sample at a fractional grid position. */
    private static float sampleHeight(short[] h, int w, int ht, float gx, float gz) {
        final int x0 = Math.min((int) gx, w - 1);
        final int z0 = Math.min((int) gz, ht - 1);
        final int x1 = Math.min(x0 + 1, w - 1);
        final int z1 = Math.min(z0 + 1, ht - 1);
        final float fx = gx - x0;
        final float fz = gz - z0;
        final float h00 = h[z0 * w + x0] & 0xffff;
        final float h10 = h[z0 * w + x1] & 0xffff;
        final float h01 = h[z1 * w + x0] & 0xffff;
        final float h11 = h[z1 * w + x1] & 0xffff;
        return (h00 * (1f - fx) + h10 * fx) * (1f - fz)
                + (h01 * (1f - fx) + h11 * fx) * fz;
    }

    /**
     * True when the closed polygon turns the same way at every vertex.
     *
     * <p>This is the condition under which a triangle fan from vertex 0 tiles
     * the interior exactly once. SAGE polygons usually repeat the first point
     * as the last, so that duplicate is dropped first; collinear vertices are
     * ignored rather than treated as a turn.
     */
    private static boolean isConvexPolygon(float[] xs, float[] zs, int n) {
        int m = n;
        while (m > 3 && Math.abs(xs[m - 1] - xs[0]) < 1e-4f
                && Math.abs(zs[m - 1] - zs[0]) < 1e-4f) {
            --m;
        }
        int sign = 0;
        for (int i = 0; i < m; ++i) {
            final int j = (i + 1) % m;
            final int k = (i + 2) % m;
            final float cross = (xs[j] - xs[i]) * (zs[k] - zs[j])
                    - (zs[j] - zs[i]) * (xs[k] - xs[j]);
            if (Math.abs(cross) < 1e-6f) continue;
            final int s = cross > 0f ? 1 : -1;
            if (sign == 0) {
                sign = s;
            } else if (s != sign) {
                return false;
            }
        }
        return true;
    }

    /** One outline endpoint: magenta, flat, in the full terrain vertex layout. */
    private void putAreaVertex(float x, float y, float z) {
        areaBuffer.put(x).put(y).put(z);
        areaBuffer.put(1f).put(0.35f).put(0.85f).put(1f);
        areaBuffer.put(0f).put(0f);
        areaBuffer.put(0f).put(1f).put(0f);
        areaBuffer.put(0f).put(0f).put(0f);
    }

    /**
     * One fill triangle corner: same hue as the outline, but faint.
     *
     * <p>0.30 was chosen for a single layer and is too dense once two small
     * regions overlap - it reads as a coloured hole in the ground rather than a
     * tint, which is exactly the "my texture is broken" reaction that led to
     * the overlay being hidden by default. 0.18 keeps the patch legible while
     * still letting the ground show through.
     */
    private void putAreaFillVertex(float x, float y, float z) {
        areaBuffer.put(x).put(y).put(z);
        areaBuffer.put(1f).put(0.35f).put(0.85f).put(0.18f);
        areaBuffer.put(0f).put(0f);
        areaBuffer.put(0f).put(1f).put(0f);
        areaBuffer.put(0f).put(0f).put(0f);
    }

    private void drawTriggerAreas() {
        if (!showAreaOverlay) return;
        if (areaBuffer == null || areaVertCount == 0) return;
        GLES20.glUniform1f(texturedHandle, 0f);
        bindVertexLayout(areaBuffer, 0);
        // Translucent fill first (fan per polygon), so an area reads as a tinted
        // patch and not just a hairline; the fill never writes depth.
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        GLES20.glDepthMask(false);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, areaVertCount, areaFillVerts);
        GLES20.glDepthMask(true);
        GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glLineWidth(2f);
        GLES20.glDrawArrays(GLES20.GL_LINES, 0, areaVertCount);
    }

    /**
     * Draws the ground chunk by chunk, skipping the ones behind the camera.
     *
     * <p>The vertex layout must already be bound. With culling off (or no chunk
     * table, which happens when the map failed to load) the whole range goes out
     * as one call, exactly as before - the chunk table is an optimisation that
     * can be switched off without the picture changing.
     */
    private int drawTerrainChunks(boolean cull) {
        if (!cull) {
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, rowCount[0]);
            terrainVertsDrawn = rowCount[0];
            return terrainChunkFirst.length;
        }
        int drawn = 0;
        int verts = 0;
        for (int c = 0; c < terrainChunkFirst.length; ++c) {
            final int o = c * 4;
            if (!sphereVisible(terrainChunkSphere[o], terrainChunkSphere[o + 1],
                    terrainChunkSphere[o + 2], terrainChunkSphere[o + 3] * 1.08f)) {
                continue;
            }
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, terrainChunkFirst[c],
                    terrainChunkCount[c]);
            verts += terrainChunkCount[c];
            ++drawn;
        }
        terrainVertsDrawn = verts;
        return drawn;
    }

    /** Six clip planes from a column-major projection-view matrix. */
    private void buildTerrainPlanes(float[] m) {
        for (int i = 0; i < 6; ++i) {
            final int row = i / 2;
            final float sign = (i % 2 == 0) ? 1f : -1f;
            final float p0 = m[3] + sign * m[row];
            final float p1 = m[7] + sign * m[row + 4];
            final float p2 = m[11] + sign * m[row + 8];
            final float p3 = m[15] + sign * m[row + 12];
            final float len = (float) Math.sqrt(p0 * p0 + p1 * p1 + p2 * p2);
            final float inv = len > 1e-6f ? 1f / len : 0f;
            terrainPlanes[i * 4] = p0 * inv;
            terrainPlanes[i * 4 + 1] = p1 * inv;
            terrainPlanes[i * 4 + 2] = p2 * inv;
            terrainPlanes[i * 4 + 3] = p3 * inv;
        }
    }

    private boolean sphereVisible(float cx, float cy, float cz, float r) {
        for (int p = 0; p < 24; p += 4) {
            if (terrainPlanes[p] * cx + terrainPlanes[p + 1] * cy
                    + terrainPlanes[p + 2] * cz + terrainPlanes[p + 3] < -r) {
                return false;
            }
        }
        return true;
    }

    /**
     * The same layout, read out of a buffer object.
     *
     * <p>With a buffer bound the last argument is a byte offset, so the field
     * positions are spelled out here rather than taken from a FloatBuffer's
     * current position - mixing the two forms is how a mesh silently turns into
     * garbage.
     */
    private void bindVertexLayoutVbo(int vbo) {
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo);
        GLES20.glVertexAttribPointer(posHandle, 3, GLES20.GL_FLOAT, false, STRIDE, 0);
        GLES20.glEnableVertexAttribArray(posHandle);
        GLES20.glVertexAttribPointer(colorHandle, 4, GLES20.GL_FLOAT, false, STRIDE, 3 * 4);
        GLES20.glEnableVertexAttribArray(colorHandle);
        GLES20.glVertexAttribPointer(uvHandle, 2, GLES20.GL_FLOAT, false, STRIDE, 7 * 4);
        GLES20.glEnableVertexAttribArray(uvHandle);
        GLES20.glVertexAttribPointer(normalHandle, 3, GLES20.GL_FLOAT, false, STRIDE, 9 * 4);
        GLES20.glEnableVertexAttribArray(normalHandle);
        GLES20.glVertexAttribPointer(uvBHandle, 2, GLES20.GL_FLOAT, false, STRIDE, 12 * 4);
        GLES20.glEnableVertexAttribArray(uvBHandle);
        GLES20.glVertexAttribPointer(blendHandle, 1, GLES20.GL_FLOAT, false, STRIDE, 14 * 4);
        GLES20.glEnableVertexAttribArray(blendHandle);
    }

    /** Copies the current mesh into a buffer object, replacing the last one. */
    private void uploadTerrain() {
        if (terrainVbo != 0) {
            GLES20.glDeleteBuffers(1, new int[]{terrainVbo}, 0);
            terrainVbo = 0;
        }
        final int[] id = new int[1];
        GLES20.glGenBuffers(1, id, 0);
        if (id[0] == 0) {
            terrainVboSrc = null;
            terrainVboReport = "terrain VBO: driver refused, drawing from client memory";
            return;
        }
        mesh.position(0);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, id[0]);
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, mesh.capacity() * 4, mesh,
                GLES20.GL_STATIC_DRAW);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        terrainVbo = id[0];
        terrainVboSrc = mesh;
        terrainVboReport = String.format(Locale.US, "terrain VBO: %.1f MB on the GPU (%d verts)",
                mesh.capacity() * 4 / 1048576.0, rowCount != null ? rowCount[0] : 0);
        Log.i("ra3port", terrainVboReport);
    }
}
