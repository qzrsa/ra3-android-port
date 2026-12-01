package com.qzrsa.ra3port.gles;

import android.opengl.GLES20;
import android.opengl.GLSurfaceView;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Locale;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * GLES 2.0 renderer for the native-decoded RA3 height field, tile atlas and objects.
 *
 * Every blend cell is drawn as its own quad so it can carry a full 64x64 atlas
 * rectangle, and the fragment stage applies the map's GlobalLighting ambient,
 * diffuse and sun vector to per-vertex normals taken from the height field.
 */
public class TerrainRenderer implements GLSurfaceView.Renderer {
    private static final String VERTEX_SHADER =
            "attribute vec3 aPos;\n" +
            "attribute vec4 aColor;\n" +
            "attribute vec2 aUV;\n" +
            "attribute vec3 aNormal;\n" +
            "uniform mat4 uMvp;\n" +
            "uniform vec3 uLightDir;\n" +
            "uniform vec3 uAmbient;\n" +
            "uniform vec3 uDiffuse;\n" +
            "varying vec4 vColor;\n" +
            "varying vec2 vUV;\n" +
            "varying vec3 vLight;\n" +
            "void main() {\n" +
            "  float ndl = max(dot(normalize(aNormal), normalize(uLightDir)), 0.0);\n" +
            "  vLight = uAmbient + uDiffuse * ndl;\n" +
            "  vColor = aColor;\n" +
            "  vUV = aUV;\n" +
            "  gl_Position = uMvp * vec4(aPos, 1.0);\n" +
            "}";

    private static final String FRAGMENT_SHADER =
            "precision mediump float;\n" +
            "uniform sampler2D uTex;\n" +
            "uniform float uTextured;\n" +
            "varying vec4 vColor;\n" +
            "varying vec2 vUV;\n" +
            "varying vec3 vLight;\n" +
            "void main() {\n" +
            "  if (uTextured > 0.5) {\n" +
            "    vec3 albedo = texture2D(uTex, vUV).rgb * vColor.rgb;\n" +
            "    gl_FragColor = vec4(albedo * vLight, vColor.a);\n" +
            "  } else {\n" +
            "    gl_FragColor = vColor;\n" +
            "  }\n" +
            "}";

    private static final int FLOATS_PER_VERTEX = 12;    // pos3 + color4 + uv2 + normal3
    private static final int STRIDE = FLOATS_PER_VERTEX * 4;
    private static final int MARKER_STRIDE = 9 * 4;     // pos3 + color4 + uv2
    private static final float WORLD_SCALE = 10.0f;
    private static final float HEIGHT_SCALE = 0.30f;
    // RA3 v27 blend tiles resolve to 32x32 atlas sub-tiles (8x8 per texture).
    private static final float TILE_PX = 32f;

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

