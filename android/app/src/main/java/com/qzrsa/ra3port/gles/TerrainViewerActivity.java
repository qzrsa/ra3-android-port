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
 * Displays a native-decoded RA3 map as an interactive GLES scene: terrain mesh
 * with the real tile atlas, extruded object boxes, map lighting, fog and water.
 * One finger orbits, two fingers pan, pinch zooms, double tap resets the camera
 * and a single tap selects the object under the finger.
 */
public class TerrainViewerActivity extends Activity {
    public static final String EXTRA_BIGPATH = "bigpath";
    public static final String EXTRA_MAPNAME = "mapname";
    public static final String EXTRA_TERRAINBIG = "terrainbig";
    private static final String TAG = "ra3port";

    private TerrainRenderer renderer;
    private ScaleGestureDetector scaleDetector;
    private TextView info;
    private String baseInfo = "";
    private String pickedInfo = "";
    private float lastX;
    private float lastY;
    private float downX;
    private float downY;
    private long downMs;
    private long lastTapMs;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String bigPath = getIntent().getStringExtra(EXTRA_BIGPATH);
        String mapName = getIntent().getStringExtra(EXTRA_MAPNAME);
        if (bigPath == null || mapName == null) {
            finish();
            return;
        }
        mapName = mapName.replace('/', '\\');
        String terrainBig = getIntent().getStringExtra(EXTRA_TERRAINBIG);
        if (terrainBig == null || terrainBig.isEmpty()) {
            terrainBig = getExternalFilesDir(null) + "/Terrain.big";
        }

        final String finalMapName = mapName;
        final String finalTerrainBig = terrainBig;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(this);
        title.setText("RA3 原生地形 / GLES 场景（单指旋转·双指平移·捏合缩放·双击复位·单击选中）");
        title.setTextSize(14f);
        title.setPadding(12, 12, 12, 6);
        info = new TextView(this);
        info.setTextSize(12f);
        info.setPadding(12, 0, 12, 8);
        GLSurfaceView view = new GLSurfaceView(this);
        view.setEGLContextClientVersion(2);
        renderer = new TerrainRenderer();
        view.setRenderer(renderer);
        view.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(title);
        root.addView(info);
        root.addView(view);
        setContentView(root);

