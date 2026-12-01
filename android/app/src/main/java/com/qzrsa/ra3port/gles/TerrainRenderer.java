package com.qzrsa.ra3port.gles;

import android.opengl.GLES20;
import android.util.Log;
import android.opengl.GLSurfaceView;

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
            "uniform mat4 uMvp;\n" +
            "uniform vec3 uCamPos;\n" +
            "uniform vec3 uLightDir;\n" +
            "uniform vec3 uAmbient;\n" +
            "uniform vec3 uDiffuse;\n" +
            "varying vec4 vColor;\n" +
            "varying vec2 vUV;\n" +
            "varying vec3 vLight;\n" +
            "varying float vFogDepth;\n" +
            "void main() {\n" +
            "  float ndl = max(dot(normalize(aNormal), normalize(uLightDir)), 0.0);\n" +
            "  vLight = uAmbient + uDiffuse * ndl;\n" +
            "  vColor = aColor;\n" +
            "  vUV = aUV;\n" +
            "  vFogDepth = length(aPos - uCamPos);\n" +
            "  gl_Position = uMvp * vec4(aPos, 1.0);\n" +
            "}";

    private static final String FRAGMENT_SHADER =
            "precision mediump float;\n" +
            "uniform sampler2D uTex;\n" +
            "uniform float uTextured;\n" +
            "uniform vec3 uFogColor;\n" +
            "uniform float uFogNear;\n" +
            "uniform float uFogFar;\n" +
            "uniform float uFogOn;\n" +
            "varying vec4 vColor;\n" +
            "varying vec2 vUV;\n" +
            "varying vec3 vLight;\n" +
            "varying float vFogDepth;\n" +
            "void main() {\n" +
            "  vec4 base;\n" +
            "  if (uTextured > 0.5) {\n" +
            "    vec3 albedo = texture2D(uTex, vUV).rgb * vColor.rgb;\n" +
            "    base = vec4(albedo * vLight, vColor.a);\n" +
            "  } else {\n" +
            "    base = vec4(vColor.rgb * mix(vec3(1.0), vLight, 0.65), vColor.a);\n" +
            "  }\n" +
            "  float f = clamp((vFogDepth - uFogNear) / max(uFogFar - uFogNear, 1e-4),\n" +
            "                  0.0, 1.0) * uFogOn;\n" +
            "  gl_FragColor = vec4(mix(base.rgb, uFogColor, f), base.a);\n" +
            "}";

    private static final int FLOATS_PER_VERTEX = 12;    // pos3 + color4 + uv2 + normal3
    private static final int STRIDE = FLOATS_PER_VERTEX * 4;
    private static final int BOX_VERTS = 8;
    private static final int BOX_INDICES = 36;
    private static final float WORLD_SCALE = 10.0f;
    private static final float HEIGHT_SCALE = 0.30f;
    // RA3 v27 blend tiles resolve to 32x32 atlas sub-tiles (8x8 per texture).
    private static final float TILE_PX = 32f;
    // Terrain height is strongly exaggerated, so boxes get the same gain or they
    // look like flat decals next to the hills.
    private static final float VERTICAL_GAIN = 2.5f;

    private volatile short[] heights;
    private volatile byte[] colors;
    private volatile short[] tiles;
    private volatile byte[] atlas;
    private volatile float[] tileUv;
    private volatile String[] objects;
    private volatile int atlasWidth;
    private volatile int atlasHeight;
    private volatile int gridWidth;
    private volatile int gridHeight;
    private volatile boolean meshPending;

    // Map environment, defaults used until the native layer reports real values.
    private volatile float[] ambient = {0.6f, 0.6f, 0.6f};
    private volatile float[] diffuse = {1.0f, 1.0f, 1.0f};
    private volatile float[] lightDir = {0.5f, 0.4f, -0.75f};
    private volatile boolean waterEnabled;
    private volatile float waterHeight;
    private volatile boolean fogEnabled;
    private volatile float fogFar;
    private volatile float[] fogColor = {0.62f, 0.68f, 0.75f};

    // Terrain elevation bounds captured during mesh build, needed to place boxes.
    private volatile float groundMin;
    private volatile float groundSpan = 1f;

    // Object bookkeeping for picking.
    private volatile String[] objectNames = new String[0];
    private volatile float[] objectWorld = new float[0];   // normalized scene xyz
    private volatile float[] objectRaw = new float[0];     // map-space x,y per object
    private volatile float[] objectBase = new float[0];    // terrain Y per object
    private volatile int objectCount;
    private volatile int pickedIndex = -1;

    // Orbit camera state driven by touch input.
    private volatile float yaw = -0.6f;
    private volatile float pitch = 1.02f;
    private volatile float distance = 1.05f;
    private volatile float panX;
    private volatile float panY;

    private int program;
    private int posHandle;
    private int colorHandle;
    private int uvHandle;
    private int normalHandle;
    private int mvpHandle;
    private int texHandle;
    private int texturedHandle;
    private int lightDirHandle;
    private int ambientHandle;
    private int diffuseHandle;
    private int camPosHandle;
    private int fogColorHandle;
    private int fogNearHandle;
    private int fogFarHandle;
    private int fogOnHandle;
    private int textureId;
    private FloatBuffer mesh;
    private FloatBuffer boxes;
    private ShortBuffer boxIndices;
    private FloatBuffer waterQuad;
    private FloatBuffer selection;
    private int boxIndexCount;
    private int[] rowCount;
    private int viewportWidth = 1;
    private int viewportHeight = 1;
    private float[] lastMvp;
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
        this.meshPending = true;
    }

    /** Apply native map environment: ambient rgb, diffuse rgb, sun xyz, water flag/height, fog. */
    public void setEnvironment(float[] env) {
        if (env == null || env.length < 11) return;
        this.ambient = new float[]{env[0], env[1], env[2]};
        this.diffuse = new float[]{env[3], env[4], env[5]};
        float len = (float) Math.sqrt(env[6] * env[6] + env[7] * env[7] + env[8] * env[8]);
        if (len < 1e-4f) len = 1f;
        this.lightDir = new float[]{env[6] / len, env[7] / len, env[8] / len};
        this.waterEnabled = env[9] > 0.5f;
        this.waterHeight = env[10];
        if (env.length >= 13) {
            this.fogEnabled = env[11] > 0.5f && env[12] > 0f;
            this.fogFar = env[12];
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

    /** Pinch zoom: factor > 1 moves closer. */
    public void zoom(float factor) {
        distance = Math.max(0.6f, Math.min(9.0f, distance / factor));
    }

    /** Two-finger drag: slide the map under the camera. */
    public void pan(float dx, float dy) {
        final float speed = distance * 0.0016f;
        panX -= dx * speed;
        panY += dy * speed;
    }

    public void resetCamera() {
        yaw = -0.6f;
        pitch = 1.02f;
        distance = 1.05f;
        panX = 0f;
        panY = 0f;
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
        mvpHandle = GLES20.glGetUniformLocation(program, "uMvp");
        texHandle = GLES20.glGetUniformLocation(program, "uTex");
        texturedHandle = GLES20.glGetUniformLocation(program, "uTextured");
        lightDirHandle = GLES20.glGetUniformLocation(program, "uLightDir");
        ambientHandle = GLES20.glGetUniformLocation(program, "uAmbient");
        diffuseHandle = GLES20.glGetUniformLocation(program, "uDiffuse");
        camPosHandle = GLES20.glGetUniformLocation(program, "uCamPos");
        fogColorHandle = GLES20.glGetUniformLocation(program, "uFogColor");
        fogNearHandle = GLES20.glGetUniformLocation(program, "uFogNear");
        fogFarHandle = GLES20.glGetUniformLocation(program, "uFogFar");
        fogOnHandle = GLES20.glGetUniformLocation(program, "uFogOn");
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

    private static float mapY(float elevation, float min, float span) {
        return (elevation - min) / span * HEIGHT_SCALE - 0.25f;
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
        final float du = atlasWidth > 0 ? TILE_PX / atlasWidth : 0f;
        final float dv = atlasHeight > 0 ? TILE_PX / atlasHeight : 0f;
        // Two map cells per quad keeps the vertex buffer near 5 MB on this device.
        final int step = 2;
        final int cols = (w - 1) / step;
        final int rows = (ht - 1) / step;
        final int quadCount = cols * rows;
        mesh = ByteBuffer.allocateDirect(quadCount * 6 * FLOATS_PER_VERTEX * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        for (int y = 0; y < rows; ++y) {
            final int gy0 = y * step;
            final int gy1 = Math.min(ht - 1, gy0 + step);
            for (int x = 0; x < cols; ++x) {
                final int gx0 = x * step;
                final int gx1 = Math.min(w - 1, gx0 + step);
                final int idx = gy0 * w + gx0;
                final int cell = t != null && t[idx] >= 0 && t[idx] < uv.length / 2
                        ? (t[idx] & 0xffff) : 0;
                // Inset by half a texel: sampling exactly on the block border with
                // GL_LINEAR bleeds the neighbouring atlas block into the seam.
                final float halfU = atlasWidth > 0 ? 0.5f / atlasWidth : 0f;
                final float halfV = atlasHeight > 0 ? 0.5f / atlasHeight : 0f;
                final float u0 = uv[cell * 2] + halfU;
                final float v0 = uv[cell * 2 + 1] + halfV;
                final float u1 = u0 + Math.max(du - 2f * halfU, 1e-4f);
                final float v1 = v0 + Math.max(dv - 2f * halfV, 1e-4f);
                emit(mesh, h, w, ht, min, span, gx0, gy0, u0, v0);
                emit(mesh, h, w, ht, min, span, gx1, gy0, u1, v0);
                emit(mesh, h, w, ht, min, span, gx1, gy1, u1, v1);
                emit(mesh, h, w, ht, min, span, gx0, gy0, u0, v0);
                emit(mesh, h, w, ht, min, span, gx1, gy1, u1, v1);
                emit(mesh, h, w, ht, min, span, gx0, gy1, u0, v1);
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
            int err = GLES20.glGetError();
            if (err != GLES20.GL_NO_ERROR) status = "atlas upload error " + err;
        }

        buildObjects(h, w, ht, min, span);
        buildWater(min, span, w, ht);

        status = String.format(Locale.US,
                "mesh %dx%d quads %d atlas %dx%d tex %d objects %d/%d water %s fog %s",
                w, ht, quadCount, atlasWidth, atlasHeight, textureId, objectCount,
                objects == null ? 0 : objects.length,
                waterEnabled ? String.format(Locale.US, "on@%.0f", waterHeight) : "off",
                fogEnabled ? String.format(Locale.US, "far%.0f", fogFar) : "off");
        Log.i("ra3port", status);
        meshPending = false;
        heights = null;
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
            final float base = mapY(h[gy * w + gx] & 0xffff, min, span) - 0.002f;

            footprint(type, size);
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

    /** Footprint width, depth and height in map cells derived from the type name. */
    private static void footprint(String type, float[] out) {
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
            // Scenery props: containers, fences, rocks, bushes, grass patches.
            out[0] = 1.4f; out[1] = 1.4f; out[2] = 1.2f;
        }
    }

    /**
     * Faction colour for real structures and units, natural scenery tones for
     * props. A per-type shade keeps identical object types identical while
     * different types stay distinguishable.
     */
    private static void objectColor(String type, float[] out) {
        final String n = type == null ? "" : type.toLowerCase(Locale.US);
        float r, g, b;
        if (n.startsWith("allied")) {
            r = 0.42f; g = 0.58f; b = 0.88f;
        } else if (n.startsWith("soviet")) {
            r = 0.86f; g = 0.34f; b = 0.28f;
        } else if (n.startsWith("japan")) {
            r = 0.92f; g = 0.90f; b = 0.84f;
        } else if (n.startsWith("tutorial")) {
            r = 0.80f; g = 0.72f; b = 0.28f;
        } else {
            // Scenery props cycle through moss green, dry grass and stone grey.
            final int k = Math.abs(type == null ? 0 : type.hashCode()) % 3;
            if (k == 0) {
                r = 0.30f; g = 0.42f; b = 0.22f;
            } else if (k == 1) {
                r = 0.48f; g = 0.44f; b = 0.28f;
            } else {
                r = 0.46f; g = 0.46f; b = 0.44f;
            }
        }
        final int h = type == null ? 0 : type.hashCode();
        final float shade = 0.86f + 0.28f * ((h & 0xff) / 255f);
        out[0] = Math.min(1f, r * shade);
        out[1] = Math.min(1f, g * shade);
        out[2] = Math.min(1f, b * shade);
    }

    /** Translucent water plane, only when the map really has water above the sea floor. */
    private void buildWater(int min, float span, int w, int ht) {
        waterQuad = null;
        if (!waterEnabled) return;
        if (waterHeight <= min || waterHeight > min + span) return;
        final float y = mapY(waterHeight, min, span);
        final float x0 = mapX(0, w, ht), x1 = mapX(w - 1, w, ht);
        final float z0 = mapZ(0, w, ht), z1 = mapZ(ht - 1, w, ht);
        final float[] quad = {
                x0, y, z0, 0.20f, 0.44f, 0.68f, 0.62f, 0f, 0f, 0f, 1f, 0f,
                x1, y, z0, 0.20f, 0.44f, 0.68f, 0.62f, 0f, 0f, 0f, 1f, 0f,
                x1, y, z1, 0.20f, 0.44f, 0.68f, 0.62f, 0f, 0f, 0f, 1f, 0f,
                x0, y, z0, 0.20f, 0.44f, 0.68f, 0.62f, 0f, 0f, 0f, 1f, 0f,
                x1, y, z1, 0.20f, 0.44f, 0.68f, 0.62f, 0f, 0f, 0f, 1f, 0f,
                x0, y, z1, 0.20f, 0.44f, 0.68f, 0.62f, 0f, 0f, 0f, 1f, 0f,
        };
        waterQuad = ByteBuffer.allocateDirect(quad.length * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        waterQuad.put(quad).position(0);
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

    /** Append one vertex: position, white tint, atlas UV and height-field normal. */
    private static void emit(FloatBuffer out, short[] h, int w, int ht,
                             int min, float span, int gx, int gy, float u, float v) {
        out.put(mapX(gx, w, ht));
        out.put(mapY(h[gy * w + gx] & 0xffff, min, span));
        out.put(mapZ(gy, w, ht));
        out.put(1f);
        out.put(1f);
        out.put(1f);
        out.put(1f);
        out.put(u);
        out.put(v);
        final int xm = Math.max(0, gx - 1);
        final int xp = Math.min(w - 1, gx + 1);
        final int ym = Math.max(0, gy - 1);
        final int yp = Math.min(ht - 1, gy + 1);
        final float dx = mapX(xp, w, ht) - mapX(xm, w, ht);
        final float dz = mapZ(yp, w, ht) - mapZ(ym, w, ht);
        final float dhx = mapY(h[gy * w + xp] & 0xffff, min, span)
                - mapY(h[gy * w + xm] & 0xffff, min, span);
        final float dhz = mapY(h[yp * w + gx] & 0xffff, min, span)
                - mapY(h[ym * w + gx] & 0xffff, min, span);
        final float nx = -dhx / Math.max(dx, 1e-6f);
        final float nz = -dhz / Math.max(dz, 1e-6f);
        final float ny = 1f;
        final float inv = (float) (1.0 / Math.sqrt(nx * nx + ny * ny + nz * nz));
        out.put(nx * inv);
        out.put(ny * inv);
        out.put(nz * inv);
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
        GLES20.glViewport(0, 0, width, height);
    }

    @Override
    public void onDrawFrame(GL10 gl) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT | GLES20.GL_DEPTH_BUFFER_BIT);
        if (program == 0) return;
        if (meshPending) buildMesh();
        if (mesh == null) return;

        GLES20.glUseProgram(program);
        final float aspect = (float) viewportWidth / viewportHeight;
        float[] view = translate(panX, -0.05f + panY, -distance);
        view = multiply(view, rotateX(-pitch));
        view = multiply(view, rotateY(yaw));
        float[] mvp = multiply(perspective(0.9f, aspect, 0.05f, 30f), view);
        lastMvp = mvp;
        GLES20.glUniformMatrix4fv(mvpHandle, 1, false, mvp, 0);

        final float[] inv = invertAffine(view);
        GLES20.glUniform3f(camPosHandle, inv[12], inv[13], inv[14]);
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
        // --- terrain -------------------------------------------------------
        bindVertexLayout(mesh, 0);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, rowCount[0]);

        // --- objects -------------------------------------------------------
        if (boxes != null && boxIndexCount > 0) {
            GLES20.glUniform1f(texturedHandle, 0f);
            bindVertexLayout(boxes, 0);
            boxIndices.position(0);
            GLES20.glDrawElements(GLES20.GL_TRIANGLES, boxIndexCount,
                    GLES20.GL_UNSIGNED_SHORT, boxIndices);
        }

        // --- water ---------------------------------------------------------
        if (waterQuad != null) {
            GLES20.glUniform1f(texturedHandle, 0f);
            GLES20.glEnable(GLES20.GL_BLEND);
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA);
            GLES20.glDepthMask(false);
            bindVertexLayout(waterQuad, 0);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 6);
            GLES20.glDepthMask(true);
            GLES20.glDisable(GLES20.GL_BLEND);
        }

        // --- selection highlight -------------------------------------------
        if (selection != null) {
            GLES20.glUniform1f(texturedHandle, 0f);
            bindVertexLayout(selection, 0);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, BOX_VERTS);
        }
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
    }
}
