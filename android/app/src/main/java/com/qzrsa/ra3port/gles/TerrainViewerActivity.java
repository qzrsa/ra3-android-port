package com.qzrsa.ra3port.gles;

import android.app.Activity;
import android.opengl.GLSurfaceView;
import android.os.Bundle;
import android.util.Log;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.qzrsa.ra3port.NativeBridge;

/** Displays a native-decoded RA3 map height field as a rotating GLES mesh. */
public class TerrainViewerActivity extends Activity {
    public static final String EXTRA_BIGPATH = "bigpath";
    public static final String EXTRA_MAPNAME = "mapname";
    public static final String EXTRA_TERRAINBIG = "terrainbig";
    private static final String TAG = "ra3port";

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
        title.setText("RA3 原生地形 / GLES 网格");
        title.setTextSize(16f);
        title.setPadding(12, 12, 12, 8);
        TextView info = new TextView(this);
        info.setTextSize(13f);
        info.setPadding(12, 0, 12, 12);
        GLSurfaceView view = new GLSurfaceView(this);
        view.setEGLContextClientVersion(2);
        TerrainRenderer renderer = new TerrainRenderer();
        view.setRenderer(renderer);
        view.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(title);
        root.addView(info);
        root.addView(view);
        setContentView(root);

        new Thread(() -> {
            try {
                String summary = NativeBridge.nativeTerrainInfo(bigPath, finalMapName, finalTerrainBig);
                Log.i(TAG, summary);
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
                renderer.setTerrain(heights, pixels, tiles, size[0], size[1],
                        atlas, atlasSize[0], atlasSize[1], tileUv, objects);
                final String footer = "\natlas " + atlasSize[0] + "x" + atlasSize[1]
                        + " objects=" + objects.length + "（红=单位/建筑，绿=环境）";
                runOnUiThread(() -> info.setText(summary + footer + "\n" + renderer.getStatus()));
                Log.i(TAG, "GLES terrain " + size[0] + "x" + size[1]
                        + " heights=" + heights.length + " rgba=" + pixels.length
                        + " atlas=" + atlas.length + " uv=" + tileUv.length
                        + " objects=" + objects.length);
            } catch (Throwable t) {
                Log.e(TAG, "terrain viewer error", t);
                runOnUiThread(() -> info.setText("错误：" + t));
            }
        }, "ra3-terrain-decode").start();
    }
}
