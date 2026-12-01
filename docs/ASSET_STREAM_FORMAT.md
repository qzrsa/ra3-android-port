# RA3 资产流格式（StaticStream / manifest / imp / cdata）

本文记录 `Data/*.big` 归档内部资产流的结构，全部结论均来自零售版
（中文版 1.12，`D:\Command and Conquer Red Alert 3`）的实际字节，可用
`tools/big_tool.py` 与 `native/native_probe.exe` 复现。

## 1. 归档层

`Data` 下 35 个归档，全部 `BIG4` 头：

```
char[4]  magic          'BIG4'
uint32LE archive_size
uint32BE entry_count
uint32BE index_size
```

索引项 `[uint32BE data_offset][uint32BE stored_size][cstring name]`，名字用
Windows 反斜杠。共 17,783 条。

## 2. 资产流的四件套

大归档把资产拆成四个同名文件（以 `StaticStream.big` 为例）：

| 条目 | 大小 | 内容 |
| --- | --- | --- |
| `data\static.bin` | 145,969,504（存放）→ 320,187,612（解码） | 资产字节池 |
| `data\static.imp` | 106,072 | 索引表，**未压缩** |
| `data\static.manifest` | 476,438 → 1,557,180 | 记录 + 名称表 |
| `data\static.relo` | 563,466 → 6,082,908 | 重定位/连接表 |

`static.bin`、`static.manifest`、`static.relo` 都是 RefPack：
`.bin` 用 `90 FB <u32BE size>` 宽头（见 `docs/REFPACK_TGA_FORMAT.md`），
`.manifest` / `.relo` 用 `10 FB <u24BE size>` 常规头。

```
manifest: 10 FB 17 C2 BC | ef 00 01 06 00 19 72 36 A0 ...
          ^^^^^^ ^^^^^^^^^
          10FB   size=0x17C2BC=1,557,180
```

三个流共用魔数 `0xA0367219`（`.bin` 的偏移 0、`.manifest` 解码后的偏移 4）。

## 3. `.manifest` 结构

解码后 1,557,180 字节：

```
0x000000  uint16 version = 0x0100
0x000002  uint16 = 6
0x000004  uint32 magic   = 0xA0367219
0x000008  ...            （首条 48 字节记录即头部）
0x000030  记录区开始，每条 48 字节
...
0x0D6A39  名称表开始（NUL 分隔，17,052 条）
0x17C2BC  文件结束
```

记录区 **48 字节 / 12 个 u32**，字段周期为 12（用重复常量的出现间隔可验证：

```
rec0  00060100 A0367219 5E3B5247 00002F07 1315ACD8 001555FC 00008598 0000040C 00049678 00000021 00078EB8 0002CBEB
rec1  3A6C5E8E 84AACED4 641AD32E C9308CF4 00000000 00000000 00000022 00000000 000002E8 00000008 00000000 00000001
rec2  3A6C5E8E 86BFF982 641AD32E 24CFDDEB 00000000 00000000 00000044 00000000 00000358 00000008 00000000 00000001
```

| 偏移 | 含义 |
| --- | --- |
| +0x00 | 资产**类型**哈希（同一段内恒定，如 `0x3A6C5E8E`） |
| +0x04 | 资产 **id** 哈希 |
| +0x08 | **容器/bundle** 哈希（与 cdata 名第 2 段一致） |
| +0x0C | 资产**数据**哈希 |
| +0x10, +0x14 | 0 |
| +0x18 | 名称表中的**累计结束偏移**（全局递增） |
| +0x1C | 0 |
| +0x20 | 记录长度（0x2E8 / 0x358 / 0x320 …） |
| +0x24 | 8（元素尺寸） |
| +0x28 | 0 |
| +0x2C | 1 |

`+0x18` 的差值正好等于上一条名字长度 + 1，实测：

```
34  -> "ArmorTemplate:A01_CoastalGunArmor"     (33 + NUL)
68  -> "ArmorTemplate:A06_FiringBaseArmor"
105 -> "ArmorTemplate:A07_JapanRobotLabArmor"  (36 + NUL)
148 -> "ArmorTemplate:A08_AlliedScoutInfantryArmor"
```

名称表可整块字符串扫描得到，**共 17,052 条**，其中：

- `.xml` 2,738
- `.w3x` 2,274（单位/建筑模型）
- `art:` 前缀 3,156

> 尚未解决：名称表起始 9 字节（`... 03 60 61 59 01 "audio.manifest"`）里有一个
> 游离字节，导致 `+0x18` 与字符串扫描得到的累计偏移差 2 字节。这是目前
> 记录 ↔ 名称自动对齐的唯一障碍，模型名反查因此还未打通。

