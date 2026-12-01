# 红警3 原生移植路线（基于逆向事实）

证据：`analysis/ra3_exe_triage.json`、`analysis/ra3_game_triage.json`、`analysis/ra3_engine_type_names.txt`。

## 平台接口替换清单

| Windows 引擎接口 | 安卓原生替代 | 难度 |
| --- | --- | --- |
| `d3d9.dll` / `d3dx9_35.dll` | OpenGL ES 3.2 / Vulkan（自建渲染层） | 高 |
| `DSOUND.dll` | AAudio / OpenSL ES | 中 |
| `XINPUT1_3.dll` | 触摸映射 + 蓝牙手柄 | 中 |
| `WS2_32.dll` / `NETAPI32.dll` | POSIX socket + Android 网络权限 | 中 |
| `.big` / `.bin` / `.tga` 资源 | 已有 BIG 解析器，补 TGA/纹理解码 | 低 |

## 从类型名得到的子系统分组（首批）

- AI 决策：`AIAestheticsManager`、`AIBuildManager`、`AIEconomyManager`、`AIMicroManager`、`AIPersonalityManager`、`AIRebuildableStructureManager`
- 对象/模块：`AIAestheticsManager`、`AIGateUpdateModuleData`、`BeamTargetModuleData`、`ReplaceModule`、`InheritableModule`（共 379 个 `ModuleData` 名称）
- 地图：`GameMap`、`MapObject`、`MapAnalysisType`

## 分期

- **V0（已完成）**：资产格式逆向、Python/Java BIG 解析器、安卓启动器、静态 triage 记录。
- **V1（进行中）**：原生 C++ 读取 BIG + TGA，在 Android 上渲染一张地图。已完成：BIG 原生读取、JNI 打包、PC/手机 CRC 交叉校验；待完成：RA3 自定义 TGA 解码与 OpenGL ES 渲染。证据见 `docs/NATIVE_LAYER.md`。
- **V2**：按类型名重建对象/模块数据驱动的实体系统与 AI 行为，实现遭遇战最小闭环。
- **V3**：联网与战役完整流程。

## 验证纪律

- 每个阶段先写可复现命令与实测输出，追加到 `docs/REVERSE_LOG.md`，再提交推送。
- 不以推测充当结果；未执行的步骤标记为「未执行」。
