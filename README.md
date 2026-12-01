# RA3 Android Port（红警3 安卓移植工程）

## 结论

- **源码级原生移植不可行**：`D:\Command and Conquer Red Alert 3` 是零售 Windows 安装，只有 x86 PE 可执行文件和 9.6 GB `.big` 资源包，没有 SAGE 引擎源码；在合理时间内无法重写渲染、寻路、网络与游戏逻辑。
- **兼容层路线可行**：在 ARM64 安卓上用 Box64/Wine（Winlator、Mobox 或 Termux+Box64）运行原版 `RA3.exe`。本仓库提供这条路线所需的资源解析工具、安卓启动器、启动脚本生成与验证记录。

## 已实测完成

| 项 | 结果 |
| --- | --- |
| BIG4/BIGF 容器解析 | 本地 33 个归档全部通过偏移/大小合法性校验（`tools/big_tool.py manifest`） |
| 条目提取 | 按资源名从归档流式提取到指定目录，路径穿越已过滤 |
| 安卓工程 | Java + Android SDK 36 / AGP 8.2.2，无第三方依赖，可构建 debug APK |
| 测试机 | `192.168.11.111:5555`（SCG23，arm64-v8a，Android 14），adb 连接正常；APK 已安装并在机上完成解析/提取/脚本生成，详见 `docs/TEST_REPORT.md` |
| 原生层 | C++17 BIG 读取器编译为 ARM64 `.so` 并打包；测试机 JNI 自检 MATCH（CRC32 `52dce7b0`），详见 `docs/NATIVE_LAYER.md` |

## 目录

- `tools/big_tool.py`：Python CLI，`info` / `list` / `extract` / `manifest`。
- `android/app/src/main/java/.../BigArchive.java`：同一格式的 Java 实现，供 APK 使用。
- `android/app/src/main/java/.../MainActivity.java`：资产选择、解析、提取、兼容层检测、启动脚本生成。
- `assets/asset-manifest.json`：本地资源盘点结果（归档、条目数、样例路径）。
- `tools/analyze_pe.py` / `tools/extract_type_names.py`：二进制静态 triage 与类型名导出。
- `analysis/`：PE 静态分析 JSON 与引擎类型名清单。
- `docs/BIG4_FORMAT.md`：容器格式说明。
- `docs/REVERSE_LOG.md`：逆向移植的实时本地记录（追加写入）。
- `docs/NATIVE_PORT_PLAN.md`：基于逆向事实的原生移植分期方案。
- `docs/NATIVE_LAYER.md`：C++17 原生层、JNI 打包与设备实测结果。

## 使用

PC 端盘点与提取（Python 3.9+）：

```bash
python tools/big_tool.py info  "D:/Command and Conquer Red Alert 3/Data/Core12.big"
python tools/big_tool.py list  "D:/Command and Conquer Red Alert 3/Data/Maps12.big"
python tools/big_tool.py extract "D:/Command and Conquer Red Alert 3/Data/Maps12.big" --out extracted
python tools/big_tool.py manifest "D:/Command and Conquer Red Alert 3/Data" --out assets/asset-manifest.json
```

安卓端构建与安装（JDK 17 + Gradle 8.2+ + Android SDK）：

```bash
cd android
gradle assembleDebug
adb connect 192.168.11.111:5555
adb -s 192.168.11.111:5555 install -r app/build/outputs/apk/debug/app-debug.apk
adb -s 192.168.11.111:5555 shell am start -n com.qzrsa.ra3port/.MainActivity
```

把一个小归档放进应用私有外部目录后可直接让 App 解析：

```bash
adb -s 192.168.11.111:5555 push English.big /sdcard/Android/data/com.qzrsa.ra3port/files/English.big
adb -s 192.168.11.111:5555 shell am start -n com.qzrsa.ra3port/.MainActivity \
  --es bigpath /sdcard/Android/data/com.qzrsa.ra3port/files/English.big
```

## 真正跑起原版游戏还需要的条件

1. 安装 Winlator/Mobox 或 Termux + Box64 + Wine（含 D3D9 支持）；APK 只检测并生成脚本，不捆绑这些运行库。
2. 把完整 Windows 游戏目录（约 10 GB）放到手机 `~/ra3`（或兼容层容器内对应路径）。
3. 用兼容层的输入映射配置触摸操作；原版 UI/字体很小，需要外接键鼠或自定义映射。
4. 性能取决于 SOC；大量粒子与战役地图可能掉帧。

## 已知限制

- 提取的是归档中**原始存储字节**；部分条目由游戏自行压缩（`L280`/`L253` 等），本工具不解码。
- 没有实现 D3D9 → OpenGL ES/Vulkan 的转换，也没有重新实现游戏逻辑；这不是开源引擎重写。
- 启动脚本需要用户自行准备 Box64/Wine 运行库与游戏文件，脚本本身会做存在性检查。