## 4. `.imp` 索引表

未压缩，106,072 字节：

```
0x00  uint32 0xA0367219        魔数（与 .bin 相同）
0x04  uint32 0x0000004C        未知（不是条目数）
0x08  13258 × { uint32 a, uint32 b }
```

`a == 0xFFFFFFFF` 出现 4,374 次，其余为 0x10 / 0x18 / 0x20 …（8 字节递增）；
`b` 的分布为 `0xFFFFFFFF` ×3862、4、16、12、28、20、44、176 …

既不是 `(offset,size)` 也不是 `(hash,value)`，更像是 13,258 个哈希桶的头指针
+ 记录长度（`0xFFFFFFFF` 为空桶）。表长 13,258 与 manifest 记录数（18,303）
不一致，因此它并非与记录一一对应。

## 5. `.cdata` 块

`data\static\cdata\` 下 116 个文件，命名为

```
<类型哈希>.<bundle 哈希>.<part 哈希>.<data 哈希>.cdata
```

类型哈希可用 `WBStringHashes_12.big` 里的名称表反查：

| 哈希 | 字符串 | 内容 |
| --- | --- | --- |
| `0x9312B9AC` | `OnDemandTexture` | 预编译 DDS 纹理，114 块 |
| `0xA70BC1D6` | `PathMusicTrack` | 音频流，2 块（1,052,160 / 241,651,072） |
| `0x2D97C0CA` | `Track` | — |

纹理块头部 16 字节后直接是裸 DDS：

```
AC B9 12 93 | 73 15 45 06 | DE 8E 48 F8 | CB 20 F2 01 | 88 00 40 00 ...
类型哈希        data 哈希      bundle 哈希    part 哈希
                                                  44 44 53 20 = "DDS "
```

每个块是 4 MiB + 176 字节或 1 MiB + 176 字节的定长分片，说明这是"按需上传
GPU"的纹理分裂缓存，不是模型载体。

**结论：`.w3x` 模型不在 cdata 里，只存在于 `static.bin` 的原始字节池中。**

## 6. `WBStringHashes_12.big`

13 个条目，其中 `data\stringhashes.xml`（4,308,927 字节）直接给出
**60,792 条 `Text → Hash` 对照**：

```xml
<AssetDeclaration xmlns="uri:ea.com:eala:asset">
  <StringHashTable Version="300273510" id="StringHashBin_INSTANCEID">
    <StringAndHash Hash="19879" Text="GUPitbu_VoiDieb" />
```

用途：把任何 32 位哈希反查成可读名字（cdata 类型、manifest 类型段等）。

> 前向函数尚未破解：标准 CRC32、无反射 CRC32（poly 0x04C11DB7）、FNV-1a、
> djb2、sdbm 及 `mul×33/31/37/131/65599` 一族在大小写、初值 0/5381/0x811C9DC5/
> 0xFFFFFFFF 下全部不匹配 `OnDemandTexture → 0x9312B9AC`。要计算
> `art:xxx.w3x` 的哈希仍需从 `ra3_1.12.game` 里定位哈希函数。

## 7. 复现命令

```bash
# 归档清单 / 条目
python tools/big_tool.py list "/d/Command and Conquer Red Alert 3/Data/StaticStream.big"

# 解压任意流并校验
native/native_probe.exe stream <big> 'data\static.manifest' out.raw

