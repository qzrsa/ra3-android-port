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

- **表里夹空槽**。`(0, 0, 0)` 是哈希表的墓碑，不是表尾；按偏移越界才是表尾。
  早期把空槽当终止，只读到 126 条，实际 651 条。
- **同一 key 可以出现多次**，类型不同、偏移不同（`0x5011B1A4` 既有 int 也有
  float）。说明表不是「名字 → 值」的字典，而是按模块顺序铺开的属性流；
  同名字段在不同模块里各有一份。
- **字符串值带命名空间前缀**：`Name:SovietScoutInfantry`、`Type:Soviet…`、
  `Desc:Soviet…`。所以值堆里能直接读出实例名。
- **表尾没有显式计数**。按偏移越界才停；越过表尾后值堆字节会被读成「看起来
  像记录」的三元组，`scalar()` 取第一条命中所以不受影响，`--dump` 则会多打
  一些噪声——它只用于探路，不是 schema。

键名哈希**不在** `WBStringHashes_12.big` 的 `stringhashes.xml` 里：那张表
60,792 组对照（`INSTANCEID` / `TYPEID` 两张）是资源实例 id，试过的键哈希
（`0xF97E6EE0`、`0x645864F3` 等）全部查不到。字段名目前只能靠数值特征反推。

## 2. 已确认的两个字段

用已知对象交叉验证得出（命令见 §4）：

| 键 | 含义 | 证据 |
| --- | --- | --- |
| `0x5011B1A4` | **BuildCost**（造价） | 兵营 500、战车工厂 2000、基地 5000、电厂 800、机场 1000、超武 3000、精炼厂 2000（日本 2500）、高级防御 1200；单位侧 维和步兵 200、防空舰 1800、攻城舰 2000、反建筑车 1400 |
| `0xB520DA85` | **建筑血量** | 兵营/精炼厂/机场/电厂 2000、基地 5000；`_Collapse`、`_Debris` 废墟一律 0；单位一律 0 |

造价这一列和公开资料里的 RA3 数值逐条对得上，是这套格式第一次被真正读出
来的游戏数据。

## 3. 尚未解决

- **单位血量**不在扁平表里：`0xB520DA85` 在步兵/载具/舰船上恒为 0，只有建筑
  有值。合理的解释是单位的 `HealthModuleData` 被写成嵌套子表，需要递归解析
  值堆里的子节点（值偏移处可能又是一张 12 字节表）。
- 键名哈希函数仍未破解，因此字段只能按「行为」命名，不能按原 schema 命名。
- `0xE2FBAA33` 在全部 505 条里恒为 150，`0x39BC62CF` 呈「步兵 150/30/100、
  舰船 1200、基地 4000」的分布，都不是血量；后者更像死亡伤害（建筑倒下时的
  爆炸伤害），未最终确认。

## 4. 复现命令

```bash
# 全部 505 个对象的名字、血量、造价
python tools/object_defs.py

# 换一个字段看（十六进制键）
python tools/object_defs.py --prop 0x39bc62cf

# 逐条列某个对象的属性（按值偏移排序，空行分隔模块）
python tools/object_defs.py --dump SovietScoutInfantry

# 导出 CSV 给后续玩法层用
python tools/object_defs.py --csv objects.csv
```

前置：`static_manifest.raw` 与 `static.bin.raw` 是两条流的解压结果：

```bash
native/native_probe.exe stream "../Data/StaticStream.big" 'data\static.manifest' static_manifest.raw
native/native_probe.exe stream "../Data/StaticStream.big" 'data\static.bin' static.bin.raw
```

实测输出节选：

```
loaded 505 GameObject definitions
AlliedAirfield                  2000   1000
AlliedConstructionYard          5000   5000
SovietBarracks                  2000    500
SovietPowerPlant                2000    800
```
