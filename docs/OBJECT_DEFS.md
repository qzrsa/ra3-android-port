# 对象定义（GameObject）格式

渲染链路已经闭合，玩法链路缺的是「对象属性从哪来」。这一层在
`StaticStream.big` 的 `static.manifest` / `static.bin` 里，和网格、贴图共用
同一套资产容器——`GameObject` 是清单里的一种资产类型，共 **505 条**。

```
ArmorTemplate            154     WeaponTemplate         334
GameObject               505     LogicCommand           303
W3DAnimation            1572     ExperienceLevelTemplate 259
W3DMesh                 1554     Texture               1001
```

## 1. 载荷布局

`static.manifest` 里每条 `GameObject:<实例名>` 指向 `static.bin` 的一段字节。
载荷不是 XML，是编译后的「属性表 + 值堆」：

```
+0x000  12 字节 × N    属性记录
          u32 key_hash      属性名的哈希
          u32 type_hash     值类型：0x763177A4 int32、0x645864F3 float32、…
          u32 value_offset  值在载荷内的字节偏移
+……     值堆               定长数值槽、带标签的字符串、嵌套子表
```

三个要点：

- **根表固定 127 槽**。505 条记录逐条验证：第 2 条记录的值偏移恒为 `0x5F4`
  = 127 × 12，也就是根表的末尾——这是「表有多长」的唯一答案，载荷里没有计数
  字段。越过它继续按 12 字节读会把值堆读成假记录（70 KB 的步兵载荷能读出
  2,385 条）。
- **根表之后是子表与值堆**。`0x5F4` 起是子表：数组节点的特征是同一个 `key`
  重复出现、各带不同值偏移（模块列表就是这样），再往后才是真正的值堆。子表
  的容量没有任何标记，所以按结构走不下去，只能全表扫描取首个命中。
- **同一 key 可以出现多次**，类型不同、偏移不同（`0x5011B1A4` 既有 int 也有
  float）。根表里是「对象自身的属性」，子表里是「某个模块的属性」，两者共用一个
  哈希空间。
- **字符串值带命名空间前缀**：`Name:SovietScoutInfantry`、`Type:Soviet…`、
  `Desc:Soviet…`。所以值堆里能直接读出实例名。

键名哈希**不在** `WBStringHashes_12.big` 的 `stringhashes.xml` 里：那张表
60,792 组对照（`INSTANCEID` / `TYPEID` 两张）是资源实例 id，试过的键哈希
（`0xF97E6EE0`、`0x645864F3` 等）全部查不到。字段名目前只能靠数值特征反推。

## 2. 已确认的三个字段

用「同一字段在多个已知对象上应当取什么值」交叉验证得出（命令见 §4）。验证
办法是拿公开的对战数值当锚点：先看哪一列数字与锚点全对得上，再回头看它落在
哪个键上。

| 键 | 类型 | 含义 | 证据 |
| --- | --- | --- | --- |
| `0x39BC62CF` | float | **MaxHealth** | 征召兵 100、维和步兵 150、旭日武士 160、战熊 150、警犬 30、忍者 100、守护者坦克 480、镰锤 450、激流 500、驱逐舰 1200、基地车 5000、建造场 4000、机场 2000 |
| `0x5011B1A4` | int | **BuildCost** | 征召兵 100、维和步兵 200、旭日武士 150、兵营 500、电厂 800、机场 1000、战车工厂 2000、精炼厂 2000、超武 3000、建造场 5000 |
| `0xCA4CE4C8` | float | **BuildTime**（秒） | 征召兵 4、维和步兵 5、旭日武士 5、电厂 10、兵营 10、机场 15、战车工厂 20、精炼厂 20、建造场 25 |

一次全表比对（24 个挑出来的盟军对象，对照 17173 的遭遇战 HP 表）命中 20 条，
剩下 4 条是我把对象名对错了人：`AlliedBomberAircraft` 读到 1000 其实是世纪
轰炸机、`AlliedAntiAirShip` 读到 400 是水翼船、`AlliedAntiStructureShip` 读到
1500 是突击驱逐舰、`AlliedAntiInfantryVehicle` 读到 500 是多功能车。也就是说
24 条全部正确。

```
object                             hp   cost   time
SovietAntiInfantryInfantry      100.0    100    4.0
AlliedAntiInfantryInfantry      150.0    200    5.0
JapanAntiInfantryInfantry       160.0    150    5.0
AlliedConstructionYard         4000.0   5000   25.0
AlliedAirfield                 2000.0   1000   15.0
```

**根表是定长结构，不是字典。** 同一个字段在 505 条载荷里恒在同一个槽位：
`BuildTime` 在 `0xFC`（第 21 槽）、`BuildCost` 在 `0x63C`。这一点比键哈希更有
用——它说明根表是「按 schema 顺序铺开的定长记录」，所以每个字段在一条载荷里
只出现一次，取值没有歧义。`0x63C` 已经越过 127 槽的根表末尾，属于紧随其后的
子表，但那条子表同样按固定顺序铺，所以照样是唯一命中。

