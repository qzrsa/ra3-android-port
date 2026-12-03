# 35 个归档的全景与各归档内格式（2026-12-03 全量扫描）

`tools/scan_archives.py` 输出。全部 BIG4 头（`docs/BIG4_FORMAT.md`）。
路径根 `D:\Command and Conquer Red Alert 3\Data`。

## 1. 归档清单与作用

| 归档 | 条目 | 内容 | 内格式 |
| --- | --- | --- | --- |
| `StaticStream.big` | 128 | 静态资产主库（模型/对象/武器/UI/音乐） | static 四件套 ×3（static/static_l/static_m）+ 116 cdata |
| `EnglishAudio.big` | 11,924 | **音效库** | audio 四件套 + 11,920 `.cdata`（EA SAGE 头，见下） |
| `EnglishMovieAudio.big` | 575 | 影片音频 | 575 `.snd`（`SCHl`+`GSTR` 容器） |
| `Terrain.big` | 744 | 地形贴图 | 743 `.tga`（ diffuse + `_nrm` 法线对）+ `scrap.shs` |
| `Apt.big` | 748 | 战役简报 UI | 187 × (bin/imp/manifest/relo)（aptui 四件套） |
| `Maps*.big`（8 个） | 45–388 | 地图 | `.map`（EAR/CkMp）+ 四件套 + mapmetadata + `.tga` 缩略图 + `.scb` |
| `Libraries.big` | 29 | **玩法脚本地图** | 9 `.map`（EAR/CkMp 脚本地图）+ map.xml/overrides.xml（WB 工程文件）+ `.tga` |
| `Shaders.big` | 218 | 编译 shader | 124 `.dep` + 89 `.fxo` + 5 `.scrapeo` |
| `Misc.big` | 441 | 杂项 | 410 编译 shader、6 ttf 字体、4 max/w3d（WB 插件）、scripts XML |
| `Core5–12.big`（8 个） | 15–210 | 分卷静态流 | global/static/stringhashes/aptui 四件套 + version；Core11 含 78 地形 tga、Core12 含编译 shader |
| `English.big` / `Lang-ChineseT11.big` | 1 | 英文/中文串 | `gamestrings.csf` |
| `ChineseT.big` / `scfontpack.big` | 14 | 中文包 | csf + locale 四件套（7 cdata）+ 2 ttf |
| `GlobalStream.big` | 15 | 全局流式资产 | global 四件套 + locale（7 cdata） |
| `WBData/WBData_12/WBGlobal_12/WBStatic_12/WBStringHashes_12.big` | 4–13 | WorldBuilder 编辑器数据 | worldbuilder/global/static/stringhashes 四件套 + stringhashes_l |
| `Libraries.big` 之外 `s01_local.big` | 1 | 本地地图 | 1 `.map` |

## 2. EnglishAudio.big：音效本体是标准 EA SAGE `.mus`

11,920 个 `.cdata` 实测头（3/4 样本）：

```
byte 0    codec = 4（XAS ADPCM）
byte 1    (通道数-1)×4 = 0 → 单声道
bytes 2-3 采样率 = 0xBB80 = 48000（大端 u16）
bytes 4-7 总样本数（BE u32）
bytes 8-11 文件大小（BE u32，实测与条目大小精确一致）
bytes 12-15 总样本数（重复）
```

第 4 个样本头不同（`0000 0b02 …`），疑似另一子格式或流式变体，未深究。
**结论：音效可解码**（XAS ADPCM codec 4，需 ealayer3；与我们移植的
占位音效方案兼容——格式规格已完整记录）。

`audio.bin`（871 KB 解码）是 AudioFile 描述符池：每条 72–76 字节
`u32 0, u32 头长(40/38), u32 32, u32 数据偏移(指向拼接池), u32 48000, u32 0, u32 0, u32 1`。
manifest 11,919 条 `AudioFile:<名>`，名字带 `a/b/c` 后缀 = 方位变体
（`ABAirFi_diea` = 机场死亡音 a 位）。

## 3. 战役简报（Apt.big）

187 个 `aptui\aXX_global_briefing` / `aXX_objective_briefing` 四件套，
与 static 同格式（manifest 48B 记录 + bin 载荷池）。载荷是 UI 布局
（按钮/文本/背景），字段级解析对移植无用（我们自建 UI），结构同
`docs/ASSET_STREAM_FORMAT.md`。

## 4. 地形贴图（Terrain.big / Core11.big）

`art\terrain\bb_*.tga` diffuse + `bb_*_nrm.tga` 法线成对，
RefPack 压缩的**自定义 TGA 封装**（`docs/REFPACK_TGA_FORMAT.md`：
`10 FB` 头 + 标准 TGA 字段被改写过）。地形渲染可直接取 diffuse。

## 5. 玩法脚本地图（Libraries.big）

9 个 `.map`（`lib_power_restrictions` / `lib_object_lists` /
`lib_camp_restrictions*` 等）是**EAR/CkMp 地图**（同 `Maps*.big` 的 .map），
chunk 名含 `BuildList`、`ScriptAction`、`CONDITION_TRUE`、`Players`、
`Team`、`Library`、`aiOptions` 等——AI 与游戏规则以地图脚本形式存在。
旁边的 `.tga` 是地图缩略图。`map.xml`/`overrides.xml` 是 WorldBuilder
工程文件（RefPack 压缩 XML，明文可读，引用 `DATA:static.xml` 等模块）。

## 6. 其他小格式

| 格式 | 位置 | 结构 |
| --- | --- | --- |
| `.snd` | EnglishMovieAudio | `SCHl` + u32 + `GSTR` 魔数链（影片音频容器，未解） |
| `scrap.shs` | Terrain.big | RefPack + OLE2 复合文档头（`e1d0cf11…`，scrapbook） |
| `.fxo`/`.dep`/`.scrapeo` | Shaders/Misc/Core12 | 编译 shader（未解，GLES 移植不需要） |
| `.scb` | MapsCampaign | 未解（3 条） |
| `.max`/`.w3d` | Misc/WBData | WorldBuilder 插件与 3ds Max 导出（4 条） |
| `stringhashes` | WBStringHashes_12 | 哈希表四件套 + `_l` 变体（已有 XML 导出） |
