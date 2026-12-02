# 字符串表（gamestrings.csf）与中文化

游戏里所有看得见的文字都在 `Data/*.big` 的 `data\gamestrings.csf` 里。中文零售
版的这条记录是 `ChineseT.big` 的第 2 条，**10,484 条标签**，未压缩。

```bash
python tools/big_tool.py extract "D:/Command and Conquer Red Alert 3/Data/ChineseT.big" \
  --out csf_tmp --name "data\gamestrings.csf"
python tools/csf.py csf_tmp/data/gamestrings.csf          # 全部打印
python tools/csf.py csf_tmp/data/gamestrings.csf 守护      # 按标签名过滤
```

## 1. 容器格式

小端，定长头 + 标签链：

```
" FSC"        u32 version(3)  u32 labels  u32 strings     u32 u32（保留）
" LBL"        u32 值个数       u32 名字长度  char[名字长度]
  " RTS"      u32 长度（单位是 16 位字，不是字节）  <长度×2 字节>
  …（值个数个；若值个数的最高位为 1，每个值后面还跟一个 4 字节音频名）
```

两个和直觉不一样的地方：

1. **长度字段数的是 16 位字**。按字节读会让后面每一条标签错位（第一次试就报
   `bad label magic at 88`）。
2. **每个 16 位字都做了按位取反**。`[` 存成 `0xFFA4`、`请` 存成 `0x7408`，
   直接按 UTF-16LE 读出来是 `｡｢｣` 这种半角日文乱码。取反之后才是正常汉字：

   ```
   a4ff afff 8dff 90ff …  →  [ProductName] 安装
   2765 5881 f700 d9ff …  →  高级（&D）
   ```

   所以 `decode()` 只有一句：每个 `u16` 异或 `0xFFFF` 再拼字符串。ASCII 段落
   看起来是「字节 + 0xFF」，只是 `0x00XX ^ 0xFFFF == 0xFFXX` 的副作用。

> 英文版 `English.big` 里同名记录是 **EA RefPack 压缩**的（头 `10 FB`），要先解压
> 再按上面的格式读；中文版这条没压缩，可以直接读。

## 2. 标签命名空间

| 前缀 | 条数 | 用途 |
| --- | --- | --- |
| `DIALOGEVENT` | 1,599 | 战役/教程台词 |
| `SUBTITLE` | 1,488 | 过场字幕 |
| `APT` | 1,306 | 遭遇战界面（排名、选项） |
| `GUI` | 984 | 按钮、菜单 |
| `DESC` | 703 | 单位/建筑的说明文 |
| **`NAME`** | **543** | **单位、建筑、技能的显示名** |
| `TOOLTIP` | 379 | 悬停提示 |
| `SCRIPT` | 348 | 脚本用串 |
| `MISSIONOBJ` | 346 | 任务目标 |

## 3. 对象 ↔ 显示名

`NAME:` 后面就是**类型名全大写**，不需要任何哈希：`AlliedBarracks` →
`NAME:ALLIEDBARRACKS`。505 个 `GameObject` 里 **129 个**能对上，比例低不是解析
漏了——剩下的是废墟、升级件、脚本道具，屏幕上从来不会出现名字。

```
AlliedBarracks                新兵训练营
SovietBarracks                军营
JapanBarracks                 瞬息道场
AlliedAntiVehicleVehicleTech1 守护者坦克
JapanAntiVehicleVehicleTech1  海啸坦克
AlliedAntiInfantryInfantry    维和步兵
SovietAntiInfantryInfantry    征召兵
AlliedPowerPlant              发电厂
AlliedConstructionYard        建造基地
```

这 129 个正好覆盖 `Command_Construct` 的可建造清单，所以侧栏能全中文。

## 4. 接进客户端

`--stats` 多导第 11 列 `zh`：

```bash
python tools/object_defs.py --stats gamedata.txt \
  --csf csf_tmp/data/gamestrings.csf
# wrote gamedata.txt (129 of 505 objects translated)
adb push gamedata.txt /sdcard/Android/data/com.qzrsa.ra3port/files/gamedata.txt
```

- `GameData.Row.zh` 收这一列（可能为空），`GameData.display(type)` 优先返回它，
  没有就退回去驼峰的类型名。所以**不用改调用方语义**：没翻译的类型照旧显示英文。
- `BuildBar` 的按钮、生产状态、资金不足提示都走 `nameOf()` → `display()`；
  `TerrainRenderer` 的选中行、框选摘要同样。
- 实机：按钮变成「新兵训练营 / 指挥中心 / 多功能步兵炮塔 / 发电厂」，出货提示
  「已交付 新兵训练营，右键拖动框选后点地面即可下令」，见
  `docs/build-bar-chinese.png`。

## 5. 还能接着用

- `DESC:` 是单位说明文，可以直接接到选中面板的第二行。——已接（V40.5）：
  `--stats` 多导第 12 列 `desc`，`GameData.description()` 进选中信息，
  截图 `docs/selection-desc.png`。
- `TOOLTIP:` 给按钮做长按提示。
- `HOTKEYNAME:` 是热键名，做键位映射时要。
- `GUI:` 里有原版按钮文案（`GUI:BUILD` 之类），比自造的界面词更贴近原作。
- 技能名（`NAME:ABILITY…`）已经在同一张表里，接特殊技能时不用另找。
