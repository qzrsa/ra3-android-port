# V3 阶段 2：原生地形解析 + GLES 三维网格

## 本轮结论

在测试机上把 `.map` 的真实高度图变成可旋转的三维地形网格。所有几何与颜色数据都由 ARM64 原生代码从游戏原始资源解码得到，Java/GLES 只负责上传和绘制。

## 实现链路

```
MapsTutorial.big (BIG4)
  -> RefPack 外层 -> EAR\0 -> RefPack 内层 -> CkMp 25 chunks
  -> HeightMapData v6: 235x310 u16 高程 (72,850)
  -> BlendTileData v27: 72,850 个 tile 索引 + 18 张具名地形纹理
  -> art\terrain\t<name>.tga (Terrain.big) -> RefPack -> TGA -> RGBA 平均色
  -> 俯视 RGBA 预览 (235x310, CRC32 78672f7d)
  -> JNI short[] 高程 + byte[] RGBA
  -> GLES 2.0 网格 (step=2, 每格 2 三角形, 逐顶点颜色)
```

## 原生代码

- `native/include/map_file.hpp` / `native/src/map_file.cpp`：新增 `TerrainData`、`parse_terrain()`，按 OpenSAGE 的 `AssetNameCollection` / `Asset.ParseAsset` / `HeightMapData` / `BlendTileData` 字段顺序解析。
- `native/tools/native_probe.cpp`：新增 `terrain <big> <name> [terrainbig] [out.rgba]`。
- `native/android/ra3_jni.cpp`：新增 `nativeTerrainSize` / `nativeTerrainHeights` / `nativeTerrainPixels` / `nativeTerrainInfo`，并以静态缓存避免重复解压同一地图。

## 安卓端

- `TerrainViewerActivity`（入口 `.gles.TerrainViewerActivity`）：从 intent 读取 `bigpath` / `mapname` / `terrainbig`，后台线程调用 JNI，把结果与状态显示在 TextView。
- `TerrainRenderer`：GLES 2.0，`aPos` + `aColor` + `uMvp`；顶点由真实高程决定 Y，颜色来自原生 RGBA；相机缓慢旋转以验证三维结构。
- `MainActivity` 按钮 10「GLES 地形网格（高度图）」；intent extra `terraincheck=true` 可直接触发。

## 实测证据（192.168.11.111:5555，Android 14 / arm64-v8a）

logcat：

```
I ra3port : native terrain 235x310 chunks=25 textures=18 elev=5367..6435 rgba_crc32=78672f7d
I ra3port : GLES terrain 235x310 heights=72850 rgba=291400
```

PC 端 `native_probe terrain ...` 输出的 `rgba_crc32=78672f7d` 与手机完全一致。截图 `docs/terrain-render.png` 显示带高度起伏、真实地形分区的三维网格（不再是平面纹理）。

## 边界

- 地形颜色目前来自真实纹理平均色 + 高程着色，不是逐像素地形贴图 atlas；下一轮可做纹理单元到 64×64 cell 的 UV 映射。
- 尚未解析对象实例（`ObjectsList`）、建筑/单位模型与地图脚本；这些属于后续阶段。

## V4 更新（同日后续）

上述边界中的前两项已推进：地形颜色改为真实 atlas UV 采样，对象实例已解析并在 GLES 中以点标记显示。详见 `docs/ATLAS_OBJECTS.md` 与截图 `docs/terrain-atlas.png`。注意：V3 记录的 `rgba_crc32=78672f7d` 对应旧的路径硬编码查找；修正为归一化匹配后平均色预览 CRC 为 `e491c2b7`。


## V5 更新：真正的 32px 子块 UV、逐格四边形与地图光照

V3/V4 的截图里地形呈「碎片/尖刺」并非数据问题，而是渲染实现的三处缺陷，本轮全部修正：

1. **三角带顶点顺序**：原实现按「整行 A 全部顶点 → 整行 B 全部顶点」写入缓冲区，`GL_TRIANGLE_STRIP` 于是在行末与下一行首之间生成横跨地图的巨型三角形。正确顺序是每列交错 `A0,B0,A1,B1...`。
2. **逐格 UV**：三角形带共享顶点，无法让每个 blend cell 拥有独立的纹理矩形。改为每个格子输出独立四边形（2 个三角形，`GL_TRIANGLES`），每格携带自己的 UV 矩形。
3. **tile 语义**：v27 的 tile 值是 `textureIndex * 64 + subCell`（每张纹理 8×8 个 32×32 子块，共 1152），此前按 16 个 64px cell 解释，越界值全部落到 0 号纹理，形成灰/红条纹。修正后 atlas 为 1024×2048（4 张 256px 纹理一行，高度补到 2 的幂以便 mipmap）。

渲染端新增：

- 逐顶点法线（高度场中心差分），顶点着色器做 Lambert：`light = ambient + diffuse * max(dot(N, L), 0)`，参数来自地图 `GlobalLighting`。
- 触摸相机：单指旋转、双指平移、捏合缩放、双击复位。
- atlas 使用 `GL_LINEAR_MIPMAP_LINEAR` + 半像素 UV 内缩，消除缩小采样时的斜向摩尔纹与块边界渗色。

实测：`atlas=1024x2048 atlas_crc32=2c1b56c3`，PC 与手机一致；截图 `docs/terrain-lighting.png` 可辨认道路、建筑地基与草地区块。
