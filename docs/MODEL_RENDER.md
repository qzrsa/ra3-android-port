# 原生模型渲染（V8）

V7 把「名称 → 记录 → 隐式偏移 → 载荷」的链路打通了，但画面里还是启发式盒体。
V8 换成了**真实几何 + 真实贴图**：`static.bin` 里的 `W3DMesh` 记录被解析成
顶点/索引缓冲，配套的 DDS 漫反射贴图用自写的 DXT1/DXT5 解码器展开，一次性
送进 GLES2。

格式细节见 `docs/W3D_MESH_FORMAT.md`。

## 1. 新增的原生模块

| 文件 | 职责 |
| --- | --- |
| `native/include/w3dmesh.hpp`、`native/src/w3dmesh.cpp` | `parse_w3d_mesh()`：容器头 → 索引 → 材质 → 顶点区段头 → 顶点声明 → 顶点，全程带越界校验 |
| `native/include/dds.hpp`、`native/src/dds.cpp` | `decode_dds()`：扫描 `DDS ` 魔数（载荷带 12 字节容器前缀）、解析 124 字节头、DXT1/DXT3/DXT5 与未压缩格式统一展开成 RGBA8 |
| `native/android/ra3_jni.cpp` | `nativeMeshLoad(meshPath, ddsPath)` → `Object[]{float[] 顶点, int[] 索引, int[] 贴图尺寸, byte[] RGBA}`；`nativeMeshSummary(path)` → 一行文本摘要 |
| `android/.../gles/ModelRenderer.java` | GLES2 渲染：交错顶点 `px py pz nx ny nz u v`、单次 Lambert + 纹理采样、自动取景、轨道相机 |
| `android/.../gles/ModelViewerActivity.java` | 载入与交互（单指旋转、捏合缩放、双击复位） |

顶点声明是自描述的，所以解析器**不写死步长**：把
`p0:00:3f32 n0:18:3f32 t0:4C:2f32 …` 拆成「名字 → (偏移, 分量数, 类型)」，
再按 `p0 / n0 / t0` 取值。实测三个模型步长各不相同（100 / 92 / 60），
这套逻辑全部适用。

## 2. 两个设备实测

### 盟军机场 `W3DMesh:ABAIRFIELD_BLD_SKN.NEWSKIN`

```
tri=5817 vert=9624 stride=100 shader=BuildingsSoviet.fx
decl=[p0:00:3f32 p1:0C:3f32 n0:18:3f32 n1:24:3f32 c0:30:4u8n g0:34:3f32
      b0:40:3f32 t0:4C:2f32 t1:54:2f32 i0:5C:4u8 w0:60:4u8n]
bbox=(-48.096,-69.852,-25.614)..(48.096,72.067,41.550)
tex=512x512 DXT1 rgba=1048576
```

画面里能直接认出来：跑道平台、塔台、黄色警示条、地面上的 "3" 号跑道标记，
贴图是 `Texture:ABAirfield`（金属板 + 鹰徽）。截图 `docs/model-airfield.png`。

### 盟军 IFV `W3DMesh:AUIFV_SKN.NEWSKIN`

```
tri=1864 vert=2216 stride=92 shader=ObjectsAllied.fx
tex=256x256 DXT5 rgba=262144
```

步长 92、而且没有 `t1` 流，走的还是同一套声明驱动逻辑。截图
`docs/model-ifv.png`。

### 静态部件 `W3DMesh:AUIFV_SKN.UPGRADE_DEFAULT_MISSILE`

`mesh_count` 字段为 0（静态部件），头部包围盒 `(-8.274,-4.126,-7.667)..(8.238,-0.430,5.323)`
与顶点实测包围盒**逐位相同**——这是「头部 6 个 float 就是几何包围盒」的直接证据。
V8 之前解析器把 `mesh_count == 0` 当错误，导致这类 840 面的部件全部失败，
现在放宽为只拒绝 `> 64`。

## 3. 渲染取舍

- **双面光照**：`float ndl = abs(dot(n, L))`。RA3 的建筑是开放壳体（很多面
  只朝外建一次），关掉背面剔除后若仍用 `max(dot, 0)`，内壁会全黑。
  取绝对值让壳体从任何角度看都读得出体积。
- **法线不发散**：模型已是模型空间，模型矩阵为单位阵，法线直接参与点乘，
  省掉一次 `mat3` 逆转置。
- **UV 垂直翻转**：DDS 行序是自上而下，GL 纹理原点在左下，着色器里
  用 `vec2(u, 1 - v)` 一次性解决，上传时不再翻字节。
- **16 位索引**：GLES2 的 `glDrawElements` 只接受 u8/u16，Java 侧把 `int[]`
  截成 `short[]`；RA3 单个部件的顶点数远低于 65,536（最大的建筑 9,624）。
- **贴图 mipmap**：RA3 贴图是 2 的幂（512×512 / 256×256），可以直接
  `glGenerateMipmap` + `GL_LINEAR_MIPMAP_LINEAR`。

## 4. 已知缺口

1. **模型名 → 贴图名的映射还没打通**。材质里只给了通道名
   （`DiffuseTexture` / `NormalMap` / `SpecMap`），真正的文件名在 `.w3x` 元数据里。
   预览时按前缀手工配对。
2. **蒙皮绑定矩阵不在记录内**。文件长度已被各段精确占满，装不下 24 根骨骼的
   矩阵；这些权重又都是单骨骼刚性绑定，所以静态预览直接用 `p0` 就对，
   但要做动画还得找绑定矩阵（可能在 `static.relo` 或父级元数据里）。
3. **子部件是分开的记录**。载具的车体、炮塔、升级件分别是独立的
   `W3DMesh:<车>.<部件>`，要拼成一辆完整的车需要 `.w3x` 里的挂点信息。
   现阶段一次只显示一个部件。

## 5. 接进地形场景（V9）

`ModelViewerActivity` 只看单个模型；V9 起同一批网格也能站在地形场景里。

**数据通路**

