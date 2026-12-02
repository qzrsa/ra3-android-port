# 伤害与交战（WeaponTemplate / 弹头 / 护甲）

V36 解出了护甲倍率表，缺的是「一炮多少伤害」。这一层在 `WeaponTemplate`
（334 条）里，伤害不写在武器本身，而写在一个叫弹头（SDK 里叫 nugget）的子对象
里。再加上 V35 的 `MaxHealth`，整条数值链就闭合了：

```
MaxHealth（GameObject 0x39BC62CF）
      ↑ 扣血
伤害 = 弹头 Damage × ArmorTemplate[目标][伤害类型]
                     ↑ 武器弹头的 DamageType
```

设备上两辆坦克对射实测 **6.2 秒**击毁，与理论值 6.33 秒吻合（见 §5）。

## 1. 载荷是三层结构

`WeaponTemplate` 和 `GameObject` 用同一套「12 字节记录 + 值堆」编码，但武器载荷
多了中间一层子对象：

```
+0x000   12 字节 × 105      根表（射程、弹速、冷却这类标量）
+0x4EC   12 字节 × N        子对象区，每个子对象是一组记录，以「全零记录」结尾
+pool    标量值堆
```

定长根表是 **105 槽**（`0x4EC`），不是 `GameObject` 的 127 槽：334 条武器逐条
验证，根槽 0 的值偏移恒指向值堆起点（AK47 `1924`、`BlankWeapon` `1300`、
`Shotgun` `2272`），且所有子对象记录的值偏移都 ≥ `12×105`。

```python
def pool_start(payload):          # 根槽 0 的值偏移就是池起点
    _k, _t, off = struct.unpack_from("<III", payload, 0)
    return off if 12 * WEAPON_SLOTS <= off < len(payload) else min(...)

def sub_objects(payload):         # 全零记录 = 子对象分隔符
    stop, off = pool_start(payload) - 4, 12 * WEAPON_SLOTS
    while off < stop:
        recs = []
        while off < stop:
            key, typ, val = struct.unpack_from("<III", payload, off)
            if key == typ == val == 0:
                off += 12; break
            recs.append((key, typ, val)); off += 12
        if recs: yield recs
```

早前按「`∀i<T: off(i) ≥ 12T` 的最大 T」去猜根表容量，量出 105 / 185 / 189 / 216 /
236 五种结果——那是把子对象当成根表槽位在数。真正的根表恒 105 槽，多出来的都是
子对象。

## 2. 根表字段

| 键 | 含义 | 证据 |
| --- | --- | --- |
| `0xA8A3BBFE` | AttackRange（世界单位） | AK47 150、燃烧瓶 200、守卫坦克炮 150、目标指示器 300 |
| `0x9797D067` | MinimumAttackRange | 多数为 0，曲射武器非 0 |
| `0xE16286CB` | WeaponSpeed（弹速） | 直射武器 `999999`（瞬时命中），燃烧瓶 150 |

## 3. 弹头字段

一个武器可以挂多个弹头（直击 + 溅射两段），所以 `weapon_nuggets()` 返回列表：

| 键 | 类型 | 含义 | 说明 |
| --- | --- | --- | --- |
| `0x7C33E4E9` | float | **Damage** | 这一段弹头的伤害 |
| `0x1182EA06` | float | **Radius** | 溅射半径，`-1` = 无溅射 |
| `0x46486FF1` | u32 | **DamageType** | 与护甲表的 id 同一空间（见 §4） |
| `0xC608ED36` | u32 | DeathType | 死亡表现（烧焦/碎裂），未接 |

弹头有两种存放方式：

- **inline**：弹头就在武器载荷的子对象里（小口径枪械、机枪）；
- **独立资产**：名字是 `<武器 stem>Warhead`，伤害在那条资产的弹头里（坦克炮、
  导弹）。两边的 stem 会差一两个词（`…MissileGroundLauncher` 对
  `…MissileLauncherGroundWarhead`），所以连接取**最长公共前缀**（≥12 字符且
  ≥ 武器名 60%）而不是换后缀。

