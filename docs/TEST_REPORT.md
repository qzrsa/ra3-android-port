# 实测记录（2026-12-01）

## 环境

- PC：Windows，本地游戏目录 `D:\Command and Conquer Red Alert 3`（Data 下 35 个 `.big`，合计约 9.6 GB）
- 构建：JDK 17.0.21、Gradle 8.2、AGP 8.2.2、Android SDK 36 / build-tools 36.1.0
- 测试机：`192.168.11.111:5555`，SCG23，arm64-v8a，Android 14（API 34）

## 已验证

1. `python tools/big_tool.py manifest "D:/Command and Conquer Red Alert 3/Data"` → 35 个归档、17,783 个条目、0 错误。
2. `python tools/big_tool.py extract ... Maps12.big --out extracted` → 提取 `data/mapmetadata.manifest`（187 字节）。
3. `gradle assembleDebug` → `BUILD SUCCESSFUL in 36s`，生成 app-debug.apk。
4. `adb install -r app-debug.apk` → Success。
5. `adb shell am start -n com.qzrsa.ra3port/.MainActivity --es bigpath /sdcard/Android/data/com.qzrsa.ra3port/files/English.big`
   → App 界面显示：`归档 English.big: BIG4, 1 条目, 53 字节索引`，条目 `data\gamestrings.csf (383779 B @64)`。
6. 点击「3. 提取条目到应用目录」→ 生成 `files/extracted/data/gamestrings.csf`；点击「4. 生成启动脚本」→ 生成 `files/ra3_launch.sh`（471 字节）。
7. 校验：PC 端与手机端提取文件的 MD5 均为 `e33d6dc31f040b0ac618f5538f7e4f29`（383,779 字节）。
8. 界面截图：`docs/device-test.png`。

## 未验证 / 遗留条件

- 测试机未安装 Winlator、Mobox、Termux+Box64，App 显示「兼容层：未安装」，因此未在原版 `RA3.exe` 层面启动游戏。
- 把完整 Windows 游戏目录与 Box64/Wine 运行库放进设备后，可用生成的 `ra3_launch.sh` 继续验证。
- `.big` 中游戏自定义压缩条目（如 `L280`/`L253`）仅提取原始字节，未做解码。
