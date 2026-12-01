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