```
modelpack 探针  →  tutorial.pak (RA3MPK01)
   类型名 + 每种模型的 mesh/tex 载荷
NativeBridge.nativeModelPackInfo(pack)     →  String[] 类型名
NativeBridge.nativeModelPackMesh(pack, i)  →  Object[]{float[], short[], int[], byte[]}
TerrainViewerActivity.loadModelPack()      →  renderer.setModelPack(...)
TerrainRenderer.buildObjects()             →  命中类型则记实例、跳过盒体
ModelPass.draw()                           →  每实例 T·Rz(yaw)·S(scale)
```

**世界比例**：`modelScale = (2 / max(w, ht)) / WORLD_SCALE`，即
1 个网格单位 = 0.1 个地格。盟军机场 96×141 单位 ≈ 9.6×14.1 格，实测与地形贴合。

**坐标**：W3DMesh 是 Z 轴向上，地形场景 Y 轴向上、地图 Y 沿 −Z，所以在 JNI 里一次
性做 `(x, y, z) → (x, z, −y)`，法线同变换，Java 侧不再管坐标系。

**基线归零**：网格顶点以资产原点为中心而不在底面，`SovietWarFactory` 顶点最低
到 −41.15 单位。解码时先扫描出 `baseline = min(pz)`，全体顶点减去它，摆位时
把 `y` 直接设成该格地形高度即可站在地上。

**三个把模型藏起来的坑**（都已在代码注释里标注）

1. `ModelPass.ready()` 原先要求 `program != 0`，而 program 只在 `draw()` 里惰性
   创建 —— 互相等待，一帧都没提交过。现在 `ready()` 只看 `modelCount > 0`。
2. 顶点基线偏移（见上），否则建筑大半埋进地里。
3. 相机。旧的伪轨道相机用「平移向量 + 绕轴旋转」，`panX/panY` 和世界坐标没有
   可读关系，`focus` 一调就钻到地面以下。改成显式 `target` + `Matrix.setLookAtM`，
   `pan()` 沿相机地面右/前向量移动 target。

**调试入口**

```
adb shell am start -n com.qzrsa.ra3port/.gles.TerrainViewerActivity \
  --es bigpath    /sdcard/Android/data/com.qzrsa.ra3port/files/MapsTutorial.big \
  --es mapname    data/maps/official/tutorial_controls_smith/tutorial_controls_smith.map \
  --es terrainbig /sdcard/Android/data/com.qzrsa.ra3port/files/Terrain.big \
  --es modelpack  /sdcard/Android/data/com.qzrsa.ra3port/files/tutorial.pak \
  --es gallery    SovietWarFactory,SovietBarracks,JapanWarFactory,JapanBarracks,SovietPowerPlant,JapanPowerPlant
```

- `gallery=<类型,...>`：地图中心按 3 列网格（22 格间距）把模型按真实比例摆好并取景。
- `focus=<类型>`：相机落到该类型的第一个摆位。

实测画面：`docs/model-scene.png`（6 栋建筑）、`docs/model-scene-focus.png`
（苏军电厂单体，红色环带与冷却塔清晰可辨）。

**还没做**

- 挂点/材质参数（`NormalMap`、`SpecMap`、`DamagedTexture`）未使用，只取
  `DiffuseTexture` 的 mip 0。
- 这张 tutorial 图 `ObjectsList` 里几乎不摆建筑（建筑由脚本运行时建造），
  所以"类型 → 模型"只命中 5 个步兵摆位，建筑验证靠 `gallery`。

## 6. 静止姿态烘焙（V12）

**问题**：建筑原来是「一堆零件堆在原点」。`W3DMesh` 的顶点在**骨骼局部空间**，
`i0`/`w0` 指明每颗顶点跟哪根骨骼走（实测全是单骨骼刚体，权重 255/0/0/0）。
直接画顶点，等于把所有零件摆到同一个原点。

**做法**：打包时把骨架一起带上，加载时先烘焙静止姿态，再走原来那条
「Z-up → Y-up + 基线归零」流水线。

```
modelpack  →  tutorial.pak (RA3MPK02)
   类型名 + mesh 载荷 + tex 载荷 + **hierarchy 载荷**
NativeBridge.nativeModelPackMesh → parse_w3d_mesh + parse_w3d_hierarchy
                                 → bake_rest_pose()   ← V12
                                 → (x,z,-y) + baseline
```

骨架名从网格 stem 推：

```
sbbarracks_skn      -> sbbarracks_skl
abairfield_bld_skn  -> abairfield_bld_skl
```

试法依次是「原样 + `_skl`」「`_skn`→`_skl`」「去掉 `_bld_skn`/`_skn`/`_bld` 再加
`_skl`」；`tutorial_advanced_smith` 的 18 个类型里 17 个配上骨架，剩下那个
（`SovietWarFactory`）本来就没有 `i0/w0`，是静态网格。

**效果**（设备日志）

```
pack mesh 16 baked=4871 baseline=-0.051 verts=4871 bbox=92.9x88.7x76.7  SovietBarracks
pack mesh 13 baked=5884 baseline=-1.188 verts=5884 bbox=112.6x111.2x119.9 SovietTechStructure
pack mesh 14 baked=0    baseline=-41.150 verts=8487 bbox=72.8x78.3x75.3  SovietWarFactory
```

`baked` 等于顶点数就是整栋装配完成；`baseline` 从 −38.3 变成 −0.05，说明楼不再
陷进地里。对照图 `docs/model-bake-compare.png`（左：未烘焙，斜躺且零件互插；
右：烘焙后，两座并排营房），场景截图 `docs/model-baked.png`。

**打包命令没变**，只是产物标识从 `RA3MPK01` 变 `RA3MPK02`，旧包会被判为非法：

```bash
native_probe modelpack Data/StaticStream.big data/static.manifest data/static.bin \
  Data/MapsTutorial.big \
  "data\maps\official\tutorial_advanced_smith\tutorial_advanced_smith.map" \
  tutorial.pak
```

