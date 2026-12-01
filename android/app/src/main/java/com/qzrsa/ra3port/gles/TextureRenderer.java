package com.qzrsa.ra3port.gles;

import android.opengl.GLES20;
import android.opengl.GLSurfaceView;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/** Renders one decoded RGBA8888 RA3 texture as a full-screen quad. */
public class TextureRenderer implements GLSurfaceView.Renderer {
    private static final String VERTEX_SHADER =
            "attribute vec4 aPos;\n" +
            "attribute vec2 aUv;\n" +
            "varying vec2 vUv;\n" +
            "void main() {\n" +
            "  vUv = aUv;\n" +
            "  gl_Position = aPos;\n" +
            "}";

    private static final String FRAGMENT_SHADER =
            "precision mediump float;\n" +
            "varying vec2 vUv;\n" +
            "uniform sampler2D uTex;\n" +
            "void main() {\n" +
            "  gl_FragColor = texture2D(uTex, vUv);\n" +
            "}";

    private final int[] texture = {0};
    private final int[] program = {0};
    private volatile byte[] pixels;
    private volatile int imageWidth;
    private volatile int imageHeight;
    private volatile boolean uploadPending;
    private int posHandle;
    private int uvHandle;
    private int texHandle;
    private int textureId;
    private FloatBuffer quad;
    private String status = "waiting";

    public void setTexture(byte[] rgba, int width, int height) {
        this.pixels = rgba;
        this.imageWidth = width;
        this.imageHeight = height;
        this.uploadPending = true;
    }

    public String getStatus() {
        return status;
    }

    @Override
    public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        GLES20.glClearColor(0.08f, 0.08f, 0.10f, 1.0f);
        int vs = compile(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER);
        int fs = compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER);
        program[0] = GLES20.glCreateProgram();
        GLES20.glAttachShader(program[0], vs);
        GLES20.glAttachShader(program[0], fs);
        GLES20.glLinkProgram(program[0]);
        int[] linked = {0};
        GLES20.glGetProgramiv(program[0], GLES20.GL_LINK_STATUS, linked, 0);
        if (linked[0] == 0) {
            status = "link error: " + GLES20.glGetProgramInfoLog(program[0]);
            return;
        }
        posHandle = GLES20.glGetAttribLocation(program[0], "aPos");
        uvHandle = GLES20.glGetAttribLocation(program[0], "aUv");
        texHandle = GLES20.glGetUniformLocation(program[0], "uTex");

        GLES20.glGenTextures(1, texture, 0);
        textureId = texture[0];
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

        float[] quadData = {
                -1f, -1f, 0f, 0f,
                 1f, -1f, 1f, 0f,
                -1f,  1f, 0f, 1f,
                 1f,  1f, 1f, 1f
        };
        quad = ByteBuffer.allocateDirect(quadData.length * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        quad.put(quadData).position(0);
        status = "GL ready";
    }

    private int compile(int type, String source) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, source);
        GLES20.glCompileShader(shader);
        int[] compiled = {0};
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0);
        if (compiled[0] == 0) {
            status = "shader error: " + GLES20.glGetShaderInfoLog(shader);
        }
        return shader;
    }

    @Override
    public void onSurfaceChanged(GL10 gl, int width, int height) {
        GLES20.glViewport(0, 0, width, height);
    }

    @Override
    public void onDrawFrame(GL10 gl) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        if (program[0] == 0 || quad == null) return;

        if (uploadPending && pixels != null) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId);
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
                    imageWidth, imageHeight, 0, GLES20.GL_RGBA,
                    GLES20.GL_UNSIGNED_BYTE, ByteBuffer.wrap(pixels));
            int err = GLES20.glGetError();
            status = err == GLES20.GL_NO_ERROR
                    ? "rendered " + imageWidth + "x" + imageHeight
                    : "glTexImage2D error=" + err;
            uploadPending = false;
            pixels = null;
        }

        GLES20.glUseProgram(program[0]);
        quad.position(0);
        GLES20.glVertexAttribPointer(posHandle, 2, GLES20.GL_FLOAT, false, 16, quad);
        GLES20.glEnableVertexAttribArray(posHandle);
        quad.position(2);
        GLES20.glVertexAttribPointer(uvHandle, 2, GLES20.GL_FLOAT, false, 16, quad);
        GLES20.glEnableVertexAttribArray(uvHandle);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId);
        GLES20.glUniform1i(texHandle, 0);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }
}
