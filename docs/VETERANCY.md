# 单位老兵等级（Veterancy）

零售 RA3 的每支部队有三档晋升：**老兵 → 精锐 → 英雄**。这一层由两套互不相干的数据
拼起来——**经验经济**在 `ExperienceLevelTemplate`，**属性加成**在 `AttributeModifier`。
把它们混为一谈会得出「1.0/1.0/1.0 就是加成」的错误结论，所以分开记。

## 1. 经验经济：`ExperienceLevelTemplate`

每支能晋升的部队在清单里有四条记录，`<Type>ExperienceLevel_1..4`，一种等级一条。
载荷是扁平结构体，前几个字段在所有记录里位置一致：

```
0x00  u32  0                   名字偏移（未解）
0x04  u32  level               1..4
0x08  u32  experience          持有该等级所需的累计经验
0x0c  u32  value               该单位阵亡时交给击杀者的经验
0x2c  u32  count               附加属性列表条数（1 级恒为 0）
0x30  u32  offset              ……以及它的数组位置
0x34  f32 ×3                   每一级都是 1.0，**不是**等级加成
```

`0x34/0x38/0x3c` 这三格在所有部队的所有等级上都读作 1.0，说明等级加成不在这条记录里
（见第 2 节）。这里装的是经济，而且 66 支部队里规律得可以写成闭式：

```
value(第 N 级) = N × value(1 级)         例：200 / 400 / 600 / 800
need (第 N 级) = 3 × value(1 级) × (N-1)  例：600 / 1200 / 1800
```

也就是：**阵亡时给出 `N×V`，每升一级要 `3×V`。** 一支 `V=200` 的步兵，杀三个同级
对手到老兵，六个到精锐，九个到英雄。

- 1 级记录在 `0x08` 写 1 而不是 0：那是个下限哨兵，不是门槛。
- 8 支例外（工兵、矿车、`AlliedAntiVehicleVehicleTech3`、`SovietAntiVehicleVehicleTech2`）
  的阈值是手调的，导出时**以记录为准**，不套公式——`tools/veteran_defs.py` 会逐条报出来。

导出：`python tools/veteran_defs.py` → `android/app/src/main/assets/veteran.json`，
形如 `{"alliedantiinfantryinfantry":[200,600,1200,1800], …}`（`V` + 三条累计阈值）。

顺带纠正一条旧猜测：`ExperienceLevel_<阵营>Rank1..4` 不是玩家军衔，是**兵种老兵等级**；
玩家军衔阶梯在 `MultiplayerSettings` 头部（见 V66）。

## 2. 属性加成：`AttributeModifier`

三条资产：

```
Unit_Veteran    3 x1.25
Unit_Elite     16 x1.25
Unit_Heroic     7 x1.25   17 x1.25   21 x1.25   22 x1.20   29 x3
```

结构（64 字节的记录里，数组就贴在尾巴上）：

```
0x2c  u32  count            条目数
0x30  u32  offset           数组偏移，指向本记录内部
     +0x00 u32  属性号
     +0x04 f32  倍数
```

`Unit_Veteran`：`count=1, offset=56`，`0x38` 处是 `(3, 1.25)`。
`Unit_Heroic`：`count=5, offset=84`，`0x54` 起是五个 `(属性号, 倍数)`。
`AttributeModifier_ArmorUp` 交叉验过同一条公式（`count=2, offset=116` → `(1,0.25)(8,0.5)`）。

### 属性号怎么定名的

编译后的枚举里没有字符串，名字解不出来。所以每个号都是**被谁用**反推出来的，
而且互相咬合：

