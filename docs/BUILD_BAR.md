# 建造栏（Build Bar）

侧栏是移植版里第一块「玩法」而不是「渲染」的东西。它没有手写单位表：按钮出现
与否完全由解出来的资产决定，因此游戏里能造什么、造多久、花多少钱，与正版一致。

```
static.bin ──object_defs.py --stats──▶ gamedata.txt ──GameData──▶ BuildBar ──▶ TerrainRenderer.requestSpawn()
```

## 1. 数据从哪来

| 栏位 | 来源 |
| --- | --- |
| 按钮存在 | 清单里有 `LogicCommand:Command_Construct<类型>`（125 条） |
| 价格 / 工期 | `GameObject` 根表的 `BuildCost`(int) / `BuildTime`(float) |
| 血量 | 根表 `MaxHealth`(float)，用于血条与信息栏 |
| 阵营 | 类型名前缀 `Allied` / `Soviet` / `Japan` |
| 类别 | 名字里的建筑词表，以及 `infantry` / `vehicle` 谁在后面 |
| 科技级 | 名字里的 `Tech1` / `Tech2` / `Tech3` |
| 显示名 | 去阵营前缀 + 拆驼峰，保留原始大小写（`AlliedPowerPlant` → `Power Plant`） |
| 武器 | `<单位名>` 前缀匹配到的 `WeaponTemplate` 名 |

字段的证明过程见 `docs/OBJECT_DEFS.md` §2 / §5 / §7。

排序是「建筑 → 步兵 → 载具 → 空军 → 海军」，同级内按科技级、再按价格。
**这不是游戏原本的侧栏顺序**：`LogicCommandSet` 的载荷只有一个 `N` 加 `1..N`
的序号数组（见 `docs/REVERSE_LOG.md` V37），真正的按钮排布不在这条流里。

## 2. 生产与落位

- 点按钮 → 扣钱、开始计时（`BuildTime` 秒，0 按 1 秒处理），底部进度条走完即交付。
- 交付走 `TerrainRenderer.requestSpawn(类型)`：UI 线程只入队，GL 线程在下一帧
  开头取出来落位，实例数组按需增长一格（它们原本只按地图对象数量分配）。
- 落点在地图相机焦点周围 0.06–0.12 个场景单位的小环上，Y 取地形高度
  （`groundY` 用保留下来的高度场采样）。落位后自动选中，头顶出现血条。
- 载具/步兵会立刻进入可移动状态，可以直接框选后点地面下令——这条链路复用
  V32 的路径点逻辑。

## 3. 实机验证

`192.168.11.111:5555`，教程图（`tutorial_controls_smith`），`dist 0.45`：

```
gamedata: 505 objects
spawn alliedbarracks model=34 at 0.060,0.074,0.000 (instances 6)
spawn alliedpowerplant model=28 at -0.066,0.074,0.061 (instances 7)
```

截图：`docs/build-bar.png`（整屏，含侧栏与两座已交付建筑）、
`docs/build-bar-spawn.png`（兵营/电厂近景，均稳稳坐在地面上）。

## 4. 已知缺口

- **没有经济**：起始资金固定 10,000，只扣不进，没有矿车/精炼厂收入。
- **没有建造前置**：任何阵营的任何可建造类型都能直接点，不检查科技级、
  不检查是否有对应的生产建筑。`BuildList` 模块的引用同样是哈希。
- **侧栏顺序是排出来的**，不是读出来的（见上）。
- **没有本地化字符串**：按钮文字是类型名，中文名要从 `gamestrings.csf` 那条链
  取（`data\gamestrings.csf` 已经能提取，映射还没做）。
- 交付物只有一格生产队列，与原作的「每个生产建筑一条队列」不同。
