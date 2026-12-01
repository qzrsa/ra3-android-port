# W3DMesh 记录格式（RA3 模型）

RA3 的模型**不在** `.w3x` 里，也不在 `.cdata` 里。全库 35 个归档没有任何 `.w3x`
实体条目；几何以 `W3DMesh:<模型名>.<部件名>` 记录的形式直接存放在
`Data\StaticStream.big → data\static.bin` 中。类型哈希 `0xC2B1A262`，共 1,554 条，
占用 `static.bin` 的 154.6 MB（约 48%）。

本文记录该载荷的完整布局，已由两个不同模型交叉验证：

| 记录 | 三角数 | 顶点数 | 步长 | 头部包围盒 = 实测包围盒 |
| --- | --- | --- | --- | --- |
| `W3DMesh:ABAIRFIELD_BLD_SKN.NEWSKIN` | 5,817 | 9,624 | 100 | 否（蒙皮） |
| `W3DMesh:AUIFV_SKN.NEWSKIN` | 1,864 | 2,216 | 92 | 否（蒙皮） |
| `W3DMesh:AUIFV_SKN.UPGRADE_DEFAULT_MISSILE` | 840 | 910 | 60 | **是**（静态） |

最后一行是关键证据：非蒙皮部件的头部包围盒和顶点实测包围盒**逐位相同**，
说明头部那 6 个 float 就是几何包围盒，字段解释无误。

## 1. 整体分区

```
+0x00  容器头（96 字节）
+0x60  三角形平面表   5892 / 5817 / 840 条 × 24 字节
       ↑ 不是几何，是碰撞/可见性用的平面数据
       索引缓冲       三角数 × 3 × u32
       材质块         着色器名 + 参数描述符表
       顶点区段头     28 字节
       顶点缓冲       顶点数 × 步长
       顶点声明字符串 "p0:00:3f32 n0:18:3f32 ..."
       骨骼索引表     u16 序列
```

各段首尾相接、无填充，因此文件长度可以被精确解释。以 `ABAIRFIELD_BLD_SKN.NEWSKIN`
（1,172,296 字节）为例：

| 段 | 偏移 | 长度 |
| --- | --- | --- |
| 容器头 | 0 | 96 |
| 平面表 | 96 | 5,817 × 24 = 139,608 |
| 索引缓冲 | 139,704 | 5,817 × 3 × 4 = 69,804 |
| 材质块 | 209,508 | 192 |
| 顶点区段头 | 209,700 | 28 |
| 顶点缓冲 | 209,728 | 9,624 × 100 = 962,400 |
| 顶点声明 | 1,172,128 | 120 |
| 骨骼表 | 1,172,248 | 48 |

合计 1,172,296 = 文件长度，一个字节不剩。

## 2. 容器头（96 字节）

| 偏移 | 类型 | 含义 |
| --- | --- | --- |
| `0x00` | u32 | 0 |
| `0x04` | u32 | **顶点区段头偏移** |
| `0x08` | u32 | 网格块数：蒙皮模型为 1，**静态部件为 0** |
| `0x0C` | float3 | 包围盒 min |
| `0x18` | float3 | 包围盒 max |
| `0x24` | float | 包围球半径 |
| `0x28` | float3 | 未知（6.399 / 2.608 / 2.638） |
| `0x34` | u32 | **三角数** |
| `0x38` | u32 | 头部长度，恒为 96 |
| `0x3C` | u32 | 未知（18 / 16），与材质或骨骼档位相关 |
| `0x40` | u32 | **材质块偏移** |
| `0x48` | u32 | 材质块结束偏移 |
| `0x4C` | u32 | 材质参数个数（5） |
| `0x50` | u32 | 材质参数偏移表位置 |
| `0x5C` | u32 | 标志位（256） |

`0x38 = 96` 不是巧合：平面表正是从头部长度处开始的，所以源码里用
`index_offset = header_size + triangle_count * 24` 就能得到索引缓冲位置，
不需要额外的偏移字段。

## 3. 三角形平面表

每条 24 字节：

```
+0x00 u32   恒为 3          （顶点数）
+0x04 u32   索引缓冲内的字节偏移，从 index_offset 起每次 +12
+0x08 float4 平面方程 (nx, ny, nz, d)，前三分量是单位向量
```

