# RA3 纹理条目格式：RefPack + TGA

## 结论

`Terrain.big` 中 `art\terrain\*.tga` 条目并非损坏或非标准 TGA，而是 **EA RefPack（`10 FB`）LZ77 压缩流包裹的标准 TGA**。此前"头部 `10 fb 04 00 ...`、cmap=0xfb、type=4"的探测结果，读到的其实是压缩头，不是图像头。

## RefPack 头

### 变体 A：`10 FB`（.big 内的纹理条目）



| 偏移 | 字节 | 含义 |
| --- | --- | --- |
| 0 | `10` | flags：bit0=0（无压缩长度字段）、bit7=0（3 字节长度） |
| 1 | `fb` | RefPack 签名 |
| 2..4 | 3 字节大端 | 解压后总字节数 |

命令流自偏移 5 开始，四种"字面量 + 回指"命令加一种结束命令（`0xFC..0xFF`）。长度/距离字段按 EA FB10 规范解码；回指允许重叠（逐字节复制）。

## 解压后 TGA

对 `bb_dirt01.tga` 与 `dirt_romania01.tga` 实测：

- 头 18 字节 + 像素 + 尾 26 字节，合计 `262188`。
- 像素 `256 × 256 × 4 = 262144`，`18 + 262144 + 26 = 262188`，与 RefPack 声明长度精确一致。
- TGA 字段：type=2（未压缩 truecolor）、cmap=0、256×256、32 bpp、descriptor=8（alpha 8 位、bottom-left 原点）。
- 尾部含完整 `TRUEVISION-XFILE.\x00` 标记。
- 像素为 BGRA，解码为 top-left 原点 RGBA8888（按 descriptor bit5 翻转行序）。

## 交叉校验

| 样本 | 压缩字节 | 解压字节 | RGBA CRC32（PC C++ = Python = 手机 ARM） |
| --- | --- | --- | --- |
| `bb_dirt01.tga` | 259701 | 262188 | `94cf7696` |
| `dirt_romania01.tga` | 233582 | 262188 | `b12ce5ba` |

## 可复现命令

```bash
native/native_probe.exe unpack <tga-file>
native/native_probe.exe decode <tga-file>
native/native_probe.exe bigtex "D:/Command and Conquer Red Alert 3/Data/Terrain.big" 'art\terrain\bb_dirt01.tga'
```

对手机：安装 APK 后以 `--ez nativecheck true` 启动并加载 `Terrain.big`，logcat 中出现
`native texture: native texture 256x256 packed=259701 decoded=262188 rgba_crc32=94cf7696 MATCH`。


### 变体 B：`90 FB` + 32 位长度（大型资产流）

`data\static.bin`、`data\global.*.bin` 这类「资产流」使用第二种头：

```
90 FB            magic
u32 BE           decompressedSize（4 字节，不是 3 字节）
命令流           从偏移 6 开始，命令编码与变体 A 完全相同
```

实测 `StaticStream.big` 的 `data\static.bin`：stored 145,969,504 → 解压 320,187,612 字节，
长度与声明值完全吻合，CRC32 `04f665a5`。`native_probe stream <big> <entry> [out.bin]`
可直接解出并落盘。
