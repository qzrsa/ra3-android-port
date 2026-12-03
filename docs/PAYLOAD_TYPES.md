# static.bin 载荷类型速查（除 GameObject / WeaponTemplate / W3D* 之外的类型）

除 `docs/W3D_MESH_FORMAT.md`、`W3D_HIERARCHY.md`、`W3D_ANIMATION.md`（几何与动画）
和 `OBJECT_DEFS.md` / `COMBAT.md`（GameObject / Weapon / Armor）已文档化的类型外，
static.bin 里还有一批小结构体类型。探针：`tools/payload_probe.py <Type>`。

全部样本来自 `StaticStream.big → data\static.bin`（已 RefPack 解码），
类型名来自 `static.manifest` 记录区（48 字节记录：type_hash / name_offset /
name_end / payload_offset / payload_size）。

## 1. 通用容器格式（LogicCommand / W3DContainer / JoypadCommandBarTemplate / ButtonSingleStateData）

四类类型共享同一骨架——**不是** GameObject 那种 12 字节槽表，而是
「8 字节头 + (u32 key, u32 offset) 记录流 + 值堆」：

```
+0   u32 0（或小整数，疑似版本/旗标）
+4   u32 记录数 n（或首个 key）
+8   n × (u32 key, u32 offset)     offset 指向值堆
     值堆：定长数值 / "NAME:..." "Type:..." 标记字符串 / 嵌套表
```

实测样本：

| 类型 | 条数 | 记录大小 | 证据 |
| --- | --- | --- | --- |
| `LogicCommand` | 303 | 204–232 | `Command_ActivateBarkSpecialPower`：+4=1，+0x1C=0x20 起 (key=1, off=0x20)×2 |
| `W3DContainer` | 577 | 88–464 | `SCMOVEHINT`：+4=1，(8,0x10)(8,8)(0x90,2)(7,0x9c)(6,0xa8)(4,…) |
| `JoypadCommandBarTemplate` | 10 | 56–104 | `CommandBarControlGroups`：+4=1，(0x0a,0x18)(2,1)(1,3)(2,4) |
| `ButtonSingleStateData` | 232 | 112–128 | `ButtonStateAbility…`：+4=1，(0x2d,0x20)(0x2d,0x50)，+0x20 起 `NAME:…` 字符串 |

容器名不带点号（`W3DContainer:ABAIRFIELD`），子对象在记录流的 key 里，
不靠名字后缀。值堆里的 `NAME:` / `Type:` 字符串与 GameObject 同款
（CSF 名称表反查可用 `tools/extract_type_names.py` 的哈希表）。

**未解**：key 的语义（序号？模块哈希？）、offset 的目标编码（直接值还是
再一跳）。对移植无用——UI/HUD 逻辑自建即可，不需要逐字段还原。

## 2. ExperienceLevelTemplate（259 条）—— 扁平结构体，已解

等级经验曲线就在这里。112 / 196 字节两种大小，等级 1 是 112，等级 ≥2 是 196：

```
+0    u32 0
+4    u32 level            1/2/3/4…
+8    u32 xp_required      升级所需经验（该等级）
+12   u32 xp_prev          上一等级所需经验（等级 1 时 = 1）
+16   u32 0
+20   u32 0x6c            常量 108
+24   u32 0
+28   u32 0x70            常量 112（等级 ≥2 才有）
+32…  填充 0
+52   f32 ×3 = 1.0        三个倍率（伤害/射速/视野一类，实测全为 1.0）
+64   u32 0
+68   u32 1
+72   u32 0xac            常量 172
+76   u32 1
+80   u32 0xb0            常量 176
+84   u32 1
+88   u32 0xbc            常量 188
+92   u32 1
+96   u32 0xc0            常量 192（等级 ≥2 才有）
+100  u32 0
+104  u32 0/1
+108  u32 等级（重复）
+112  u32 0
+116  u32 2
+120  u32 0
+124  u32 0x2e211a99      哈希（等级 ≥2 才有，疑似指向某 CSF/资产）
+128  u32 0xb0 附近另一哈希（等级 ≥2，0x58e3d4d6 / 0x6f1ecb19 / 0x81d5dc1f…）
```

关键值（`AlliedAntiAirShipExperienceLevel`）：900 / 2700 / 5400 / 8100，
即等级 2/3/4 的 `xp_required`。全库 46 个不同值（300–8100），按单位类型成组。
**移植结论**：经验曲线不必从 `Rank.java` 的硬编码 {0,600,1800,4000,8000} 猜，
直接从本表读（我们移植目前用的五级表与该表不同，属简化，可回填）。

## 3. W3DCollisionBox（566 条）—— 32 字节定长，已解

```
+0    u32 0
+4    12 字节：旋转/偏移向量，样本 1 全 0，样本 2 = (f32x3 ≈ -15.7, 0.02, 17.6)
+16   f32 ×3 半长          例：(2.75, 90.25, 2.75) / (4.25, 4.25, 17.77)
+28   f32 ×1 = 0
```

