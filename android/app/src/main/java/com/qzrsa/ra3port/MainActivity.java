package com.qzrsa.ra3port;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.zip.CRC32;

public class MainActivity extends Activity {
    private static final int REQ_PICK = 42;
    private TextView logView;
    private BigArchive archive;
    private String currentPath;
    private final String[] runtimePackages = {
            "com.winlator", "com.winlator.cmod", "com.termux", "com.mobox.runner"
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = 24;
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);

        TextView title = new TextView(this);
        title.setText("红警3 · 安卓兼容层启动器 v0.1");
        title.setTextSize(20);
        root.addView(title);
        logView = new TextView(this);
        logView.setTextSize(14);
        logView.setTextIsSelectable(true);
        root.addView(logView);

        addButton(root, "1. 检测运行组件", v -> detectRuntime());
        addButton(root, "2. 选择 .big 资源包", v -> pickArchive());
        addButton(root, "3. 提取条目到应用目录", v -> extractFirst());
        addButton(root, "4. 生成 Box64/Wine 启动脚本", v -> writeLaunchScript());
        addButton(root, "5. 打开兼容层", v -> openRuntime());
        addButton(root, "6. 原生层自检（Java↔C++ CRC）", v -> runNativeCheck());
        addButton(root, "7. 原生纹理解码（RefPack→TGA→RGBA）", v -> runTextureCheck());
        addButton(root, "8. OpenGL ES 渲染首个纹理", v -> openTextureViewer());
        addButton(root, "9. 原生地图解析（双层RefPack）", v -> runMapCheck());
        addButton(root, "10. GLES 地形网格（高度图）", v -> openTerrainViewer());

        log(String.format(Locale.US, "设备: %s / Android %d / ABI %s",
                Build.MODEL, Build.VERSION.SDK_INT,
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP
                        ? Build.SUPPORTED_ABIS[0] : Build.CPU_ABI));
        log("外部目录: " + getExternalFilesDir(null));
        detectRuntime();

