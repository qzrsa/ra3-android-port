package com.qzrsa.ra3port.gles;

import android.app.Activity;
import android.opengl.GLSurfaceView;
import android.os.Bundle;
import android.util.Log;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.qzrsa.ra3port.NativeBridge;

/**
 * First screen that shows a real RA3 building instead of a placeholder box.
 *
 * <p>It loads a W3DMesh record payload (extracted from {@code data\static.bin})
 * and the matching DDS diffuse map, both decoded by the same native code the
 * desktop probe uses, and renders them with one textured Lambert pass.
 *
 * <p>Input: one finger orbits, pinch zooms, double tap resets.
 */
public class ModelViewerActivity extends Activity {
    public static final String EXTRA_MESH = "meshpath";
    public static final String EXTRA_TEXTURE = "texpath";
    public static final String EXTRA_TITLE = "title";
    private static final String TAG = "ra3port";

    private ModelRenderer renderer;
    private ScaleGestureDetector scaleDetector;
    private TextView info;
    private float lastX;
    private float lastY;
    private long downMs;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String meshPath = getIntent().getStringExtra(EXTRA_MESH);
        String texPath = getIntent().getStringExtra(EXTRA_TEXTURE);
        String title = getIntent().getStringExtra(EXTRA_TITLE);
        if (meshPath == null) {
            meshPath = getExternalFilesDir(null) + "/abairfield.mesh";
        }
        if (texPath == null) {
            texPath = getExternalFilesDir(null) + "/abairfield.dds";
        }
        if (title == null) {
            title = "RA3 原生模型 / GLES（单指旋转·捏合缩放·双击复位）";
        }

        final String finalMesh = meshPath;
        final String finalTex = texPath;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        TextView header = new TextView(this);
        header.setText(title);
        header.setTextSize(14f);
        header.setPadding(12, 12, 12, 6);
        info = new TextView(this);
        info.setTextSize(11f);
        info.setPadding(12, 0, 12, 8);
        info.setText("loading " + meshPath);
        final GLSurfaceView view = new GLSurfaceView(this);
        view.setEGLContextClientVersion(2);
        renderer = new ModelRenderer();
        view.setRenderer(renderer);
        view.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(header);
        root.addView(info);
        root.addView(view);
        setContentView(root);

        scaleDetector = new ScaleGestureDetector(this,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScale(ScaleGestureDetector detector) {
                        renderer.zoom(1f / detector.getScaleFactor());
                        return true;
                    }
                });

        view.setOnTouchListener((v, event) -> {
            scaleDetector.onTouchEvent(event);
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    lastX = event.getX();
                    lastY = event.getY();
                    downMs = System.currentTimeMillis();
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (event.getPointerCount() == 1) {
                        renderer.orbit((event.getX() - lastX) * 0.01f,
                                (event.getY() - lastY) * 0.01f);
                    }
                    lastX = event.getX();
                    lastY = event.getY();
                    break;
                case MotionEvent.ACTION_UP:
                    if (System.currentTimeMillis() - downMs < 260) {
                        renderer.resetCamera();
                    }
                    break;
                default:
                    break;
            }
            return true;
        });

        // Decoding happens off the GL thread; 9.6k vertices plus a 512x512 DXT1
        // take a few milliseconds but there is no reason to risk a jank frame.
        new Thread(() -> loadMesh(finalMesh, finalTex), "mesh-load").start();
    }

    private void loadMesh(String meshPath, String texPath) {
        final String summary = NativeBridge.nativeMeshSummary(meshPath);
        final Object[] bundle = NativeBridge.nativeMeshLoad(meshPath, texPath);
        if (bundle == null || bundle.length < 4) {
            Log.e(TAG, "mesh load returned nothing for " + meshPath);
            runOnUiThread(() -> info.setText("mesh load failed: " + summary));
            return;
        }
        final float[] verts = (float[]) bundle[0];
        final int[] tris = (int[]) bundle[1];
        final int[] texSize = (int[]) bundle[2];
        final byte[] pixels = (byte[]) bundle[3];
        if (verts == null || verts.length == 0) {
            Log.e(TAG, "mesh parse failed: " + summary);
            runOnUiThread(() -> info.setText("parse failed: " + summary));
            return;
        }
        // GLES2 only accepts 16-bit element indices, which is fine here: the
        // largest RA3 building mesh sits well under 65,536 vertices.
        final short[] shortTris = new short[tris.length];
        for (int i = 0; i < tris.length; ++i) shortTris[i] = (short) tris[i];

        renderer.setMesh(verts, shortTris, texSize[0], texSize[1], pixels);
        Log.i(TAG, "mesh decoded " + summary
                + " tex=" + texSize[0] + "x" + texSize[1]
                + " rgba=" + pixels.length);
        final String line = summary + "\ntex=" + texSize[0] + "x" + texSize[1]
                + " rgba=" + pixels.length;
        runOnUiThread(() -> info.setText(line));
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (renderer != null) {
            // GLSurfaceView instance is held by the content view; nothing to do
            // beyond letting the default lifecycle run.
        }
    }
}
