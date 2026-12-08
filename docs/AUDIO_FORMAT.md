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

**结论（2026-12-08 修正）**：上面这段"必须 mus.exe"只对 `StaticStream.big`
里的**这两个音乐块**成立，不要推广到音效。`EnglishAudio.big` 的 11,924 条
`.cdata` 亲手扫过一遍（`tools/audio_scan.py`），**7,288 条（61%）直接就是
§1 的 16 字节 `.mus` 头 + XAS 数据**，另有 2,480 条是 RefPack 包了一层、
解开仍然是同一个头——合计 **9,768 条（82%）可定位，全部是 codec 4
（XAS ADPCM），其中 9,228 条是 48 kHz 单声道**。剩下 2,156 条头不是 `.mus`
（`00 00 0b ..` 与少数解压后仍非 `.mus` 的），属待查变体，不影响主线。

```
plain .mus header (7288):   XAS-ADPCM 48000 Hz 6788 / 22050 Hz 253 / 44100 Hz 217 …
RefPack then .mus (2480):   XAS-ADPCM 48000 Hz 2440 / 44100 Hz  37 / 32000 Hz   3
unidentified (2156)
```

所以音频在移植里的状态不是"没工具做不了"，而是"**格式已通、只差 XAS
的 nibble 布局没定**"。旧结论"以占位符处理"作废。

## 3. 短音效（EnglishAudio.big）

条目名形如 `data\static\cdata\*.cdata`，同 §2 容器格式。RA3 音效量大
（数百条），全部解码超出本次逆向范围；规格同上。

## 4. 移植建议

- 音效：先做 PCM（codec 2）直通，ADPCM（4）/ EL31（5）后续再啃。
- 音乐：占位 BGM，格式规格已够写解码器。
- 规格来源：多媒体百科「EA SAGE Audio Files」+ 游侠网/PPM 论坛提取教程。

## 3. EnglishMovieAudio .snd —— SCHl 容器（2026-12-03 全量解析）

575 个 `.snd`（影片语音/音乐）全部解析成功：192,030 个 SCDl 帧。

```
+0x00  'SCHl' + u32LE 0x28        容器头（40 字节区）
+0x08  'GSTR' + u32LE 1          全局头块（24B 载荷：f32 参数流）
+0x28  'SCCl' + u32LE 12         分块列表（[u32 0x0202]['SCDl'][u32 首帧大小]）
+0x34  N × 'SCDl' + u32LE size   音频帧，size **含 8 字节头**，
                                  帧首尾相接平铺至文件尾
末尾    'SCEl' + u32LE 8          结束块
```

帧大小 17 种值：语音文件 ~2152/2180，音乐文件 ~6432/6516 交替
（ADPCM 帧大小交替是常态）。GSTR 载荷含 f32（增益/时长类参数）。
帧内音频编码未深究（影片语音，移植优先级低；结构已全通，
`tools/snd_chunks3.py` 可完整遍历任意 .snd）。

## 4. GlobalStream global.bin —— 全局玩法数据（2026-12-03 解码）

RefPack 解码后 2,255,048 字节、11,253 条记录、92 种类型
（manifest 同 static 四件套格式）。核心类型：

| 类型 | 条数 | 结构 |
| --- | --- | --- |
| `AudioEvent` | 5,234 | 音效事件表：f32 参数（增益 1.0/-0.15/2.0、0.85、1.0、300、3000、0.5）+ u32 id 流（3/2/134/8） |
| `Video` | 719 | 影片清单：f32（0.8、160.4）+ **影片文件名字符串**（如 `0BMJ…emmo`） |
| `AIStrategicStateDefinition` / `Name` | 704+704 | AI 战略状态定义 |
| `VideoEventList` | 690 | 影片事件列表 |
| `Multisound` | 451 | 多路混音定义 |
| `AITargetingHeuristic` | 397 | AI 瞄准启发式 |
| `HotKeySlot` | 325 | 热键绑定（含键名 ASCII） |
| `EvaEvent` | 314 | EVA 语音事件 |
| `ObjectCreationList` | 258 | 对象创建列表 |
| `PathMusicEvent` | 243 | 音乐路径事件（+4 哈希 0x018651bf） |
| `AIPersonalityDefinition` | 180 | AI 人格定义 |

locale cdata（7 个 8MB 流式块）= 本地化语音流，同 static cdata 规格。

## 5. 其余容器层确认（未深解，移植无阻塞）

- `art\terrain\scrap.shs`（526 KB）= **RefPack 包装的 OLE2 复合文档**
  （`d0 cf 11 e0 a1 b1 1a e1` magic）。地形贴图集索引；地形渲染已跑通，
  不必解 CFB 内部。
- `data\scripts\scripts.lua`（Misc.big）= **序列化 Lua 字节码**（非源码），
  含 `NAMED_KILL`/`RadiateUncontrollableFear`/`ObjectBroadcastEventToEnemies`
  等脚本函数符号——战役脚本逻辑的可读入口，但字节码需反编译器。
- `scriptevents.xml/xsd/xsx` = 脚本事件声明（XML，可直接读）。

## 6. 移植侧落地

格式解完之后的完整管线（解码 → 打包 → 路由 → 验证）见
[`AUDIO_SFX.md`](AUDIO_SFX.md)：XAS 的块布局（76 字节 / 128 样本）、
文件名哈希还原、`tools/sfx_pack.py` 的裁剪规则、`Sfx.java` 的角色名到
单位名映射，以及"每个类型|动作只打一行"的日志式验收方法。
