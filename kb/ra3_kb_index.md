# RA3 逆向知识库索引（供其他模型调用）

**机器可读版**：`kb/ra3_kb.json`（16 KB，一个文件含全部格式规格、已知键哈希、
统计与阴性结论）。人类可读版按主题分文档，本文是总索引。

数据源：零售版《红色警戒3》中文版 1.12（`D:\Command and Conquer Red Alert 3\Data`），
全部结论来自实际字节，可用 `tools/` 复现。

## 一分钟速览

- 35 个 `BIG4` 归档、17,783 条目；大归档资产拆成 `.bin/.manifest/.imp/.relo` 四件套
- `static.bin`（RefPack 解码后 320 MB）装全部资产定义：12,039 条记录、151 种类型
- 4,505 条是几何/动画（W3DMesh 1,554 / W3DAnimation 1,572 / W3DHierarchy 559 / W3DContainer 577 / W3DCollisionBox 566）
- 505 条 GameObject（单位/建筑定义）、334 条 WeaponTemplate、154 条 ArmorTemplate
- 10,484 条 CSF 游戏字符串（中文已解，导出在 `kb_csf_strings.tsv`）
- EnglishAudio.big：11,920 个 `.cdata` 实测为标准 EA SAGE `.mus`（codec 4 XAS ADPCM，48kHz 单声道，可解码）
- EnglishMovieAudio.big：575 个 `.snd` = SCHl 容器（GSTR 头 + SCCl 列表 + SCDl 帧，帧大小含头，192,030 帧全量解析）
- GlobalStream global.bin：11,253 条全局数据（AudioEvent 5,234 / Video 719 / AI 战略状态 704 / 热键 325）

## 格式规格（按调用频率排序）

| 主题 | 文档 | 一句话 |
| --- | --- | --- |
| 归档全景 | `docs/ARCHIVE_MAP.md` | 35 归档全量扫描：内容/内格式/条目数 |
| 归档 | `docs/BIG4_FORMAT.md` | BIG4 头 + BE 索引项，反斜杠名字 |
| 资产流 | `docs/ASSET_STREAM_FORMAT.md` | manifest 48B 记录 + 名称表（真名在 names[k+1]） |
| 压缩 | `docs/REFPACK_TGA_FORMAT.md` | RefPack 两种头；TGA 自定义封装 |
| 网格 | `docs/W3D_MESH_FORMAT.md` | 96B 容器 + 平面表 + 顶点（步长可变量） |
| 骨骼 | `docs/W3D_HIERARCHY.md` | 骨骼层级 + 绑定姿态 |
| 动画 | `docs/W3D_ANIMATION.md` | 24B 头 + 块表；标量通道 tag 0x60d8cf69 已对账 |
| 对象定义 | `docs/OBJECT_DEFS.md` | GameObject：127 槽 12B 根表 + 值堆 |
| 战斗 | `docs/COMBAT.md` | WeaponTemplate 105 槽 + nugget 区；ArmorTemplate 8B |
| 字符串 | `docs/CSF_STRINGS.md` | CSF：长度数 16 位字、每 u16 异或 0xFFFF |
| 音频 | `docs/AUDIO_FORMAT.md` | .mus 16B 大端头（codec 2–7）；.snd SCHl 容器；global.bin 全局数据 |
| 其他载荷 | `docs/PAYLOAD_TYPES.md` | 通用容器格式；151 类型探测结论 |
| 逆向日志 | `docs/REVERSE_LOG.md` | 全部调查过程（含哈希调查的阴性路径） |

## 已知键哈希（不要重新猜）

```
GameObject  MaxHealth   0x39BC62CF  f32
GameObject  BuildCost    0x5011B1A4  i32
GameObject  BuildTime    0xCA4CE4C8  f32（苏军建筑=0，运行时计算）
Weapon      Damage       0x7C33E4E9  f32
Weapon      DamageRadius 0x1182EA06  f32
Weapon      DamageType   0x46486FF1  u32 id
type tags   int32=0x763177A4  float32=0x645864F3
```

## 阴性结论（省得其他模型重试）

1. **SAGE 哈希函数已关闭（阴性）**：60,792 组已知对 × 主流算法族
   （FNV-1/1a 含种子求解、djb2、java31、sdbm、crc32、murmur3 种子扫描、
   xxhash32、loselose、SuperFastHash、Jenkins），编码变体（UTF-8/16、大小写、
   NUL/长度前缀/反转/mangled），代数结构（同长种子抵消线性解、比值测试、
   指数探针、终结器反解），二进制定位（.text 全扫 161 个 imul 常数、
   202 个乘法哈希候选函数逐个复核），社区源码交叉验证（RA3SDK-U/Ra3.Tools/XCC
   均无实现）——**全部零命中**。二进制里 0x16e1e0 的标准 FNV-1a 与 XML 哈希
   不匹配；manifest 暴露哈希表由 EA 离线工具 CnC3PipelineTools 生成，
   很可能是另一套函数。**结论：别重试任何主流族；要新哈希就从 stringhashes.bin
   表里取，或用调试器调运行时函数，或当不透明 id 处理。**
2. **苏军工期不是隐藏字段**：数据里就是 0（起重机+队列运行时算）。
3. **音乐 .cdata 不是平铺 .mus**：哈希桶容器，需 mus.exe+ealayer3 工具链。
4. **0x8a4580 名字表是异常处理机制**：不是哈希表，死路。
5. **ra3_1.12.game 无法独立启动**（err 121，需 RA3.exe 交互式启动器），
   动态调试路被阻断，别再试独立启动。

## 可复用工具（tools/）

- `big_tool.py` — 列/提取任意 .big
- `scan_archives.py` — 35 归档全景扫描
- `payload_probe.py <Type>` — 探测任意 static.bin 载荷结构（`--list-types` 列全类型）
- `object_defs.py` — GameObject 解析（`--csv` 全量导出、`--dump <名>` 单对象）
- `weapon_slots.py` / `power_defs.py` / `veteran_defs.py` — 武器/技能/经验模板
- `csf.py` — CSF 解码
- `hash_*.py`（20 个脚本）— 哈希函数穷尽调查（全部阴性，见 negative_results[0]）
- `build_kb.py` — 重新生成本 JSON（数据变了跑一次即可）

## 移植工程现状（ra3-android-port）

Android 侧已跑通：资产层（BIG/RefPack/TGA/网格/骨骼/动画/对象定义/武器/装甲/
字符串/音频头规格）、渲染层（GLES 模型+地形+HUD）、玩法层（生产/战斗/电力/经验/技能/
小地图交互/存档）。测试机 `192.168.11.111:5555`。详见 `docs/REVERSE_LOG.md`
与 git 历史（V1–V69）。