        String path = getIntent().getStringExtra("bigpath");
        if (path != null && !path.isEmpty()) loadArchive(new File(path));
        Uri data = getIntent().getData();
        if (path == null && data != null) copyUriAndLoad(data);
        if (getIntent().getBooleanExtra("nativecheck", false) && archive != null) {
            runNativeCheck();
            runTextureCheck();
        }
        if (getIntent().getBooleanExtra("mapcheck", false) && archive != null) {
            runMapCheck();
        }
        if (getIntent().getBooleanExtra("terraincheck", false) && archive != null) {
            openTerrainViewer();
        }
    }

    private void addButton(LinearLayout root, String text, android.view.View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setOnClickListener(l);
        root.addView(b);
    }

    private void log(String message) {
        if (logView != null) logView.append(message + "\n");
    }

    private void detectRuntime() {
        PackageManager pm = getPackageManager();
        StringBuilder found = new StringBuilder();
        for (String pkg : runtimePackages) {
            try {
                pm.getPackageInfo(pkg, 0);
                found.append(pkg).append(' ');
            } catch (PackageManager.NameNotFoundException ignored) {
                // not installed
            }
        }
        log("兼容层: " + (found.length() == 0 ? "未安装（需 Winlator/Mobox/Termux+Box64）" : found));
    }

    private void pickArchive() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_TITLE, "选择 .big 归档");
        startActivityForResult(intent, REQ_PICK);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK && resultCode == RESULT_OK && data != null && data.getData() != null) {
            copyUriAndLoad(data.getData());
        }
    }

    private void copyUriAndLoad(Uri uri) {
        try {
            getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException ignored) {
            // some providers do not support persistable grants
        }
        File target = new File(getCacheDir(), "picked.big");
        try (InputStream in = getContentResolver().openInputStream(uri);
             OutputStream out = new FileOutputStream(target)) {
            if (in == null) throw new IllegalStateException("cannot open URI");
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } catch (Exception exc) {
            log("复制失败: " + exc.getMessage());
            return;
        }
        loadArchive(target);
    }

    private void loadArchive(File file) {
        try {
            if (archive != null) archive.close();
            archive = new BigArchive(file);
            currentPath = file.getAbsolutePath();
            log(String.format(Locale.US, "归档 %s: %s, %d 条目, %d 字节索引",
                    file.getName(), archive.magic, archive.entries.size(), archive.indexSize));
            int limit = Math.min(30, archive.entries.size());
            for (int i = 0; i < limit; i++) {
                BigArchive.Entry e = archive.entries.get(i);
                log(String.format(Locale.US, "  %d. %s (%d B @%d)",
                        i + 1, e.name, e.size, e.offset));
            }
            if (archive.entries.size() > limit) log("  ... 其余 " + (archive.entries.size() - limit) + " 条省略");
            Toast.makeText(this, "解析成功: " + archive.entries.size() + " 条目", Toast.LENGTH_SHORT).show();
        } catch (Exception exc) {
            archive = null;
            log("解析失败: " + exc.getMessage());
        }
    }

    private void extractFirst() {
        final BigArchive selected = archive;
        if (selected == null) {
            log("请先选择 .big 归档");
            return;
        }
        Executors.newSingleThreadExecutor().execute(() -> {
            try {
                File dir = new File(getExternalFilesDir(null), "extracted");
                File out = selected.extract(selected.entries.get(0), dir);
                runOnUiThread(() -> log("已提取: " + out.getAbsolutePath()));
            } catch (Exception exc) {
                runOnUiThread(() -> log("提取失败: " + exc.getMessage()));
            }
        });
    }

    private void writeLaunchScript() {
        File script = new File(getExternalFilesDir(null), "ra3_launch.sh");
        String body = "#!/system/bin/sh\n"
                + "# RA3 Android compatibility launcher (needs user-supplied Box64 + Wine + game data)\n"
                + "GAME_DIR=\"$HOME/ra3\"\n"
                + "WINEPREFIX=\"$HOME/.wine-ra3\"\n"
                + "export WINEPREFIX BOX64_DYNAREC=1 BOX64_LOG=0\n"
                + "if ! command -v box64 >/dev/null 2>&1; then\n"
                + "  echo 'Box64 missing: install Termux + box64 + wine first'\n"
                + "  exit 1\n"
                + "fi\n"
                + "if [ ! -f \"$GAME_DIR/RA3.exe\" ]; then\n"
                + "  echo \"Copy the Windows game tree to $GAME_DIR\"\n"
                + "  exit 1\n"
                + "fi\n"
                + "cd \"$GAME_DIR\" || exit 1\n"
                + "exec box64 wine RA3.exe -windowed\n";
        try (FileOutputStream out = new FileOutputStream(script)) {
            out.write(body.getBytes("UTF-8"));
            log("启动脚本: " + script.getAbsolutePath());
        } catch (Exception exc) {
            log("写入失败: " + exc.getMessage());
        }
    }

    private void runNativeCheck() {
        if (archive == null || currentPath == null) {
            log("请先加载归档");
            return;
        }
        try {
            BigArchive.Entry entry = archive.entries.get(0);
            CRC32 crc = new CRC32();
            crc.update(archive.read(entry));
            String expected = String.format(Locale.US, "%08x", crc.getValue());
            String info = NativeBridge.nativeInfo(currentPath);
            String result = NativeBridge.nativeSelftest(currentPath, entry.name, expected);
            log("原生信息: " + info);
            log("原生自检: " + result);
            Log.i("ra3port", "native info: " + info);
            Log.i("ra3port", "native selftest: " + result);
        } catch (Throwable t) {
            log("原生自检失败: " + t);
            Log.w("ra3port", "native check failed", t);
        }
    }

    private void runTextureCheck() {
        final BigArchive selected = archive;
        if (selected == null || currentPath == null) {
            log("请先加载归档");
            return;
        }
        String requested = getIntent().getStringExtra("texname");
        String expected = getIntent().getStringExtra("texcrc");
        String name = requested;
        if (name == null || name.isEmpty()) {
            for (BigArchive.Entry e : selected.entries) {
                if (e.name.toLowerCase(Locale.US).endsWith(".tga")) {
                    name = e.name;
                    break;
                }
            }
        }
        final String finalName = name;
        final String finalExpected = expected == null ? "" : expected;
        if (finalName == null || finalName.isEmpty()) {
            log("当前归档中没有 .tga 条目");
            return;
        }
        final String path = currentPath;
        Executors.newSingleThreadExecutor().execute(() -> {
            try {
                String result = NativeBridge.nativeTexture(path, finalName, finalExpected);
                runOnUiThread(() -> {
                    log("纹理解码 " + finalName + ": " + result);
                    Log.i("ra3port", "native texture: " + result);
                });
            } catch (Throwable t) {
                runOnUiThread(() -> log("纹理解码失败: " + t));
                Log.w("ra3port", "native texture check failed", t);
            }
        });
    }

    private void runMapCheck() {
        final BigArchive selected = archive;
        if (selected == null || currentPath == null) {
            log("请先加载归档");
            return;
        }
        String name = getIntent().getStringExtra("mapname");
        if (name == null || name.isEmpty()) {
            for (BigArchive.Entry e : selected.entries) {
                if (e.name.toLowerCase(Locale.US).endsWith(".map")) {
                    name = e.name;
                    break;
                }
            }
        }
        if (name == null || name.isEmpty()) {
            log("当前归档中没有 .map 条目");
            return;
        }
        // Intent args may use forward slashes; BIG entries use backslashes.
        name = name.replace('/', '\\');
        final String mapName = name;
        final String path = currentPath;
        Executors.newSingleThreadExecutor().execute(() -> {
            try {
                String result = NativeBridge.nativeMapInfo(path, mapName);
                runOnUiThread(() -> {
                    log("地图解析 " + mapName + ": " + result);
                    Log.i("ra3port", "native map: " + result);
                });
            } catch (Throwable t) {
                runOnUiThread(() -> log("地图解析失败: " + t));
                Log.w("ra3port", "native map check failed", t);
            }
        });
    }

    private void openTextureViewer() {
        if (archive == null || currentPath == null) {
            log("请先加载归档");
            return;
        }
        String name = null;
        for (BigArchive.Entry e : archive.entries) {
            if (e.name.toLowerCase(Locale.US).endsWith(".tga")) {
                name = e.name;
                break;
            }
        }
        if (name == null) {
            log("当前归档中没有 .tga 条目");
            return;
        }
        Intent intent = new Intent(this, com.qzrsa.ra3port.gles.TextureViewerActivity.class);
        intent.putExtra(com.qzrsa.ra3port.gles.TextureViewerActivity.EXTRA_BIGPATH, currentPath);
        intent.putExtra(com.qzrsa.ra3port.gles.TextureViewerActivity.EXTRA_TEXNAME, name);
        startActivity(intent);
    }

    private void openTerrainViewer() {
        final BigArchive selected = archive;
        if (selected == null) {
            log("请先选择 .big 资源包");
            return;
        }
        String mapName = null;
        for (BigArchive.Entry e : selected.entries) {
            if (e.name.toLowerCase(Locale.US).endsWith(".map")) {
                mapName = e.name;
                break;
            }
        }
        if (mapName == null) {
            log("当前归档中没有 .map 条目");
            return;
        }
        final String name = mapName;
        log("地形网格: " + name);
        android.content.Intent intent = new android.content.Intent(
                this, com.qzrsa.ra3port.gles.TerrainViewerActivity.class);
        intent.putExtra(com.qzrsa.ra3port.gles.TerrainViewerActivity.EXTRA_BIGPATH,
                currentPath);
        intent.putExtra(com.qzrsa.ra3port.gles.TerrainViewerActivity.EXTRA_MAPNAME, name);
        intent.putExtra(com.qzrsa.ra3port.gles.TerrainViewerActivity.EXTRA_TERRAINBIG,
                new java.io.File(getExternalFilesDir(null), "Terrain.big").getAbsolutePath());
        startActivity(intent);
    }

    private void openRuntime() {
        for (String pkg : new String[]{"com.winlator.cmod", "com.winlator", "com.mobox.runner"}) {
            Intent launch = getPackageManager().getLaunchIntentForPackage(pkg);
            if (launch != null) {
                startActivity(launch);
                return;
            }
        }
        Intent termux = getPackageManager().getLaunchIntentForPackage("com.termux");
        if (termux != null) {
            startActivity(termux);
            return;
        }
        Toast.makeText(this, "未检测到兼容层，请先安装 Winlator/Mobox 或 Termux+Box64",
                Toast.LENGTH_LONG).show();
    }
}
