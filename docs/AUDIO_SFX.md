# 音效管线（XAS 解码 → 打包 → 路由 → 验证）

2026-12-08 落地。此前移植**没有任何音频**；现在开火、选中、死亡、建筑倒塌
全部出声，语音是零售原声。本文记录四段各自的可复现做法与踩过的坑。

## 1. 解码：XAS ADPCM 是 76 字节 / 128 样本

`EnglishAudio.big` 里 82% 的条目是 §1 的 16 字节 `.mus` 头 + XAS 数据
（`tools/audio_scan.py` 统计）。块布局以 ffmpeg `adpcm.c` 的
`ADPCM_EA_XAS` 分支为准，实测完全吻合：

```
块 = 76 字节 = 16 字节头 + 60 字节数据 = 128 样本
头   4 组 × 4 字节：(u16 a, u16 b)
       a & 0xF  = 系数索引 0..3（EA 表 (0,0) (240,0) (460,-208) (392,-220)）
       b & 0xF  = 尾数右移位数，shift = 20 - (b & 0xF)
       a & 0xFFF0 >> 4 / b & 0xFFF0 >> 4 = 该组前两个样本
数据 60 字节 = 4 组 × 30 个 nibble，每组同一对系数、同一 shift
```

每组第一个样本：`s0 + nib*coef0 >> shift`；后续：`(s0*c0 + s1*c1) >> shift`，
`nib` 先符号扩展再乘，结果 clamp 到 int16。

**坑（花了半天）**：`sext(v, 4)` 必须先 `v &= 0xF` 再取符号位。低位 nibble
直接从整字节取出来，`0xf1` 被当成 241 而不是 1，于是每隔一个样本就爆到满幅——
包络图上表现为「方波 + 高饱和」。修好之后包络立刻是正常的炮声起音 + 长衰减。

参考实现：`tools/xas_decode.py`（`--wav` 导出、`--envelope` 画包络）。
验证手段就是**看包络图**，比统计量直观：语音是多段音节、炮声是尖起音 + 长尾。

## 2. 名字：`<stem>_<action><变体>`

`EnglishAudio.big` 的文件名是四段哈希，**语义名藏在别处**：

- 第 3 段 = `WBStringHashes_12.big → data\stringhashes.xml` 里的 `Hash`，
  该表同时给出 `Text`。`AudioEvent:<名字>` 的 u32 与它对齐。
- 拼出名字后就是 `SUHammer_cannonA`、`AUGuard_VoiSelecta`、`ABConst_diea`
  这种「主干 + 动作 + 变体」。

主干 = 2 个字母（`AU/SU/JU` 单位，`AB/SB/JB` 建筑，`IU` 起义时刻）+ 名称缩写。
**缩写长度不固定**：同一个铁锤坦克，语音在 `SUHamme`、炮声在 `SUHammer`，
旭日坦克是 `JUTsuna`，天启是 `SUApoca` / `SUApoc`。所以任何「取类型名前 N 个
字母」的映射都会漏，Java 侧改成「最长公共前缀 + 六字母 trunk 展开」。

## 3. 打包：`tools/sfx_pack.py`

```bash
python tools/sfx_pack.py --out build/sfx --rate 24000 --max-mb 45
```

- 只打 gameplay 会触发的 stem（三个阵营的单位 + 建筑，共 ~80 个）。
- 每个 stem 只留四类动作、每类 1–2 个变体：`select` / `attack` / `die` / `fire`
  （`fire` 覆盖 `cannon`、`wea1Fire`、`weapFire1`、`mgFire`、`rocketFire`、
  `torpedoFire`、`beamEnd`）。
- `--rate 24000` 用盒式滤波**两倍抽取**：零售是 48 kHz 单声道，
  手机喇叭分不出差别，体积直接减半。
- 结果：**225 个 WAV / 18.1 MB**。SoundPool 会把它们全解成 PCM 常驻内存，
  所以体积就是内存，这一档是刻意的上限。

## 4. 路由：`gles/Sfx.java`

难点不在播放，在**类型名到音频主干的两层错位**：

1. 地图里的对象是**角色名**：`SovietAntiVehicleVehicleTech1`、`AlliedAntiInfantryInfantry`。
   武器表 `weapondata.txt` 也是角色名（`...Tech1Cannon`、`...LeechBeamWeapon`）。
   而音频按**单位名**命名。所以有一张 `ROLE_ALIAS` 表，只收能确定身份的角色
   （炮 + 吸能光束 ⇒ 铁锤；AK47 ⇒ 动员兵；霰弹枪 ⇒ 维和步兵；等离子火箭筒 ⇒
   坦克杀手；750 射程 150 伤害的大炮 ⇒ 将军战舰）。当前 16 条，16/16 命中。
2. 同一单位有多个主干（见 §2），所以别名先展开成「前 6 字母相同的全部 stem」，
   再按动作种类逐个试：`fire` 有 `SUHammer/cannon`，`select` 没有，
   就落到 `SUHamme/VoiSelect`。

匹配顺序（`playAny`）：候选 stem 按名称长度降序 → 每个 stem 按动作片段优先级找
第一个命中的动作组 → 随机取一个变体。全空则静音（**缺音效不是错误**，
第一版移植本来就是全静音，任何覆盖都是净增益，一帧都不能因此掉）。

