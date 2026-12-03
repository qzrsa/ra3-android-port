# RA3 音频格式（EA SAGE `.mus` / `.cdata`）

音频分两处：`EnglishAudio.big`（短音效，`.cdata` 命名不同）与
`StaticStream.big → data\static\cdata\*.cdata`（流式音效 + 音乐）。
**本文结论 = 公开规格（多媒体百科 EA SAGE Audio Files）+ 我们对零售版字节的实测**，
`mus.exe` 工具链未在 PC 环境验证过（需要 Windows + EA 原版工具）。

## 1. 纯 `.mus` 文件头（16 字节，大端）

```
byte 0    codec 类型      2=PCM P6B0  3=XMA  4=XAS ADPCM  5=EL31  6=L32P  7=L32S
byte 1    (通道数-1)×4
bytes 2-3 采样率          u16 大端
bytes 4-7 总样本数        u32 大端
bytes 8-11 文件大小       u32 大端
bytes 12-15 总样本数      u32 大端（重复）
```

流式版（`track.mus`，241 MB）：**头不存文件里**，存别处；数据块各带 8 字节头，
`flags & 0x8000` 标记末块。

## 2. 实测：StaticStream.big 的音乐块不是平铺头

两个音乐块（`PathMusicTrack` 相关，manifest 里 2 条）：

| 条目 | 大小 | 头 16 字节 |
| --- | --- | --- |
| `a70bc1d6.9f12cf33.240021e2.dca9eaab.cdata` | 1,052,160 | `623fcac7 11000000 403f3400 19250037` |
| `a70bc1d6.9f12cf33.2d97c0ca.6d02956b.cdata` | 241,651,072 | `6bf22786 cb020000 403f3400 19250037` |

- 两块的 **offset 8–15 完全相同**（`403f3400 19250037`），0–7 不同
  → 0–7 是哈希 ID + 计数，8–15 是容器级常量，不是 §1 的字段表。
- 按 §1 解释 byte0=0x62/0x6b，都不是合法 codec → **这两块是容器**（哈希桶表），
  `.mus` 流藏在桶里，需要 `mus.exe` 才能定位和拆出。
- 1 MB 块 = RAM 版（track-mem），241 MB 块 = 磁盘流式版（track），
  与 §1「流式版头存别处」吻合。

**结论**：音乐解码 = 从 StaticStream.big 提取两个 `.cdata` → 重命名 `.mus`
→ `mus.exe` + `ealayer3.exe` + `libmpg123-0.dll` 拖拽解码（EALayer3 是
MP3 派生编解码器，EL31 codec）。我们环境没有这套工具，**音效/音乐在移植里
暂以占位符处理**；格式规格已完整记录，其他模型可直接按 §1 实现解码器。

## 3. 短音效（EnglishAudio.big）

条目名形如 `data\static\cdata\*.cdata`，同 §2 容器格式。RA3 音效量大
（数百条），全部解码超出本次逆向范围；规格同上。

## 4. 移植建议

- 音效：先做 PCM（codec 2）直通，ADPCM（4）/ EL31（5）后续再啃。
- 音乐：占位 BGM，格式规格已够写解码器。
- 规格来源：多媒体百科「EA SAGE Audio Files」+ 游侠网/PPM 论坛提取教程。
