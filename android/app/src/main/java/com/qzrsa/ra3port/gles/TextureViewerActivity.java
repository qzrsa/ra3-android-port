package com.qzrsa.ra3port.gles;

import android.app.Activity;
import android.os.Bundle;
import android.opengl.GLSurfaceView;
import android.util.Log;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.qzrsa.ra3port.NativeBridge;

import java.util.Locale;
import java.util.concurrent.Executors;

/** Decodes a RefPack/TGA entry to RGBA in native code, then renders it with OpenGL ES 2.0. */
public class TextureViewerActivity extends Activity {
    public static final String EXTRA_BIGPATH = "bigpath";
    public static final String EXTRA_TEXNAME = "texname";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String bigPath = getIntent().getStringExtra(EXTRA_BIGPATH);
        String texName = getIntent().getStringExtra(EXTRA_TEXNAME);
        if (bigPath == null || texName == null) {
            finish();
            return;
        }
        // adb shell / intents may deliver forward slashes; BIG entry names use backslashes.
        texName = texName.replace('/', '\\');

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        TextView label = new TextView(this);
        label.setTextSize(15);
        label.setText("原生 RefPack→TGA→RGBA + OpenGL ES 2.0 渲染\n" + texName);
        root.addView(label, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        GLSurfaceView glView = new GLSurfaceView(this);
        glView.setEGLContextClientVersion(2);
        TextureRenderer renderer = new TextureRenderer();
        glView.setRenderer(renderer);
        root.addView(glView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        final String path = bigPath;
        final String name = texName;
        Executors.newSingleThreadExecutor().execute(() -> {
            try {
                byte[] rgba = NativeBridge.nativeTexturePixels(path, name);
                int[] dims = NativeBridge.nativeTextureSize(path, name);
                if (rgba == null || dims == null || rgba.length != dims[0] * dims[1] * 4) {
                    throw new IllegalStateException("unexpected native texture result");
                }
                runOnUiThread(() -> {
                    renderer.setTexture(rgba, dims[0], dims[1]);
                    label.setText(String.format(Locale.US,
                            "原生解码 %dx%d → OpenGL ES 渲染 (%d RGBA 字节)",
                            dims[0], dims[1], rgba.length));
                    Log.i("ra3port", String.format(Locale.US,
                            "GLES texture ready %dx%d bytes=%d", dims[0], dims[1], rgba.length));
                });
            } catch (Throwable t) {
                runOnUiThread(() -> label.setText("解码失败: " + t));
                Log.w("ra3port", "GLES texture decode failed", t);
            }
        });
    }
}
