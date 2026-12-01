# V4：地形纹理 atlas UV 与对象实例

## 结论

把 `BlendTileData` 的 tile 索引从“平均色”升级为**真实 64×64 纹理单元采样**，并从 `ObjectsList` 解析出地图里全部对象实例（名称、世界坐标、角度）。PC 与测试机逐字节一致，GLES 已显示纹理化地形和对象标记。

## 地形 atlas

`BlendTileData v27` 的纹理记录给出 `cellStart` / `cellCount` / `cellSize`；本样本为 18 张纹理 × 16 cell，`cellSize=4`（256px 纹理每边 4 格 → 64px/格），共 288 个 cell。

atlas 布局（为避免每 4 格出现 UV 跳变，改为每个纹理独占一行）：

```
atlas 宽 = 16 * 64 = 1024
atlas 高 = textureCount * 64 = 18 * 64 = 1152
纹理 t 的第 local 个 cell（源 TGA 中 (local%4, local/4) 的 64x64 块）
  -> atlas 像素 (local*64, t*64)
tile c 的 UV 左上角 = (c%16 * 64 / 1024, floor(c/16) * 64 / 1152)
```

纹理文件查找不再硬编码 `art\terrain\t<name>.tga`，而是对 `Terrain.big` 中所有非 `_nrm` 的 `.tga` 条目做“归一化名称 + 可选 t 前缀”匹配。本样本 18 张中 16 张命中真实 TGA（`tgrass_newyork01.tga`、`grass_hawaii01.tga`、`tsand_cannes01.tga`、`tpave_santamonica05.tga` 等），`Pavement_Heidel09` / `Pavement_Gibraltar5` 在所有 BIG 中均无对应条目，按调色板颜色填充。

## ObjectsList 记录格式（v3）

按 OpenSAGE `ObjectsList` → `ParseAssets` → `MapObject.Parse`：

```
repeat until payload EOF:
    u32 assetIndex      // "Object" 的资产名索引，本样本恒为 126
    u16 version         // 3
    u32 dataSize
    payload:
        float x, y, z   // 世界坐标
        float angle     // 弧度
        u32 roadType
        u16 nameLength + ASCII name
        AssetPropertyCollection（本实现按 dataSize 整块跳过）
```

`tutorial_controls_smith.map`：2,156 条记录，assetIndex 全为 126，版本全为 3，精确读到 chunk 末尾（剩余 0 字节）。坐标范围 x=[-129, 2005]、y=[-328, 2689]，按 10 世界单位/格映射到 235×310 高度图。

## 原生接口

- `parse_objects(packed)` → `std::vector<MapObject>`。
- `TerrainData` 新增 `atlas` / `atlas_width` / `atlas_height` / `tile_u` / `tile_v` / `cell_starts` / `cell_counts`。
- JNI 新增 `nativeTerrainTiles`、`nativeTerrainAtlasSize`、`nativeTerrainAtlas`、`nativeTerrainTileUV`、`nativeMapObjects`、`nativeTerrainRelease`（解码完成后释放原生缓存，降低内存峰值）。
- `native_probe objects <big> <entry>` 输出对象数量与名称 CRC32。

## 实测证据（PC 与 192.168.11.111:5555）

```
PC:   objects count=2156 name_crc32=dad164e9
      atlas 1024x1152 cells=288 atlas_crc32=f66af2e8
      terrain ... rgba_crc32=e491c2b7

Phone: I ra3port : native terrain 235x310 chunks=25 textures=18 elev=5367..6435
                   rgba_crc32=e491c2b7 atlas=1024x1152 atlas_crc32=f66af2e8
       I ra3port : GLES terrain ... atlas=4718592 uv=576 objects=2156
```

截图：`docs/terrain-atlas.png`。渲染中红点为单位/建筑，绿点为环境对象；地形颜色来自真实 atlas 纹理而非平均色。

## 设备内存问题与处理

首次启用全分辨率网格（step=1）时，设备 LMKD 在数秒后杀掉进程（libkd 记录 `currentProcess Killed com.qzrsa.ra3port_0`）。最终版本采用 step=2 网格、直接写入 direct `FloatBuffer`（不再构造 5 MB 中间 `float[]`）、JNI 取数后调用 `nativeTerrainRelease()`，进程在 15 秒观测期内保持稳定。仍属内存敏感路径，低端设备可进一步降低 atlas 尺寸。
