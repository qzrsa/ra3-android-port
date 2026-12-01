# 逆向移植实时记录（追加写入，勿覆盖）

## 2026-12-01 10:29:47 +08:00

**状态**：资产层已完成；引擎层处于静态勘察阶段；尚无原生引擎代码。

**本轮命令**

```bash
python tools/analyze_pe.py "D:/Command and Conquer Red Alert 3/RA3.exe" --out analysis/ra3_exe_triage.json
python tools/analyze_pe.py "D:/Command and Conquer Red Alert 3/Data/ra3_1.12.game" --out analysis/ra3_game_triage.json
python tools/extract_type_names.py "D:/Command and Conquer Red Alert 3/Data/ra3_1.12.game" analysis/ra3_engine_type_names.txt
```

**观察（实测）**

- `RA3.exe`：x86 PE32，2,542,080 字节，入口 RVA `0x1480`，207 个导入、0 个导出；导入仅为 KERNEL32/USER32/GDI32/ADVAPI32/msvcrt/SHELL32/SHLWAPI/COMCTL32；字符串含 `RA3BarLauncher:*`。判定为启动栏/启动器，不是引擎主体。
- `ra3_1.12.game`：x86 PE32，9,306,112 字节，`.text` 8,151,040 字节，入口 RVA `0xd398d`，475 个导入、498 个导出。导入包含 `d3d9.dll`、`d3dx9_35.dll`、`DSOUND.dll`、`XINPUT1_3.dll`、`MSVCR80.dll`、`MSVCP80.dll`、`WS2_32.dll`、`NETAPI32.dll`、`WINMM.dll`、`ole32.dll`。这是引擎主体。
- 从引擎 PE 中提取到 1,142 个 C++/注册类型名（其中 379 个含 `ModuleData`），如 `AIAestheticsManager`、`AIBuildManager`、`AIMicroManager`。这些名字是重建原生子系统清单的直接证据。
- 资产层：35 个 `.big` 归档、17,783 个条目全部通过偏移/大小校验；BIG4/BIGF 解析器已在 PC 与安卓端验证，提取文件 MD5 一致。

**判定**

- 逆向移植的可行路径：以 `ra3_1.12.game` 的行为为参照，按类型名/数据表重建原生 C++ 子系统；D3D9/DSOUND/XINPUT/WS2_32 是必须替换的平台接口。
- 当前没有反编译函数级控制流，也没有原生渲染实现；本轮只建立可复现的事实基线。

**下一步**

1. 从类型名清单分组出 AI/渲染/网络/对象系统模块，写入 `docs/NATIVE_PORT_PLAN.md`。
2. 选取一个小子系统（例如 BIG 读取 + TGA 纹理加载）做原生 C++ 实现与 PC 端验证。
3. 每次改动继续追加本记录并提交推送。

## 2026-12-01 10:22 +08:00

**状态**：确认红警2 目录只有一个 WebView/H5 APK（包名 `com.uz.hj2h5`，ra2web 网页引擎，无 `.so`），不是原生移植；与红警3 的逆向路线无直接复用关系。