偏移步长恒为 12，因此第 k 条平面恰好指向第 k 个三角形的 3 个索引。
这张表是碰撞/裁剪用的，渲染时可以完全跳过——但它是**索引缓冲起点**的依据。

## 4. 索引缓冲

`三角数 × 3` 个 u32 顶点索引。校验方式：所有索引必须 `< 顶点数`，
且最大值通常正好等于 `顶点数 - 1`（ABAIRFIELD 为 9,623 / 9,624）。

## 5. 材质块

```
+0x00 着色器名（NUL 结尾 ASCII）      "BuildingsSoviet.fx" / "ObjectsAllied.fx"
      之后是 参数个数 个 u32，每个指向一条参数记录
参数记录（16 字节）：
+0x00 u32 参数名哈希                  0xA59096A6 = "DiffuseTexture"
+0x04 u32 名字长度                    14
+0x08 u32 名字在载荷中的偏移
+0x0C u32 通道序号                    1 = DiffuseTexture, 2 = NormalMap, …
```

实测参数顺序：`DiffuseTexture`、`NormalMap`、`SpecMap`、`DamagedTexture`、`EnvMult`
（载具另有 `AlphaTestEnable`）。参数名哈希可用 `stringhashes.xml` 反查。

## 6. 顶点区段头（28 字节）

```
+0x00 u32 顶点数        9,624
+0x04 u32 顶点步长      100 / 92 / 60
+0x08 u32 顶点缓冲偏移  209,728
+0x0C u32 未知          119
+0x10 u32 顶点声明偏移  1,172,128
+0x14 u32 声明条目数    25
+0x18 u32 骨骼表偏移    1,172,248
```

校验：`顶点缓冲偏移 + 顶点数 × 步长 == 顶点声明偏移`。

## 7. 顶点声明字符串

这是整个格式里最关键的一段，直接给出了每个属性的字节偏移和类型：

```
p0:00:3f32 p1:0C:3f32 n0:18:3f32 n1:24:3f32 c0:30:4u8n g0:34:3f32
b0:40:3f32 t0:4C:2f32 t1:54:2f32 i0:5C:4u8 w0:60:4u8n
```

格式为 `<名字>:<十六进制偏移>:<分量数><类型>[n]`，`n` 表示归一化。

| 名字 | 含义 | 用法 |
| --- | --- | --- |
| `p0` / `p1` | 位置 0 / 位置 1 | 双位置，蒙皮混合用；实测 `p0 == p1` 占 9,745/9,747 |
| `n0` / `n1` | 法线 0 / 法线 1 | 实测 `n0 == n1` 100% |
| `c0` | 顶点色 4×u8 | RA3 建筑全为 `255,255,255,0` |
| `g0` / `b0` | 切线 / 副切线（3f32） | `g0` 单位长度命中 9,664/9,747 |
| `t0` / `t1` | 纹理坐标 0 / 1 | `t1` 与 `t0` 不同，多半是光照图或第二套 UV |
| `i0` | 骨骼索引 4×u8 | **下标指向网格自带的骨骼表**（见 §7.1），不是骨架下标 |
| `w0` | 骨骼权重 4×u8 归一化 | 实测全部为 `(255,0,0,0)`，即单骨骼刚性绑定 |

因为声明是自描述的，解析器不需要为每种模型写死步长：把字符串拆成
`名字 → (偏移, 分量数, 类型)`，然后按 `p0 / n0 / t0` 取值即可。
`AUIFV_SKN.UPGRADE_DEFAULT_MISSILE` 就是靠这一点被正确解析的——它只有
`p0 n0 c0 g0 b0 t0`，没有 `p1/n1/t1/i0/w0`，步长也只有 60。

### 7.1 声明字符串后面的骨骼表

声明字符串的 NUL 之后**紧跟一张 u16 表**，长度由记录剩余字节推出：

```
decl_offset … decl_offset+len   "p0:00:3f32 … w0:60:4u8n"
decl_offset+len                 '\0'
decl_offset+len+1               表开始，每项 u16，数量 = (记录长度 − 表偏移) / 2
```

顶点的 `i0` 是**这张表的下标**，表里的值才是骨架骨骼下标：

