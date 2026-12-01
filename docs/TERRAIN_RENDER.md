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

## V6 更新：立体对象、阵营配色、拾取与雾/水

V5 的对象仍是 `GL_POINTS` 点标记，看不出任何基地形态。本轮把 `ObjectsList`
的实例真正变成几何体，并顺手解决了「满屏彩色碎屑」这一观感问题。

### 1. 对象不是都能画

`types` 命令（`native_probe types <mapbig> <entry>`）列出的词表说明，tutorial
地图 1,963 个对象里只有一部分有可见实体：

| 类别 | 例子 | 数量级 | 处理 |
| --- | --- | --- | --- |
| 逻辑实体 | `*Waypoints/Waypoint` | 72 | 丢弃 |
| 环境音源 | `Amb_Birds1`、`AmbStream_GenericAir_Quad` | 38 | 丢弃 |
| 地面贴花 | `TokyoHarborSidewalk01`（242）、`HavanaSidewalk03`、`GenevaRoadMarkings01`、`HV_STREETSEGMENT*`、`Scorch` | ~709 | 丢弃（地形 blend tile 已烘焙） |
| 景物道具 | `CC_Tree01`、`YU_LARGEROCKS02`、`TH_CARGOCONTAINER04` | ~900 | 绘制，小尺寸、自然色 |
| 建筑/单位 | `AlliedConstructionYard`、`SovietWarFactory`、`JapanBarracks`、`AlliedWallSegmentPiece`（77） | ~240 | 绘制，阵营色 |

过滤后 **1,127 / 1,963** 个对象参与绘制。V5 那种"彩色碎屑"正是因为把音源和
路面贴花也当成了实体。

### 2. 逐对象立体盒

- 每个对象 8 个顶点 + 36 个索引（6 面 × 2 三角形），索引缓冲全区共享，
  顶点区 1,127 × 8 × 48 B ≈ 433 KB。
- 占地/高度由类型名关键字表给出（`conyard` 5.5×5.5×4.6 格、`wall` 1×1×1.6 格、
  `infantry` 0.7×0.7×0.9 格、未知景物 1.4×1.4×1.2 格 …），再乘
  `VERTICAL_GAIN = 2.5`，因为地形高程本身被放大了（`HEIGHT_SCALE = 0.30`），
  建筑若按真实比例会显得贴地。
- 朝向取 `ObjectsList` 的 `angle`；`|angle| > 6.3` 时按角度制处理。
- 顶点法线用"盒心指向角点"构造，六个面因此有明显不同的明暗，不用 24 顶点
  拆分也能看出体积。
- 配色：`Allied*` 蓝灰、`Soviet*` 砖红、`Japan*` 米白、`Tutorial*` 土黄，
  景物按类型哈希在苔绿/枯草/石灰间取一档，再叠 0.86–1.14 的逐类型明度。
  同一类型全图同色，不同阵营一眼可分。

### 3. 点击拾取

`pickAt(x, y)` 把每个对象中心经当前 MVP 投影到屏幕坐标，取 48px（或屏高 6%）
内最近的一个；命中后 `buildSelection()` 生成一个至少 2.5 格、抬高 0.01 的
亮黄色框，UI 显示 `选中: <类型> @ <x>, <y>`。

> 这里的坐标空间必须与顶点一致：顶点是 `mapX(gx)` 归一化到 −1..1 的场景坐标，
> 所以拾取表存的也是场景坐标，另存一份原始地图坐标只用于显示。

### 4. 雾与水面

着色器新增 `vFogDepth = length(aPos - uCamPos)`，片元做线性雾
`mix(color, fogColor, clamp((d-near)/(far-near)) * uFogOn)`；相机位置由视图矩阵
的仿射逆求出。水面用 `GlobalWaterSettings` 的高度画一个半透明平面，
仅当水高落在高程区间内才生成（tutorial 水高 200，高程 3328..5376，因此不画）。

### 实测

```
native terrain 360x360 chunks=25 textures=23 elev=3328..5376
               rgba_crc32=00d7b875 atlas=1024x2048 atlas_crc32=57ebff51
object sample: TokyoHarborRoad02|800.842|2305.81|0|0 HavanaSidewalk03|916.852|2121.82|0|0 ...
mesh 360x360 quads 32041 atlas 1024x2048 tex 1 objects 1127/1963 water on@200 fog off
选中: MR_TREE01 @ 1106, 2659
```

截图 `docs/terrain-objects.png`。
