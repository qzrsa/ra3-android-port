# 脚本格式（PlayerScriptsList）

RA3 地图把任务逻辑放在 `PlayerScriptsList` 一个 chunk 里：每个玩家一棵脚本树，
树上是 `ScriptGroup` 分组和 `Script` 脚本，每个脚本带条件表和动作表。
这是原生路线里第一个能读到"地图到底会做什么"的层，此前只有目标文本
（`MissionObjectives`，V119）和触发区域几何（`TriggerAreas`，V120）。

实测规模：cannes 163924 字节 / 10 玩家 / 53 组 / 258 脚本 / 390 条件 / 1011 动作；
s01 235599 字节 / 8 / 38 / 456 / 684 / 1701；第三方图 37184 字节 / 9 / 6 / 86 / 102 / 335。

## 关键前提：类型索引来自名字表

chunk 类型字段不是固定常量，而是 **本图 `CkMp` 名字表的索引**。同一份格式在
不同地图上索引完全不同，读表之前硬编码任何值都只对一张图有效：

| 类型 | cannes | s01 | 第三方图 |
|---|---|---|---|
| `PlayerScriptsList` | 72 | 69 | 42 |
| `ScriptList` | 73 | 70 | 43 |
| `ScriptGroup` | 74 | 84 | 53 |
| `Script` | 75 | 71 | 44 |
| `ScriptAction` | 79 | 75 | 48 |
| `ScriptActionFalse` | 84 | 111 | 无 |
| `OrCondition` | 76 | — | — |
| `Condition` | 77 | — | — |

第三方图没有 `ScriptActionFalse`，所以解析器必须容忍缺失。

## 容器

```
PlayerScriptsList payload
  repeat until EOF:
    [u32 ScriptList][u16 version=1][u32 size][tree[size]]
```

`size` 是这棵树的字节数，**不是玩家数量**。cannes 第一个玩家 `size=114974`，
正好是首棵树结束的位置；它还有一个 `size=0` 的空玩家（第 2 个）。

三张图都能一路走到 EOF 且不剩字节，这是结构正确的主要判据：

| 图 | 玩家 | 节点 | 消耗/总量 |
|---|---|---|---|
| cannes | 10 | 311 | 163924 / 163924 |
| s01 | 8 | 494 | 235599 / 235599 |
| 第三方 | 9 | 92 | 37184 / 37184 |

## 节点

```
node =
  [u32 ScriptGroup|Script][u16 version][u32 size][u16 nameLen][ascii name]
  [body: size - 10 - nameLen]   ; 节点自身从起点占 10 + size 字节
body =
  [u16 numChildren][children...][tail]
```

- 名字是 **u16 长度 + 单字节 ASCII**（不是 UTF-16）。长度 2..80，首字符是字母。
- `ScriptGroup`（v3）可嵌套 `ScriptGroup` 或 `Script`，如
  `Info Boxes` → `Info Boxes - Activate` → `Info Boxes - Activate - Area A` → `… - Bribe`。
- `Script`（v4）`numChildren` 恒为 0。canines 最长链路是
  `Setup` → `Setup - Difficulty` → `… - EASY`。
- `tail` = 节点末尾减去子节点解析结束位置，即节点自己的数据。组也有 tail（组级
  标志/条件），不要当成解析残留。
- 少数节点的 `size` 不含那 10 字节前缀（实测 265 个间隙里 8 个差 10，1 个差 20）。
  跳转落不到合法头上时，再试 +10 重新锚定。

## 条件与动作

脚本 tail 里先是条件表，再是动作表，两块**同一个块框架**：

```
block =
  [u32 Condition|OrCondition|ScriptAction|ScriptActionFalse]
  [u16 version][u32 size][body: size - 10]
body =
  [u32 ?][u8 ?=3][u8 typeIndex][u16 0][params...]
```

**`typeIndex` 在 body+5**，同样索引名字表，所以条件名和动作名直接来自文件，
不需要枚举字典。实测三图 2712 个动作类型字节全部映射成功、无一落空——
偏移错一位就会变成乱码而不是 `SET_FLAG`。

- `OrCondition` 是外壳，body 里含若干 `Condition` 子块；解析条件时要把 OR 组
  展开成叶子。
- `ScriptActionFalse` 是"否则"分支（`v4` 的 else 动作），与 `ScriptAction`
  同构，只是类型不同。
- 条件和动作的起点**不能假设**：脚本体开头是注释和 5 个标志字节，真正的条件
  区间要在 body 里搜索，取"能连续走到脚本末尾"的那一段，靠这个排除误命中。

### 实测高频类型（cannes）

| 条件 | 次数 | 动作 | 次数 |
|---|---|---|---|
| `FLAG` | 134 | `SET_FLAG` | 123 |
| `TIMER_EXPIRED` | 88 | `SET_MILLISECOND_TIMER` | 109 |
| `CONDITION_TRUE` | 66 | `ENABLE_SCRIPT` | 105 |
| `PLAYER_HAS_OBJECT_COMPARISON` | 18 | `PLAYER_LOCK_PLAYER_TECH` | 101 |
| `SKIRMISH_PLAYER_HAS_UNITS_IN_AREA` | 11 | `ALLOW_DISALLOW_ONE_BUILDING` | 84 |
| `HAS_FINISHED_VIDEO` | 11 | `NAMED_DELETE` | 54 |

语义自洽的例子：

```
Setup - CoOp            条件 PLAYER_IS_HUMAN_OR_AI_PERSONALITY → SET_FLAG ×2
Setup - Econ (Hard)     条件 CONDITION_TRUE                    → PLAYER_SET_MONEY ×2
Setup - Navy Un-Bribable 条件 CONDITION_TRUE                   → TEAM_CHANGE_OBJECT_STATUS ×7
Setup - Difficulty - EASY 条件 CONDITION_TRUE                  → TEAM_DELETE ×4 + NAMED_DELETE ×38
```

## 已解 / 未解

已解：容器、玩家、组、脚本、条件名、动作名、`do`/`false` 分支、数量与顺序。

未解：`body+5` 之后各动作/条件**参数值**的格式。参数是命名键值对（`body[0..3]`
常见 `teamUnitExperienceLevel1`、`AssetList`、`playerEnemies` 等键名索引），但键
之后的类型标记与取值长度随动作变化，还没有逐动作表。不解析参数也能给出"这个
脚本在什么条件下做什么"，已经足够读懂地图逻辑。

## 工具

| 工具 | 用途 |
|---|---|
| `tools/script_tree.py` | 解析玩家/组/脚本树，`--csv` 导出，终点对账 |
| `tools/script_dump.py` | 输出可读的 条件 → 动作，`--grep` 过滤、`--csv` 导出 |

两图/三图对账与全量动作映射是这两个脚本的自检，不需要额外的验证脚本。
