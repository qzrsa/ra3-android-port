package com.qzrsa.ra3port.gles;

import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.opengl.Matrix;
import android.util.Log;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * Draws a single W3DMesh record with its DDS diffuse map.
 *
 * <p>The vertex buffer arrives interleaved as {@code px py pz nx ny nz u v}
 * (32 bytes per vertex), which is exactly what the DXT-heavy RA3 art expects:
 * positions are already in model space, normals are unit length, and the UV set
 * is t0. Lighting is the same Lambert term the terrain uses so both screens look
 * like they belong to the same game.
 */
public final class ModelRenderer implements GLSurfaceView.Renderer {

    private static final String TAG = "ra3port";

    private static final int FLOATS_PER_VERTEX = 8;
    private static final int BYTES_PER_VERTEX = FLOATS_PER_VERTEX * 4;

    private static final String VERTEX_SHADER =
            "uniform mat4 uMvp;\n"
            + "uniform mat4 uModel;\n"
            + "uniform vec3 uLightDir;\n"
            + "uniform vec3 uAmbient;\n"
            + "uniform vec3 uDiffuse;\n"
            + "attribute vec3 aPos;\n"
            + "attribute vec3 aNormal;\n"
            + "attribute vec2 aUv;\n"
            + "varying vec2 vUv;\n"
            + "varying vec3 vLight;\n"
            + "void main() {\n"
            + "    vUv = vec2(aUv.x, 1.0 - aUv.y);\n"
            + "    vec3 n = normalize((uModel * vec4(aNormal, 0.0)).xyz);\n"
            + "    float ndl = abs(dot(n, normalize(uLightDir)));\n"
            + "    vLight = uAmbient + uDiffuse * ndl;\n"
            + "    gl_Position = uMvp * vec4(aPos, 1.0);\n"
            + "}\n";

    private static final String FRAGMENT_SHADER =
            "precision mediump float;\n"
            + "varying vec2 vUv;\n"
            + "varying vec3 vLight;\n"
            + "uniform sampler2D uTexture;\n"
            + "uniform float uTextured;\n"
            + "void main() {\n"
            + "    vec3 base = vec3(0.70, 0.72, 0.76);\n"
            + "    if (uTextured > 0.5) base = texture2D(uTexture, vUv).rgb;\n"
            + "    gl_FragColor = vec4(base * vLight, 1.0);\n"
            + "}\n";

    // --- mesh data -------------------------------------------------------
    private volatile boolean pending;
    private float[] vertices = new float[0];
    private short[] indices = new short[0];
    private int textureWidth;
    private int textureHeight;
    private byte[] texturePixels = new byte[0];
    private volatile String status = "waiting for mesh";
    private volatile String[] details = new String[0];

    // --- GL state --------------------------------------------------------
    private int program;
    private int aPos;
    private int aNormal;
    private int aUv;
    private int uMvp;
    private int uModel;
    private int uLightDir;
    private int uAmbient;
    private int uDiffuse;
    private int uTexture;
    private int uTextured;
    private int textureId;

    private FloatBuffer vertexBuffer;
    private ShortBuffer indexBuffer;

    private final float[] projection = new float[16];
    private final float[] view = new float[16];
    private final float[] model = new float[16];
    private final float[] mvp = new float[16];

    private int viewWidth = 1;
    private int viewHeight = 1;

    // Camera orbits the model centre.
    private volatile float yaw = 0.85f;
    private volatile float pitch = 0.50f;
    private volatile float distance = 1.75f;
    private float centerX;
    private float centerY;
    private float centerZ;
    private float radius = 1.0f;

    // The map sun vector, reused from the terrain path so lighting matches.
    private volatile float sunX = 0.45f;
    private volatile float sunY = 0.62f;
    private volatile float sunZ = 0.64f;
    private volatile float ambient = 0.50f;
    private volatile float diffuse = 0.72f;

    public void setMesh(float[] verts, short[] tris, int texW, int texH, byte[] rgba) {
        vertices = verts != null ? verts : new float[0];
        indices = tris != null ? tris : new short[0];
        textureWidth = texW;
        textureHeight = texH;
        texturePixels = rgba != null ? rgba : new byte[0];
        pending = true;
        final int count = vertices.length / FLOATS_PER_VERTEX;
        final StringBuilder sb = new StringBuilder();
        sb.append("mesh verts=").append(count).append(" tris=").append(indices.length / 3);
        sb.append(" tex=").append(texW).append('x').append(texH);
        status = sb.toString();
        Log.i(TAG, status);
    }