`--weapondata` 导出的第 8 列 `source` 就是这条判据的结果。

## 4. 伤害类型枚举

护甲表与弹头共用一套 id。V36 用维和步兵两张公开受伤表定下 12 个，V38 用武器名
补齐到 16 个（同一个 id 在大量武器上出现，靠武器用途反推名字）：

| id | 名称 | 代表武器 |
| --- | --- | --- |
| `0x01` | crush 碾压 | 载具碾压 |
| `0x05` | repair 修理 | 维修光束（负伤害） |
| `0x06` | suicide 自爆 | 自爆单位 |
| `0x0D` | sonic 声波 | 声波武器 |
| `0x0E` | none 无 | 不造成伤害的效果 |
| `0x14` | rocket 火箭 | 火箭筒、导弹 |
| `0x15` | small_arms 枪弹 | AK47（载具护甲 ×0.50） |
| `0x16` | cannon 坦克炮 | 守卫者主炮、海啸主炮（载具 ×1.00） |
| `0x17` | detonate 起爆 | — |
| `0x18` | sniper 狙击 | 娜塔莎、忍者 |
| `0x1C` | melee 肉搏 | 武士刀、熊爪 |
| `0x1D` | gun 速射炮 | 方阵快炮 PhalanxGun（载具 ×0.25） |
| `0x1E` | 未定 | 只在少数表出现 |
| `0x1F` | high_explosive 高爆 | 燃烧瓶、天启炮 |
| `0x20` | torpedo 鱼雷 | 潜艇 |
| `0x21` | fragment 破片 | 霰弹枪、破片雷 |
| `0x22` | spectrum 光谱 | 光棱武器 |
| `0x23` | electric 电击 | 磁暴线圈 |
| `0x25` | toxin 毒素 | 毒液 |

`0x15` / `0x16` / `0x1D` 三个最容易混：`0x15` 是步兵枪械（载具 ×0.50、开盾
×0.20），`0x16` 是坦克主炮（载具 ×1.00、步兵 ×1.50），`0x1D` 是高射速机炮
（载具 ×0.25、步兵 ×1.50）。载具护甲表里 `22:1` 这一项就是 `0x16`，两辆坦克
对射恰好走它，所以 §5 的验证不受命名争议影响。

## 5. 数值闭环验证

守卫者坦克 vs 旭日海啸坦克，载具护甲的 `cannon`（`0x16`）倍率是 **1.00**：

```
AlliedAntiVehicleVehicleTech1Cannon   dmg 60  rng 150  type 0x16
JapanAntiVehicleVehicleTech1Cannon    dmg 20  rng 150  type 0x16
```

- 海啸 380 HP ÷ 60 = **6.33 炮**，装填 1 秒 → 约 6.3 秒；
- 守卫者 480 HP ÷ 20 = **24 炮** → 约 24 秒。

设备实测日志与截图：`--es fight` 投下两辆，**6.2 秒**后海啸被击毁
（`destroyed JapanAntiVehicleVehicleTech1`），与 6.33 秒的预测一致。这条链上
三张表（`GameObject` 血量、`WeaponTemplate`/弹头伤害、`ArmorTemplate` 倍率）
互相独立，能对上说明三个字段都没认错。

## 6. 客户端实现

- `tools/object_defs.py --weapondata weapondata.txt --armordata armordata.txt`
  导出两张表（制表符分隔，类型名小写）：

  ```
  # type	weapon	range	damage	radius	dtype	death	source
  alliedantivehiclevehicletech1	AlliedAntiVehicleVehicleTech1Cannon	150	60	-1	22	4	warhead

  # type	dtype:mult,...
  alliedairfield	13:0,24:0,22:1,20:1,23:1,21:1,28:0,29:0.5,30:1,31:1.25,33:1,34:1,35:1,37:0
  ```