| 号 | 含义 | 判据 |
|---|---|---|
| 1 | 受伤倍率 | `TargetPainted` 1.5（被标记 = 挨打更多）、`ArmorUp` 0.25、`IronCurtain` 走 28 |
| 3 | 输出伤害 | `AlliedPrismAttackBoost` 1.5、`AlliedTeslaBoost` 2.0、`ShrinkRay` 0.25 |
| 7 | 武器射程 | `Garrisoned` ×2、`ShrinkRay` ×0.5 |
| 16 | 生命上限 | `AlliedAirPowerAttribute` 1.25；`HandicapPercent*` 阶梯 0.9→0.01 递减 |
| 17 | 视野 | 五个 `...VisionBonus`（RadarLock 1.43、TerrorDrone 3.0）全落在这 |
| 21 | 移动速度 | `ShrinkRay` 0.25、`JapanNavalPower_*` 1.25 |
| 22 | 射速 | `RapidLaunch` 3.0；`CryoBeam_02..10` 逐级压到 0（冻住不能开火） |
| 28 | 无敌标志 | `IronCurtain`、`InvulnerabilityCrate`、`FIghterEvasiveManeuver` 都是 1.0 |
| 29 | **未解** | 见下 |

`29` 在 `RiotShield`/`Bonzai`/`RushAttack`/`EngineerSprint`/`Modifier_Cover` 里都写 999.99，
在 `Unit_Heroic` 里写 3.0。数值形状像「临时状态 + 近乎无限时长」，但没有一条能自证的
判据，所以**不模拟**，只记在这里。

`HandicapPercent` 阶梯是给 16 号定性的关键：100% 时 `(12, 2.0)` + `(16, 0.01)`——
AI 造价翻倍、血量只剩 1%，正是「 handicap 越高手感越弱」的方向。12 号因此被认作造价
（未参与本版实现）。

### 累加

等级叠加：英雄 = 英雄那五条 + 精锐 + 老兵。于是

| 等级 | 名称 | 效果 |
|---|---|---|
| 1 | 新兵 | — |
| 2 | 老兵 | 伤害 ×1.25 |
| 3 | 精锐 | + 生命上限 ×1.25 |
| 4 | 英雄 | + 射程 ×1.25、视野 ×1.25、移速 ×1.25、射速 ×1.2（29 号除外） |

## 3. 移植实现

- `Veteran.java`：读 `veteran.json`，给出 `value/need/worth` 与五个倍数（都是上表的常量）。
- `TerrainRenderer`：`unitXp[]` / `unitRank[]` / `unitHpBase[]`。
  - **击杀记账**：`applyDamage(idx, dmg, byTeam, src)` 在目标倒下时按 `V×等级` 给 `src` 记经验。
    只有「某个单位开的火」才算，指挥官技能与污染区传 `src=-1`。
  - **晋升**：跨过阈值时提升等级，生命上限按 `unitHpBase × 1.25` 重算，**已受伤害按绝对值
    保留**（否则残血单位会在晋升那一刻回满血）。
  - **开火**：伤害乘 `damageMul`、射程乘 `rangeMul`、冷却除 `rofMul`；移速乘 `speedMul`。
  - **徽记**：血条上方一枚/两枚/三枚金色小块，对应老兵/精锐/英雄。满血且未选中时只画徽记
    （否则晋升在被打之前完全看不见）。
- 调试：`--ei vet N` 把场上所有可晋升单位设到第 N 级（含回满血，方便拍照）；
  日志 `promote <类型> 新兵 -> 老兵 (xp 600, hp 160)`。

## 4. 顺带修掉的一条

`stepCombat` 原来只对**已经在射程内**的敌单位开火，从不接近。投放的敌人落在 35 m 外就
永远不交战——这也是之前几版只能靠指挥官技能制造击杀的原因。现在自动索敌会取
**四倍射程内**最近的敌单位并向其追加路径点，追到射程内再开火。这一版的老兵经验才因此
能在真实战斗里观察到。

## 5. 还没做的

- 29 号属性没解，英雄的第六项效果缺一条。
- 经验只来自击杀，没有「经验箱」（`VeterancyCrate`）和「精兵学院」
  （`VETERANCYTECHSTRUCTURE`，`DESC` 说它让所有新兵出厂即老兵）。
- 建筑物不晋升（`ExperienceLevel_StructuresSmall/Medium/Large/Huge` 存在，但结构没有武器循环）。
