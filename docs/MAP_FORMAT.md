# RA3 地图文件格式

## 外层：双层 RefPack

`.map` 条目在 BIG 中是**双层 RefPack 压缩**：

1. 条目整体是 `10 FB` RefPack 流，解压后得到 `EAR\0` 外层容器。
2. 外层容器 = `EAR\0`（4 字节）+ u32 LE（内层解压长度）+ 第二个 `10 FB` 流（偏移 8）。
3. 第二次解压得到真实的 `CkMp` 地图数据。

`tutorial_controls_smith.map`：BIG 条目 120,779 → 外层 131,111 → 内层 1,369,786。

## 内层 CkMp 布局（按 OpenSAGE 格式对齐）

```
"CkMp" (4 bytes)
u32 numAssetStrings
repeat numAssetStrings times, i = N..1:
    u8 nameLength + ASCII name + u32 assetIndex (must equal i)
repeat until EOF:                       // 25 chunks in tutorial sample
    u32 assetIndex -> name from table
    u16 version
    u32 dataSize
    u8 payload[dataSize]
```

**修正**：早前把资产名表数量（164）误判为 chunk 数，把 `AssetList` 的负载长度（988）与字段误判为地图尺寸。真实 chunk 数为 25，精确读到文件尾（剩余 0 字节）。

`tutorial_controls_smith.map` 的 25 个 chunk（版本 / 负载长度）：

| chunk | v | size | chunk | v | size |
| --- | --- | --- | --- | --- | --- |
| AssetList | 1 | 988 | ObjectsList | 3 | 356,059 |
| HeightMapData | 6 | 145,736 | TriggerAreas | 1 | 210 |
| BlendTileData | 27 | 808,301 | GlobalWaterSettings | 1 | 8 |
| WorldInfo | 1 | 105 | FogSettings | 1 | 24 |
| MPPositionList | 0 | 126 | MissionHotSpots | 1 | 4 |
| SidesList | 6 | 2,347 | MissionObjectives | 3 | 409 |
| LibraryMapLists | 1 | 640 | StandingWaterAreas | 2 | 4 |
| Teams | 1 | 1,164 | RiverAreas | 3 | 4 |
| PlayerScriptsList | 1 | 48,682 | StandingWaveAreas | 4 | 4 |
| BuildLists | 1 | 327 | GlobalLighting | 11 | 452 |
| PostEffectsChunk | 2 | 20 | EnvironmentData | 5 | 43 |
| NamedCameras | 2 | 106 | CameraAnimationList | 3 | 4 |
| WaypointsList | 1 | 108 |  |  |  |

## HeightMapData（v6）

```
u32 width, height, borderWidth, borderCount
borderCount * (u32 corner1X, corner1Y, X, Y)   // v>=6
u32 area                                        // width * height
u16 elevations[area]                            // v>=5, row-major y then x
```

`tutorial_controls_smith`：235 × 310，borderWidth=30，borderCount=1，area=72,850，高程 5,367–6,435；高程 CRC32（u16 LE 序列）`44e0910e`。RA3 垂直比例 0.0390625（OpenSAGE: `VerticalScale`）。

## BlendTileData（v27）

```
u32 numTiles (= area)
u16 tiles[area]                       // 纹理单元索引
u16 blends[area], threeWayBlends[area], cliffTextures[area]
[bit arrays: Impassability, ImpassabilityToPlayers, PassageWidths,
 ExtraPassability, Visibility, Buildability, ImpassabilityToAirUnits,
 TiberiumGrowability]                 // 每行按字节对齐，(width+7)/8 * height
u8 dynamicShrubberyDensity[area]      // v>=25
u32 textureCellCount, blendsCount+1, cliffMappingsCount+1, textureCount
repeat textureCount:
    u32 cellStart, cellCount, cellSize, magic(=0)
    u16 nameLength + ASCII name       // 例: Grass_NewYork01
u32 magic1, magic2(=0), blendDescriptions..., cliffMappings...
```

`tutorial_controls_smith`：numTiles=72,850，textureCellCount=288，18 张地形纹理（如 `Pavement_Heidel09`、`Grass_NewYork01`、`Sand_Cannes01`）。纹理文件在 BIG 中通常带 `t` 前缀，例如 `art\terrain\tgrass_newyork01.tga`；缺失的条目回退到按名称分类的调色板。

## ObjectsList（v3，子 asset 流）

`ObjectsList` chunk 负载不是“对象数组”那么简单：它按 `ParseAssets` 反复读取 `[u32 assetIndex][u16 version][u32 dataSize][payload]`，本样本 2,156 条记录的 assetIndex 恒为 126（`Object`）、version 恒为 3。每条 payload 为：

```
float x, y, z        // 世界坐标，约 10 单位/格
float angle          // 弧度
u32 roadType
u16 nameLength + ASCII name
AssetPropertyCollection（本实现按 dataSize 跳过）
```

名称 CRC32（`dad164e9`）与坐标范围 `x=[-129.17, 2004.60]`、`y=[-328.50, 2689.30]` 已在 PC/手机交叉验证。GLES 以红点标出单位/建筑、绿点标出 `Amb_` 环境对象。

## 地形纹理 atlas（V4）

18 张纹理各 16 个 64×64 cell，排列为每纹理一行：`1024×1152` RGBA；cell `c` 的 UV 左上角为 `((c%16)*64/1024, floor(c/16)*64/1152)`。纹理 TGA 名称用归一化匹配（含可选 `t` 前缀）从 `Terrain.big` 查找，缺失的两张用调色板填充。本样本 atlas CRC32 `f66af2e8`，PC/手机一致。

## 工具与验证

- `native/native_probe.exe map <big> <entry-name>`：打印容器与 chunk 信息。
- `native/native_probe.exe objects <big> <entry-name>`：打印对象数量、名称 CRC32 与前 8 条记录。
- `native/native_probe.exe terrain <map-big> <map-entry> [terrain-big] [out.rgba]`：解析高度图/混合贴图与 atlas，导出 RGBA 预览。
- JNI：`nativeMapInfo` / `nativeMapObjects` / `nativeTerrainInfo` / `nativeTerrainSize` / `nativeTerrainHeights` / `nativeTerrainTiles` / `nativeTerrainPixels` / `nativeTerrainAtlas*` / `nativeTerrainTileUV` / `nativeTerrainRelease`。
- App：按钮 9 显示容器信息；按钮 10 打开 GLES 地形纹理网格与对象标记。
- PC 与测试机 `192.168.11.111:5555` 均得到：`235x310 chunks=25 textures=18 elev=5367..6435 atlas=1024x1152 atlas_crc32=f66af2e8 objects=2156`；V3 的平均色预览 CRC 因纹理查找修正由 `78672f7d` 变为 `e491c2b7`。