# 对象类型直方图（本次 V6 用它定出 125 种对象词表）
native/native_probe.exe types <mapbig> <map entry>
```

实测数据：

```
entry=data\static.manifest stored=476438
refpack wide=0 declared=1557180 decoded=1557180 crc32=96fa9330
entry=data\static.relo     stored=563466
refpack wide=0 declared=6082908 decoded=6082908 crc32=6cd77951
```

## 8. 记录区与名称表对齐（已打通）

V6 记录的「记录 ↔ 名称对齐还差 1–2 字节」在本轮解决。做法是**搜索名称表基准**：
记录的 `+0x18` 是名称的累计结束偏移，正确基准 `B` 会让每个偏移都落在那条名字
后面的 `NUL` 上，得分几乎是二值的（正确基准 3000/3000，其他位置约 200/3000）。
`native_probe` 用 64 个样本粗扫整段后半区、再用全部样本在 ±24 内精修。

```
static.manifest   name_base=878616  names=17052  records=12039  records_end=0x8d180
static_l.manifest name_base=875817  names=17016  records=12004  records_end=0x8caf0
static_m.manifest name_base=876393  names=17025  records=12012  records_end=0x8cc70
```

每条名字的文本起点是「上一条的结束偏移 + 1」（结束偏移指向 NUL），第一条约从
`B+1` 开始。

## 9. 资产在 `.bin` 里首尾相接（关键结论）

`+0x20` 是这条记录的**资产字节数**，`.bin` 去掉开头 4 字节流头之后就是所有记录
的数据按记录顺序直接拼接。两个独立流都对上了：

| 流 | `sum(+0x20)` | `.bin` 解码长度 | 差 |
| --- | --- | --- | --- |
| `static.bin` | 320,187,608 | 320,187,612 | 4 |
| `worldbuilder.bin` | 1,308,421,700 | 1,308,421,704 | 4 |

**因此偏移是隐式的累加和，不需要 `.imp` 参与定位。** 这也解释了 `.imp` 里既不是
偏移也不是尺寸的两列数据 —— 它服务于别的用途。

## 10. 类型哈希 → 资产种类

用 `stringhashes.xml` 反查记录区出现的类型哈希：

| 类型哈希 | 名称 | static.bin 占用 |
| --- | --- | --- |
| `0xC2B1A262` | **W3DMesh** | **154,648,380 字节（48%）** |
| `0x21E727DA` | Texture | 128,628,368 |
| `0x3A6C5E8E` | ArmorTemplate | — |
| `0x9312B9AC` | OnDemandTexture | 114 条，与 114 个 cdata 分块一一对应 |
| `0xA70BC1D6` | PathMusicTrack | 2 条，与 2 个 cdata 分块一一对应 |
| `0xB5AD65F8` | ButtonSingleStateData | — |
| `0x7D464170` | LogicCommand | — |
| `0x732477A0` | JoypadCommandBarTemplate | — |

`OnDemandTexture` / `PathMusicTrack` 的条数与 cdata 分块数完全一致，而且记录的
`container_hash` / `data_hash` 就是 cdata 文件名的第 2、4 段（实测
`container=0xf8488ede`、`data=0xe77af016` ↔ `9312b9ac.f8488ede.188dfe39.e77af016.cdata`）。

名称表里的 `.w3x`（2,274 条）只是**声明**，真正落地的是
`W3DMesh:<名称>.<部件>` 记录，例如：

```
W3DMesh:ABAIRFIELD_BLD_SKN.NEWSKIN          1,187,300 字节
W3DMesh:JBBASEDEFENSEADVANCED_SKN.NEWSKIN   1,184,472
W3DMesh:ABAIRFIELD.NEWSKIN_FILL             1,172,296
```

全库 35 个归档里**没有任何** `.w3x` 实体条目，这也印证了模型只以 `W3DMesh`
记录形式存在于 `.bin` 中。

## 11. `payload` 命令与 W3DMesh 头部

```bash
native/native_probe.exe payload <big> <manifest-entry> <bin-entry> <记录名> [out.raw]
```

实测：

```
record=W3DMesh:ABAIRFIELD_BLD_SKN.NEWSKIN type=0xc2b1a262
       bin_offset=155171364 size=1187300 bin_size=320187612