- `android/.../WeaponData.java`：读两张表，`weapon(type)` 取主武器，
  `hitDamage(attacker, target)` = `damage × multiplier`。选主武器的优先级是
  「伤害高 → 溅射大 → 名字短 → 射程远」；**名字短优先**是必须的，否则守卫坦克会
  选到共享弹头的 `…Tech1TargetPainter`（射程记录 300、伤害却是同一发炮弹）。
- `TerrainRenderer.stepCombat()`：5 Hz 选最近的敌方目标（水平距离 < `range ×
  modelScale`），冷却到点开火，扣血 = `damage × multiplier`，有 `radius` 时对
  范围内其它敌方全额溅射；血量归零把实例沉到地下并计一次击杀。
- 表现层：血条按比例绿→黄→红三段；每次开火画一条 0.35 秒的曳光带
  （`--ei tracerms N` 可调到 N 毫秒，抓图用）。曳光带关掉深度测试——长距离射击
  在起伏地形上大半截埋在土里，不关就看不见。

启动参数（`TerrainViewerActivity`）：

```bash
adb shell am start -n com.qzrsa.ra3port/.gles.TerrainViewerActivity \
  --es bigpath  /storage/emulated/0/Android/data/com.qzrsa.ra3port/files/s01.big \
  --es mapname  data/maps/official/camp_s01_leningradcanals_rao/camp_s01_leningradcanals_rao.map \
  --ef dist 0.40 --ef pitch 1.15 --ez freeze true --ei tracerms 3000 \
  --es fight 'alliedantivehiclevehicletech1,japanantivehiclevehicletech1'
```

`--ez combat false` 关掉自动交战，`--es fight a,b` 双方各投一个（阵营由名字前缀
决定，所以必须投**双方**才会打起来）。

## 7. 还没解

- **装填时间（ClipReloadTime / ClipSize）**。根表只有 14 个有值的槽位、全是射程/
  弹速一类量纲，子对象的 29 个键里也没有落在「0.2~12 秒」区间的（`tools/weapon_slots.py`
  把两种表的键、类型、取值分布都打出来过）。客户端用 `CADENCE = 1.0f` 占位。所以「谁的 DPS 高」现在只能比单发伤害，不能比
  射速；上面 6.2 秒的验证也只是「6 炮 × 1 秒」这种粗略吻合。
- **伤害衰减曲线**。RA3 有按距离衰减的弹头，字段还没定位，现在按全额结算。
- **`0x1E` 伤害类型**没命名。
- **对象 ↔ 武器 / 护甲仍是命名连接**。载荷里的引用是 32 位哈希，回搜零命中
  （见 `OBJECT_DEFS.md` §5 末尾），现在靠 `<单位名>` 前缀与 `<类型>Armor` 后缀
  推断。好处是 125 个可建造类型里 60 个能连上武器，坏处是同前缀的变体（`_Veteran`、
  `_Collapse`）需要人工规则。

## 8. 复现

```bash
cd ra3-android-port

# 武器伤害表（类型 / 武器 / 射程 / 伤害 / 溅射 / 伤害类型 / 死亡类型 / 弹头来源）
python tools/object_defs.py --weapondata weapondata.txt

# 护甲倍率表（按对象类型展开）
python tools/object_defs.py --armordata armordata.txt

# 导出的表按类型名过滤即可看某单位的火力
grep '^alliedantivehiclevehicletech1' weapondata.txt
```

注意 `source` 列：`warhead` 的武器自己的载荷里没有 `Damage`（伤害在
`…Warhead` 资产里），`inline` 的才有——直接对武器载荷调 `weapon_nuggets()`
只会对后者返回结果。

前置的 `static_manifest.raw` / `static.bin.raw` 见 `OBJECT_DEFS.md` §4。