（`BigArchive::find` 不认正斜杠，条目名要用 `\`。）

## 7. 网格骨骼表与调试画廊（V13）

装配链上还差一层寻址：顶点的 `i0` 是**网格尾部那张 u16 表**的下标，不是骨架
下标。表长由记录剩余字节推出，详见 `docs/W3D_MESH_FORMAT.md` §7.1。

```
pack mesh 18 baked=9624 baseline=-0.033 verts=9624 bbox=119.5x179.0x90.2   ABAirfield
```

`bbox` 与 `header_bbox` 同为 119.5×179.0×90.2。机场是 2×2 机库 + 中央塔台 + 围墙，
对照图 `docs/airfield-bone-table.png`（三栏：原始顶点 / 直接索引 / 走骨骼表），
设备截图 `docs/model-airfield-base.png`。

**按 stem 直接入包**：调试画廊要摆的建筑，教程图里往往没有摆位
（`ObjectsList` 里查不到类型名就换算不出 stem）。`modelpack` 现在接受可选尾参：

```bash
native_probe modelpack Data/StaticStream.big data/static.manifest data/static.bin \
  Data/MapsTutorial.big "data\maps\official\..." tutorial.pak \
  abairfield_bld_skn,abbarracks_bld_skn,jbbarracks_skn
```

包里的类型名就是 stem 本身，画廊照常按名字匹配：

```bash
adb shell am start -n com.qzrsa.ra3port/.gles.TerrainViewerActivity \
  --es modelpack /sdcard/Android/data/com.qzrsa.ra3port/files/tutorial.pak \
  --es gallery abairfield_bld_skn