crc32=efe69aff
```

载荷前 64 字节是头部，已确认字段：

```
0x00 u32    0
0x04 u32    0x33DB0 = 212,400
0x08 u32    1
0x0C float6 包围盒 min(-59.684, -89.514, -0.033) max(59.832, 89.514, 90.163)
0x24 float  109.562          半径
0x28 float  6.399
0x2C float  2.608
0x30 float  2.638
0x34 u32    0x1704 = 5,892
0x38 u32    0x60   = 96
0x3C u32    0x12   = 18
```

紧随其后的是一张 24 字节记录表（`[u32 3][u32 递增 12 的偏移][float4]`，float4 的
前三项是单位向量），表中的偏移从 `0x228C0` 起每次 +12。实体几何从载荷偏移
约 108,136 处开始出现连续的世界坐标浮点三元组（约 8,672 个顶点），说明顶点缓冲
在头表之后、与索引/面数据分区存放。

几何解析尚未完成，但取数链路已经闭合：**名称 → 记录 → 隐式偏移 → 载荷 → 顶点区**。

## 12. 名称表首位空串导致的整体错位（V8 修正）

V7 记录的「名称表起始有 1 字节游离数据导致整体偏移差 2 字节」在 V8 收口了：
**名称表的第一个条目是空串**。`name_base` 指向的那个字节本身就是 `NUL`，
所以 `names[0] == ""`，记录 k 的真实名字是 `names[k + 1]`。

判定用的是硬计数，不是启发式：

```
Texture 类型记录在 156..1427（共 1,001 条）
"Texture:" 开头的名称在 157..1428（共 1,001 条）
```

两边差 1、数量相等。把名称查找改成 `names[k + 1]` 之后，用
「名称前缀 → 记录类型」的多数投票做校验：

| 名称索引 | 前缀/类型不一致 | 空名字 |
| --- | --- | --- |
| `names[k]`（V7 做法） | 65 / 12,039 = 99.5% | 1 |
| `names[k + 1]`（V8） | **0 / 12,039 = 100.0%** | 0 |

一致性到 100% 之后，`Texture:ABAirfield` 解出的才是盟军机场的漫反射，
`Texture:ABAirfield_NRM` 才是法线图——修之前两者正好错开一条。

> 内容层面的旁证：按后缀统计「蓝通道减红通道」均值，法线图应当显著偏蓝。
> 位移为 0 时 `_NRM` 组是 −61（偏红），修正后是 **+122**（偏蓝），
> 而 base 组从 +32 落到 +7（中性），符合「base 是漫反射」的预期。

修正只影响**名字**，不影响偏移：`.bin` 里资产按记录顺序首尾相接的结论
（第 9 节）不受影响，`payload` 命令的 `bin_offset` 计算结果也与修正前一致。

## 13. 地形高度与水面高度的编码（V10）

`HeightMapData` 是 u16 数组，但**它不是在归一化的 0..1 上取值，也不是世界单位**。
它和 `GlobalWaterSettings` 的世界高度之间有固定换算。

### 13.1 两套单位

| 量 | 在哪 | tutorial 实测 |
| --- | --- | --- |
| 地形高度 | `HeightMapData`，u16 | 5,367..6,435 |
| 水面高度 | `GlobalWaterSettings` +4，float | 200.0 |

V7..V9 把两者当同一基准比较（`waterHeight <= min` 直接 return），结果水面
永远不生成。

### 13.2 换算：u16 = 世界高度 × 32

两个锚点把系数钉死：

```
陆地平台 = 6,400（55,777 格里的绝大多数量在这个值上，p25..p90 全等于 6400）
水面高度 = 200.0
6,400 / 200 = 32
```

即 `world = u16 / 32`，`u16 = world × 32`。水面 200 → u16 **6,400**，
正好是陆地平台高度：SAGE 用「地形低于水面才出水」的判据，等于时算干燥，
所以这张图的码头地面与海面齐平。

垂直方向 1 格 = 8 世界单位（见 13.4），于是一个 u16 单位 = 1/256 格。

### 13.3 港池海床是一个常数填充

低半区 17,073 格里 **16,684 格的 u16 恰好是 5,376**（97.7%），其余 389 格是
5,803..6,141 的海岸坡。也就是说灌水区不是真实海床地形，而是被填成一个平面。
台坎 `6,400 − 5,376 = 1,024` 就是这个港池边的落差，正好 **4 格**。

V9 之前把 `min..max`（5,367..6,435）线性归一化到 `HEIGHT_SCALE = 0.30`，
于是这 4 格落差被画成 0.288 渲染单位 ≈ **34 格**——就是那道「幕墙」。

### 13.4 世界水平尺度

`ObjectsList` 的 2,156 个对象坐标范围 `x −129.2..2,004.6`、`y −328.5..2,689.3`，
对 235×310 的地图即 **8.53 / 8.68 世界单位每格**，取 **8** 为格宽。
W3DMesh 的模型尺度与此一致（盟军机场 96×141 单位 ≈ 9.6×14.1 格，模型比例
`modelScale = cell / 10` 在场景里贴合）。

> 这两条（`HEIGHT_UNIT = 32`、`CELL_WORLD = 8`）目前只有 tutorial 一张图作证。
> 系数本身是自洽的（水面、台坎、整体起伏同时对上），但还需要第二张带水面的
> 地图交叉验证，已在 README 的「已知缺口」里列出。

### 13.5 渲染侧

`TerrainRenderer` 不再按值域归一化，改为**地图尺寸无关的绝对比例**：

```java
heightScale = (2 / max(w, ht)) / (CELL_WORLD * HEIGHT_UNIT) * HEIGHT_EXAGGERATION;
y = elevation * heightScale - 0.25f;
```

`HEIGHT_EXAGGERATION = 2.0` 是纯观感参数（真实起伏 4 格对 300 格宽的地图
在轨道相机下太平），与数据无关。水面平面放在 `mapY(level) - 0.001f`，
略低于陆地表面，靠深度测试让同等高度的地面遮住它，避免 0.62 alpha 的
水面与地面 Z 冲突。