**`0xB520DA85` 不是血量。** V33 把它当成 MaxHealth，是因为它在建筑上确实取
了 2000/5000 这种像模像样的值；但单位和 `_Collapse`/`_Debris` 废墟恒为 0，
当时解释成「单位血量在嵌套子表里」。真实情况是：真正的 MaxHealth 是浮点键
`0x39BC62CF`，建筑上同时有两个值（兵营 `b520`=2000 / `39bc`=1250+），只有
`39bc` 与公开数值对得上（建造场 4000、机场 2000）。所以 `b520` 是建筑专有的
另一个量（可能是护甲归一化后的结构耐久），语义未定，不要再把它当 HP 用。

## 3. 尚未解决

- **子表边界**。`0x5F4` 之后的子表与值堆混在一起，表长没有标记；能走通是因为
  根表定长、字段槽位固定。要枚举「一个对象有哪些模块」仍需边界规则。
- **键名哈希函数未破解**。试过 CRC32（反射/非反射、初值 0/0xFFFFFFFF、异或
  0/0xFFFFFFFF）、FNV-1/1a、djb2、sdbm、Jenkins、MurmurHash3，按 ASCII/小写/
  大写/UTF-16LE/BE 编码，对 151 组「类型名 → 类型哈希」（`GameObject`=`0x942FFF2D`、
  `Texture`=`0x21E727DA`…）全部零命中。字段只能按行为命名。
  `stringhashes.xml` 的 60,792 组对照是资源实例 id，与键哈希不是同一空间。
- **武器与护甲**：数值链已闭合（`docs/COMBAT.md`），剩下的是装填时间
  （`ClipReloadTime`）与伤害衰减曲线两个字段，以及对象↔武器/护甲的哈希引用
  本身——现在靠命名约定连。
- `0xE2FBAA33` 在全部 505 条里恒为 150，语义未知，不是血量。
- **苏军建筑的 BuildTime 全是 0**（盟军/日本建筑正常：兵营 10、机场 15、建造场
  25）。43 个苏军可建造对象里，单位都有真实时间（征召兵 4、镰锤 10、天启 20、
  基洛夫 25），只有建筑恒 0，且 `SovietConstructionYard` 本身也是 0（由 MCV 展开，
  合理）。同槽位、唯一命中，不是解析错位——更可能苏军建筑的工期记在别的模块
  （苏军是「起重机 + 建造队列」，与盟军/日本的建造方式不同），这条还没找到。
  `GameData` 因此对 0 只做隐藏，不做估算。

## 4. 复现命令

```bash
# 全部 505 个对象的名字、血量、造价、建造时间
python tools/object_defs.py

# 换一个字段看（十六进制键）
python tools/object_defs.py --prop 0x39bc62cf

# 逐条列某个对象的属性（按值偏移排序，空行分隔模块）
python tools/object_defs.py --dump SovietScoutInfantry

# 导出 CSV
python tools/object_defs.py --csv objects.csv

# 导出客户端读的表格（制表符分隔，类型名小写）
python tools/object_defs.py --stats gamedata.txt
```

`gamedata.txt` 推到设备 `files/` 下即可被 `GameData` 读取，选中单位时信息栏
显示 `HP / $ / 秒`，选中的单位头顶出现血条。

前置：`static_manifest.raw` 与 `static.bin.raw` 是两条流的解压结果：

```bash
native/native_probe.exe stream "../Data/StaticStream.big" 'data\static.manifest' static_manifest.raw
native/native_probe.exe stream "../Data/StaticStream.big" 'data\static.bin' static.bin.raw
```

实测输出节选：

```
loaded 505 GameObject definitions
AlliedAirfield                 2000.0   1000   15.0
AlliedConstructionYard         4000.0   5000   25.0
SovietBarracks                 1250.0    500    0.0
SovietPowerPlant               1000.0    800    0.0
```

## 5. 护甲倍率表（ArmorTemplate）

`ArmorTemplate` 154 条，载荷就是一张定长表，每条 8 字节：

```
u32 damage_type_id, float multiplier
```

`AlliedAntiInfantryInfantryArmor`（维和步兵）：

```
sniper=1.00 rocket=0.20 ap=0.20 small_arms=1.00 melee=1.00 cannon=1.50
spectrum=1.00 high_explosive=1.00 fragment=0.10 electric=10.00 toxin=1.00
torpedo=0.00
```

伤害类型编号是靠**两张已知表交叉验证**定下来的：维和步兵公开的受伤表是
枪弹 100 / 机炮 150 / 狙击 100 / 肉搏 100 / 火箭 20 / 破片 10 / 穿甲 20 /
光棱 100 / 电击 1000 / 高爆 100 / 毒素 100 / 鱼雷 无，开盾后是
20 / 20 / 5 / 0 / 5 / 5 / 5 / 5 / 20 / **5000** / 100 / —。两条里只有
`0x1D=1.5`、`0x21=0.10`、`0x23=10.0`、`0x1F=50.0`、`0x1C=0.0` 这些独特值能唯一
对上，其余用排除法补齐：

