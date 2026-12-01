# V2：原生纹理 + OpenGL ES 渲染

## 实现

- `android/app/src/main/java/com/qzrsa/ra3port/gles/TextureRenderer.java`：GLES 2.0 渲染器。顶点着色器绘制全屏 quad，片元着色器采样一张 `GL_RGBA` 纹理；`setTexture(byte[] rgba, w, h)` 用 `glTexImage2D` 上传原生层解码的 RGBA8888 像素。
- `android/app/src/main/java/com/qzrsa/ra3port/gles/TextureViewerActivity.java`：接收 `bigpath` + `texname`，后台线程调 JNI 把条目解码成 RGBA，再交给渲染器显示。路径分隔符统一把 `/` 转为 `\`（规避 adb/intent 的反斜杠转义）。
- JNI 新增 `nativeTextureSize(path,name)` → `int[2]` 与 `nativeTexturePixels(path,name)` → `byte[]`（RGBA8888）；`native/android/ra3_jni.cpp`。
- `MainActivity` 新增按钮 8「OpenGL ES 渲染首个纹理」，自动取当前归档第一个 `.tga`。

渲染链路：`.big` 条目 → RefPack 解压 → TGA 解码（BGRA→RGBA、行序翻转）→ JNI `byte[]` → `glTexImage2D` → GLES 绘制。

## 纹理覆盖率

`tools/scan_textures.py` 扫描全部 35 个归档：

| 指标 | 结果 |
| --- | --- |
| `.tga` 条目总数 | 1008 |
| 可解码 | 1008 |
| 覆盖率 | 100% |
| 明细 | `analysis/tga_coverage.json` |

13 个条目是未压缩标准 TGA（如 `art\terrain\lutdepthtint.tga`，100×1 24 位），其余为 `10 FB` RefPack 压缩。C++ 的 `probe_texture` 与扫描脚本均同时支持两种形态。

## 设备实测（192.168.11.111:5555）

```bash
adb -s 192.168.11.111:5555 push Terrain.big /sdcard/Android/data/com.qzrsa.ra3port/files/Terrain.big
adb -s 192.168.11.111:5555 shell am start -n com.qzrsa.ra3port/.gles.TextureViewerActivity \
  --es bigpath /sdcard/Android/data/com.qzrsa.ra3port/files/Terrain.big \
  --es texname 'art/terrain/bb_dirt01.tga'
```

- logcat：`I ra3port: GLES texture ready 256x256 bytes=262144`
- 界面顶部：`256 → OpenGL ES 渲染 (262144 RGBA 字节)`
- 画面：真实渲染出泥土/砂石地形纹理，见 `docs/gles-render.png`。

这是原生 ARM 代码解码 + 设备 GPU 渲染的真实结果，不是预置图片。