32 字节 = 8 × u32，两个样本都是「头 4 字节 + 3 向量 + 尾 0」。
`ABAIRFIELD.OBBOX01` 半长 (2.75, 90.25, 2.75) 与建筑占地吻合
（90.25 ≈ 3 格 × 30m）。**移植结论**：碰撞盒可直接读，替代现在的
`renderer` 里按模型名字猜半径。Y 值 90.25 说明盒心在地面上方，
完整布局（盒心坐标）未解——12 字节向量可能就是盒心。

## 4. 其余类型（2026-12-03 全量 probe 结果）

探针 `tools/probe_all_types.py`（输出 `probe_all.txt`）+ 上表逐项验证。
绝大多数类型都是 §1 的通用容器（8B 头 + (key, offset) 流 + `NAME:`/`DESC:`
字符串值堆），真正的**扁平结构体**只有下列这些：

### 4.1 已解的扁平结构体

| 类型 | 条数 | 大小 | 布局（全部 u32 LE，除注明） |
| --- | --- | --- | --- |
| `Texture` | 1001 | 变长 | `+0 u32 0, +4 u32 12, +8 u32 DDS载荷长度, +12 起标准 124B DDS 头+像素`。DDS 头实测 `7c000000 07100a00` = size124/flags0x1007 |
| `OnDemandTextureImage` | 114 | 36 | `+4 u32 1, +8 w=0x180, +12 h=0x180, +20.. 2×2 网格 tile 偏移`（384×384 图集，4 块） |
| `PackedTextureImage` | 763 | 36 | 同上，w/h 与 4 个 tile 坐标（UI 图集描述符） |
| `LocomotorTemplate` | 121 | 396/484 | `+4 u32 kind`（**8=飞行器, 128/130=水面, 513=地面**）；`+8 f32 1.0`；`+12 f32 0.75`；`+32 f32 移速`（水 20 / 陆 2 / 空 2）；`+48 f32 0.262`（15°）；`+52 f32 转向弧`（1.57 或 3.14）；`+56 f32 加速度`；末尾 u32 常量 `0x3E860262` |
| `ProjectilePath` | 5 | 64–864 | 弹道曲线参数：`Arc` = f32 [5.97, 0.889, 136.1, 58.8, 41.0, 254.1]（重力/初速/弧高）；`Helix` = f32 [14.9, 0.68]（螺旋半径/圈距） |
| `RadiusCursor` | 30 | 76 | `+4 u32 1, +8 u32 12, +12 u32 1, +16 u32 0, +20 u32 3, +24 f32 0.7, +28 f32 0.9, +32 f32 1.0`（光标内外/最大半径） |
| `Weather` | 1 | 180 | 容器；f32 值 [1000, 1000, 300, 1.0]（风速/云高/降雨强度类） |
| `UnitIntro` | 64 | 12 | `+0 u32 0, +4 u32 哈希（指向入场动画）, +8 u32 1` |
| `UnitTypeIcon` | 14 | 20 | `+4 u32 1, +8 u32 12, +12.. 4×u32 0`（图标网格描述） |
| `UnitAbilityButtonTemplate` | 112 | 16 | `+4 u32 1, +8 u32 12, +12 u32 0x3AE997C4`（按钮→命令哈希） |
| `HealthBarTemplate` | 6 | 8 | `+4 u32 条宽`（LargeUnit 90 / Long 70 / Medium 40） |
| `ShadowMap` | 1 | 16 | `+4 u32 1024, +8 f32 1500.0`（1024² 阴影图、远裁剪 1500） |
| `Mouse` | 1 | 20 | `+4 u32 48, +8 f32 0.1, +12 u32 40, +16 u32 5` |
| `ForceFeedbackEvent` | 14 | 20 | `+4 f32 时长, +8 f32 强度（0.1–0.4）, +12 f32 1.0`（手柄震动） |
| `AttributeModifier` | 107 | 64–72 | `+32 u32 种类, +44 u32 1/2`（红警状态覆盖层：Red/Orange/Green） |
| `DamageFX` | 8 | 12 或 3444 | 空 = 无特效；3444 = `+16 f32 10.0, +20 f32 0.1`（受击闪白强度） |
| `PathMusicMap` | 1 | 65932 | 音乐路径表：u32 对（路径 id → 偏移） |
| `PathMusicTrack` | 2 | 236/240 | 容器；值堆含 `C:\projects\depot\cn...` 路径字符串 |
| `OnlineChatColors` | 1 | 120 | ARGB 颜色表（ff000000..ff8080ff 等 15 色） |
| `TerrainAssetCollection` | 1 | 41896 | 容器，367 条目（地形贴图集索引） |

### 4.2 纯容器（结构同 §1，仅记条数）