    // Orbit camera state driven by touch input.
    private volatile float yaw = -0.6f;
    private volatile float pitch = 1.15f;
    private volatile float distance = 1.9f;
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
    private int textureId;
    private FloatBuffer mesh;
    private FloatBuffer markers;
    private int[] rowFirst;
    private int[] rowCount;
    private int markerCount;
    private int viewportWidth = 1;
    private int viewportHeight = 1;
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
    }

    public String getStatus() {
        return status;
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
        pitch = 1.15f;
        distance = 1.9f;
        panX = 0f;
        panY = 0f;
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
        rowFirst = new int[]{0};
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
            // A 64x64 atlas block covers roughly two screen pixels per map cell, so
            // without mipmaps the linear filter aliases into diagonal hatching.
            GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D);
            int err = GLES20.glGetError();
            if (err != GLES20.GL_NO_ERROR) status = "atlas upload error " + err;
        }

        final String[] list = objects;
        if (list != null && list.length > 0) {
            final float[] mark = new float[list.length * 9];
            int m = 0, kept = 0;
            for (String record : list) {
                String[] parts = record.split("\\|");
                if (parts.length < 3) continue;
                try {
                    float wx = Float.parseFloat(parts[1]);
                    float wy = Float.parseFloat(parts[2]);
                    int gx = Math.max(0, Math.min(w - 1, (int) (wx / WORLD_SCALE)));
                    int gy = Math.max(0, Math.min(ht - 1, (int) (wy / WORLD_SCALE)));
                    boolean ambientObject = parts[0].startsWith("Amb_");
                    mark[m++] = mapX(gx + 0.5f, w, ht);
                    mark[m++] = mapY(h[gy * w + gx] & 0xffff, min, span) + 0.035f;
                    mark[m++] = mapZ(gy + 0.5f, w, ht);
                    mark[m++] = ambientObject ? 0.30f : 1.0f;
                    mark[m++] = ambientObject ? 0.95f : 0.25f;
                    mark[m++] = ambientObject ? 0.45f : 0.15f;
                    mark[m++] = 1.0f;
                    mark[m++] = 0f;
                    mark[m++] = 0f;
                    ++kept;
                } catch (NumberFormatException ignored) {
                    // skip malformed record
                }
            }
            markerCount = kept;
            markers = ByteBuffer.allocateDirect(list.length * 9 * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();
            markers.put(mark).position(0);
        }
        status = String.format(Locale.US,
                "mesh %dx%d quads %d atlas %dx%d tex %d objects %d light %.2f/%.2f/%.2f water %.0f",
                w, ht, quadCount, atlasWidth, atlasHeight, textureId, markerCount,
                lightDir[0], lightDir[1], lightDir[2], waterHeight);
        meshPending = false;
        heights = null;
        colors = null;
        tiles = null;
        atlas = null;
        tileUv = null;
        objects = null;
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
        float[] mvp = perspective(0.9f, aspect, 0.05f, 30f);
        mvp = multiply(mvp, translate(panX, -0.05f + panY, -distance));
        mvp = multiply(mvp, rotateX(-pitch));
        mvp = multiply(mvp, rotateY(yaw));
        GLES20.glUniformMatrix4fv(mvpHandle, 1, false, mvp, 0);
        GLES20.glUniform3f(lightDirHandle, lightDir[0], lightDir[1], lightDir[2]);
        GLES20.glUniform3f(ambientHandle, ambient[0], ambient[1], ambient[2]);
        GLES20.glUniform3f(diffuseHandle, diffuse[0], diffuse[1], diffuse[2]);

        GLES20.glUniform1i(texHandle, 0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId);
        GLES20.glUniform1f(texturedHandle, textureId != 0 ? 1f : 0f);
        mesh.position(0);
        GLES20.glVertexAttribPointer(posHandle, 3, GLES20.GL_FLOAT, false, STRIDE, mesh);
        GLES20.glEnableVertexAttribArray(posHandle);
        mesh.position(3);
        GLES20.glVertexAttribPointer(colorHandle, 4, GLES20.GL_FLOAT, false, STRIDE, mesh);
        GLES20.glEnableVertexAttribArray(colorHandle);
        mesh.position(7);
        GLES20.glVertexAttribPointer(uvHandle, 2, GLES20.GL_FLOAT, false, STRIDE, mesh);
        GLES20.glEnableVertexAttribArray(uvHandle);
        mesh.position(9);
        GLES20.glVertexAttribPointer(normalHandle, 3, GLES20.GL_FLOAT, false, STRIDE, mesh);
        GLES20.glEnableVertexAttribArray(normalHandle);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, rowCount[0]);

        if (markers != null && markerCount > 0) {
            GLES20.glUniform1f(texturedHandle, 0f);
            GLES20.glDisableVertexAttribArray(normalHandle);
            GLES20.glVertexAttrib3f(normalHandle, 0f, 1f, 0f);
            markers.position(0);
            GLES20.glVertexAttribPointer(posHandle, 3, GLES20.GL_FLOAT, false,
                    MARKER_STRIDE, markers);
            GLES20.glEnableVertexAttribArray(posHandle);
            markers.position(3);
            GLES20.glVertexAttribPointer(colorHandle, 4, GLES20.GL_FLOAT, false,
                    MARKER_STRIDE, markers);
            GLES20.glEnableVertexAttribArray(colorHandle);
            markers.position(7);
            GLES20.glVertexAttribPointer(uvHandle, 2, GLES20.GL_FLOAT, false,
                    MARKER_STRIDE, markers);
            GLES20.glEnableVertexAttribArray(uvHandle);
            gl.glPointSize(7f);
            GLES20.glDrawArrays(GLES20.GL_POINTS, 0, markerCount);
        }
    }
}