    public String status() {
        return status;
    }

    public String[] details() {
        return details;
    }

    public void setSun(float x, float y, float z, float amb, float dif) {
        sunX = x;
        sunY = y;
        sunZ = z;
        ambient = amb;
        diffuse = dif;
    }

    public void orbit(float dx, float dy) {
        yaw += dx;
        pitch = Math.max(-1.35f, Math.min(1.35f, pitch + dy));
    }

    public void zoom(float factor) {
        distance = Math.max(0.35f, Math.min(8.0f, distance * factor));
    }

    public void resetCamera() {
        yaw = 0.85f;
        pitch = 0.50f;
        distance = 1.75f;
    }

    @Override
    public void onSurfaceCreated(GL10 unused, EGLConfig config) {
        GLES20.glClearColor(0.055f, 0.062f, 0.078f, 1f);
        GLES20.glEnable(GLES20.GL_DEPTH_TEST);
        GLES20.glDisable(GLES20.GL_CULL_FACE);
        program = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER);
        aPos = GLES20.glGetAttribLocation(program, "aPos");
        aNormal = GLES20.glGetAttribLocation(program, "aNormal");
        aUv = GLES20.glGetAttribLocation(program, "aUv");
        uMvp = GLES20.glGetUniformLocation(program, "uMvp");
        uModel = GLES20.glGetUniformLocation(program, "uModel");
        uLightDir = GLES20.glGetUniformLocation(program, "uLightDir");
        uAmbient = GLES20.glGetUniformLocation(program, "uAmbient");
        uDiffuse = GLES20.glGetUniformLocation(program, "uDiffuse");
        uTexture = GLES20.glGetUniformLocation(program, "uTexture");
        uTextured = GLES20.glGetUniformLocation(program, "uTextured");
        textureId = 0;
    }

    @Override
    public void onSurfaceChanged(GL10 unused, int width, int height) {
        viewWidth = Math.max(1, width);
        viewHeight = Math.max(1, height);
        GLES20.glViewport(0, 0, viewWidth, viewHeight);
        final float aspect = (float) viewWidth / viewHeight;
        Matrix.perspectiveM(projection, 0, 45f, aspect, 0.05f, 400f);
    }

    @Override
    public void onDrawFrame(GL10 unused) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT | GLES20.GL_DEPTH_BUFFER_BIT);
        if (pending) uploadMesh();
        if (indices.length == 0) return;

        updateCamera();

        GLES20.glUseProgram(program);
        GLES20.glUniformMatrix4fv(uMvp, 1, false, mvp, 0);
        GLES20.glUniformMatrix4fv(uModel, 1, false, model, 0);
        GLES20.glUniform3f(uLightDir, sunX, sunY, sunZ);
        GLES20.glUniform3f(uAmbient, ambient, ambient * 0.97f, ambient * 0.92f);
        GLES20.glUniform3f(uDiffuse, diffuse, diffuse * 0.98f, diffuse * 0.94f);

        final boolean textured = textureId != 0;
        GLES20.glUniform1f(uTextured, textured ? 1f : 0f);
        if (textured) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId);
            GLES20.glUniform1i(uTexture, 0);
        }

        vertexBuffer.position(0);
        GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, BYTES_PER_VERTEX, vertexBuffer);
        GLES20.glEnableVertexAttribArray(aPos);
        vertexBuffer.position(3);
        GLES20.glVertexAttribPointer(aNormal, 3, GLES20.GL_FLOAT, false, BYTES_PER_VERTEX, vertexBuffer);
        GLES20.glEnableVertexAttribArray(aNormal);
        vertexBuffer.position(6);
        GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, BYTES_PER_VERTEX, vertexBuffer);
        GLES20.glEnableVertexAttribArray(aUv);

        indexBuffer.position(0);
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, indices.length, GLES20.GL_UNSIGNED_SHORT, indexBuffer);

        GLES20.glDisableVertexAttribArray(aPos);
        GLES20.glDisableVertexAttribArray(aNormal);
        GLES20.glDisableVertexAttribArray(aUv);
    }

    private void updateCamera() {
        final float cp = (float) Math.cos(pitch);
        final float eyeX = centerX + (float) (Math.sin(yaw) * cp) * distance * radius;
        final float eyeY = centerY + (float) Math.sin(pitch) * distance * radius;
        final float eyeZ = centerZ + (float) (Math.cos(yaw) * cp) * distance * radius;
        Matrix.setLookAtM(view, 0,
                eyeX, eyeY, eyeZ,
                centerX, centerY, centerZ,
                0f, 0f, 1f);
        // The mesh is already centred, so the model matrix only needs the
        // translation to the model centre (identity would also work, but keeping
        // it explicit makes the normal transform correct if we later add spin).
        Matrix.setIdentityM(model, 0);
        Matrix.multiplyMM(mvp, 0, projection, 0, view, 0);
        Matrix.multiplyMM(mvp, 0, mvp.clone(), 0, model, 0);
    }

    private void uploadMesh() {
        pending = false;
        final int count = vertices.length / FLOATS_PER_VERTEX;
        if (count == 0) return;

        vertexBuffer = ByteBuffer.allocateDirect(vertices.length * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        vertexBuffer.put(vertices).position(0);
        indexBuffer = ByteBuffer.allocateDirect(indices.length * 2)
                .order(ByteOrder.nativeOrder()).asShortBuffer();
        indexBuffer.put(indices).position(0);

        // Fit the camera to the model's bounding sphere.
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        for (int i = 0; i < count; ++i) {
            final int o = i * FLOATS_PER_VERTEX;
            final float x = vertices[o];
            final float y = vertices[o + 1];
            final float z = vertices[o + 2];
            if (x < minX) minX = x;
            if (y < minY) minY = y;
            if (z < minZ) minZ = z;
            if (x > maxX) maxX = x;
            if (y > maxY) maxY = y;
            if (z > maxZ) maxZ = z;
        }
        centerX = (minX + maxX) * 0.5f;
        centerY = (minY + maxY) * 0.5f;
        centerZ = (minZ + maxZ) * 0.5f;
        final float dx = maxX - minX;
        final float dy = maxY - minY;
        final float dz = maxZ - minZ;
        radius = Math.max(0.5f * (float) Math.sqrt(dx * dx + dy * dy + dz * dz), 0.001f);

        if (textureId != 0) {
            GLES20.glDeleteTextures(1, new int[]{textureId}, 0);
            textureId = 0;
        }
        if (textureWidth > 0 && textureHeight > 0
                && texturePixels.length >= textureWidth * textureHeight * 4) {
            final int[] ids = new int[1];
            GLES20.glGenTextures(1, ids, 0);
            textureId = ids[0];
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId);
            final ByteBuffer pixels = ByteBuffer.allocateDirect(texturePixels.length)
                    .order(ByteOrder.nativeOrder());
            pixels.put(texturePixels).position(0);
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
                    textureWidth, textureHeight, 0,
                    GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels);
            GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER,
                    GLES20.GL_LINEAR_MIPMAP_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER,
                    GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S,
                    GLES20.GL_REPEAT);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T,
                    GLES20.GL_REPEAT);
        }
        final StringBuilder sb = new StringBuilder(status);
        sb.append(" radius=").append((int) radius);
        details = new String[]{sb.toString()};
        status = sb.toString();
        Log.i(TAG, "model uploaded " + status);
    }

    private static int buildProgram(String vs, String fs) {
        final int v = compile(GLES20.GL_VERTEX_SHADER, vs);
        final int f = compile(GLES20.GL_FRAGMENT_SHADER, fs);
        final int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, v);
        GLES20.glAttachShader(p, f);
        GLES20.glLinkProgram(p);
        final int[] ok = new int[1];
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) {
            Log.e(TAG, "link failed: " + GLES20.glGetProgramInfoLog(p));
        }
        return p;
    }

    private static int compile(int type, String source) {
        final int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, source);
        GLES20.glCompileShader(shader);
        final int[] ok = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) {
            Log.e(TAG, "compile failed: " + GLES20.glGetShaderInfoLog(shader));
        }
        return shader;
    }
}