其它工程约束：

| 项 | 值 | 原因 |
| --- | --- | --- |
| 同名音效抑制 | 70 ms | 一个班同时开火不要糊成一片 |
| 全局节流 | 18 声/秒 | 混音器和音频线程在上百单位交火时有上限 |
| 主音量 | 0.55 | 手机喇叭比 PC 更近，留出余量 |
| 距离衰减 | 视野半径 0.25×内满音量，2.5×外降到 0.08 | 屏幕外的战斗仍是信息，不静音 |
| 攻击应答 | 每 6 次开火一次 | 逼近零售的「单位偶尔喊一句」，避免刷屏 |

## 5. 验证（不能靠听，只能靠日志 + 帧率）

```bash
adb logcat -s ra3port | grep "sfx:"
# sfx: loading 225 sounds, 87 stems, 16/16 role aliases from .../files/sfx
# sfx: SovietAntiInfantryInfantry|cannon -> suconsc x1
# sfx: first stream playing (jutsuna|cannon)     <- SoundPool 真的开始放流
```

`resolveSeen` 保证**每个「类型|动作」只打一行**，所以整张图跑一遍就是一份
路由报告：`-> none` 的行即缺口清单，`first stream playing` 一行证明
`pool.play()` 返回了非 0 流 id。同时 `frame ... 60 fps` 保持不变、
无 `OutOfMemory`，说明 18 MB PCM 常驻在可接受范围。

**部署坑**：`adb push <目录>` 在 Windows 上会把目录套成 `sfx/sfx/`，分批
push 也可能静默漏文件（我们第一次只推上 1 个）。稳妥做法是本地打 tar、
push 单文件、设备端 `tar xf`：

```bash
tar cf build/sfx.tar -C build/sfx .
adb push build/sfx.tar $BASE/sfx.tar
adb shell "cd $BASE/sfx && tar xf ../sfx.tar && rm -f ../sfx.tar"
```

## 6. EVA 播报（V133）

零售把 EVA 语音按阵营命名：`Aeva_*`（盟军）、`Seva_*`（苏联）、`Ieva_*`
（帝国），同一事件三套念法。`tools/audio_names.py --grep eva_` 能列出全部
454 条；其中 `ConComplete` / `BaseUndAttack` / `InsufficFunds` / `LowPower` /
`ReinforcementsAcquired` / `UnitLost` / `OreMineDepleted` /
`YouAreVictorious` / `YouHaveLost` 九类最值得先接。

`sfx_pack.py` 用**精确名**（不是片段匹配）从三阵营各取这些事件，并放在
unit voice 前面打包——体积上限从末尾截断，播报不该被又一种炮声变体吃掉。
结果 26 条 EVA（苏联缺 `OreMineDepleted`），连同原有 225 条共
**251 WAV / 21.7 MB**。

`Sfx.eva(team, event)` 按 `team 0/1/2 → aeva/seva/ieva` 选 stem，独立
2.5 秒节流，且**绕过每秒 18 发的开火预算**——混战不能把播报掐断。
挂接三处：

- `BuildBar` 建造计时结束且成功放下足迹 → `concomplete`
- `BuildBar` 扣钱失败 → `insufficfunds`
- `BuildBar` 电网从充足翻转为亏空那一刻 → `lowpower`（只在翻转时播一次，
  不在持续断电期间每 tick 刷屏；首次读取电网用 `lastPowerProvided >= 0`
  排除，避免开局误报）
- `TerrainRenderer` AI 遇袭翻转且 `team == playerTeam` → `baseundattack`
  （敌方遇袭不播，否则会在自己耳边听敌人报自己的警）

`concomplete` 已实机确认；`baseundattack` / `lowpower` 需要实际战斗或断电
才触发，s01 这张战役图开局 147 个帝国单位、电网 150/0、AI 首波 70 秒，
两者都来不及自然发生，故只做了代码与编译验证，未实机听到。

实测 s01 下单，`sfx: eva ieva|concomplete playing`：地图判定玩家为帝国
（team 2），选 Stem 正确；加载日志 `251 sounds, 90 stems`（此前 87，
多出三个 EVA 阵营 stem）。语音解码包络正常（peak 满幅但 clip=0），
没有 V129 踩过的 XAS 符号扩展噪声。

## 7. 仍未覆盖

| 缺口 | 说明 |
| --- | --- |
| 旭日部分单位 | `JapanAntiInfantryInfantry`（帝国武士）在音频库里没有对应 stem，静音 |
| 无音效资产的角色 | `SovietSupportBomber_S07` 这类地图专用飞机、`Outpost` 类，零售本身不给近景细音效 |
| 音乐 | `StaticStream.big` 的两个音乐块是容器，需 `mus.exe` 才能拆（§2 已记录） |
| 环境音 | `EvaEvent` 314 条与 `Multisound` 451 条结构已知，除上节九类播报外尚未接 |
| 其余 EVA 播报 | 445 条里只接了九类高频事件；`LowPower` 等已打包但尚未挂接游戏事件 |
| 三维定位 | 目前只有距离衰减，没有左右声像 |