        scaleDetector = new ScaleGestureDetector(this,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScale(ScaleGestureDetector detector) {
                        renderer.zoom(detector.getScaleFactor());
                        return true;
                    }
                });

        view.setOnTouchListener((v, event) -> {
            scaleDetector.onTouchEvent(event);
            final int action = event.getActionMasked();
            switch (action) {
                case MotionEvent.ACTION_DOWN:
                    lastX = event.getX();
                    lastY = event.getY();
                    downX = lastX;
                    downY = lastY;
                    downMs = System.currentTimeMillis();
                    if (downMs - lastTapMs < 320) renderer.resetCamera();
                    lastTapMs = downMs;
                    break;
                case MotionEvent.ACTION_POINTER_DOWN:
                    lastX = averageX(event);
                    lastY = averageY(event);
                    break;
                case MotionEvent.ACTION_UP:
                    if (event.getPointerCount() == 1
                            && System.currentTimeMillis() - downMs < 260) {
                        final float dx = event.getX() - downX;
                        final float dy = event.getY() - downY;
                        if (dx * dx + dy * dy < 14f * 14f) {
                            renderer.pickAt(event.getX(), event.getY());
                            pickedInfo = renderer.getPickedInfo();
                            applyInfo();
                        }
                    }
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (event.getPointerCount() >= 2 && !scaleDetector.isInProgress()) {
                        final float ax = averageX(event);
                        final float ay = averageY(event);
                        renderer.pan(ax - lastX, ay - lastY);
                        lastX = ax;
                        lastY = ay;
                    } else if (event.getPointerCount() == 1 && !scaleDetector.isInProgress()) {
                        final float x = event.getX();
                        final float y = event.getY();
                        renderer.orbit(x - lastX, y - lastY);
                        lastX = x;
                        lastY = y;
                    }
                    break;
                default:
                    break;
            }
            return true;
        });

        new Thread(() -> {
            try {
                String summary = NativeBridge.nativeTerrainInfo(bigPath, finalMapName, finalTerrainBig);
                Log.i(TAG, summary);
                float[] environment = NativeBridge.nativeTerrainEnvironment(bigPath, finalMapName);
                short[] heights = NativeBridge.nativeTerrainHeights(
                        bigPath, finalMapName, finalTerrainBig);
                byte[] pixels = NativeBridge.nativeTerrainPixels(
                        bigPath, finalMapName, finalTerrainBig);
                short[] tiles = NativeBridge.nativeTerrainTiles(
                        bigPath, finalMapName, finalTerrainBig);
                int[] size = NativeBridge.nativeTerrainSize(
                        bigPath, finalMapName, finalTerrainBig);
                int[] atlasSize = NativeBridge.nativeTerrainAtlasSize(
                        bigPath, finalMapName, finalTerrainBig);
                byte[] atlas = NativeBridge.nativeTerrainAtlas(
                        bigPath, finalMapName, finalTerrainBig);
                float[] tileUv = NativeBridge.nativeTerrainTileUV(
                        bigPath, finalMapName, finalTerrainBig);
                String[] objects = NativeBridge.nativeMapObjects(bigPath, finalMapName);
                NativeBridge.nativeTerrainRelease();
                if (size == null || heights == null || pixels == null || tiles == null ||
                        atlasSize == null || atlas == null || tileUv == null || objects == null) {
                    Log.e(TAG, "native terrain decode failed");
                    runOnUiThread(() -> info.setText("原生地形解码失败：" + summary));
                    return;
                }
                final StringBuilder sample = new StringBuilder("object sample:");
                int shown = 0;
                for (int i = 0; i < objects.length && shown < 12; ++i) {
                    final String head = objects[i].split("\\|", 2)[0];
                    if (head.startsWith("*") || head.toLowerCase(java.util.Locale.US).startsWith("amb")) {
                        continue;
                    }
                    sample.append(' ').append(objects[i]);
                    ++shown;
                }
                Log.i(TAG, sample.toString());
                if (environment != null) renderer.setEnvironment(environment);
                renderer.setTerrain(heights, pixels, tiles, size[0], size[1],
                        atlas, atlasSize[0], atlasSize[1], tileUv, objects);
                final String envText = environment == null
                        ? "\n环境: 无（使用默认光照）"
                        : String.format(java.util.Locale.US,
                        "\n环境: ambient %.2f/%.2f/%.2f  sun %.2f/%.2f/%.2f  水 %s  雾 %s",
                        environment[0], environment[1], environment[2],
                        environment[6], environment[7], environment[8],
                        environment[9] > 0.5f
                                ? String.format(java.util.Locale.US, "%.0f", environment[10]) : "无",
                        environment.length > 12 && environment[11] > 0.5f
                                ? String.format(java.util.Locale.US, "%.0f", environment[12]) : "无");
                final String footer = "\natlas " + atlasSize[0] + "x" + atlasSize[1]
                        + " objects=" + objects.length + "（立体盒按类型着色）";
                baseInfo = summary + envText + footer;
                runOnUiThread(this::applyInfo);
                Log.i(TAG, "GLES terrain " + size[0] + "x" + size[1]
                        + " heights=" + heights.length + " rgba=" + pixels.length
                        + " atlas=" + atlas.length + " uv=" + tileUv.length
                        + " objects=" + objects.length
                        + " env=" + (environment == null ? "none" : environment.length));
            } catch (Throwable t) {
                Log.e(TAG, "terrain viewer error", t);
                runOnUiThread(() -> info.setText("错误：" + t));
            }
        }, "ra3-terrain-decode").start();
    }

    private void applyInfo() {
        final String picked = pickedInfo;
        info.setText(baseInfo + (picked.isEmpty() ? "" : "\n选中: " + picked)
                + "\n" + renderer.getStatus());
    }

    private static float averageX(MotionEvent event) {
        float sum = 0f;
        for (int i = 0; i < event.getPointerCount(); ++i) sum += event.getX(i);
        return sum / Math.max(1, event.getPointerCount());
    }

    private static float averageY(MotionEvent event) {
        float sum = 0f;
        for (int i = 0; i < event.getPointerCount(); ++i) sum += event.getY(i);
        return sum / Math.max(1, event.getPointerCount());
    }
}