| id | 类型 | 依据 |
| --- | --- | --- |
| `0x15` | 枪弹 small_arms | 步兵 1.00、开盾 0.20 |
| `0x1D` | 机炮 cannon | 步兵 1.50、开盾 0.20；坦克 0.25 |
| `0x1E` | 光棱 spectrum | 坦克 0.75 |
| `0x18` | 狙击 sniper | 坦克 0.00、开盾 0.05 |
| `0x1C` | 肉搏 melee | 开盾 0.00、坦克 0.00 |
| `0x16` | 火箭 rocket | 步兵 0.20、开盾 0.05 |
| `0x14` | 穿甲 ap | 同上 |
| `0x21` | 破片 fragment | 步兵 0.10 |
| `0x1F` | 高爆 high_explosive | 开盾 **50.0**（5000%） |
| `0x23` | 电击 electric | 步兵 **10.0**（1000%） |
| `0x25` | 毒素 toxin | 步兵/开盾都 1.00 |
| `0x0D` | 鱼雷 torpedo | 陆军 0.00 |
| `0x17` `0x20` `0x22` | 未定 | 只有 1.00 或只在单张表出现 |

**链不回去的地方。** 对象与护甲模板之间是**哈希引用**，载荷里没有
`Armor` 字样：`GameObject` 载荷里搜不到任何护甲/武器名字符串，按清单记录的四个
32 位字段（类型哈希、实例 id、bundle、data）逐条回搜也全部零命中。所以「这个
单位用哪张护甲表」目前只能靠命名约定（`<类型>Armor`）推断，不是读出来的。

## 6. 可建造清单

`LogicCommand` 303 条里有一类名字是 `Command_Construct<类型>`，它直接给出了
「游戏允许造什么」：

```bash
python tools/object_defs.py --builds     # 125 个可建造类型，带 hp / cost / time
python tools/object_defs.py --armor '*'  # 154 张护甲表全导出
```

这 125 条同时也是给客户端用的：`--stats` 导出的 `gamedata.txt` 第 5 列就是
可建造标记，`GameData.constructible()` 直接读它。**建造前置（谁造谁、科技要求）
还没解**：那属于 `BuildList` / `ProductionUpdate` 模块里的引用，同样是哈希。

## 7. 分类列与武器名（客户端侧栏用）

`--stats` 现在多导四列，全部由**类型名**推出来，不是读字段（载荷里没有阵营/类别）：

| 列 | 取值 | 规则 |
| --- | --- | --- |
| 6 `side` | `allied` / `soviet` / `japan` / `neutral` | 名字前缀 |
| 7 `kind` | `structure` / `infantry` / `vehicle` / `aircraft` / `naval` / `other` | 先看建筑词表，再看 `infantry` 与 `vehicle` **谁在后面**（`AntiInfantryVehicle` 是车，`AntiVehicleInfantry` 是人）；`engineer`/`commando` 归步兵，`mcv`/`miner`/`surveyor`/`drone` 归载具 |
| 8 `tech` | 0–3 | 名字里的 `Tech1/2/3` |
| 9 `weapons` | 逗号分隔的 `WeaponTemplate` 名 | 前缀匹配：`SovietAntiInfantryInfantry` → `SovietAntiInfantryInfantryAK47` 等，125 个可建造类型里 60 个有命中（建筑本来就没有武器） |
| 10 `label` | `Power Plant` | 去阵营前缀 + 拆驼峰，**保留原始大小写**（第 1 列必须小写，侧栏要能看） |
| 11 `zh` | `发电厂` | 来自 `gamestrings.csf` 的 `NAME:<类型名大写>`，129/505 命中；见 `docs/CSF_STRINGS.md` |
| 12 `desc` | `这些建筑物安全地…` | 来自 `DESC:<类型名大写>` 的说明文字，随 zh 一起导出 |

武器这一列是「名义连接」：对象→武器的引用是 32 位哈希，载荷里既没有武器名，按
清单哈希回搜也零命中（见 §5 末尾），但仓库里每条武器都按 `<单位名><用途>` 命名，
所以前缀就是可靠的连接键。下划线的变体（`SovietAntiInfantryInfantry_Upgrade`）
按第一段再匹配一次。

`WeaponTemplate` 的载荷结构与伤害字段见 **`docs/COMBAT.md`**：根表恒 105 槽、
其后是以「全零记录」分隔的子对象区，伤害在弹头子对象的 `0x7C33E4E9` 上，溅射
半径 `0x1182EA06`、伤害类型 `0x46486FF1`；护甲表与弹头共用同一套伤害类型 id，
于是「一炮打多少血」= 弹头伤害 × `ArmorTemplate[目标][伤害类型]`，已用两辆坦克
对射实测验证。