| 记录 | 表 | 含义 |
| --- | --- | --- |
| `ABAIRFIELD_BLD_SKN` | `0,5,6,…,27`（24 项） | 跳过骨头 1~4，即四座带 ±90° 偏航的角楼 |
| `SBBARRACKS_SKN` | 8 项 | 非恒等 |
| `JBBARRACKS_SKN` | `0,1,…,8`（9 项） | 恒等 |
| `SBWARFACTORY_SKN` | 无（`skins=0`） | 该网格不带 `i0/w0` |

直接拿 `i0` 当骨架下标，机场那块十字停机坪会被第 4 根骨骼（pivot
`(-36.16, 51.29, 5.35)`、绕 Z 转 −90°）旋转，包围盒从
`(-59.7,-89.5,0)..(59.8,89.5,90.2)` 变成 `(-106,-89,-23)..(69,99,78)`——整块
停机坪甩到左边、整座机场塌成碎片。走表之后与头部包围盒逐位相同。

表存在但覆盖不了实际的 `i0` 值时（有些记录的尾部填的是别的东西），解析器
会丢弃它并退回直接下标，避免越界。

### 7.2 表从 4 字节边界开始，并由 u16 0 结尾（V17 修正）

上一节写的「紧跟 NUL」只对建筑成立。建筑的声明串长度刚好让表落在 4 字节
边界上，所以早期代码没暴露问题；**所有角色骨架都被这一条坑了**：

```
SovietAntiVehicleInfantry（磁暴步兵）
  decl_offset+len+1 = 184027   ← 奇数，读出来是 0, 256, 768, 1024 …
  (…+3) & ~3        = 184028   ← 对齐后是 0, 1, 3, 4, 5 … 21
```

错位一次之后，每个字都变成「高位字」，值全部 ≥ 256，旧的一致性检查（必须
≤ 255、必须单调）判它无效，于是退回直接下标。步兵的 `i0` 恰好是 1..20，与
骨架顺序差一位以上，蒙皮结果是一堆横飞的平面——设备上就是一团白色碎片。

第二条：表**以 u16 0 结尾**，这个 0 不属于表。原样读进来会被当成「值回退」，
又一次判无效。修法是先丢掉末尾的 0 再校验。

两条一起修完，`nativeModelPackMesh` 对步兵的烘焙结果从「塌成平板」变成
正常站姿，包围盒 `19.4 × 24.3 × 17.3`，设备上是可辨认的磁暴步兵（见
`docs/unit-infantry.png`）。

| 记录 | 对齐前首项 | 对齐后 | 含尾 0 丢掉后 |
| --- | --- | --- | --- |
| `SovietAntiVehicleInfantry_SKN` | 0, 256, 768 …（无效） | 0, 1, 3, 4 … 21 | 22 项，最大 21 ✓ |
| `JapanCommandoTech1_SKN` | 无效 | 0, 1, 2 … 32 | 34 项 ✓ |
| `AlliedWallSegmentPiece_SKN` | 无效 | 1, 2, 3 … 7 | 8 项 ✓ |
| `ABAIRFIELD_BLD_SKN` | 0, 5, 6 … 27（已对齐） | 同左 | 24 项 ✓ |

## 8. 坐标与蒙皮

- **Z 轴向上**。按法线的投影面积统计，顶面 25.6%、底面 23.6%、前后 16%、
  左右 9.5%，与「平板状建筑」完全一致；所有法线的外发判据
  `Σ dot(质心−中心, 法线) = +5290 > 0` 也成立。
- **带 `i0/w0` 的网格，顶点存在骨骼局部空间**：按骨骼分组后每组都是紧凑
  局部几何（机场的 9 组墙块局部包围盒同为 `(-25.9,-5.6,-0.1)..(25.9,5.6,30.1)`，
  是同一墙模块的副本）。装配用 `world[表[i0]]`，见
  `docs/W3D_HIERARCHY.md` §5。
- **不带 `i0/w0` 的网格**（`SBWARFACTORY`、`SBPOWERPLANT`、`JBBARRACKS` 等）
  顶点已在模型空间，只是整体有偏移（如 `SBPOWERPLANT` z 从 −22.8 起）；渲染
  时减去 z 下界即可落地，头部包围盒此时只统计骨架范围，不作基准。
- 头部包围盒对**蒙皮网格**是可靠基准（装配后逐位相同），对刚性网格不是。