```

## 8. 地图物体按真实摆位出场（V14）

`TerrainViewerActivity` 拿到 `ObjectsList`（`native_probe objects` 同一份数据：
类型名 + 世界坐标 + 转角），逐条换算成实例；只有模型包里存在的类型才用真实几何，
其余按类型名关键字给一个盒体（`footprint()`）。

这一版修掉三处让基地「看起来空」的问题：

1. **阵营前缀长度写错。** `t.compare(0, 7, "allied")` —— `"allied"` 只有 6 个字符，
   比的是 7 个字符的子串 `"alliede"`，永远不相等。结果所有盟军单位/建筑都没换算成
   `ab*` / `au*` 前缀，18 个类型里一个盟军的都没有。改成 6 之后变 29 个，加上别名
   与手工追加，最终 36 个类型。
2. **同名候选挑错记录。** 只按后缀顺序取第一个命中，`AlliedWarFactory` 会命中
   `abwarfactory_bld`（28 KB、325 顶点，只是顶棚和门），真正的本体是裸 stem
   `abwarfactory`（389 KB）。改成「蒙皮体优先，同类里取记录最大」：
   `abbarracks_bld_skn`（319 KB、可装配）胜过 `abbarracks`（471 KB、无 `i0/w0`）。
3. **未知类型画成盒子。** 默认分支给所有不认识的对象套一个 1.4×1.4×1.2 的彩盒，
   于是基地前面长出一片彩色圆柱。改成 `footprint()` 返回 `false` 直接跳过。

美术 stem 与类型名不一致的，用别名补：

```
AlliedConstructionYard   -> abconyard      (少了 "structi")
AlliedWallPiece          -> abwall
AlliedWallSegmentPiece   -> abwall
Soviet/Japan 同构          -> sbconyard / jbconyard / sbwall / jbwall
```

设备实测：

```
objects=1963 模型 36/36 种 / 105,979 面
focus AlliedAirfield at world -0.569,-0.019,-0.025
```

场景截图 `docs/map-allied-base.png`（全图，基地在左侧）、
`docs/airfield-on-map.png`（机场近景：四座机库 + 中央塔台 + 围墙，贴图正常）。

**仍未打通**：`AlliedConstructionYard` 的漫反射贴图。贴图名表里没有 `ABConYard`，
只有 `ABConYard_UPGRADE`，正片很可能挂在一张共享图集上——模型名到贴图名的映射
在 `.w3x` 元数据里，和 §4 的缺口是同一件事。

## 9. 模型配色：步兵是灰阶贴图（V21）

「模型的颜色看着都不对」这一条有明确的数据答案，不是靠眼睛猜的。

### 9.1 两种贴图，两套着色

把每个条目的贴图解到 RGBA，只统计**不透明**像素（alpha ≥ 128）的平均色与饱和度
（`max(r,g,b) - min(r,g,b)`）：

| 条目 | 尺寸 / 格式 | 不透明像素 | 平均 RGB | 平均饱和度 |
| --- | --- | --- | --- | --- |
| `SovietBarracks` | 512² DXT1 | 262144（100 %） | 80.8 / 83.7 / 64.6 | 21.5（max 215） |
| `AlliedAntiVehicleVehicleTech3` | 256² DXT3 | 64864（99 %） | 78.4 / 81.6 / 88.9 | 11.1（max 116） |
| `SovietAntiVehicleInfantry` | 128² DXT5 | 4393（**26.8 %**） | 146.7 / 149.6 / 150.4 | **4.2（max 17）** |
| `JapanAntiVehicleInfantry` | 128² DXT5 | 5017（30.6 %） | 148.5 / 148.3 / 148.2 | **2.5** |

建筑和载具的贴图自带颜色（兵营偏黄绿、坦克偏钢蓝），角色贴图则是**纯灰阶**：
饱和度 2.5~4.2，色相分量几乎相等。RA3 的步兵 shader 拿这张明度图去乘阵营色，
贴图本身不带色相。我们只做了 `texture2D(...).rgb * 光照`，所以士兵一律发灰。

### 9.2 八成的面落在没画过的贴图区

更麻烦的是 UV。角色贴图的 UV 岛铺满整个 0..1 空间，但**只有 27 % 是画过的**，
其余是 alpha = 0、RGB = 0 的透明黑。把 1554 个三角形逐个取质心、按朝向筛出
正对相机的 682 个：

```
SovietAntiVehicleInfantry  uv 落点 alpha<8 的正面三角形：545 / 682 = 80 %
```

也就是四个面里有三个直接采到 `(0,0,0)`。屏幕上就是黑一块白一块的斑马纹，
远看像条纹衬衫。建筑没有这个问题（贴图 100 % 不透明），所以一直没暴露。

试过的对照都排除了「读错」这一可能：V 翻转、U/V 互换、0.5 缩放、±0.25 平移，
覆盖率最高只有 33.9 %（基线 17.7 %）；把整包 716 张贴图按「UV 岛相关度」排序，
前排全是烟雾/火焰特效图，说明这套 UV 与任何一张图都对不上号——它就是给这张
灰阶明度图画的，只是美术把用不到的岛留成了透明黑。

`findrec` 顺带查清了另一件事：`SovietAntiVehicleInfantry` 用的网格记录是

```
W3DMesh:SUANTIVEHICLEINFANTRY_SKN.FLAKTROOPER
```

即**防空步兵（Flak Trooper）**。19.4 宽的包围盒、贴图中央那根粗管子，都是肩扛
防空炮，不是「被拉长的肢体」。

### 9.3 三处改动

1. **透明区做扩散填充。** 光把空区涂成一个平均色不够：整炮身会变成一块没有细节的
   平板。现在在上传前对贴图做 24 轮 3×3 膨胀（`fillTransparent`），每个透明像素取
   邻域已绘制像素的均值并标记为已绘制，颜料慢慢长进空区，跨缝的面就能接上旁边的
   颜色。24 轮覆盖 128 px 图上的所有缝隙；没有透明像素的图一轮就退出。
   片元里再兜一层 `if (tex.a < 0.5) base = uVoid * uTint;`（`uVoid` 是这张图不透明
   像素的平均色），保证极端情况下也不是纯黑。
2. **灰阶贴图乘阵营色并压对比。** 饱和度 < 8 的贴图判为明度图（`uMono = 1`），
   按类型名前缀取 `Allied 0.58/0.65/0.78`、`Soviet 0.66/0.64/0.55`、
   `Japan 0.78/0.68/0.40`，再与自身平均色做 `mix(uVoid*uTint, tex, 0.55)`：
  保留 55 % 的明暗细节，其余拉向底色。灰阶图是明暗图不是成品色，直接画出来
  就是硬黑白。有颜色的贴图 tint 保持 1、`uMono` 为 0，兵营/坦克一个像素都没被动。

  V23 把三阵营色从近灰的 `0.58/0.65/0.78`、`0.66/0.64/0.55`、`0.84/0.80/0.70`
  换成饱和度更高的蓝 / 红褐 / 黄褐，并把 mix 从 0.45 提到 0.55。V21 的配比虽然
  消灭了斑马纹，士兵本身仍是中性灰白，看不出阵营；新配比下磁暴步兵呈清晰的
  苏联红褐色，明暗细节仍在。设备全场景对比只有 2789/2073600 像素变化，建筑
  贴图（有自己的颜色、`uMono=0`）完全没被影响。
   设备实测这块区域的纯黑像素（均值 < 30）从 8009 个降到 18 个（133200 像素样本）。
3. **模型自己的光照。** 地形环境光是 `0.14`（教程图），贴图均值 147 的单位乘上去
   只剩三分之一亮度——这是「颜色不对」的另一半。模型改为
   `ambient = env*0.5 + 0.44`、`diffuse = 0.92`，并将 `ndl` 下限从 0.12 提到 0.38。

顺带两处画面观感：

- **天空**从写死的深海军蓝 `(0.05,0.07,0.10)` 改成跟地图环境光走：
  `sky = min(0.78, 0.26 + ambient*0.88)`，乘 `(0.84,0.93,1.06)`。白天地图得到
  浅蓝灰天际，夜图仍然是暗的。之前是「白天地形 + 夜空」贴在一起。
- **占位盒**（模型包里没有的类型）的派系色降到低饱和，满屏红蓝柱子变成灰调。
  见 `docs/sky-daylight.png`。

### 9.4 调试开关

```bash
--ei cull 0|1|2     # 0 双面（默认）、1 保留逆时针、2 保留顺时针
--ez alpha true     # alpha<0.5 的像素 discard 掉，而不是填底色
```

`docs/cull-modes.png` 是三格对比：0 与 1 结果一致（说明模型绕序是 CCW，且没有
被错误暴露的内部面），2 剔掉了正面。默认仍用双面，因为 W3D 里个别部件绕序相反，
剔错会让整块消失，而这里省下的填充率并不重要。

### 9.5 新增的主机端工具

```bash
native_probe texlist  Data/StaticStream.big 'data\static.manifest' 'data\static.bin' <子串>
native_probe findrec  Data/StaticStream.big 'data\static.manifest' <子串>
native_probe texmatch Data/StaticStream.big 'data\static.manifest' 'data\static.bin' mesh.raw [N]
```

`texlist` 列出命中的贴图记录、尺寸、格式和不透明像素的平均色；`findrec` 把一个
关键字在整张 manifest 里的 mesh / tex / hier / anim 记录都倒出来（就是它查出了
`.FLAKTROOPER`）；`texmatch` 按「UV 岛内的不透明率 − 岛外的」给全部贴图打分，
用来验证「这张图是不是它的」。

**仍未解决**：为什么 73 % 的 UV 岛没有被绘制。可能是这套 UV 对应的是更高分辨率的
原始贴图（`static.bin` 只留了 128² 的运行时版本），也可能是美术按「不可见区域」
留空。目前用平均色兜住，视觉上已经不再出现斑马纹，但贴近看仍能看出那几块是平的。

### 9.6 逐实例动画错开

原先 `updateAnimation()` 按**模型**推进一根时钟，`skin_frame()` 的结果写进
`rawBuffers[model]`，同类型的所有实例共用这一个缓冲——五个磁暴步兵因此抬腿完全同步。
V24 给每个**绘制槽位**配了独立的蒙皮缓冲：槽位 `i` 的相位由它的世界坐标哈希得到

```
phase = floorMod(round(x*1000)*73856093 ^ round(z*1000)*19349663, frames)
frame = floorMod(base + phase, frames)     // base = 当前模型帧，或 freeze+frame 的固定帧
```

用位置而不是槽位序号作种子，是为了让相位与绘制顺序无关：单位移动或重排后，同一个人
仍落在自己的相位上。`slotModel/slotFrame` 缓存保证同一 `(模型, 帧)` 只蒙皮一次；
固定帧模式也应用相位，这样 `--ez freeze true --ei frame N` 的截图可以重复对照。

开关：`--ez stagger false` 回到旧的同步行为；`--ez staggerlog true` 一次性打印各槽位相位。

**验证**：教程图 5 个步兵的相位实测为 70 / 142 / 188 / 138 / 75（片段 210 帧）；
`skinned` 计数从 34 升到 39（冻结）与 2555 升到 3341（非冻结），正好是每帧多出的
5 次蒙皮。蒙皮耗时 50→51 us，非冻结场景仍 60 fps。待机片段 `BIDA` 帧 0 与帧 70
的顶点最大位移只有 0.06（1874 个顶点无一超过 0.1），所以**站定时看不出错开是正常的**；
跑步片段 `RUNA` 同样两帧的最大位移是 11.77，1167 个顶点明显移动，移动时会各不相同。

代价是每实例一份顶点缓冲：5 个步兵约 300 KB，大场景按实例数线性增长。

### 9.7 贴图和颜色的二次修正（V29）

V21/V23 用「饱和度 < 8」判定灰阶明度图，这一条在战役包上仍然过于宽松。
把 `s01_anim.pak` 的 14 张贴图逐张解码、按 Java 侧同样的步长采样后：

| 类型 | 饱和度 | 是否角色 | 旧行为 |
| --- | --- | --- | --- |
| `JapanAntiVehicleInfantry` | 2.60 | 是 | 染色，正确 |
| `JapanScoutInfantry` | 4.50 | 是 | 染色，正确 |
| `JapanAntiInfantryVehicle` | 5.69 | **否** | 误染成日本黄 |
| `JapanPowerPlant` | 6.45 | **否** | 误染成日本黄 |
| `JapanNavyScoutShip` | 6.00 | **否** | 误染成日本黄 |
| `JapanAntiVehicleShip` | 6.88 | **否** | 误染成日本黄 |

现在除了饱和度，还要求类型名以 `Infantry / Ranger / Engineer / Sniper /
Rocketeer / Trooper / Conscript / Commando / Spy` 结尾（或含 `commando`
且不是车辆/舰船）。这样 `AlliedAntiVehicleInfantry` 仍然通过，
`JapanAntiInfantryVehicle` 被排除。设备日志只打印 4 条 `faction sheet`，
分别对应战役图里真正需要染色的 4 个步兵类型。实机前后对比见
`docs/texture-color-fix.png`：右侧日本电厂恢复灰白机身和青/红警示细节，
不再是一整块黄褐色；士兵仍是阵营黄褐。

同时修正 `native/src/dds.cpp`：DXT3/DXT2 过去被当成 DXT5 的插值 alpha
解码，现在按显式 4 位 alpha 读取；DXT2/DXT4 的预乘颜色做除法还原。
新增 `native_probe dds <file> [out.rgba]` 做主机端核对：战役包中的
`JapanAntiVehicleVehicleTech1`（DXT3）解出 RGBA CRC `9b750383`，
`JapanScoutInfantry`（DXT5）解出 `270aa27e`，与独立的 Python 参考解码逐字节相同。
`tools/inspect_pak_tex.py` 可以把整个模型包的贴图导成带标签的对照图。

### 9.8 缺贴图的三个类型（V30）

列宁格勒战役图解析出 18 个类型，其中 4 个在打包日志里是 `tex no`：画面上它们
要么是灰白纯色块，要么靠 `uVoid` 兜底。用 `findrec` 在 `static.manifest` 里逐个查，
结果是三种不同的名字变体，外加一个本来就没有贴图的类型：

| 网格 stem | Texture: 记录 | 原因 |
| --- | --- | --- |
| `julighttransportvehicle` | `Texture:JULightTransportVehicle_02` | 记录带 `_02` 变体 |
| `juantistructureship_skn` | `Texture:JUAntiStructureShip01` | 记录带 `01` 编号 |
| `jbconstructionyard_skn` | `Texture:GB_Conyard01` | 跨阵营共享图，名字没有 jb 前缀 |
| `ap_miragetree01` | 无 | 伪装树是纯色网格，`static.bin` 里没有对应贴图记录 |

`tex_for()` 现在按 `base → base_d → base01 → base02 → base_01 → base_02 →
别名 → 短后缀回退` 的顺序找图，并显式排除 `_nrm/_spm/_srm/_elec/_col`
这些非颜色通道；打包日志直接打印选中的 `Texture:` 记录名，便于核对。
`AP_MIRAGETREE01` 保持无贴图，不再为它硬塞一张不相干的图。

**为什么不用 `texmatch` 自动选图。** V22 加的 UV 覆盖率评分在角色网格上会把
`Texture:FXDustBurst01`、`Texture:FXSmokeCloud` 排在正确贴图前面：这些特效图
大面积不透明，任何 UV 布局的「岛内命中率」都很高。真正的
`Texture:JUScoutInfantry` 只有 `in 15.4% / out 13.2%`，排名靠后，但它是按资产名
唯一的正确图。UV 岛与贴图不透明区的低相关性是资产数据本身的特征
（`docs/v30_uv_compare.png` 的三联图），不能靠换一张图修好。所以 V30 只在
**按名匹配失败**时启用受约束的后缀回退，不把评分接进打包器。

**实测。** 同一机位聚焦 `JapanConstructionYard`：修复前是灰白/淡蓝的大块纯色，
修复后出现 `GB_Conyard01` 的黄褐色金属板与警示细节。44 fps / skin 24 us，
无 FATAL；V28 的单位选择与路径逻辑未受影响。对比图 `docs/missing-texture-fix.png`。

### 9.9 装饰物来自 WorldBuilder 流（V31）

列宁格勒图 4,605 个对象里有 139 种类型在 `static.manifest` 里完全找不到。
它们不是单位或建筑，而是树、灌木、雕像、路灯、围墙和街道分段。突破口是地图的
`AssetList` chunk：141 个 `[type_hash][id_hash]` 对里，126 个类型是 `GameObject`，
用 `WBStringHashes_12.big` 的 60,792 条 `Text → Hash` 反查即可读出名字，例如
`0x640ee0a2 → ST_STATUE04`。再按这个哈希查资源，命中的不是 `StaticStream.big`，
而是 `WBData_12.big` 的 `data\worldbuilder.manifest`：15,931 条记录、4,027 个
`W3DMesh`，其中 81 个正好就是那批未解析类型的名字。哈希不区分大小写，地图里的
`ST_STATUE04` 对应流里的 `W3DMesh:ST_STATUE04` 与 `GameObject:ST_Statue04`。

`tools/build_decor_pack.py` 因此按以下规则补包：

- 从 BIG 索引里只取 `worldbuilder.bin` 的文件偏移，按记录大小累加载荷偏移，
  `seek + read` 逐条取出网格——1.3 GB 的流不能整块读进内存；
- 先找同名 `Texture:`，没有就留空（`HB_Tree05` 有 256×256 真贴图，
  `ST_STATUE04` 没有）；
- 读取已经带片段的 `RA3MPK05`，把新条目按原格式合并，名字不重复；
- `tools/build_map_pack.sh` 的第六个参数给 `WBData_12.big` 时自动执行这一步。

这里踩过一个坑：清单的第一条记录 `name_end = 0`，按「非零 end」收集会把后面
所有记录和名字错位一位，抽出来的网格头整体偏移 4 字节，JNI 侧表现为全部
`failed to decode`；改成与 `catalog_manifest` 一致的有序校验后才对齐。
同时 `ModelPass.setModels()` 现在容忍 null 条目，坏包只丢该模型，不再让 GL 线程
抛 `NullPointerException`。

无贴图的装饰物用按类型名分类的 1×1 底色（植被绿、石墙灰、雕像浅石色），
避免 1×1 白图把它们照成刺眼的纯白。同机位对比见 `docs/decor-scenery.png`：
模型包 18→99 种类型，场景里出现了树木、围墙与街景构件；33–41 fps、
skin 15 us，无 FATAL，V28 框选与两段路径回归通过（框选 2 个单位、两次追加）。
剩下 58 个类型仍无网格：环境音、waypoint、导航目标，以及少数确实无资产的
人行道/别墅建筑，保持跳过是正确的。

## 10. 容器、部件与人行道（V32）

RA3 的建筑与街景是「容器 + 部件」结构：`ST_Building01` 对应一个
`W3DContainer`，真正的几何是 `W3DMesh:ST_BUILDING01.NEWSKIN_CIV01` 与
`W3DMesh:ST_BUILDING01.NEWSKIN_FILL01` 这类带点号的记录。V31 之前按整名
查找，40 种容器型装饰物因此全部落空，场景里只剩树和雕像。

包格式 `RA3MPK06` 的条目头变成「部件数 + 各部件长度」，其余布局照旧：

```
u16 kind_len, kind, u16 part_count, u32 part_len[part_count],
u32 tex_len, u32 hier_len, u16 clip_count, [u32 size, u16 name_len, name]...
```

JNI 的 `parse_entry_mesh()` 逐部件解析、累加顶点、索引整体偏移，因此下游只看到
一个网格。部件坐标本来就是容器空间（`YU_ShuttleBus01` 车身 x −12..7，车门
x≈0，侧窗 x=7.7），不需要逐部件矩阵；只有蒙皮部件才需要骨架，先 `bake_rest_pose`
再拼接。

挑选部件时丢掉三类：`*FILL*` 是施工/破损的替身壳，和外墙占同一体积；
`*contact_point*` 是城墙摆位辅助体；`*night_glow*` 是窗户发光叠加面。

贴图按四级匹配回填，从 12/124 提到 122/124：

1. 同名（含 `_d` / `_01` 变体）；
2. 同城市代码 + 同名词，任意编号——22 段街道都用 `ST_StreetSegment03`，
   4 座雕像都用 `ST_Statue01`，三座冬宫都用 `ST_LeningradHermitage`；
3. 同城市的共享道具图集 `ST_Props01`（邮箱、垃圾桶、路灯、长椅）；
4. 跨城市同名词，只对植被与岩石开放（哈瓦那的灌木好过一块纯绿方块）。

人行道单独处理：地图里的 `StPetersburgSidewalk01`、`HavanaSidewalk04` 在清单里
没有同名网格，只有 6 个 `*_SIDEWALKSEGMENT*`，按城市前缀取（ST/HB/AM/TH），
贴图取该城市的 `*_Sidewalk0x`，这就是 1,900 多个实例的街道边线。

**Alpha。** 之前的 `fillTransparent()` 会把透明像素的 alpha 也写成 255，这在
角色图集上是必需的（约八成 UV 落在空区），但用在城墙、栏杆、树叶上就把镂空
糊成黑块。现在按图集统计透明占比：2%–90% 的图集按 cutout 处理，颜色向透明区
扩散但保留 alpha，着色器 `discard` 掉；角色图集仍走填满路径。逐模型的开关放在
`modelAlphaTest[]`，绘制时逐模型上传 `uAlphaTest`。

实测：模型包 144 类型 / 177,229 面 / 59 MB，加载 1.5 s，30–33 fps、
skin 15 us；对比图 `docs/decor-textures.png` 与街景 `docs/decor-street.png`。

## 10. V124：主体记录的选择（贴图"颜色不对"的真正原因）

一个 stem（`suscoutvehicle_skn`、`sbairfield_scaffold` …）是**容器**，它的记录
是主体加挂件：履带、翼板、炮管、灯泡、旗杆、警告贴花。打包器原来的规则是
「取第一条记录，除非有名字正好叫 `NEWSKIN` 的」，于是凡是记录表以 `FX_*`
起头的 stem，整台车都被一颗灯泡代表了：

| 资产 | 原来装进包里的 | 实际的机体 |
| --- | --- | --- |
| `suscoutvehicle_skn` | `fx_lights` 2 KB | `terrordrone` 344 KB |
| `suheavyantivehicleinfantry_skn` | `commando` 18 KB | `teslatrooper` 218 KB |
| `suantinavyshiptech2_skn` | `fxglows1` 3.7 KB | 本体 200 KB |
| `juantistructureship_skn` | `fx_shield` 26 KB | `japanantistructureship` 404 KB |
| `junavyscoutship` | `additivefx` 10 KB | 本体 120 KB |
| `juegg` | `barracksegg` 1.6 KB | `eggbase01` 97 KB |
| `sbairfield_scaffold` | `flag_01` 1.4 KB | `newskin_fence` 118 KB |
| `*_refinery_platform` | `bib` 2 KB | `platform` 276–576 KB |

新规则（`native_probe.cpp` 的 `body_record`）：

1. 有**正好叫** `newskin` 的记录，就是主体；
2. 否则取**最大的非噪声记录**。噪声按 `_` 分割后的整词判定——
   `fx*`、`glow*`、`decal*`、`flare*`、`volume*`、`light`/`lights`、`gib`、
   `hint`、`*_col`（碰撞壳）。**不能按子串匹配**：`light` 当子串会吃掉
   `japanlighttransportvehicle02`，那正是日本轻型运输船的车体。

### 挂件也要合进去

主体选对了还不够：动员兵有履带、雅典娜有履带和护盾、修理无人机有底盘和机械臂。
`RA3MPK06` 本来就有部件表，运行时会把它们合成一次绘制，之前只有施工脚手架
用到了它。现在 `companions_of()` 会补上**名字是模块词**（`tread/track/chassis/
arm/wing/wheel/turret/barrel/gun/roof/deck/hull/shield/bib/container/crane/claw/
pipe/engine/door/hatch/antenna/dish/cylinder/object/plane/pad/fence/glass/window/
frame/leg/tail/fin/nozzle/exhaust/drum/base`）且体积不超过最大件的 75% 的部件，
最多 8 个。

上限是为了避免「两个备选机体」被同时画出来：苏军反装甲步兵同时带
`commando` 和 `teslatrooper`，日军的蛋形建筑同时带 `barracksegg` 和
`eggbase01`——这些名字都不是模块词，所以只画排第一的机体。

实测：`SovietAntiVehicleVehicleTech1`（天启）6 件，`AlliedAntiVehicleVehicleTech1`
（雅典娜）2 件，`AlliedMCV` / 三阵营基地车各 2 件；`SovietScoutVehicle`
顶点数从几十涨到 3380，`SovietAntiInfantryInfantry` 从 19 KB 变成 91 KB。

### 没有漫反射图的类型

`suantivehiclevehicletech3` 这种 stem 没有自己的贴图，美术只在机体真改了才画
新图：天启的 Tech3 用 Tech1 的图。`tex_for` 补了一条尾缀回退
（`tech3` → `tech1` → 裸名），`SovietAntiVehicleVehicleTech3` 因此从「无图」变回
有涂装。

剩下真正没有图的（`AlliedOutpost`、`CS_BeachWall*`、`AP_MirageTree01`，三个包合计
5–6 个类型）走 1×1 纯色回退。1×1 在模型上就是一块浇铸塑料——没有明暗过渡，
任何角度都一样平。现在改成 **64×64 的程序化颗粒**：按类型名做种的线性同余噪声
±7% 亮度，再叠一个随高度轻微变化的明暗，读起来像混凝土/植被，而不是色块。
每个模型 16 KB，只在上传时算一次。

### 模型光照：不再溢出的定标

模型原来拿 `env*0.35 + 0.22` 当环境光、`0.95` 当平行光。cannes 的 ambient 是
0.54、sun 是 1.27，两者相加的最亮面到 1.36；白墙、浅色屋顶乘上 albedo 0.85
就超过 1，直接被截成一整片白，窗框和板缝全丢。

现在按「最亮面恰好不溢出」定标：环境光 `0.38 + 0.12*mean(ambient)`，平行光
按地图自己的暖冷比例分配到 `1.02 - 环境光`。cannes 得到 0.44 / 0.575，
s01（ambient 声明为 0）得到 0.38 / 0.64，两张图的曝光一致，色相仍跟着地图走。
对比见 `build/v124_light_ab.png`：左图屋顶糊成白纸，右图窗户、板缝、女儿墙都在。

### 重打包与部署

`tools/build_map_pack.sh` 的两处硬编码条目名与 WB 包对不上（WB 包同样叫
`data\static.bin`），已改为两个名字都试。另外新增两个小工具，避免为了改 20 个
机体而把整包 84 MB 的街景重新抽一遍：

* `tools/pak_replace.py <旧包> <新包> <输出>`：按类型名替换，其余原样保留；
* `tools/pak_union.py <输出> <包...>`：六张教程图各自打的小包并成一份。

部署后 `cannes.pak` 195 类型、`tutorial.pak` 104 类型、`s01.pak` 20 类型、
`s01_anim.pak` 144 类型，十图基线 10/10，terrain 与 atlas CRC 与 V123 逐字节
一致，战斗模式 60 fps（verts 约 50 万，GPU 46 MB）。

**仍缺**：`AlliedOutpost`/`SovietOutpost` 的漫反射图在零售 1.12 的
`StaticStream.big` 与 `WBStatic_12.big` 里都不存在（两份清单共 2.4 万条记录全查过，
没有 `Texture:*Outpost*`），只有网格、骨架和动画——推测是《起义时刻》才补的图，
现在靠颗粒回退顶着。

## 11. V125：alpha 是留白，不是模板（外加一个彩蛋动画）

上一轮把「贴图颜色不对」定位到选错子网格和光照溢出。这一轮量了一遍**每个类型
真正会显示哪一块贴图**，又拎出两件与水印、色偏无关但一直被当成"贴图错"的事。

### 先量，再改

两个审计工具，都不改生产代码：

* `tools/tex_grid.py <texdir> <out.png> [cols] [cell] [名字片段...]`：把
  `dump_pak_tex.py` 导出的贴图拼成带标签的网格，透明区衬中灰——一块 70% 透明的
  图会显示成灰板，而不是"什么都没有"。190 张图一屏看完。
* `tools/uv_shade_audit.py <pack.pak> [类型片段]`：按 mesh 的 `t0` 流采样贴图，
  报 `mean / dark% / clear% / uniq`。**整图的平均值没有意义**，模型只显示 UV 落到
  的那一块：一张 512² 图集的角落里若是黑的，整图统计依旧健康，而建筑会是黑的。

跑完 `cannes.pak`（195 条）后确认：贴图与主体的配对全部同名（唯一两个例外是
`ABCONYARD → GB_Conyard01` 的共享图集和 `AlliedOutpost` 的无图），
**没有一处"贴错了图"**。同时得到一个可用的硬数据：

| 类别 | 整图全透明像素 |
| --- | --- |
| 建筑与载具 | 3%–16% |
| 铁丝网 `ST_SOVIETFENCE` | 8.7% |
| 长椅 `CS_Bench01` | 28% |
| 蕨类 / 灌木 / 草 | 53%–71% |
| 步兵图集 | 52%–89% |

### 阈值 2% 把每栋建筑都当成了镂空

`ModelPass` 原来按 `clear > 0.02` 判 cutout。上表说明这条线几乎覆盖了所有实体——
一栋兵营 8.3%、一个海军船坞 15.7%，于是它们的表面只要有一块 UV 落进图集的留白，
就在着色器里被 `discard` 打出一个洞，视觉上正好像是"这栋楼的贴图不对"。

改成 `clear > 0.35 && clear < 0.9`，并把角色图集整体排除在 cutout 之外（它们的
八成 UV 本来就在空区，靠 `fillTransparent` 填满才不会漏成筛子）。35% 落在植被
地板（53%）与实体天花板（28%）之间，两边都留了余量。

> **V128 修正**：这一段的方向对，但**量的对象错了**。`transparentFraction` 量的是
> 整张图，而模型只显示其中几块。用整图统计，苏联电厂贴图有三分之一是空白，于是
> 它被当成镂空贴图、整栋楼在着色器里被 `discard`——**不是"贴图有洞"，是模型根本
> 不存在**。正确判据是 UV 落点，见下方第 12 节。

### `_GAG` 是彩蛋，不是待机

`SovietConstructionYard` 在清单里只有一条动画：`SBCONSTRUCTIONYARD_GAG`。这不是
待机——它的网格是六件套（`BODY` / `CLAW1` / `CLAW2` / `EXHAUST` / `FOREARM` /
`UPPERARM`），整个苏维埃建造场在彩蛋里站起来走路。旧的 `anim_for` 把它当成最后一
个可选项，于是**用机甲的骨骼去驱动建造场**，打包日志里 `baseline` 从正常建筑的
−0.01…−0.05 掉到 **−7.99**：整栋楼被压进地面八米。

`anim_for` 与 `tools/anim_pack.py` 的 `CLIP_ROLES` 都移除了 `_gag`。只剩彩蛋动画
的类型现在没有 clip，保持 rest pose——这是唯一正确的画法。

### 顺手修的两个脚本

* `native/build_host.sh` 少了 `native/src/csf.cpp`，V119 加了 CSF 解析后宿主编译
  一直过不去（`undefined symbol: ra3::parse_csf`）；
* `tools/build_map_pack.sh` 的 decor 步骤向 `WBStatic_12.big` 要
  `data\worldbuilder.manifest`，而该包里的流叫 `data\static.manifest`——每次都
  "entry not found"，却只是跳过，于是带 decor 的包其实一直没有街景。

### 仍开着的问题

`--es gallery` 这个调试画廊（`TerrainRenderer.showModelGallery`）当前**不显示任何
模型**：日志里 `gallery <type> at cell ... world ...` 与 `placed 1/1` 都正常，实例
也进了 `instanceData`，但屏幕上什么都不出现。逐个类型请求
（`SovietPowerPlant`、`SovietConstructionYard`、`AlliedAntiGroundAircraft`）都一样，
所以这不是某个模型的毛病，而是这条调试通路坏了。它本来是验证贴图最省事的手段，
下一轮应当先把它修回来。

`tools/shot_diff.py <a.png> <b.png> <out.png>` 为此准备：同机位两帧的视口差异，
HUD 会被裁掉，只报 3D 视口的像素变化率。

## 12. V128：alpha 要在 UV 上量，不能在图集上量

第 11 节把 cutout 阈值从 2% 提到 35%，方向对，但**量错了对象**：
`transparentFraction()` 统计的是整张贴图，而模型只显示 UV 落到的那几块。

### 数据

同一批 `cannes.pak` 条目，分别按「整图」和「UV 落点」统计全透明比例：

| 类型 | 整图空白 | UV 落点空白 |
| --- | --- | --- |
| `SovietPowerPlant` | 高（图集大片留白） | **3.6%** |
| `AlliedBarracks` | — | 9.0% |
| `SovietNavalYard` | — | 14.9% |
| `AlliedConstructionYard` | — | 11.6% |
| `CS_FERN01` | — | 45.8% |
| `BB_GRASS02` | — | 75.0% |

整图统计下，凡是贴图留白多的建筑都落进「镂空」区间，`fillTransparentKeepAlpha`
保留 alpha=0，着色器 `discard` 掉每一个片元——**整栋楼不是"贴图有洞"，是画面上
根本不存在**。用 UV 落点统计，实体（0–16%）与植被（46–75%）两群完全不重叠，
30% 落在这个空档里。

### 改动

`uvClearFraction(float[] verts, byte[] rgba, int w, int h)`：按顶点里的 `u,v`
（`FPV = 8`，偏移 6/7）采样 alpha，取最多 4000 个点。判定改为
`clear > 0.30 && clear < 0.90`，角色图集与灰度图仍然排除在外。

### 效果

* 苏联电厂（`SovietPowerPlant`）从"整栋消失"回到正常显示，黄色厂房和起重机都在。
* `tutorial_aicommander_smith` 基线里一辆载具同样从无到有。
* 十图基线 10/10，7 张像素差异 0.00%，其余在 0.10%–1.26%，差异全部是「东西出现」
  而不是「东西变化」。terrain 与 atlas CRC 不变，60 fps。

### `--es gallery` 仍然画不出来（已排除项）

这一轮在这件事上花的时间最多，没修好，但把可能的原因排掉了，记下来免得重走：

* 实例确实在 `instanceData` 末尾：`tail 3553/3554 model 168 ... vb true clip 0`；
* 不被批处理吞掉（`batchSkip false`）、不被视锥剔除（`instanceVisible` 为真）；
* MVP 合法：模型原点落在 `(0, 0)`，`w = 0.120`，NDC 深度 0.76，投影位置就是屏幕正中；
* 纹理已绑定（`tex 172`）、`uAlphaTest = 0`、`uCut = -1`（不裁）；
* `glDrawElements` 执行后 `glGetError() == 0`，绘制计数递增；
* 抬高 0.08 无效（那会把它推出 0.12 距离的视锥，反而更该看不见）；
* 借用地图已有槽位（只换 type 或连位置一起换）同样画不出来；
* 关地形（`--ez noterrain`）也画不出来，所以不是地形遮挡。

同一个 model、同一个 VBO、同一个 program，地图自己放的那一个能画，追加/借用的那
一个不能。差异只剩「实例数组里的身份」，而这条线索还没走完。在修好之前，验证模型
的可行办法是 `--es lookat` 走到地图上已有该类型的位置，或者直接在
地图数据里插一条该类型的对象。
