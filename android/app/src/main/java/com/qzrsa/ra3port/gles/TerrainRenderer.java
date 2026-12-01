package com.qzrsa.ra3port.gles;

import android.opengl.GLES20;
import android.opengl.GLSurfaceView;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Locale;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/** GLES 2.0 renderer for the native-decoded RA3 height field, tile atlas and objects. */
public class TerrainRenderer implements GLSurfaceView.Renderer {
    private static final String VERTEX_SHADER =
            "attribute vec3 aPos;\n" +
            "attribute vec4 aColor;\n" +
            "attribute vec2 aUV;\n" +
            "uniform mat4 uMvp;\n" +
            "varying vec4 vColor;\n" +
            "varying vec2 vUV;\n" +
            "void main() {\n" +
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
            "void main() {\n" +
            "  if (uTextured > 0.5) {\n" +
            "    gl_FragColor = texture2D(uTex, vUV) * vColor;\n" +
            "  } else {\n" +
            "    gl_FragColor = vColor;\n" +
            "  }\n" +
            "}";

    private static final int STRIDE = 9 * 4;
    private static final float WORLD_SCALE = 10.0f;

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

    private int program;
    private int posHandle;
    private int colorHandle;
    private int uvHandle;
    private int mvpHandle;
    private int texHandle;
    private int texturedHandle;
    private int textureId;
    private FloatBuffer mesh;
    private FloatBuffer markers;
    private int[] rowFirst;
    private int[] rowCount;
    private int markerCount;
    private long startNanos;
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

    public String getStatus() {
        return status;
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
        mvpHandle = GLES20.glGetUniformLocation(program, "uMvp");
        texHandle = GLES20.glGetUniformLocation(program, "uTex");
        texturedHandle = GLES20.glGetUniformLocation(program, "uTextured");
        startNanos = System.nanoTime();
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
        return (elevation - min) / span * 0.55f - 0.25f;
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
        // Step 2 keeps the direct vertex buffer near 1.3 MB on low-memory devices.
        final int step = 2;
        final int cols = (w - 1) / step;
        final int rows = (ht - 1) / step;
        int vertices = 0;
        rowFirst = new int[rows];
        rowCount = new int[rows];
        mesh = ByteBuffer.allocateDirect(rows * cols * 2 * 9 * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        for (int y = 0; y < rows; ++y) {
            rowFirst[y] = vertices;
            rowCount[y] = cols * 2;
            for (int k = 0; k < 2; ++k) {
                int gy = y * step + k * step;
                for (int x = 0; x < cols; ++x) {
                    int gx = x * step;
                    int idx = gy * w + gx;
                    mesh.put(mapX(gx, w, ht));
                    mesh.put(mapY(h[idx] & 0xffff, min, span));
                    mesh.put(mapZ(gy, w, ht));
                    for (int ch = 0; ch < 4; ++ch) {
                        mesh.put((c[idx * 4 + ch] & 0xff) / 255f);
                    }
                    int cell = t != null && t[idx] >= 0 && t[idx] < uv.length / 2
                            ? (t[idx] & 0xffff) : 0;
                    mesh.put(uv[cell * 2]);
                    mesh.put(uv[cell * 2 + 1]);
                    ++vertices;
                }
            }
        }
        mesh.position(0);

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
                    GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER,
                    GLES20.GL_LINEAR);
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
                    atlasWidth, atlasHeight, 0, GLES20.GL_RGBA,
                    GLES20.GL_UNSIGNED_BYTE, ByteBuffer.wrap(a));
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
                    boolean ambient = parts[0].startsWith("Amb_");
                    mark[m++] = mapX(gx + 0.5f, w, ht);
                    mark[m++] = mapY(h[gy * w + gx] & 0xffff, min, span) + 0.035f;
                    mark[m++] = mapZ(gy + 0.5f, w, ht);
                    mark[m++] = ambient ? 0.30f : 1.0f;
                    mark[m++] = ambient ? 0.95f : 0.25f;
                    mark[m++] = ambient ? 0.45f : 0.15f;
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
                "mesh %dx%d atlas %dx%d tex %d objects %d",
                w, ht, atlasWidth, atlasHeight, textureId, markerCount);
        meshPending = false;
        heights = null;
        colors = null;
        tiles = null;
        atlas = null;
        tileUv = null;
        objects = null;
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
        GLES20.glViewport(0, 0, width, height);
    }

    @Override
    public void onDrawFrame(GL10 gl) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT | GLES20.GL_DEPTH_BUFFER_BIT);
        if (program == 0) return;
        if (meshPending) buildMesh();
        if (mesh == null) return;

        GLES20.glUseProgram(program);
        float angle = (System.nanoTime() - startNanos) / 12_000_000_000f;
        float[] mvp = perspective(0.9f, 1.2f, 0.1f, 20f);
        mvp = multiply(mvp, translate(0f, -0.05f, -3.2f));
        mvp = multiply(mvp, rotateX(-0.85f));
        mvp = multiply(mvp, rotateY(angle));
        GLES20.glUniformMatrix4fv(mvpHandle, 1, false, mvp, 0);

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
        for (int y = 0; y < rowFirst.length; ++y) {
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, rowFirst[y], rowCount[y]);
        }

        if (markers != null && markerCount > 0) {
            GLES20.glUniform1f(texturedHandle, 0f);
            markers.position(0);
            GLES20.glVertexAttribPointer(posHandle, 3, GLES20.GL_FLOAT, false, STRIDE, markers);
            GLES20.glEnableVertexAttribArray(posHandle);
            markers.position(3);
            GLES20.glVertexAttribPointer(colorHandle, 4, GLES20.GL_FLOAT, false, STRIDE, markers);
            GLES20.glEnableVertexAttribArray(colorHandle);
            markers.position(7);
            GLES20.glVertexAttribPointer(uvHandle, 2, GLES20.GL_FLOAT, false, STRIDE, markers);
            GLES20.glEnableVertexAttribArray(uvHandle);
            gl.glPointSize(7f);
            GLES20.glDrawArrays(GLES20.GL_POINTS, 0, markerCount);
        }
    }
}