## 9. 配套贴图

材质里的 `DiffuseTexture` 名字本身不在模型载荷内，但 `static.bin` 里有
1,001 条 `Texture:<名字>` 记录（类型哈希 `0x21E727DA`），载荷是
`[u32 0][u32 12][u32 dds_size]` + 标准 DDS：

```bash
native_probe payload <big> data\static.manifest data\static.bin \
    'Texture:ABAirfield' abairfield.dds
native_probe tex abairfield.dds abairfield.ppm
```

实测 `Texture:ABAirfield` = 512×512 DXT1、10 级 mip，解出的是盟军机场的
漫反射（金属板 + 鹰徽 + 黄色警示条）。`_NRM` 后缀是法线图，`_SPM` 是
规格化掩码（可能是 R 通道打包），`_SPM` 有时只有 32×32。

> 注意：`Texture:` 记录与模型记录**不共享命名空间**，模型名到贴图名的映射
> 在 `.w3x` 元数据里，目前尚未打通。预览时按前缀手工配对（`ABAIRFIELD_*` →
> `Texture:ABAirfield`）即可。

## 10. 复现

```bash
# 取出载荷
native_probe payload "…/StaticStream.big" 'data\static.manifest' 'data\static.bin' \
    'W3DMesh:ABAIRFIELD_BLD_SKN.NEWSKIN' abairfield.mesh

# 解析并导出 OBJ
native_probe mesh abairfield.mesh abairfield.obj

# 解贴图
native_probe payload … 'Texture:ABAirfield' abairfield.dds
native_probe tex abairfield.dds abairfield.ppm
```

设备端：`ModelViewerActivity` 接收 `--es meshpath … --es texpath …`，
由 `nativeMeshLoad()` 返回 `{float[] 顶点, int[] 索引, int[] 贴图尺寸, byte[] RGBA}`，
`ModelRenderer` 用一次带纹理的 Lambert pass 画出来。截图见
`docs/model-airfield.png` 与 `docs/model-ifv.png`。

## 7. W3DContainer：一个模型由哪些部件组成

`W3DMesh` 记录名是 `<容器名>.<子对象名>`，容器就是那个列表。577 条
`W3DContainer` 记录，都是：

```
+0   uint32  reserved = 0
+4   uint32  version  = 1
+8   uint32  count
+12  uint32  header_size = 16

count × 16 字节：
  +0   uint32  reserved = 0
  +4   uint32  子对象类型
  +8   uint32  名字偏移（相对记录起点）
  +12  uint32  子对象序号

名字区：每个名字 NUL 结尾，按 4 字节对齐补齐
```

`W3DContainer:ABAIRFIELD`（120 字节，4 个子对象）：

```
header (0, 1, 4, 16)
  (0, 12,  80, 2)   "NEWSKIN_FILL"
  (0,  7,  96, 3)   "NEWSKIN"
  (0,  7, 104, 4)   "OBBOX02"
  (0,  7, 112, 5)   "OBBOX01"
名字区 @80: "NEWSKIN_FILL\0\0\0\0" "NEWSKIN\0" "OBBOX02\0" "OBBOX01\0"
```

类型字段实测只有两个值：**12 = 网格**、**7 = 碰撞盒**。

这解释了 V7 看到的两份机场网格：

```
W3DContainer:ABAIRFIELD        → W3DMesh:ABAIRFIELD.NEWSKIN_FILL          1,172,296
W3DContainer:ABAIRFIELD_BLD_SKN → W3DMesh:ABAIRFIELD_BLD_SKN.NEWSKIN      1,187,300
```

同一栋建筑有两个变体：`NEWSKIN_FILL` 是静态填充版（无 `w0`，步长 72），
`_BLD_SKN.NEWSKIN` 是骨骼蒙皮版（有 `w0`，步长 100，28 骨骼）。选哪个由
`GameObject` 定义里的模型引用决定，和「建筑是否可被摧毁/有动画」相关。

> 类型值的语义目前只有两个样本，`12`/`7` 的对应关系是推断。要确认需要
> 再统计几条容器记录，把出现的类型值都枚举一遍。

复现：

```bash
native_probe payload <static.big> data/static.manifest data/static.bin \
    W3DContainer:ABAIRFIELD cont.raw
```