`FXList`(528)、`LocomotorTemplate` 之外的
`LogicCommandSet`(149)、`UnitAbilityButtonTemplate` 之外的
`PurchasePlayerTechButtonTemplate`(45)、`ObjectFilterAsset`(29)、
`MissionTemplate`(27)、`RegisteredObjectSet`(53)、`StanceTemplate`(3)、
`ImageSequence`(3)、`CampaignTemplate`(3)、`PlayerTechStoreTemplate`(3)、
`InvisibilityTemplate`(4)、`TerrainParticleMapping`(4)、`ShaderOverride`(6)、
`ScorchMarkSettings`、`HealthBarSettings`、`MultiplayerSettings`、
`OrdersManagerSettings`、`IntelDB`、`UIConfigList`(33 KB)、
`UIQuickChatMessage`(228)、`UIMouseTactical*`(60+，全部带 `NAME:`/`DESC:`)、
`BreezeInfo`、`ConnectionLineManager`（值堆含 `ConnectionLine.fx`）等约 90 种
单实例/小批量设置类。字段级语义对移植无用（UI 自建），结构 = §1。
（`FXParticleSystemTemplate` 见 §4.4——不是纯容器。）

### 4.3 阴性/无价值

`OnDemandTexture`(114)：8 字节全 0（占位符，实际图像在
`OnDemandTextureImage`）。`EmptyDamageFX`：12 字节全 0。

### 4.4 FXParticleSystemTemplate（1,370 条）—— 变长记录，结构已解到模块层

探针 `tools/fx_particles.py` / `fx_particles2.py` / `fx_particles3.py` /
`fx_structure.py`。记录大小 252–748 字节（绝大多数 464–708），不是定长槽表。

**已验证骨架**（全部 u32 LE）：

```
+0x00  u32 0
+0x04  u32 系统/发射器数（1–9；6 出现 571 次）
+0x08  u32 次级计数（1/3/8 为主）
+0x0C  u32 5 为主（867/1370）
+0x10  u32 1（1182/1370）
+0x14..0x37  旗标位（0/1 混合）
+0x38  u32 1
+0x3C  f32 2.0        +0x40  f32 25.0     （系统级参数）
+0x44  u32 1
+0x48  f32 0.5         +0x4C  f32 1.5
+0x50..0x67  0
+0x68  u32 1
+0x6C  f32 15.0        +0x70  f32 15.0   （发射器级参数）
+0x74..0x7F  0
+0x80  16 × u32 槽位数组（0 = 未用；值 = 小整数或正文偏移）
+0xB0..  模块记录链（变长）
```

**模块记录**：槽位数组中的大值（< 记录大小）指向正文中的模块记录，
每条以 u32 **模块类型 id** 开头，后跟参数流。1,370 条记录共 12,463 个模块引用，
1,345 条的模块链首尾相接平铺正文（余 25 条含嵌套/交错，未深究）。

**模块类型词表**（id → 出现次数；不在 stringhashes 四表里，是独立 id 空间，
语义标签需 EA SAGE FX 编辑器或反汇编——移植侧渲染粒子只需 id 即可对照 INI）：

```
b96643ff x1269   aedea298 x1085   e7528102 x1050   5c8a6f16 x1008
85fe07df x869    cb25505b x163    0dfb6e4a x232    cf2fd6df x168
0da35f9c x153    3dcccccb x152    d32fc96b x106    bed78e9d x79
edf83b69 x67     （共 74 个不同 id；前 5 个覆盖 ~90% 记录）
```

典型模块内容（CritHit 实测）：颜色 f32×4（0.9059/0.8235/0.5882/0.25）、
f32 参数（0.8/0.9、5.0、-10/-3、-1/1）、嵌套小整数表。

**移植结论**：粒子特效数据可完整解析（骨架+模块链），但模块参数语义
（哪个 f32 是 lifetime/size/gravity 等）无公开规格。渲染侧可用
`tools/fx_structure.py` 导出全部模块链，对照 WorldBuilder 的 `.fx` INI
（`Misc.big` 内有 scripts XML）人工标注后即可用。

## 5. 统计（static.manifest 全量 12,039 条）

```
  1572  W3DAnimation      1554  W3DMesh          1370  FXParticleSystemTemplate
  1001  Texture            763  PackedTextureImage  577  W3DContainer
   566  W3DCollisionBox    559  W3DHierarchy      528  FXList
   505  GameObject         334  WeaponTemplate    303  LogicCommand
   259  ExperienceLevelTemplate  232  ButtonSingleStateData
   228  UIQuickChatMessage  195  JoypadCommandBarButtonTemplate
   154  ArmorTemplate      149  LogicCommandSet   141  SpecialPowerTemplate
   121  LocomotorTemplate  114  OnDemandTexture   114  OnDemandTextureImage
   112  UnitAbilityButtonTemplate  107  AttributeModifier
    64  UnitIntro           53  RegisteredObjectSet  45  PurchasePlayerTechButtonTemplate
    41  PlayerPowerButtonTemplate  30  RadiusCursor  29  ObjectFilterAsset
    27  MissionTemplate     14  ForceFeedbackEvent  14  UnitTypeIcon
    10  JoypadCommandBarTemplate   8  DamageFX   6  HealthBarTemplate
    ...（共 151 种类型）
```

完整清单：`python tools/payload_probe.py --list-types`（151 种类型，
含 static_l/static_m 三个 manifest 的并集）。
