package com.qzrsa.ra3port.gles;

import android.opengl.GLES20;
import android.opengl.GLSurfaceView;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/** GLES 2.0 renderer for the native-decoded RA3 height map. */
public class TerrainRenderer implements GLSurfaceView.Renderer {
    private static final String VERTEX_SHADER =
            "attribute vec3 aPos;\n" +
            "attribute vec4 aColor;\n" +
            "uniform mat4 uMvp;\n" +
            "varying vec4 vColor;\n" +
            "void main() {\n" +
            "  vColor = aColor;\n" +
            "  gl_Position = uMvp * vec4(aPos, 1.0);\n" +
            "}";

    private static final String FRAGMENT_SHADER =
            "precision mediump float;\n" +
            "varying vec4 vColor;\n" +
            "void main() {\n" +
            "  gl_FragColor = vColor;\n" +
            "}";

    private volatile short[] heights;
    private volatile byte[] colors;
    private volatile int gridWidth;
    private volatile int gridHeight;
    private volatile boolean meshPending;

    private int program;
    private int posHandle;
    private int colorHandle;
    private int mvpHandle;
    private FloatBuffer mesh;
    private int vertexCount;
    private long startNanos;
    private volatile String status = "waiting for native terrain";

    public void setTerrain(short[] h, byte[] rgba, int width, int height) {
        this.heights = h;
        this.colors = rgba;
        this.gridWidth = width;
        this.gridHeight = height;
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
        mvpHandle = GLES20.glGetUniformLocation(program, "uMvp");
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

    private void buildMesh() {
        final short[] h = heights;
        final byte[] c = colors;
        final int w = gridWidth;
        final int ht = gridHeight;
        if (h == null || c == null || w < 2 || ht < 2 || h.length < w * ht) return;

        int min = 0xffff, max = 0;
        for (short e : h) {
            int v = e & 0xffff;
            if (v < min) min = v;
            if (v > max) max = v;
        }
        final float span = max > min ? (max - min) : 1f;
        // Downsample by 2 so the mesh stays well below 1 MB of vertex data.
        final int step = 2;
        final int cols = (w - 1) / step;
        final int rows = (ht - 1) / step;
        final float[] data = new float[cols * rows * 6 * 7];
        int p = 0;
        for (int y = 0; y < rows; ++y) {
            for (int x = 0; x < cols; ++x) {
                int x0 = x * step, y0 = y * step;
                int x1 = Math.min(x0 + step, w - 1), y1 = Math.min(y0 + step, ht - 1);
                int[] xi = {x0, x1, x0, x0, x1, x1};
                int[] yi = {y0, y0, y1, y1, y0, y1};
                for (int k = 0; k < 6; ++k) {
                    int idx = yi[k] * w + xi[k];
                    float px = (xi[k] - w / 2f) / Math.max(w, ht) * 2f;
                    float py = ((h[idx] & 0xffff) - min) / span * 0.55f - 0.25f;
                    float pz = (yi[k] - ht / 2f) / Math.max(w, ht) * 2f;
                    data[p++] = px; data[p++] = py; data[p++] = pz;
                    for (int ch = 0; ch < 4; ++ch) {
                        data[p++] = (c[idx * 4 + ch] & 0xff) / 255f;
                    }
                }
            }
        }
        mesh = ByteBuffer.allocateDirect(data.length * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        mesh.put(data).position(0);
        vertexCount = cols * rows * 6;
        status = "mesh " + w + "x" + ht + " -> " + vertexCount + " vertices";
        meshPending = false;
        heights = null;
        colors = null;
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
        mesh.position(0);
        GLES20.glVertexAttribPointer(posHandle, 3, GLES20.GL_FLOAT, false, 28, mesh);
        GLES20.glEnableVertexAttribArray(posHandle);
        mesh.position(3);
        GLES20.glVertexAttribPointer(colorHandle, 4, GLES20.GL_FLOAT, false, 28, mesh);
        GLES20.glEnableVertexAttribArray(colorHandle);

        float angle = (System.nanoTime() - startNanos) / 12_000_000_000f;
        float[] mvp = perspective(0.9f, 1.2f, 0.1f, 20f);
        mvp = multiply(mvp, translate(0f, -0.05f, -3.2f));
        mvp = multiply(mvp, rotateX(-0.85f));
        mvp = multiply(mvp, rotateY(angle));
        GLES20.glUniformMatrix4fv(mvpHandle, 1, false, mvp, 0);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, vertexCount);
    }
}
