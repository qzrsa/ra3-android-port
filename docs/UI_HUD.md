# HUD 布局与皮肤

原版 `Apt.big` 的 `PackedImages` 里那套面板图至今没有解出（见
`REVERSE_LOG.md` V51）。现在屏幕上的黄铜框全部由 `HudSkin` 在运行时画：
斜角、双层描边、内凹井、危险条纹、铆钉。所有面板都走 `HudPanel`
或 `HudSkin.panel()`，因此**新加一个 HUD 块时不要自己写
`GradientDrawable`**——那样画出来的是 Android 按钮，不是 RA3 的金属。

## 屏幕结构

以 1920×1080 截图为基准：

| 区域 | 类 | 位置 |
|---|---|---|
| 小地图模块 | `MinimapView` + `PowerBar` + 两个开关 | 右上，`HudPanel(STRIPES_LEFT\|RIVETS)` |
| 建造面板 | `BuildBar` | 右下，指令行 / 阵营页签 / 建造格 / 生产进度 |
| 协议（超级武器）栏 | `AbilityBar` | 左中下，`HudPanel(RIVETS)` 包裹 |
| 等级徽章 | `levelText` + 经验刻度 | 左下 |
| 编队栏 | `GroupBar` | 底部居中，9 块板 |
| 功能 chip | `PlateButton` | 小地图**左侧**的竖列 |

侧栏宽度 `columnDp = clamp(21% 屏宽, 118, 158)dp`，小地图高度
`mapDp = clamp(30% 屏高, 92, 150)dp`。`HudPanel` 在 `onSizeChanged` 里按最终
像素尺寸重绘边框，斜角和铆钉不会被拉伸。

## V130：三处粗糙点

1. **协议栏没有面板**。6 张卡直接压在地形/水面上，而其它 HUD 块都有框。
   现在包进 `HudPanel(RIVETS)`；只用铆钉不加危险条纹，否则 6 格高会变成
   一条贯穿屏幕的黄黑梯子。
2. **未选中的阵营页签太暗**。`BRASS_DIM`(#8F8A68) 在深板面上约 4:1，
   11sp 粗体实机发糊。改成全亮 `BRASS`(#D9C88E)；选中态由红色强调条
   与更亮的板面表达。
3. **指令键字形过大**。扳手 76% 键宽、`$` 约 96% 键高、特殊能力 89%，
   橄榄底色几乎看不见，整行像三团红块。收到 66% / 58% / 70%。

左上角的 `1.61GB(77%) / CPU温度` 不是本项目画的，是手机自带性能监视器。

## V131：功能 chip 压住小地图

`大厅 / 目标 / 区域 / 脚本` 四个 chip 原来都挂在 `rightMargin=8dp`，
正好叠在小地图面板上。1920×1080 截图里 `目标`、`区域` 两块盖住了地图
图像右侧约 40%，等于把侦查信息遮掉。

修法：四个 chip 改用 `PlateButton`（`HudPanel(COMPACT)` 包 label，边框
与其余面板一致），并统一移到小地图左侧：

```java
final int chipRight = dp(columnDp + 12);
```

小地图面板 `rightMargin=4dp`、宽 `columnDp`，所以 chip 右边缘落在地图
面板左边缘外 8dp，任何受支持的栏宽下都不会相交。位置仍在屏幕顶部，
不占用战场中心。

## 验证

设备恢复连接后：

```bash
SERIAL=192.168.111.5:33319 tools/verify_ui.sh
```

脚本会安装 APK、启动 s01 战役图、截 1920×1080 图到 `build/ui/after.png`，
再用 `tools/hud_diff.py` 对 `build/shot_imp_a.png`（改动前）分区比较。
`shot_diff.py` 是给渲染改动用的，它明确屏蔽 HUD，不能用于 UI 验收。
分区比较会跳过手机性能浮层，但仍会把数字变化（资金、计时器、编队人数）
算作轻微差异；重点看 `strong>64` 一列。
