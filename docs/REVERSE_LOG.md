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

## 2026-12-01 10:46:14 +08:00

**状态**：V1 原生资源层完成并在测试机跑通；纹理解码未实现。

**本轮命令**

```bash
zig c++ -std=c++17 -O2 -Iinclude tools/native_probe.cpp src/big_archive.cpp -o native_probe.exe
bash native/verify.sh <zig.exe> "D:/Command and Conquer Red Alert 3/Data/Maps12.big" 'data\mapmetadata.manifest' <extracted-tga>
clang++ --target=aarch64-linux-android34 -std=c++17 -O2 -shared -fPIC -static-libstdc++ \
  -Iinclude -Iandroid -I<jdk>/include android/ra3_jni.cpp src/big_archive.cpp -o libra3native.so
gradle assembleDebug
adb -s 192.168.11.111:5555 install -r app-debug.apk
adb -s 192.168.11.111:5555 shell am start -n com.qzrsa.ra3port/.MainActivity \
  --es bigpath /sdcard/Android/data/com.qzrsa.ra3port/files/English.big --ez nativecheck true
```

**观察（实测）**

- 原生 C++ BIG 读取器编译成功；`selftest` 提取 `Maps12.big` 的 `data\mapmetadata.manifest`，CRC32 `acd0176c` 与 Python `zlib.crc32` 一致。
- TGA 探测：`bb_dirt01.tga` 头部 `10 fb 04 00 ...`，`standard=0 w=507 h=256 bpp=32 type=4`，确认是自定义封装，不是标准 TGA。
- 用 NDK r27c 编译出 `libra3native.so`（ARM64，e_machine=183，仅依赖 libc/libdl/libm），打包进 APK 的 `lib/arm64-v8a/`。
- 测试机安装成功；JNI 加载成功；logcat 记录 `native info: ... crc32=52dce7b0`，`native selftest: ... size=383779 MATCH`；界面截图 `docs/native-test.png` 显示同样结果。

**判定**

- 原生层不是模拟/壳：C++ 代码以 ARM64 机器码在测试机执行，且与 Java 实现交叉校验一致。
- V1 剩余：逆向 RA3 自定义 TGA 封装并写解码器；之后才能把地形/单位纹理渲染到 OpenGL ES。

**下一步**

1. 对 `bb_dirt01.tga` 做头部字段与数据布局反推（对比多个样本、尝试 507×256 与常见块编码）。
2. 实现可验证的解码器并用像素/CRC 校验。
3. 每轮继续追加本记录、提交推送。

## 2026-12-01 11:19:33 +08:00

**状态**：V3 阶段成果：地图文件的双层 RefPack 容器与 CkMp 头结构已解析，PC 与手机一致。地形几何仍在逆向中。

**本轮命令**

```bash
python tools/big_tool.py extract "D:/Command and Conquer Red Alert 3/Data/MapsTutorial.big" \
  --name 'data\maps\official\tutorial_controls_smith\tutorial_controls_smith.map' --out /tmp/ra3_map_test
native/native_probe.exe map "D:/Command and Conquer Red Alert 3/Data/MapsTutorial.big" \
  'data\maps\official\tutorial_controls_smith\tutorial_controls_smith.map'
gradle assembleDebug
adb -s 192.168.11.111:5555 shell am start -n com.qzrsa.ra3port/.MainActivity \
  --es bigpath /sdcard/Android/data/com.qzrsa.ra3port/files/MapsTutorial.big \
  --ez mapcheck true \
  --es mapname 'data/maps/official/tutorial_controls_smith/tutorial_controls_smith.map'
```

**观察（实测）**

- 地图是双层 RefPack：外层解压得 `EAR\0` + u32 + 内层 RefPack；内层解压得 `CkMp` chunk 流。tutorial 地图：120,779 → 131,111 → 1,369,786 字节。
- CkMp 头格式确定为 `[u32 LE chunk-id][u8 name-length][ASCII name]` 重复；字段含 `WaypointsList`、`EnvironmentData`、`BlendTileData`、`HeightMapData`、`AssetList` 等。`AssetList+19/+23` 两个 u32 是地图尺寸参数。
- 三张地图实测尺寸：tutorial 988×123 / 164 chunks；mp 852×106 / 75 chunks；campaign 1836×229 / 246 chunks。
- 排除了错误解释：尺寸值不是简单宽高（`a*b` 与内层字节数不成比例），更可能是尺度/层数或对象计数；`BlendTileData`/`HeightMapData` 是 ID 引用，不是数据本体。
- 新增 `native/include/map_file.hpp`、`native/src/map_file.cpp`、`native_probe map` 命令、JNI `nativeMapInfo`、App 按钮 9 与 `mapcheck` intent。
- 首次手机输出 `native map EAR` 被截断：magic 含 NUL 导致 `NewStringUTF` 提前结束；去除尾部 NUL 后完整输出。

**判定**

- 地图**容器层**已完全打通并三方一致：手机 logcat `native map EAR/CkMp packed=120779 outer=131111 inner=1369786 size=988x123 chunks=164 first=WaypointsList`，与 PC 工具一致。
- 地形**几何层**尚未解析：需要从 chunk 负载中定位高度图/贴图混合数据，才能做 GLES 地形网格。

**下一步**

1. 解析 CkMp 各 chunk 的负载长度与边界，定位 `HeightMapData`/`BlendTileData` 实际数据块。
2. 用地图尺寸参数校验高度图采样，生成可信的地形网格。
3. GLES 中渲染地形并贴图，继续每轮追加记录、提交推送。

## 2026-12-01 11:12:43 +08:00

**状态**：V2 完成。解码纹理已通过 OpenGL ES 在测试机真实渲染；全部 1008 个 `.tga` 可解码。

**本轮命令**

```bash
python tools/scan_textures.py "D:/Command and Conquer Red Alert 3/Data" --json analysis/tga_coverage.json
native/native_probe.exe bigtex "D:/Command and Conquer Red Alert 3/Data/Terrain.big" 'art\terrain\bb_dirt01.tga'
native/native_probe.exe bigtex "D:/Command and Conquer Red Alert 3/Data/Terrain.big" 'art\terrain\lutdepthtint.tga'
clang++ ... android/ra3_jni.cpp src/big_archive.cpp src/refpack.cpp src/tga.cpp -o libra3native.so
gradle assembleDebug
adb -s 192.168.11.111:5555 shell am start -n com.qzrsa.ra3port/.gles.TextureViewerActivity \
  --es bigpath /sdcard/Android/data/com.qzrsa.ra3port/files/Terrain.big \
  --es texname 'art/terrain/bb_dirt01.tga'
```

**观察（实测）**

- 资源盘点：17,783 条目中 `.cdata` 12,057、`.tga` 1,008、`.manifest` 689、`.snd` 575、`.fxo` 362 等；没有 `.img`，纹理主要是 `.tga`（含 `_nrm` 法线贴图）。截图里看到的 `_nrm` 是法线贴图后缀，不是扩展名。
- `tools/scan_textures.py` 全量扫描：初始 995/1008（98.71%），13 个失败项是未压缩标准 TGA（如 `lutdepthtint.tga`，100×1、24 位、头 `00 00 02 00 ...`）；加入"未压缩直通"分支后 1008/1008（100%），明细写入 `analysis/tga_coverage.json`。
- C++ `probe_texture` 与 `native_probe bigtex` 同步支持未压缩 TGA：`lutdepthtint.tga` 解码为 100×1、RGBA CRC32 `51d53bb0`。
- 新增 GLES 2.0 渲染器 `TextureRenderer`（全屏 quad + 采样纹理）与 `TextureViewerActivity`；JNI 新增 `nativeTextureSize` / `nativeTexturePixels` 把 RGBA 像素交给 GPU。
- 首次启动报 `unexpected native texture result`：adb/intent 传参把 `art\terrain\...` 的反斜杠吃掉；Activity 内把 `/` 归一化为 `\`，改用正斜杠传参后解决。
- 测试机实测：logcat `I ra3port: GLES texture ready 256x256 bytes=262144`；界面显示 `256 → OpenGL ES 渲染 (262144 RGBA 字节)`；截图 `docs/gles-render.png` 可见真实泥土/砂石地形纹理。

**判定**

- V2 达成：原生 ARM 代码完成解压与解码，设备 GPU 完成渲染，形成完整的原生纹理显示链路。
- 已具备把游戏世界地形纹理铺到 3D 场景的基础；后续可进入地图/地形几何加载。

**下一步**

1. V3：解析 `.map` / `.cdata` 中的地形网格与对象实例数据，在 GLES 中搭建可缩放的地图视图。
2. 提取并渲染法线贴图（`_nrm`），实现基础光照。
3. 每轮继续追加本记录、提交推送。

## 2026-12-01 11:06:11 +08:00

**状态**：V1 完成。RA3 纹理封装已破解（RefPack + 标准 TGA），原生解压/解码全链路在测试机跑通。

**本轮命令**

```bash
# 交叉校验解压（Python 独立实现，对照 C++）
native/native_probe.exe unpack <Terrain.big 提取的 bb_dirt01.tga>
native/native_probe.exe decode <同上>
native/native_probe.exe bigtex "D:/Command and Conquer Red Alert 3/Data/Terrain.big" 'art\terrain\bb_dirt01.tga'
clang++ --target=aarch64-linux-android34 -std=c++17 -O2 -shared -fPIC -static-libstdc++ \
  -Iinclude -Iandroid -I<jdk>/include \
  android/ra3_jni.cpp src/big_archive.cpp src/refpack.cpp src/tga.cpp -o libra3native.so
gradle assembleDebug
adb -s 192.168.11.111:5555 push Terrain.big /sdcard/Android/data/com.qzrsa.ra3port/files/Terrain.big
adb -s 192.168.11.111:5555 shell am start -n com.qzrsa.ra3port/.MainActivity \
  --es bigpath /sdcard/Android/data/com.qzrsa.ra3port/files/Terrain.big \
  --ez nativecheck true --es texcrc 94cf7696
```

**观察（实测）**

- 决定性发现：`10 fb 04 00 2c ...` 是 EA RefPack 压缩头，不是 TGA 头。flags `0x10`、签名 `0xfb`、偏移 2 的 3 字节大端 `0x04002c=262188` 是解压后长度；命令流自偏移 5 开始。两样本解压后均精确得到 262188 字节。
- 解压出的标准 TGA：256×256、type=2、32 bpp、descriptor=8（bottom-left 原点），尾部 `TRUEVISION-XFILE.\x00` 完整。`18 + 256*256*4 + 26 = 262188` 与声明长度完全吻合。
- 新增 `native/include/refpack.hpp` + `native/src/refpack.cpp`（FB10 解压）与 `native/include/tga.hpp` + `native/src/tga.cpp`（truecolor 24/32 + RLE → top-left RGBA8888）。
- PC C++ 与 Python 独立实现输出一致：`bb_dirt01.tga` RGBA CRC32 `94cf7696`、`dirt_romania01.tga` `b12ce5ba`；`bigtex` 直接从 BIG 条目读取得到同样的 `94cf7696`。
- 交叉编译 ARM64 `.so`（含新源码，1.4 MB）并打包；测试机 logcat：`native texture: native texture 256x256 packed=259701 decoded=262188 rgba_crc32=94cf7696 MATCH`。截图 `docs/texture-test.png`。

**判定**

- "自定义 TGA" 已证伪：它是标准格式 + RefPack 压缩。V1 目标（BIG 读取 + TGA 纹理加载的原生实现）全部达成并通过三方（PC C++/Python/手机 ARM）字节级交叉验证。
- 具备把真实纹理交给 OpenGL ES 渲染的输入数据（RGBA8888 位图）。

**下一步**

1. V2：用 GLES 渲染解压出的地形纹理，验证像素颜色与 PC 解码结果一致。
2. 扩展解包到 `.img` 等其他 RA3 纹理/对象条目，统计可解码比例。
3. 每轮继续追加本记录、提交推送。

## 2026-12-01 12:02 +08:00

**状态**：V3 阶段 2 完成；`.map` 的地形负载已从"ID 引用"推进到真实几何数据，并在手机上以 GLES 三维网格显示。

**本轮命令**

```bash
# 依据 OpenSAGE 格式逐字段解析（Python 验证）
python - <<'PY'
# CkMp: numAssetStrings -> [u8 len][name][u32 index] -> [u32 index][u16 version][u32 size][payload]
PY
native/native_probe.exe terrain "D:/Command and Conquer Red Alert 3/Data/MapsTutorial.big" \
  'data\maps\official\tutorial_controls_smith\tutorial_controls_smith.map' \
  "D:/Command and Conquer Red Alert 3/Data/Terrain.big" terrain_preview.rgba
clang++ --target=aarch64-linux-android34 -std=c++17 -O2 -shared -fPIC -static-libstdc++ \
  -Iinclude -Iandroid -I<jdk>/include android/ra3_jni.cpp \
  src/big_archive.cpp src/refpack.cpp src/tga.cpp src/map_file.cpp -o libra3native.so
gradle assembleDebug
adb -s 192.168.11.111:5555 install -r app-debug.apk
adb -s 192.168.11.111:5555 shell am start -n com.qzrsa.ra3port/.gles.TerrainViewerActivity \
  --es bigpath /sdcard/Android/data/com.qzrsa.ra3port/files/MapsTutorial.big \
  --es mapname 'data/maps/official/tutorial_controls_smith/tutorial_controls_smith.map' \
  --es terrainbig /sdcard/Android/data/com.qzrsa.ra3port/files/Terrain.big
```

**观察（实测）**

- 更正上轮误判：`CkMp` 头中的 164 是**资产名表数量**，不是 chunk 数；988/123 是 `AssetList` 负载长度和字段，不是地图尺寸。按 OpenSAGE 的 `AssetNameCollection` + `Asset.ParseAsset` 重解析后得到 **25 个真实 chunk**，边界精确等于文件末尾（剩余 0 字节）。
- `HeightMapData v6`：235×310、borderWidth=30、borderCount=1、area=72,850、高程 5,367–6,435，u16 序列 CRC32 `44e0910e`。
- `BlendTileData v27`：numTiles=72,850，tile 索引 CRC32 `63a3b1b8`，18 张具名地形纹理（如 `Grass_NewYork01`、`Sand_Cannes01`），textureCellCount=288。
- 新增 `TerrainData` / `parse_terrain()`、`native_probe terrain`、4 个 JNI 方法、`TerrainViewerActivity` + `TerrainRenderer`，App 按钮 10。
- PC 输出 `terrain 235x310 chunks=25 textures=18 elev=5367..6435 rgba_crc32=78672f7d rgba_bytes=291400`；测试机 logcat 为同一数值，说明 ARM64 原生解码结果与 PC 逐字节一致。
- 截图 `docs/terrain-render.png` 显示真实高度起伏的三维地形网格与地形分区，不是平面图片。

**判定**

- V3 目标（地形网格进入 GLES）达成。地图对象实例、模型与脚本仍未解析；逐像素地形贴图 atlas 是下一步。

**下一步**

1. 把 tile 索引映射到 64×64 纹理 cell，构造 atlas UV，替换当前平均色着色。
2. 解析 `ObjectsList` 的对象实例与坐标，先在地形上放置占位标记。
3. 每轮继续追加本记录、提交推送。

## 2026-12-01 12:39 +08:00

**状态**：V4 完成；地形纹理 atlas UV 与 ObjectsList 对象实例均已在 PC/手机交叉验证并进入 GLES 渲染。

**本轮命令**

```bash
# 依据 OpenSAGE ObjectsList -> ParseAssets -> MapObject.Parse 解析
native/native_probe.exe objects "D:/Command and Conquer Red Alert 3/Data/MapsTutorial.big" \
  'data\maps\official\tutorial_controls_smith\tutorial_controls_smith.map'
native/native_probe.exe terrain "D:/Command and Conquer Red Alert 3/Data/MapsTutorial.big" \
  'data\maps\official\tutorial_controls_smith\tutorial_controls_smith.map' \
  "D:/Command and Conquer Red Alert 3/Data/Terrain.big"
clang++.exe --target=aarch64-linux-android34 -std=c++17 -O2 -shared -fPIC \
  -static-libstdc++ -Wl,--exclude-libs,ALL -Iinclude -Iandroid -I<jdk>/include \
  android/ra3_jni.cpp src/*.cpp -o libra3native.so
gradle assembleDebug && adb install -r app-debug.apk
adb shell am start -n com.qzrsa.ra3port/.gles.TerrainViewerActivity \
  --es bigpath /sdcard/Android/data/com.qzrsa.ra3port/files/MapsTutorial.big \
  --es mapname 'data/maps/official/tutorial_controls_smith/tutorial_controls_smith.map' \
  --es terrainbig /sdcard/Android/data/com.qzrsa.ra3port/files/Terrain.big
```

**观察（实测）**

- `ObjectsList` 是子 asset 流而非简单数组：126 是 `"Object"` 的资产名索引（不是对象数），记录结构为 `[u32 assetIndex][u16 version][u32 dataSize][Vector3][angle][roadType][u16 name+ASCII][properties]`。实际解析出 **2,156** 个对象，索引/版本全为 126/3，读到 chunk 末尾剩余 0 字节，名称 CRC32 `dad164e9`，坐标 x=[-129,2005]、y=[-328,2689]。
- `BlendTileData` 纹理记录：`cellStart/cellCount/cellSize` 为 `0,16,4` 递增，18 张纹理共 288 个 64×64 cell。atlas 从初版 4 纹理/行（1024×1280，CRC `aade905a`）调整为 **1 纹理/行（1024×1152，CRC `f66af2e8`）**，避免每 4 cell 的 UV 跳变。
- 纹理文件查找从硬编码 `art\terrain\t<name>.tga` 改为归一化名称匹配（可选 `t` 前缀），16/18 命中真实 TGA；`Pavement_Heidel09` / `Pavement_Gibraltar5` 跨全部 BIG 确认缺失，按调色板填充。因此平均色预览 CRC 从 `78672f7d` 更新为 `e491c2b7`。
- 首次测试机加载报 `UnsatisfiedLinkError`：原生库缺 `libc++_shared.so`。改用 `clang++ -static-libstdc++` 后仅依赖 libdl/libm/libc，JNI 加载成功。
- 全分辨率网格（step=1）触发设备 LMKD 杀进程；改为 step=2 + 直接写 direct FloatBuffer + `nativeTerrainRelease()` 后，15 秒观测期内进程存活。
- 手机 logcat：`native terrain 235x310 ... rgba_crc32=e491c2b7 atlas=1024x1152 atlas_crc32=f66af2e8`、`GLES terrain ... atlas=4718592 uv=576 objects=2156`，与 PC 一致。截图 `docs/terrain-atlas.png` 显示真实纹理化三维地形与红/绿对象标记。

**判定**

- V4 目标（atlas UV + 对象实例占位）达成，原生→JNI→GLES 链路保持字节级一致。
- 尚未实现对象模型/动画、游戏逻辑、脚本/D3D9 转换；下一步可解析对象属性与 W3D 模型、或增加多地图样本验证。

## V5：资产流 RefPack 变体、地图环境数据、地形渲染修正

**目标**：把「对象标记 + 平均色地形」推进到「真实 tile 纹理 + 地图自身光照」，并继续向单位模型逼近。

**新增事实（实测）**

- 大型资产流（`data\static.bin` 等）用的不是 `10 FB`，而是 **`90 FB` + 32 位大端解压长度**，命令流从偏移 6 开始。`StaticStream.big` 的 `static.bin` 解压得 320,187,612 字节且长度完全吻合，CRC32 `04f665a5`。`refpack.cpp` 已支持两种头。
- `static.manifest` 解压后是「记录区 + NUL 分隔名称表」，名称表含 17,104 条，其中 2,275 个 `art:*.w3x`、2,747 个 `DATA:*.xml`；`.imp` 为 `[u32 hash][u32 value]` 表（2,703 项）。`.bin` 内以 DDS 裸纹理为主（1001 处 `DDS `），**没有**明文 W3D chunk（`0x1F` 网格头 0 命中），模型仍是 `.w3x` 自定义封装，留待后续。
- 地图环境 chunk 布局：`GlobalLighting v11` 每条 56 字节记录前 9 个 float 为 ambient/diffuse/归一化太阳向量；`GlobalWaterSettings v1` 为 `[u32 enabled][float 200.0]`；`FogSettings v1` 为 `[u32][u32][float far][RGB]`；`NamedCameras v2` 给出名字与坐标（tutorial：`Final Camera 2 @ (818.8, 2083.3, 0)`）。详见 `docs/MAP_ENVIRONMENT.md`。
- `BlendTileData v27` 的 tile 值不是 288 个 64px cell，而是 **`textureIndex * 64 + subCell`**（18×64 = 1152，与实测最大值 1151 吻合），即每张纹理是 8×8 个 32×32 子块。

**修掉的三个真实缺陷**

1. 三角带顶点顺序错误：先写完一整行 A 再写一整行 B，导致行末与下一行首连成横跨地图的大三角形（V3/V4 截图里的「碎片/尖刺」）。改为 `A0,B0,A1,B1...` 交错。
2. 每格独立 UV：三角形带共享顶点无法给每个 blend cell 独立纹理矩形，改为逐格四边形（`GL_TRIANGLES`），每格独占自己的 32×32 子块。
3. atlas 尺寸非 2 的幂（1152 高）导致 GLES2 无法建 mipmap，缩小采样时出现斜向摩尔纹；改为 1024×2048 并在 UV 上做半像素内缩，消除块边界渗色。

**设备实测（192.168.11.111:5555）**

```
native terrain 235x310 chunks=25 textures=18 elev=5367..6435
                rgba_crc32=bea6efc7 atlas=1024x2048 atlas_crc32=2c1b56c3
GLES terrain 235x310 heights=72850 rgba=291400 atlas=8388608 uv=2304 objects=2156 env=13
```

PC 与手机 atlas CRC 完全一致；俯视预览已能辨认道路、建筑地基与草地区块；GLES 截图见 `docs/terrain-lighting.png`（初始视角）与 `docs/terrain-orbit.png`（滑动旋转后）。

**判定**

- 地形层已接近「资源正确」：纹理选块、光照、相机、对象位置都与原始数据对齐。
- 模型（`.w3x`）尚未解出；`ObjectsList` 目前只用于放置点标记，下一步是把对象名映射到模型资源。

## V6：资产流格式与对象实体化

**新解出的格式（详见 `docs/ASSET_STREAM_FORMAT.md`）**

- `StaticStream.big` 的四件套：`static.bin`（320,187,612 解压）、`static.imp`（106,072 未压缩）、`static.manifest`（476,438 → 1,557,180）、`static.relo`（563,466 → 6,082,908）。`.manifest`/`.relo` 用 `10 FB` 常规 RefPack 头，`.bin` 用 `90 FB` 宽头；三者共用魔数 `0xA0367219`。
- `.manifest` = 头部 48 字节 + **48 字节/12 u32 定长记录**（+0x00 类型哈希、+0x04 id 哈希、+0x08 bundle 哈希、+0x0C 数据哈希、+0x18 名称表累计结束偏移、+0x20 记录长度、+0x24 元素尺寸 8）+ 偏移 `0x0D6A39` 起的 NUL 分隔名称表。
- 名称表 **17,052 条**：`.xml` 2,738、`.w3x` 2,274、`art:` 前缀 3,156。`+0x18` 的差值与上一条名字长度 + NUL 完全吻合（34/68/105/148 对应 `ArmorTemplate:A01_CoastalGunArmor` 等），但名称表起始有 1 字节游离数据导致整体偏移差 2 字节，记录↔名称自动对齐尚未收口。
- `.imp` 是 13,258 项 ×8 字节的桶表（`0xFFFFFFFF` 为空桶 4,374 个），不是 `(offset,size)` 也不是 `(hash,value)`；与 manifest 记录数 18,303 不对应。
- `.cdata` 命名 `<类型哈希>.<bundle 哈希>.<part 哈希>.<data 哈希>.cdata`，类型哈希可用 `WBStringHashes_12.big` 反查：`0x9312B9AC = OnDemandTexture`（114 块，16 字节头后直接是裸 DDS，4 MiB+176 / 1 MiB+176 定长分片）、`0xA70BC1D6 = PathMusicTrack`（2 块，1,052,160 / 241,651,072）、`0x2D97C0CA = Track`。**模型不在 cdata 里。**
- `data\stringhashes.xml`（4,308,927 字节）直接给出 60,792 条 `Text → Hash` 对照，可用于哈希反查。前向函数仍未破解：标准 CRC32、无反射 CRC32（0x04C11DB7）、FNV-1a、djb2、sdbm 及 `×33/31/37/131/65599` 一族 × 初值 {0,5381,0x811C9DC5,0xFFFFFFFF} × 大小写，全部不匹配 `OnDemandTexture → 0x9312B9AC`。

**对象实体化**

- 新增 `native_probe types <mapbig> <entry>`：按类型名排序输出对象直方图。tutorial 地图 1,963 个对象 / **125 种类型**。
- 词表证明绝大多数对象不是可见实体：`*Waypoints/Waypoint` 72、`Amb*` 音源 38、地面贴花（`TokyoHarborSidewalk01` 242 个、`HavanaSidewalk03`、`GenevaRoadMarkings01`、`HV_STREETSEGMENT*`、`Scorch`）约 709 个。V5 的"彩色碎屑"就是把这些都画成点了。
- 过滤后 1,127 个对象绘制为带朝向的立体盒，占地/高度来自类型关键字表，配色按阵营（Allied 蓝灰 / Soviet 砖红 / Japan 米白 / Tutorial 土黄），景物在苔绿-枯草-石灰间取值。
- 点击拾取：对象中心经 MVP 投影到屏幕，48px 内取最近，命中后画亮黄色框并在 UI 显示 `选中: <类型> @ <x>, <y>`。实测 `MR_TREE01 @ 1106, 2659`。
- 着色器加入线性雾（`FogSettings`）与相机位置 uniform；水面按 `GlobalWaterSettings` 高度条件生成。

**设备实测（192.168.11.111:5555）**

```
native terrain 360x360 chunks=25 textures=23 elev=3328..5376
               rgba_crc32=00d7b875 atlas=1024x2048 atlas_crc32=57ebff51
mesh 360x360 quads 32041 atlas 1024x2048 tex 1 objects 1127/1963 water on@200 fog off
```

**下一步**

1. 收口 manifest 记录 ↔ 名称表对齐（只差名称表起始那 1–2 个字节），打通 `art:*.w3x` → 记录 → `.bin` 偏移，才能拿到真实模型。
2. `.w3x` 容器本身仍未解析；`ra3_1.12.game` 里的加载器是唯一可靠入口。
3. 对象占地目前是启发式，拿到模型后可换成真实 OBB。

## V7：manifest 记录对齐、隐式偏移与 W3DMesh 定位

**名称表基准破解**

V6 遗留的「记录 ↔ 名称差 2 字节」本轮用搜索法解决：记录的 `+0x18` 是名称累计
结束偏移，正确基准会让每个偏移都落在名字后面的 `NUL` 上。粗扫 64 个样本、
±24 内精修后得分是 3000/3000，而任意其他位置约 200/3000，因此判定唯一。

```
static.manifest   name_base=878616  names=17052  records=12039
static_l.manifest name_base=875817  names=17016  records=12004
static_m.manifest name_base=876393  names=17025  records=12012
```

**资产在 .bin 里首尾相接**

`+0x20` 是资产字节数，`.bin` 去掉 4 字节流头后就是所有记录按顺序拼接：

```
static.bin        size_sum=320187608  解码 320187612  (差 4)
worldbuilder.bin  size_sum=1308421700 解码 1308421704 (差 4)
```

两个独立流都精确吻合，**偏移是累加和，`.imp` 不参与定位**。

**类型哈希反查**

`WBStringHashes_12.big` 的 `stringhashes.xml` 可直接把类型哈希翻成名字：

```
0xC2B1A262 W3DMesh            154,648,380 字节（static.bin 的 48%）
0x21E727DA Texture            128,628,368
0x9312B9AC OnDemandTexture    114 条 = 114 个 cdata 分块
0xA70BC1D6 PathMusicTrack     2 条 = 2 个 cdata 分块
0x3A6C5E8E ArmorTemplate / 0xB5AD65F8 ButtonSingleStateData
0x7D464170 LogicCommand  / 0x732477A0 JoypadCommandBarTemplate
```

`OnDemandTexture` 记录的 `container_hash` / `data_hash` 与 cdata 文件名第 2、4 段
完全一致（`0xf8488ede` / `0xe77af016`），交叉验证通过。

**模型找到了**

名称表里 2,274 条 `.w3x` 只是声明；真正的几何是 `W3DMesh:<名称>.<部件>` 记录。
全库 35 个归档中**没有**任何 `.w3x` 实体条目，确认模型只存在于 `.bin` 的
`W3DMesh` 记录里。

新增 `native_probe payload <big> <manifest> <bin> <记录名> [out]` 取载荷：

```
record=W3DMesh:ABAIRFIELD_BLD_SKN.NEWSKIN type=0xc2b1a262
       bin_offset=155171364 size=1187300 crc32=efe69aff
```

载荷头部 64 字节含包围盒 `min(-59.684,-89.514,-0.033) max(59.832,89.514,90.163)`、
半径 109.562、以及 `5892 / 96 / 18` 三个计数；随后是 24 字节的
`[u32 3][u32 偏移][float4]` 单位向量表，实体顶点区从偏移约 108,136 开始。

**下一步**

1. 解析 W3DMesh 头部之后的顶点缓冲 / 索引缓冲布局（顶点步长、法线与 UV 编码），
   并把一个真实建筑模型渲染到安卓上。
2. 把 `ObjectsList` 的类型名映射到 `W3DMesh:<...>` 记录，替换当前的启发式盒体。
3. 地形贴图与模型共用同一 GLES 管线后，再考虑 `.xml` 里的动画与材质。

## V8：W3DMesh 几何解析、DDS 解码、设备端真实模型渲染

**名称表错位收口（关键修正）**

V7 遗留的「名称 ↔ 记录差 1–2 字节」在本轮解决：名称表首条目是空串，
`names[0] == ""`，记录 k 的真实名字是 `names[k+1]`。判据是硬计数而不是启发式：
`Texture` 类型记录在 156..1427（1,001 条），`"Texture:"` 名称在 157..1428
（1,001 条）。改成 `names[k+1]` 后，「名称前缀 → 记录类型」的多数投票一致率
从 99.5%（65/12,039 不一致、1 个空名）升到 **100.0%（0 不一致、0 空名）**。
内容层面的旁证：`_NRM` 后缀组的「蓝减红」均值从 −61 翻到 **+122**（法线图），
base 组从 +32 落到 +7（中性漫反射）。

修完之后 `Texture:ABAirfield` 解出的才是盟军机场漫反射（金属板 + 鹰徽 +
黄色警示条），`Texture:ABAirfield_NRM` 才是法线图；修之前两者正好错开一条。

**W3DMesh 格式（详见 `docs/W3D_MESH_FORMAT.md`）**

分区严格首尾相接，1,172,296 字节的 `ABAIRFIELD_BLD_SKN.NEWSKIN` 可以精确解释干净：

```
0        容器头 96
96       三角形平面表  5817 × 24 = 139,608   [u32 3][u32 索引偏移 +12][float4 平面]
139,704  索引缓冲      5817 × 3 × 4 = 69,804
209,508  材质块        192                  着色器名 + 5 条参数描述符
209,700  顶点区段头    28                   [顶点数][步长][缓冲偏移][?][声明偏移][条目数][骨骼表]
209,728  顶点缓冲      9624 × 100 = 962,400
1,172,128 顶点声明     120  "p0:00:3f32 p1:0C:3f32 n0:18:3f32 ..."
1,172,248 骨骼表       48   u16 序列，25 项
```

- 索引缓冲起点 = `header_size + triangle_count × 24`，不需要额外字段。
- 顶点声明是自描述的，解析器按 `名字 → (偏移, 分量数, 类型)` 解释，
  实测三个模型步长 100 / 92 / 60 全部适用。
- `c0` 全为 `255,255,255,0`；`w0` 全为 `(255,0,0,0)`（单骨骼刚性绑定，
  骨骼索引 25 种）；`t0 != t1`（第二套 UV）。
- Z 轴向上：法线投影面积 顶 25.6% / 底 23.6% / 前后 16.1% / 15.8% /
  左右 9.5% / 9.4%，且 `Σ dot(质心−中心, 法线) = +5290 > 0`（外发）。
- 静态部件 `AUIFV_SKN.UPGRADE_DEFAULT_MISSILE` 的头部包围盒与顶点实测包围盒
  逐位相同，反证 6 个 float 的语义。

**DDS 解码**

`Texture:` 记录载荷是 `[u32 0][u32 12][u32 dds_size]` + 标准 DDS（`decode_dds`
扫魔数而非假定偏移 0）。DXT1/DXT3/DXT5 + 未压缩统一展开 RGBA8。与 Pillow 的
独立实现逐像素对齐（均值 128.6 / 128.2 / 255.0 完全相同），排除解码器嫌疑。

**设备实测（192.168.11.111:5555）**

```
mesh decoded tri=5817 vert=9624 stride=100 shader=BuildingsSoviet.fx
             bbox=(-48.096,-69.852,-25.614)..(48.096,72.067,41.550) tex=512x512 rgba=1048576
model uploaded verts=9624 tris=5817 radius=92

mesh decoded tri=1864 vert=2216 stride=92 shader=ObjectsAllied.fx tex=256x256 rgba=262144
```

画面能直接认出盟军机场：跑道平台、塔台、黄色警示条、"3" 号跑道标记。
截图 `docs/model-airfield.png`、`docs/model-ifv.png`。

**新增探针命令**

```
native_probe mesh <payload> [out.obj]     解析 W3DMesh，打印步长/声明/材质/包围盒，可导出 OBJ
native_probe tex  <payload> [out.ppm]     解码 DDS，打印尺寸/格式/mip
```

**下一步**

1. 打通 `ObjectsList` 类型名 → `W3DMesh:*` 记录 → `Texture:*` 记录，把地形场景里
   的启发式盒体换成真实建筑。
2. 找蒙皮绑定矩阵（`static.relo` 或父级元数据），解锁动画。
3. 解析 `.w3x` 元数据里的挂点/材质文件名，把载具车体与炮塔拼成整辆。

---

## V9 —— 真实模型接入地形场景（2026-12-01）

**目标**：把 `ObjectsList` 里的对象类型换成真实 W3DMesh 几何，在地形场景里原地渲染，
替换 V5 起的启发式彩色盒体。

**模型包（`modelpack` 探针命令）**

```
native_probe modelpack <static.bin> <static.manifest> <map.bin> <map> <mapentry> <out.pak>
```

流程：读地图 `ObjectsList` 的类型名 → 按阵营前缀换算出资产 stem（Allied→`AB`/`AU`、
Soviet→`SB`/`SU`、Japan→`JB`/`JU`，后缀优先级 `_bld_skn` > `_skn` > `_bld` > `""`）
→ 在 `static.bin` 的 1,554 条 `W3DMesh` 记录里查同 stem 的网格与其配套 `Texture:`
记录 → 写 `RA3MPK01` 包（类型名 + 尺寸 + 载荷）。

关键修复：`static.bin` 是 `90 FB` 宽头 RefPack，必须先 `refpack_decompress` 再按偏移取
载荷，否则 `fwrite` 静默写出 0 字节。

tutorial 地图实测：

```
types=18 payload=11308148 bytes
SovietAntiVehicleInfantry  mesh=  184072 tex=  22012
JapanWarFactory            mesh=  260384 tex= 174916
SovietWarFactory           mesh=  918564 tex= 174916
SovietBarracks             mesh=  838140 ...  合计 18 种 / 66,225 面
```

**JNI**

`nativeModelPackInfo(pack)` → `String[]` 类型名；`nativeModelPackMesh(pack, i)` →
`Object[]{float[8/顶点] Y-up 顶点, short[] 索引, int[]{w,h}, byte[] RGBA}`。顶点在 C++
侧完成 `(x, y, z) → (x, z, -y)` 与**基线归零**（见下）。

**三个把模型"藏起来"的坑**

1. `ModelPass.ready()` 判 `program != 0`，而 program 只在 `draw()` 里惰性创建 ——
   互相等待，模型一次都没提交。改成只看 `modelCount > 0`。
2. 网格顶点以资产原点为中心、**不在底面**（`SovietWarFactory` 顶点 Z 低到 −41.15），
   直接落位会有一大截埋进地里。解码时先求最低点 `baseline`，全体顶点减掉它。
3. 相机。V5 起用的是「平移向量 + 绕轴旋转」拼出来的伪轨道相机，`panX/panY` 与世界
   坐标没有可读关系，`focus` 一调就把视点送到地面以下。改成标准 orbit：
   显式 `target` + `gluLookAt` 等价实现（`Matrix.setLookAtM`），
   `pan()` 沿相机地面右向量与前向量移动 target。

**设备实测（192.168.11.111:5555，tutorial_controls_smith）**

```
gallery placed 6/6 types
mesh 235x310 quads 18018 atlas 1024x2048 tex 1 boxes 1228/2156 models 11 water on@200
model pass loaded 18 meshes
pack mesh 16 baseline=-38.334 verts=4871
```

`models 11` = 地图自带的 5 个 `SovietAntiVehicleInfantry` 摆位 + 6 个展台建筑。
截图 `docs/model-scene.png`（6 栋建筑站在地形上）、`docs/model-scene-focus.png`。

**两个调试入口（intent extra）**

- `focus=<类型名>`：把相机落到该类型的第一个摆位，`distance=0.11 / pitch=0.55`。
- `gallery=<逗号分隔类型名>`：在 map 中心按 3 列网格、22 格间距把指定模型按**真实
  世界比例**摆到地形上并自动取景，用来验证几何/贴图/尺度，不污染地图数据。

**已知缺口**

- 这张 tutorial 图几乎不摆建筑（`ObjectsList` 里 2,156 个对象以路面、人行道、植被
  为主，建筑是脚本运行时造的），所以"对象类型 → 模型"命中率低（5 个摆位）。
  地图缩放/建造逻辑跑起来之前，这条路只能靠 `gallery` 验证。
- 挂点、材质参数（`NormalMap` / `SpecMap` / `DamagedTexture`）尚未使用，只取
  `DiffuseTexture` 的 Mip 0。
- 地形中部有两道垂直"幕墙"，是 V8 遗留的高度图解码问题，与本轮无关，待查。

**地形"幕墙"勘误（同一轮顺带查的）**

全图视角下地形中部有两道垂直巨墙。导出高度图（新增 `native_probe heights`）后统计：

```
heights 235x310 elev=5367..6435      （u16，共 72,850 个）
相邻格最大高差 = 1024（0x400），出现大量次：
  (1024, x=200, y=309, 5376 -> 6400)  (1024, x=198, y=309, 6400 -> 5376)
  (1024, x=176, y=3,   5376 -> 6400)  ... 沿一条斜线成串
高 6 位直方图：(5, 17073) (6, 55777)   —— 绝大多数格落在 6144..6435
低 10 位：208 个不同值
```

把高度直接画成灰度图（`analysis` 之外的临时产物）是**双峰**：一大片低区、一大片高区，
中间只有 2–6 格宽的过渡带。所以那两道墙不是网格生成的 bug，而是**地图数据里真实存在
的一条 1024 单位台坎**（哈瓦那教学图的港池边），渲染器按 `min..max` 线性归一化把它放大
到 0.288 世界单位（≈34 格高），再叠加近乎垂直的四边形上被拉伸的贴图，就成了"幕墙"。

顺带发现一处**垂直基准不一致**：`GlobalWaterSettings` 给的水面高度是 200，而高度图的
值域是 5367..6435，两者显然不是同一基准，所以水面当前被算到 y≈−1.70，永远看不见。
水面要么改用相对高度图最小值的偏移，要么高度图需要乘一个单位换算系数——待定，
需要再找一份带已知海拔的参考地图交叉验证。

---

## V10 —— 高度换算与水面临（2026-12-01）

**接上 V9 留的两个尾巴**：地形「幕墙」和永不显示的水面。两者其实是同一个问题。

**结论：u16 高度 = 世界高度 × 32。**

两个锚点：

```
陆地平台 u16 = 6400   （55,777 格里 p25..p90 全等于 6400）
水面世界高度 = 200.0  （GlobalWaterSettings +4）
6400 / 200 = 32
```

水面 200 → u16 6400 = 陆地平台高度。SAGE 用「地形低于水面才出水」，等于时
算干燥，所以这张图的码头地面与海面齐平。

**港池海床是常数填充。** 低半区 17,073 格里 **16,684 格恰好是 5,376**
（97.7%），其余 389 格是 5,803..6,141 的海岸坡。`6,400 − 5,376 = 1,024`，
正好 **4 格**（1 格 = 8 世界单位，见下）。

**「幕墙」的成因。** V5 起把 `min..max`（5,367..6,435）线性归一化到
`HEIGHT_SCALE = 0.30`，4 格的真实台坎被画成 0.288 渲染单位 ≈ 34 格。
现在改成地图尺寸无关的绝对比例：

```java
heightScale = (2 / max(w, ht)) / (CELL_WORLD * HEIGHT_UNIT) * HEIGHT_EXAGGERATION;
```

`HEIGHT_EXAGGERATION = 2.0` 是纯观感参数（4 格起伏对 300 格宽的地图在轨道
相机下太平），与数据无关。

**世界水平尺度。** `ObjectsList` 的 2,156 个对象范围 `x −129.2..2,004.6`、
`y −328.5..2,689.3`，对 235×310 的地图得到 8.53 / 8.68 世界单位每格，取 8。
与 W3DMesh 的模型尺度一致（盟军机场 96×141 单位 ≈ 9.6×14.1 格）。

**水面渲染。** `mapY(level) - 0.001f`，略低于陆地表面，靠深度测试让同等高度
的地面遮住它；否则 0.62 alpha 的水面会和地面 Z 冲突。

**新增探针命令**

```
native_probe chunks <big> <entry>     # 25 个 chunk 的名字/版本/大小/前 48 字节
```

正是靠它看到 `GlobalWaterSettings v1 size=8 01000000 00004843`（enabled=1,
height=200.0f）和 `HeightMapData v6` 的完整头部。

**设备实测（tutorial_controls_smith）**

```
mesh 235x310 quads 18018 atlas 1024x2048 tex 1 boxes 1228/2156 models 5 water on@h6400
```

截图 `docs/terrain-water.png`：左上角港池水面、海岸线、台坎不再是一堵墙；
`docs/model-gallery-flat.png`：三栋建筑站在平缓地形上。

**待验证**

`HEIGHT_UNIT = 32` 与 `CELL_WORLD = 8` 目前只有 tutorial 一张图作证。系数
自身三重自洽（水面、台坎、整体起伏同时对上），但需要第二张带水面的地图交叉
验证后才能当定论。

---

## V10 附：SkuDef 加载链（MOD 接入地基）

用户提到后续要接日冕 MOD，先确认 MOD 到底怎么作用在游戏上。

**`.SkuDef` 就是包加载清单**，而且是级联的：

```
set-exe Data\RA3_1.12.game
add-big Data\scfontpack.big
add-big Data\Maps12.big
add-big Data\Core12.big
add-config RA3_chinese_t_1.11.SkuDef
```

递归到底得到 **13 层、30 个包**（`native_probe sku` 可复现）。

**后加载的覆盖前面的**，这条由零售数据自己证明：

```
archives 30  unique 16996  shadowed 353
  data/aptui/fes_m_skirmishgamesetup.version <- [16] [20] [22]
  data/aptui/igm_pausemenu.version            <- [20] [26]
```

353 个资源同时存在于多个补丁包里，生效的是索引最大的那个。**官方补丁走的是
「往链尾 add-big」，MOD 走的是同一条路** —— 所以加载层不需要任何 mod 专用
分支，把 MOD 包追加到栈尾即可。

**新增**

- `native/include/skudef.hpp` / `src/skudef.cpp`：递归解析 `add-config`，
  输出 base-first 层表与按加载顺序的包表。
- `native/include/big_set.hpp` / `src/big_set.cpp`：`BigSet`，`find()` 从尾部
  往前扫，条目名大小写不敏感且 `/`、`\` 等价（归档里是 `data\static.bin`）。
- 探针命令 `sku` / `skufind` / `skuoverlap`。

**为什么现在只做加载层**：日冕会引入新的 `W3DMesh` 变体、新贴图格式、新阵营
前缀（现在的 `AB/AU/SB/SU/JB/JU` 换算表要扩）。格式解析还在动的时候灌 MOD，
会把「解析器 bug」和「MOD 数据不同」混在一起。加载层是纯格式无关的，现在做
零风险；内容适配等基础稳定。

**没做**：Android 侧 JNI 仍是单包入口，`set-search-path` 的散文件覆盖语义
也没实现（MOD 若走 loose 文件而非 big 包才需要）。

---

## V11 —— 骨骼层级（W3DHierarchy）

**先纠正一个 V7 的错判**：`static.bin` 里不止有模型和贴图。按记录名前缀统计
12,039 条记录，除了 `W3DMesh`（1,554）和 `Texture`（1,001），还有：

```
W3DAnimation:    1572     ← 动画关键帧
W3DContainer:     577     ← 模型容器
W3DCollisionBox:  566
W3DHierarchy:     559     ← 骨骼层级 + 绑定姿态
GameObject:       505     ← 对象类型定义（GameObject:AlliedAirfield 90,580 字节）
```

早前结论「gameobject 定义在零售包里确实不存在」是错的 —— 它们不在 `.xml` 里，
而是 `static.bin` 的记录。

**W3DHierarchy 布局**（`ABAIRFIELD_BLD_SKL`，2,812 字节）：

```
+0  u32 version = 0
+4  u32 bone_count = 28
+8  u32 header_size = 12
   12 + 28*100 == 2812   ← 精确对账

每骨骼 100 字节：
  +0   u32 id_hash
  +4   i32 parent (0xFFFFFFFF = 根)
  +8   float3 pivot       相对父的平移
  +20  float4 quat        相对父的旋转，全部是单位四元数
  +36  float[16] matrix   行主序 4x4，第四行恒 0，前三行只含缩放/旋转
```

矩阵里没有平移（平移在 pivot 里），大部分是 `1.25 × I`。

**验证**：28 骨骼、单根、父下标恒小于自身；rest world bbox
`(-50.62,-98.70,0)..(53.99,99.11,91.40)`，形状是机场的四角塔（y ±51）+ 中央
高塔（z 到 91.4）+ 四组对称地面结构，见 `docs/hierarchy-airfield.png`。

**新增**

- `native/include/w3dhierarchy.hpp` / `src/w3dhierarchy.cpp`：
  `parse_w3d_hierarchy()`（全程越界校验）、`inverse_bind_matrix()`、
  `write_hierarchy_obj()`（每骨骼一段线，OBJ 直接看骨架）。
- 探针 `hier <payload> [out.obj]`，顺带打印 rest world 包围盒。
- 探针 `manifest <big> <entry> all`，一次导出全部 12,039 条记录。

**卡在哪**：顶点空间。

```
header_bbox = (-59.68,-89.51,-0.03)..(59.83,89.51,90.16)   ← 与骨骼 bbox 吻合
data_bbox   = (-39.98,-41.85,-25.57)..(39.98,41.85,25.57)  ← 顶点原始位置
```

顶点不在绑定姿态里，要过骨骼变换才能到最终位置。但直接套 `world[k]` 得到
`(-100,-123,-37)..(103,138,121)`，**比 header 大**，说明还缺一层。三个候选项
（inverse bind / i0 是 remap 表下标 / 缩放不该累乘）写在
`docs/W3D_HIERARCHY.md` 第 5 节，验证清楚之前不做蒙皮渲染 —— 静态渲染继续用
顶点原始位置（刚体建筑视觉上没问题）。

## V12 —— 蒙皮顶点空间解开、静止姿态烘焙（2026-12-01）

V11 卡在「顶点空间」上：`header_bbox` 和骨骼 bbox 吻合，顶点原始位置却只有
±40，套 `world[k]` 又比 header 大。这一版把它彻底弄清楚了。

**答案：顶点就在骨骼局部空间，`world[k]` 直接乘，但矩阵里的 1.25 不能进链。**

三条证据：

1. `w0` 全部是 `(255,0,0,0)` —— 9,624 个顶点零混合，纯刚体零件。
2. 按 `i0` 分组，每组都是紧凑局部几何：9 组墙块的局部包围盒同为
   `(-25.9,-5.6,-0.1)..(25.9,5.6,30.1)`，是同一墙模块的副本；若顶点在模型空间，
   这些组不可能都挤在原点。
3. **落地判据**：烘焙后蒙皮模型的 z 下界全部落到 0 附近（未烘焙时 −20 ~ −38）：

   | 模型 | `i0/w0` | 未烘焙 | 烘焙后 |
   | --- | --- | --- | --- |
   | `SBBARRACKS` | 有 | −38.33 | **−0.05** |
   | `SBTECHSTRUCTURE` | 有 | −1.19 | **−0.01** |
   | `SBPOWERPLANT` | 无 | −22.77 | 靠 baseline |
   | `JBBARRACKS` | 无 | −30.45 | 靠 baseline |
   | `ABPOWERPLANT` | 无 | −20.05 | 靠 baseline |

   `SBBARRACKS` 和 `SBTECHSTRUCTURE` 烘焙后的包围盒还与 `header_bbox` 逐位相同。

   > **V13 勘误**：上表原先把三个刚性网格也列成「烘焙后 −0.01」，那是渲染器的
   > baseline 偏移，不是烘焙。这批网格没有 `i0/w0`，`bake_rest_pose()` 一个顶点
   > 都不动（`skins=0`）。结论不变，只是别把它们当成蒙皮证据。

**1.25 是导出器残留，不是骨骼缩放。** 23 根骨骼的 4x4 是 `1.25 × I`、5 根是 `I`；
当缩放累乘时，第 3 层子骨骼的 pivot 偏移被放大 1.56 倍、第 4 层 1.95 倍，零件之间
裂开几十个单位。去掉后严丝合缝。

**`header_bbox` 不是可靠基准**：`SBPOWERPLANT` 的 header 与顶点原始包围盒也不同
（z 从 −22.8 起 vs header 的 −0.007），`SBWARFACTORY`（无 `i0/w0`）的 header 与顶点、
骨架都不吻合。判断对错要看「脚是否在 z=0」或与装配结果是否逐位相同。

**另一条被顺带验证的语义**：无蒙皮的网格（例如四扇 `ABAIRFIELD_DOOR_0x_SKN`）
顶点也存骨骼局部空间，只是没有 `i0/w0` 指名哪根；它们要靠容器/挂点记录定位。
`ABAIRFIELD_DOOR_01` 的顶点加 `(21.0973, 0.204663, 3.83814)` 正好落到 header——
这个三元组就是 `ABAIRFIELD_DOOR_SKL` 第 1 根骨骼的 pivot，逐位相同。

**落地**

- `native/src/w3dmesh.cpp`：解出 `i0`/`w0` → `W3dSkin`（4 组骨骼下标 + 归一化权重，
  权重和不为 1 时重normalise）。
- `native/src/w3dhierarchy.cpp`：`local_matrix()` 去掉缩放；新增
  `bake_rest_pose()`（加权装配 + 重算法线 + 刷新 `data_min/max`）。
- 探针 `skinmesh <mesh.raw> <hier.raw> [out.obj]`，打印 rest / header 两个包围盒。
- `modelpack` 升级到 `RA3MPK02`：每个类型多了骨架载荷，18 个类型里 17 个带上。
- JNI 加载时先 `bake_rest_pose()` 再走 `(x,z,-y)` + baseline。
- `native/build_host.sh`：一条命令重编宿主机探针（CMakeLists 早就落后了）。

**还没解决**：盟军机场。`ABAIRFIELD_BLD_SKN` 配 `ABAIRFIELD`（10 骨骼）/
`_BLD_SKL`（28）/`_COL`（29）都试过，装配后 x 到 −106、z 下界 −23.5，多半是那块
十字形停机坪被绑在带 ±90° 旋转的角楼骨骼 4 上。机场是唯一拆成
`_COL`/`_BLD_SKN`/`_PLATFORM`/`_DOOR` 多套变体的建筑，单独留课题；baseline 兜底，
画面不出错。

## V13 —— 网格自带骨骼表、盟军机场装好（2026-12-01）

V12 留下的唯一破绽是盟军机场：`ABAIRFIELD_BLD_SKN` 配三套骨架都装配不上，
x 甩到 −106。V12 里我猜是「十字停机坪绑在带 ±90° 偏航的角楼骨骼上」——方向对，
但漏了一层寻址。

**根因：`i0` 不是骨架下标，是网格尾部那张 u16 表的下标。**

声明字符串的 NUL 之后紧跟一张 u16 表，长度 = (记录长度 − 表偏移) / 2：

```
ABAIRFIELD_BLD_SKN   0,5,6,7,…,27   共 24 项   ← 故意跳过骨骼 1~4
SBBARRACKS_SKN       8 项，非恒等
JBBARRACKS_SKN       0,1,…,8        共 9 项   ← 恒等
```

骨骼 1~4 正是四座带 ±90° 偏航的角楼。拿 `i0=4` 直接索引，十字停机坪就挂到
骨骼 4（pivot `(-36.16,51.29,5.35)`、绕 Z −90°）上转过去，整座机场散架。

走表之后一次到位：

```
assembly  (-59.684,-89.514,-0.033)..(59.832,89.514,90.163)
header    (-59.684,-89.514,-0.033)..(59.832,89.514,90.163)   ← 逐位相同
```

**三条独立证据（同一次验证里取得）**

1. 包围盒与 `header_bbox` 六位小数全等，不是「差不多」。
2. 设备实测：`pack mesh 18 baked=9624 baseline=-0.033 bbox=119.5x179.0x90.2`，
   与 header 尺寸一致；场景里机场是 2×2 机库 + 塔台 + 围墙，不再是碎片。
3. `docs/airfield-bone-table.png` 三栏对照：原始顶点（一块平十字）、直接索引
   （错位碎片）、走表（完整机场）。

**顺带纠正 V12 的两处说法**

- 表里原本写「SBPOWERPLANT / JBBARRACKS / ABPOWERPLANT 烘焙后 z≈0」——那是
  baseline 偏移，不是烘焙。这批网格根本没有 `i0/w0`（`skins=0`），
  `bake_rest_pose()` 不动它们。结论（刚性网格靠 baseline 落地）不变。
- 「`header_bbox` 不可靠」要加限定：对**蒙皮**网格它是可靠基准，对刚性网格才是
  另一个范围。

**落地**

- `native/src/w3dmesh.cpp`：解析声明串后的 u16 表 → `W3dMesh::bone_remap`。
  表存在但覆盖不了实际 `i0` 时（有些记录尾部填的是别的东西）自动丢弃、退回直接
  索引，避免越界。
- `native/src/w3dhierarchy.cpp`：`bake_rest_pose()` 先过表再取 `world[]`。
- `native_probe modelpack` 新增可选尾参：按资产 stem 直接入包，绕开地图
  `ObjectsList`。调试画廊要摆的建筑（例如 `abairfield_bld_skn`）没有哪张教程图会
  放，靠它才能看一眼。tutorial_advanced 图 18 个类型 + 5 个 stem = 23 个，22 个带骨架。
- `native_probe skinmesh` 输出加 `remap=N`。

**还能再往下走的**：`W3DAnimation` 的第二种块（tag `0x77f97305`）字段顺序仍未定，
播放先不开；`_DOOR` 这类无 `i0/w0` 的部件已经知道要靠容器/挂点记录定位。

## V14 —— 地图物体真正出场（2026-12-01）

V13 之后模型本身是对的，但场景里几乎看不到东西。这一版把 `ObjectsList` → 实例
这条链接通，并在过程中揪出三个各自独立的问题。

**1. 阵营前缀长度。** `t.compare(0, 7, "allied")` 比的是 7 字符子串 `"alliede"`，
恒不相等（`"allied"` 是 6 字符）。所有 `Allied*` 类型都退回原始名字去查网格表，
自然查不到。修正后类型数 18 → 29。

**2. 候选记录择优。** 原来按后缀 `_bld_skn / _skn / _bld / ""` 取第一个命中。
`AlliedWarFactory` 因此拿到 `abwarfactory_bld`（28 KB，只是顶棚+门），本体是裸
stem `abwarfactory`（389 KB）。新规则：**蒙皮体优先，同类取记录最大**。
`AlliedBarracks` 于是取 `abbarracks_bld_skn`（319 KB，可装配、包围盒与 header 全等）
而不是 `abbarracks`（471 KB，无 `i0/w0` 的静态壳）。

**3. 未知类型不再画盒子。** `footprint()` 原来有兜底分支，给所有不认识的对象一个
彩盒，基地前面因此长出一片彩色圆柱。现在返回 `false` 直接跳过，场景干净。

**别名表**（美术 stem 与类型名不一致）：

```
AlliedConstructionYard -> abconyard     AlliedWallPiece/WallSegmentPiece -> abwall
Soviet/Japan 同构       -> sbconyard / jbconyard / sbwall / jbwall
```

**顺带收紧骨骼表校验。** V13 的判据「每个值 ≤ 1024」太松：`ABCONYARD_SKN` 的尾部
不是骨骼表，解出来是 `768, 1024, 1280, …`（同一串字节错位读），照样通过了校验。
新判据：首项必须是 0、全部 ≤ 255（i0 是 u8，骨骼下标不可能超）、且单调不减。
机场表 `0,5,…,27` 通过，基地车表被丢弃并退回直接用 `i0`。

设备实测：

```
objects=1963 模型 36/36 种 / 105,979 面
focus AlliedAirfield at world -0.569,-0.019,-0.025
pack mesh 18 baked=9624 baseline=-0.033 bbox=119.5x179.0x90.2
```

截图 `docs/map-allied-base.png`、`docs/airfield-on-map.png`。

**已知缺口**：`AlliedConstructionYard` 无贴图（贴图表里只有 `ABConYard_UPGRADE`，
正片多半在共享图集上）；`ABCONYARD_SKN` 的顶点包围盒（z −45..66）与 header
（z −2..84）不一致，像是「未展开的基地车」，暂靠 baseline 落地。

## V15 —— 动画压缩区解开：`0x77f97305` 开始出真旋转（2026-12-01）

**状态**：动画通道已经能解成连续、单位化的四元数，播放条路上再无未知格式。

**卡点回顾。** V14 结束时块头 44/60 字节已对账，压缩区却怎么摆都发散：第一包
`|q|` 从 1.0000 平滑爬到 1.0091，第 16 帧跳到 1.15，之后一路飞到 8.34。试过
「下标 + 16 增量」「16 增量 + 下标」「4 下标 + 帧主序增量」四种切分，试过用单位
模长反解滤波系数，也试过按 `1 - sin` 表逐个下标全网格搜索 —— 都不成立。

**真正的线索。** 用 tag 常量 `0x77f97305` 在 `.text` 里全部 5 处出现定位，找到
工厂 `0x9b51f0`：它按 `+0x20`（bits）分派，4 → vtable `0xc6bce0`，8 → vtable
`0xc6bcf4`，对象都是 0x38 字节。8 位 vtable 第 4 项 `0x9a5810` 是逐帧求值，
内层循环 `0x9a0420` 就是反量化器：

```
movzx eax, byte ptr [ebx]              ; packet[0] = 滤波下标
movss xmm0, [eax*4 + 0xcb8840]         ; filtertable[index]
mulss xmm0, [esi + 0x14]               ; * Scale
mulss xmm0, xmm1                       ; * 0.0625   ([0xc0a134])
movsx ebp, byte ptr [ebx + eax + 1]    ; 有符号 8 位增量
mulss xmm2, xmm0
addss xmm2, [esp + edx*4 + 0x14]       ; 累加
add ebx, 0x11                          ; 下一个分量：+17 字节
```

滤波表由 `0x99bda0` 惰性生成到 `0xcb8840`（前 16 项 1e-8…1e7，其后 240 项
`1 - sin(radians(0.375 i))`），生成常数在 `0xcb8d48` = π/180、`0xc0ade4` = 0.375。

**缺的那一个常量。** `0xc0a134 = 0.0625`。整条链上只有它推不出来：增量的形状
一直是对的，只是整体被放大了 16 倍，所以每包都飞离单位球面。补上之后：

```
SBAIRFIELD_DOOR_OPN   18 通道  残差 4e-5  转角 44.6 / 62.0 / 69.8 / 134.7 度
ABAIRFIELD_BLD_BLD    10 通道  残差 4e-5  转角 全部恰好 90.0 度
ABCONYARD_SKN 待机     3 通道  残差 1e-4  739 度（雷达持续旋转）
```

同盟机场的部件**正好各转 90°**，这是格式正确最硬的旁证 —— 不是拟合出来的，
是数据自己说的。

**产物。**

- `tools/anim_decode.py`：参考解码器，带 `--emit` 输出 `RA3Q` 二进制轨道。
- `native/tools/native_probe.cpp`：`animdec` 子命令已同步到同一套算术（本机无
  编译器，未重新编译，等 NDK 环境）。
- `docs/W3D_ANIMATION.md` §3/§4 重写，把头部字段语义、解压循环、滤波表、
  0.0625 和验证表全部落纸。

**下一步**：把 `RA3Q` 接到蒙皮烘焙，先让机库门在静止模型上真正开合；再补
`W3DHierarchy` 下标与块表的对齐，然后才谈混合与状态机。

## V15b —— 动画落到模型上：`animplay` 跑通（2026-12-01）

**状态**：解码出来的四元数已经能驱动真实网格，端到端验证完成。

**改动。**

- `w3dhierarchy` 新增 `animated_world()`：按 `translate(pivot) * rotate(rest * delta)`
  逐骨合成世界矩阵，`delta` 是动画给的单位四元数（骨骼局部空间里后乘）。父链不保证
  父在前，所以按「父已就绪就合成」多趟推进，残缺链回退静止姿态而不是把模型清零。
- `bake_rest_pose` 拆出 `bake_pose(hierarchy, mesh, world)`，两者共用同一段蒙皮循环。
- `native_probe animplay <mesh> <hier> <anim> <outprefix> [帧…]`：每帧把顶点还原成
  骨骼空间的原始拷贝，再摆姿势、导出 OBJ。

**设备实测**（arm64，`192.168.11.111:5555`）：

```
anim frames=45 fps=24 channels=10 bones=28
frame 0/12/24/47 baked=9747
```

四帧 OBJ 逐顶点比对：

| 帧 | 位移顶点 | 最大位移 |
|---|---|---|
| 12 | 0 | 0.000 |
| 24 | 3,426 | 35.899 |
| 47 | 4,355 | 59.238 |

前 12 帧静止、之后部件转满 90° —— 与解码出的转角一致。

**顺带确认的坑。**

- 探针上设备必须 `-static-libstdc++`，否则 `cannot locate symbol _ZTTNSt6__ndk1...`。
- adb 在 Git Bash 下要把 `MSYS_NO_PATHCONV=1` 打开，本地路径用 `cygpath -w`，
  否则 `/data/local/tmp/x` 会被改写成 `D:/Program Files/.../data/local/tmp/x`。
- `door.raw`（`SBAIRFIELD_DOOR_OPN`）有 18 条通道、骨骼下标到 22，而手头的
  `door_skl.raw` 只有 9 根骨，配不上；机场那对（`abairfield_mesh.raw` + `th.raw`
  28 骨 + `anim_bld.raw`）才是正确配对。

**下一步**：把 `bake_pose` 搬到设备渲染里 —— `ModelPass` 目前把世界坐标烘死在顶点
缓冲，需要改成带骨骼的实例化通道，才能让动画真的动起来，而不是导出 OBJ。

## V16 —— 动画进了渲染循环：机场真的开始建造（2026-12-01）

**状态**：解码 → 蒙皮 → GLES 绘制这条链路打通，设备上肉眼可见。

**新增 `w3dskin`。** `W3dSkinnedModel` 把网格、骨架、一条片段打包起来：`bind` 保留
骨骼空间的原始顶点（所以帧可以乱序求值），`tracks[bone]` 在构建时解码一次，
`skin_frame()` 只做乘加。输出布局与 `nativeModelPackMesh` 完全一致，
渲染端不必区分静止与动画顶点。

**包格式到 v4。** V15b 的 RA3MPK03 只有 blob，没有名字，运行时无从知道该循环还是
只播一次。RA3MPK04 每条entry 多一个 `u16 clip_len + clip`：

```
per entry: u16 type_len, type[], u32 mesh, tex, hier, anim, u16 clip_len, clip[]
```

于是建造动画（`*_BLD*`）播一次停在末帧，门和待机循环。这一条不是锦上添花——没有它，
机场落成后会当场重新盖一遍，无限循环。

**旧包不用重建。** `tools/anim_pack.py` 用「网格内容 + manifest 记录名」把 02 包的
每个 entry 回溯到原记录，再按命名规则挂片段，36 条里认出 26 条。

**JNI。** `nativeModelPackPrepare()` 在工作线程把 26 个带动画的模型解码进缓存
（`PackData` 常驻，blob 按偏移取），GL 线程每帧只剩 `nativeModelPackSkin()`：
把姿态直接写进绘制要读的那块 DirectByteBuffer，没有额外上传。

顺手修掉一个真 bug：旧的 `read_pack` 返回指向局部 `std::vector` 的指针，
函数一返回就悬空。之前一直没炸是运气，现在改成偏移量 + 常驻缓冲。

**设备实测**（`192.168.11.111:5555`，机场 28 骨 / 45 帧 / 24 fps，摆在教程图中心）：

```
model pass loaded 36 meshes, 24 animated
animated model 35 frames=45 fps=24 bones=28 once
```

| 时刻 | 与首帧相比的采样像素变化 |
|---|---|
| +0.9 s | 28,877 |
| +2.3 s | 19（已停在末帧） |

![airfield](anim-airfield-build.png)

**下一步**：CPU 蒙皮每帧复制整份顶点，24 个动画建筑同时跑时开销可观。要么上
GPU 骨骼矩阵蒙皮（28 骨正好卡 GLES2 的 128 vec4 上限），要么只重算屏幕内的实例。
再往后才是多片段 + 状态机。

## V16b —— 一条模型多条片段：电厂建完自己转待机（2026-12-01）

**状态**：多片段 + 最简状态机上线，26 个动画建筑在地图场景里 60 fps 跑满。

**包格式到 v5。** v4 每条目只有一个片段名，意味着一个模型只能挑一条动画；
但 `static.bin` 里同一座建筑既有 `_BLD` 又有 `_IDLA`、`_OPN`、`_GAG`。v5 把这一栏
扩成表：

```
per entry: u16 type_len, type[], u32 mesh, u32 tex, u32 hier, u16 clip_count,
           per clip: u32 anim_size, u16 name_len, name[]
```

踩了一个位移坑：v5 的头是 12 字节（没有 v4 的 `anim` 槽），后面紧跟 `u16 clip_count`。
`anim_pack.py` 和 `ra3_jni.cpp` 一开始都按旧的 16 字节推进，结果整张片段表读错位
（画廊 `placed 0/4`）。改成按 v5/v4/v3 分支推进后立刻正常（`4/4`）。

**`w3dskin` 改成数组。** `W3dSkinnedModel::clips` 取代单个 `W3dClip`，
`skin_frame(model, clip, frame, out)` 多一个片段下标；`is_build()` 只做 `_BLD` 名字匹配，
策略留给上层。`build_skinned_model()` 接收 `clip_payloads` + `clip_names` 两个平行数组。

**JNI 表扩成四个。** `nativeModelPackClips(pack,i)` 数片段，
`nativeModelPackClipInfo(pack,i,c)` 返回 `{frames, fps, loop}`，
`nativeModelPackSkin(pack,i,c,frame,dst)` 多了片段参数。

**渲染端状态机。** `ModelPass` 碰到 `_BLD` 就只播一次，末帧后自动切到 `idleClip()`
（优先 `_IDLA`，退而求其次取第一个循环片段）并打一行日志。实测：

```
animated model 17 clips=2 start=JBPOWERPLANT_BLD frames=101
model 17 JBPOWERPLANT_BLD done -> JBPOWERPLANT_IDLA
animated model 35 clips=2 start=ABWARFACTORY_BLD frames=61
model 35 ABWARFACTORY_BLD done -> ABWARFACTORY_GAG
```

日本电厂没有 `_IDLA` 之外的循环段，工厂则落到 `_GAG`——都是数据决定，代码不写死。

**性能。** 地图场景 26 个模型同时蒙皮：

```
frame 16.7 ms (60 fps) animated=26 skin=153 us skinned=3150
```

`skin=153 us` 是单次 `nativeModelPackSkin`，`skinned` 是累计次数。满帧。

**画面差异**（日本电厂，采样像素）：

| 阶段对 | 变化 |
|---|---|
| build → idle | 559 |
| idle → idle（相隔 1.4 s） | 47 |

待机段幅度小但确实在动，说明切段之后没有停死。

**下一步**：CPU 蒙皮仍是每帧整份顶点拷贝，要么上 GPU 骨骼矩阵，
要么只重算屏幕内的实例；状态机还缺事件驱动（开门、攻击），需要挂点系统配合。

## V17 —— 单位上场：骨骼表对齐、移动片段、角色骨架退场（2026-12-01）

**状态**：载具在地图上真的开起来了，步兵也终于长得像人。

**骨骼表错位（这轮最大的收获）。** V13 写下的规则「声明串 NUL 之后紧跟 u16 骨骼表」
只对建筑成立——建筑的串长刚好让表落在 4 字节边界上。角色骨架全部错位一个字节：

```
SovietAntiVehicleInfantry_SKN
  decl+len+1 = 184027（奇）→ 0, 256, 768, 1024 …   高位字，全 ≥ 256
  (…+3)&~3   = 184028     → 0, 1, 3, 4, 5 … 21     真表
```

错位后旧的一致性检查（≤255、单调）判无效，解析器退回直接用 `i0`。步兵的 `i0`
是 1..20，与骨架顺序差一位以上，蒙皮结果就是设备上那团白色碎片。第二条：表以
u16 0 结尾，读进来会被当成「值回退」，又一次判无效。两条一起修，步兵从「塌成
平板」变成正常站姿，包围盒 `19.4 × 24.3 × 17.3`。

定位过程没有靠猜：写了个主机端蒙皮器（`tools` 里没有，属于一次性脚本），把包里
的网格 + 骨架读出来，用与 `skin_into` 相同的公式算三视图，肉眼一比就分出了
「无表 / 对齐表 / 动画」三种结果。

**单位片段。** `CLIP_ROLES` 从 5 条扩到 15 条，补上 `_mova`/`_runa`/`_wlka`/
`_atka`/`_bida`/`_aida`。36 个条目里 34 个挂上片段，共 65 条。谁算单位不需要
外部标记：**带移动片段的就是单位**。

**移动跟着几何走。** `ModelPass` 不接收「是否在动」的标记，而是每帧比对实例
位置，位移大于 1e-6 就切到移动片段，停下切回待机。`TerrainRenderer` 给能动的
实例加了一条演示巡逻：绕出生点走半径 0.045 的圆，角速度 0.5 rad/s，朝向取切线，
起点按黄金角错开。朝向或半径错了，脚和地面当场打滑。

**角色片段被拒收。** 修完对齐，步兵静止姿态对了，一播片段又塌。逐通道量转角
发现角色片段里普遍有「整条恒定 180°」的通道——那不是姿势，是烘进记录的坐标系
翻转（建筑最大 90°，载具是 360°=单位四元数）。构建时加了判据：任一通道首末帧
`|w| < 0.02` 就丢掉整条片段。

```
21 条角色片段全部命中；建筑/载具零误伤
例外：SUANTIVEVEHICLETECH3_DOOROPEN、ABBARRACKS_GAG（各丢一条）
model pass loaded 36 meshes, 31 animated   （此前 34）
```

**设备实测**（192.168.11.111:5555，教程图）：

```
unit pass: 2 of 8 instances can travel
animated model 7 clips=1 start=AUANTIVEHICLEVEHICLETECH3_MOVA frames=121
frame 16.7 ms (60 fps) animated=31 skin=126 us skinned=3946
```

载具 1 秒位移可辨（`docs/unit-patrol.png`），磁暴步兵站姿清晰
（`docs/unit-infantry.png`）。

**下一步**：角色骨架的翻转层要解出来（怀疑与 `p0/p1` 双位置流有关），才能看到
走路；以及 GPU 蒙皮——现在同类型实例共用一份顶点缓冲，抬腿是同步的。

## V18 —— 指挥单位：点选、下达移动、到点停下（2026-12-01）

V17 只能看着单位自己绕圈。这一轮把输入接上：**点单位是选中，选中后点地面是
移动命令**，两步都落在同一套 MVP 上。

```bash
adb shell am start -n com.qzrsa.ra3port/.gles.TerrainViewerActivity \
  --es bigpath /sdcard/Android/data/com.qzrsa.ra3port/files/MapsTutorial.big \
  --es mapname 'data/maps/official/tutorial_controls_smith/tutorial_controls_smith.map' \
  --es terrainbig /sdcard/Android/data/com.qzrsa.ra3port/files/Terrain.big \
  --es modelpack /sdcard/Android/data/com.qzrsa.ra3port/files/tutorial.pak \
  --es gallery AlliedAntiVehicleVehicleTech3,SovietAntiVehicleVehicleTech3 \
  --ez freeze true
```

**先说布局这笔账。** 原来是 `LinearLayout` 竖排（标题 / 状态 / GL 视图），状态文字
每多一行，视口就变一次高度——同一次会话里实测 `780 → 740 → 1008`。后果有两层：
画面会跳；`pickUnitAt` 里所有 `viewportHeight` 反算立刻失效。改成 `FrameLayout`
把 GL 视图铺满、文字面板带半透明黑底浮在上面之后视口恒定 1826×1008，触摸坐标
与画面像素 1:1（窗口相对物理屏幕 `+94/+72`，刘海侧边加状态栏）。

**拾取的坑在半径。** 旧代码 `limit = max(56, viewportHeight*0.08)`，视口一高就放大
到 62 px 以上——点空地经常被吸到旁边单位上，所以「点地面下命令」一次都没成功过。
改成固定 44 px（约一指宽）之后，`tap 400,800 -> unit -1` 立刻正常。

**地面点不反解 MVP。** 用相机轨道状态重算射线：`forward`、`right = forward × up`、
`up' = right × forward`，NDC 按 `tan(0.45)` 与宽高比展开，再与相机目标平面求交。
三条叉积比 4×4 求逆便宜，也不会因为矩阵符号约定写反而静默返回垃圾。

**命令状态机只有两态。** 有目标就直线行驶（0.08 世界单位/秒），到点把目标置 NaN
并回落到巡逻；朝向 `atan2(dx, -dz)`（模型正面朝 −Z，`draw()` 按 `-yaw` 旋转）。
`ModelPass` 依旧只看位移决定播 `MOVA` 还是 `IDLA`，两边互不知道。

**设备实测闭环**：

```
tap 1235,359 of 1826x1008 -> unit 6 (selected -1)
order: selected instance 6 (SovietAntiVehicleVehicleTech3)
tap 400,800 of 1826x1008 -> unit -1 (selected 6)
order: unit 6 -> -0.078,0.013 (0.150 away)
model 3 SUANTIVEHICLEVEHICLETECH3_IDLA -> SUANTIVEHICLEVEHICLETECH3_MOVA (moving)
model 3 SUANTIVEHICLEVEHICLETECH3_MOVA -> SUANTIVEHICLEVEHICLETECH3_IDLA (stopped)
```

0.150 ÷ 0.08 = 1.875 s，日志间隔 1.885 s。截图见 `docs/unit-command.png`
（选中 → 1 秒后行驶中，车从画面中部开到左上，车身朝向跟着转向）。

**调试开关**：`--ez freeze true` 冻结巡逻。测试必需——巡逻半径 0.045 在屏幕上约
127 px，单位 ~57 px/s，脚本「先读投影再 `input tap`」的 300 ms 延迟就能让目标跑出
44 px 命中圈，第一轮就是这么白点两次的。

**顺带**：`findClip` 的待机判据补了 `IDA`/`IDB` 后缀。步兵的站立片段叫 `_BIDA`
/`_AIDA`，不含 `_ID`，之前会掉到「第一个非建造非移动片段」，也就是开火炮的最后一帧。

**下一步**：角色骨架的翻转层（`|w|=0` 那层）解出来，把 7.5 的拒收判据换成正交化
基变换，让步兵真的走起来。

## V19 —— 4 位增量流：角色片段全部回来，步兵会跑了（2026-12-01）

V17 有一处误判要更正。当时看到角色片段解出的四元数 `|w| ≈ 0`（= 180°），判定
「角色片段烘了基翻转，只能整条拒收」。**数据没错，是步长没对上。**

块头 +32 是 `bits`：8 位增量时每分量 1 + 16 = 17 字节，4 位增量时 1 + 8 = 9 字节
（有符号半字节，高半字节在前）。解码器只认 8 位的 68 字节包，遇到 4 位流时
`packets = size / 68` 直接算错，四元数一路积分到 (x,0,z,0)，看起来就像恒 180°。

```
bits=8  packet = 4 × 17 = 68        （建筑、载具、步兵 _RUNA）
bits=4  packet = 4 ×  9 = 36        （步兵 _BIDA / _AIDA，286 帧里有 17 条）
```

块头 +12 的 `VectorLen` 之前一直被忽略，它同时乘进步长：值为 1 的通道是**平移
轨道**（`stream_bytes = 帧数/16 × 17`，正好一个分量），驱动骨骼位移。

修法是按 `bits` 与 `VectorLen` 算 `packetBytes`，4 位时按半字节取有符号增量。
判据很硬：18 个 packet 累加完之后，每个四元数的模长仍在 0.996..1.000
（`SUANTIVEHICLEINFANTRY_BIDA` 17 条 4 位通道，模长全部达标）。

删掉 V17 的拒收判据后：

```
animated model 2 clips=4 start=SUANTIVEHICLEINFANTRY_BIDA frames=210 move=SUANTIVEHICLEINFANTRY_RUNA
animated model 6 clips=3 start=AUANTIVEHICLEINFANTRY_BIDA frames=286
animated model 8 clips=5 start=JUANTIVEHICLEINFANTRY_BIDA frames=332
model pass loaded 36 meshes, 34 animated           （V17 是 31）
unit pass: 7 of 7 instances can travel             （步兵也算单位了）
```

设备实测一次完整闭环：

```
tap 913,504 of 1826x1008 -> unit 5 (selected -1)
order: selected instance 5 (SovietAntiVehicleInfantry)
order: unit 5 -> -0.007,0.039 (0.036 away)
model 2 SUANTIVEHICLEINFANTRY_BIDA -> SUANTIVEHICLEINFANTRY_RUNA (moving)
model 2 SUANTIVEHICLEINFANTRY_RUNA -> SUANTIVEHICLEINFANTRY_BIDA (stopped)
frame 16.7 ms (60 fps) animated=34 skin=129 us
```

**姿态还不对**：几何上士兵明显前倾。试了三种合成语义（`R_anim` / `R_bind·R_anim`
/ `R_anim·R_bind`），在同一动画帧同一机位下截图对比，三者差别只有 259 px——
说明前倾来自片段本身而不是合成顺序（脊柱三根骨的绑定旋转只有 2°~13°，三种写法
几乎等价，而动画值本身就有 20°~30°）。要么这就是磁暴步兵端炮的战斗待机，要么
还差一层基变换没解出来。本版不下结论，把 `--ez frame N`（钉住动画帧）留在代码里
方便逐帧对比。

**调试开关**（三个都是给截图比对用的）：

```
--ef dist 0.045     相机轨道距离（近平面会跟着缩小，否则近距离全被裁掉）
--ef pitch 0.15     相机仰角
--ez frame 0        把每个模型钉在片段的第 N 帧
```

**下一步**：把平移轨道接进骨骼链（跑步时的上下起伏），再定角色合成语义。

## V20 —— 骨骼表改读头部字段；「角色前倾」结案（2026-12-01）

V17 花了整节篇幅在猜骨骼表的位置（声明串 + NUL、对齐 4 字节、去掉结尾 0），
V20 发现**根本不用猜**：顶点区段头的第 5、第 6 个 u32 就是项数和偏移。

```
vs+0x14 = 21         骨骼表项数
vs+0x18 = 184028     骨骼表偏移            （记录总长 184072）
```

`184028 == align4(183940 + 86)` 对全部 36 个条目成立，这就是 V17 那条「对齐 4 字节」
规则的来源；而真实项数是 21 而不是「剩余字节 / 2 = 22」，多出来那一项正是结尾的 0。

改法：先读头部字段，校验（项数 1..1024、偏移不在顶点区里、越界检查、每项 ≤ 255）
通过就用，不通过才退回 V17 的尾部猜测。

```cpp
const uint32_t table_count  = rd32(d + vertex_section + 20);
const uint32_t table_offset = rd32(d + vertex_section + 24);
```

为什么要改：角色记录的声明串在**记录末尾**（`decl_offset=183940` / 长度 184072），
尾部猜测从声明串往后读直接跑出 payload，`read_table` 返回空表 → 退回原始 `i0`。
36 个条目现在全部走头部路径。

**「角色前倾」是误判，V20 结案。** 换了三个角度拍、并把每个条目的静止姿态包围盒
打进日志之后，真相很清楚：

```
model pack 2  SovietAntiVehicleInfantry  box=-8.24,0.00,-11.20..11.17,17.26,13.09
model pack 6  AlliedAntiVehicleInfantry  box=-6.19,0.00,-9.08..15.53,20.91,12.83
model pack 8  JapanAntiVehicleInfantry   box=-5.15,0.00,-8.96..15.12,22.61,13.16
model pack 11 AlliedInfiltrationInfantry box=-2.31,0.00,-9.16..3.29,25.01,9.06
```

普通兵只有 5.6 宽，三种反载具步兵全是 20 上下——差的那 15 个单位就是**肩扛发射筒**。
V19 看到的「一条横飞的板子」是炮身，它又黑又平、正好与视线平行，侧后看必然误读；
绕到正前方拍（`docs/unit-marker.png`）就是双手端炮的姿势。合成语义 `R_bind · R_anim`
保持不变，建筑（机场顶盖 90°）与角色（站、跑、端炮）同时成立，不再有第二候选。

**新增的诊断日志**（每个条目一行，烘焙后按渲染坐标量）：

```
model pack <i> <type> verts=<n> tris=<n> tex=<w>x<h> box=<min>..<max>
```

这条日志比截图快得多：骨骼表读错时 `minY` 不会等于 0、横向尺寸会突然比同级单位
大一个量级（机场停机坪那次是 `(-106,-89,-23)..(69,99,78)`）。

**顺手记两件踩过的坑**：

- `native/build_host.sh` 少了 `w3danim.cpp` / `w3dskin.cpp`，`native_probe.exe` 链接
  直接报 `undefined symbol: ra3::decode_channel`。主机探针和 Android `.so` 的源文件
  清单必须同步，否则会拿一个**几周前的旧 exe** 去验证新逻辑——本轮就被它骗过一次：
  旧 exe 报 `remap=0`，而设备上跑的 `.so` 早就有表了，于是「改了却没变化」白查半小时。
- 判断「设备上的画面到底有没有变」不能只看截图：`--ez freeze --ez noanim` 下画面
  是静止的，但**状态栏那几行字（内存、温度）每秒都在变**，整图 md5 永远不同，
  裁到模型区域才是 0 差异。

**选中环 / 目标十字**（V18 只在状态栏写一行字，真机上看不清）：48 段折线贴地画圈，
半径按模型 bind 顶点算（`max(r×1.15, 6×modelScale)`），抬高 0.0012 世界单位并保持
深度测试。关掉深度测试会让整圈浮到车顶上，抬高 0 则与地面 z-fighting 出条纹。
截图见 `docs/unit-marker.png`。

设备实测（同一个步兵，选中 → 命令 → 跑步 → 停下）：

```
tap 941,473 of 1826x1008 -> unit 5 (selected -1)
order: selected instance 5 (SovietAntiVehicleInfantry)
tap 686,688 of 1826x1008 -> unit -1 (selected 5)
order: unit 5 -> -0.030,0.026 (0.038 away)
model 2 SUANTIVEHICLEINFANTRY_BIDA -> SUANTIVEHICLEINFANTRY_RUNA (moving)
model 2 SUANTIVEHICLEINFANTRY_RUNA -> SUANTIVEHICLEINFANTRY_BIDA (stopped)   [0.47 s 后]
```

0.038 ÷ 0.08 = 0.475 s，与日志间隔 0.486 s 对得上。注意第一行：触摸坐标
`941,473` 是**视口坐标**，屏幕坐标要减 `+94/+72`，这是脚本命中率的最常见坑。

**下一步**：平移轨道（`VectorLen` 1..3）接进骨骼链；然后才是 GPU 蒙皮。

---

## V21 —— 模型配色：步兵贴图是灰阶明度图

用户反馈「现在模型颜色看着都有问题」。查下来是三个独立的问题叠在一起。

**一、角色贴图不带色相。** 只统计 alpha ≥ 128 的像素：

| 条目 | 平均 RGB | 平均饱和度 |
| --- | --- | --- |
| `SovietBarracks` 512² | 80.8 / 83.7 / 64.6 | 21.5 |
| `AlliedAntiVehicleVehicleTech3` 256² | 78.4 / 81.6 / 88.9 | 11.1 |
| `SovietAntiVehicleInfantry` 128² | 146.7 / 149.6 / 150.4 | **4.2** |
| `JapanAntiVehicleInfantry` 128² | 148.5 / 148.3 / 148.2 | **2.5** |

建筑和载具自己带颜色，角色是纯灰阶。RA3 的步兵 shader 把它当明度图乘阵营色，
我们直接当颜色用，于是士兵一律发灰。

**二、80 % 的面采到 `(0,0,0)`。** 角色贴图的 UV 岛铺满 0..1，但只有 27 % 画过，
其余是 alpha=0 的透明黑。按朝向筛出正对相机的 682 个三角形，其中 545 个（80 %）
质心落在 alpha<8 的区域。这就是黑白斑马纹的来源。对照实验全部排除「读错」：
V 翻转 / U-V 互换 / 0.5 缩放 / ±0.25 平移最高只到 33.9 %（基线 17.7 %）；
把 716 张贴图按「UV 岛内不透明率 − 岛外」排序，前排全是烟雾火焰图，说明这套 UV
和任何一张图都对不上，它本来就是给这张灰阶图画的。

顺带查清：`SovietAntiVehicleInfantry` 的网格记录是
`W3DMesh:SUANTIVEHICLEINFANTRY_SKN.FLAKTROOPER` ——**防空步兵**。19.4 宽的包围盒、
贴图中央那根粗管子都是肩扛防空炮，V19/V20 里「被拉长的肢体」其实是炮身。

**三、模型环境光沿用地形的。** 教程图 ambient 0.14，贴图均值 147 乘上去只剩
三分之一亮度，所以即使贴图对了也发黑。模型改为 `ambient = env*0.5 + 0.34`、
`diffuse = 0.92`，`ndl` 下限 0.12 → 0.38。

修法：

- 上传前对贴图做 24 轮 3×3 扩散填充（`fillTransparent`）：每个透明像素取邻域已绘制
  像素均值并标记为已绘制，颜料长进空区，跨缝的面能接上旁边的颜色。只涂一个全局平均色
  会让炮身变成一块没有细节的平板，这是第一版的教训。
- 片元里 `if (tex.a < 0.5) base = uVoid * uTint;` 兜底（`uVoid` = 该贴图不透明像素
  平均色，Java 侧算好逐模型传入）；灰阶图再做 `mix(uVoid*uTint, tex, 0.45)`
  压对比——明度图直接画出来是硬黑白。实测模型区域纯黑像素（均值<30）8009 → 18。
- 饱和度 < 8 的贴图判为明度图，乘阵营色（`Allied 0.58/0.65/0.78`、
  `Soviet 0.66/0.64/0.55`、`Japan 0.84/0.80/0.70`）；有颜色的贴图 tint 保持 1。
- 天空从写死的 `(0.05,0.07,0.10)` 改成跟环境光走
  （`min(0.78, 0.26+ambient*0.88)`，乘 `0.84/0.93/1.06`），白天地图不再是夜空。
- 占位盒（包里没有的类型）派系色降饱和，满屏红蓝柱子变灰调。

新增主机端命令 `texlist` / `findrec` / `texmatch`，用于按关键字倒记录、按贴图
统计颜色、按 UV 岛相关度匹配贴图。设备侧加了 `--ei cull 0|1|2` 与
`--ez alpha true` 两个诊断开关（`docs/cull-modes.png` 是三格对比：0 与 1 一致，
说明绕序是 CCW 且没有错误暴露的内部面）。

**仍未解决**：73 % 的 UV 岛为什么没被绘制。可能是 `static.bin` 里只留了 128² 的
运行时版本（原图分辨率更高），也可能是美术按「不可见」留空。现在用平均色兜底，
远看正常，贴近看那几块仍然偏平。

## V22 —— 平移轨道的通道类型定案；三种合成语义实测均不成立

延续 V19 留下的「平移轨道没接进骨骼链」。这一版把块头字段彻底对上，并把轨道真正接进
`skin_frame` 做了受控实验，结论是**默认仍然不能打开**。

**字段定案。** 对照 OpenSAGE 的 `W3dAnimationChannelType` 后确认压缩块头：

```
+4  u32  通道类型 0/1/2 = TranslationX/Y/Z，3 = Quaternion
+8  u32  帧数（向上取整到 16）
+12 u32  VectorLen（1 或 4）
+16 u32  枢轴下标
+20 f32  Scale
```

§3 原先写的「+4 恒为 3」是错的：3 只是四元数通道的取值。同一个枢轴可以有三条独立
标量轨道（磁暴步兵 `RUNA` 的枢轴 1 有 X/Y 两条，枢轴 3 有 Z 一条），靠 +4 区分。
标量通道的基准区只第一个 float 有效，后三个是垃圾，不能像四元数那样整读 f32[4]。

**实现。** `W3dAnimChannel.axis` 读 +4；`W3dClip.offsets` 按骨骼存 `3×帧数` 个 float；
`animated_world_ex()` 支持忽略 / `pivot+offset` / 替换枢轴 / OpenSAGE 顺序四种插入
方式；JNI 暴露 `nativeTranslationMode`，设备开关 `--ez trans 0..3` 可逐帧切换。
主机探针新增 `animtrans`，`animplay` 也接受 `trans=<0..3>`。

**实验结论（反对打开）：**

| 语义 | `SUANTIVEHICLEINFANTRY_RUNA` 帧 0/16/32 包围盒深度 |
|---|---|
| `trans=0` 忽略 | 26.65 / 25.55 / 26.10 |
| `trans=1` `pivot+offset` | 18.63 / 16.22 / 17.53 |
| `trans=2` 替换枢轴 | 12.37 / 12.04 / 12.79 |
| `trans=3` OpenSAGE | 20.19 / 18.90 / 19.25 |

设备近景（实例 2、固定帧 0、相机距离 0.02）逐像素对比：`trans=1` 把双腿收进肩扛
炮身后面，比 `trans=0` 明显更差。默认值保持 0，V19/V20/V21 的渲染结果不受影响
（日志仍是 `60 fps / skin 53 us`）。平移轨道的真实合成顺序仍未解，下一步应回到
`RA3.exe` 里看骨骼求值的调用点，而不是继续猜矩阵乘法顺序。

顺手补了 `--ei focusindex N`，可以聚焦同名单位的第 N 个摆位；V22 就是靠它找到
未被其他单位遮挡的步兵实例来做对比的。

### V22b —— 纠正 V22 的 OpenSAGE 顺序；第五种语义也不成立

复核 V22 标成「OpenSAGE」的 mode 3，发现描述错了。对照 OpenSAGE 的
`Transform.cs`：`Transform.Matrix = Scale·Rotation·Translation`（行向量），
`ModelBoneInstance.Matrix = AnimatedOffset.Matrix × Bind.Matrix`。所以行向量下是
`R(delta)·T(offset)·R(rest)·T(pivot)`，转置到我们列主序的 GL 布局应为
`T(pivot)·R(rest)·T(offset)·R(delta)`：offset 夹在两个旋转之间，而不是加在父空间。
mode 3 除了位置不对，还把 delta 合成进 rest 四元数之后又单独乘了一次，等于转了两遍。

新增 `TranslationMode::OpenSage`（`--ez trans 4`）：保留 rest 四元数，把 delta 作为
独立矩阵放在链尾，offset 用 `T(offset)` 插在 R(rest) 与 R(delta) 之间。frame 0 包围盒
`(-8.11,-7.43,0.40)..(10.29,11.20,16.52)`，Y 下界与 trans=1 的 -7.43 完全一致：多数骨骼
rest 四元数接近单位阵，两种顺序在数值上退化成同一件事，bone 1 的 `offset.Y≈+8.1`
照样把整条腿链抬高 8 个单位。**结论不变：默认仍忽略平移轨道。**

排除的两个可能性：① offset 不是垃圾值（骨盆 Y≈8 与模型总高 20 同量级，56 个 key
连续变化）；② 平移通道与四元数通道共用同一套骨骼下标（22 根骨骼里 20 条四元数 +
每骨骼 3 条标量），不存在第二套编号空间。真正原因仍要回到 RA3.exe 的求值调用点。

本版只改了实验开关与文档，默认渲染路径（`trans=0`）零回归。

设备近景（focusindex=2、frame 0、dist=0.02）对照 `t4_compare.png`：trans=4 把整条腿链
抬到画面上沿，只剩脚尖在草地上方，比 trans=0 明显更差；skin 仍是 55us / 60fps。
V22b 到此结案，不改默认行为。

## V23 —— 阵营色从近灰提到可辨识的红褐/蓝/黄褐

V21 用灰阶明度图乘阵营色解决了黑白斑马纹，但配比偏保守：Soviet tint 是
`0.66/0.64/0.55`（近似中性灰），再被 `mix(..., 0.45)` 稀释一半，设备上的磁暴步兵
仍是灰白色，分不出阵营。V20 的截图 `soldier_zoom.png` 放大后确认了这一点。

改动只在 `ModelPass.java`：三阵营 tint 换成 Allied `0.40/0.58/0.88`、
Soviet `0.72/0.44/0.34`、Japan `0.78/0.68/0.40`；片元里灰阶分支的 mix 从 0.45
提到 0.55。占位盒的降饱和色（V21b 定案，场景里有几百个）保持不动。

设备 `tint_compare.png` 对比：旧版士兵灰度偏白，新版是清晰的苏联红褐色，护甲
明暗与肩扛炮的细节都保留；`tint_compare2.png` 对比了更亮的 `0.92/0.52/0.40`
方案，最终选了更沉稳的 `0.72/0.44/0.34`。彩色贴图模型兵营/坦克不受影响——
它们的 `uMono=0`、`uTint=1`；全场景逐像素差分只有 2789/2073600 个像素变化。
性能不变：60 fps / skin 55 us。

## 场景对象覆盖率诊断（V23 附带，未改代码）

场景里大量占位盒一度被怀疑是 `modelIndexFor()` 的精确匹配失效。解析
`dev_tutorial.pak`（RA3MPK05，条目名是 **u16 长度**前缀，不是 u8）确认 36 个条目名
与地图 ObjectsList 用的是同一套完整类名：`AlliedAntiVehicleInfantry`、
`SovietCrane`、`JapanWallSegmentPiece` ...，不存在 `AUANTI...` 缩写与全称失配的问题。
把教程地图 2156 个对象与 36 个 pack 名做交集，只有 **5 个** `SovietAntiVehicleInfantry`
命中；多人图 `map_mp_2_black1b`（103 种对象）里连一个建筑/单位都没有，全是
grass/coral/rock/cliffwall 等地形装饰。

结论：场景空旷是**地图内容**问题，不是渲染或匹配 bug。`ObjectsList` 只装场景装饰，
玩家起始单位/建筑在 PlayerList 之类的别的 chunk 里。环境装饰网格在
`StaticStream.big` 的 1554 条 `W3DMesh:` 记录里按通用词（TREE/ROCK/PALM/CORAL）
基本搜不到，`GlobalStream.big`/`Apt.big` 也没有，推测随地图或 Terrain 打包。
下一步若要丰富场景，应先把装饰网格的来源定位清楚，而不是改精确匹配逻辑。

## V24 —— 逐实例动画相位错开

V14 留下的「同类实例共用一份顶点缓冲、抬腿同步」是可见的玩法问题。当前 CPU 蒙皮
55 us 远没有到瓶颈，所以不碰 GPU 骨骼矩阵那套大重构，只在 `ModelPass` 内部做轻量
错开：每个绘制槽位持有自己的 direct buffer，相位由世界坐标哈希得到，与绘制顺序无关。
`--ez stagger false` 可回到旧行为，`--ez staggerlog true` 一次性打印相位便于诊断。

设备证据（`st_compare.png` / `z_compare.png` 及其像素差分）：冻结帧 0 时 `skinned`
34→39，非冻结 6 秒累计 2555→3341，均为每帧多 5 次，对应 5 个步兵；相位日志给出
70/142/188/138/75（210 帧）。视觉上站姿差异很弱，原因是 `BIDA` 待机片段帧 0 与 70
顶点位移上限仅 0.06；`RUNA` 同两帧是 11.77，所以移动状态下错开才显著。这不是渲染
bug，是动画数据本身的幅度。性能 60 fps / skin 107~113 us，无回归。

附带发现：用 `--ez freeze true --ei frame 0` 做截图对照时，广角画面里看不到那 5 个
步兵，差异全落在 HUD 的温度/频率读数上；要验证模型必须 `--es focus` 到具体实例。

## V25 —— 战役地图跑起来了：槽位数组越界、地图环境光为 0

前几轮都在教程图上验证，那张图只有 5 个实体。这次换成战役第一关
`camp_s01_leningradcanals`（410×410，4605 个对象，其中 100 个能命中 pack 的 36 个模型），
立刻暴露两个只在"多实例"和"真实地图"下才会出现的缺陷。

**① `ModelPass.ensureSlot()` 越界崩溃。** 槽位数组按 64 预留，扩容写在一个 `else if`
分支里，于是**第一次调用如果就是高槽位**（本图首个被绘制的实例下标是 80），数组停在
64 而直接索引 80 → `ArrayIndexOutOfBoundsException: length=64; index=80`，GL 线程
崩溃、Activity 被系统 force finish（logcat 里只有 `Force finishing`，很容易误判成
"加载失败"）。改成先按 `slot + 1` 算需求长度，初次分配与扩容走同一条路径。

**② 部分零售地图的 `GlobalLighting` 环境光是 `0,0,0`。** 本图
`ambient=0,0,0 diffuse=1.6,1.45,1.45`：它靠预烘焙光照和点光源，我们没有这些，
于是整个世界纯黑（截图里只剩水面的一点蓝）。`setEnvironment()` 给每个通道加
`0.40` 下限，太阳方向仍决定明暗；教程图 `0.59` 高于下限，画面零变化。

**③ 工具补齐。** 宿主机探针新增 `list`（`info` 只打前 5 条，看不到全量条目）、
`chunkdump`（按名字导出任意 chunk）、`bigpack`（把单个资产封成最小 BIG4）。
有了 `bigpack` 就不必把 203 MB 的 `MapsCampaign.big` 推上测试机：抽出 346 KB 的
`.map` 重新封包即可。注意 BIG4 头的端序是混的——`archive_size` 小端、`count` 与
`index_size` 大端，索引里 offset/size 都是大端；写错就会得到
`implausible index: count=1 index_size=1493172224`。

**实测。** 60 fps / skin 37 us / `animated=34`；100 个实例里 69 个带移动片段，
近景能看到日军步兵的卡其色军装与护甲，远景能看到岛屿地形、草地与建筑轮廓。
遗留：水面附近出现上下镜像的重影，尚未定位（怀疑水面 plane 与地形双重绘制）；
地图贴图在近景呈明显的重复平铺块，属于既有的 atlas/UV 问题。

### V26 —— 默认取景把相机放在地图中心，镜像重影消失

V25 遗留在水面附近的那片「上下镜像」不是水面画错，也不是地形重复绘制：
`target` 一直是 `(0,0,0)`，也就是地图**一角、海平面高度**。教程图只有 235×310、
海拔差 1000 出头，相机在角落上方还站得住；换成 410×410、海拔 0..8960 的列宁格勒，
相机直接埋进地里，于是屏幕上先看到的是从下方看的地形背面——一片镜像的城。

`buildObjects()` 末尾补了默认取景：没有显式 `--es focus` / `--ef dist` 时，
目标点取地图正中并按其真实海拔，轨道距离设为 `1.9`（每张地图都归一化到 -1..1，
所以一个常数对所有地图都成立）。

对照：`fr_camp.png`（修复前，镜像城）→ `g_camp.png`（修复后，整张列宁格勒一次看全，
四周陆地、中央水域、楼群细节都在）；`g_tut.png` 是教程图的新全景，水面/草地/道路
都正常。俯视 1.52 rad 时原本就没有镜像，进一步印证是相机位置问题而不是绘制问题。

## V27 —— 每张地图一套模型包；水面高度以摆位为准

**按地图打模型包。** `native_probe modelpack` 早就能按 `Allied/Soviet/Japan` →
`AB|AU / SB|SU / JB|JU` 的前缀替换把对象类型解析到网格，但一直只用教程图打过 36 型。
这次对战役图跑一遍：4605 个对象里解析出 **18 个类型**、188 个实例，包体 7 MB
（教程包 36 型 21 MB）。分辨率提升直接来自"每张图只带自己需要的模型"。
新脚本 `tools/build_map_pack.sh` 把三步串起来：`modelpack` → 导出解压的
`static.manifest` / `static.bin` → `tools/anim_pack.py` 补全片段表。

只跑 `modelpack` 时每个类型只挂**一条**动画，单位拿到的是 `_BIDA`（待机），
于是 `unit pass: 0 of 188 instances can travel`——单位不能走。补全片段后变成
**110 / 188**，日志里能看到 `JUSCOUTINFANTRY_BIDA/AIDA/MOVA/MOVB` 四条片段和
`-> RUNA` 的切换。

**水面高度不能只看 GlobalWaterSettings。** 本图 `water=200`，换算成高度图单位是
`200 × 32 = 6400`；而地图把苏军兵营和大量步兵摆在 **3328** 这层台地上——6400 的水面
等于把整片下城区淹掉，截图里兵营整个泡在蓝色里。用 `--ez water false` 关掉水面后
地面立刻变回草地，确认蓝色确实来自水面而不是贴图。

所以在 `buildWater()` 里给水面加了一个上界：**地图自己摆过对象的最低地面高度 - 8**。
列宁格勒被压到 1010（全城露出水面），教程图压到 6392（原 6400，几乎不变，湖还在）。
依据很直接——地图把兵营放在那层台地上，就是在说那层是干地。
新增调试开关 `--ez water false`，用来区分"蓝色来自水面"还是"来自贴图/光照"。

### V27b —— 占位盒默认关闭

有了真模型之后，占位盒就从"提示这里有东西"变成了纯噪音：兵营近景里十几根灰柱子
把建筑围住，比空着还难读。教程图关掉前后几乎没差别（那张图的占位盒本来就少），
所以直接改成**默认不画**，`--ez boxes true` 可以找回。

对照 `bx_true.png`（灰柱环绕）与 `bx_false.png`（同一机位，只剩兵营、士兵和铺装地面）。

## V28 —— 框选多单位 + 队列路径

V18 的单选/直达命令已经能在设备上闭环，但战役图有 110 个可移动实例，逐个点选太慢，
一次只能给一个终点也打不出战术路线。这次把它扩成**小组指挥**：长按拖动画框选中
屏幕内所有可移动单位，之后每次点地面给整组追加一个路径点。

**输入。** 单指拖动原本是轨道相机，所以框选用**长按 280 ms 后拖动**：`ACTION_DOWN`
挂一个延时任务，手指位移超过 12 px 就取消（仍是旋转），双指落下也取消（仍是平移/缩放）。
GLES 视图上面叠了一个不参与触摸的 `SelectionOverlay`，只在长按期间画半透明绿框；
文字浮层同时改成白字，之前默认黑字压在半透明黑底上几乎读不出来。

**数据。** `TerrainRenderer` 把原来的 `selectedUnit` + 单目标 `unitTargetX/Z` 换成
`boolean[] unitSelected` / `int[] selectedList` 和每单位 `MAX_PATH_POINTS=16` 的环形队列
（`unitPathX/Z` + `count/head`）。`updateUnits()` 每帧只追队首，到达就 `head++`；
地面点击调用 `appendWaypoint()` 给整组追加，按 `ceil(sqrt(n))` 列排布编队，
间距 0.022 场景单位。已走过的点先压实再追加，所以队列可以无限延长；超出 16 个
未走点才丢最旧的一个。双击复位时清空选择和路径。

**渲染。** 每个选中单位脚下画绿环，剩余路径点连成黄色线并画十字；标记按 `modelScale`
取尺寸，单独用已有地形 program + 顶点色绘制，不新增着色器。

**踩坑。** 第一版按帧初队列长度算 marker 顶点缓冲，UI 线程追加路径点与 GL 线程绘制
发生竞态：`BufferOverflowException at putMarkVertex`，GL 线程 FATAL 后 Activity 直接退到桌面。
改成按 `selectedCount * (MARK_SEGMENTS*2 + MAX_PATH_POINTS*6)` 预留最坏情况，
用 `written` 记录实际写入顶点数再 `glDrawArrays`，竞态消失。

**实测。** 列宁格勒战役图，`--es focus JapanScoutInfantry --ef dist 0.09 --ez freeze true`：
长按框选命中 2 个单位；两次间隔地面点击输出
`order: group 2 -> 0.168,0.578` 与 `-> 0.189,0.568`；两名步兵按编队移动到目标区域，
HUD 显示 `选中: 路径 ×2 → 19,57（第1段）`。60 fps / skin 25 us / animated=13，无 FATAL。
截图 `docs/unit-group-path.png`。

## V29 —— DXT3 显式 alpha 与「灰阶贴图」误判

用户反馈「有些贴图显示都不对，感觉颜色也不对」。先把战役包 14 张贴图和教程包
36 张贴图全部导成对照图，再看数据，而不是直接调灯或整体改色。

**DXT3。** `decode_dxt5()` 过去被复用来解 DXT3/DXT2，把显式 4 位 alpha 当成
DXT5 的 8 级插值，锐利镂空变soft梯度；DXT2/DXT4 的预乘颜色也没还原。
现在 `decode_dxt3()` 按 nibble×17 读 alpha，`write_straight()` 对预乘格式做除法。
主机端 `native_probe dds` 与独立 Python 解码对比：DXT3 贴图
`JapanAntiVehicleVehicleTech1` 的 RGBA CRC 都是 `9b750383`，DXT5
`JapanScoutInfantry` 都是 `270aa27e`。

**颜色。** V21 的判据是「不透明像素饱和度 < 8」，但实测
`JapanPowerPlant` 6.45、`JapanNavyScoutShip` 6.00、`JapanAntiInfantryVehicle`
5.69、`JapanAntiVehicleShip` 6.88 都是自带颜色的建筑/载具贴图，被整张乘上日本黄；
日志里能直接数出旧版一共给 8 个类型加了 tint，其中 3 个不是角色。
新判据加上类型名后缀白名单：只有 `Infantry/Ranger/Engineer/Sniper/Rocketeer/
Trooper/Conscript/Commando/Spy` 结尾（或含 `commando` 且不是车辆/舰船）的角色贴图
才允许染色。设备日志从 8 条降到 4 条，正好是战役图里 4 个步兵。

**实机。** `192.168.11.111:5555`，列宁格勒图聚焦 `JapanAntiVehicleVehicleTech1`
同一机位：修复前右侧电厂/建筑是黄褐色，修复后恢复灰白机身配青/红警示细节，
与 `Texture:JBPowerPlant` 的原图一致；士兵聚焦场景仍是日本黄褐。
60 fps / skin 25 us，无崩溃。对比图 `docs/texture-color-fix.png`。
新工具 `tools/inspect_pak_tex.py` 可以导出整个模型包的贴图对照图。

## V30 —— 补齐有网格无贴图的三个类型

用户继续要求处理贴图。先做归因，再改打包器：列宁格勒图 18 个已解析类型里
4 个打包日志显示 `tex no`，实机就是灰白/淡蓝纯色块。把 4 个 stem 逐个丢进
`findrec`，发现前三个是**名字变体不匹配**，第四个是资产本身没有贴图：

```
julighttransportvehicle     -> Texture:JULightTransportVehicle_02
juantistructureship_skn     -> Texture:JUAntiStructureShip01
jbconstructionyard_skn      -> Texture:GB_Conyard01   (跨阵营共享)
ap_miragetree01             -> 无 Texture: 记录（伪装树纯色网格）
```

`native/tools/native_probe.cpp` 的 `tex_for()` 增加编号变体、共享图别名和受约束
的后缀回退，并过滤 `_nrm/_spm/_srm` 等非颜色通道；打包日志现在打印选中的
`Texture:` 名。重建的 pak 从 14 张贴图涨到 17 张，18 个类型只剩伪装树无贴图。

**试过但没采用。** 把 V22 的 `texmatch` UV 覆盖率评分接进打包器：对
`JUScoutInfantry` 网格，评分前两名是 `Texture:FXDustBurst01` 和
`Texture:FXFireBurst01`（特效图大面积不透明），真正的 `Texture:JUScoutInfantry`
是 `in 15.4% / out 13.2%`，排在第 11 位。UV 覆盖图与贴图 alpha 的三联对照
（`docs/v30_uv_compare.png`）显示两者只在中间几块吻合，其余 UV 落在透明区——这是
原始资产的特征，换图修不好。因此 V30 只在按名匹配失败时用名字后缀兜底，
不让评分覆盖按名结果。

**实机。** `192.168.11.111:5555`，同机位聚焦 `JapanConstructionYard`：
修复前是灰白/淡蓝大块，修复后出现 `GB_Conyard01` 的黄褐色金属板与警示条。
44 fps / skin 24 us，无 FATAL。对比图 `docs/missing-texture-fix.png`。

## V31 — 装饰物网格来自 WorldBuilder 流（2026-12-02）

列宁格勒图 139 种未解析类型既不在 `static.manifest` 也不在 `global.manifest`。
从地图的 `AssetList` chunk 找到 126 个 `GameObject` 哈希，用
`WBStringHashes_12.big` 反查到 `ST_STATUE04`、`HB_Tree05` 等名字；再按哈希查到
`WBData_12.big` 的 `worldbuilder` 流：15,931 条记录、4,027 个网格，81 个正好
对应那批未解析类型。第一版打包器把每条记录的 `name_end = 0` 漏掉，导致后续
记录全部错位一位、抽出的网格头偏 4 字节，实机 81 条全部 `failed to decode`；
改成与 `catalog_manifest` 一致的有序校验后对齐。

新增 `tools/build_decor_pack.py`：流式读取 1.3 GB 的世界构建二进制，按名配对
同名贴图（12 个）、合并进现有 `RA3MPK05`；`tools/build_map_pack.sh` 第六参数
可自动调用。JNI 给无贴图模型按类型分类的 1×1 底色，避免纯白刺眼；
`ModelPass.setModels()` 也容忍 null 条目，坏包不再让 GL 线程崩溃。

**实机。** 模型包 18→99 类型 / 74,073 面；原本空旷的地形出现树、围墙、
雕像与街道分段。33–41 fps / skin 15 us，无 FATAL；V28 框选 2 个单位、
两次路径追加回归通过。对比图 `docs/decor-scenery.png`。余下 58 个类型是
环境音、waypoint 或确实无资产的类型，继续跳过。

## V32 — 容器子网格、贴图回填与人行道（2026-12-02）

V31 余下的 58 个类型并不都是「无资产」。逐条对 `worldbuilder` 清单后分成三类：

- **容器**：`ST_Building01`、`ST_Hotel_01`、`ST_LENINGRADHERMITAGE0x`、
  `ST_LENINGRADMISSILEBASE_0x`、`ST_LeningradFortressWall_0x`、`OD_APARTMENTS01`、
  `YU_ShuttleBus01`（33 个部件）等 40 种，网格是 `W3DMesh:<名字>.<部件>`
  而不是 `W3DMesh:<名字>`，早先按整名查找自然落空。
- **变体**：`ST_building05_01/_02` 只是 `ST_building05` 换一张皮肤，名字后缀
  指的是贴图不是网格。
- **人行道**：`StPetersburgSidewalk01`、`HavanaSidewalk04` 等 8 种在清单里
  没有任何同名记录，只有 6 个 `*_SIDEWALKSEGMENT*` 网格，按城市前缀取用。

包格式升到 `RA3MPK06`：条目头从「一个 mesh 长度」改成「部件数 + 各部件长度」，
JNI 侧 `parse_entry_mesh()` 把各部件顶点拼进同一缓冲、索引按顶点数偏移，
骨架只作用于蒙皮部件。实测部件坐标已在容器空间（公交车身 x −12..7、车门在
x≈0、侧窗 x=7.7），无需逐部件矩阵。`*FILL*`（施工/破损壳）、`*contact_point*`
（定位辅助）、`*night_glow*`（发光窗叠加）三类部件丢弃，避免同一体积画两遍。

贴图回填从 12/124 提到 122/124，用的是四级匹配：同名 → 同城市同名词
（`ST_STATUE04`→`ST_Statue01`、22 段街道共用 `ST_StreetSegment03`）→
同城市共享道具图集（`ST_Props01`）→ 跨城市同名词（仅植被/岩石）。
只留两个无贴图：`AP_MIRAGETREE01`（资产本就没有）与 `HV_FOUNTAIN01`（无喷泉图）。

另外两处渲染修正：

- `ModelPass` 改为逐模型 alpha 裁剪：透明占比 2%–90% 的图集按 cutout 处理，
  颜色向透明区扩散但保留 alpha，城墙拱洞、栏杆、树叶因此是真镂空而不是黑块；
  角色图集仍走原来的「填满 alpha」路径，否则士兵会变成筛子。
- `tools/build_map_pack.sh` 支持绝对路径的地图 `.big`，不必先拷进 Data 目录。

**实机。** `192.168.11.111:5555`：模型包 99→144 类型 / 177,229 面 / 59 MB，
加载 1.5 s，30–33 fps / skin 15–16 us，无 FATAL；V28 框选 2 个单位、两次
路径追加回归通过。对比图 `docs/decor-textures.png`、街景 `docs/decor-street.png`。
余下 13 个类型确认无网格：导航目标、7 个环境音、`CampaignSequencer`，以及
3 个 `Road:` 贴地标线（属地形贴花，不是网格）。

## V33 — 对象定义：造价与建筑血量（2026-12-02）

V32 之后渲染侧基本收口，本轮转向玩法侧的第一块地基：**单位/建筑的属性从哪来**。

顺手先把 V32 的两个口径修正了：

- `tools/mesh_audit.py` 之前只认 `RA3MPK05` 的单网格，`RA3MPK06` 的包它会直接
  拒绝。现在按 v6 头解出部件表，逐部件蒙皮后合并包围盒，并新增 `huge`
  （最大边 > 200）与 `N parts` 两列，末尾附「最大占地」排行。跑出来的数据顺带
  说明 V32 里「40 种容器」这个说法偏松：`YU_ShuttleBus01` 确实是 33 个部件，
  但 144 条的包里真正多部件的只有 **2 条**（公交与 `HV_FOUNTAIN01`，后者两个
  部件是池体加水面），其余容器型的 `W3DMesh:<名>.<部件>` 都只有一件可用的
  `NEWSKIN*`，`*_FILL01` 被丢弃后自然只剩一片。
- 审计还给出尺度校验：普通步兵高 5.6 个世界单位，`ST_LENINGRADHERMITAGE01`
  是 104.8 × 199.9 × 155.6，换算约 33 × 64 × 50 米——街景里那面顶天立地的灰墙
  就是冬宫主立面，不是贴错图。

**对象定义在哪。** `static.manifest` 不只是艺术资源目录，它是一张统一的资产
清单，`Type:Instance` 共 92 种类型、12,039 条记录，其中 `GameObject` **505 条**
就是单位与建筑的完整定义（`ArmorTemplate` 154、`WeaponTemplate` 334、
`LogicCommand` 303、`ExperienceLevelTemplate` 259 也在同一张表里）。

**载荷格式。** 不是 XML，是编译后的属性表加值堆：

```
u32 key_hash, u32 type_hash, u32 value_offset   // 12 字节一条，N 条
value_offset 之后是值堆
```

三个坑：空槽 `(0,0,0)` 是哈希表墓碑而不是表尾；根表容量固定 **127 槽**——505 条
记录的第 2 条值偏移恒为 `0x5F4` = 127×12，这就是表的长度，载荷里没有计数字段
（不信这个数、一路按 12 字节读下去，70 KB 的步兵载荷会读出 2,385 条假记录）；
字符串值带命名空间前缀（`Name:SovietScoutInfantry`、`Desc:…`），所以实例名可以
直接读出来。`0x5F4` 之后是子表（数组节点表现为同一个 key 重复、各带不同偏移）
再是值堆，子表容量无标记，所以字段查找只能全量扫描取首个命中。

**读出了什么。** 键名哈希不在 `stringhashes.xml` 的 60,792 组对照里（那是资源
实例 id，`0xF97E6EE0` 一类键全部查不到），字段只能靠数值特征反推。用已知对象
交叉验证定下两个：

| 键 | 字段 | 证据 |
| --- | --- | --- |
| `0x5011B1A4` | 造价 | 兵营 500、战车工厂 2000、基地 5000、电厂 800、机场 1000、超武 3000、精炼厂 2000；单位侧防空舰 1800、攻城舰 2000、反建筑车 1400 |
| `0xB520DA85` | 建筑血量 | 兵营/精炼厂/机场/电厂 2000、基地 5000；`_Collapse`/`_Debris` 恒 0；单位恒 0 |

造价这一列和公开资料逐条对得上，是这套格式第一次真正读出游戏数据。

**未解决。** 单位血量不在扁平表里（`0xB520DA85` 对步兵恒 0），合理猜测是
`HealthModuleData` 写成了嵌套子表，要递归解值堆里的子节点。`0xE2FBAA33` 在
全部 505 条里恒为 150，不像血量；`0x39BC62CF` 呈「步兵 150/30/100、舰船 1200、
基地 4000」的分布，更像死亡伤害，未确认。

**工具。** 新增 `tools/object_defs.py`：`--prop <键>` 按字段出表、`--dump <名>`
按值偏移列出单个对象的全部属性（空行分隔模块）、`--csv` 导出。格式与复现命令
见 `docs/OBJECT_DEFS.md`。

**实测。**

```
loaded 505 GameObject definitions
AlliedAirfield                  2000   1000
AlliedConstructionYard          5000   5000
SovietBarracks                  2000    500
SovietPowerPlant                2000    800
```

**下一步**：递归解析值堆里的子表，把单位血量与武器挂点取出来；再把
`ArmorTemplate` 的伤害倍率表解出，就能算「一炮打多少血」，玩法闭环从
选中/移动推进到交战。

## V34 — 第二张图：戛纳（2026-12-02）

V32 的人行道映射、四级贴图回退全部是在列宁格勒一张图上推出来的，本轮拿戛纳
（`camp_a02_cannes_smith`）当反例，结果证明确实过拟合了。

**打包结果对比。**

| | 列宁格勒 s01 | 戛纳 a02 |
| --- | --- | --- |
| 对象类型 | 157 | 220 |
| 打包条目 | 144 | 190 |
| 有贴图 | 122 / 124 | **112 / 163** |
| 无网格 | 13 | 30 |

戛纳的贴图命中率只有 69%。逐条查下来，缺图的全是「本来就没有自有图」的杂物：
`sovietcrate`、`sovietoildrum`、`sandbags`、`cargocontainer`、`towel`、`tennisnet`、
`streetlight`、`portstructure`……它们应该走城市共享道具图集，而 V32 的
`PROP_NOUNS` 白名单只有长椅、牌子、邮筒这些街具，于是全部落空。

**修了三处。**

1. `PROP_NOUNS` 补上这些名词（木箱、油桶、沙袋、集装箱、毛巾、球网、路灯、
   港口结构、管道、栅栏、托盘……）。
2. 图集查找从「只试 `<城市码>_props01`」改成按 `ATLAS_SUFFIXES`
   （`props01…props04`、`sovietprops01`、`deckprops`、`alliedprops01`）逐级尝试，
   城市没有就取 `REGION_ATLAS` 里的同区域城市——戛纳（`ca`）用 `th` 的地中海图集。
3. 最后一层兜底：名词从未见过时，只要不是建筑/墙/地形这类结构（`KEEP_FLAT`），
   就用任意城市的图集。错图集看着仍像街具，纯灰看着像丢资源；结构类仍旧保留
   1×1 类别底色，避免把木箱图贴到立面上。
4. 另外补了一条网格解析：`ObservationPostTechStructure` 这类地图类型丢了城市
   前缀（网格叫 `NUObservationPostTechStructure`），加「唯一后缀匹配」兜底。

**结果。** 戛纳 112 → **159 / 163**（余 4 个是 `CS_BEACHWALL*` 挡土墙，按结构
保留底色）；列宁格勒 122 → **124 / 124**，条目数 144、无网格 13 条不变，
`HV_FOUNTAIN01` 也从 1×1 底色换成真图集。

**实机（`192.168.11.111:5555`）。** 戛纳图：`model pack 176…189` 逐条载入，
`190/190 种 / 184,893 面 / 动画 25 条`，地形 585×635、`objects=7729`、
场景里 3,546 个模型在画，**18–21 fps**（`skin 13–14 us`）。比列宁格勒的 30–33 fps
低，是因为这张图的对象密度高得多（列宁格勒可见模型约一半）。无 FATAL。截图
`docs/cannes-scene.png`。

**已知缺口。** 戛纳有 4 个类型连网格都找不到：`OilDerrick`、`AlliedRadarDish`、
`ObservationPostTechStructure`、`SovietBaseDefenseAdvanced`。前三个在
`static.bin` 与 `worldbuilder` 里都没有 `W3DMesh` 记录（多半在 `WBStatic_12.big`，
这条流还没开）；最后一个只是缺别名——资产叫 `SBBASEDEFENSE.BASEDEFENSE`，
而探针试的是 `sbbasedefenseadvanced`，规则上应补「去掉 Advanced/Tech 后缀再试」。

**下一步**：开 `WBStatic_12.big` 补这几个建筑网格；然后回到 V33 的子表解析，
把单位血量解出来。

**补记（同日）**：剩下 30 个「无网格」里其实有两个是能解的，问题出在匹配方式上。

- `ObservationPostTechStructure` 的网格叫 `NUOBSERVATIONPOSTTECHSTRUCTURE.NEWSKIN`，
  `OilDerrick` 的叫 `NBOILDERRICK.NEWSKIN`——地图类型省掉了两字母城市前缀。
  原先按「记录名以类型名结尾」匹配，可记录名以 `.NEWSKIN` 结尾，永远不中。改成
  按 **stem**（点号前的部分）比较末尾，并要求唯一命中。
- `SA_Billboard01` 不是单个网格，是三件拼的：`SA_BILLBOARDBOT` + `SA_BILLBOARDMID`
  + `SA_BILLBOARDUPP`，没有共同的前缀点号。加一条「前缀 + 纯字母短描述词」的成组
  匹配；描述词必须全字母且 ≤6 字符，这样 `ST_WALL01..08` 这种带编号的兄弟件
  不会被误当成一个物体的部件而叠在一起。

戛纳从 190 条 / 161 有图 / 30 无网格，变成 **195 条 / 164 有图 / 25 无网格**，
新进来的是石油钻井（`NBOILDERRICK`，14705 面那个是观测所）与三块广告牌。
实机 `model pass loaded 195 meshes, 25 animated`，18–21 fps，无 FATAL。

剩下 25 条确认无网格：11 个环境音/waypoint/`CampaignSequencer`、`OreNode`、
5 条贴地标线（`*RoadMarkings`、`HavanaWhiteLine`、`YucatanFootpath`）、`Scorch`、
`HealCrate`/`VeterancyCrate`（只有碰撞盒与层级，没有可见网格），以及
`SovietBaseDefenseAdvanced`（缺「去掉 Advanced 再试」的别名，资产叫
`SBBASEDEFENSE.BASEDEFENSE`）与 `AlliedRadarDish`。

另外给 `native_probe` 的资产换算加了一条通用规则：类型名以 `advanced`/`tech1`/
`tech2`/`tech3` 结尾时，额外试一次去掉后缀的 stem（原候选仍排在最前，真存在的
Tech1 资产照旧优先）。重编主机探针后戛纳的条目数保持 27 + 168 = 195，没有回归。

`SovietBaseDefenseAdvanced` 仍然解不出来，但这次是**资产真的缺网格**：整份
`static` 里只有 `Texture:SBBaseDefenseAdvanced`、`W3DCollisionBox:SBBASEDEFENSEADVANCED_COL`
与层级，没有任何 `W3DMesh`（对比苏军另一个防御塔 `SBBASEDEFENSEGROUND_SKN` 是
560 KB 的完整网格）。所以这条不是匹配问题，是缺件。

## V35 — 单位血量：三个字段落地并进客户端（2026-12-02）

V33 结束时留了个错判：把 `0xB520DA85` 当成 MaxHealth，于是「单位血量恒 0」
被解释成「在嵌套子表里」。本轮把子表放一边，改用**外部真值当锚点**反查，两次
就够了。

**怎么破的。** 先取公开的遭遇战数值：征召兵 HP 100 造价 100、维和步兵 HP 150
造价 200、狗 30、驱逐舰 1200、建造场 4000、机场 2000。然后要求「同一条记录
在多个对象上分别等于这些值」，一次性把键筛出来：

| 键 | 类型 | 字段 | 证据 |
| --- | --- | --- | --- |
| `0x39BC62CF` | float | MaxHealth | 征召 100 / 维和 150 / 旭日武士 160 / 狗 30 / 熊 150 / 守护者 480 / 驱逐舰 1200 / 建造场 4000 |
| `0x5011B1A4` | int | BuildCost | 征召 100 / 维和 200 / 兵营 500 / 电厂 800 / 机场 1000 / 重工 2000 / 建造场 5000 |
| `0xCA4CE4C8` | float | BuildTime(s) | 征召 4 / 维和 5 / 兵营 10 / 机场 15 / 重工 20 / 建造场 25 |

24 个盟军对象的全表比对全部命中（有 4 条一开始记成不匹配，是我把对象名对错
了人：读到的 1000 其实是世纪轰炸机、400 是水翼船、1500 是突击驱逐舰）。

**`0xB520DA85` 不是血量。** 建筑上它确实给出 2000/5000 这种看着很对的值，但
同一栋建造场它的 5000 与真值 4000 不符，而浮点键 `0x39BC62CF` 的 4000、
机场 2000、兵营 1000/1250 全部吻合。所以 `b520` 是建筑专有的另一个量（大概率
是护甲归一化后的结构耐久），V33 的那条结论作废。

**根表是定长结构，不是字典。** 字段在 505 条载荷里恒在同一个槽位：BuildTime
`0xFC`（第 21 槽）、BuildCost `0x63C`。同一方案在 151 组「类型名 → 类型哈希」
上把 CRC32 全变体、FNV、djb2、sdbm、Jenkins、MurmurHash3 全套跑了一遍，零命中，
键名哈希仍未破；但定长槽位让「取值唯一」这件事不再依赖猜键名。

**进客户端。** 新增 `GameData`（读 `gamedata.txt`，制表符分隔、类型名小写），
`TerrainViewerActivity` 启动时载入，`TerrainRenderer` 用它做两件事：

- 选中/框选信息栏补上 `· HP 100 · $300 · 5s`，框选时附「总 HP」。
- 选中单位头顶画血条：两块公告板四边形（暗底 + 绿条），逐帧按
  `instanceData` 与 `modelPass.radiusOf() * modelScale` 重建，所以巡逻中的单位
  血条跟着走；水平轴取相机右向量，转视角不会歪。

**实测（`192.168.11.111:5555`，列宁格勒）。** `gamedata: 505 objects`；
`focus JapanScoutInfantry --ef dist 0.13 --ez freeze true` 后点选：
`选中 #1155 JapanScoutInfantry · HP 100 · $300 · 5s`，头顶出现带黑框的绿条；
长按拖动框选两个：`框选 2 个：JapanScoutInfantry×2（总 HP 200）`，两条血条同时
出现。30 fps、`skin 15 us`、无 FATAL。截图 `docs/unit-hp-bar.png`。

**已知缺口。** 苏军建筑的 BuildTime 一律读出 0（苏军单位正常：征召 4、天启 20、
基洛夫 25）。同槽位唯一命中，不是错位，更像苏军「起重机 + 队列」的工期记在
别的模块里，还没找到；客户端对 0 只隐藏不估算。武器/护甲（`WeaponTemplate`
334 条、`ArmorTemplate` 154 条）仍未解，交战数值闭环差这一层。

## V36 — 护甲倍率表与可建造清单（2026-12-02）

V35 把血量/造价/工期接进客户端后，继续解玩法数值的第二层。

**护甲表。** `ArmorTemplate` 154 条的载荷就是一张 8 字节一行的定长表
（`u32 伤害类型 + float 倍率`）。用维和步兵公开的两张受伤表（常态与开盾）当
双重锚点，把 12 个伤害类型编号钉了下来：`0x15` 枪弹、`0x1D` 机炮、`0x1E` 光棱、
`0x18` 狙击、`0x1C` 肉搏、`0x16` 火箭、`0x14` 穿甲、`0x21` 破片、`0x1F` 高爆、
`0x23` 电击、`0x25` 毒素、`0x0D` 鱼雷。能定死的依据都很有特征：开盾后高爆
`0x1F=50.0`（5000%）、电击 `0x23=10.0`（1000%）、肉搏 `0x1C=0.0`，坦克护甲里
狙击 `0x18=0.00`。`0x17`/`0x20`/`0x22` 只有 1.0，暂时留白。

`python tools/object_defs.py --armor AlliedAntiInfantryInfantry` 直接打出这两张表，
和公开数值逐项对得上。

**可建造清单。** `LogicCommand` 303 条里有一类 `Command_Construct<类型>`，
它就是「游戏允许造什么」的权威名单：**125 个类型**。新增
`python tools/object_defs.py --builds`，把每个可建造类型连同 hp / cost / time
一起列出来。`--stats` 导出的 `gamedata.txt` 加了第 5 列可建造标记，
`GameData.constructible()` 读它，后面做建造栏时不用再猜。

**没链上的。** 对象与护甲/武器之间是哈希引用：`GameObject` 载荷里搜不到任何
`Armor`/`Weapon` 字符串，把清单记录的四个 32 位字段（类型哈希、实例 id、bundle、
data）逐条回搜也零命中。所以「这个单位用哪张护甲表」现在只能按命名约定
（`<类型>Armor`）推断。要真正读出来，还是得先破键名/引用哈希——V35 试过的
CRC32 全变体、FNV、djb2、sdbm、Jenkins、Murmur3 仍然零命中，这条暂时不划算。

**下一步**：`WeaponTemplate` 334 条的伤害/射程/装填，有了它加上护甲表就能算
「一炮打多少血」；或者先用已有数据把建造栏做出来（成本、工期、可建造标记都齐了）。

## V37：建造栏（数据 → 生产 → 落位）

V36 结尾说「下一步要么解武器，要么先把建造栏做出来」。这一版先做建造栏，因为它
能立刻把 V35/V36 的三个字段变成能点的东西；武器表顺便量了一下，但只走到「知道
它的表结构和两组量纲」为止。

**`WeaponTemplate` 的表不是定长。** 334 条载荷的前段同样是 12 字节记录
（键哈希 / 类型哈希 / 值偏移），但槽数逐条不同：量到 105、185、189、216、236……
说明它不是 `GameObject` 那种按 schema 铺开的定长根表。判据可以自洽地解出来——
表里的任何值都必须落在表尾之后，于是取满足

```
∀ i < T:  off(i) == 0  或  off(i) ≥ 12·T
```

的最大 `T`。105 槽的载荷首值恰好在 `12×105 = 1260`；216 槽的首值在 2596，表尾
2592 后面还有 4 字节填充。按这个规则读根字段，322 条武器里 `0xA8A3BBFE` 落在
0…1e6、`0xE16286CB` 落在 100…1e7，AK47 是 150 / 1e6、燃烧瓶是 200 / 150 —— 前者
是射程（命中即扫描的武器给 1e6），后者是弹速（投掷物 150/秒）。**伤害不在根表**：
它在嵌套子表里（霰弹枪那条载荷的 25 / 40 出现在第二张表），要等子表边界规则解出来
才能外推，所以这一版不把武器的数字写进 `gamedata.txt`。

**武器名的连接键。** 对象→武器的引用是 32 位哈希，载荷里没有名字，按清单哈希
回搜也零命中。但每张武器都按 `<单位名><用途>` 命名，前缀匹配就是可靠的连接键：
125 个可建造类型里 59 个命中（建筑本来没有武器），
`SovietAntiInfantryInfantry` → `…AK47`、`…MolotovCocktail`。选中单位时信息栏
已经能显示主武器的短名（`AK47`），这也是下一步接伤害数值的入口。

**`LogicCommandSet` 是空壳。** 149 条命令集的载荷只有「计数 + 12」的头和
`1..N` 的序号数组（盟军兵营是 `0 6 12 1 2 3 4 5 6`）。真正的按钮排布不在这条流里，
所以侧栏顺序是按类别/科技级/价格排出来的，不是读出来的——这一点写在
`docs/BUILD_BAR.md` 的缺口里，不当成已解。

**客户端。** `--stats` 多导四列（阵营、类别、科技级、武器名）+ 一列显示名
（`AlliedPowerPlant` → `Power Plant`，保留原始大小写，因为第 1 列必须小写）。
新增 `BuildBar`：三个阵营页签、资金、可横滚的按钮条、单格生产队列与进度条；
`TerrainRenderer.requestSpawn()` 用队列把 UI 线程和 GL 线程隔开，实例与
每单位的玩法数组按需增长一格，落点的 Y 用地形高度场采样。

**实机。** 教程图 `dist 0.45`：

```
gamedata: 505 objects
spawn alliedbarracks model=34 at 0.060,0.074,0.000 (instances 6)
spawn alliedpowerplant model=28 at -0.066,0.074,0.061 (instances 7)
```

两座建筑完整坐在铺装地面上（`docs/build-bar.png`、`docs/build-bar-spawn.png`），
交付后自动选中、可直接框选下令。修掉的三个坑：

1. **`heights` 建完网格就被置空**，落位采样拿不到地面高度，单位全埋在地下
   （日志里 `heights=null`、`y=0.004`，血条浮在地面之上而模型不见）。改成保留高度场
   （最大地图 743 KB），这是唯一能给出「任意点的地面高度」的东西。
2. **默认取景每次重建网格都会跑一遍**，把 `--ef dist` 和镜头位置重置回 `1.9`。
   加一次性 `framed` 标记，重建不再抢镜头。
3. **建筑血条按模型半径缩放**，兵营的血条横跨半屏、飘在屋顶上方。给宽高加上限
   （0.022 / 0.009 场景单位），血条高度偏移也封顶。

**下一步**：解 `WeaponTemplate` 的子表边界拿伤害/装填，接上 V36 的护甲倍率就能算
「一炮打多少血」；或者接 `gamestrings.csf` 把侧栏按钮换成中文名。

## V38：武器伤害、弹头与自动交战

上一轮留下的题目是「解 `WeaponTemplate` 的子表边界拿伤害/装填」。伤害拿到了，
装填没有。

**三层结构。** 载荷是「105 槽定长根表 → 子对象区 → 标量值堆」。根表容量不是猜
的：根槽 0 的值偏移恒等于值堆起点（AK47 `1924`、BlankWeapon `1300`、Shotgun
`2272`），且所有子对象记录的值偏移都 ≥ `12×105`，两个条件互相咬住。子对象之间
用**全零记录**分隔，最后一个直接停在池前。

早前「`∀i<T: off(i) ≥ 12T` 的最大 T」量出 105/185/189/216/236 五种容量，那是把
子对象当成根表槽位在数——真正的根表恒 105 槽。

```
WeaponTemplate Alli...Tech1Cannon  payload 2272+ 字节
  根表 0x00A8A3BBFE AttackRange = 150
  子对象 1: 0x1182EA06 Radius=-1  0x46486FF1 DamageType=0x16 …  ← 弹头（无 Damage）
```

**伤害在弹头里，且可能不在武器本身。** 枪械的弹头就在武器子对象里（inline），
坦克炮的伤害在独立的 `<武器 stem>Warhead` 资产里；两边 stem 会差一两个词
（`…MissileGroundLauncher` 对 `…MissileLauncherGroundWarhead`），连接键取**最长
公共前缀**（≥12 字符且 ≥ 名字 60%），换后缀会漏掉一半。弹头四个字段：
`Damage 0x7C33E4E9`（float）、`Radius 0x1182EA06`（float，-1 = 无溅射）、
`DamageType 0x46486FF1`（u32）、`DeathType 0xC608ED36`（u32）。

**伤害类型与护甲表共用一套 id**，所以 V36 的倍率表直接可用，并且能反过来给这批
id 命名：`0x15` 枪弹（载具 ×0.50）、`0x16` 坦克炮（载具 ×1.00、步兵 ×1.50）、
`0x1D` 速射炮（载具 ×0.25）——三张护甲表里 `21:0.5 / 22:1 / 29:0.25` 这一组
数正好对上三种武器的用途。

**闭环。** 守卫者 60 炮 vs 海啸 20 炮，载具护甲 `cannon` 1.00：380 ÷ 60 = 6.33
炮，装填 1 秒 → 6.3 秒；设备实测 `destroyed JapanAntiVehicleVehicleTech1` 落在
**6.2 秒**。三条独立解出来的表（GameObject 血量、弹头伤害、护甲倍率）能对上，
说明三个字段都没认错。

**客户端。** `WeaponData.java` 读 `weapondata.txt` / `armordata.txt`；主武器选择
按「伤害 → 溅射 → **名字短** → 射程」，名字短优先是必须的，否则守卫者会选到
共享同一发炮弹的 `…Tech1TargetPainter`（射程 300）。`stepCombat()` 5 Hz 选最近
敌方、冷却到点开火、按倍率扣血、有 `Radius` 就溅射；血条按比例绿→黄→红，开火画
0.35 秒曳光带。

修的两个渲染问题：①`glDrawArrays` 按 `tracerCount * 6` 下发，但长度算不出来的
弹道（两端重合）会被 `continue` 跳过、不写顶点，于是末尾几个顶点是缓冲区残留，
改成按下发前实际写入的四边形数计；②长距离射击在起伏地形上大半截埋在土里被深度
测试裁掉，曳光带改成关深度测试绘制（一次性特效，压在最上层才是对的）。

**实机。**

```
weapondata: 123 armed types from 299 rows      armordata: 87 armour tables
combat: 5 of 5 instances armed
shot AlliedAntiVehicleVehicleTech1 -> JapanAntiVehicleVehicleTech1 dmg 60 at 0.0861
shot JapanAntiVehicleVehicleTech1 -> AlliedAntiVehicleVehicleTech1 dmg 20 at 0.0861
tracers 12 quads=12 hw=0.00441 life=3.00s
```

截图 `docs/unit-combat.png`（列宁格勒图，满血绿条 + 残血红条 + 曳光带）。

**还没解**：装填时间（`ClipReloadTime`/`ClipSize`）没有量纲对得上的根字段，
客户端用 `CADENCE = 1.0f` 占位，所以 DPS 只能比单发伤害；伤害衰减曲线未定位；
`0x1E` 未命名；对象↔武器/护甲仍是命名连接。

**下一步**：找装填时间让 DPS 成立，或者接 `gamestrings.csf` 把侧栏与单位名换成
中文。

## V39：字符串表与中文化

侧栏从「Barracks / $500 · 10s」变成「新兵训练营 / $500 · 10s」。

**容器。** `ChineseT.big` 的 `data\gamestrings.csf` 是 `" FSC"` 头 + 10,484 条
`" LBL"`/`" RTS"` 块，未压缩（英文版 `English.big` 里同名记录是 EA RefPack，
要先解压）。

两个反直觉点：①`RTS` 后面的长度**数的是 16 位字**，按字节读会让后面每条标签
错位（第一次跑就 `bad label magic at 88`）；②每个 16 位字**按位取反**存：
`[` 写成 `0xFFA4`、`请` 写成 `0x7408`，直接 UTF-16LE 读出来是半角日文乱码。
取反一句话搞定：

```
a4ff afff 8dff 90ff …  →  [ProductName] 安装
2765 5881 f700 d9ff …  →  高级（&D）
```

**对象名不用哈希。** 标签就是 `NAME:` + 类型名全大写（`AlliedBarracks` →
`NAME:ALLIEDBARRACKS`），505 个对象命中 129，正好是全部可建造项；剩下的是废墟、
升级件、脚本道具——屏幕上本来就不显示名字。

**接进客户端。** `--stats` 多导第 11 列 `zh`（`--csf` 指定表）；`GameData.Row.zh`
+ `GameData.display(type)`，没翻译就退回驼峰名，所以调用方语义不变。`BuildBar`
的按钮/生产状态/资金提示、`TerrainRenderer` 的选中行与框选摘要都改走
`display()`。

**实机。**

```
gamedata: 505 objects …（129 行带中文名）
spawn alliedbarracks model=34 at 0.059,-0.044,0.000 (unarmed)
已交付 新兵训练营，右键拖动框选后点地面即可下令
```

按钮「新兵训练营 / 指挥中心 / 多功能步兵炮塔 / 发电厂」，资金 10000→9500，
截图 `docs/build-bar-chinese.png`。

**下一步**：`DESC:` 接单位说明、`TOOLTIP:` 做长按提示；或者回头找装填时间
（现在是 `CADENCE = 1.0f` 占位，DPS 只能比单发伤害）。

## V40：攻击命令

点选敌方不再只是换选中——已有单位被选中时，点敌方就是把整个编队派去打它。

`orderAttack()` 把目标记进每单位的 `unitTarget[]`；`stepCombat()` 里有命令在身
就跳过自动索敌，向目标收拢到射程内开火，目标死了命令作废回到自动；点地面移动
则清掉攻击命令。双击重置不变。

顺手修了一个 selection 缺陷：拾取原来要求 `unitMove`，建筑和没有行走动画的模型
（这套包里的海啸坦克就没有）点不中，自然也没法指定为目标。拾取与框选改判
「参战与否」（有阵营且未阵亡），移动仍然按 move clip 把关。

实机：选中守护者 → 点海啸，日志 `order: 1 units attack
JapanAntiVehicleVehicleTech1`，状态栏「攻击 海啸坦克 ×1」，下一发
`shot Allied... -> JapanAntiVehicleVehicleTech1 dmg 60` 正好落在被指定的实例上。

测试时踩的两个坑记录在案：地图预置单位开场就混战，gallery 单位 8 秒内就会被
打沉，命令要抢在 5 秒内下完；两次 `input tap` 间隔小于 320ms 会触发双击重置，
把第二次点击吞掉。

## V40.5：单位说明

`DESC:<类型名大写>` 与 `NAME:` 同一命名规则（703 条），`--stats` 多导第 12 列，
`GameData.description()` 接进选中信息第二行。守护者坦克选中后显示
「坚固的战斗坦克，能够有效击退敌方装甲并精准重创敌方弱点。」
（截图 `docs/selection-desc.png`）。

中途发现选中信息有两份拼串代码（`commandAt` 与 `getUnitSelectionInfo`），只改
一份时另一份照旧——这次顺手统一都走 desc。

## V41：横屏与 RA3 侧栏

竖屏改横屏（`sensorLandscape`），深色 Material 主题，sticky-immersive 全屏——
状态栏/导航栏常驻隐藏，GL surface 尺寸不变所以点击坐标永不漂移。

解码文字墙（地形摘要/atlas/模型数）挪到 `--ez debug true` 后面；游戏外观下顶部
只剩一条窄的半透明条，有选中/命令反馈才出现文字，金灰配色贴原作。

`BuildBar` 换成 RA3 侧栏风：深钢渐变底 + 金色发丝描边，阵营页签是强调色牌
（盟军蓝/苏联红/旭日暗红，选中金边），命令按钮是金边方牌、买不起时变暗，
进度条与资金金色。

实机：横屏下从新侧栏点「新兵训练营」扣 $500、金色计时走完、兵营上屏自动选中
（截图 `docs/landscape-ra3-ui.png`）。

## V42：官方侧栏图标（PackedImages 图集提取）

**目标**：侧栏按钮从纯文字牌升级为 RA3 官方按钮图标。

**资产链路**

- `StaticStream.big` 的 static.manifest 里有 763 条 `PackedTextureImage`（type
  0x56626220）36 字节描述符，布局 `[0]=0 [1]=1 [2]=w [3]=h [4]=x [5]=y
  [6]=256 [7]=256 [8]=0`——只有图内坐标，不含图集号。
- 图集本体是 `Texture:PackedImages_001..086`，86 张 256×256 RGB32；由
  `native_probe icons` 解码存 PPM（`tools/icons_work/atl/`）。
- 106px 按钮按 2×2 装箱（TL(1,1)/TR(109,1)/BL(1,109)/BR(109,109)），82px
  按 3×3（x,y∈{1,85,169}）。

**装箱模型（实证）**

- 记录按大小写不敏感字母序排列；TL 记录开新图集，同图集内记录按格子序
  填充；打破循环的杂散记录（stray）不占槽。
- 锚点 `Button_AlliedAirfield_on` 开图集 006（像素验证）。
- **V42 修正**：82px 记录里藏了 6 个完整 3×3 玩家技能图集
  （PlayerPower_*，BalloonAttack/CryoSatellite/DesolatorBomb/Paradrop/
  FinalSquadron/Telekenetic 等），旧模型把它们全当 stray，图集号漏计 6，
  导致苏军区锚点前移、图标错位成技能图。`build_icons.py` 加入 GRID_82
  支持后：日本区编号不变（26-34 像素验证仍成立），苏军区整体 +6，
  与渲染联络表吻合（atlas 49 TL=PresidentHeli 直升机、53 TL=SovietBarracks
  红星绿楼）。
- 哈希未破解：PackedTextureImage 的 id_hash 不匹配任何已知哈希函数
  （CRC32 变体/FNV/djb2/sdbm/Jenkins/lookup3 全零命中），id↔名字绑定只能
  走上述实证装箱模型。

**产物**

- `tools/build_icons.py`：dump→分组→按 gamedata.txt 119 个 constructible=1
  类型映射（ALIAS 表处理缩写/egg/海军变体）→ 裁剪 106px RGBA 打包 8 列
  瓦片图。111/119 映射成功；8 个缺失（alliedantiairvehicletech1、
  alliedattackdrone、japanantiairship、japanantiairvehicletech1、
  japanantiinfantryvehicle、sovietantivehiclevehicletech2、
  sovietpowerplant、sovietsurveyor_naval）多为无按钮资产的变体。
- `android/app/src/main/assets/button_icons.png`（1.9MB）+
  `button_icons.json`（type→[col,row]）。

**应用侧**

- `BuildBar`：静态加载图标 sheet + JSON 索引（失败降级为纯文字按钮），
  `makeButton` 改垂直布局：40dp 官方图标 + 三行文字，侧栏加高 64→88dp。

**实机（192.168.11.111:5555）**

- 盟军页签：新兵训练营/指挥中心/多功能步兵炮塔/发电厂/空军基地/海港，
  蓝框官方图标清晰（`docs/v42_sidebar_icons.png`）。
- 苏联页签：军营/战斗碉堡/高射炮/哨兵枪/机场全部红框苏军图标，无技能图
  漂移（`docs/v42_sidebar_soviet.png`）；「反应堆」暂无图标（缺失类型）。
- 旭日页签：旭日道场/道场核心/防卫者VX/帝国码头/码头核心，橙框正确
  （`docs/v42_sidebar_japan.png`）。

**坑**

- `adb exec-out screencap -p` 输出混入「Multiple displays」警告破坏 PNG；
  走 `shell screencap /sdcard/x.png` + pull，且 Git Bash 要
  `MSYS_NO_PATHCONV=1` 防止 /sdcard 被转换成 Windows 路径。
- `input tap` 用设备物理坐标（1920×1080），别拿截图缩放坐标直接点。

## V42b：帝国译名 + 缺失图标补齐

- 页签「旭日」改官方译名「帝国」（RA3 中文版第三阵营叫旭日帝国）。
- 剩余 7 个缺失类型全部补上（118/119）：
  - `Button_SovietPowerPlant_small` 其实存在但被存储乱序（按字母序应排在
    `SovietPowerPlantAdv` 之后，实际流里在其之前），位置是
    PowerPlantAdv 图集的 TR——像素验证图集 57 TR 正是反应堆（橙色熔核）。
    `walk_groups` 的 stray 重挂策略定为「只挂紧邻下一图集」，避免远处
    空槽被误占（宽泛回退曾把反应堆错挂到图集 60 TR）。
  - 无专用按钮资产的类型按最近可见变体替代：sovietantivehiclevehicletech2
    →Tech3 图、alliedantiairvehicletech1→多功能步兵车图、
    japanantiairship→JapanAntiAirVehicleTech1_heli、
    japanantiairvehicletech1→_walker、japanantiinfantryvehicle→
    JapanAntiInfantryVehicle_mecha、sovietsurveyor_naval→陆基图。
  - 仅剩 alliedattackdrone 真无按钮资产（机器人组装升级的无人机，无独立
    建造按钮），留空。
- 实机：反应堆按钮显示反应堆图标（docs/v42_soviet_reactor.png）、
  「帝国」页签生效（docs/v42_japan_aa.png）。

## V42c：最后一格补齐（119/119）

- alliedattackdrone 也补上了：全库无独立按钮资产，改用玩家技能图
  `Button_PlayerPower_PointDefenseDrones`（图集 47 @(85,85)，82px——点防御
  无人机正是盟军无人机的主题图）。裁剪管线按记录的 w/h 走，82px 瓦片
  混排 106px 网格无碍。
- 实机验证：盟军页签滚到载具区，「Attack Drone」按钮已显示图标
  （docs/v42_allied_drone.png），全部 119 个可建造类型图标无一缺席。
- 坑补记：`input swipe` 滚动侧栏必须落在按钮条内（1920×1080 下 y≈850），
  y=725 是页签行；起止点都要在条内且位移足够慢，否则事件被 GL surface
  抢走转相机。

## V42d：Attack Drone 图标换正确的

- 用户指出 Attack Drone 图标不对：原用 `Button_PlayerPower_PointDefenseDrones`
  （单点防御纳米机器人指挥技能图，红色技能风，与盟军蓝框按钮不搭）。
- 全资产库无 AlliedAttackDrone 任何按钮/头像（$10/0s 的伪单位——航母放出
  的舰载无人机，正版建造栏不出现）；CSF 证实爆裂机器人=JapanScoutInfantry
  （帝国侦察机），与盟军无关。
- 改用 `UnitTypeIcon_BurstDrone`（图集 078 @(1,200) 25×32，白色无人机
  俯视剪影，像素扫描定位）。打包时小瓦片按最近邻整数倍放大（f=min((106-8)//w,
  (106-8)//h)，25×32→75×96）保持像素清晰；82px 技能瓦片与 25px 单位图标
  一律在 106px 格内居中——顺带修了 app 侧固定裁 106 格会切到非 106 瓦片
  邻格边缘的 bug。
- 实机验证：Attack Drone 按钮显示清晰白色无人机剪影
  （docs/v42_attack_drone.png）。

## V43：长按提示

- 原计划接 CSF `TOOLTIP:`（379 条），实际排查全是联机大厅/菜单 UI 提示，
  单位说明没有 TOOLTIP 键；`DIALOGEVENT:MAIN_<单位>` 是教学关语音长文案，
  只覆盖 21 个单位。
- 改用现成的 `DESC:<类型>`（108/119 覆盖，gamedata.txt 第 12 列，
  `GameData.Row.desc` V40.5 已加载）——`BuildBar` 按钮加
  `OnLongClickListener`，长按弹 Toast（标题=显示名，正文=desc，
  屏中偏下位置，LENGTH_LONG）。
- 实机验证：长按谭雅按钮弹出「谭雅 / 一名使用双自动手枪和炸药，可歼灭
  小规模…」（docs/v43_tooltip.png）。

## V44：装填时间终案（按伤害类型分档）

- 三度排查确认**射速不在二进制载荷里**：①武器根表 14 个有值槽只有
  射程/最小射程/弹速/自获取距离（99999/5000）；②子对象 nugget 区全部
  浮点键的值域与射速不匹配（0x7C33E4E9=伤害、0x0761760E=半径、
  0x4F31C6C5 值域 0.1~40 横跨两个量级、0x3C0A9602/0x4CAA7F43=±15% 散布
  修正）；③弹头资产同样无时间量纲；④子对象无 10~600 的 int（30fps 帧编码
  假设排除）；⑤GameObject↔WeaponTemplate 是不可解哈希引用，无法从对象侧
  定位节奏字段。
- 结论：`WeaponTemplate` 二进制不带射速（可能是运行时由动画/FX 模块驱动）。
- 实现：`WeaponData.CADENCE=1.0` 占位改为 `cadence(Weapon)` 按伤害类型
  分档（依据公开遭遇战数据近似，注释声明为临时值）——枪弹 0.6s、速射炮
  0.8s、肉搏 0.8s、毒素 1.2s、破片 1.5s、坦克炮/光棱/未知棱镜类 2.0s、
  高爆/狙击 2.2s、火箭/电击/音波 2.5s、鱼雷 3.0s、默认 1.5s。步枪连发与
  坦克炮节奏感自此分开。
- `TerrainRenderer` 两处冷却赋值改走 `cadence(w)`。战斗图冒烟测试无崩溃。

## V45：资金系统（采矿经济闭环）

- `Economy` 单例共享资金池：UI（BuildBar）花钱、渲染器（矿车 AI）赚钱，
  synchronized 读写；BuildBar 的私有余额字段删除，余额条 500ms 轮询刷新。
- 矿车 AI（五状态循环）：`HARV_IDLE→TO_ORE→MINING→TO_REF→(入账)→IDLE`。
  找有储量的最近矿点→单段直线航路→$50/s 采矿至 $500 满载→去最近精炼厂→
  入账 `Economy`。矿点储量 $10000（gamedata 值）会耗尽，干枯后跳过。
- 地标收集：`buildObjects` 直接从地图 ObjectsList 按 `orenode`/`refinery`
  （排除 collapse/platform/hint/egg）收集世界坐标，网格缺失不影响 AI；
  玩家新建的精炼厂在 `spawnUnit` 里追加为卸货点。
- **资产补齐**：教程模型包没有矿车/矿点网格。`native_probe modelpack`
  三处升级：①extra-stem 支持 `TypeOverride:stem` 语法（包条目名对齐
  GameObject 类型名，app 侧 equalsIgnoreCase 才能命中）；②动画候选表加
  `_wmov`/`_wlk`（日本矿车 `JUHARVESTER_WMOV`，前轮履带车没有 `_mova`）；
  ③贴图别名 `nborenode1→nborenode`（矿点网格带编号、贴图不带）。
  `tools/build_map_pack.sh` 增加 extra-stem 透传（第 7+ 参数）。
  重打 tutorial.pak：40 条目（+SovietMiner/AlliedMiner/JapanMiner/OreNode），
  矿车带 IDLA+MOVA 双剪辑可走可停。
- **关键 bug**：矿车分支在 updateUnits 里 `continue` 绕过了共享寻路行走代码，
  路径永远不推进——矿车站原地卡死在 TO_ORE。补 `walkStep()`（复刻行走腿：
  snap 到路径点、推进 head、按 atan2(dx,-dz) 转向），TO_ORE/TO_REF 状态改走它。
- 实机（tutorial_aicommander 图，1 矿点 1 精炼厂）：`--es fight sovietminer,
  alliedminer` 双车采矿，logcat 计 8 次 `banked $500`，UI 余额 $10000→$14000
  实时增长（docs/v45_economy.png）；MOVA/IDLA 剪辑随往返正确切换。

## V46：触屏操控重构（手机 RTS 手势）

- 用户指出操控不适合手机（提示文案里还有「右键」残留）。排查确认右键只存在于
  `BuildBar` 交付文案，交互本身无右键，但手势布局是 PC 环绕相机的思路：
  **单指拖动=旋转视角**，最频繁的「拖地图」反而要双指，别扭。
- 手势重排（对齐主流手机 RTS）：单指拖动→**平移**；双指拖动→平移；
  **双指旋转→旋转视角**（`TerrainRenderer.rotate(dyaw)`，原始弧度增量，
  atan2 两指连线角度差、±π 归一化）；捏合缩放、单击选中/下令、长按拖动
  框选、双击复位全部不变。ACTION_POINTER_UP 重锚定剩余手指的中点与角度，
  防抬指跳变；捏合进行中（ScaleGestureDetector.isInProgress）跳过平移/旋转，
  避免两种手势打架。
- **平移边界钳制**：验证时发现一记猛滑能把整个地图甩出屏幕、只剩空洞
  （只能双击复位救回）。`pan()` 加 targetX/Z ∈ ±0.98 钳制（场景即 -1..1），
  相机钉在地图边缘。
- 文案清理：BuildBar「右键拖动框选后点地面即可下令」→「长按拖动框选部队，
  点地面移动 / 点敌人攻击」。
- 实机验证（camp_s01 图）：小幅拖动前后截图对比为纯位移、建筑朝向不变
  （docs/v46_c/d.png）；单击选中 #47 JapanAntiVehicleInfantry、点地面
  `order: group 1` 出路径、长按小幅拖动 `box select begin` 均正常；钳制后
  同样猛滑地图不再出界（docs/v46_pan_clamp.png）。双指旋转需两指输入，
  adb 无法模拟，留待真机手测。

## V47：矿点采干下沉

- V45 遗留的表现缺口：矿点储量（`oreReserve`，$10000）采干后 AI 会跳过，
  但矿晶网格还杵在原地——矿车来回空跑（logcat 里成排的 `banked $0`），
  玩家看不出矿没了。
- 实现：`buildObjects` 处理 orenode 记录时记下 `pendingOreNode`，其静态实例
  入队时把「节点→实例」映射存进 `oreNodeInstance`；`HARV_MINING` 里储量
  减到 ≤0 时调 `sinkOreNode(node)`，`oreSunk` 保证只沉一次，实例 Y -= 0.5
  沉到地形之下（静态实例的 Y 只有 buildObjects 和这里写，一次下沉即生效）。
  网格缺失的矿点（占位盒路径）不影响——映射保持 -1 直接跳过。
- 实机验证（tutorial_aicommander_smith 图，双矿车 $100/s）：$10000 储量
  ~110 秒采干，logcat `ore node 0 depleted, mesh sunk` 准点出现，余额
  $10000→$20000 封顶后矿车不再空跑（下沉后的循环里矿点被 nearestOre
  排除）。截图 docs/v47_ore_before/after.png（验证期间模拟器被实体触控，
  相机非默认视角，A/B 以日志为准）。
- 调试插曲：adb `install -r` 在 `MSYS_NO_PATHCONV=1` 下用 `/d/...` 本地路径
  会静默 stat 失败（管道 tail 吃掉了报错还返回 0），设备上一直跑着旧 APK——
  本地路径必须写 Windows 格式 `D:\...`。以后装机统一 `D:\` 路径。

## V48：小地图 + 视野/手势修正

- 用户反馈三件事：①单击一下视野就跳到屏幕中间（不该）；②地图显示太小
  （整图缩在中间，不像电脑那样只看一部分）；③要小地图，放右边、按红警3
  布局。
- **①误跳根因**：旧「双击复位相机」用 320ms 双击窗口，正常连点两下
  （选中→下令）就误触发 `resetCamera`。整段删除；双击改为 **选中同类型
  全部单位**（经典 RTS 行为，PC 红警3 双击即此）：`selectAllSameType`，
  实测双击守护者坦克 → 「×3（总 HP 1440）」。
- **②初始视野**：取景距离 1.9（整图俯瞰）改 1.15（局部特写），上帝视角
  的工作交给小地图。
- **③小地图**（`MinimapView`，右上角 148dp，钢底金边，RA3 侧栏布局）：
  - 地形：解码线程把 `nativeTerrainPixels` 的 RGBA 直接
    `copyPixelsFromBuffer` 成 Bitmap 交给 UI；
  - 单位点：`renderer.minimapUnits()` 每 500ms 快照存活实例
    [x,z,team]，按阵营着色（盟军蓝/苏联红/帝国橙/中立灰）；
  - 视野框：金边旋转矩形，边长≈distance，按 yaw 旋转，两轴取
    (−cos yaw, sin yaw)/(−sin yaw, −cos yaw)（与 pan 的拖动方向一致）；
  - 导航：点/拖直接 `centerOnWorld`（±0.98 钳制），实机点左中区域 →
    视野框跳西侧、主视野同步跳到苏军预置基地。
  - 世界→像素映射统一为 `cx + world*inner/2`（首版把 `(w*0.5+0.5)*inner`
    和 `cx` 叠加，视野框整体偏移半格——点按侧和绘制侧公式必须互逆）。
- 调试插曲：双击选同类首测不触发——`lastTapMs` 在 DOWN 里每次都刷新成
  当前时间，UP 时恒等于 downMs；补 `prevTapMs` 记录上一次按下时刻。
- 已知缺口：地图预置载具多为静态实例，部分点不中（spawn 的战斗单位无此
  问题）——后续把预置单位注册进 unit 表再解决。

## V49：侧栏布局对齐零售版 RA3

- 用户给了零售版截图（苏军夜图）：要求 UI 布局照搬 PC 红警3 的右侧竖侧栏。
- BuildBar 从「底部横条」重写为「右栏竖版」，与 MinimapView 合成一个
  右侧全高侧栏（Activity 里 LinearLayout 包裹：小地图 150dp 顶置 + 建造栏
  weight 1），钢底金边一块整板。栏内自上而下完全对齐零售版顺序：
  命令行（✖出售 / $资金 / ⚡电力 装饰 glyph + 右对齐实时余额）→
  阵营页签（三等分，活动阵营 accent 底 + 金边）→ 建造网格（ScrollView
  两列 70dp 瓦片，图标 34dp，名字/价格两行 8sp，超长省略）→ 阵营铭牌
  （活动阵营 accent 描边，对应零售版右下角阵营徽板）→ 生产进度条 → 状态行。
- 左下角补了零售版的**经验等级表**（"1" 金环 + 金色经验条），装饰占位，
  经验系统落地后接数值。
- 生产状态文案缩短适配窄栏（「已交付 X」「生产中 X 12.3s」）。
- 实机验证：初始盟军栏完整渲染（小地图+视野框+单位点 / $10000 / 双列
  图标按钮）；点苏联页签红色高亮、网格切苏军；点战斗碉堡扣款 $9500、
  状态「已交付 战斗碉堡」；侧栏内上滑滚动露出反应堆/机场/磁暴步兵等
  （docs/v49_*.png）。

## V50：零售版风格 UI + 视野拉近 + 画质设置

- 用户给了第二张零售版截图（帝国基地近景）要求照风格/比例重排 UI
  （可整体缩小、布局不变），并反馈：①默认视野太远看不到单位；②贴图
  画质偏低，希望可调。
- **视野**：初始取景距离 1.15 → 0.7。实测开局崖壁/路面/单位细节清晰，
  小地图视野框缩成小块（近景标志）。
- **UI 风格**（BuildBar 重排）：建造网格 2 列大瓦片 → **3 列 44dp 方形
  金属瓦片**（图标 24dp + 价签 7sp，名字改为长按查看——零售版悬停才显示
  名字，触屏没有悬停）；**最后一行用空金属槽补齐**，网格永远完整（零售版
  特征）；命令行加 🔧（修理）和 ⚙（设置）；进度条金→**橙**（0xFFE08A2E）；
  瓦片选中态金边→橙边；侧栏 166→156dp、小地图 150→140dp（整体缩小一档）。
- **画质**：两个短板一起修——
  1. **各向异性过滤**（EXT_texture_filter_anisotropic，上限 8x）：相机
     俯角平视时普通三线性会塌到最低级 mip，地面发糊；0x84FF 同时是 pname
     和查询目标（扩展规范如此）。
  2. **MSAA 4x 抗锯齿**：EGLConfigChooser 加 SAMPLE_BUFFERS=1/SAMPLES=4，
     驱动不支持时回退普通 888/16 配置；存 prefs（默认开），切换需重建
     EGL 上下文 → recreate()。
- **设置入口**：侧栏命令行 ⚙ → 「画质设置」对话框（高清/流畅单选），
  切换即保存并重启画面；下次启动沿用。渲染分辨率跟随屏幕，纹理是零售版
  原资产——对话框里写明。
- 调试插曲：AlertDialog setMessage+setSingleChoiceItems 同用在模拟器主题下
  选项列表渲染为空（只剩标题和按钮），去掉 message 恢复。
- 实机验证：近景开局正常；⚙ 弹窗两选项可切换，流畅↔高清各一次 recreate
  无崩溃、场景重建正常（docs/v50_close/settings/smooth/hq_back.png）。

## V51：零售版命令行图标（HUD 皮肤第一包）

- 用户指出侧栏与零售版差距主要在「贴图/边框素材」，问能否逆向出原版
  HUD 皮肤。全面排查资产链路：
  - `Apt.big`（748 条）= FEG 菜单 APT 组件；`ig_hud`/`ig_libhud`/`igm_shellroot`
    均为脚本壳（RefPack 解压后无贴图引用），HUD 视觉数据在哈希命名的
    流式记录里（`AptAptData:ig_HUD_apt` 等），id_hash 函数未破解（V42 结论）。
  - `static*.manifest` 三份 + Core12 补丁清单：明文名（PackedTextureImage/
    Texture）均无 sidebar/hud/frame 类名字。
  - PackedImages 86 张图集里没有整块侧栏边框贴图。
  - 结论：侧栏大边框贴图锁在哈希流里，暂不可得；记录在案待破解。
- 但图集里有**可用的零售命令行真素材**（逐像素验证坐标）：
  - 图集 001：扳手（修理）(171,167) 83x81、红X（出售）(0,30) 34x37
    （红像素扫描定位）、飞机/信号/盾/方格/人/船/箭头等其它 topmenu 瓦片；
  - 图集 002：$(资金) (1,1) 83x81；
  - 图集 074：闪电（电力）(86,84) 82x82（苏军火力圈样式）。
- 新工具 `tools/build_hud_skin.py`：按上表裁剪打包 `hud_tiles.png` +
  `hud_tiles.json`（含 15dp 显示尺寸直接可用），进 assets。
- BuildBar 命令行：🔧✖$⚡ 文本 glyph → 零售真图标 ImageView（缺失时回退
  文本）；齿轮保留。实机确认四图标清晰、比例正确（docs/v51_hud_icons.png）。
- 图集考古副产品（后续可用）：`FactionIcon*`（阵营徽章，图集号待定位）、
  `VeterancyRank2..4_*`（军衔图标，经验系统直接可用）、`PowerIconAnim/
  RepairIconAnim`（电力/修理动画帧）、RadarViewBoxEdge（雷达框边）、
  stance/控制组小图标（图集 076/081/085）。

## V52 血条原版风格 + 模型光照修正（18:17）

**问题**：用户反馈血条不好看（绿黄红渐变），建筑模型贴图颜色不对（偏灰/洗白）。

**根因**：
- 血条：当前按血量变色（>60%绿、30-60%黄、<30%红），原版红警3始终是红条+白边框。
- 模型光照：modelAmbient 过高（lift=0.44，env*0.5+0.44），ndl 下限 0.38，导致明暗范围仅 0.86~1.0，几乎全亮，颜色被洗白。

**修复**：
- `TerrainRenderer.drawHpBars()`：改为原版风格——白色边框(1,1,1,0.9) + 红色填充(0.88,0.12,0.12,1)，不随血量变色。
- `TerrainRenderer.setEnvironment()`：modelAmbient lift 0.44→0.22、系数 0.5→0.35；modelDiffuse 0.92→0.95。
- `ModelPass` 顶点着色器：ndl 下限 0.38→0.15，拉开明暗对比。

**验证**：实机截图 `docs/v52_hp.png`——像素采样显示蓝/青色系饱和（R=100 G=155 B=217 vs 之前 R=70 G=72 B=38），血条红色 R=245 G=77 B=19 正确。

## V53 UI对齐原版（18:34）

**问题**：用户反馈当前UI和原版差很远，要求按原版布局/风格/比例重做。

**像素分析原版侧栏**：
- 背景：钢蓝灰渐变 R=34 G=47 B=53（冷蓝灰金属感）
- 侧栏宽度：约占25%屏宽（1920px下约480px）
- 金色边框、橙色命令行强调、阵营色页签

**修复**：
- `TerrainViewerActivity`：侧栏背景 0xFF171B22→0xFF2A3845/0xFF1A2530（钢蓝灰渐变），宽度 156dp→280dp，小地图 140→150dp，金边 1px→2px
- `BuildBar`：调色板 STEEL 0xFF22303D、瓦片渐变 0xFF8090A8→0xFF506070（亮金属），瓦片 44dp→82dp，图标 24→56dp，命令行图标 15→22dp，命令行加金属背景+金发丝边，页签 10→13sp+金属渐变背景，铭牌 13→15sp+金属渐变
- 空槽同步更新为金属渐变

**验证**：实机截图 docs/v53h.png——侧栏钢蓝灰色与原版 R=34 G=47 B=53 匹配，瓦片在 y=660-760 区域确认渲染（像素采样 T 标记）。

## V54 四角浮块式 HUD（重做布局，对齐原版排版）

**问题**：V53 把侧栏做成一条贯通全高的竖栏，与原版的"四角浮块"差得远——原版的
小地图、命令行、页签、建造网格是各自独立的金属块，块之间能看到地形，不是一整条。

**原版像素分析**（1920x1080 截图 `docs/v54_ref/`）：
- 小地图块：x 1612..1920、y 0..300；左侧竖排 2 个方按钮（x 1504..1560），
  绿色电力条 x 1585..1601、y 25..290（竖直 22 格）
- 命令行在其下：扳手 / $ / 红圆 / R / `10000`
- 再下一行：横排分类瓦片（结构/防御/步兵/载具/空军/海军，6 个约 48px 高）
- 右下角：金属框 + 深红徽章牌（锤镰星）
- 左下角：齿轮状圆徽章（等级）+ 横向刻度条（1x/2x/3x）
- 边框质感：橄榄黄铜斜面 + 顶部高光 + 四角铆钉 + 一侧黄黑警示斜纹 + 内凹槽

**新增**：
- `HudSkin.java`：运行时绘制面板皮肤（`panel()` / `button()`），一次生成 Bitmap
  复用。边框渐变 0xFF9AA074→0xFF23251A，内凹槽 0xFF23261C→0xFF0C0E09，
  斜纹 `STRIPES_LEFT/TOP`，铆钉 `RIVETS`，红槽 `WELL_RED`，小面板 `COMPACT`。
- `HudPanel.java`：`onSizeChanged` 时按最终像素尺寸生成边框，任意尺寸都保持
  斜面/铆钉比例（拉伸 9-patch 做不到这点）。
- `PowerBar.java`：竖直 22 格绿色电力条，底部向上点亮，`setLevel()` 预留接电力模型。

**重写** `BuildBar`：
- 命令行 → 页签 → 网格 三块各自 `HudPanel`，不再是连续竖栏。
- 页签改横排 3 个阵营（宽 56dp），选中态在底边画阵营色规则线。
- 瓦片 54dp，图标 `CENTER_CROP` 铺满（`FIT_CENTER` 会把 cameo 缩到几个像素），
  价格条 12dp 压在瓦片脚部。
- 状态行移出布局（360dp 高的屏上它要吃掉一整行建造位），改为 Toast。

**关键 Bug 修复**：`new LinearLayout.LayoutParams(TILE_DP, TILE_DP)` 的入参是
**像素**，TILE_DP 是 dp 数值——瓦片实际只有 54px（18dp），被压成扁条。
改为 `dp(TILE_DP)`。这个 bug 让 V53 的"瓦片看不见"问题一直没真正解决。

**纵向自适应**：横屏 1080p@480dpi 只有 **640x360dp**。原先按固定 dp 排，
46+146+283=475dp 直接溢出屏幕。改为按 `screenHeightDp` 比例分配：
```
topDp = clamp(screenH/12, 24, 48)
mapDp = clamp(screenH*0.27, 84, 152)
gridDp = avail - (mapDp + 4 + 28 + 4 + 26 + 4 + 12 + 3 + 30)
```
360dp 屏上得到 mapDp=97、gridDp≈118，正好两行瓦片（第三行露出边缘提示可滚动）。

**验证**（`docs/v54e.png` `v54f.png` `v54g.png`）：
- 四块各自独立带框，块间露出地形
- 点"苏联"页签 → 网格换成苏联建筑（矿车/基地车/船厂），徽章变"苏联"+红底
- 点 $500 瓦片 → 余额 10000→9500，进度条走动
- 生产完成 → logcat `spawn sovietbarracks ... (instances 6)`，建筑立到地图上

## V55 侧栏收窄 + 去掉阵营牌 + 卖建筑图标修正（19:45）

**用户反馈**（对照 `docs/v55_ref_retail.jpg` 原版截图）：
1. 卖建筑图标不对（给了原版特写：橄榄绿圆角按钮 + 红色四箭头向心）
2. 同等比例下侧栏太大，右侧快占 1/3 屏
3. 右下角那块阵营牌是多余的
4. 原版"上小地图块 / 下建造块、中间露地形"的分配才对

**图标修正**：`tools/build_hud_skin.py` 里 sellX 的裁切框原来是
`atlas001 (0,30) 34x37`，上面 7px 是邻近图块的黑底——放大后红箭头上方一条
黑边、整体还偏下。逐像素扫边框后收成 `(3,36) 31x32`，正好是按钮外框，重出
`hud_tiles.png`。顺带把命令行图标从 19dp 提到 22dp、行高 26→28dp，之前
22dp 的图塞在 26dp 行里顶部被切。

（另：扫遍 86 张 atlas 的 60x60 槽位想找 `Button_Sell` 大图，命中的都是红色
能力图标，卖建筑只有这一枚小图，因此维持原图 2x 放大。）

**布局重排**：右列从"一整根竖栏"改成两块独立浮岛，直接锚在屏幕角上：
```
columnDp = clamp(screenW * 0.215, 118, 158)   # 640dp 屏 → 138dp（21%）
mapDp    = clamp(screenH * 0.30 ,  92, 150)   # 360dp 屏 → 108dp
mapBlock: Gravity.END|TOP   , topMargin = topDp(25), rightMargin = 4
buildBar: Gravity.END|BOTTOM, bottomMargin = 8
```
- 删掉 `emblemPanel`（阵营牌）以及 `updateEmblem` / `SideListener` 的联动，
  页签本身已经说明当前阵营。
- 瓦片尺寸改为由列宽反算：`tileDp = (columnDp - 8 - 3*3) / 3`，360dp 屏上
  40dp（120px），三列正好铺满，不再写死 54dp。
- 行数由剩余高度决定，上限 4：`rows = (screenH - topDp - mapDp - chrome) / (tileDp+3)`，
  360dp 屏得 3 行，块底边与屏幕留 8dp。

**小地图两个 bug**：
- `MinimapView.onDraw` 只用宽度算 `inner`，高瘦的凹槽里地图被上下裁掉。改成
  在 `(w-2pad, h-2pad)` 里等比 fit，并在留边处铺 0xFF232A1D 凹槽底色（原来
  露出 0xFF0E100B 近黑，像两块黑胶布）。
- 凹槽高度只有 `0.235*screenH` 时地图宽高比 0.8 左右，两侧留边近 21dp；
  抬到 `0.30*screenH` 后留边降到 ~10dp，地图基本贴边。

**验证**（`docs/v55c.png` `v55d.png` `docs/v55_cmd2.png` `docs/v55c_map.png`
`docs/v55c_foot.png`）：
- 右栏 138dp / 640dp = 21.6%，原版是 13%（PC 16:9），手机再窄就点不中
- 两岛之间露出 30dp 左右的地形，与 `v55_ref_retail.jpg` 的分配一致
- 命令行三枚图标完整不裁切，卖建筑图标与原版特写一致
- 点"苏联"页签 → 网格换苏联建筑、红色底线移动、无阵营牌残留、无崩溃
- 建造块最底行价格条、面板下沿、进度条都在屏内

## V56 电力模型 + 经验等级 + 指挥官技能（20:30）

用户点名的三件事：电力条别写死满格、左下角等级接经验、加指挥官技能侧栏。

### 1) 电力：从"装饰"变成真实收支

**数值来源**：`GameObject` 载荷里没有电力字段。把 `AlliedPowerPlant` 与
`AlliedBarracks` 的全部标量键取交集比对，两边键集合几乎完全一致（唯一差异是
一个误读的 float），没有任何一个键呈现"电厂为正、其它为负"的分布——电力写在
模块子表里，而子表容量无标记、键哈希仍未破，硬啃下去收益不划算。改用官方
攻略本的零售数值（电厂 100、超级反应堆 500、建造场 50、兵营 25、生产/科技/
超武 50~75），并在 `Power.java` 的注释里写明"数值来自手册、模型是真的"。

**模型**：`TerrainRenderer.powerOf(team)` 遍历存活实例现算
`Power.of(type)` 求和，不维护计数器——建筑被打掉或还在队列里，账面都不会和
战场脱节。`Power.of` 先看 `GameData.kind == structure`，再按关键字给值，并排除
`_collapse/_debris/turbine/platform/drone/effect/projectile/egg` 这些引擎附属体
（否则每座电厂会被涡轮重复计一次）。

**表现**：`PowerBar.setGrid(provided, consumed)`，点亮比例 = 剩余容量
`(provided-consumed)/provided`，拆掉/新建建筑会实时涨落；供不应求时顶部三格
转红橙色、外框转红；点条弹 "电力 25 / 100（不足）"。低电时 `BuildBar` 的生产
速度 ×0.6（零售的 brown-out 惩罚）。

**踩的坑**：`PowerBar` 初始 `provided/consumed` 都是 0，而 `setGrid` 开头有
"数值没变就直接返回"的短路，第一帧 0/0 被吃掉，条子永远停在默认值（先满格、
后全黑都是这个原因）。初始值改 -1；另外 Activity 里漏了
`buildBar.setPowerBar(power)`，条子根本没接到读数——两处都补上才动。

### 2) 经验与等级：接真实事件

- `Rank.java`：五级，累计阈值 `{0,600,1800,4000,8000}`（手册没有公开这张表，
  按"每级约翻倍"定的曲线，注释写明）。
- 经验来源两条都是真事：**生产完成**（`20 + 造价/20`，兵营 500 → 45）、
  **击杀**（`applyDamage` 增加 `killsByTeam`，Activity 每 500ms 取增量 ×120，
  只结算差额，不会重复记）。
- 左下角：圆徽章数字 = 当前等级，右侧 `360 / 600` + 12 格刻度条按 `progress()`
  点亮；点面板弹 "等级 N · 360/600 · 累计经验 X"。

### 3) 指挥官技能侧栏

- `AbilityBar`：左边缘竖排三枚 40dp 按钮（空降 $500/60s、定点轰炸 $800/90s、
  战地维修 $300/45s），带造价条、冷却遮罩倒计时、选中金框；图标全部是零售素材
  （空降用该阵营步兵 cameo，轰炸/维修从图集 072/074 切 60×60 tile）。
- 点技能 → 进入"选择目标"态，下一次点地图就是落点：空降在落点放 3 个步兵、
  轰炸半径 0.12 世界单位打 300 伤害、维修给半径 0.15 内友军回 400 血。
  目标无效或钱不够时不扣钱。
- `TerrainRenderer` 新增 `spawnAt/strikeAt/healAt/groundAt/hasMesh`。
- **模型包差异**：教程图只带部分模型，空降首选类型 `alliedantiinfantryinfantry`
  没网格（logcat `spawn: no mesh`）。改为 `firstWithMesh(paraCandidates(side))`
  逐级回退到本图真实存在的步兵，避免"点了技能什么都不掉"。

### 验证（`docs/v56f1.png` `v56f1_power.png` `v56d_power.png` `v56k.png` `v56k_rank.png`）

- 空基地：电力 0/0，条全暗
- 建兵营（$500）：`grid allied 25/0` → 条空、顶部三格红、外框红（缺电）
- 再建电厂（$800）：`grid allied 25/100` → 条亮 75%、红色消失
- 生产完成：余额 10000→9500→8700，经验 0→45→105
- 空降：3 个步兵落在点击点，各自带血条
- 切苏联页签后对该点轰炸：`power strike ... -> 3 hits`，三个 AlliedAntiVehicleInfantry 被摧毁，经验 360/600、刻度亮 7 格
- 冷却：按钮显示 38 / 89 秒倒计时并压暗图标；维修路径 `power repair -> 0 units`（当时无伤兵）

**遗留**：等级/资金在进程重启后归零（静态量，未落盘）；技能只有三条通用项，
还未接各阵营的 `PowerButtonTemplate` 专属技能。

## V57 卖建筑按钮重绘 + 资金/经验落盘（20:55）

### 1) 中间那枚图标：换掉放大缩略图

用户指出命令行中间的卖出按钮不对（附原版特写）。对照后确认两边的**几何是对
的**（四支红箭头朝心 + 中心红点 + 橄榄绿凸面），问题出在**素材分辨率**：

- 原实现取 `atlas001 (3,36) 31x32`，那是图集里的一枚**缩略图**。命令行图标在
  1080p@480dpi 上是 22dp = 66px，31px 源图撑到 66px 等于 2× 放大，箭头糊成一
  团红、暗缝变粗变成十字、四个箭头还顶到按钮边上没有绿边。
- 把 86 张图集的 60×60 / 84×84 槽位全扫了一遍（红色占比 + 橄榄底占比 + 四象限
  分布打分），**没有**更高分辨率的同一枚图——零售把大图放在 `id_hash` 命名的
  贴图流里，仍未破。
- 改为运行时矢量重绘 `HudSkin.sellButton(sizePx, density)`：
  - 底板：`#B7BB92 → #7E8254 → #44472C` 竖向渐变 + 圆角 0.18S
  - 金属边：1.5~2px 浅米色描边（alpha 0xC8）+ 内侧暗缝
  - 内面：`#545838`，顶部叠一层向下衰减的黑，压出凸起感
  - 四支箭头：r0=0.098S 起，头长 0.220S、半宽 0.175S，短柄 0.068S，柄尾带浅
    V 缺口；先描 0.016S 暗红剪影，再填 `#D62210`，最后 0.62 缩放的 `#F03C1C` 高光
  - 中心红点 0.048S

**三个失败版本**（都试过，记下来免得再走）：
1. 头部+长柄 → 箭头太瘦长，像四根钉子
2. 无柄纯缺口三角、缺口切到 52% → 每支箭只剩两片薄钩子，整枚像风车
3. 缺口 74%（仍太深）→ 还是钩子

正解是**厚三角头 + 很短的柄 + 只咬一小口**（缺口在 45% 柄长处）。原版的箭头
本来就没有长柄，硬套"箭头+箭杆"的画法一定不像。

### 2) 资金与经验不再随进程消失

原来 `Economy.credits` 和 `Rank.xp` 是静态字段，杀进程就回到 10000 / 1 级。新增
`Save.java`：

- `SharedPreferences("ra3port.progress")` 存 `credits` 和 `xp`
- `Save.bind()` + `Save.restore()` 在 `TerrainViewerActivity.onCreate` 里、**建
  HUD 之前**调用，所以首帧就是对的（不是先显示 10000 再跳）
- 写入两条路径：`onPause()`，以及 `BuildBar` 的资金 tick 每 10 次（≈5s）写一次
  ——手机上杀 App 常常走 recents 划掉，`onPause` 不一定来
- `Save.clear()` 留给以后"开新局"

**验证**（`docs/v57h_num.png` `docs/v57h_rank.png`）：造 1 座兵营（-500）→ 余额
9500、经验 45/600 → `am force-stop` → 重启 → 仍是 **9500 / 45 / 600**，徽章 1 级、
刻度亮 1 格。

技能冷却时间不落盘（属一局之内的事），单机重启后重置。

## V58 命令行三键按原版重绘（21:20）

用户甩来原版命令行特写：那排是**三枚暗橄榄绿键 + 红色剪影**——扳手（维修）、$
（出售）、辐射（特殊能力）。前一版是三种风格拼在一起：扳手和 $ 直接取图集里
31×32 的缩略图、中间夹一枚自绘的四箭头，字号一放大，糊的糊、细的细，风格断裂。
`docs/v58_cmd_cmp.png` 是这次的上（原版）下（移植）对照。

### 1) 一条绘制管线出三枚键

`HudSkin.commandButton(wPx, hPx, density, glyph)`，`glyph` 取
`GLYPH_WRENCH / GLYPH_DOLLAR / GLYPH_RAD`：

- 底板 `#BCC199 → #878C5D → #474A2E` 竖向渐变，圆角 0.19S
- 外框一档亮米银 `0xE8DEE0C4`（0.72 倍时宽的描边），内侧再压一道 `0xD22A2C1C`
  暗缝——原版键边那圈亮银是它读作"金属"的原因
- 内面 `#565A3A`，顶部叠一层向下衰减的黑，压出凸面
- 剪影统一 `#C0160A`，画之前先按 0.045S 描一遍 `#2A0402`：**这一步不能省**，
  原版的红色是被压在键面里的，纯平涂会浮在键上像贴纸

### 2) 三个字形，各有一条硬指标

| 字形 | 构造 | 踩过的坑 |
|---|---|---|
| 扳手 | 两个开口环 + 细柄。外径 0.19W、孔径 0.052W、开口 36°，环心距 0.312W，柄半高 0.072W | 环壁薄（rIn 0.105W）+ 开口 46° → 读作 `∞`；两环相切（jawX=0.25W）、柄长为 0 → 读作 `☾☽` |
| `$` | 系统粗体 + 0.09g 描边**再填一遍** | 只描不填 → 空心 `S`；描边 0.115g → `S` 的腰被填死成一只葫芦 |
| 辐射 | ~~三片 60° 扇叶 + 实心核~~ **V59 更正：原版不是三叶，见下** | 内径 0.13g + 叶 76° → 叶连成一片风扇，中心圆被吞 |

$ 用的是 `drawText`，字形随 ROM 走，但描边一层就能把笔画统一到需要的重量，
比手搓 S 的贝塞尔稳。

### 3) 排布

`keyDp = (columnDp - 7 - 2 - 10 - 26) / 3`：7dp 行内边距、齿轮 10dp、数字预留
26dp，剩下的三等分。138dp 栏 → **30dp × 22dp**，`rightMargin = 0`，三键像原版
一样硬贴在一起，只靠各自的圆角留一道缝。余额降到 10sp，齿轮降到 10sp 的暗橄榄，
是唯一还能进设置的口子。

顺手删掉 `hudIcon()` 的图集取图和 `sellIcon()` 的四箭头调用；`HudSkin.sellButton`
先留着，等"选中建筑后确认出售"的弹窗要一枚大图标时正好用。

### 4) 验证

- `docs/v58_side.png`：三键紧贴、余额 9500 与齿轮无重叠、未被裁切
- `docs/v58_keys.png`：三倍放大，扳手两爪、`$` 通体、辐射三叶都立得住
- 点击链路：`logcat -s ra3port` 收到 `cmd key 0 -> 维修：选中受损建筑后使用`、
  `cmd key 2 -> 特殊能力：从左侧技能栏使用`，无异常
- **副作用记录**：这三枚键的 Toast 在本机 screencap 里抓不到（点击日志是有的），
  模拟器的合成层不含 Toast 窗口；以后要紧的提示改自绘浮层，别依赖 Toast

**下一步**：三枚键现在只回一句说明，维修/出售要接上"点选本方建筑"后才有真动作；
各阵营 `PowerButtonTemplate` 的专属技能仍未接（54 枚图标已定位）。

## V59 第三枚键：不是辐射三叶（21:40）

V58 把最右那枚键画成了标准辐射标志——三片 60° 叶 + 中心圆。用户一句"第三个
图片不对吧"，把参考图放大 12 倍之后才看清：**它不是三叶**。

### 原版到底是什么

`docs/ref_key3.png`（原图 40×34 放大 12 倍）里能数出：

- **中心一枚实心圆**，直径约占图标四成
- **四片弧**分坐在**四个对角**（45°/135°/225°/315°），不是三片；每片是圆头的
  "花瓣"，凹面朝中心
- **左右水平方向各一根细尖刺**，正对着上下左右四条弧缝

所以它是"核芯 + 四瓣 + 双尖"的超级武器标记，而不是核辐射的三叶。三叶只有三片，
影像再怎么糊也不会糊出第四片来——这一点当时就该怀疑。

### 做法

- 四片瓣用 `drawArc` + `Paint.Cap.ROUND` 画，不用 annulus sector：sector 的切口
  是直角端面，放大后像"锯断的环"；圆头弧才是原版的花瓣端，且它自带端头圆角，
  省掉手工倒角
- 轨道半径 `rMid = 0.372g`、线宽 `0.166g`、每段 46°、四段中心在对角
- 先按 `thick + 0.07g` 描一遍 `#2A0402`，再用 `#C0160A` 描一遍：靠线宽差做出
  一体化的暗边，比 `Style.STROKE` + `FILL` 两层更干净
- 尖刺是细三角：底在 `0.190g`、尖到 `0.505g`、半高 `0.058g`，端头要尖（原版是
  尖的，不是圆头）
- 中心圆 `r = 0.196g`

### 比例是这一轮的主要功夫

六版才收住，记下来：

| 版本 | 参数 | 结果 |
|---|---|---|
| 1 | 三叶 60° / rIn 0.225 | 根本不是这个图形 |
| 2 | 四瓣 sector，span 66°，rIn 0.285 | 像准星（缝太宽） |
| 3 | span 74°，rIn 0.255 | 四瓣快连成环，缝隙只剩 8° |
| 4 | span 60°，rIn 0.275 | 缝隙对了，但端面是直角，像切开的环 |
| 5 | 圆头弧 span 44° / 厚 0.18 / 芯 0.195 | 接近了 |
| 6 | 厚 0.20 + 芯 0.178 | 弧太胖、芯太小 → 又变准星 |
| **正解** | **rMid 0.372 / 厚 0.166 / span 46° / 芯 0.196** | 四瓣圆润、芯与瓣之间留出暗缝 |

规律：**弧厚与中心圆是反比**。弧一旦加粗，中心圆必须跟着放大，否则中间的暗缝
被吃光，整枚就读作靶心；反过来弧变细就要缩芯，不然像四叶草散开。

### 顺带

- 存档实测 `credits 1875 / xp 631`（等级 2，31/1200）：这是前几轮点建造和技能
  真花掉的钱，不是归零 bug。要演示干净余额就 `Save.clear()` 后重启
- 整屏图左上角那三行"运行可用/虚拟可用/Cpu温度"是模拟器的性能浮层，不是游戏
  画的内容，截图时无法通过 adb 关掉

**验证**：`docs/v59_cmd_cmp.png`（上原版 / 下移植）、`docs/v59_keys.png`、`docs/v59_hud.png`

## V60 维修 / 出售接上真实选择（21:45）

V59 那三枚键只会回一句说明。这一轮把它们接到选中对象上——也是第一次让侧边栏
真正改动战场。

### 交互：两步，不是一步

零售版点 Sell 会换光标再点建筑。手机没有悬停光标，做"待选模式"玩家看不到状态，
所以改成**先点建筑、再点键**：`pickUnitAt` 本来就有点选（V18 就有了），选中后
顶上有血条和绿圈，这时按 $ 就是卖它、按扳手就是修它。

没选中就直接给提示（"先点选一座本方建筑"），不做静默失败。

### 数值

- **出售**：退**一半**造价，实例按死亡同一路径退休（`unitDead = true`、模型沉到
  y=-50、清掉选中与攻击目标）。和 `applyDamage` 走同一套，所以电力、小地图、
  经验统计全部自动跟上——不用另外通知任何系统
- **维修**：按**缺失血量比例 × 造价 40%** 收费。满血直接回"完好，无需维修"，
  不扣钱；钱不够回"资金不足，需 $N"
- **归属校验**：只允许处置**当前页签阵营**的建筑。不校验的话选中敌方建筑也能卖钱，
  那就成了刷钱漏洞

### 验证（真机，一条资金链走完）

`--ef damage 0.5` 是这轮加的调试入口：让第一座站起来的本方建筑掉一半血，省得等
敌人走过来。整条链路：

| 步 | 动作 | 余额 | 日志 |
|---|---|---|---|
| 0 | 起始 | 1625 | — |
| 1 | 造兵营 | 1125 | `debug damage AlliedBarracks 500/1000` |
| 2 | 点选 | 1125 | `tap 1006,465 -> unit 5 (AlliedBarracks)` |
| 3 | 按扳手 | **1025** | `repaired AlliedBarracks for 100` |
| 4 | 按 $ | **1275** | `sold AlliedBarracks for 250` |

维修费 100 = 500 × 0.4 × (1000-500)/1000 ✓；退款 250 = 500 × 0.5 ✓。
出售后 `grid allied 0/0`（兵营那 25 电力一起没了），说明电力是从实例现算的，
不需要额外清理。

截图：`docs/v60_repair.png`（修完血条满格）、`docs/v60_sell.png`（卖掉后建筑消失、
余额 1275）。

### 已知取舍

- 血条是白框红条、不随血量变色——这是刻意的，零售 RA3 就是这样
- 选中建筑只有绿圈 + 血条，没有原版的方框选择器
- 维修只修选中的那一个，不做范围修理

**下一步**：各阵营 `PowerButtonTemplate` 的专属技能（54 枚图标已定位）。

## V61 三阵营专属指挥官技能（22:15）

V60 之后左栏那三条还是通用项（空降/轰炸/维修），各阵营一个样。这一轮把
`PowerButtonTemplate` 那一层接上：**每个阵营四条、图标全用零售素材、效果分五类**。

### 54 枚技能图标的位置

`Icons.big` 的清单里 `Button_PlayerPower_*` 共 **54** 条，全是 82×82，按九宫格
（1/85/169）打包在 **atlas 43–48** 六个图集里，正好夹在日本建筑块和苏军建筑块之间：

| 图集 | 内容 |
|---|---|
| 43 | BalloonAttack1-3, ChronoRift1-3, ChronoSwap, Chronosphere, CrushPuppies |
| 44 | CryoSatellite1-3, DesolatorBomb1-3, EmperorRage1-3 |
| 45 | EnhancedKamikaze, FinalSquadron1-3, FreeTrade, HighTechnology, IronCurtain, IrradiateTarget, MagneticSatellite1 |
| 46 | MagneticSatellite2-3, MagneticSingularity, MassProduction, Nanoswarm, NavalPower, OrbitalRefuse1-3 |
| 47 | Paradrop1-3, ParticleCannon, PointDefenseDrones, PrecisionStrike, ProductionKickback, RoboticAssembly, SatelliteSweep |
| 48 | Telekenetic, TerrorDroneEggs, TimeBomb1-3, VacuumBomb |

用 `build_icons.walk_groups` 已有的 82px 九宫格规则就能解析，**不需要新的锚点**。
`tools/power_icons.py` 把流程固化：解析 → 导出 51 枚带编号清单 → 拼
`tools/icons_work/power/power_sheet.png` 肉眼核对 → 只把选中的 12 枚写进
`assets/power_tiles.png` + `.json`（键是角色名，不是按钮名）。

**三个例外**：`AdvMissilePacks` / `AirPower` / `Ambush` 这三条虽然也是 82×82，
但记录坐标是 `y=109`（106px 网格的行距），不落在 82px 的九宫格里，被分组器判成
杂项丢掉了。它们都不是要用的技能，先搁置；将来要用得单独按像素扫那一块。

### 每阵营四条

| | 盟军 | 苏军 | 日军 |
|---|---|---|---|
| 1 | 空降 $500/60s（投放） | 轨道空降 $550/70s（投放） | 气球炸弹 $450/55s（260 伤害） |
| 2 | 精确打击 $700/75s（350 伤害） | 铁幕 $700/85s（18s 护盾） | 最终中队 $800/90s（520 伤害） |
| 3 | 冷冻卫星 $600/80s（14s 冻结） | 磁力卫星 $650/80s（12s 冻结） | 天皇之怒 $700/85s（15s 护盾） |
| 4 | 时空屏障 $800/90s（15s 护盾） | 真空弹 $900/100s（600 伤害） | 纳米虫群 $500/60s（500 修复） |

费用和冷却按零售的量级带（$400–1000 / 45–100s）取，精确值在
`SuperweaponTemplate` 的载荷里，还没解出来。半径用世界单位（0.10 ≈ 一座建筑宽）。

### 五种效果，两条新状态

`KIND_DROP / STRIKE / FREEZE / SHIELD / HEAL`，前四种里除了 DROP 已有、STRIKE 已有、
HEAL 已有（`healAt`，V56 验过），这轮新增的是 **FREEZE** 和 **SHIELD**：

- 渲染器加 `unitStun[]` / `unitShield[]` 两条秒表，由 `decayPowerTimers(dt)` 在战斗
  步进里统一递减
- **冻结**：`stepCombat` 里跳过开枪、`updateUnits` 里跳过行走。冷却**继续走**——解冻后
  从半途恢复，而不是重新装填
- **护盾**：`applyDamage` 一进门就吞掉整发伤害。放在最前面是刻意的：溅射、暴击、
  技能打击走的是同一个入口，一处拦截全都挡住

### 验证：像素差比肉眼看更硬

`--ei foes 3` 会把三个敌兵放在镜头中心（这张教程图没有敌人），`--ei credits 5000`
把余额拉满，两者都只用于测试。

**冻结**：冷冻卫星命中 3 个 → 三个单位区域在 **19 秒内像素差 0.00%**；14 秒后解冻，
再取 5 秒间隔 → 差 **9.36% / 2.06% / 13.79%**（三个单位分别恢复巡逻）。静止与恢复
都是实测，不是"看起来没动"。

**护盾**（三段时间线，同一处地面）：

| 时刻 | 动作 | 日志 | 结果 |
|---|---|---|---|
| T+0 | 冷冻卫星 | `freeze -> 2 units` | 定住，方便打同一个点 |
| T+4 | 铁幕 | `shield -> 2 units` | 盾罩住这两个 |
| T+8 | 盟军精确打击 350 | `strike -> 1 hits` | **命中但不死** |
| T+44 | 日军气球炸弹 260 | `strike -> 2 hits` | **两个都 destroyed** |

同一发 350 伤害，未套盾时（T+0 之前的控制组）1 命中即 `destroyed`；套盾时 1 命中
不死；盾过期后 260 伤害反而两个全灭。护盾只挡伤害、不影响计时，闭环成立。

**投放**：苏军轨道空降落下 3 个 `sovietantivehicleinfantry`。注意这里走的是
`paraCandidates` 的逐级回退——教程模型包没有 `sovietantiinfantryinfantry`，落到
`antivehicleinfantry`，日志里能看到 `spawn ... model=2 ... (instances 9..11)`。

**修复**：纳米虫群在空地上回 `power repair -> 0 units`，确认分派链路通；`healAt`
本身 V56 已验过。

### 两个坑

1. **同阵营打击打 0**：技能都按"当前页签阵营"结算，先切到苏军页签施放铁幕，那么
   这时再打真空弹（也是苏军）就 `0 hits`——敌人和自己是同一队。测护盾必须跨阵营，
   否则会误判成"护盾把伤害吃了"。
2. **冷却会挡链路**：铁幕 85s 冷却，第二次施放直接被 toast 拦掉，日志里连
   `power shield` 都不会出现，容易看成"护盾没生效"。换页签会重置 `readyAt`
   （冷却属于技能不属于槽位），测试时用这个换页签最省事。

### 顺带

- 冷却遮罩原来 0xB3 黑 + 图标 0.35 透明度，压得只剩一个数字；改成 0x99 + 0.55，
  现在数字底下还能看出是降落伞
- `AbilityBar` 从"三条固定项"改成按 side 查表（`ALLIED/SOVIET/JAPAN` 三个 `Power[]`），
  `power(i)` / `count()` 对外暴露，Activity 只按 `kind` 分派，加技能不用动布局
- 四条竖排 40dp + 3×4dp = 172dp，`bottomMargin 46dp`，360dp 高的横屏下不撞等级条

**验证图**：`docs/v61_bars.png`（三阵营技能栏并排）、`docs/v61_hud.png`（盟军整屏）

**下一步**：小地图点选/框选、`SuperweaponTemplate` 的真实费用与冷却、以及把
`AdvMissilePacks/AirPower/Ambush` 那三枚异常记录解出来。

## V62 — 小地图点选与框选

V61 之前小地图只有一个动作：按到哪里镜头就飞到哪里，点阵纯装饰。这一版把
"点阵 → 选择"这条链路接上，并把三种手势分开。

### 手势三分法

| 手势 | 判定 | 结果 |
|---|---|---|
| 点 | 按下到抬起 < 10dp | 指下有点 → 选中该单位；空地 → 镜头跳过去（旧行为） |
| 同一点再点 | 与上次间隔 < 320ms，同一单位 | 双击等价"选同类"（`selectAllSameType`） |
| 拖 | 移动 > 4dp，取消长按 | 镜头连续跟手（旧行为，未回归） |
| 长按后拖 | 停 300ms 触发，再拖 | 画橡皮筋，松手选中框内全部单位 |

选长按而不是直接拖，是为了不抢掉原来的"拖小地图扫镜头"——这条是移动端最常用的
一条，直接改成框选会让老手感断掉。长按阈值和战场上的框选（280ms）对齐。

### 数据侧

`minimapUnits()` 从 `[x, z, team]` 三元组改成 `[x, z, team, selected]` 四元组：
选中单位在点阵外多一个白圈，小地图自己就是选择回显，不用再看顶部那一行字。

新增三个世界坐标入口，都在 `TerrainRenderer`：

- `pickUnitNearWorld(x, z, radius)` — 半径内最近的可选单位（`selectable` 过滤，
  即活着的、有阵营的）
- `selectUnit(index)` — 走 `setSingleSelection`，和战场点选同一条路径
  （会清掉该单位的旧路径，血条、绿圈、`selectedList` 全部一致）
- `selectWorldRect(x0, z0, x1, z1)` — 框内全部单位，语义等同战场框选

**空框不清空**：松手时框里没有单位就返回空串、保留原选择。手指按在 76dp 宽的小
地图上，误触概率比战场高一个量级，一次空扫把刚编好的队伍清掉不划算。

### 顺带修掉的坐标漂移

旧代码里点阵和镜头框用 `inner = 宽 - 2*pad` 换算，地形贴图却用 aspect-fit 的
`min(boxW/mapW, boxH/mapH)`。两者只在"宽度受限"时相等；一旦地图比井口更宽，
点阵就会整体外扩，和贴图错位。V62 把贴图实际落点存进 `mapRect`，点、镜头框、
触摸反算三处统一从它取，`toWorld()` 只认这一个矩形。`inner` 这个中间变量已删。

### 验证

```
minimap tap selects 1 (SovietAntiVehicleInfantry)     ← 点红点
minimap box -> 5 units                                ← 长按拖框住红色集群
（快速 swipe 200px/350ms 无任何 box 日志）            ← 拖拽仍是扫镜头
```

**验证图**：`docs/v62_tap_map.png`（白圈落在被点的红点上，镜头框同步居中）、
`docs/v62_box_map.png`（5 个白圈重叠成一簇）、`docs/v62_info.png`（顶部选择行）、
`docs/v62_box_units.png`（战场上对应的敌方步兵）

### 未做

- 小地图框选目前不做阵营过滤，和战场框选保持一致；真要对局时敌人是散的，扫自己
  基地不会带上敌人。若以后要"只选我方"，需要先引入"玩家阵营"概念——现在阵营是
  按建造页签取的（`selectedTeam()`），一个玩家同时能造三家的东西，没有唯一归属。
- 拖到小地图边缘不带自动滚动（原本也没有）。

## V63 — 指挥技能的零售冷却与真实半径

V61 的技能栏是"量级估值"：费用 $400–1000、冷却 45–100s，都是按节奏拍的。这一版
把两个数字换成 `SpecialPowerTemplate` 里的真值，顺手把"技能要花钱"这条给推翻了。

### 载荷布局

`static.manifest` 里有 141 条 `SpecialPowerTemplate:*`。它和 `GameObject` 不一样，
不是 12 字节属性表，而是**扁平结构体**，字段落在固定偏移：

| 偏移 | 类型 | 含义 | 证据 |
|---|---|---|---|
| 0x04 | u32 | 记录显示名长度 | 与 0x08 指向的串长一致 |
| 0x08 | u32 | 字符串堆起点（总是 552/584…） | 堆里是 `NAME:SuperweaponTimer…` |
| 0x20 | f32 | **ReloadTime（秒）** | 见下 |
| 0x34 | f32 | **作用半径（米）** | 见下 |
| 0xE4 | f32 | 1e6 哨兵值 | 141 条全一样 |

**0x20 = 冷却**，三条独立证据：

1. 带 `NAME:SuperweaponTimer<Power>` 的正好是六个建筑超武
   （ParticleCannon 360、Telekinetic 360、VacuumBomb 360、Chronosphere 180、
   IronCurtain 180、Nanoswarm 180），全部落在 180–360s；
2. 单位开关类（Toggle*、Disguise、Bomber 变换）落在 1–60s，是技能自己"再按一次"
   的最短间隔，不是钱；
3. 同一技能的三级（`CryoSatelliteLvl1/2/3` = 120/140/180）是升级阶梯，而钱不会
   随等级涨。

**0x34 = 半径**：同级升级时它跟着涨（Cryo 75/125/200、Balloon 100/150/200、
ChronoRift 100/150/250），每个纯开关都是 0（开关不选目标，没有半径），量级
50–300 正好落在游戏自己的米制尺度上（`WORLD_SCALE` = 10 米/格）。钱不会这样长。

### 十二个技能的真值

| 阵营 | 技能 | 模板 | 冷却 | 半径 |
|---|---|---|---|---|
| 盟军 | 空降 | `SpecialPowerAirPower` | 120s（模板无计时，保留闸门） | — |
| 盟军 | 精确打击 | `SpecialPowerPrecisionStrike` | 120s | 50m |
| 盟军 | 冷冻卫星 | `SpecialPowerCryoSatelliteLvl1` | 120s | 75m |
| 盟军 | 时空屏障 | `SpecialPowerChronosphereObjectSelect` | 180s | 100m |
| 苏联 | 轨道空降 | `SpecialPowerOrbitalRefuse_Rank1` | 180s | 75m |
| 苏联 | 铁幕 | `SpecialPowerIronCurtain` | 180s | 100m |
| 苏联 | 磁力卫星 | `SpecialPowerMagneticSatelliteLvl1` | 120s | 50m |
| 苏联 | 真空弹 | `SpecialPowerVacuumBomb` | **360s** | 200m |
| 帝国 | 气球炸弹 | `SpecialPowerJapanBalloonAttack_L1` | 150s | 100m |
| 帝国 | 最终中队 | `SpecialPowerFinalSquadron_L1` | 120s | 100m |
| 帝国 | 天皇之怒 | `SpecialPowerJapanEmperorsResolve_L1` | 120s | 100m |
| 帝国 | 纳米虫群 | `SpecialPowerNanoSwarmHive` | 180s | 200m |

旧值里差得最远的是铁幕 85s→180s、真空弹 100s→**360s**；冷冻卫星 80s→120s 但半径
0.18→0.048 世界单位，缩了一大截——之前那个半径是照着"屏幕上一块"估的，比原版大
三倍多。

生成器 `tools/power_defs.py` 直接写 `assets/power_defs.json`，`AbilityBar` 在构造时
读它覆盖表里的兜底值，缺资产就退回兜底（不会白屏）。

### 技能不花钱

原版玩家技能（Top Secret Protocol）不花信用点，冷却就是全部成本；钱花在**建筑**
上，而建筑费用早就解出来了（`gamedata.txt`：超时空传送仪 $3000、质子撞击炮
$5000、纳米虫群巢穴 $3000、超能波毁灭装置 $4000）。所以 `cost` 全改 0，按钮底条
从 `$500` 换成 `2:00` 这种冷却读数（零售按钮脚下也是计时）。

实测：连放精确打击 + 冷冻卫星，余额一直是 1500，两个按钮分别进入 1:46 / 1:49
倒计时，掩码用 `m:ss` 而不是裸秒数（`5:52` 比 `352` 好读）。

### 半径改成米

`Power.radius` 现在存**米**，释放时乘 `renderer.metersToWorld()`（即 `modelScale`）
落到世界坐标。这样同一发技能在任何尺寸的地图上覆盖的格子数一致，而不是绑死成
"屏幕的十分之一"。本图 `modelScale ≈ 0.000645`（310 格地图）实测：

```
power strike -0.026,-0.010 r 0.032 -> 1 hits     ← 精确打击 50m
power freeze -0.026,-0.010 r 0.048 14s -> 0 units ← 冷冻卫星 75m
power strike -0.112,0.058  r 0.129 -> 0 hits      ← 真空弹 200m
```

0.032 / 0.048 / 0.129 正好是 50 / 75 / 200 × 0.000645，换算闭环。测试靶是六个
敌兵围成半径 0.05 的环：50m 的打击只够到最近一个，75m 的冻结环还没罩到外圈——
半径确实变小了，这是原版数值，不是回归。

**验证图**：`docs/v63_bars.png`（盟军四条 2:00/2:00/2:00/3:00，两条在走）、
`docs/v63_cd.png`（苏联四条 3:00/3:00/2:00/6:00，真空弹 5:52 遮罩）、
`docs/v63_hud.png`（整屏）、`docs/v63_credits.png`（放完两发仍是 1500）

### 还没做的

- **建筑/等级门槛**：原版里铁幕、真空弹、时空屏障、纳米虫群要先把对应超武造出来，
  其余是军衔解锁。现在十二个技能开局就能按（只受冷却限制）。要做这一步得先给
  "玩家阵营"一个明确归属——现在三家页签都能造东西，没有唯一身份。

## V65 — 三条互不相同的协议树

V61 起技能栏是"每阵营四条"，V63 换了真数值，但三家一直是四条平行的名字。这次按
`PlayerPowerButtonTemplate` 的完整清单重排：**三棵树本来就不一样长**。

### 清单从哪来

41 条 `PlayerPowerButtonTemplate:ButtonPlayerPower*` 记录（40 字节，无字符串）只能
给出名字，阵营归属靠命名前缀 + 与 `SpecialPowerTemplate` 的配对确认：

| 阵营 | 协议 | 模板 | 冷却 | 半径 |
|---|---|---|---|---|
| 盟军 | 空降 | `AirPower` | 120s* | — |
| | 精确打击 | `PrecisionStrike` | 120s | 50m |
| | 冷冻卫星 | `CryoSatelliteLvl1` | 120s | 75m |
| | 时空裂隙 | `ChronoRiftSelectLvl1` | 120s | 100m |
| | 质子撞击炮 | `ParticleCannon` | 360s | 300m |
| 苏联 | 轨道空降 | `OrbitalRefuse_Rank1` | 180s | 75m |
| | 磁力卫星 | `MagneticSatelliteLvl1` | 120s | 50m |
| | 磁力奇点 | `MagneticSingularity` | 120s | 200m |
| | 辐射炸弹 | `_DesolatorBomb_Level1` | 180s | 150m |
| | 铁幕 | `IronCurtain` | 180s | 100m |
| | 真空弹 | `VacuumBomb` | 360s | 200m |
| 帝国 | 气球炸弹 | `JapanBalloonAttack_L1` | 150s | 100m |
| | 最终中队 | `FinalSquadron_L1` | 120s | 100m |
| | 天皇之怒 | `JapanEmperorsResolve_L1` | 120s | 100m |
| | 超能波毁灭装置 | `TelekineticProjectorDevice` | 360s | 300m |
| | 纳米虫群 | `NanoSwarmHive` | 180s | 200m |

\* `AirPower` 的 ReloadTime 是 0（战役直接给），仍沿用 120s 的闸门。

三条新判据：

- `TelekineticProjectorDevice` = **帝国的超能波毁灭装置**，不是苏联的东西。它带
  `NAME:SuperweaponTimerTelekinetic`，和质子炮/真空弹/铁幕/纳米虫群同一族；
- `ChronoRift*` 是"选目标 + 传送"两段（`ChronoRiftSelect` / `ChronoRiftTeleport`
  成对出现），而 `Chronosphere*` 是另一个东西——旧的"时空屏障"其实是把超时空
  传送仪当护盾用，删掉；
- `_DesolatorBomb_*` 前缀带下划线，属于单位技能表却挂了玩家按钮，检索时不能只认
  `SpecialPowerXxx` 不带下划线的写法。

### 三种新效果

原来五种（空降/打击/冰冻/护盾/修复）之外补了三种，每种只给一家用：

| 效果 | 谁有 | 做法 |
|---|---|---|
| `KIND_WARP` | 盟军时空裂隙 | 把**当前选中**的己方地面单位搬到落点，环形排开；建筑不搬 |
| `KIND_PULL` | 苏联磁力奇点 | 范围内敌军向圆心收拢到 34% 距离，再吃 60 伤害 |
| `KIND_DOT` | 苏联辐射炸弹 | 地面留 12s 污染区，每帧按 `dps × dt` 扣血，走进去就掉 |

`KIND_DOT` 需要一块持续存在的场，所以渲染器里加了 4 格的 `zone*` 环：`applyDamage`
在 `decayPowerTimers` 里按秒结算，离开半径就不再挨打——这和"一次性打击"是两种手感。
牵引伤害一开始写 180，实测把 150 血的步兵直接打死、看不出"被拉过来"，改成 60。

### 超武闸门改成按建筑

五条协议是建筑的点选技能，闸门直接读 `ownsStructure`：

- 盟军 质子撞击炮 → `alliedsuperweapon`（$3000）
- 苏联 铁幕 → `sovietsuperweaponadvanced`（$5000）、真空弹 → `sovietsuperweapon`
- 帝国 超能波 → `japansuperweapon`、纳米虫群 → `japansuperweaponadvanced`

锁着的按钮压暗到 0.26 alpha，底条从 `6:00` 换成 `需铁幕` 这种两字提示；点它会在
状态行给出全名（`power refused: 需先建造 真空内爆弹`）。

### 栏位不再固定四条

三棵树是 5 / 6 / 5，所以 `AbilityBar` 一次建满 6 个格位，切换阵营时把多余的
`GONE` 掉（间距写在 cell 的 `bottomMargin` 里，隐藏即不占位）。图标从 40dp 收到
36dp，六条正好落在等级表上方。

图标补了五枚：`ChronoRift1`、`ParticleCannon`、`MagneticSingularity`、
`DesolatorBomb1`、`Telekenetic`（共 16 枚，4×4 一张图）。

**V61 遗留的 `Ambush` 之迷**：它的记录写着 `(169,109)`，既不在 82 的 3×3 网格
（1/85/169）也不在 106 的 2×2 网格里；把 43–48 六张图集同坐标全切出来看，那个位置
是瞄准环和护盾罩三张覆盖图，不是技能图标。所以帝国这次只排四条协议 + 两条超武，
不硬凑第五条。

### 验证

```
power warp 0.182,-0.084 -> 1 units        ← 选中 1 名空降兵，瞬移到落点
power pull -0.252,0.218 r 0.129 -> 6 units ← 六个敌兵收成一团（图）
power field -0.266,0.170 r 0.097 45 dps 12s -> 5 units，9s 后全部倒地
power refused: 需先建造 真空内爆弹         ← 点锁着的真空弹
```

闸门用 `--es gatetype alliedbarracks` 把最后一条的依赖改成本图能画的兵营：
兵营一站，第五条从 `需质子炮` 变成 `6:00`。

**验证图**：`docs/v65_allied_bars.png`（5 条，末条锁）、`docs/v65_soviet_bars.png`
（6 条，两条锁）、`docs/v65_japan_bars.png`（5 条，两条锁）、`docs/v65_gate_bars.png`
（解锁后 6:00）、`docs/v65_pull_before_c.png` / `v65_pull_after_c.png`（收拢前后）、
`docs/v65_tiles.png`（16 枚图标）、`docs/v65_hud.png`（整屏）。

### 还没做的

- **军衔门槛**：非超武的协议在原版按军衔逐级解锁，这里仍是开局全开。
- 帝国少了"伏击"，因为图标解不出来（见上）。

## 2026-12-03 07:30 +08:00

**状态**：逆向知识库编译完成（Task #2/#5/#6 收尾）；哈希函数与苏军工期为阴性结论。

**本轮命令**

```bash
python tools/payload_probe.py ExperienceLevelTemplate --samples 3
python tools/payload_probe.py W3DCollisionBox --samples 3
python tools/payload_probe.py W3DContainer --samples 2
python tools/payload_probe.py LogicCommand --samples 2
python tools/payload_probe.py ButtonSingleStateData --samples 2
python tools/payload_probe.py JoypadCommandBarTemplate --samples 2
python tools/build_kb.py        # -> kb/ra3_kb.json
```

**观察（实测）**

- 新增 `tools/payload_probe.py`：任意 static.bin 载荷类型的结构探测器
  （`--list-types` 列 151 种类型）。LogicCommand / W3DContainer /
  JoypadCommandBarTemplate / ButtonSingleStateData 四类共用同一骨架：
  8 字节头 + (u32 key, u32 offset) 记录流 + 值堆（`NAME:` 字符串同 GameObject）。
- `ExperienceLevelTemplate`（259 条）已解：level@+4、xp_required@+8、
  xp_prev@+12、三 f32 倍率@+52（全 1.0）、末尾两哈希。样本
  AlliedAntiAirShip 曲线 900/2700/5400/8100；全库 46 个不同值。
- `W3DCollisionBox`（566 条）32 字节定长：u32 0 + 12B 向量 + 3×f32 半长
  + f32 0。ABAIRFIELD.OBBOX01 半长 (2.75, 90.25, 2.75) 与建筑占地吻合。
- 音乐块实测：StaticStream.big 两个 PathMusicTrack 块（1 MB RAM 版 +
  241 MB 流式版）头 16 字节都不是 EA SAGE 平铺头——offset 8–15 两块相同
  （容器常量），0–7 不同（哈希 ID）。判定为哈希桶容器，.mus 流需
  mus.exe+ealayer3 拆出。规格已写入 `docs/AUDIO_FORMAT.md`。
- 知识库：`kb/ra3_kb.json`（11 KB，格式规格+已知键哈希+统计+阴性结论，
  机器可读）、`kb/ra3_kb_index.md`（人类索引）、`docs/PAYLOAD_TYPES.md`、
  `docs/AUDIO_FORMAT.md`。

**判定**

- 「把所有能逆向的都逆向一遍」的交付物完成：11 份格式文档 + 1 份类型速查
  + 1 份音频规格 + 机器可读 JSON + CSF 全量 TSV（10,484 条）。
- 剩余未解项均有明确边界：FX 粒子（渲染层再啃）、哈希函数（需二进制定位）、
  音乐解码（需 EA 工具链）。

**下一步**

1. 移植侧可用 ExperienceLevelTemplate 回填 Rank 经验曲线、W3DCollisionBox
   替代猜半径。
2. 如需继续逆向：FXParticleSystemTemplate（1,370 条）或从 ra3_1.12.game
   定位哈希函数。

## V66 — 军衔门槛：协议按等级自上而下解锁

V65 交付时留了一条明账：「非超武协议在原版按军衔逐级解锁，这里仍是开局全开」。
这一版把它补上，并且先把零售的规则从字符串里读出来，再决定用什么数字。

### 零售的规则（字符串原文）

三条教学台词把机制说全了：

| 键 | 原文 |
|---|---|
| `DIALOGEVENT:MT04_GUARDIAN16` | 如你所见，这个菜单有 **15 种**不同的协议可以选择。 |
| `DIALOGEVENT:MT04_GUARDIAN17` | 协议乃是**依据等级排列**，所以，若要使用列表较下方的协议，你必须**先使用上方**的协议。 |
| `DIALOGEVENT:MT04_GUARDIAN19` | 每个协议都会消耗**一点防备点数**。 |
| `DESC:OPENPLAYERTECHSTORE` | 将在战斗中获得的**防备点数**投资在各式各样有用的军事策略上！ |
| `APT:NEXTLEVELNUMFORMAT` | 下一个等级：**%d 点** |

也就是说：不是"八个格子各自等一个军衔"，而是**一条自上而下的链**——打一仗攒一点，
一点买一个节点，节点必须从头往下点；越往下越晚拿到。15 个节点、每点一个。

### 数据侧

**`PlayerTechStoreTemplate` 确认了 15 这个数**。三家的记录都是 116 字节，结构是
"5 行 × 3 列"的槽位表：

```
0x00  0
0x08  5            ← 行数
0x0c  16
0x10  (3, 0x38)    ← 第 1 行：3 个槽，槽位索引数组在 +0x38
0x18  (3, 0x44)
0x20  (3, 0x50)
0x28  (3, 0x5c)
0x30  (3, 0x68)
0x38  1,2,3, … 15  ← 具体槽号
```

5×3 = 15，和台词里的"15 种协议"逐字对上。**但每节点要几点、在第几级，这层没解出来**：
45 条 `PurchasePlayerTechButtonTemplate` 全是 `(0, 1, 2)` 的桩，`LogicCommand`
里 `Command_CryoSatelliteLvl1/2/3` 的字段也完全一致（`0x28` 都是 100.0 的通用游标量），
级别/价格不在编译进 `static.bin` 的那部分里。这是阴性结论，记下来省得下次再翻。

**等级阶梯在 `MultiplayerSettings` 头部**。732 字节的记录，前 6 个 u32 是：

```
0, 500, 1000, 1500, 2000, 2500
```

六个值、等差 500、第 0 级免费——这是整个清单里**唯一**一条升序等级表，形状就是
经验曲线。它也和另外两件事咬合：最深的那棵树（苏联）正好 6 个节点，而"每节点一点"
意味着 6 级 = 6 点，一棵树刚好点满。

> 诚实标注：这个字段名解不出来（`static.bin` 里只有值没有键），所以"六词阶梯 = 玩家
> 等级"是**推断**，不是字段确证。证据链是：记录归属（多人规则）、数值形状（0 起、
> 等差、六项）、与 15 节点 1 点制的自洽、以及 `APT:NEXTLEVELNUMFORMAT` 把等级写成
> "点"。V56 那版 600/1800/4000/8000 是拍的，现在换成这组真数。

顺带纠正一条旧猜测：`ExperienceLevel_<阵营>Rank1..4` 不是玩家等级，是**兵种老兵等级**
（level@+4、xp@+8/+12，样本曲线 900/2700/5400/8100），玩家阶梯不在 `ExperienceLevelTemplate` 里。

### 实现

- `Rank.NEED` → `{0, 500, 1000, 1500, 2000, 2500}`，6 级；新增 `points()`（= 等级-1）
  与 `setLevel()`（调试用）。
- `AbilityBar.requiredRank(i) = i + 1`：条带就是那棵树摊成一列，第 i 格是第 i+1 个节点，
  第 i+1 级才清。第 1 条开局即可用，第 6 条要 6 级——和最深树同时用尽。
- 闸门顺序照零售：**先军衔、后建筑**。锁着的格子底条写"需N级"（图标 alpha 0.26），
  军衔过了但建筑没立起来才显示"需铁幕/需质子炮"。挑一个被锁的格子，状态行给出全句：
  `军衔不足：冷冻卫星 需 3 级（当前 1 级）`。
- 条带顶部加了一行**表头**「协议 3/5」，数字和闸门同源（都读 `Rank`），不是一个会漂的计数器。
- 经验照旧只从真实事件来：击杀 120/个（V56 验过 3 杀 → 360）、生产完成 `20 + 造价/20`。
  按新曲线，约 4 杀升一级。
- 调试入口 `--ei rank N`（跳到第 N 级的第一点），另加两行日志：`rank jump`、`xp +120 …`。

### 验证

```
rank jump 1 xp 0 points 0
power refused: 军衔不足：冷冻卫星 需 3 级（当前 1 级）      ← 点第 3 格

rank 4 → 用辐射炸弹把 5 名帝国步兵烧死：
xp +360 total 1860 level 4
xp +120 total 1980 level 4
xp +120 total 2100 level 5
rank 5 xp 2100 points 4                                    ← 正是升级那一刻
```

第 5 格当场从"需5级"翻成"需铁幕"，表头从 `协议 4/6` 变 `协议 5/6`——两级闸门叠在
同一格上，顺序看得见。

**验证图**：`docs/v66_rank1.png` + `v66_rank1_bar.png`（1 级：首格 2:00，其余需2级→需5级）、
`docs/v66_rank6.png` + `v66_rank6_bar.png`（6 级：四条 2:00，末格仍是需质子炮）、
`docs/v66_soviet_rank4.png` + `v66_soviet_rank4_bar.png`（苏军 4 级：协议 4/6，后两格需5级/需6级）、
`docs/v66_rankup.png` + `v66_rankup_bar.png`（战斗中升到 5 级：第 5 格翻成需铁幕、第 4 格压着 2:45 冷却）、
`docs/v66_foes8.png`（升级现场）。

### 还没做的

- **买这个动作没有**：零售是玩家自己在 15 格里挑分支（三列），这里是按顺序自动清。
  侧栏现在没有科技树面板，做"挑分支"要先有格子 UI——留到协议面板那一版。
- 帝国仍缺"伏击"（图标坐标不在任何网格里，见 V65）。
- 军衔只影响协议，不影响单位老兵等级（`ExperienceLevelTemplate` 已解，是可做的一块）。

## V67 — 单位老兵等级：经验经济与属性加成

V66 结束时把「军衔只影响协议，不影响单位老兵等级」记成了遗留，这一版补上。
关键点是**两套数据要分开看**：等级加成不在 `ExperienceLevelTemplate` 里。

### 经验经济

`<Type>ExperienceLevel_1..4`，四条一组、共 66 支可晋升部队，扁平结构体：

```
0x04  u32  level           1..4
0x08  u32  experience      持有该等级的累计经验
0x0c  u32  value           阵亡时交给击杀者的经验
0x2c  u32  count / 0x30 u32 offset   附加属性数组（1 级恒空）
0x34  f32 ×3               每一级都 1.0 —— 不是加成
```

三格恒为 1.0 这一点先把我挡了一下：如果它是加成表，那所有等级都没有加成。
真正的规律在 `0x08 / 0x0c`：

```
value(第 N 级) = N × V
need (第 N 级) = 3 × V × (N-1)        V = 1 级的 0x0c
```

66 支里 **49 支四级全齐且严格符合**，9 支只有 1 级（MCV、支援机等，阈值按公式外推），
剩下 8 支**手调**：三阵营工兵、三阵营矿车、`AlliedAntiVehicleVehicleTech3`、
`SovietAntiVehicleVehicleTech2`。导出时记录优先于公式，逐条打在报告里。
1 级在 `0x08` 写 1 是下限哨兵，不是门槛。

### 属性加成

三条 `AttributeModifier`：`Unit_Veteran (3,1.25)`、`Unit_Elite (16,1.25)`、
`Unit_Heroic (7,1.25)(17,1.25)(21,1.25)(22,1.20)(29,3)`。结构是
`count@0x2c` + `offset@0x30`，数组就贴在记录尾巴上，每条 8 字节 `(u32 属性号, f32 倍数)`；
`AttributeModifier_ArmorUp` 的 `count=2, offset=116` 交叉验证了同一条公式。

属性号没有名字（枚举没字符串），全靠「谁在用」反推，且互相咬合：
3=输出伤害（棱镜 1.5、磁暴 2.0、缩小 0.25）、16=生命上限（空军协议 1.25、
`HandicapPercent` 阶梯 0.9→0.01 递减）、7=射程（驻守 ×2）、17=视野（五个 `*VisionBonus` 全落这）、
21=移速（缩小 0.25）、22=射速（`RapidLaunch` 3.0、`CryoBeam` 冻到 0）、1=受伤倍率
（`TargetPainted` 1.5 = 被标记更痛、`ArmorUp` 0.25）、28=无敌标志（铁幕）。
29 号解不出来：五个临时技能都写 999.99、英雄写 3.0，没有能自证的判据，**不模拟**。

### 实现

- `tools/veteran_defs.py` → `assets/veteran.json`（`V` + 三条累计阈值，66 条）。
- `Veteran.java`：`value / need / worth` + 五个倍数常量。
- `TerrainRenderer`：`unitXp / unitRank / unitHpBase`；
  `applyDamage(idx, dmg, byTeam, src)` 新增 `src`，目标倒下时按 `V×等级` 记给开枪的那支；
  晋升时生命上限按 `unitHpBase × 1.25` 重算、**已受伤按绝对值保留**（否则残血会回满）；
  开火乘 `damageMul / rangeMul / 除 rofMul`，移动乘 `speedMul`。
- 徽记：血条上方 1/2/3 枚金色小块 = 老兵/精锐/英雄；满血未选中时只画徽记。
- 选择行加 `· 老兵`，框选汇总加「含 N 名已晋升」。
- 调试 `--ei vet N`；日志 `promote <类型> 新兵 -> 老兵 (xp 600, hp 160)`；
  另外把选择行本身也打进 logcat（`sel: …`），否则 adb 测试读不到那行字。

### 顺带修的一条：自动追击

`stepCombat` 原来只打**已在射程内**的目标，从不接近。投放的敌人落在 35 m 外就永远不交战
——这也是前几版只能靠指挥官技能制造击杀的原因（`--ei foes` 那几次全白等）。
现在自动索敌在四倍射程内选最近敌单位并追加路径点，追进射程再开火。

### 验证

```
veteran rows: 66
--ei vet 2 → veterancy: 5 units set to 老兵 (SovietAntiVehicleInfantry hp 100/100)
--ei vet 4 → veterancy: 5 units set to 英雄 (SovietAntiVehicleInfantry hp 125/125)
```

生命只在精锐起生效，所以老兵 100/100 不变、英雄 125/125 是 ×1.25——两行对上表。

真实战斗（苏军视角投放 10 名敌军，日本近战步兵迎战）：

```
shot JapanAntiInfantryInfantry -> SovietAntiVehicleInfantry dmg 300 at 0.0114
destroyed SovietAntiVehicleInfantry     ×4
promote JapanAntiInfantryInfantry 新兵 -> 老兵 (xp 600, hp 160)
```

算式核对：击杀者是日本步兵（V=150，老兵门槛 450），被杀的是苏军反坦克兵（V=300），
两杀 300+300=600 ≥ 450 → 老兵，`xp 600` 正是记录里的数，不是凑出来的。

选择行（长按拖框选中 1 个单位）：

```
sel: 选中 #1 防空部队 · 老兵 · HP 100/100 · HP 100 · $300 · 5s · 武器 Bomb · 伤害 200(cannon) 射程 0 …
```

`· 老兵` 这一节来自 `rankTag()`，和徽记同源。

**验证图**：`docs/v67_rank2.png` + `v67_rank2_pips.png`（一枚 = 老兵）、
`docs/v67_rank4.png` + `v67_rank4_pips.png`（三枚 = 英雄）、
`docs/v67_promote.png`（真实战斗晋升现场，满编血条 + 金徽）。

### 还没做的

- 29 号属性未解，英雄少一条效果。
- 经验只来自击杀：经验箱 `VeterancyCrate` 与「精兵学院」
  （`VETERANCYTECHSTRUCTURE`，`DESC` 明说让新兵出厂即老兵）都还没接。
- 建筑物不晋升（`ExperienceLevel_Structures*` 存在，但结构没有武器循环）。
- 地图预置单位点不中（老问题）：点选返回 `unit -1`，只能靠框选。

## V68 — 点选：拾取改成「打到身体」而不是「打到脚底」

V63 以来一直记着一条遗留：**地图预置的单位点不中**，点选返回 `unit -1`，
只能靠长按拖框选。这一版把它查清了，原因不是投影算错，而是**拾取点选的是脚底那一个像素**。

### 怎么查的

先把「附近有没有单位」变成可读的：`pickUnitAt` 加了未命中日志，打印最近候选的投影坐标、
视口尺寸、相机参数、模型号与尺寸。第一次点下去就得到了决定性的一行：

```
pick miss at 846,316 (vp 1826x1080): nearest 0 SovietAntiVehicleInfantry at 897,363 = 69 px
```

投影是对的（单位就站在 897,363），但手指点的是 846,316——**离脚底 69 px**，而
`TAP_RADIUS_PX` 是 44。人眼看的是**模型的身体**，模型是从脚底往上长的，所以按脚底量
必然差出半个身位。近距离机位下（`distance 0.12`）一个士兵在屏幕上高约 100 px，
点胸口就会差 70–80 px，全军覆没。

顺带排除两个似是而非的怀疑，记下来省得下次再查：

- **不是矩阵失效**。同一机位连点两次，`nearest` 的投影从 756,377 跳到 1170,404，
  看着像 `lastMvp` 陈旧，其实是**预置单位在自己绕圈走**（见下）。相机参数在日志里
  一模一样，位置变了就是单位动了。
- **不是视口错位**。adb 的屏幕坐标和视图坐标差 94 px（模拟器左侧有一条 94 px 的黑边，
  GL 表面从 x=94 起、宽 1826）。这是窗口 inset，不是 bug——量坐标时记得减掉它，
  否则会把 94 px 的系统偏移误当成按键偏移。

### 改法

1. `ModelPass` 在烘焙时多记一个 `modelTop[i]`（rest pose 的最高点，网格单位），
   新增 `topOf(model)`。
2. `pickUnitAt` 改成**点到线段的距离**：线段就是 (x, y, z) → (x, y + top×scale, z)，
   也就是这个模型从脚到头的那根竖轴。点身体任何一处距离都接近 0。
3. 横向容差跟着模型走：把模型半径投影成屏幕像素，取 0.9 倍与 44 px 的较大者，
   再压 140 px 封顶（否则点建筑旁的空气会被判成点建筑，移动命令就发不出去）。
4. 同一指尖下压着多个单位时，**离相机更近的赢**（比较投影后的 w）。

实测（`distance 0.12`，单位冻结）：

```
tap 856,450 -> unit 0            ← 头，离脚底 80 px，旧代码必失
pick miss at 856,400: nearest 0 … at 913,540 = 74 px   ← 头顶上方 36 px 的空气，正确落空
```

第二行同时说明容差没有被我放大成「点哪儿都算」：74 px > 44 px 的上限，落空。

### 顺带修掉的真问题：预置单位自己在绕圈

`setUnitsPatrol(!freeze)` 一直是**默认开**的：没有命令的单位会绕 `unitHome` 转圈
（`UNIT_PATROL_RADIUS`）。这在演示截图里好看，但（a）原版里没下令的单位是站着不动的，
（b）它让地图预置单位变成移动靶——上面那两次「同一机位投影差 380 px」就是它。

改成默认不动，`--ez patrol true` 才转圈。冻结前后各截一帧比对：单位原地不动，
只有待机动画在动。

### 验证

```
1) 点身体（995,515）
   tap 901,515 of 1826x1080 -> unit 0 (group 0)
   sel: 选中 #0 防空部队 · HP 100 · $300 · 5s · 武器 Bomb · 伤害 200(cannon) …
2) 再点 300 px 外的空地
   tap 1196,620 -> unit -1 (group 1)
   order: group 1 -> -0.205,0.319; unit 0 has 1 waypoints
3) 5 秒后再截：单位已经走到指定点，血条跟着走
```

**验证图**：`docs/v68_pick.png`（选中预置单位，血条出现在头顶）、
`docs/v68_pick_zoom.png`（放大）、`docs/v68_move.png`（接到移动命令后走位）。

### 还没做的

- 指尖下的**建筑**还没实测过横向容差（这张教程图只有 5 个步兵，没有建筑）。
- 框选与点选对「选中谁」的判定仍是两套：框选按包围盒中心是否落在矩形内，
  点选按屏幕距离。极端情况下二者会给出不同的组。

---

## V69 — 框选与点选并成一套判定

V68 的收尾清单里第二条：**框选与点选对「选中谁」是两套几何**。点选在 V68 已经改成
「到脚→头线段的距离」，框选却还停在更早的写法——只把单位**脚底那一个点**投到屏幕上，
看它落不落在矩形里。同一个矛盾又出现一次：玩家眼睛套住的是身体，判定用的是脚底。

### 症状

拖一个只套住上半身的框（`740,420 → 1006,600`），肉眼看上去框住了两个兵，结果是 0 个：

```
box select 150x65 -> 0 units (0 by body) nearest miss 0 … 9 px
```

`nearest miss … 9 px` 说明单位和框其实只差几个像素——不是框画错了，是**被测的那个点**
不在玩家以为的位置。近机位下一个兵高 100 px，脚底离框底 40 px 很常见，旧判定就整队漏掉。

### 改法：一个投影函数，两个手势共用

新增 `projectUnitFootprint(mvp, i, minHalfPx, base, top)`，返回像素半宽或 -1（在眼后）：

- `base` / `top`：脚底与模型顶部（`modelPass.topOf(model) × modelScale`）的屏幕投影；
- 半宽：模型半径投成像素取 0.9 倍，压 140 px 封顶（与点选同一条上限）。

`pickUnitAt` 与 `endBoxSelection` 都只调它，于是「指尖下的单位」和「框里的单位」在
定义上不可能再分叉。差别只在传进去的最小半宽：指尖要 44 px 的宽容差，框则跟着轮廓走
（传 0），否则拖一个小框会把框外 44 px 的单位也吸进来。

框的命中判定分两层：

1. 脚底点落在矩形内 —— 直接算中；
2. 否则看「脚→头竖轴 ± 半宽」这个屏幕包围盒是否与矩形相交 —— 只套住身体也算中，
   这正是玩家拖框时的本意。

第二层还会单独计数（日志里的 `M by body`），以及给出**最近未命中**的距离
（`nearest miss`）。框住了 0 个时额外 dump 附近单位真实的脚/头投影（最多 8 条），
下次怀疑「坐标系不对」时先看这几行，能立刻分清「框画错位置」和「判定写错」。

顺带把选择表的顺序也统一了：命中时就按相机深度插入排序，`selectedList[0]` 是离镜头
最近的单位——和点选「重叠时近者优先」同一条规则，也是攻击指令判断首发单位用的那个。

### 验证

```
box select begin 850,420
box select 130x80 -> 1 units (1 by body: body#0 防空部队 feet 913,540 half 65;)
sel: 选中 #0 防空部队 · HP 100/100 …
```

框底在 y=500，这个兵的**脚底在 540**（框外 40 px），身体在 438–540 之间，照样选中。

跨两个兵、一个整身一个只露上半身：

```
box select 220x198 -> 2 units (1 by body: body#2 防空部队 feet 846,793 half 36;)
sel: 框选 2 个：防空部队×2（总 HP 200）
```

框底 768，#2 的脚底 793 在框外 25 px，头 751 在框内 —— 只靠第二层命中。
随后点空地，两个兵一起走：

```
tap 406,300 -> unit -1 (group 2)
order: group 2 -> -0.324,-0.059; unit 1 has 1 waypoints
```

**验证图**：`docs/v69_box4_drag.png`（拖拽中：绿框套住两个兵，下面那个的腿在框外）、
`docs/v69_box4_drag_zoom.png`（放大）、`docs/v69_box4_after.png`（松手后两个都选中、
各有一条血条）、`docs/v69_box_drag.png` / `docs/v69_box_after.png`（单兵版：框底 500、
脚底 540，同样选中）。

### 还没做的

- 框选仍然**不分敌我**：框住敌方单位也会进选择列表。原版框选只选自己的部队，
  但当前点选敌方单位是「攻击指令」的入口，两套语义要统一得先有「选中 vs 锁定」的区分。
- 「近者优先」只在深度上做了，没有把**同深度的框选顺序**还原成拖拽顺序（原版按
  拖框扫过的先后建队列，这里的队列只用于编队，影响不大）。

---

## V70 — 选择归属：只能选自己的人

V69 的收尾清单第一条：**框选不分敌我**。查下去发现不止框选——渲染器里根本没有
「我是哪一边」这个概念，`selectable()` 只问「活的、有阵营」，于是：

- 点一下敌方坦克，它就进了选择列表，还能被你指挥走、替它开火；
- 框选把敌我一起收，`框选 9 个` 里混着 4 辆敌方车；
- 最糟的是 `--ei foes` 投放的敌人**自己把自己选中**（`spawnUnit` 里
  `unitSelected[old] = true`），开局第一帧选择里就坐着敌人。

### 改法：把「能被点到」和「能被选中」分开

```
pickable(i)    : 活的、阵营 >= 0        —— 指尖能碰到的一切
selectable(i)  : pickable 且属于本方      —— 能进选择列表的一切
```

`pickUnitAt` 用 `pickable`（敌方仍可被点，否则攻击指令没了入口），其余所有选择路径
（框选、小地图点选/拉框、双击同类、`setSingleSelection`）走 `selectable`。

敌方落点分两种，正是原版的两种语义：

- **已有选择时点敌人** → 攻击令（`order: 5 units attack AlliedAntiVehicleInfantry`），
  选择不变；
- **空选择时点敌人** → 只报身份，不进选择：
  `敌方 标枪兵 · HP 100 · $400 · 5s · 武器 Launcher …（不可选中，选中本方单位后点击即攻击）`。

### 「我是哪一边」怎么定

HUD 的 `Player.team()` 就是答案，**前提是那一边在地图上有东西**。单人图只发一支军队，
启动默认（盟军）经常和关卡不符（这张教程图全是苏军），那时就直接采纳地图的多数派：

```
map majority side 1 (5 of 5 sided instances)
player team 1 (hud 0, map majority 1) - the map ships no 盟军 units, so the map's side is yours
```

从侧栏长按切阵营后，只要那一边在地图上有单位，归属立刻跟着 HUD 走（`syncPlayerTeam()`
在每个手势入口做一次比对，`Player.team()` 没变就零开销）。`--es player soviet` 不再需要
额外接线——它本来就是改 `Player`。

顺带修好投放：新单位只有当它属于本方时才自动进选择，敌人空投不会混进你的编队。

### 验证

```
box select 370x450 -> 5 units (0 by body), 4 enemy left alone
sel: 框选 5 个：防空部队×5（总 HP 500）        ← 框里 9 个，只收本方的 5 个
tap 906,475 -> enemy 8 AlliedAntiVehicleInfantry (team 0), not selectable   ← 空选择时
tap 906,475 -> unit 8 (group 5) / order: 5 units attack …                    ← 有选择时
```

**验证图**：`docs/v70_box_drag.png` / `_zoom`（绿框罩住 9 个，敌方蓝色单位不在其中）、
`docs/v70_box_after.png` / `_zoom`（松手后只有 5 个本方单位带血条）、
`docs/v70_enemy.png`（空选择点敌方：顶部只报身份）。

### 还没做的

- HUD 与地图阵营不一致时，侧栏协议条仍是 HUD 那套（采纳地图阵营没有回写 `Player`，
  需要一次 HUD 重建）。
- 顶部信息条与模拟器的 FPS 悬浮窗（外部窗口）位置重叠，左半截被遮住——应用侧只能
  把信息行挪开，不在这一版处理。
- 选择只有"当前组"，还没有原版的编队编号（Ctrl+1..9）。

---

## V71 — 阵营判定回写 HUD：归属和侧栏必须说同一支军队

V70 的收尾第一条：采纳地图阵营只改了渲染器的 `playerTeam`，`Player` 没动，于是
**选择按苏军算、侧栏按盟军画**——协议条是盟军的 5 格树、阵营徽章是盟军、连造价权限
都读盟军。命令的是苏军，看到的是盟军，这是 V70 留下的半截工程。

### 改法：一次判定，两处落地

`resolvePlayerTeam()` 算出 `resolved` 后不再只写字段：

```
Player.setSide(SIDES[resolved])      ← 归属写回唯一的真源
lastHudTeam = resolved               ← 这次写回不算"玩家改的"
SideAdoptListener.onSideAdopted(...) ← GL 线程通知，Activity 转到 UI 线程重建
```

中间那行是关键：写回会改 `Player.team()`，而 `syncPlayerTeam()` 正是拿它和
`lastHudTeam` 比对来决定要不要重算。不更新 `lastHudTeam`，自己写的值会被当成
「玩家刚切了阵营」，每个手势都重算一遍。

Activity 侧不做线程假设：监听器从 GL 线程来，`hud.post` 转到 UI 线程，若侧栏
（`abilityBar` / `buildBar`）还没建好就 100ms 后重试——第一帧可能在 `onCreate`
结束之前就把归属解出来了。

`BuildBar.adoptSide(id,label)` 换页签皮肤：打开的商店页、阵营小圆点、货架一起换。
这时玩家还没浏览过任何页，跟着走才是对的；之后想翻另外两页，沙盒的自由照旧保留。

### 验证

默认启动（HUD=盟军）在这张全苏军的教程图上：

```
map majority side 1 (5 of 5 sided instances)
player team 1 (hud 0, map majority 1) - the map ships no 盟军 units, so the map's side is yours
side adopted from map: soviet (team 1), sidebar rebuilt
hud adopted 苏联 (team 1)
```

侧栏随之变成苏军：表头 `协议 5/6`（苏军树 6 格，盟军是 5 格）、打开的页是「苏联」、
红点落在苏联上（`docs/v71_default.png`，裁剪对比 `docs/v71_tabs_zoom.png`）。

反向也测了：长按「盟军」页签 → `sel: 玩家阵营：盟军`，红点跟着变蓝移到盟军；下一次
触摸触发重算，被拉回苏军：

```
side adopted from map: soviet (team 1), sidebar rebuilt
sel: 阵营：苏联（按地图判定）
hud adopted 苏联 (team 1)
```

`--es player japan` 走同一条路（`the map ships no 帝国 units` → 采纳苏军）；
`--es player soviet` 则一行采纳日志都没有（`player team 1 (hud 1, map majority 1)`）。

### 代价

> V72 推翻了这条：阵营本来就是「开局设定」，不该在手势里重算。下面的现象保留为历史记录，
> 现行行为见下一节。

长按切到**地图上没有的阵营**，下一次触摸就会被拉回来。这是「归属与侧栏同名」的必然
结果，也是 V70 已经定下的规则：单人图只发一支军队，HUD 报另一支只会让玩家按着
不存在的兵种打。日志会写明原因（`the map ships no … units`），侧栏也会退回。

**验证图**：`docs/v71_default.png`（默认启动即苏军侧栏）、`docs/v71_tabs_zoom.png`
（协议 5/6 + 苏联页签 + 红点）、`docs/v71_allied_tab.png`（长按盟军后的瞬间，
红点变蓝）、`docs/v71_revert.png`（下一次触摸后自动退回苏联）。

### 还没做的

- 顶部信息条与模拟器 FPS 悬浮窗重叠，采纳提示左半截被遮住（应用侧只能挪信息行）。
- 编队编号（Ctrl+1..9）仍然没有，选择只有「当前组」。
- 建筑横向容差未实测、经验箱/精兵学院未接、29 号属性未解、帝国「伏击」图标、
  侧栏大边框贴图。

---

## V72 — 阵营是开局设定，不是每次点击都要重算的东西

审阅时的一句反问把 V70/V71 的整个前提推翻了：

> 红警的阵营默认不是已经在创建房间的时候选好了吗？

对。零售版**从不猜阵营**：遭遇战/联机在进房时选（大厅里那个下拉），战役关卡则由关卡
本身给定（任务里你打的就是那支军队，不能换）。「我是哪一边」是**开局输入**，不是需要
从地图内容反推的结论。

而 V70/V71 恰恰把它做成了推断：`syncPlayerTeam()` 挂在点选、框选、小地图拉框、双击
同类四个手势入口上，每次都比对 `Player.team()` 再算一遍。后果有两个：

- 玩家在侧栏长按选了阵营，**下一次触摸就被地图推翻**（V71 里我把它写成了「代价」，
  其实那是 bug）；
- 每个手势多一次全表扫描（`countOnMap`），纯属白做。

### 改法：设定优先，且只解一次

```
pinPlayerTeam(team)      ← 设定：--es player，或侧栏长按
sidePinned = true        ← 从此地图说什么都不算数
resolvePlayerTeam()      ← 开局（votePlayerTeam 之后）跑一次
    resolved = sidePinned ? hud : (hud 在图上 ? hud : 地图多数派)
```

没有设定时才是「战役语义」：关卡发哪支军队，你就指挥哪支——因为本移植版没有大厅，
默认盟军纯属武断，让它在全苏军的图上成立只会得到一个空的选择列表。采纳仍然写回
`Player` 并通知 HUD（V71 的成果保留）。

`syncPlayerTeam()` 连同 `lastHudTeam` 整个删掉。换阵营只剩一个入口：显式调用
`pinPlayerTeam()`。

### 顺带修的一个线程问题

`pinPlayerTeam` 从 UI 线程来（长按、启动参数），而选择数组 `unitSelected` /
`selectedCount` 是渲染线程在读的。原来直接在 UI 线程 `clearUnitSelection()` 会撕帧。
改成置一个 `volatile dropSelection`，由 `onDrawFrame` 开头消费：

```
selection dropped (2 units): side changed
```

换阵营不清理选区的话更糟：旧的苏军单位会顶着「已选中」继续听命令，而它们对新阵营
而言已经算敌人了。

### 实测

无设定（默认盟军）在这张全苏军教程图上——沿用关卡军队：

```
map majority side 1 (5 of 5 sided instances)
player team 1 (adopted from the map, hud 0, map majority 1)
side adopted from map: soviet (team 1), sidebar rebuilt
```

明确选盟军（`--es player allied`）：**保持盟军**，并直说没有兵可用：

```
player team 0 pinned (0 units of that side on the map) - nothing will be selectable until the map has some
player team 0 (pinned, hud 0, map majority 1)
```

侧栏是盟军树（`协议 5/5`），点单位不再报「敌方」而是直接没得选——这就是「你选了一支
这关没有的军队」应有的样子。

长按换阵营**不再被推翻**（V71 的「代价」消失）：

```
player team 0 pinned (0 units of that side on the map) - ...
selection dropped (2 units): side changed
player team 1 pinned (5 units of that side on the map)      ← 长按回苏联
box select 220x198 -> 2 units (1 by body: ...)              ← 立刻又能框选
```

`--es player auto` 是显式的「不指定」，交给关卡决定（等价于不带参数）。

**验证图**：`docs/v72_pinned_allied.png`（明确选盟军后侧栏就是盟军，`协议 5/5`）、
`docs/v72_longpress.png`（局中长按改阵营，之后触摸不再弹回）、
`docs/v72_sel_before.png` / `docs/v72_sel_after.png` / `_zoom`（换阵营前 2 个选中 →
换后清空）。

### 还没做的

- 还没有真正的大厅（选阵营、对手、地图）。`--es player` 是它的占位；真做的时候
  `pinPlayerTeam` 就是大厅「开始」按钮要调的那个函数。
- 顶部信息条与模拟器 FPS 悬浮窗重叠；编队编号（Ctrl+1..9）；建筑横向容差；
  经验箱/精兵学院；29 号属性；帝国「伏击」图标；侧栏大边框贴图。

---

## V73 — 大厅：把「开局设定」做成一个真界面

V72 让阵营变成「开局设定」，但那个设定只存在于一个启动参数里。这一版把它做成零售版
进房那一步：`MatchSetupActivity`，现在也是应用的启动页。

### 屏幕上有什么

- **你的阵营**：三张卡片（盟军 / 苏联 / 帝国），选中态用亮字 + 阵营色底条，和建造页签
  是同一套语言。战役模式下三张卡整体压暗，点它会说明「由地图决定，切到遭遇战才可选」
  —— 不是藏起来，而是让你看见这关给你的是哪支军队。
- **地图**：滚动列表，每行是「显示名 / 阵营 · 归档 · 体积 · 模型包」。
- **底部**：战役 / 遭遇战切换、当前选择一句话、`开 战`、以及通往旧开发者面板的入口。

### 地图从哪来（没有硬编码）

扫应用外部目录里所有含 `.map` 条目的 `*.big`，避开 `Terrain.big` / `English.big` 这类
明确不是地图的包；模型包按名字配对（`cannes.big` → `cannes.pak`，`MapsTutorial.big` 的
教程关 → `tutorial.pak`），配不上时退回最大的非动画包；`Terrain.big` 与 `gamedata.txt`
存在就带上。扫描在后台线程跑：光是 `Terrain.big` 的索引就有一百多兆要走过去。

结果比预想的多——这台设备上是 **8 张图**：

```
match map 教程 · 操作训练  <- MapsTutorial.big!…/tutorial_controls_smith.map  hint -1 pack tutorial.pak
match map 教程 · 高级操作  <- …tutorial_advanced_smith.map
match map 教程 · AI 指挥官 <- …tutorial_aicommander_smith.map
match map 教程 · 基地建造  <- …tutorial_basebuilding_smith.map
match map 教程 · 协议      <- …tutorial_protocols_smith.map
match map 教程 · 单位操作  <- …tutorial_unitfunctions_smith.map
match map 盟军 02 · 戛纳   <- cannes.big!…/camp_a02_cannes_smith.map  hint 0 pack cannes.pak
match map 苏联 01 · 列宁格勒运河 <- s01.big!…/camp_s01_leningradcanals_rao.map hint 1 pack s01.pak
```

即：`MapsTutorial.big` 里除了操作训练，还有五张教程图此前从未被这版加载过；`cannes.big`
与 `s01.big` 各是一张战役图。

### 阵营怎么定

- **战役**：`camp_a##` / `camp_s##` / `camp_j##` 就是关卡自己的阵营（这是包的目录命名，
  目前只在三张图上验证过），读出来直接 `pinPlayerTeam`，选择器锁住。
- **遭遇战**：你点谁就是谁，同样 `pinPlayerTeam`。
- 两者都会写进 `SharedPreferences`，下次进来还是这套。

### 实测

大厅里选「教程 · 操作训练」+ 遭遇战 + 帝国：

```
match start: skirmish, 教程 · 操作训练 side japan (hint -1), pack tutorial.pak, terrain Terrain.big
player team 2 pinned (map not loaded yet)
player team 2 (pinned, hud 2, map majority 1)
```

进战场后侧栏是帝国的协议条（`协议 5/5`、`需超能波` / `需虫巢`）、商店是帝国页，
`docs/v73_japan.png`。

战役模式选「盟军 02 · 戛纳」——**这张图是这版第一次跑起来**：

```
match start: campaign, 盟军 02 · 戛纳 side allied (hint 0), pack cannes.pak, terrain Terrain.big
native terrain 585x635 chunks=25 textures=45 elev=0..6349
GLES terrain 585x635 heights=371475 rgba=1485900 atlas=16777216 uv=5760 objects=7729 env=13
unit pass: 106 of 3553 instances can travel
combat: 163 of 3553 instances armed
map majority side 1 (169 of 195 sided instances)
player team 0 (pinned, hud 0, map majority 1)   ← 地图上多数是苏军，但战役说你是盟军
```

海岸城市、建筑、双方部队都在，小地图有红蓝点（`docs/v73_cannes.png`）。注意最后两行：
**地图多数派是苏军，玩家仍然是盟军**——这正是 V72 的规则在战役图上的样子，也是这张图
能跑起来却不会把你变成苏军的原因。

顺带修了开局前那条会误报的日志：地图还没装配时 `pinPlayerTeam` 打的是
`(map not loaded yet)`，而不是「0 个单位」，避免把「还没加载」读成「一支空军队」。

**验证图**：`docs/v73_lobby3.png`（大厅：中文地图名、选中行自动滚到可见处）、
`docs/v73_japan.png`（大厅选帝国 → 战场侧栏就是帝国）、
`docs/v73_cannes.png`（战役图戛纳首次运行，阵营按关卡固定为盟军）。

### 补测：模型包选错会让整支部队走不动

大厅点开「苏联 01 · 列宁格勒运河」时，第一版配对选了 `s01.pak`：

```
match start: campaign, 苏联 01 · 列宁格勒运河 side soviet (hint 1), pack s01.pak
unit pass: 0 of 188 instances can travel        ← 一个都走不了
```

`s01.pak` 是**没有动画通道**的老包；`s01_anim.pak` 是 `tools/anim_pack.py` 把 clip 贴回去
重建的同一份包，属于**超集**而不是补充包。旧逻辑为了避开「纯动画补充包」把 `_anim`
后缀一刀切排除，结果正好选中了不能走的那一份。改成：同名前缀下 `_anim` 优先。

```
match start: … pack s01_anim.pak
unit pass: 111 of 2126 instances can travel     ← 2126 个实例能对上一个带 clip 的模型
GLES terrain 410x410 … objects=4605
combat: 159 of 2126 instances armed
```

列宁格勒这张图也在跑：苏军围墙、厂房、雪地地形、小地图、`协议 6/6`（`docs/v73_s01.png`）。
注意这一张的多数派是**帝国**（147/173）——这正是「地图多数派」只能当兜底、不能当规则的
例子：多军队地图上它只是噪声，战役关卡的阵营必须由关卡给。

到这一版为止，大厅里有三张图各自验证过一遍：操作训练（遭遇战 · 帝国）、戛纳（战役 · 盟军）、
列宁格勒运河（战役 · 苏联）。

### 还没做的

- 真正的大厅还差「对手 / 难度 / 开局资金 / 地图缩略图」，现在只有阵营与地图。
- 地图列表是「目录里有什么就用什么」，没有安装/校验步骤；`cannes.pak` 与 `s01.pak`
  是否覆盖各自关卡的全部单位还没逐个核对。
- 教程图只验证了操作训练；另外五张能否完整跑（各自需要的模型/触发器）未测。
- 战场里没有「返回大厅」按钮，只有系统返回键。
- 旧账：顶部信息条被 FPS 悬浮窗遮、编队编号、建筑横向容差、经验箱/精兵学院、
  29 号属性、帝国「伏击」图标、侧栏大边框贴图。

---

## V74 — 房间设置：把「开战设置」补成真房间

V73 的大厅只有阵营和地图，等于零售版进房界面的三分之一。这一版按游戏自己的文本
（`gamestrings.csf` 里的 `参战者 / 队伍 / 颜色 / AI挑战性 / 初始资源 / 游戏速度 /
超级武器 / 胜利条件`）把房间补齐，并且每一条都必须真的作用到战场上：能显示的开关
才留，做不到的宁可不放。

### 房间里有什么

- **参战者**：六个座位。1 号永远是你，其余是「电脑 N」或空位。每个电脑带
  阵营 / 难度 / 队伍三列，本轮设置的正是零售主机逐座位能改的那三项。
  点座位上的标签就地循环（阵营 → 难度 → 队伍），不再开第二个编辑面板：
  一台 640×360dp 的横屏塞不下两份状态，而隐藏面板正是「看着是一回事、开战是
  另一回事」的来源。
- **战斗规则**：初始资源 5000 / 1 万 / 2 万 / 4 万；游戏速度 慢 / 正常 / 快 / 极快；
  超级武器 开 / 关。
- **战役 / 遭遇战**：战役只留你一个座位，阵营由关卡（`camp_a/s/j##`）决定，
  地图列表只显示有关卡的图；遭遇战才让主机搭阵容。
- **底部**：当前房间一句话摘要 + 校验失败的原因（没地图 / 没电脑 / 电脑全在自己队里）。

### 规则怎么落到战场上

| 设置 | 落地方式 | 日志证据 |
| --- | --- | --- |
| 初始资源 | `Economy.set()`，并 `Rank.set(0)`（RA3 军衔是每局重新挣的） | `match credits 40000, rank reset` |
| 游戏速度 | `TerrainRenderer.setTimeScale()`，乘在帧 dt 上：移动、采矿、冷却、动作同步变快 | `time scale 1.5` |
| 超级武器 | 建造表过滤 `*superweapon*`，四格受超级武器门禁的协议显示「禁用」并拒绝施放 | `build list soviet: 39 rows (superweapons hidden)`，`协议 6/6` 下两格「禁用」 |
| 难度 | 敌军伤害倍率 0.75 / 1.0 / 1.25 / 1.5；开局小队人数 2/3/4/5 | `enemy damage x1.0` |
| 阵容 | 每个电脑座位投一支该阵营小队（步兵），按环摆放 | `opponents: 6 units in 2 squads (japan:3, allied:3)` |
| 队伍 | 同队阵营不再互相开火，唯一的敌对判定 `hostile(a,b)` | `teams: 1,1,2` |

`hostile()` 是这一版新加的单一判定点：战斗索敌、溅射、辐射场、冻结/瘫痪类技能、
点击下令全部走它，所以「队伍」不是某个地方记得检查、另一个地方忘了的装饰。

### 三个真 bug

1. **房间记不住**。V73 只在 `onPause` 写盘，而 `force-stop` 和覆盖安装都不触发
   pause——重开永远回到旧房间。改成每次 `refresh()` 落盘（扫描完成前不写，
   免得把「记住的地图」覆盖成空）。重开日志：
   `room restored: {"campaign":false,"credits":3,"speed":3,"sw":false,...}`
2. **超级武器开关取反**。写成了 `!campaign || superweapons`，遭遇战永远「开」。
   界面显示「关」、开战日志却是 `superweapons on`，两个真值打脸才抓出来。
   现在 `campaign || superweapons`，并保留一行 `startMatch state:` 打印原始值，
   下次这类错不用靠猜。
3. **随机对手抽到自己的阵营**。这个引擎的归属是按阵营的，同阵营的电脑不会开火，
   等于一个不打的「对手」。现在：电脑阵营循环跳过玩家阵营；「随机」优先分发
   没人用的阵营；万一还是撞上（旧存档、玩家也是随机）就改判并写日志。

顺带修掉两处口径不一致：战役不再继承遭遇战的资金/速度/超武（固定 1 万 / 正常 /
开，难度才是战役唯一的旋钮）；「2 名对手」改成「2 台电脑」——同队电脑是队友，
不是对手。全队同盟时开战按钮会拒绝：`电脑都在你的队伍里，至少要有一个敌对队伍`。

### 两个诚实缺席的开关

- **颜色**：模型是按阵营烘焙的贴图，实例数据只有 model/x/y/z/yaw 五个分量，
  没有逐实例染色通道。做一个只改大厅色块的「颜色」等于骗人。
- **胜利条件**：战场还没有胜负仲裁（判定谁输、弹结算），现在放这个下拉框只会
  是装饰。

两者连同做法写在上面，等引擎有了对应能力再补。

### 实测（1080×1920 / density 480，横屏）

```
match start: skirmish, 苏联 01 · 列宁格勒运河 side soviet (hint 1), pack s01_anim.pak;
  seats 3, ai 2, credits 40000, speed x1.50, superweapons off, teams 0,1,1, ai damage x1.00
match credits 40000, rank reset
time scale 1.5
match rules: speed x1.5, superweapons off, ai damage x1.00
build list soviet: 39 rows (superweapons hidden)      ← 开启时是 41 行
opponents: 6 units in 2 squads (japan:3, allied:3) around -0.037,-0.022 (own structure)
```

战役（戛纳，直接从大厅开局）：

```
match start: campaign, 盟军 02 · 戛纳 side allied (hint 0); seats 1, ai 0,
  credits 10000, speed x1.00, superweapons on, teams 0,1,2, ai damage x1.00
player team 0 (pinned, hud 0, map majority 1)     ← 地图多数派是苏军，关卡说是盟军
```

**验证图**：`docs/v74_lobby_room.png`（六座 + 规则齐全的遭遇战房间）、
`docs/v74_same_team_block.png`（全同盟被拒）、
`docs/v74_battle_sw_off2.png`（超武关：资金 40000、建造表 39 行）、
`docs/v74_sw_disabled_rank6.png`（满级下两格协议「禁用」）、
`docs/v74_campaign.png`（战役只留一个座位、地图只剩关卡图）。

### 还没做的

- 地图缩略图还没有；地图人数上限未知（`.map` 的出生点没有解出来），所以座位上限
  固定 6，暂不按地图校验。
- 颜色、胜利条件（见上）。
- 电脑对手是一支开局小队，不是会造基地、会扩张的 AI。
- 战场仍没有「返回大厅」按钮，只有系统返回键。

---

## V75 — 颜色与胜利条件：把房间最后两项补齐

V74 把房间补到只剩两项，并把它们写成「做不到」：颜色需要逐实例染色通道，
胜利条件需要胜负仲裁。这一版把这两项引擎能力做出来，房间因此没有装饰开关了。

### 颜色：色相替换，不是调色板上的色块

模型贴图的阵营色是烘进贴图的，实例数据只有 model/x/y/z/yaw 五个分量。要真的换色
只有两条路：解包重烘每张贴图（不可行），或在片元着色器里改。选了后者，但第一版
做错了：

- **第一版（错）**：把「所选色 ÷ 阵营色」当作乘数直接乘上去。蓝底贴图 × (2.5, 0.49,
  0.26) 的结果是红通道普遍溢出到 1.0，单位变成一块平红——`docs/v75_red.png` 里
  车辆只剩轮廓，装甲板的明暗全没了。原因是乘法只能减光不能加光，一旦某通道乘数
  > 1 就被削平。
- **第二版（对）**：把比值归一化到最强通道 = 1.0（不裁切），再用亮度增益把损失的
  光补回来：`base *= ratio; base *= clamp(before/after, 0.5, 2.4)`。贴图的相对明暗
  原样保留，色相整体移动——`docs/v75_red3.png` 里能同时看到红色与装甲板细节。

着色器开关是「uPass 全 0 = 不换色」，所以没选颜色的战斗完全不受影响。

关于「逐座位颜色」：零售版每个座位可选一色，本引擎一个阵营就是一支军队
（`unitTeam` 只有 0/1/2，同阵营无法敌对），所以颜色属于玩家自己一方，而不是某个
座位。这一点写在 README 与大厅注释里，不假装支持。

### 胜利条件：三种，能判定的才放

`gamestrings.csf` 只有 `APT:VICTORYCONDITION 胜利条件` 这个标签，没有选项名，所以
三项是按这个引擎能真正判定的能力定的：**摧毁基地**（敌方建筑清零）、**全歼**（敌方
部队与建筑都清零）、**斩首**（敌方建造厂清零，`*constructionyard` 或 `sovietcrane`）。

判定每 0.5 秒跑一次（开局 6 秒宽限，等模型装配与刷兵安定），统计口径是
`GameData.isStructure()`——它同时排除了建筑自带的尸骸/碎片/涡轮/core 壳，
否则一栋楼被炸平后「废墟」会让它看起来还活着，反过来也一样。这个判定与
`Power.of()` 共用一套规则（后者改为调用前者），电网和胜负不会给出两种答案。

四个必须想清楚的地方：

1. **不存在的阵营不是敌人**。戛纳这张图只有盟军与苏军，帝国 0 个实例。第一版把
   帝国也算作「还活着的敌人」，于是把苏军全清之后依然不判胜——实测
   `match over` 一行根本没出现。现在每个阵营在装图时先记一次「在场」
   （`seedPresence`，日志 `present on the map: allied S+U, soviet S+U, japan -`），
   从没在场的阵营直接不参与判定。
2. **判定目标不存在时退回部队**。遭遇战里电脑只有一支开局小队、没有建筑，
   「摧毁基地」按字面永远判不出来；战役里玩家可能一栋楼都没有。所以某一方历史上
   从没有过该类目标时，改判它的部队。这也是「摧毁基地」能结束一场对小队战斗的原因。
3. **队伍要算数**。同队的两个阵营是一支力量，只有全队被打光才算输——`factionTeam`
   就是大厅「队伍」下发的那张表。
4. **判完就停火**。`stepCombat` 在 `matchResult != 0` 时直接返回，避免结算卡已经
   弹出来而底下还在互相开火。

结算卡：胜利/失败、原因、用时、歼敌，两个出口（返回大厅 / 留在战场）；战场右上角
另加常驻「大厅」按钮。直接开战场（调试入口）时 `isTaskRoot()` 为真，会先拉起大厅
再 finish，不会掉回桌面。

### 实测

```
match start: skirmish, 盟军 02 · 戛纳 side allied (hint 0), pack cannes.pak; seats 3, ai 2,
  credits 40000, speed x1.50, superweapons off, teams 1,1,1, ai damage x1.00,
  victory 全歼敌军, colour 红
victory condition: 全歼 (index 1)
house tint: side 0 drawn in 0.86,0.26,0.22 (ratios 1.00,0.19,0.10)
present on the map: allied S+U, soviet S+U, japan -
```

胜负两条路径（`--ei wipe <team+1>` 是这一版加的调试钩子：整侧清场，否则要打满一局
才能看到结算）：

```
--ei victory 0 --ei wipe 2  →  debug wipe: 169 instances of side 1 removed
   match over: victory after 6 s (摧毁基地, no hostile side left);
   buildings/units allied 14/12, soviet 0/0, japan 0/0
   result card: victory - 所有敌方部队已被消灭

--ei victory 1 --ei wipe 1  →  debug wipe: 26 instances of side 0 removed
   match over: defeat after 6 s (全歼, player's team wiped out);
   buildings/units allied 0/0, soviet 46/123, japan 0/0
   result card: defeat - 你的部队已被消灭
```

**验证图**：`docs/v75_lobby.png` / `v75_lobby_red.png`（房间五行规则 + 六色，
裁定行随选择变化）、`v75_blue.png` 与 `v75_red.png` / `v75_red3.png`（同一机位、
同一帧的换色对比，后者是修正后的版本）、`v75_victory.png`、`v75_defeat.png`、
`v75_back_lobby.png`（从结算卡回大厅，房间状态原样恢复）。

### 还没做的

- 逐座位颜色（引擎限制，见上）。
- 战役的关卡目标：`camp_*` 自带脚本目标，本移植不跑脚本，所以战役用「摧毁基地」。
- 大厅里的地图缩略图、会造基地扩张的电脑 AI。
- 结算只有胜负与歼敌；零售版还有建造/击杀/损失明细与评分。

---

## V76 — 编队编号：九个真的能召回、会报损失的槽

原版的编队是 Ctrl+1..9 存、1..9 取。手机上没有修饰键、也没有战中数字排，所以两条
命令压到一块铜牌上：**点空编号＝把当前选中存进去，点已有编号＝召回，长按＝覆盖**。
这样一条规则就够用，不用教玩家"什么时候是存、什么时候是取"。

### 存的是实例号，不是"当时的活人"

这是这一版唯一需要想清楚的地方。第一版存的是「过滤掉死人之后的下标表」，看起来很
干净，但召回时就答不出两个问题：这个编队原本几个人？死的是谁？

所以编队存**写入那一刻的实例号**，召回时逐个重新验（`groupMemberAlive`：没死、有血、
还属于玩家这一侧）。这样做成立的前提是**死掉的单位不从数组里剔除**——实例号是选择
表、巡逻起点、路径队列的索引，剔一个就要全部重排，所以死亡的实例只是被挪到地形
以下。索引在死亡之后依然有效，重验才有意义。

于是三种情况都有话说：

- 5 个里死 2 个 → `编队 2：3 个单位（损失 2）`，相机仍然跳到剩下那 3 个的重心；
- 全灭 → `编队 2：已全灭`，顺手把这个编队丢掉，下次按就是空槽；
- 板上的第二个数字是**活人数**（2Hz 轮询），全灭时显示暗红的 `0`——这是玩家唯一
  能看到"我存的这支队伍没了"的地方，比一个空槽诚实。

### 尺寸与归属

九块牌横排在屏幕底边正中：那是左右两块悬浮 HUD 之间唯一没人用的地方。牌宽按
`clamp(20, 30, (屏宽 - 右栏 - 左右盘 - 24) / 9)` 算，640dp 屏出 30dp 的牌，
480dp 窄屏自动落到 22dp，九块仍然排得下——固定 30dp 在窄屏上会压到建造栏。

编队属于**玩家指挥的那支军队**，所以战场里长按建造栏换阵营时会整组清空
（`clearGroups`），否则 3 号键能召回一支已经不归你管的部队。

首次进战场会弹一次说明（`ui.grouphint`，只弹一次），之后不再打扰。

### 实测

真手势走通全程（点小地图上的点选人 → 点编号存 → 再点召回）：

```
minimap tap selects 3 (SovietAntiVehicleInfantry)
sel: 选中 #3 防空部队 · HP 100/100 …
group 1 <- 1 units · 防空部队×1
group 1 -> 1/1 units · 防空部队×1
select all of type SovietAntiVehicleInfantry -> 5
group 2 <- 5 units · 防空部队×5          ← 长按（input swipe 同点 800ms）
```

损失与全灭两条分支（战役「戛纳」，把矿石精炼厂存进 2 号，等基地被打平）：

```
group 2 <- 1 units · 矿石精炼厂×1
match over: defeat after 37 s (摧毁基地, player's team wiped out); allied 0/4, soviet 46/119
板上的 2 号显示 2 / 0（暗红），见 docs/v76_wiped_zoom.png
group 2 wiped, bank dropped
sel: 编队 2：已全灭
```

**验证图**：`docs/v76_strip.png`（九块空牌与 HUD 的位置关系）、`v76_groups.png` /
`v76_groups_zoom.png`（1 号存 1 人、2 号存 5 人后的高亮与计数）、`v76_wiped_zoom.png`
（全灭后的 0）、`v76_hint.png`（首次进战场的一次性说明）、`v76_tally.png`（结算卡
的两行战损）。

### 顺带：结算卡补上战损

V75 的结算只有胜负、用时与歼敌三项。现在多两行——开局多少、现在剩多少、损失/歼灭
多少，建筑与部队分开：

```
我方 建筑 0/14 · 部队 4/12 · 损失 建筑 14 部队 8
敌方 建筑 46/46 · 部队 119/123 · 歼灭 建筑 0 部队 4
```

「开局」是把装图时那次普查（`seedPresence`）的数存下来，而不是从零累加：这个移植
还没有会自己造东西的一方，从零算会把地图自带的一砖一瓦都记成"损失"。真造出来的
建筑只会让"损失"出现负数，所以两侧都夹到 0——宁可少报，不能让卡片上出现负数。
见 `docs/v76_tally.png`。

### 测试方法上的两个坑

- **`input tap` 的坐标是图像像素**，而看截图时人眼读的是缩放宽到 1080 的预览：
  预览 (648, 372) 对应文件 (1152, 661)，差 1.78 倍。按预览坐标点了一整轮，
  全部落在别处——表现是"点了没反应"，很容易误判成功能没接上。
- **结算卡的遮罩吞掉所有点击**（`scrim.setClickable(true)`，故意的）。战斗结束
  之后再点小地图、点编队都不会有反应，要先点「留在战场」才回到可操作战场。

### 还没做的

- 部分损失那条分支（`损失 N`）只有代码路径，没有可复现的实测——需要一个"死一部分
  而不是全死"的编队，现在只能靠真打一局撞。
- 编队不能跨局保存（原版也不保存），战场重开即清空。

## V77 — 大厅：每张地图给一张自己的脸

大厅里一直只有一行行**名字**。名字能告诉你去哪儿打，不能告诉你那是运河还是广场，
而选图的全部意义就在于"这一局长什么样"。这一版把地图自己的俯视图放到房间里。

### 图从哪来：解析器早就算好了，只是没人要

`parse_terrain` 除了高度与贴图图集，还会逐格算一张**带光照的预览**（
`TerrainData::rgba`：按混合格取贴图平均色，再乘 `0.76 + 0.32·高度 + 坡向`）。
战场从来不用它——战场画的是真地形——所以它一直是一份算完就扔的副产品。

大厅要的正是它。做法是现成的 JNI：`nativeTerrainSize` + `nativeTerrainPixels`，
拿到 RGBA 后压成 320px 长边的位图。实测解析耗时 **95–180 ms**（410² 的列宁格勒
95 ms、585×635 的戛纳 180 ms），比预想的一两秒低一个数量级——纹理图集是地图
自己内嵌的，不需要读 Terrain.big 里那堆 TGA。

代价是**内存**：全分辨率 RGBA + 图集有好几 MB。所以拿完立刻
`nativeTerrainRelease()`，只留缩下来的小图；缓存两层——内存 LruCache（6 张）给
这一次会话里来回点，磁盘 PNG（`cache/mapthumb/v1-<hash>.png`，117 KB）给下一次
启动。日志里第二次进房就是 `from cache 295x320`。

### 一个全局变量，两个线程

C++ 里地形只有一份缓存（`g_terrain`），命中条件是 `big|entry|terrain` 三元组。
大厅在主线程之外解析缩略图，战场在 `ra3-terrain-decode` 线程解析真地形，两者
**会同时写同一个全局**。所以 `NativeBridge` 加了一个 `TERRAIN_LOCK`，两边凡是碰
地形接口（含 release）都先拿锁。代价是开战时最多多等一次缩略图的时间，收益是
不会出现"战场读到一半被换掉的地形"。

### 比例：方形牌 + FIT，不是 16:9 + 裁剪

第一版是 84×47dp 的 16:9 牌 + `CENTER_CROP`，看着"像缩略图"，但 RTS 地图是方的：
585×635 的戛纳被上下裁掉，看得见的只剩中间一条，而这恰恰是玩家最不需要的部分。
改成 **50×50dp 方牌 + `FIT_CENTER`**：整张图都在，方图几乎填满，长条图留两条暗边
——暗边比裁掉的陆地诚实。

### 顺手把右侧栏从"挤爆"里救出来

加图之前先量了一遍：右侧栏在遭遇战下**只能显示一行地图**。原因不是缩略图，是
规则区五条各占一行（`chipRow` 40dp 标签 + 21dp 药丸 × 5 = 105dp），把
`weight=1` 的地图列表压到 20dp。这一版把三件事一起改：

1. **规则两列**：`ruleBlock` 把"标签 + 药丸"做成半个宽度的块，
   `addRuleRow` 两个一行——资源+超武、速度+胜利、颜色独占一行。五行变三行，
   省 45dp，而每个块都自带标签，可读性没有损失。
2. **地图改两列牌**：`mapChip` 只写名字，两列排。八张图四行就全在屏上，
   原来两行一条目只能看见一条半。文件名/大小/模型包从条目里撤掉——它们是
   机房的账，不是玩家的账，唯一要提醒的情况（没有模型包）写进简报。
3. **地图区高度按行数**：`Math.min(rows, 4) * 20dp`，列尾放一个 `weight=1` 的
   空 View 吸收剩余高度。战役只有两张图时，不再出现"地图在顶上、简报在半屏
   之外"的洞。

遭遇战下连"战斗规则"标题也藏了（每个块自带名字，17dp 让给地图区）。

### 实测

```
map thumb ...cannes...            585x635 -> 295x320 in 180 ms
map thumb ...leningradcanals...   410x410 -> 320x320 in 95 ms
map thumb ...cannes... from cache 295x320          (第二次进房走磁盘)
```

并发验证：删掉 `cache/mapthumb`，进房后 2 秒内点「开战」——
`map thumb ... in 95 ms` 之后紧接着 `GLES terrain 410x410 heights=168100
rgba=672400 atlas=16777216 objects=4605`，两边都没被对方的解析打断。

**验证图**：`docs/v77_picker.png`（八张图两列全见、选中高亮、简报两行 + 方缩略图）、
`v77_campaign.png`（战役两图时版面收紧）、`v77_thumb_zoom.png`（缩略图 3 倍放大，
戛纳的海岸线与街区清晰可辨）。

### 还没做的

- 缩略图只画地形，不画出生点/资源点——出生点还没从 `.map` 里解出来（座位仍固定 6）。
- 换图时缩略图是"先空后到"（占位文字「预览中…」），没有淡入。

## V78 — 电脑有了自己的基地（而不是一支站桩的小队）

到 V77 为止，"对手"是一支落在玩家基地旁边的小队：会开枪，不会别的。这一版给它
补上零售版遭遇战的另一半——**经济、建筑、兵、以及会往外推的部队**。

### 电脑按玩家同一套规则买东西

```
ai 苏联 orders sovietcrane ($1500, 13 s, bank 38508)
ai 苏联 placed sovietcrane at 0.030,-0.660 (clearance 9.000, bank 38613, spent 1500)
ai 苏联 orders sovietpowerplant ($800, 10 s, bank 37821)
ai 苏联 placed sovietpowerplant at 0.064,-0.684 (...)
ai 苏联 orders sovietbarracks ($500, 10 s, bank 35611)
ai 苏联 orders sovietwarfactory ($2000, 14 s, bank 33879)
ai 苏联: 6 units, 4 buildings, bank 33999, push clock 65/70
ai 苏联 pushes 6 units at -0.184,0.080 (bank 34120)
match over: defeat after 90 s (摧毁基地, player's team wiped out)
```

顺序就是玩家在大厅里会做的顺序：建造基地 → 发电厂 → 精炼厂（收入）→ 兵营 →
战车工厂 →（缺电就补电厂 / 第二个精炼厂 / 两座防御塔）→ 兵。每 1 秒决策一次，
一次只造一样，和侧边栏一样；电力不足时生产速度降到 0.6 倍，和侧边栏的褐电惩罚
同源。

经济：码头没有采矿车（那是一整套独立的机器），改为**每座精炼厂每秒 16 块 + 底薪
8 块**。所以拆它的精炼厂是真能让它慢下来的——而不是像装饰那样摆着。

### 基地往哪儿放：按地图的真实范围，不是 ±0.42 的猜测

世界坐标不是固定方块：一格是 `2/max(w,h)` 渲染单位，585×635 的图在 x 上是
±0.92、z 上是 ±1.00。第一版按猜的 ±0.42 环形打点，小图上全部落在图外、大图上
全部贴边。现在环半径按 `w/max(w,h)` 算，并且**水面与拥挤只当扣分项，不当否决**：
水面高度是从地图的 water chunk 读的，只有在"地图自己摆过物件"时才会被夹到最低
物件以下；一张没有预置物件的教程图（"基地建造"）会保留原始的运河高度，比几乎
每一格都高——把它当真，24 个候选点全判成"在水里"，电脑就把基地盖在玩家出生点上。
所以采样一次：**如果多数格子都在水面以下，那是读数有问题，不是地图有问题**，
这个水面就不参与放置。

### 一个阵营只能借另一个阵营的房子

一场比赛只加载**一个模型包**（地图自带的那个）。列宁格勒运河是苏联战役图，包里
没有盟军建造基地——于是盟军电脑要么坐着不动，要么用包里的建筑。选了后者：
`ai 盟军: no 盟军 constructionyard in this pack, using 帝国's (drawn in the enemy colour)`。
模型是替身，颜色才是归属（V75 的逐实例染色），日志把这次借用说清楚。

### 一条更底层的修复：没有行走动画的单位也能走

推进一直发不出去，日志给的是：

```
ai 苏联: target at -0.184,0.080 but no unit could march (7 without a walk clip, 0 already sent)
unit pass: 0 of 24 instances can travel
```

`tutorial_anim.pak` 里**所有单位都没有 locomotion 段**，而"能不能被下令走路"一直
是拿"有没有行走动画"判的。于是这个包里任何单位都动不了——玩家自己下令也一样。
现在改判：**动画决定怎么走，不决定能不能走**。单位类型（`gamedata` 里 kind 为
infantry/vehicle）且不是建筑，就能走；有走路片段时用片段，没有时用待机姿势平移。
同一个包上的日志立刻变成 `unit pass: 22 of 24 instances can travel`。

这是 V78 里唯一一处影响玩家的改动：在缺动画的图上，玩家点地也能真的走过去了。

### 战损卡的 "5/0"

电脑开局 0 座建筑、盖到 5 座，旧格式读作"5/0"。现在超出开局的部分写成 `5(+5)`，
被磨掉的部分仍写 `4/12`。

### 实测

- 教程·单位操作 + `opponents soviet:3`（40000 起步）：基地 5 座建筑，90 秒时 6 个
  单位推进到 `-0.184,0.080`，拆掉玩家 2 座建筑 → `match over: defeat after 90 s`。
- 列宁格勒 + 大厅（2 台电脑）：帝国电脑直接**继承地图自带的日本基地**（138 个
  单位、3 座建筑），盟军电脑借日本模型自建；18 秒结束——因为那张图给玩家的只有
  一座兵营，它本来就不是遭遇战地图。
- 帧率：加 AI 后仍是 `frame 16.7 ms (60 fps)`，2126 个实例的图上一秒一次全表扫描
  不构成负担。

**验证图**：`docs/v78_ai_base.png`（电脑基地：建造基地/发电厂/精炼厂/兵营/战车工厂
沿环排开、不重叠、在旱地上）、`v78_push.png`（6 个单位推进到玩家基地，建筑血条
见红）、`v78_result.png`（结算卡 `敌方 建筑 5(+5) · 部队 15/18`）。

### 还没做的

- 电脑不会扩张到地图另一头，也不会退守、不会侦察；它只守着基地打。
- 电脑的采矿车：收入是模拟的，没有运矿往返。（V79 补上）
- 水面可信度的采样是整图平均，湖心小岛这类地形可能被误判。

---

## V79 — 电脑自己开矿车：收入从「每秒发钱」变成「一车一车拉回来」

V78 里电脑的钱是凭空长的：底薪 8 块/秒 + 每座精炼厂 16 块/秒。拆它的精炼厂能让它
慢下来，但拆不掉整条链路——没有东西可打，也没有东西可抢。这一版把玩家 V45 就有
的那套采矿循环接到电脑身上，**账簿从「利率」变成「车」**。

### 一辆车，两个主人

`updateHarvester` 原来只有一条入账路径 `Economy.add(banked)`，也就是不管谁家的车，
拉回来的钱都进玩家账上。现在按 `unitTeam[i]` 分流：

```
harvester 15 banked $500 for 苏联 (bank 31393, mined 500)
harvester 21 banked $500 (balance 40500)          // 玩家的车，账不变
```

电脑的 `aiMined[]` 单独记账，只写日志；`aiBank[]` 才是它真正能花的钱。

### 精炼厂从此有主

卸货点原来是一个 `{x,z}` 的裸列表，谁的车都往最近的精炼厂开——玩家的车会开进
敌人家门口卸货，敌人的车会把钱卸给玩家。现在每条是 `{x, z, owner}`：

- 地图自带的地标记 `-1`。`.map` 的对象记录里没有阵营字段（`map_file.cpp` 的
  `MapObject` 只有坐标/朝向/道路类型/名字），而开局前能落下建筑的手只有玩的那只，
  所以 `-1` 读作"玩家的"。
- 玩家新建的精炼厂记自己队号；电脑的记电脑队号，**它只往自己盖的厂里卸**。
  这就是它必须先买精炼厂再买车的理由，也是 `nearestRefinery(x, z, team)` 存在的原因。
- `nearestOf()` 这个不看阵营的旧helper随之删掉——留着一个不做阵营过滤的查询，
  正是这一版修掉的那个 bug。

### 车不算兵

`aiFieldUnits()`（攒够 6 个就推）与 `maybePush()`（发兵）都把矿车排除在外。否则
第一辆车会被编进第一波推进，基地打到一半发现自己没钱了——收入被自己派去送死。
`aiRoster()` 也把 miner 剔出采购池，改成按名字买：

```
ai 苏联 mines with sovietminer
ai 苏联 orders sovietminer ($1400, 20 s, bank 32538)
ai 苏联 placed a miner at 0.689,0.010 (refinery 0, bank 32950)
```

矿车停在**卸货点旁边**（沿"精炼厂→基地中心"方向偏一个建筑半径），不是塞进建筑
旋臂里：矿车的一生都在"矿点↔精炼厂"之间来回，起点就该在那条线上。

### 经济平衡

底薪 8→6、精炼厂 16→6，把差额交给车去拉（$50/秒 采、$500 一车）。这样：

- 一张有矿点、有矿车的图，电脑的钱是**真的从地上来的**；
- 一张没有矿车模型、或压根没矿点的图（`tutorial_unitcontrols` 就是，对象表里
  一个 `OreNode` 都没有），电脑靠 6+6 的涓流还活着，只是慢；
- 打掉车 = 打掉它 3/4 的收入，这就是新的攻击目标。

### 顺带补的两条日志

- 加载地图时逐条打出矿点坐标（`economy: ore node 0 at 0.394,-0.473`）：一辆车
  不记账，要么是没动，要么是矿点离得离谱，屏幕上这两种情况一模一样。
- 车在原地找矿失败时打一次 `no ore left on this map, standing by`，而不是沉默。

### 实测

```
economy: 6 ore nodes, 0 refineries
ai 苏联 orders sovietminer ($1400, 20 s, bank 32538)
ai 苏联 placed a miner at 0.689,0.010 (refinery 0, bank 32950)
harvester 15 -> ore node 5
harvester 15 banked $500 for 苏联 (bank 31393, mined 500)     // 32 秒后
harvester 15 -> ore node 5
harvester 15 banked $500 for 苏联 (bank 32111, mined 1000)    // 再 17 秒
```

玩家侧回归（`tutorial_aicommander` + `--es fight alliedminer`）：
`harvester 21 banked $500 (balance 40500 → 41000)`，账目仍然只进玩家。

**验证图**：`docs/v79_ore.png`（电脑的矿车停在矿点旁，左边两座黄色的 OreNode）、
`docs/v79_base.png`（电脑基地：建造场/兵工厂/防御塔，车队从精炼厂出发）。

### 还没做的

- 电脑不会扩张到地图另一头、不会退守、不会侦察。矿车会一直跑最近的那个矿点，
  矿点挖干后它自己换下一个，但没有"再开一个分基地"这回事。
- 水面可信度仍然是整图平均。
- 地图对象表在缺 `OreNode` 的图上真的没有矿（不是解析漏了）：`tutorial_unitcontrols`
  的 1164 条对象里一个矿点都没有，这张图上双方都挖不到矿。

---

## V80 — 电脑会看家：挨打就把部队叫回来，家里永远留人

V78 的电脑有一个致命且明显的破绽：`maybePush` 把每个人标记成"已派出"之后就不再回头
看一眼，于是**一波推出去，基地就空了**。绕到侧翼直接拆家是这个版本的唯一解，而电脑
不会反击也不会召回。V80 补的就是这件事，外加一条"家里留几个人"的规则。

### 挨打是怎么被发现的

两条路，最后都归到同一个 `aiRaidHeat`（"受袭热度"，最多记 8 秒）：

1. **有人站在院子里**：`aiHostileInYard` —— 敌对单位进入基地中心 `AI_RAID_RADIUS`
   以内。这是最直白的一条。
2. **建筑掉血**：每 tick 把本方建筑血量求和，和上一 tick 比，掉了就记一次。
   这条路才是关键——**站在院子外面用远程火力拆家的人也会被发现**。求和而不是
   逐个判断"有没有受伤"，是因为地图自带一个半毁的基地时，后者会永久判定为"正在
   被攻击"，电脑就再也不出兵了。

热度衰减而不是立即清零，因为一次袭击不是一帧的事：第一个被拆的厂房倒下去不等于
打完了，而部队走回家需要时间。

### 召回（`aiDefend`）

受袭时不再推，改为拉。每个活着的、有移动 clip 的、不是矿车的单位：清掉原路径、
给一个基地内的目标点（0.045 半径的小扇形，避免全部挤在同一个像素上）、并**清掉
"已派出"标记**——不清的话，打完这一仗基地会坐着一支它以为已经出征的部队，再也不会
出兵。矿车故意不动：它的状态机下一帧就会重新算去矿点的路，召回只会生效一帧，不如
让它继续拉钱，基地在挨打的时候还有收入。

召回有 14 秒冷却，否则每一秒都重发一次路径，正在追击的单位会被反复拽回来。

### 驻防（`maybePush` 里的 `keep`）

部队满 9 人之后，每波只派 `field - 3` 个，剩下 3 个留在院子里。之前是"全员出动"，
一个 9 人基地推出去就是 0 人基地。不足 9 人不留：开局那 3 个人分一个出去，永远打不下
任何东西。

### 受袭时优先出防御塔

`aiNextOrder` 里加了一条：正在挨打且防御塔不足 2 座时，塔排在第二座精炼厂前面。
精炼厂是几分钟才回本的收入，塔是让第三次袭击不成为最后一次的东西。

### 顺带修的误判

第一版 `AI_RAID_RADIUS` 取了 0.34（"基地半径"），结果在 2.0×0.92 渲染单位的小图上
这是一个巨大的圈：教学图里一个站着不动的日本步枪兵离电脑基地 0.238，被判成"突袭"，
于是开局第一秒电脑就把 9 个单位叫回家，整局没出过门。改成 0.15 —— 建筑螺旋最远
0.10 再加一个模型半径，是"院子"的尺寸，不是地图的比例。日志也因此加了一行
`X (team N) is inside the yard ring at x,z`，一次一局，下一次再误判能直接看出是谁。

### 实测

**（一）挨打 → 召回 → 打死 → 恢复**（`tutorial_basebuilding` + `--es player allied`
+ `--es opponents soviet:3`，150 秒时用 `--es raid` 丢两个苏联外观、日本阵营的步兵进
院子）：

```
debug: dropping 2 raiders on the computer base at 0.048,0.683 as team 2
ai 苏联: base under attack, calling the army home
ai 苏联 recalls 4 units to 0.048,0.683 (1 already home, 0 cannot walk)
ai 苏联: 5 units (4 in the yard), 1 miners, 5 buildings, bank 32097, mined 1000, under attack
ai 苏联 recalls 1 units to 0.048,0.683 (4 already home, 0 cannot walk)
destroyed SovietAntiVehicleInfantry        // 两个突袭者
destroyed SovietAntiVehicleInfantry
ai 苏联: the raid is over, back to the plan
ai 苏联: 6 units (5 in the yard), 1 miners, 5 buildings, bank 31511, mined 1500, quiet
```

注意全程**没有一行 `the base is taking hits`**：4 个人在院子里的时间足够把两个步兵
解决掉，建筑一点血都没掉。同一段时间 `bank` 从 32097 涨到 31511（中间花了钱），
`mined` 从 1000 涨到 1500 —— 矿车没被召回，收入没断。

**（二）驻防与"打完再出兵"**（`tutorial_aicommander`，不投突袭，让它自己打）：

```
ai 苏联 recalls 4 units to -0.572,0.261 (5 already home, 0 cannot walk)
destroyed AlliedPowerPlant
ai 苏联: the raid is over, back to the plan
ai 苏联 pushes 6 units at 0.297,-0.544 (0 out already, 3 held in the yard, bank 34371)
ai 苏联: 10 units (3 in the yard), 2 miners, 9 buildings, bank 31092, mined 500, quiet
```

9 个野战单位，派 6 个、留 3 个；召回的那 4 个在路上顺手拆了玩家的电厂和兵营；
打完以后 `aiSent` 已经清过，所以下一波照样能再派出去。

**验证图**：`docs/v80_defend.png`（突袭落下十秒后的院子：4 个被叫回来的步兵挤在
建造场旁边，右上角是被打的突袭者位置）。

### 调试开关（新增）

- `--es lookat ai`：相机等电脑的基地出现后自动对上去。基地坐标是场景构建时按几何
  算的，命令行里写不出来，每次都不一样，这个参数省掉"先跑一局读日志再跑第二局"。
- `--es raid "type,type" --ei raidms 150000`：到点把指定兵种丢进电脑院子里，阵营
  优先选第三家（图上没有第三家才用玩家阵营）。**不能默认用玩家阵营**：丢在 0 号位的
  突袭者会变成玩家最后的单位，它们一死，裁判立刻判"玩家全灭"，测试自己改变了结果。

### 还没做的

- 电脑不侦察（没有战争迷雾，侦察暂时没有信息价值）。
- 矿车不逃跑：基地被拆的时候它还在拉矿（这是有意的取舍，写在 `aiDefend` 的注释里）。
- ~~不扩张~~、~~挨打只会全员回防~~（V81 补上）。

---

## V81 — 电脑会扩张到远处的矿，也知道自己哪一栋在挨打

V80 的电脑只有一座基地：所有建筑围着 `aiBaseX/Z` 摆，所有矿车都在同一片矿上。近处的
矿一旦挖干，它就只剩 6+6 的底薪——而 V80 所谓的"扩张"其实只是**在家里再盖一座精炼厂**，
同一片矿上的第二个卸货点，除了多一样要守的东西什么也没多。这一版把扩张变成真的去别处
的矿，顺手把 V80 那条"建筑血量求和"的受袭判定换成了逐栋判定。

### 扩张：把精炼厂盖到远处的矿上

这个移植里"扩张"就是一个建筑换个地方站。本方的矿车只能往自己盖的精炼厂卸货（V79），
所以一片离每座精炼厂都远的矿，对矿车来说就是一段很长的路；在矿旁边立一座精炼厂，同一
趟路就变成了短途。

`aiExpandField` 挑矿点：

- 储量还 ≥ `AI_FIELD_MIN_ORE`(2500) 的点才算（快挖干的矿不值得再盖一座楼）；
- 离本方**每一座**精炼厂都 > `AI_FIELD_REACH`(0.22，约两个基地直径)——近处的矿本来就有
  车在跑，在它上面盖楼等于拿一个卸货点换一片矿；
- 打分 `储量 / (距离 + 0.15)`。矿是双方共用的（一个矿点一份储量，整局共享，谁先挖谁得），
  所以地图另一头的高储量点并不比近处的中等矿点值钱。

`aiNextOrder` 在"家里已经有两座精炼厂"之后才提这件事，而且**要求存款 ≥ 造价 + 600** 才
提。这不是洁癖：这条订单排在出兵那条线前面，一个买不起精炼厂却一直想要它的基地会把整局
时间花在攒钱上，看起来就是"电脑不玩了"。

落点是矿点朝向基地一侧退 0.06：盖在矿上会把矿埋进楼里，而车是要走到矿上去的。

### 新卡车去哪片矿：按"这片矿有多少、已经几辆车"分

新车原来一律落在**离基地最近**的精炼厂，于是远处的矿永远没人去，新建的前哨精炼厂就是
个摆设。`aiMinerDump` 改成按工作量分：

- 每个矿点的储量记给"离它最近的自家卸货点"；
- 每辆矿车按位置记给"离它最近的自家卸货点"；
- 新车的落点 = `储量 / (车数 + 1)` 最大的那个卸货点。

两条更简单的规则先试过、都失败：按"停在墙边的车数"分，每个点都是 0（正在干活的车在矿
上，离基地 0.2–0.3，不在墙边）；按"车数最少、并列时选离基地近的"分，并列永远判给家里
——正好是最不需要车的那一个。前哨还多要一辆车（`want = 2 + 有前哨 ? 1 : 0`），否则前哨
永远等不到车。

### 受袭判定：逐栋，而不是求和

V80 用"本方建筑血量求和，掉了就算挨打"。它能回答"是不是在挨打"，但**回答不了"哪一半在
挨打"**——有前哨的基地会把部队派回院子，而挨打的是 0.32 外那座精炼厂。求和还需要一个
哨兵值来避开"地图自带半毁基地"的误判。

改成 `aiScanDamage`：`aiHpSeen[]` 逐实例记上一眼的血量，0 表示"还没看过"。第一次看只
记录、不报警——所以地图给的半毁基地照样算正常状态，而任何一次掉血都会记下**那一栋**的
坐标（`aiAlarmX/Z`）。`aiDefend` 于是走到 `the alarm`，而不是走到基地中心。

### 驻防：两个人来的时候，家里够人就不叫回来

V80 的召回是"全员回家"。现在先数一下：`aiHostilesInYard` 返回院子里的敌人数，如果**院里
已经有 `敌人数 + 2` 个人**，这次召回就不发——两个探子的活本来就是驻防部队的，把整条战线
拉回来等于白送地图控制权。

### 卸货点会死

`refineries` 的条目从 `{x,z,owner}` 变成 `{x,z,owner,instance}`，"这个卸货点还在不在"变成
一次血量查询（`refineryAlive`）：矿车不会再把一车矿开进废墟，`aiExpandField` 也不会把一座
废墟当成"这片矿已经有人服务"。前哨的精炼厂被拆之后 `aiOutpostX` 清空并打一行日志，扩张
重新开放——否则丢了前哨的基地会永远只有一处卸货点。

### 实测

**（一）扩张 + 前哨矿车**（`tutorial_basebuilding`，`--es opponents soviet:3`
+ `--es player allied`，`--ez combat false` 让它安静发育）：

```
ai 苏联 plans an expansion: ore node 2 at -0.304,0.535 still holds 10000, no refinery within 0.22
ai 苏联 expands: refinery stood at -0.236,0.531, 0.322 from the base, to work the field out there
economy: refinery built at -0.242,0.487 for team 1
ai 苏联: 6 units (2 in the yard), 2 miners, 9 buildings, 2 base(s), bank 30893, mined 6500
ai 苏联 placed a miner at -0.201,0.515 (refinery 2, bank 32247)      // 新车去前哨
ai 苏联: 7 units (3 in the yard), 3 miners, 9 buildings, 2 base(s), mined 8500
```

前哨在离基地 0.322 的矿点上，第三辆车直接落在前哨（`refinery 2` 是前哨那座），
`mined` 从 6500 继续涨——远矿真的在出钱，不再是一个只花钱的建筑。

**（二）逐栋受击**（同图，70 秒时丢一辆坦克进院子）：

```
debug: dropping 1 raiders on the computer base at 0.048,0.683 as team 2
ai 苏联: base under attack, calling the army home
ai 苏联 recalls 4 units to 0.048,0.683 (the alarm, 0 already home, 0 cannot walk)
ai 苏联: SovietCrane is taking hits at 0.048,0.683 (1500 -> 1375 hp)
ai 苏联: 3 units (2 in the yard), 0 miners, 4 buildings, bank 33853, mined 0, under attack
```

V80 在这里只会打 `the base is taking hits (building hit points X -> Y)`，没有"谁"也没有
"在哪"；现在是 `SovietCrane is taking hits at 0.048,0.683 (1500 -> 1375 hp)`——型号、坐标、
掉多少血，一行齐了，而 `aiDefend` 用的就是这组坐标。

**（三）部队去找那一栋，不是回院子**（同图，`--es raidat "-0.242,0.487"` 把两辆坦克丢在
前哨矿点上，第 270 秒，前哨刚落地）：

```
debug: dropping 2 raiders on the computer base at -0.242,0.487 as team 2
ai 苏联 expands: refinery stood at -0.236,0.531, 0.322 from the base
ai 苏联: AlliedRefinery is taking hits at -0.280,0.534 (1844 -> 1688 hp)
ai 苏联 recalls 6 units to -0.280,0.534 (the alarm, 0 already home, 0 cannot walk)
ai 苏联: the raid is over, back to the plan
```

院子在 `0.048,0.683`，召回目标是 `-0.280,0.534`，中间隔着 0.32。V80 会把 6 个人全叫回
院子，然后看着 0.32 外的精炼厂被拆掉。这是这一版最重要的行为差别。

**（四）驻防代替全员回防**（同图，150 秒时丢两个步兵进院子）：

```
ai 苏联: 2 raiders against 4 men in the yard - the garrison takes it, the column stays out
ai 苏联: 6 units (5 in the yard), 1 miners, 5 buildings, bank 30854, mined 1000, under attack
ai 苏联: the raid is over, back to the plan
```

第一次召回（院里有 1 个人时）照常打 `recalls 4 units`；四个被叫回来的人站进院子之后，
下一轮冷却到了只打这一行、不再拉人——`aiSent` 也没被动过，打完照样能出征。

**验证图**：`docs/v81_expand.png` —— 左边是前哨（精炼厂 + 矿车），右边是主基地，两处
相距 0.32。

### 调试开关（新增）

- `--es raidat "x,z"`：把 `--es raid` 的落点从"电脑院子"改成任意一点。前哨的坐标是
  扩张日志里打出来的（`refinery stood at -0.236,0.531`），命令行里写不出来。

### 还没做的

- 只会开一个前哨。三个矿点都远离基地时，它只挑分最高的那一个。
- 前哨的防御塔：`aiNextOrder` 里已经写了"前哨 0.13 内不足两座塔就补塔"，但教学包
  （`tutorial.pak`）里没有 `basedefense` 模型，这条分支在这张图上一次都没跑到。
- 电脑不侦察（没有战争迷雾，侦察暂时没有信息价值）。

---

## V88 — 默认视距、双指拖动、基地车展开与建造前置

用户这一轮给了四条，其中两条是同一件事的两半：

1. 默认视角按他截的原版画面拉近（"调这么大 差不多"）；
2. 双指拖动也要能平移视角；
3. "没有基地车啊"——逻辑不对，**必须基地车展开之后才能建造**；
4. 苏联建筑"只有兵营是对的"：倒计时结束有绿框选位置，其他建筑没有。

### 1. 视距：固定 0.45 是错的，得按地图自己的尺寸算

之前 `distance` 有三个来源：字段默认 0.62、`resetCamera` 的 0.62、以及 seed 末尾
`if (!framed) distance = 0.7f`。最后那个几乎总是覆盖前两个，所以 V85 调到 0.62 其实
玩家看到的一直是 0.7——"视角太远"的反馈没被真正改掉。

同一个归一化距离在不同地图上是两种游戏：教程图 `235×310` 格，0.45 能看见整块广场；
戛纳 `635` 格，0.45 一栋酒店就填满屏幕。改成按格数反算：

```java
private static float defaultDistanceFor(int cells) {
    final float d = 35f / (Math.max(120, cells) * (float) Math.tan(FOV_Y * 0.5f));
    return Math.max(0.16f, Math.min(0.80f, d));
}
```

35 格 ≈ 原版一屏的纵向进深；俯角同时从 49° 压到 41°（`pitch = 0.72`），立面才看得见。
实测：教程 310 格 → 0.276，戛纳 635 格 → 0.160。

开局镜头也从"地图正中"改成"自己的建造厂"：教程图正中是一块空广场，基地车停在广场另一头，
镜头对空地就是用户看到的"没有基地"。

### 2. 双指拖动被 `ScaleGestureDetector` 吞了

`if (!scaleDetector.isInProgress())` 才平移。双指刚一移动，span 变化几像素就触发
`onScaleBegin`，于是**平移整段被跳过**，只剩一条几乎不动的缩放——手感就是"双指拖不动"。
不再喂事件给检测器，自己用两指间距判：

```java
final boolean pinch = lastSpan > 4f && span > 4f
        && Math.abs(span - lastSpan) > lastSpan * 0.06f;   // 6% 是捏合，否则是拖动
if (pinch) renderer.zoomAt(span / lastSpan, ax, ay);
else       renderer.pan(ax - lastX, ay - lastY);
```

扭转另加 2° 死区，抖动不会转镜头。

### 3. 基地：先有建造厂，才谈得上建造

原来侧栏的建造列表从第一秒就是全亮的，基地靠地图自带——教程图一块砖都没给，于是"基地像是
自己长出来的"。现在：

- `hasYard(team)`：遍历 `unitYard`（建造厂 + 苏联起重机），有一座活着的才算数；
- `BuildBar.start()` 第一句就查 `canBuildStructures()`，没有就只提示
  「先把基地车展开成建造厂」，**不扣钱、不计时**；
- 开局 `ensureStartingBase(team)`：地图自带建造厂就什么都不做；否则模型包里有
  `alliedmcv/sovietmcv/japanmcv` 就送一辆，底部中央出现「⛏ 展开基地车」；
  包里有建造厂/起重机就直接立一座；两样都没有才放开前置（否则那张图没法玩）；
- 展开 `requestDeploy()` → GL 线程 `deployNow()`：查水、查重叠（不查"离自己建筑近"——
  第一座厂就是这条规则的起点），把 MCV 沉掉、原地 `requestSpawnAt(yard)`。

### 4. "只有兵营有绿框"其实是模型包缺网格

教程图 `tutorial.pak` 的苏联建筑只有 `SovietBarracks`、`SovietCrane`、`SovietPowerPlant`、
`SovietPowerPlantAdvanced`、`SovietTechStructure`、`SovietWarFactory`，没有机场、高射炮、
磁爆线圈、船坞、建造厂，也没有任何 MCV。点那些建筑时旧的 `tick()` 会落到
`beginPlacement() == false` → 走付费生成 → `spawnUnit` 找不到网格 → 静默退款。
玩家看到的就是"进度跑完了，什么都没来"，自然以为只有兵营是对的。

现在分三种结果，都在倒计时结束时立刻说清楚：

| 情况 | 结果 |
| --- | --- |
| 本图有网格 | 进放置态，绿/红框 + 顶栏「军营 · 点地面放下」 |
| 本图没网格 | 「本图没有 X 的模型，已退款」，钱当场退回 |
| 手上已有建筑 | 「先把手上的建筑放下，已退回 X」 |

### 5. 实测

- 教程图（苏联，`--es player soviet`）：`base: no MCV mesh - standing sovietcrane`，
  镜头落在矿车群，点兵营 → `place: holding sovietbarracks ... (这里已经有建筑了)`
  红框 + 顶栏提示（`docs/v88_place.png`）。
- 无基地（`--ez nobase true`）点兵营：「先把基地车展开成建造厂」，余额不动
  （`docs/v88_gate.png`）。
- 戛纳（`--es base mcv`）：送达 → 点「展开基地车」→
  `deploy: AlliedMCV -> alliedconstructionyard at -0.416,-0.070`，
  Toast「基地车已展开：现在可以建造建筑」，随后点兵营正常进放置态并通过。
- 默认视角：`camera: distance 0.160 pitch 0.720`（戛纳）、`0.276`（教程），
  `docs/v88_camera.png`。
- 60 fps，无异常。

### 6. 记一笔：这不是贴图问题，是模型本身

教程图里 `SovietCrane` 渲染出来像一摞黑方块。同一张图里 `SovietBarracks`、
`SovietPowerPlant` 都正常，说明 UV / 图集没错，是起重机这套网格的部件朝向或绑定姿态
有问题——用户上上轮说的"有些模型贴图还是有问题"可能有一部分是这类。留到下一轮逐类近景排查。

---

## V87 — 操控模式照《钢铁前线》改：单指框选、双指开车

用户给了一份同类的等轴安卓 RTS 工程（`D:\WorkBuddy\QZRS\2026_11_28_17-01-07`，
Flutter 写的《钢铁前线》v1.18.0），让我"学习一下这个游戏开发时使用的方法"。它的 README
和 `lib/ui/game_page.dart` 里有一整套已经打磨过的触屏规则；把它的做法逐条对照本移植：

| 钢铁前线的做法 | 本移植 V86 的状态 | V87 的处理 |
| --- | --- | --- |
| 原始指针 `PointerDown/Move/Up`，自己数手指 | 同样 `setOnTouchListener` | 已经一致，不动 |
| **单指拖动 = 框选**（移动超过 14px 才成框），点 = 点击 | 单指拖动 = 平移，框选要先按住 0.32 秒再拖 | **改成前者的规则**，旧规则保留成可选档 |
| 双指 = 平移 + 捏合 | 同 | 同 |
| 捏合以**双指中点**为锚（`_toWorld(mid)` 前后校正） | `zoom(factor)` 以屏幕中心为锚 | 新增 `zoomAt()`，中点下的地面不动 |
| 点击只看位移不看时长（拖 14px 内、多久都算点） | `ACTION_UP` 还要求 `now-downMs < 260` | **删掉时长门槛** |
| 框到「身体轮廓」而不是脚下那一点 | `projectUnitFootprint` 已经是脚→顶的线段 | 已经更好，不动 |
| 点小地图 / 拖动小地图 = 镜头跳转 | `MinimapView` 已有 | 同 |
| 编队：点空编号存入、点编号召回、长按覆盖 | `GroupBar` 已有（长按覆盖 / 编号召回） | 同 |
| 多选移动按方阵散开 | `commandAt` 已经按 cols×rows 网格加 `WAYPOINT_SPACING` | 同 |
| 拖动中途第二根手指按下 = 放弃框选改平移 | 已有 `multiTouch` 分支 | 同 |
| 框选结果、命令都配震动 + Toast/状态行 | 只有长按震动与状态行 | 框起手、框松手各一次轻震 |

### 1. 为什么框选必须站在「单指拖动」上

V85 把框选藏成"按住 0.32 秒再拖"。这在手机上是反直觉的：所有别的场景里，单指拖动都是
"抓着地图走"，玩家会一直平移，然后**永远发现不了**框选——用户上一轮的原话就是
"圈选范围我就不知道怎么操控"。钢铁前线的做法是反过来：框选占最常用的单指拖动，平移让给
双指（小地图拖动也是一条路）。这与红警手机版一类的移动端 RTS 一致。

实现（`TerrainViewerActivity`）：

```
ACTION_DOWN   记下 downX/downY；框选模式下不再 postDelayed 那个 320ms 长按任务
ACTION_MOVE   单指且位移 > 14px → boxSelecting=true，轻震一次，beginBoxSelection + 画框
ACTION_UP     框 ≥14px → endBoxSelection(x0,y0,x1,y1)
              框 <14px（按住没动）→ 当作点击，落到原来的 commandAt 分支
```

平移模式下 `ACTION_MOVE` 仍走 `renderer.pan()`，并且**保留**原来的长按框选，所以两种习惯都能用。
切换开关放在右上地图块左边那两个装饰方块上（它们本来没接事件）：

- 上格 `▭ / ✥`：切换「单指框选 / 单指平移」，写进 `ui` 共享偏好 `dragSelect`；
- 下格 `◍`：`renderer.resetCamera()`（原来只有双击能回正）。

### 2. 点击不再看按了多久

旧代码：`System.currentTimeMillis() - downMs < 260` 才认点击。手指按下去犹豫半秒再抬，
整段输入被丢掉，画面毫无反应——这比"选中错了"更像 bug。钢铁前线没有这个门槛：只要位移
在 14px 内，按多久都算点。删掉之后实测 1.5 秒的慢点仍然下达了移动指令：

```
12-05 18:53:56.466  I ra3port : tap 868,692 of 1826x1080 -> unit -1 (group 1)
12-05 18:53:56.468  I ra3port : sel: 路径 ×1 → -9,10（第1段）
```

### 3. 捏合以双指中点为锚

`zoom(factor)` 只改 `distance`，画面朝屏幕中心缩放：想看清一栋楼，捏合之后目标会滑到一边，
还得再推一次。钢铁前线是先在缩放前把中点反投影成世界坐标，缩放后再反投影一次，把相机目标
按差值挪回去。这里的 `groundPoint()` 直接由当前 `distance/targetX/targetZ` 推视线，所以两次
调用之间改一次距离就够：

```java
public void zoomAt(float factor, float screenX, float screenY) {
    final float[] before = groundPoint(screenX, screenY);
    zoom(factor);
    final float[] after = groundPoint(screenX, screenY);
    targetX += before[0] - after[0];      // 钳在 ±0.98
    targetZ += before[1] - after[1];
}
```

`ScaleGestureDetector` 改成 `renderer.zoomAt(scale, focusX, focusY)`。

### 4. 实测（戛纳，`--es buy` 两辆守护者坦克，`--ef camdist 0.22`）

- 单指从 (820,560) 拖到 (1120,830)，松手只框住下面那辆：
  `box select 300x270 -> 1 units (0 by body) nearest miss 5 ... 108 px`，
  上面那辆的绿圈消失（`docs/v87_box.png` 拖拽中、`docs/v87_sel.png` 松手后）。
- 切到平移档，同样的单指拖动不再产生 `box select` 日志，地图跟着走（`docs/v87_mode.png` 的
  Toast：「单指拖动＝平移镜头（按住不动再拖＝框选）」）。
- 60 fps（`frame 16.7 ms`），无异常日志。

### 5. 没有照搬的部分

- **战争迷雾 / 攻击移动 / 巡逻 / 录像 / 联机**：属于玩法层，不是操控层；本移植的仿真在原生
  层，另开一轮再谈。
- **等轴投影**：钢铁前线是 2:1 等轴 2D，本移植是透视 3D。它的"拾取时把屏幕点往下移几档"
  （`_pickAt` 里 0/10/22/34/46/58px）是为了补偿等轴高度；这里 `projectUnitFootprint` 已经
  用"脚→头顶的线段 + 半宽"做命中，天然覆盖高度，不需要那套偏移。
- **双击复位**：这里有别的约定（双击选同类），重置交给新的 `◍` 开关。

---

## V86 — 建筑由玩家选点放置，水面平台只属于海军船坞

用户的反馈：水面平台建模不对（"可以看下红警3是怎么弄的"），而且建筑放置"怎么感觉是自己生成的"。
两条其实是一件事的两半：原版建造循环的后半段是**玩家指定格子**，这个移植从来没有那半段。

### 1. 建造循环补上后半段：下单 → 手里拿着 → 点地面放下

原版是"侧栏只跑建造计时，放哪儿由放置光标决定"。这里以前是时钟到点就
`requestSpawn()`，`spawnUnit` 直接在相机焦点旁边把它立起来——所以基地看起来是自己长出来的。

现在：

```
开始建造（扣钱、走计时）
   ↓ 计时结束
beginPlacement(type, team)     // 手里拿着，地图上出现占地框
   ↓ 单指拖动 / 点击
placeAt(x, z)                  // 合法就落地；不合法留在手里并说明原因
   ↓ 或者
cancelPlacement()              // 退款
```

- **占地框**不是网格模型：模型 pass 没有 alpha，半透明的"幽灵建筑"画不出来，而不透明的幽灵
  会让人以为已经盖好了。改成**一块半透明矩形 + 四条竖到模型高度的角柱**，绿/红两色。
- **拖动就是移动框**：手机没有鼠标，一根手指当光标用。双指仍然是平移/缩放/旋转，所以视图
  不会因为拿着建筑而卡死。
- **顶栏**显示"军营 · 点地面放下"，红了就显示原因（"陆地建筑不能建在水上""这里已经有建筑了"
  "要建在自己建筑附近"），右边有"✕ 取消"，取消会退款。
- **一条一句**：手里最多一栋，避免第二次下单把幽灵覆盖掉、第一栋既没放下也没退款。

判定顺序（`placementProblem`）：出界 → 水/陆 → 与已有建筑重叠 → 是否在自己建筑 0.30 以内。
最后一条是原版的范围规则；自己一栋建筑都没有时放行，否则沙盒图没法开工。

### 2. 水域规则：陆地建筑不下水，船坞只在水上

V85 给"任何结构落在水面格子上"都铺一块混凝土盘。原版根本不这么干：**放置光标直接拒绝**。
`GameData.isWaterStructure()` 只认三种——`alliednavalyard`（海港）、`sovietnavalyard`
（海军船坞）、`japannavalyard`（帝国码头）——它们本身就是浮码头模型。

于是：
- `spawnUnit` / `buildObjects` 里"抬到水面 + 加平台"的分支，条件从 `isStructure` 收紧到
  `isWaterStructure`；
- 平台从 **26 边形圆盘**改成**按船体朝向的矩形浮箱**：甲板两块三角、四边裙边、四角方桩下到
  河床。圆盘当时直径接近建筑两倍宽，兵营落在运河上像停在井盖上——现在只有船坞有，而且是
  顺着船体方向的矩形。

### 3. 射线取点：0.45 是三个版本前的视野，高度场也没采

`groundPoint` 的 `tanHalf` 写死 `tan(0.45f)`，也就是 0.9 rad 那个老 FOV 的一半。相机改成
0.78 rad 之后，**取点用的锥比画面窄了 1.2 倍**，误差随离屏幕中心越远越大。

同时它只和 `targetY` 那个平面求交，不看地形。这个移植的地图全是台地和运河岸，结果"点草地
点到水里"——第一次测试时手指明明在广场上，落点却在运河里，于是被判成"陆地建筑不能建在水上"。

现在两步都改了：`tan(FOV_Y * 0.5f)`，以及**沿射线步进撞高度场**（步长 0.02，命中后再二分
10 次）。点在图上就落在手指下，点出地图外返回 null（不做事）。

### 4. 湿地判定："不高于水面"不等于"是水"

修好取点后，广场仍然被判成水。日志说得很清楚：

```
ground 0.0726  surface 0.0726  (level 6400)
```

教学图**广场正好压在声明的水位线上**，而 `aiWet` 的判据是
`ground < surface + 0.004`——整块基地都算湖。改成看**深度**：

```java
return mapY(waterLevel) - mapY(h[...]) > 0.0016f;
```

广场深度 0 → 干地；运河深度 0.045 → 水。`aiWet` 也是电脑选点的依据，这条一改 AI 就不会
再把基地中央当水面。

### 5. 单位从生产建筑门口出来

`requestSpawn` 以前也是落在相机焦点旁边。付费订单现在先找**对应的工厂**（步兵→兵营、
载具→战争工厂、空军→机场、海军→船坞），生在它朝向镜头的墙外 `1.35 × 半径` 处；找不到工厂
才退回相机。日志能直接看出来：

```
delivery sovietwarfactory -> 0.000,0.003 beside the camera
delivery sovietantivehiclevehicletech3 -> -0.050,0.085 at the factory door
```

电脑的投放（`requestSpawnAt`，`paid=false`）不受影响。

### 顺带的新调试开关

- `--es place "sovietbarracks"`：跳过建造计时直接进入放置态，用来拍占地框；
- `--es buy "sovietwarfactory,sovietantivehiclevehicletech3"`：走付费路径生成，用来验证
  "单位从哪个门出来"。

### 实测

- 教学图（controls）：下单军营 $500 → 顶栏"军营 · 点地面放下"+ 绿色占地框 → 点广场 →
  `place: sovietbarracks down at 0.103,0.039`，建筑落在手指下，顶栏消失；
- 点运河 → 顶栏变红"陆地建筑不能建在水上"，建筑仍在手里；
- 顶栏"✕ 取消"→ `place: cancelled sovietbarracks (refunded 500)`；
- 戛纳（camp_a02_cannes）：船坞点在水面但离基地远 → "要建在自己建筑附近"（原版的范围规则）；
  `--es waterbuild sovietnavalyard` 的矩形浮箱见 `docs/v86_pontoon.png`；
- 60 fps、无异常。

---

## V85 — 血条改成屏幕像素、镜头拉近、框选能发现了、水上建筑有平台

用户一次性报了五件事：血条太厚、镜头太远、有些模型贴图还有问题、圈选不知道怎么操作、
有的建筑能直接建在水里（原版会有一块平台）。逐条处理。

### 1. 血条：从"世界尺寸"改成"屏幕像素"

V83 把血条画成了原版的五行样式，但尺寸是**世界单位**：`hh = 4.2*modelScale`，上限
0.0155。问题是世界尺寸会随距离放大——把镜头拉到建筑近景时，同一根条在 1080p 上量到
38 像素高、比坦克还宽，这就是"太厚"的来源。原版的条是 HUD，无论单位站在哪都是同一条
固定像素的带子。

现在按 **46 × 8 设备像素**画，而且每个单位用自己的深度换算：

```java
final float ddx = cx - ex, ddy = instanceData[o+2] - ey, ddz = cz - ez;
final float px  = max(0.05f, sqrt(ddx*ddx + ddy*ddy + ddz*ddz)) * kPx;   // 1 px 的世界长度
final float hw  = HP_BAR_W_PX * 0.5f * px;
final float hh  = HP_BAR_H_PX * 0.5f * px;
```

`kPx = 2*tan(FOV_Y/2)/viewportHeight`。只按 orbit 距离算过一次，结果同一队里站在前面的
兵是 65 px、后面的 40 px——透视投影下"血条在本单位处有多大"必须用本单位到眼睛的距离。

三个连带修正：

- **竖直位置**改用模型自己的静息高度 `ModelPass.topOf(model) * modelScale`，兜底
  `half*1.2`，再抬 8 px。原来按半径乘一个上限，坦克的条压在炮塔上、兵营的条挂在半墙腰；
- **关掉深度测试**再画。黑槽和三行色带是共面的，`GL_LESS` 下填充和槽互相抢像素，实拍
  出来是一根没有黑框的绿线。原版血条是后处理层，本来就该盖在所有模型上面；
- 三行色带改成**整行相接**（`row` 高，不再 `row*0.5` 加缝）。条降到 8 px 之后，半行高
  直接被抗锯齿吃掉，五行读不出来。

**验证图**：`docs/v85_bar.png`（一辆 62% 血的坦克，条在炮塔正上方，黑槽可见）。

### 2. 镜头：0.9 rad 的鱼眼 + 1.05 的距离，两样都收

原版是接近 45° 的垂直视野。这里是 0.9 rad（51.6°）配 orbit 距离 1.05、俯角 58°，等于
"又广又远"，一栋兵营只占屏幕六分之一，看什么都是糊的。

| | 旧 | 新 |
| --- | --- | --- |
| 垂直 FOV | 0.9 (51.6°) | 0.78 (44.7°) |
| 默认距离 | 1.05 | 0.62 |
| 默认俯角 | 1.02 (58.4°) | 0.88 (50.4°) |
| 捏合范围 | 0.6 – 9.0 | 0.30 – 4.5 |

近端从 0.6 放低到 0.30，是因为默认值已经 0.62，"再近一档"原来根本没有余量；双击复位
仍然是回到 0.62，不会把玩家困在地里。

**验证图**：`docs/v85_view.png`（列宁格勒运河，砖墙/塔楼/炮位都能分清）。

### 3. 框选：手势本身没变，问题是没人知道

单指拖动是平移、双指是缩放+旋转，这两条对手机是直觉的；但框选要求**先按住不动 320 ms，
再拖**——这是唯一一个"和直觉相反"的手势，而界面上没有任何提示，等于不存在。

- 长按触发那一刻加 `HapticFeedbackConstants.LONG_PRESS` 震动，手指能确认"框已经上膛"；
- 首次进战场弹一条提示："拖动＝移动视角 · 双指＝缩放/旋转 · 按住不动再拖＝框选部队"
  （`ui.gesturehint2`，只弹一次）。

### 4. 水下建筑：给结构加平台

原版允许把陆地建筑放在水面格子上，会在下面生成一块混凝土平台。这个移植直接用
`groundY()`，于是建筑站在河床上、半透明水面盖在它上面——看起来就是"建筑泡在水里"。

`spawnUnit`（玩家/电脑建造）与 `buildObjects`（地图自带）都改成：

```java
if (isStructure && underWater(x, z)) {
    y = waterSurfaceY() + 0.0016f;   // 站在水面
    addDeck(x, z, y, radius, inst);  // 记一块平台
}
```

平台是一块 26 边形的盘 + 一圈裙边 + 4 根方桩（`drawDecks`，顶点色纯色，和模型共用主
program，在模型之前画好让深度缓冲正确遮挡）。半径取模型包围半径的 1.3 倍，桩下到河床。

**顺手修掉的两个真 bug**：

- **平台缓冲算小了**。第一版把裙边按"每边一个三角形"算容量，实际是每边两个——第一次
  画平台就在 GL 线程抛 `BufferOverflowException`，应用直接消失。现在按
  `26*3 + 26*6 + 4*4*6` 顶点算。
- **建筑落点被打了散**。`spawnUnit` 的环形偏移本来是为了"一次造三个兵不要叠在一起"，
  建筑也吃了 2.5 倍半径的偏移——手指点的格子和它盖起来的格子能差出小半个屏幕，在运河
  岸边就是"点岸上、盖水里"。结构现在偏移为 0。

### 5. 水位判据：一条河底的石头不该抽干整条运河

`buildWater` 原来拿**最低的那个放置物**当地板：列宁格勒的运河水位是 6400，河床上有一
块道具在 1018，于是水位被压到 1010，整条运河变成干河床，沿岸建筑看起来像站在沟里。

改成**看分布**：先 `measurePlacements` 收集所有放置点的高度，如果声明的水平线会淹掉
超过 40%（实测 2120/4605 = 46%），才认为读数不对，降到 5% 分位（3320）；否则保留原水位。

```
water level 6400 would drown 2120/4605 placements; using 3320
water level 6400 kept: only 118/2153 placements below it   (教学图)
```

顺带把 `buildWater` 提到 `buildObjects` 之前——结构要不要平台，取决于水面高度，而水面
高度原来是在结构都摆完之后才定的。

### 6. 贴图：图集采样改成 CLAMP_TO_EDGE

模型图集是 [0,1] 的一张图，但原来 `WRAP_S/T = REPEAT`。少数网格的 UV 因为浮点误差
略微越过 1.0，采样就跳到图集另一侧，在模型上刷出一条别人的贴图。W3D 没有平铺语义，
REPEAT 在这里没有任何用途。

（用户报的"有些模型贴图还是有问题"没有指认到具体是哪张图、哪个模型，这一条属于顺手
修掉的通用隐患；如果还有具体位置，需要一张截图定位。）

### 顺带补的调试开关

- `--ei victory -1`：关闭胜负判定。教学图没有敌对阵营，6 秒宽限期一到就弹"胜利"面板，
  把要拍的东西整个盖住；
- `--es waterbuild "sovietbarracks"`：在图上最宽的一片开阔水面直接立一栋建筑，用来检查
  平台。`debugBuildOnWater` 会自己找 7×7 全水的格子（`docs/v85_deck.png` 就是这么拍的）。

---

## V84 — 电脑会退：打崩的波次往回撤，伤兵不陪葬

V83 之后电脑还是只攻不撤。`maybePush` 把一个人标成 `aiSent` 之后就再也不看他，于是
一个撞上满编防守的波次会一路走到全灭——玩家白赚经验，而基地在开战前就少了这批人。
V80 的"召回"救不了这个：那要等家里挨打，战场上死掉的人不触发任何东西。

### 两条规则

1. **伤兵脱离**（贴身的局部对比）：血量掉到 35% 以下，并且**身边**（`AI_WOUND_ODDS`
   0.06 半径）的敌人比友军多，他就往家走。只看血量不够——一个残血的人跟五个人挤在一起
   照样是赢的那一方；所以判据是局部人数，不是血量本身。
2. **波次崩溃**（整波对比）：这一波在外的存活人数掉到它自己峰值（`aiWavePeak`）的 40%
   以下，就认定打输了，剩下的人**全部**撤回，并且基地进入 `AI_REGROUP` 20 秒的重整，
   期间不再出兵。两个人不是一波；把他们单独送出去，就是让整支队伍分期阵亡。

回撤的人带 `aiRetreat` 位，进院才清——这是关键：清了就等于把他还给下一波，人在半路上
又被"派"出去。`maybePush` 见到这一位就跳过，`aiDefend` 照旧可以叫（他本来就在回家的
路上）。

### 判据用整数，不用浮点

`out * 5 <= peak * 2` 而不是 `out <= peak * 0.4`：七个人剩两个是 2.86 人，向上取整是 3、
向下是 2，一次取整就决定打不打。整数比较没有这个歧义。

### 实测（`tutorial_controls_smith`，12 人自摆 + 3 辆 3000 血重坦拦在推进路线上）

```
ai 帝国 pushes 9 units at -0.182,0.216
ai 帝国: JapanAntiVehicleVehicleTech1 is down to 130/380 at -0.129,-0.022, 2 against 1 - falling back
ai 帝国: AlliedAntiVehicleVehicleTech1 is down to 105/480, 2 against 0 - falling back
ai 帝国: the push is broken, 3 of 9 left standing, 3 walking home, regrouping for 20 s
ai 帝国: 6 units (1 in the yard), ... regrouping 18s, push clock 2/55
ai 帝国: 4 units (3 in the yard), ... regrouping 4s
ai 帝国: 1 raiders against 3 men in the yard - the garrison takes it, the column stays out
```

三行之后按顺序发生：三个伤员各自脱战 → 全波撤回 → 状态行显示 `regrouping 18s` →
**17 秒后院子里站着 3 个人**（`3 in the yard`，即撤回来的人真的走到了，不是瞬移）→
重整结束，院子里的 3 个人自己解决了随后进来的探子。60 fps，无掉帧。

### 调试侧

- 新增 `--ei raidteam N`：把调试投放固定到某一方。原来投放永远落在第三方（本图是盟军），
  而第三方挨的是难度倍率的伤害，二十辆坦克三秒就没了——量到的是投放脚本，不是军队。
- 新增 `--ef camdist 0.2`：把相机距离直接设到该值。`zoom()` 的下限 0.6 是给玩家的保护，
  截一张十人混战的图时 0.6 还是四个像素宽。
- `debugRaidAt` 的投放圈改成 `0.05 + 0.004*n`：原来固定 0.06，是为两三个探子写的；把二十
  辆车塞进那个圆里，一发溅射就能全清。

**验证图**：`docs/v84_rout.png`（两辆重坦开火，右上那位残血的帝国单位条子是黄的、只剩
四成——就是正在脱战的那一个）。

## V83 — 血条照原版重画：五行、黑框、左对齐、按血量变色

用户从原版游戏里截了一条血条（1080p，268×18 的裁剪）过来，要求"要这种"。

原来的血条是本移植自己发明的：白框 + 纯红填充，永远红，从中心往两边缩。逐像素量那张
截图，原版的条其实只有 **5 行高**：

```
y0  (0,0,0)          黑边
y1  (205,255,205)    近白高光
y2  (0,255,0)        正绿
y3  (77,180,3)       暗一档的绿
y4  (0,0,0)          黑边
```

左右两端各切掉 1 个像素做圆角，整条 230 px 长。所以它既不是"绿条"也不是"红条"：**黑槽
里嵌一段带高光的色带**，槽永远是整宽，缩的是里面的色带——这正是"还剩多少"能一眼看出来的
原因。

### 画法：一条黑槽 + 三行色带

`drawHpBars` 现在每单位四个四边形：

1. **黑槽**：整宽整高，`(0,0,0)` 0.94 alpha；
2. **高光行**：`cy + hh - row*1.5`，高 `row`；
3. **主体行**：`cy`；
4. **暗行**：`cy - hh + row*1.5`。

`row = 2*hh/5`，五行等高。色带宽度是 `hw*frac`，**左对齐**：掉血是从右往左退，空出来的
部分露出黑槽，而不是像原来那样从中间向两边收。

这里有一个在截图上才发现的坑：第一版按 `shift = fill - hw` 推，算出来是"左对齐"，可实拍
出来填充跑到了右边。原因是 `(rx,rz) = (-cos yaw, sin yaw)` 是相机的**左**向量——billboard
本来左右对称，这个符号从来没被验证过，直到填充有了锚定的一端。改成 `shift = hw - fill`
之后，`75/100 → GGGG…KKK`、`38/100 → YYY…KKKK`、`14/100 → R…KKKKK`，三档都从左边长。

颜色跟血量走（原版的绿条是满血样本，黄/红是我按同一套五行色阶推的，不是采样值）：

| 血量 | 高光 | 主体 | 暗行 |
| --- | --- | --- | --- |
| >50% | (205,255,205) | (0,255,0) | (77,180,3) |
| 25–50% | (255,255,184) | (255,204,0) | (168,120,0) |
| <25% | (255,199,199) | (255,26,20) | (158,8,8) |

### 尺寸：先把条子放大到能放下五行

第一版照原比例画，屏幕上只有 4 像素高：高光行和两条黑边各占 0.8 像素，被抗锯齿糊成一
条绿线——看起来跟改之前没区别，只是从红变绿。原版的条本身就是 5 像素，所以这里的最小
尺寸抬到 `4.2*modelScale`（原来 2.4）、上限 0.0155（原来 0.009），宽度同步 `11.5*modelScale`
/ 0.033。现在像素行能读出"黑边—亮绿—绿—暗绿—黑边"。

### 实测

`--ef damage`（这一版补了"没有建筑就打第一个本方单位"的回退，否则教学图上根本没有可打的
目标）用 0.25 / 0.62 / 0.86 三档把同一个兵打到 75 / 100、38 / 100、14 / 100：

```
debug damage AlliedAntiVehicleInfantry 75/100
debug damage AlliedAntiVehicleInfantry 38/100
debug damage AlliedAntiVehicleInfantry 14/100
```

三条的填充分别是绿、黄、红，长度按比例，右边留黑——`docs/v83_bars.png` 是三段并排的
放大图，每段 10 倍最近邻，能直接数出五行；同一帧的横向剖面是
`........GGGGGGGGGGGGGGGGGGGGGGGGGGGGKKKKKKKKK`（75% 绿 + 25% 黑）。满帧 60 fps
（多两个四边形，没有可测量的代价）。

**验证图**：`docs/v83_bars.png`（三段色阶）、`docs/v83_bar.png`（一条 12 倍放大的满血条）。

### 还没做的

- 原版的圆角（左右端各切 1 px）没做：屏幕上行高不足 1 像素时切角是看不见的，等哪天血条
  画在 HUD 上（固定像素尺寸）再说。
- 黄/红的色值不是采样来的，只有绿色那档是原版像素。

---

## V82 — 电脑按来袭规模派兵，不再全员回家

V80 教会了电脑"挨打就把部队叫回来"，V81 让它走到挨打的那一栋。两次都留着同一个漏子：
**召回没有配额**——院子里的敌人数是 2，它也会把地图上所有人叫回来。玩家于是有了一个免费
的战术：两个步枪兵在围墙边站一下，电脑的整条战线就往回走，刚打下来的地图控制权白送。

V81 的驻防只在"院里已经站着 `敌人+2` 个人"时才生效。院子刚出征、家里空着的时候，那条
判据不成立，回到全员召回。这一版把"派多少人"这件事单独拿出来算。

### 来袭有多大：两个数取大

```
threat = max( 院子环(0.15)内的敌人数, 报警点 AI_THREAT_RADIUS(0.20) 内的敌人数 )
```

第二个数是为"站在环外开炮"的玩家准备的：`AI_RAID_RADIUS` 只有 0.15，坦克停在 0.16 处
轰精炼厂，`aiHostilesInYard` 永远是 0。但那种情况一定会先掉血，报警点就落在**被轰的那一
栋**上，以它为中心量 0.20 就能把炮口数出来。房子不算敌人——隔一条街的炮塔不是一支小队
能走过去拆的东西。

### 配额：`max(3, threat + 2)`，6 人以上全员

- `AI_DEFEND_MIN = 3`：再少就不是一支能打的小队，是给对面送人头；
- `+2`：要打得过，不是在院子里对峙；
- `AI_DEFEND_ALL = 6`：到这个规模，留下的"战线"其实也守不住什么，全员回家。

### 派谁：离报警点最近的那几个

以前的循环是从 0 号实例往下扫，扫到谁是谁。现在先把"在外面、能走"的人收进一张表，
按到报警点的距离做部分选择排序，只取最近的 `need` 个。近的人先到，远的人继续压着地图。

没被叫回来的人 **`aiSent` 不清**。这一点和 V81 相反，也是这一版的关键：清了就等于把
他们重新交给出征逻辑，下一波会把一个正在前线打仗的人再"派"一次。留着位，他们既不会被
这次召回打断，也不会被下一波重复下单。

### 一轮召回不是一次性的

召回冷却还是 14 秒。如果 3 个人打不完，14 秒后 `aiDefend` 会再量一次威胁、再派最近的
几个人——这就是增援，不需要另写一套逻辑。日志里能看到 `recalls 3 units` 连着两轮。

### 调试开关：`--ei aiarmy 9`

教学图上电脑的建军速度是三分钟 3 个兵。3 个兵能演示"召回"，演示不了"留下 8 个"。
`debugFieldAiArmy` 直接把它自己的 9 个兵摆到 `AI_FIELD_REACH - 0.02`（0.24）处：

- 放在**院子外**（0.075 以外）才算"在外面"，才在召回范围内；
- 放在**离基地 0.24**、而不是墙边：贴在墙边的 9 个人两枪就把两个探子打死，`aiRaidClock`
  攒不到 14 秒，召回一次都不会触发（第一版就是这么白跑的）。

### 实测

同一张图（`tutorial_controls_smith`）、同一座基地、9 个自摆的兵，只改突袭人数：

```
// 两个探子
ai 帝国: base under attack, calling the army home
ai 帝国 recalls 3 units to 0.052,-0.593 (the alarm, a threat of 1, 0 already home, 8 hold the field, 0 cannot walk)
ai 帝国: the raid is over, back to the plan
```

```
// 七个
ai 帝国: base under attack, calling the army home
ai 帝国 recalls 11 units to 0.052,-0.593 (the alarm, a threat of 6, 0 already home, 0 hold the field, 0 cannot walk)
```

2 人：派 3 个、**留 8 个在战场上**；7 人：11 个全回。V81 的实现在这两次里都会打
`recalls 11 units`。两次都是满帧（60 fps），建筑零掉血，9 秒后 `the raid is over`——
3 个人足以解决两个探子。

冷却到了还在打，就会再派一批（`tutorial_aicommander_smith`，院子边上一直有个地图自带的
敌人在开火，所以连续三轮）：

```
ai 帝国 recalls 3 units to -0.572,0.261 (the alarm, a threat of 1, 0 already home, 8 hold the field, 0 cannot walk)
ai 帝国 recalls 3 units to -0.572,0.261 (the alarm, a threat of 1, 0 already home, 8 hold the field, 0 cannot walk)
ai 帝国 recalls 3 units to -0.523,0.319 (the alarm, a threat of 1, 2 already home, 6 hold the field, 0 cannot walk)
```

第一轮派走的人还在路上（`0 already home`），所以第二轮又按"最近的 3 个"派了一批；到第三轮
院子里的 2 个人被算作"已经在里面"，外面只剩 6 个可以派。

### 坑（调试这一版踩的）

- 地图名带 `_smith` 后缀：`tutorial_basebuilding_smith.map`。写成 `tutorial_basebuilding`
  是 `native terrain parse failed`，但界面照样起来，只是没有地形。
- `--es opponents "soviet:2"` 在**苏联玩家的图**上等于给自己加两个人：6 秒后判"胜利
  （没有敌方阵营）"，然后 `stepAi` 因为 `matchResult != 0` 停摆，后面所有 AI 日志都没有。
  电脑席位要选敌对阵营（这张图是 `japan`）。
- `--ei victory 1`（全歼）也救不了"玩家一方 0 兵 0 建筑"的图，12 秒后照样判负——调试局
  必须让玩家有兵。
- 教学图自带敌人：`tutorial_basebuilding` 上的苏军会主动打电脑摆出来的兵，8 个兵活不到
  一分钟。同一套脚本换到 `tutorial_controls_smith` 才稳定。

**验证图**：`docs/v82_defend.png` —— 指挥教程图的院子：两个探子落在基地边缘（红色血条是
被回防的人打中的那个），被叫回来的人已经站在房子周围，其余的人还在外面。

### 还没做的

- 退守：现在只攻不撤，打输了也是往前送。
- 按方向派兵：只按距离挑人，不考虑那个人在哪个方向、路上会不会被截。
- 驻防与配额还是两套独立判据（院里人够就不发召回），没有统一成"院子里需要几个人"。

---

## 2026-12-03 哈希函数穷尽调查（Task #11，阴性收尾）

**结论：STRINGHASH/INSTANCEID/TYPEID/POID 哈希函数确认不可从公开算法族推导，
知识库已标记 CLOSED(negative)，其他模型不必重试。**

四路穷尽：

1. **算法族**：FNV-1/1a（含 len-2 种子求解）、djb2、java31、sdbm、crc32、
   murmur3（种子 0–1023 扫描）、xxhash32、loselose、SuperFastHash、
   Jenkins lookup2、MD5/SHA1 截断——全零命中。
2. **编码变体**：UTF-8 / UTF-16LE/BE / 大小写 / NUL 终止 / 长度前缀
   （u8/u16/u32）/ 反转 / mangled 类名（`.?AVName@@`）——零命中。
3. **代数结构**：同长对种子抵消线性解 M（各编码不一致）；比值测试
   （任意替换表不变性，无一致三元组）；黄金组 A01/S01/T01/J01 指数探针
   （无一致 M^e）；终结器反解（fmix32/splitmix/xorshift*，零输出）。
4. **二进制定位**：`ra3_1.12.game` .text 全扫 161 个不同 imul 常数
   （FNV x59、0x01010101 x43），177 常数 × 8 编码 × 2 族采样零命中；
   202 个乘法哈希候选函数逐个 dump 复核。0x16e1e0 确认是**标准 FNV-1a**
   （stdcall，h=0x811c9dc5，imul 0x01000193）但与 XML 哈希不匹配；
   0x16f350 = 查表函数；0x174060 双字符串哈希+查表（INI 键查找形状）；
   `EAStringC::CalculateHashValue` @0x8a558b、`GetHashValue` @0x8a68c3
   均为 const thiscall 成员。0x8a4580 的 180 项指针数组是 C++ 异常处理
   机制（descriptor 链到 0x63b150），死路。

**最终假设**：manifest 暴露哈希表源路径
`C:\projects\Ra3\Production\build\CnC3PipelineTools\0.0-dev\pc\StringHashes.xml`
——XML 哈希由 EA **离线工具 CnC3PipelineTools** 生成，很可能与运行时
函数不是同一套。动态验证被启动器阻断（ra3_1.12.game 单独启动 err 121
超时；RA3.exe 需人工点击启动游戏子进程）。

**给其他模型的操作指引**：新哈希要么从 stringhashes.bin 表取（367 条
STRINGHASH 全表已在 bin/l/m 三个 LOD 变体里），要么调试器调运行时函数，
要么当不透明 id。工具与完整阴性记录：`tools/hash_*.py`（20 个）、
`kb/ra3_kb.json` negative_results[0]。

## 2026-12-03 FXParticleSystemTemplate 结构（Task #2）

1,370 条变长记录（252–748B）解到模块层（docs/PAYLOAD_TYPES.md §4.4）：
头部计数字段 + 系统/发射器级 f32 参数（2.0/25.0、0.5/1.5、15.0/15.0）、
+0x80 起 16 槽 u32 偏移数组（0=未用）、正文模块链（12,463 个模块引用，
1,345/1,370 首尾平铺）。模块以 u32 类型 id 开头，词表 74 个 id，前 5 个
（b96643ff/aedea298/e7528102/5c8a6f16/85fe07df）覆盖 ~90% 记录；id 不在
stringhashes 四表（独立 id 空间）。模块参数语义（lifetime/size/gravity
对应哪个 f32）无公开规格，需对照 WB 的 .fx INI 人工标注——数据本身可完整
解析，渲染侧够用。

## 2026-12-03 剩余资产收尾（Task #12）

- **EnglishMovieAudio .snd 全解**：575 个文件全部解析（SCHl 容器：
  GSTR 全局头 + SCCl 分块列表 + SCDl 音频帧（u32 尺寸**含 8 字节头**，帧首尾平铺）
  + SCEl 结束块）。192,030 帧，帧大小 17 种（语音 ~2152/2180、音乐 6432/6516 交替）。
  `tools/snd_chunks3.py` 可遍历任意 .snd。
- **GlobalStream global.bin 解码**：RefPack 解压后 2.2 MB、11,253 条记录、
  92 类型——AudioEvent(5,234 音效事件表)、Video(719 影片清单含文件名)、
  AIStrategicState(704)、HotKeySlot(325 热键)、EvaEvent(314)、
  PathMusicEvent(243)等。locale cdata 7×8MB 流式语音。
- **scrap.shs** = RefPack 包装的 OLE2 复合文档（地形贴图集索引，渲染已通，不深解）。
- **scripts.lua** = 序列化 Lua 字节码（含 NAMED_KILL 等函数符号，非源码）。
- 知识库更新：kb/ra3_kb.json 17.0KB（新增 global_stream、.snd 规格）。

---

## V89 — 苏联建筑全线排查：刚性蒙皮、贴图环绕、缺件补齐

用户的要求是"把苏联建筑剩下的都排查一遍，看还有没有漏的"。上一轮只逮到
`SovietCrane` 像"一摞黑方块"，这一轮把 14 座可造苏联建筑全部过了一遍，
结论不是"起重机特例"，而是**整类建筑的绑定方式被解析器丢掉了**。

### 1. 病根：一种绑定被当成"没有绑定"

`w3dmesh.cpp` 里原来只有一种蒙皮判据：

```cpp
const bool skinned = bidx.present && bwgt.present && bidx.count == 4 && bwgt.count == 4;
```

但静态流里的网格有两种绑定：

| 声明 | 含义 | 例子 |
| --- | --- | --- |
| `i0:44:4u8 w0:60:4u8n` | 平滑蒙皮，每顶点 4 骨 4 权 | 兵营、超级反应堆、步兵 |
| `i0:44:4u8`（无 `w0`） | **刚性绑定**，每顶点 1 骨，权重隐性为 1 | **起重机、战争工厂、反应堆、围墙、三个矿车、全部盟军/帝国建筑** |

判据要求 `w0`，于是第二种被当成"没有骨架"，顶点原地不动——它们其实全部存在
**骨骼局部空间**里，整座建筑因此拍扁、部件叠在一起。

量化证据（`native_probe skinmesh`，起重机）：

```
bones=18 skins=0     raw_bbox z -20.96..16.55   header_bbox z -8.18..45.51
bones=18 skins=11089 raw_bbox z -20.96..16.55   rest_bbox   z -8.18..45.51
```

修完之后 `rest_bbox` 与文件头声明的包围盒**逐位相等**——这是"绑定正确"最硬的判据：
W3D 头里的 bbox 是美术绑定后算出来的，只要顶点落回同一个盒子，骨表、重映射表、
rest 四元数就全对。同一判据下 21 个原先被跳过的类型里 20 个对齐；唯一例外是
`JapanTechStructure`（骨架 0 骨，另案）。

修法（`native/src/w3dmesh.cpp`）：

```cpp
const bool rigid = bidx.present && !bwgt.present && bidx.count == 4;
const bool skinned = (bidx.present && bwgt.present && bidx.count == 4 && bwgt.count == 4) || rigid;
...
if (rigid) { skin.bone[0] = v[bidx.offset]; skin.weight[0] = 1.0f; }
```

副作用是好的：建筑现在真的会播 `_BLD`（建造）并在结束后转 `_IDLA`
（日志 `model 42 SBBASEDEFENSEGROUND_BLD done -> SBBASEDEFENSEGROUND_BIDA`）。

### 2. 贴图环绕：CLAMP 是给图集的，瓷砖贴图要 REPEAT

V34 把模型贴图从 `REPEAT` 改成 `CLAMP_TO_EDGE`，理由是"UV 超出 0..1 会把图集另一侧
的像素刷到模型上"。这对街景道具（共享图集）成立，对**自带 512 图、按设计平铺的
建筑图**不成立：

| 类型 | UV 范围 | 后果（CLAMP） |
| --- | --- | --- |
| SovietPowerPlantAdvanced | u 0..1.13，v 0..1.955 | 半栋楼被压成一行像素 |
| SovietCrane | v -0.35..0.99 | 顶/底被贴成第 0 行 |
| SovietWallPiece / WallSegment | v -0.39..0.98 | 墙面横纹 |
| AlliedWallSegmentPiece | u -1.37..1.00 | 横向 2.4 段压成一段 |

改成逐模型判定（`ModelPass`，顶点数组里就带 u,v，不用新 JNI）：UV 越界超过 0.02
就用 `REPEAT`，否则维持 `CLAMP_TO_EDGE`。实测 13 个模型命中，日志：

```
tiling sheet #23 SovietPowerPlantAdvanced u -0.00..1.13 v 0.00..1.95 -> REPEAT
```

### 3. 覆盖：14 座可造建筑里原先有 7 座包里没有网格

`tutorial.pak` 是按地图 `ObjectsList` 打的，这张图只放了 7 座苏联建筑。缺的 7 座
在 `StaticStream.big` 里都有网格，只是没有地图引用它们。用 `TypeOverride:stem`
补打一份小包，再合并进原包（`tools/pak_merge.py`，RA3MPK06 条目自包含，合并就是
拼条目表 + 拼数据块）：

| 类型 | stem | 结果 |
| --- | --- | --- |
| SovietAirfield | sbairfield_skn | 加 |
| SovietNavalYard | sbnavalyard_skn | 加 |
| SovietRefinery | sbrefinery_skn | 加 |
| SovietBunker | sbbunker_skn | 加 |
| SovietBaseDefenseAir | sbbasedefenseair_skn | 加 |
| SovietBaseDefenseGround | sbbasedefenseground_skn | 加 |
| SovietSuperweapon（铁幕） | sbsuperweapon_skn | 加 |
| SovietSuperweaponAdvanced（真空内爆弹） | sbsuperweaponadvanced_skn | 加 |
| **SovietBaseDefenseAdvanced（磁爆线圈）** | — | **全库只有 `_COL` 碰撞网格与贴图，没有 `W3DMesh`** |

包从 40 条涨到 48 条（22 MB → 28 MB），14 座里 13 座可造，磁爆线圈仍走
"本图没有 X 的模型，已退款"的显式退款路径。

### 4. 工具

- `tools/mesh_deep_audit.py`：逐部件报 UV/法线存在与否与 UV 包围盒——`wide/flat`
  这些尺寸标志一个都不响的贴图事故，就靠这一列看出来。
- `tools/dump_pak_tex.py`：把包里的 DDS 逐条导成 PNG，并统计平均明度/纯黑占比/
  透明占比（"整块发黑"先分清是贴图黑还是几何塌）。
- `tools/pak_entry_raw.py`：把包内条目拆回 `mesh.raw`/`hier.raw`/`*_BLD.raw`，
  直接喂给 `native_probe skinmesh` / `animplay`。
- `tools/pak_merge.py`：把两份包合并，避免整包重打时漏掉别的手工 stem。
- `native/build_host_msvc.bat`：这台机器没有 zig，`build_host.sh` 跑不了；改用已装的
  MSVC BuildTools。顺带修了 `native_probe.cpp` 里一个原始 NUL 字符（GCC 收、MSVC 报
  C2137）和 `refpack.cpp` 缺 `<string>`。

### 5. 实测

- 起重机：`docs/v89_crane_before.png`（平板）→ `docs/v89_crane_after.png`（立起的机体）。
- 14 座同框：`docs/v89_gallery_all.png`（加 `--ez nobase true`，否则开局起重机挡住画心）。
- 新增 8 座：`docs/v89_new_soviet.png`。
- 顺带确认盟军/帝国同病同修：`docs/v89_allied_fix.png`。
- 常规开局：`docs/v89_base.png`，60 fps，`skin 180 us`，`animated=45`。

### 还没做的

- 磁爆线圈无网格（资产缺失，不是解析问题）；要它出现只能找 DLC/资料片里的资产。
- `AlliedConstructionYard` 仍然无贴图（`GB_Conyard01` 共享图未命中），属 V30 遗留。
- `SovietAntiVehicleVehicleTech3` 无贴图（同属贴图匹配，不是本轮范围）。

---

## V90 — 三个阵营的建造方式：数据里各有各的一套

用户的要求是"三个阵营的建造方式都不同，逆向找出来并实现"。结论是：差别不在代码分支，
在**资产**——静态流给三家各准备了一套"建造中"的网格和动画，零售版只是把它们播出来。

### 1. 三套资产

| 阵营 | 建造中网格 | 建造中动画 | 判据 |
| --- | --- | --- | --- |
| 盟军 | `ABBARRACKS_BLD_SKN.NEWSKIN` | `ABBARRACKS_BLD_BLD`，45 帧 / 18 通道 | 帧 0 有 **685 个顶点在地面以下**，帧 32 只剩 410，帧末 0：零件从地下升起 |
| 苏联 | `SBBARRACKS_SCAFFOLD.{NEWSKIN,NEWSKIN_WALL,ADDITIONAL}`（191 KB + 78 KB + 57 KB） | `SBBARRACKS_SCAFFOLD`，61 KB；建筑自身 `SBBARRACKS_BLD` 500 帧只有 7 条旋转通道、几何不动 | 施工架是独立网格；建筑本体原地不动，动的只有租来的吊臂骨 |
| 帝国 | `JUEGG.{EGGBASE01,GLOWHOVER,BARRACKSEGG}` | `JUEGG_UNPACK`，125 KB；`JBBARRACKS_BLD` **0 通道** | 建筑本体没有建造动画，只有卵有"展开"动画 |

三种风格的覆盖面（清单里逐条数出来的）：

- `AB*_BLD` 系列：机场、兵营、两个防御、建造厂平台、精炼厂……盟军每个建筑都有一份"建造中"机身。
- `SB*_SCAFFOLD` 系列：12 个，`sbairfield_scaffold`、`sbrefinery_scaffold`、`sbwarfactory_scaffold`……
  `SBNavalYard_SCAFFOLD` 一个 stem 就拆成 **158 个部件**（管道逐根建模）。
- `JUEGG`：一个共享卵，型号件是 `BARRACKSEGG`、`POWERPLANTEGG`、`WARFACTORYEGG`……，
  底座 `EGGBASE01`（97 KB）加发光片 `GLOWHOVER`。

`GameObject:` 记录里的字符串也印证了这一点（模块名是哈希，脚本和 FX 名是明文）：

```
JapanBarracks    : BuildingsJapanBuildup.fx, BasicW3DHolographic.fx, GenericJapanBuildingFunctions
JapanPowerPlant  : BuildingsJapanBuildup.fx, BasicW3DHolographic.fx, ObjectsGeneric.fx
SovietBarracks   : （无）
AlliedBarracks   : （无）
```

只有帝国建筑挂"全息建造"FX，盟军/苏联不挂——所以帝国的建造是"舱体 + 全息成型"，
另两家靠各自的网格动画。

### 2. 打包器：多部件 + 子物体筛选

这些建造资产是一堆按材质拆开的记录，而 `modelpack` 一条 stem 只取一条记录
（`mesh_by_stem` 优先 `NEWSKIN`，没有就取第一条）。于是 `sbairfield_scaffold`
只打进一根 1356 字节的管子，`juegg` 只打进 1608 字节的型号件——画出来是一地零件。

改了两处：

1. `native_probe modelpack` 里新增 `stem/*`（整个 stem 的全部部件）与
   `stem/sub1+sub2`（挑部件）两种写法，条目带 `std::vector<size_t> parts`；
   输出升级到 **RA3MPK06**（每部件一条长度记录，运行时合并成一次绘制）。
2. `tools/anim_pack.py` 原来用 `PackEntry(entry.kind, entry.mesh, ...)` 重建条目，
   `entry.mesh` 只是第一个部件，**重写一遍就把多部件拍平成单部件**。改成传 `entry.meshes`。

结果（`python tools/pak_merge.py` 追加进主包，48 → 72 条，28 → 36 MB）：

```
SovietBarracksScaffold    parts=3   bytes=326016
SovietNavalYardScaffold   parts=158 bytes=566616
SovietWarFactoryScaffold  parts=117 bytes=358216
JapanBarracksEgg          parts=3   bytes=102128   tex=JUEgg
```

脚手架没有自己的贴图（材质名就是 `NEWSKIN`，映射到建筑的图），所以 `tex_for` 加了
回退：`_scaffold` / `_egg` / `_bld_skn` / `_skn` 逐级剥掉再查一次，否则脚手架会是一堆白棍。

### 3. 运行时：建造过程挂在实例上，不是新对象

`spawnUnit` 一放下建筑就记一份建造状态（`unitBuildStyle` 1 盟军 / 2 苏联 / 3 帝国、
`unitBuildAge`、`unitBuildExtra` 指向 `<Type>Scaffold` / `<Type>Egg` 条目）。
每帧 `stepBuilds(dt)` 推进，`prepareBuildVisuals()` 换算成两个数交给 `ModelPass`：
逐实例缩放、逐实例"第二层网格"。

- 盟军：不缩放不加网格，只 `restartClip` 建筑自己——它的 `_BLD` 动画就是整个升起过程。
- 苏联：建筑原样，3.4 s 内多画一层脚手架（同一变换，不参与拣选/伤害/清理）。
- 帝国：前 1.6 s 建筑缩到 0.0006（不可见），只画卵；之后 0.8 s 内从 0.55 长到 1.0。

这样脚手架和卵**不进游戏数组**：不能被点中、不会掉血、死亡/清理逻辑不用管它们。

### 4. 四个坑

1. **`startClip` 空指针**：脚手架没有骨架也就没有 clip 表，`restartClip` 取第一条 clip
   时 `clipFrames[model]` 是 null，直接把 GL 线程崩了。`startClip` / `restartClip` 双重判空。
2. **盟军建筑一向"一放下就完整"**：`_BLD` 是随包加载时为每个模型起播一次，等玩家 20 秒后
   放下建筑，动画早跑完并停在最后一帧。必须在放下时 `restartClip`。
3. **建造动画被标成循环**：盟军 `ABBARRACKS_BLD_BLD` 头里带循环位，于是建筑会自己拆开再装回去，
   一直循环。建造段一律按一次性播（`isBuild()` 命中就清循环位）。
4. **`--ef buildslow` 方向反了**：一开始写成 `age += dt * scale`，把流程**加速**了，
   截图永远是完成态；应当 `age += dt / scale`，同时把 clip 播放也按同倍率放慢
   （`ModelPass.setClipTimeScale`），否则盟军的 1.9 s 动画照样拍不到。

### 5. 实测

- 盟军：`docs/v90_allied_rise.png`，固定帧 0 / 12 / 24 / 44 四格，帧 0 明显矮一截、零件在外。
- 苏联：`docs/v90_soviet_scaffold.png`，施工架在、3.4 s 后撤走；真实放置流程见 `docs/v90_place.png`
  （`place: sovietbarracks down` → `build sovietbarracks: style 2, extra 52`）。
- 帝国：`docs/v90_japan_egg.png`，卵 → 建筑。
- 常规开局：60 fps，`skin 107 us`，`animated=49`，无 FATAL。

### 还没做的

- 脚手架的**自身装配动画**（`SBBARRACKS_SCAFFOLD`，61 KB）没播：脚手架网格没有骨架，
  它的动画驱动的是建筑那套骨（`sbbarracks_skl`）。要让围栏一根根立起来，得让条目借用
  建筑的骨架，这条还没接。
- 卵舱比建筑小一圈（`EGGBASE01` 只有 97 KB），零售版的舱体更接近建筑footprint；
  目前靠 0.55→1.0 的放大读成"展开"。
- `AlliedConstructionYard` 依旧无贴图（V30 遗留的共享图未命中），与建造流程无关。

---

## V91 — 施工架自己的骨架：数据里没有"装配动画"，但围栏会站了

V90 结尾登记的待办是「接上脚手架的自装配动画（`SB*_SCAFFOLD` 那 61 KB 剪辑驱动的是
建筑那套骨架，需借建筑 `hier`）」。这一轮先验证这条假设，结论是**假设本身错了**：
脚手架不是"没有骨架"，是**有一套自己的骨架**，而打包器从来没找到它。

### 1. 名家不符：骨架名就是脚手架自己

`static.manifest` 里 12 套苏联施工架各有自己的 `W3DHierarchy`：

```
W3DHierarchy:SBBARRACKS_SCAFFOLD            4612b   46 骨
W3DHierarchy:SBWARFACTORY_SCAFFOLD          11812b  118 骨
W3DHierarchy:SBSUPERWEAPON_SCAFFOLD         4912b   49 骨
W3DHierarchy:SBREFINERY_SCAFFOLD            6212b   62 骨
W3DHierarchy:SBAIRFIELD_SCAFFOLD            6012b   60 骨
W3DHierarchy:SBNAVALYARD_SCAFFOLD_BLD       15912b  159 骨（唯一带 _BLD 的）
```

而 `hier_for()` 的候选只拼 `_skl`：对 `sbbarracks_scaffold` 这种没有 `_skn/_bld` 尾巴的
stem，`replace_suffix` 全部返回空串，候选表里只剩 `_skl` 与空串，**裸 stem 从来没被
试过**。补上 `stem` 作为最后一个候选即可命中。

判据（`skinmesh`）：

```
bones=46 skins=1616 remap=37
baked=1616 of 1616
rest_bbox=(-63.301,-44.735,-6.821)..(50.728,45.121,40.542)
header_bbox=(-63.301,-44.735,-6.821)..(50.728,45.121,40.542)   ← 逐位相等
```

三个部件各自的骨骼表还不一样（主体 37 项映射到 0、10..45；墙面 8 项映射到 1..8；
吊臂部件 0 项），这也是下面第 2 条坑的来源。

### 2. 多部件蒙皮的三个坑（V90 遗留，被这次骨架暴露）

1. **只蒙第一批部件**。`cached_model()` 用 `entry.mesh_off/mesh_size` 建蒙皮模型，
   那是包里的**第一个部件**。兵营脚手架的第一个部件恰好是吊臂（556 顶点），于是
   `skin model 52 ... verts=556`，而绘制缓冲是合并后的 2924 顶点——三分之二永远静止。
   改为用 `parse_entry_mesh(...)` 合并后交给 `build_skinned_model(W3dMesh, ...)` 新重载。
2. **一张 remap 套所有部件**。`W3dMesh::bone_remap` 只有一份，合并时保留第一批的，
   第二批的 `i0` 就会按错的表映射。改为逐部件把 `i0` 折成骨架下标后清空 remap。
3. **skin 表错位**。`merged.skins.insert(end, part.skins)` 在「第一批无骨、第二批有骨」
   时会把第二批的权重顶到第 0 个顶点上。改为先 `resize(base_vertex)` 补齐空 skin 再插入。

修完日志：`skin model 52 SovietBarracksScaffold verts=2924 bones=46 remap=0 baseline=-6.8207`。

### 3. 装配动画：数据里真没有

把能拿到的剪辑都跑了一遍：

| 剪辑 | 通道 | 打在谁身上 | 实测位移 |
| --- | --- | --- | --- |
| `SBBARRACKS_SCAFFOLD` | 3（骨 31/44/45） | 脚手架骨架 | 1616 顶点里 **16 个**在动，包围盒 z `56.33 → 40.54 → 56.33`：一只吊钩抬起、放下、回位 |
| `SBBARRACKS_BLD` | 7（骨 1–5） | 脚手架骨架（墙面 752 顶点权重在骨 1–8） | **0 个顶点位移**，11 帧采样包围盒完全不变 |
| `JUEGG_UNPACK` | **0** | 卵 | 空剪辑；`JUEGG.EGGBASE01/BARRACKSEGG/GLOWHOVER` 三块网格全无 `i0` |

所以「围栏一根根立起来」不在资产里——零售版多半是引擎侧按建造进度做骨缩放或脚本拼装，
W3D 这一层只有静态架体加一只吊钩。这一轮把能接的都接上：骨架、剪辑、按 3.4 秒窗口
把 500 帧拉成一次完整起落（`ModelPass.stretchClip`，日志 `rate x6.1274505`）。

### 4. 打包端的另外三处修正

- `anim_pack.py` 的 stem 回溯原来只哈希**前 128 字节**，多部件条目里两个小部件字节相同
  就会串味（苏联超级武器施工架被认成战争工厂的）。改成整条记录 CRC32。
- 超级武器与超级武器·高级两套施工架各有一半部件共用，按「多数票」会打平。改为
  「多数票优先、平票看 stem 与条目名的公共子串长度」，高级版这才拿到
  `SBSUPERWEAPONADVANCED_SCAFFOLD`（而非普通版）。
- 没有 `i0` 的条目不再硬塞骨架/剪辑：海军船坞施工架 158 个部件全是模型空间几何，
  给它挂骨架只会白解析 15 KB。

### 5. 实测

- `docs/v91_scaffold_fix.png`：左 V90（格子条目散在建筑外、面积两倍），中 V91（围栏
  围着建筑站住），右 V91 撤架后只剩建筑。
- 全程 60 fps，`skin 113 us`，`animated=59`，无 FATAL。
- `docs/v91_gallery2.png`：五座多部件/单部件建筑复查，无回归。
- `docs/v91_soviet_row.png`：战争工厂 / 电厂 / 精炼厂三套施工架同排（117 部件那套靠
  无骨几何也站得住，只是黄黑条纹来自建筑图集的施工区，读起来很"工地"）。

### 还没做的

- 围栏出现/撤走是瞬时的（3.4 秒窗口），没有"逐根立起"——数据里没有这段动画。
- 卵舱仍靠 0.55→1.0 的放大读成"展开"，`JUEGG_UNPACK` 是 0 通道，没有别的可用信息。
- `AlliedConstructionYard` 依旧无贴图（V30 遗留）。

---

## V91.1 — 两处「名字对不上」的贴图

V91 重建模型包时顺手补了贴图回溯，先看一遍包里还缺图的条目：71 条里只剩 3 条没有
漫反射图。逐条查下来，两条是别名表写错了名字，一条是真没有。

| 条目 | 网格 | 应有的图 | 为什么没命中 |
| --- | --- | --- | --- |
| `AlliedConstructionYard` | `ABCONYARD_SKN` | `Texture:GB_Conyard01` | 别名表只写了类型名拼法 `abconstructionyard`，而 `tex_for` 拿到的是美术 stem `abconyard` |
| `SovietBaseDefenseAdvancedScaffold` | `SSBASEDEFENSEADVANCED_SCAFFOLD` | `Texture:SBBaseDefenseAdvanced` | 施工架是 `SS` 前缀、建筑是 `SB` 前缀，前缀不同就再也追不上 |
| `SovietAntiVehicleVehicleTech3` | `SUANTIVEHICLEVEHICLETECH3_SKN` | — | 全库 1001 张贴图里没有以 `SUAntiVehicle` 开头且带 VehicleTech3 的漫反射图，只有 `SUAntiVehicleVehicleTech1` 与 `SUAntiAirVehicleTech3`；这条是真缺资产 |

改动：

- `native_probe.cpp` 的 `tex_for` 别名表加 `abconyard`/`jbconyard`/`sbconyard`
  → `gb_conyard01`，以及 `ssbasedefenseadvanced` → `sbbasedefenseadvanced`。
- `tools/anim_pack.py --repair-textures`：对没有图的条目按同一套候选（`base`、`base_d`、
  `base01/02`、`_01/_02`、别名、短后缀）重新查一次，并先剥掉 `_scaffold`/`_egg`
  这类材质后缀——施工架的图本来就是建筑的图。
- 包里 70 条有图条目用的是 70 张不同的图（174,916 字节那张被 32 条共用，那是尺寸相同，
  内容各不相同，按 CRC 复核过），没有串图。

实测：`docs/v92_conyard.png`，盟军建造场从灰白块变成黄黑警示条纹 + 金属板。舱顶那只
白色圆筒仍发白——那是同一张贴图上没有覆盖到的材质区（一个条目只能带一张图，多材质
部件共用主图），属于已知限制，不是这次回溯的锅。

---

## V92 — 磁爆线圈在另一套静态库里（零售流本来就没有它）

V91 收尾时登记的下一步是「去各 DLC 的 big 里搜 `SBBASEDEFENSEADVANCED_SKN`」。
查下去发现，它不在任何 DLC 里，而在这台机器上另一套 WorldBuilder 静态库里。

### 1. 零售流真的没有这条网格

`StaticStream.big` 的 `static.manifest` 里，磁爆线圈只有三样东西：

```
Texture:SBBaseDefenseAdvanced            174916b
W3DCollisionBox:SBBASEDEFENSEADVANCED_COL.OBBOX01   32b
W3DHierarchy:SBBASEDEFENSEADVANCED_SKL      712b（7 骨）
```

`W3DMesh:SBBASEDEFENSEADVANCED*` 一条都没有——所以 V89 把它归成「全库只有 `_COL`」，
走的是显式退款路径。这个结论对**零售流**是对的，对**资产全集**是错的。

### 2. `WBStatic_12.big` 是同一套格式的另一份资产库

`Data` 目录里除了 `WBData*.big`，还有 `WBStatic_12.big`（328 MB，2019-07 的时间戳）：

```
magic=BIG4 entries=4
  data\static.bin       @128         320520312
  data\static.manifest  @320520448     1566871   ← 未压缩，read_records 直接可读
  data\static.relo / data\static.imp
```

里面的资产名和零售流同构（`W3DMesh:` / `Texture:` / `W3DHierarchy:` / `W3DAnimation:`），
记录数 12122（零售流 12038），并且有

```
W3DMesh:SSBASEDEFENSEADVANCED_SKN.NEWSKIN   886880b
W3DMesh:SSBASEDEFENSEADVANCED_SKN.FX_LIGHTNINGCHARGE  22596b
W3DMesh:SSBASEDEFENSEADVANCED_SCAFFOLD.NEWSKIN_FENCE  27412b
W3DHierarchy:SSBASEDEFENSEADVANCED_SKL      712b（7 骨）
W3DAnimation:SSBASEDEFENSEADVANCED_BLD      3864b
```

WorldBuilder 必须能摆出战役里从没画过的建筑，所以它那一份是超集。

装配验证（`skinmesh`）：

```
bones=7 skins=8682 remap=5
baked=8682 of 8682
rest_bbox  =(-14.240,-14.240,0.007)..(14.240,14.240,63.191)
header_bbox=(-14.240,-14.240,0.007)..(14.240,14.240,63.191)   ← 逐位相等
```

63 单位高、28 宽的一根塔，就是磁爆线圈本体。注意艺术名是 `SS` 前缀（`SSBASEDEFENSE...`），
而贴图跟建筑走 `SB` 拼法——这就是 V91.1 那条施工架别名坑的同源问题。

### 3. 打包器改成「主库 + 后备库」

`modelpack` 的第一个参数现在接受 `主库;后备库`：

- 主库（`StaticStream.big`）的记录先入表，`static.bin` 原样保留（末尾 8 字节 trailer 截掉，
  让累计偏移正好落回 `bin.size()`）；
- 后备库只把**主库里不存在的记录名**追加到表尾，字节按顺序接到 bin 后面——累计偏移
  是 `4 + 前面所有记录大小`，所以接在尾部就读得到；
- 同名记录一律以主库为准，后备库**不能覆盖**零售美术。

这样做的另一个好处是包不会因为后备库而膨胀：12038 条里绝大多数两边都有，只补差的。

### 4. 顺手把 46 座可造建筑的账结了

`gamedata.txt` 里 `constructible=1 & kind=structure` 一共 46 个类型，对着两套库审计：

| 结果 | 数量 | 说明 |
| --- | --- | --- |
| 包内已有 | 33 | 地图自带 + V89/V90 补的 |
| V92 补入 | 13 | 盟军 6（基地防御/船坞/前哨/超武/超武高级/科技中心）+ 日本 7（基地防御/船坞/精炼厂/超武/超武高级/两座超武卵） |
| 有网格无贴图 | 1 | `AlliedOutpost` —— 两套库里都没有任何 `Outpost` 贴图 |

日本卵不是独立模型：`JUEGG.*EGG` 全是 1608 字节的标记件，本体是共享的
`JUEGG.EGGBASE01`（97016）+ `GLOWHOVER`（3504），所以两座超武卵按
`juegg/SUPERWEAPONEGG+EGGBASE01+GLOWHOVER` 三件套打。

设备日志逐条确认（`model pack N <类型> …`）：

```
71 SovietBaseDefenseAdvanced    verts=8682  tex=512x512  box=-14.24,0.00,-14.24..14.24,63.18,14.24
73 AlliedNavalYard              verts=2989  tex=512x512  box=-77.80,0.00,-45.70..80.25,54.91,45.70
75 AlliedTechStructure          verts=5847  tex=512x512  box=-60.29,0.00,-44.18..59.49,147.96,44.65
80 JapanSuperweaponAdvanced     verts=7988  tex=512x512  box=-52.82,0.00,-57.83..52.82,74.87,57.83
83 AlliedSuperweaponAdvanced    verts=7209  tex=512x512  box=-58.16,0.00,-44.18..46.01,73.04,44.48
84 AlliedOutpost                verts=5656  tex=1x1      box=-20.05,0.00,-29.43..30.82,52.18,29.59
```

### 5. 新工具 `tools/pak_add_asset.py`

按地图重打整包要重走 `modelpack` → `anim_pack` 两步，而补一两个资产不该动那 72 条。
新脚本直接读任意一套静态库的 `manifest` + `bin`，按 `类型:stem` 追加/替换条目：

```
python tools/pak_add_asset.py \
  --static-bin wb_static.bin.raw --manifest wb_static.manifest.raw \
  --pack tutorial.pak --out tutorial_v92.pak \
  --asset SovietBaseDefenseAdvanced:ssbasedefenseadvanced_skn \
  --asset JapanSuperweaponEgg:juegg/SUPERWEAPONEGG+EGGBASE01+GLOWHOVER
```

贴图/骨架/剪辑的候选规则和探针一致，另外补了三条实测出来的：

- `ab`↔`au` / `jb`↔`ju` 兄弟前缀（盟军前哨的网格是 `AUOUTPOST`，兄弟全是 `AB…`）；
- `advanced` 回退到基础版贴图（盟军超武高级只带 `_CM`/`_NM`/`_SM` 三张通道图）；
- `ss`→`sb` 拼法（磁爆线圈）。

改条目的顺序：先删同类型旧条目，再 append，所以脚本可以反复跑。

### 6. 调试开关：`--ef gallerydist`

画廊按 3 列 × 22 格自算视距（`max(0.12, (rows+0.5)*22*unitsPerCell*0.75)`），一座建筑
刚好装满一屏，拍整排就全糊在镜头前。新增 `gallerydist` 覆盖这个距离，页面布局不动。

### 7. 实测

- `docs/v92_coil_k1.png`（建造中：施工架围住塔基、绝缘子串露在架顶）、
  `docs/v92_coil_k2.png`（建成：底座鼓形舱 + 三道环形绝缘子 + 塔顶球），
  走的是真实建造流程（`build sovietbasedefenseadvanced: style 2, extra 52`）。
- `docs/v92_row4.png`：六座新补建筑同框（盟军超武/科技中心、日本超武/精炼厂、两座基地防御），
  都是完整几何 + 512×512 贴图，无塌陷、无贴图丢失。
- 全程 60 fps、`skin 110 us`、`animated=71`、包 85 条 / 46 MB、无 FATAL。

### 还没做的

- `AlliedOutpost` 无漫反射图，资产本身缺；它只出现在战役「前哨」关卡，暂不放行。
- `SovietAntiVehicleVehicleTech3` 依旧只有 `Tech1` 的图，全库没有 Tech3 的漫反射图。
- 施工架仍是整体出现/撤除，没有「一根根立起来」（V91 已确认数据里没有这段动画）。

### 8. 补记（同日）：网格与骨架是成对挑的

`pak_add_asset.py` 补完 13 座建筑后，回头查盟军船坞的建造序列时发现一个陷阱：
`abnavalyard` 这个名字同时指向两个**各自自洽**的模型——

| 网格 | 顶点 | 骨架 | 装配 |
| --- | --- | --- | --- |
| `ABNAVALYARD.NEWSKIN` | 2989 | `ABNAVALYARD`（10 骨） | `rest_bbox ==` 自己的 `header_bbox`（高 44.45） |
| `ABNAVALYARD_BLD.NEWSKIN` | 2182 | `ABNAVALYARD_BLD`（29 骨，45 帧剪辑 24 通道） | `rest_bbox ==` 自己的 `header_bbox`（高 64.62） |

两个都能对上自己的头，名字也都能对上 stem，所以「按名字挑」无法判断哪个是本体。
工具现在改成**成对挑**：网格候选 × 骨架候选逐个交给 `skinmesh` 烘焙，谁的
`rest_bbox` 与这份网格自己的 `header_bbox` 逐位相等就选谁。船坞这一例两个组合都成立，
于是保留原来的裸 stem（顶点更多、尺寸更接近场景里那座干船坞），但至少以后再遇到
「换了个 stem 就塌」的情况，工具会先报出来而不是悄悄打进去。

同一轮还查了盟军建造序列的节奏：`_BLD` 剪辑只有 45 帧 ≈ 1.9 秒，运行时给盟军建筑的开窗是
`ALLIED_RISE_SECONDS = 2.4` 秒。把这条剪辑逐帧烘出来看（`animplay` 45 帧采样），包围盒只在
z `-20.73..57.02` 与 `61.17` 之间挪 4 个单位，x 一侧还会甩到 `-88`——**它是一段吊臂回转，
不是"从地下升起"**。所以盟军并非每座建筑都有升起动画：军营那 685 个地下顶点是真的，
船坞只有吊车在动。既然剪辑就是这段序列的全部内容，就把它按开窗拉伸到 2.4 秒
（`stretchClip`，日志 `stretch ABNAVALYARD_BLD (45f@24) over 2.4s, rate x0.78`），
省得它 1.9 秒跑完、剩下半秒干站着。证据 `docs/v92_allied_rise.png`（左：吊臂收在位，右：吊臂甩出）。

## V93 — 没有装配动画，就在片元里显形

V91 已经把"施工架从散件变成立在建筑外的一圈架体"做完，但两头仍然是硬跳：
放下建筑的那一帧，架体整圈出现；3.4 秒后，架体整圈消失。帝国的卵舱也一样——
先整只出现，再靠"整体缩放到 0.55 再回到 1.0"冒充展开。这一版解决的是这个。

### 1. 为什么不能再靠数据

V91 的结论是硬的：`SBBARRACKS_SCAFFOLD` 的 500 帧、3 通道只驱动一套吊钩
（1616 个顶点里 16 个在动，z 从 56.33 落到 40.54 再回位），`SBBARRACKS_BLD` 的 7 通道
打在脚手架骨 1–5 上、752 个墙面顶点零位移，`JUEGG_UNPACK` 是 0 通道空剪辑。
**"围栏一根根立起来"这段动画在资产里不存在**，所以显形只能自己定价。

### 2. 做法：网格空间的高度阈值

`ModelPass` 的顶点着色器多一个 `varying float vLocalY = aPos.y`，片元着色器多一个
`uniform float uCut`，第一行就是：

```glsl
if (uCut >= 0.0 && vLocalY > uCut) discard;
```

- 在**网格空间**里切，不是在屏幕或世界里切：偏航只绕 Y、缩放是等比，都不会改变
  顶点在 Y 上的先后，所以同样的阈值对任何朝向、任何落点、任何尺寸都成立。
- 阈值由调用方给"立起来多少"（0 = 只剩地面那一层，1 = 全部），`cutFor()` 再乘上
  该模型自己的 `modelTop`（静止姿态顶点最大 Y，`setModels` 时量好的）。
  一个模型量不到高度就不切——宁可整只画出来，也不要悄悄变没。
- `uCut < 0` 表示不切，所有常规单位、建筑、装饰物照旧一条指令都不多。

### 3. 三条时间线

| 阵营 | 主体 | 架体 / 舱壳 |
| --- | --- | --- |
| 盟军 | 建筑自己的 `_BLD` 剪辑（V92 拉伸到 2.4 s） | 无 |
| 苏联 3.4 s | 0.51–2.69 s 自下而上装好 | 0–1.19 s 自下而上立起；2.69–3.4 s 自上而下拆走 |
| 帝国 2.4 s | 1.6–2.4 s 自下而上顶出 | 0–1.6 s 完整站立；1.6–2.4 s 自上而下褪掉 |

苏联的拆架是"用 1 减去下降量"，不是把上升曲线倒放——倒放会让架体在拆到一半时
反向长回去，读起来像重播。

帝国的"展开"不再改缩放：主体始终按 1.0 画，只是被切在 `p`（0→1）这个高度上；
卵壳同时被切在 `1-p`。两把刀反向走，舱壳从上往下褪、建筑从下往上升，
这才是"从舱里长出来"。旧的 0.55→1.0 缩放读起来像气球充气。

### 4. 调试开关 `--ez buildtrace true`

每秒一行，直接给出每座在建建筑的相位，省得靠截图的明暗去猜：

```
build #27 style 2 age 0.48 cut body 0.00 extra 0.40   ← 架体起了四成，建筑还在地里
build #27 style 2 age 0.65 cut body 0.06 extra 0.55
build #27 style 3 age 2.31 cut body 0.89 extra 0.11   ← 建筑顶出到 89%，舱壳只剩 11%
build #27 style 2 age 3.25 cut body 1.00 extra 0.21   ← 架体拆到只剩脚下一圈
```

### 5. 实测

- `docs/v93_soviet_rise.png`（`--ef buildslow 20`）：架体立到一半、建筑只有地面附近一截，
  圈内能看到地板；
- `docs/v93_soviet_inside.png`：建筑升到八成，顶面被切平，能看见内部的穹顶与管线——
  切面是水平的，不是模型缺面；
- `docs/v93_soviet_done.png`：主体 1.00、架体 0.21，只剩地面附近的一圈栏杆；
- `docs/v93_japan_pod.png`：卵舱完整站立（age 0.63，`cut body -1.00 / extra 1.00`）；
- `docs/v93_japan_unpack.png`：age 2.31，`cut body 0.89 / extra 0.11`，建筑顶出到 89%。
- `docs/v93_soviet_cut_1x.png`：**不打 `buildslow`** 的正常节奏（age 2.02，`cut body 0.69`），
  军营的墙升到六成、顶面被水平切平、内部穹顶露出来，架体比它还高一截——
  这张是"切面"最清楚的一张，也是回归检查：1 倍速下相位推进照旧、没有跳变。
- 全程 60 fps（`frame 16.6~16.7 ms`）、`skin 74~137 us`、`animated=71`、无 shader 编译错误。
  被切掉的只是片元，顶点与蒙皮一条都没少，所以帧时间与 V92.1 没有差别。

### 6. 卵舱顶部那截白圆筒：不是显形的问题

顺手把卵舱的贴图查清楚了，结论是**数据限制，不是渲染 bug**：

| 记录 | 尺寸 | 内容 |
| --- | --- | --- |
| `Texture:JUEgg` | 256×256 DXT1（9 级 mip，43844 B） | 日本通用板件图集：铺板、窗排、通风口、警示条，整体偏浅灰（不透明像素平均亮度 139.5） |
| `Texture:JUEgg_D` | 同尺寸、同字节数 | 同一张图的**战损版**（焦黑、碎裂），md5 不同 |
| `Texture:JUEgg_NRM` | 同尺寸 | 法线图 |

`RA3MPK06` 的一条目只带**一个**贴图 blob，而卵舱的三块网格
（`BARRACKSEGG` 2 面 / `EGGBASE01` 806 面 / `GLOWHOVER` 18 面）共用这一张图，
`modelpack` 只能挑一张（这里按候选顺序命中 `Texture:JUEgg`）。图集里没画到的角落是
**不透明的浅灰**，落到那里的部件就发白，跟"没贴图"是同一副样子。
真正的修法是包格式再升一级：`RA3MPK07` 让每个部件带自己的贴图 blob，运行时按
部件分区间多次 `glDrawElements`——这一版没做，记在这里当下一步。

另外两处的部件语义也确认了：`GLOWHOVER` 只有 18 面 / 36 顶点（一块扁光环，z 0.845–8.78），
`BARRACKSEGG` 是 21.15×21.15 的地面片（2 面），所以卵舱的"发光"与"型号标记"都只是贴片，
不是独立材质球。

## V94 — 电脑开到第三处前哨

V81 给电脑加了扩张：家里两座精炼厂之后，挑一片离每座精炼厂都远、还有矿的矿点，
在那里盖一座前哨精炼厂。问题是一个侧只有一个前哨槽位（`aiOutpostX[team]` 单个
`float`，`NaN` 表示还没开），所以整局最多两处矿源——家里的和远处的一处。矿点
采空之后，剩下的车队只能越走越远，收入一路下滑，而玩家的分矿却在一座一座加。

### 1. 三处槽位

`aiOutpostX/Z` 改成 `float[3][AI_OUTPOST_MAX]`，每处前哨记自己的中心；
`aiOutpostCount` / `aiOutpostFree` / `resetOutposts` 三个小工具读它。
连带三处语义一起改：

| 位置 | 原来是 | 现在是 |
| --- | --- | --- |
| 状态行 | `1` 或 `2` 处基地 | `1 + aiOutpostCount` |
| 矿车配额 | `+ (有前哨 ? 1 : 0)` | `+ aiOutpostCount`（每处一辆） |
| 前哨丢失 | 单槽判空后清空 | 逐槽判空，只清坏掉的那一处，日志带槽号 |

### 2. 先架炮，再开下一处

新的 `aiOutpostsUnderGunned`：任何一处已开的前哨炮塔不足两座，就不再批新的
扩张订单。理由是钱：一处前哨精炼厂 $2000，两座基地防御 $800×2，前哨一开就
同时排在队里的话，第二处比第一处的炮塔先落地——一辆突袭车停在空着的矿点边上
就能把刚刚投下去的钱换成对方的战果。实测顺序也是这样：`expands: outpost 2`
之后紧跟两条 `placed sovietbasedefenseground`，然后才是 `plans expansion 3`。

### 3. 实测（cannes，8 个矿点）

```
ai 苏联 plans expansion 1 of 3: ore node 4 at -0.331,0.252 still holds 10000, no refinery within 0.22
ai 苏联 expands: outpost 1 of 3 refinery stood at -0.309,0.306, 0.797 from the base ...
ai 苏联 plans expansion 2 of 3: ore node 5 at -0.674,0.617 ...
ai 苏联 expands: outpost 2 of 3 refinery stood at -0.707,0.599, 1.148 from the base ...
ai 苏联 plans expansion 3 of 3: ore node 2 at -0.854,0.337 ...
ai 苏联 expands: outpost 3 of 3 refinery stood at -0.823,0.293, 1.296 from the base ...
```

三处落在三个不同矿点（4 / 5 / 2 号），离基地 0.797 / 1.148 / 1.296；状态行从
`1 base(s)` 一路报到 `4 base(s)`，之后再没有第四条 `plans expansion`——上限生效。
`--ei startcredits 20000` + `--ef speed 2` 把这条链路压进两分钟，基地自带的那支
部队与基地（地图自己的）让 `ai inherits a base` 分支也顺带跑了一遍。

### 4. 顺带查清：矿点只在 ObjectsList 里有

`economy: N ore nodes, M refineries` 这行只在两者之一非空时打印。战役图
`camp_s01_leningradcanals` 与两张教程图都**不打这行**——它们的 `ObjectsList`
全是道具（人行道、树、栅栏），没有 `OreNode` / `Refinery`：

```
camp_s01_leningradcanals_rao.map   objectlist | grep -i orenode  ->  空
tutorial_controls_smith.map                                     ->  空
camp_a02_cannes_smith.map          ->  8 OreNode, AlliedRefinery x2, SovietRefinery x1
```

所以在 s01 / 教程图上测「电脑扩张」是测不出来的：没有矿就没有精炼厂，没有精炼厂
就没有前哨。真正能跑经济链的是 cannes 这类带矿点的图（`mp` 对战图更多，
`map_mp_2_black1b` 有 10 个）。这条也解释了为什么 s01 上电脑会一直停在
「建造基地 / 发电厂 / 兵营 + 无限出 $100 步兵」——它的 `aiCount(REFINERY) > 0`
永远不成立，矿车那一条根本走不到。

另：`cannes.pak` 是盟军战役包，里面没有苏联矿车的网格，日志明说
`this pack ships no miner model, income stays a drip`，所以这轮 `mined 0`；
收入链本身在 V81 就用带矿车的包验过了。

证据：`docs/v94_outpost2.png`（前哨精炼厂 + 炮塔）、`docs/v94_cannes_top.png`（全景）。

## V95 — 出生点：`MPPositionList` 是幌子，真货是航路点对象

上一版结尾记的待办是「把 `MPPositionList`（cannes 里 126 字节，正好是出生点表）解开」。
这一版先把这句话推翻了，然后才把出生点接上。

### 1. `MPPositionList` 没有坐标

六条记录，每条 21 字节，**在 cannes、2 人图、教程图上逐字节相同**：

```
0e 00 00 00 | 01 00 | 0b 00 00 00 | 01 01 01 ff ff ff ff 00 00 00 00
assetIndex=MPPositionInfo  v=1  size=11   start? human? team?  playerId=-1   ?
```

`playerId = -1` 表示这一席没人，其余字节是席位标记。这是**大厅槽位**表，不是地图坐标——
六条全空的时候它也是 126 字节，所以「126 字节正好」只是巧合。

### 2. 真正的出生点

在整张图里搜 `Player_` 字符串，命中都落在 `ObjectsList` 末尾附近：

```
29 00 00 00 | 03 00 | ad 00 00 00 |        <- Object, v3, 173 字节
x y z angle (4×f32 = 4404.12, 2016.02, 0, 0)
13 00 "*Waypoints/Waypoint"
10 00 01 2a 00 00 64 00 ... 03 34 00 00 05 00 "/team"
                             03 35 00 00 0e 00 "Player_2_Start"
                             01 38 00 00 01 00 00 00
                             03 39 00 00 0e 00 "Player_2_Start"
```

即：出生点是 `*Waypoints/Waypoint` 类型的普通对象，**世界 x/y 就是落点**，名字存在属性
字典里。字典字段的 key 是**地图自己资产名表的下标**（2 人图里是 0x35，cannes 里是 206），
所以不能写死；能写死的是值的形状——字符串字段为
`0x03 <key> 0x00 0x00 <u16 长度> <ASCII>`。`parse_waypoints` 按这个形状逐字段走，
只收 `Player_` 加一位数字再 `_Start` 的名字，其余全丢：

| 地图 | 航路点总数 | 出生点 |
| --- | --- | --- |
| `map_mp_2_black1b`（2 人夜战图） | 2 | `Player_1_Start` @857.5,2015.4；`Player_2_Start` @4404.1,2016.0 |
| `camp_a02_cannes_smith` | 131 | `Player_1_Start` @564.4,3058.9；`Player_2_Start` @702.8,4251.6 |
| `tutorial_controls_smith` | 52 | 无 |

cannes 那 129 个别的航路点叫 `WP - Intro - Cam A - Start`、`Waypoint 91`、
`WPP - Soviet 02 Patrol 01 - Path 01`——都是脚本拐点，在那里落一个基地就是把院子盖在
巡逻线上。所以过滤必须窄。

### 3. 接进场景

- `parse_waypoints` → JNI `nativeMapWaypoints` → `TerrainRenderer.setStartPositions`，
  在 `setTerrain` 之后、`ensureStartingBase` 之前，世界坐标一次性换算成场景坐标
  （与摆位同一套 `WORLD_SCALE = 10`）。
- **玩家**：`baseAnchor` 在一方没有任何单位时改成读 `Player_1_Start`。以前这种情况返回
  相机目标，也就是地图正中——2 人图上等于把基地车送到两家中间。
- **电脑**：`startAi` 里第一台电脑开 `Player_2_Start`、第二台 `Player_3_Start`。
  只有两种情况退回原来的几何环搜索：这一席图上没写（2 人图上两台电脑），或者出生点
  离玩家基地不到 `AI_SPAWN_MIN_APART = 0.22`。后一条是实测逼出来的：cannes 把
  `Player_1` 与 `Player_2` 写在同一座岛上、相距 0.13——那是战役脚本里的友军位，
  照着摆等于在玩家院子里盖房子。
- 出生点本身落水或被建筑压住时，先在半径 0.025 / 0.06 的八个方向上挪，仍不行才用原坐标；
  日志写清楚挪了多少。
- 缩略图每个出生点画一个本阵营色空心圈加中心点，没人用的席位画土色。

### 4. 实测

`tools/bigpack.py` 是新加的小工具（BIG4 写入），把单张 `.map` 包成 `v95_mp.big`
才能让 App 加载对战图——`MapsMultiplayer.big` 没传到设备上。

```
spawn points: Player_2_Start@0.49,-0.10, Player_1_Start@-0.71,-0.10
base: no MCV mesh - standing alliedconstructionyard at -0.710,-0.096     <- 玩家，正是 Player_1
ai 苏联 base at 0.488,-0.096 on the map's Player_2_Start (player base -0.710,-0.096)
ai 苏联 inherits a base on the map, yard at 0.518,-0.096
ai 苏联 placed sovietpowerplant at 0.523,-0.158
```

两台基地各占一头，相距 1.20；电脑在自己那头正常开工（起重机 → 电厂 → 精炼厂）。
第二台电脑（帝国）没有 `Player_3_Start`：

```
ai 帝国 base at 0.572,0.256 (... ; this map has no Player_3_Start), bank 8000
```

cannes 上两个出生点都在同一岛角，于是按新规则退回几何：

```
ai 苏联 base at 0.527,-0.330 (1.373 from player base -0.734,0.216; 2 wet, 2 crowded,
        map 0.92x1.00; Player_2_Start is only 0.13 from the player's base), bank 12000
```

教程图（52 个航路点，没有出生点）照旧：

```
spawn points: none in this map - bases fall back to geometry
ai 苏联 base at -0.250,0.572 (0.889 from player base 0.223,-0.181; 4 wet, 0 crowded ...)
```

60 fps（16.7 ms）、`skin 118 us`、`animated=71`、无 FATAL。
证据：`docs/v95_spawn_west.png`（玩家基地车落在西侧出生点，缩略图左蓝右红两个圈）、
`docs/v95_spawn_ai_east.png`（电脑基地在东侧出生点，提亮后的夜景）、
`docs/v95_minimap_spawns.png`（缩略图放大：蓝圈=玩家席，红圈=苏联席）。

## V96 — 缩略图上的矿点，以及那一大片灰雾到底是什么

V95 结尾记的待办是「`ObjectsList` 里的 `OreNode` 也画到缩略图上」。这半句做完了，
但真正查出来的问题是另一件事：**这块图上原来那片灰雾不是地形，是三千多个道具点。**

### 1. 哪些矿点该画

`oreMarkers()` 返回 `{x, z, 剩余比例}` 三元组，和 `spawnMarkers()` 一样是
**场景坐标**——与矿车开去的 `oreNodes` 是同一批数，不是另算一套。比例来自
`oreReserve[i] / ORE_NODE_VALUE`：

- 满矿 = 1.0，画得最亮最大；挖到一半 = 0.5，暗下去也小一圈；
- `<= 0.02` 的**直接不画**。矿点挖空在地图上本来就该「没有」，画成灰点反而骗人；
- 地图重建时 `oreReserve` 整套重灌，缩略图跟着复位。

画在**单位点之前**：一辆矿车停在矿上，读到的是「那里有车」，而不是「那里有一块牌子」。
金色方片外加一圈半透明深色描边——这条是被实测逼出来的：cannes 是沙地，矿点方块
纯金色在广场上量到 `208,188,132`，背景是 `215,195,136`，几乎同色，肉眼找不到。
加了描边之后才读得出「这是一块被标出来的地」。

### 2. 灰雾：3553 个实例，3353 个是道具

第一版截图里整块缩略图糊着一片灰斑，地形和矿点都看不见。一开始怀疑是地形预览
本身带着「未探索」的灰块，去翻解码链路；真正的原因是 `minimapUnits()`：

```java
for (int i = 0; i < instanceCount; ++i) { ... }   // 每个实例一个点
```

它把**地图上每一个静态实例**都画成一个小圆点，`unitTeam[i] < 0` 的走
`0xFFAAAAAA`（灰）。cannes 的 `instances` 是 3553（`unit pass: 106 of 3553
instances can travel`、`map majority side 1 (169 of 195 sided instances)`），
也就是 3358 个树/石头/栏杆，被画成一片灰点叠在一起——看起来正好像雾。

改法：**只画有阵营的东西**（`unitTeam[i] >= 0`），外加「没有主人但是建筑」的实例
（中立油井这类走过去能用的东西，靠 `unitStructure[i]` 认）。cannes 上 3553 → 195
个点，教程图上 27 → 12 个点。顺带把每次快照给 UI 线程的 `instanceCount*4` 数组
（3553 实例 = 56 KB，每次 invalidate 一份）换成复用的 scratch，只把真正要画的
那几个 copy 出去。

### 3. 顺手量到：cannes 的 20 fps 不是缩略图造成的

改完地图清楚多了，但帧率一点没动，于是按 A/B 拆：

| 条件 | 实例数 | 帧率 |
| --- | --- | --- |
| cannes，正常画 | 3553 | `48~58 ms (17~21 fps)` |
| cannes，`--ez noore true`（不画矿点） | 3553 | `48~58 ms (17~21 fps)` |
| cannes，缩略图只画 195 个点 | 3553 | `48~58 ms (17~21 fps)` |
| 教程图 | 27 | `16.7 ms (60 fps)` |

结论：**慢在三维那 3553 次绘制上**，与缩略图无关，也不是这一版引入的（V94 没记
cannes 的帧率，所以这条一直没被记下来）。按两个数据点估，单个实例约 13 µs，
60 fps 的上限大约在一千三百个实例附近——这是下一轮该做的事（静态道具合批），
先记在这里，不当成本版的战果。

### 4. 实测

日志（只在数量变化时打，不刷屏）：

```
minimap: 8 ore fields, first at 179,234, map rect 15,12 235x255, view at 1632,84
minimap: 195 blips
minimap: 194 blips
```

`first at 179,234` 加上 `view at 1632,84` 就是屏幕坐标 `1811,318`；截图在这个点
采样得到 `(227,206,136)`，正是金色方片。八个矿点在截图里的采样：

```
0 (1812,318) 227,206,136  <- 金色
1 (1807,314) 229,207,137  <- 金色
2 (1664,266)  79,136,200  <- 被玩家单位点盖住
3 (1804,310) 196, 59, 59  <- 被敌方单位点盖住
4 (1726,256) 215,195,136  <- 金色
5 (1685,302) 214,193,133  <- 金色
6 (1669,212)  79,136,200  <- 被玩家单位点盖住
7 (1672,258) 255,216,115  <- 被相机取景框压住
```

八个全画上了，其中四个被画在上层的单位点 / 取景框盖住——这正是「矿点画在单位下面」
的代价，也是它的用意：单位是动的、要先看见。

教程图回归：12 blips、60 fps、无 FATAL；cannes 除帧率外无异常。

证据：`docs/v96_minimap_before.png`（改之前：整片灰雾，地形全被盖住）、
`docs/v96_minimap_after.png`（改之后：地形清楚，西侧三块金色矿点可见）、
`docs/v96_ore_cannes.png`（全景）、`docs/v96_tutorial.png`（教程图回归）。

## V97 — 视锥剔除：cannes 从 20 fps 回到 60

V96 量到「cannes 20 fps、教程图 60 fps，差在三维那 3553 次绘制上」，并把它记成了
下一件事。这一版就解决它——不是靠合批，而是靠**根本不画看不见的东西**。

### 1. 之前为什么慢

`ModelPass.draw()` 对 `instanceData` 里**每一个**实例做一整套：算世界矩阵、
`Matrix.multiplyMM`、若干 `glUniform`、绑贴图、`glDrawElements`。地图上有多少实例
就画多少次，其中绝大多数在相机背后、地图另一头，或者干脆被地形挡住。

两个数据点：cannes 3553 个实例 → `48~58 ms`；教程图 27 个实例 → `16.7 ms`。
摊下来一个实例约 13 µs，也就是 60 fps（16.7 ms）大约只够一千三百个。

### 2. 剔除怎么做

从**递给着色器的同一个矩阵**里抽六个平面（列主序：第 i 行是
`m[i], m[i+4], m[i+8], m[i+12]`，`row3 ± row` 即六个面），归一化后做球测试：

```
r  = (模型的水平半径 + 高度一半) × drawScale × 1.15
中心 = (实例 x, 实例 y + 高度一半, 实例 z)
六个平面全在内 → 画；任一平面外且距离 < -r  → 跳过
```

半径和高度不是估的：`setModels` 时按顶点盒量出 `modelRadius` / `modelTop`，
挑选用的是同一套数（V92 的「点胸口」）。1.15 是给贴边留的余量——贴边突然冒出来
比多画一个更难看。

测试放在**蒙皮之前**：看不见的单位连 skinning 都省了（`skinned` 从 13946 掉到 9466）。
施工架 / 卵舱这类挂在主模型上的额外网格走独立的循环，用同一个答案，不会出现
「建筑没画、架子还在」。`--ez nocull true` 关掉剔除做 A/B，`--ez culldebug true`
会打六平面值和第一个被剔除的实例（含它到该平面的距离）。

### 3. 实测

```
cannes   drawn=67/3554  frame 16.7 ms (60 fps)   <- 之前 48~58 ms (17~21 fps)
cannes   drawn=64/3555  frame 16.7 ms (60 fps)
对战图   drawn=16/348   frame 16.7 ms (60 fps)
教程图   drawn=27/27    frame 16.7 ms (60 fps)   <- 没变，整张图都在视野里
```

**怎么证明没有把该画的东西剔掉**：同一视角、同一帧（`--ez freeze true --ez noanim true`），
开与不开剔除各截一张，逐像素比对：

| 视角 | 差异像素 | 位置 |
| --- | --- | --- |
| 默认俯视 | 1787（>8 灰阶） | 全部在 `y 11..112`、`x 130..275`，即左上角那行内存/温度读数 |
| 拉远 + 抬高（`--ef camdist 0.6 --ef pitch 0.55`） | 1321 | 同上，外加最后一行 5 个像素 |

三维画面本身逐像素一致。左上角那行是宿主机的运行时读数，每次都在变，本来就不该一致。

### 4. 还剩下的

剔除只在「相机只看到一小块」时有效。拉到能看全图那么远，3553 个实例又会全部进视野，
那时还是得靠**静态道具合批**（同模型同贴图的合并成一个 VBO，一次画完）。
这一步没做，先记在这里。

证据：`docs/v97_cull_cannes.png`（cannes 默认视角，60 fps，`drawn=73/3553`）。

## V98 — 九张图逐张过一遍：全解析、全 60 fps，两处旧说法要改

前面每一版都是在**一张**图上验的（教程图、cannes、对战图各一次），「其它图能不能
跑」一直是靠推断。这一版把它变成可重复的：`tools/map_sweep.sh` 把设备上每个 `.big`
里的地图**逐个起独立进程**跑一遍，等 N 秒后从日志里取三样东西——地形解析结果
（`GLES terrain WxH … objects=N`）、矿点数（`economy: N ore nodes`）、帧率。
一张图解析失败不会藏在上一张的日志里，因为每次都是 `am force-stop` + 新进程。

### 结果

| 地图 | 地形 | 实例数 | 矿点 | 帧率 |
| --- | --- | --- | --- | --- |
| `tutorial_controls_smith` | 235×310 | 2156 | 0 | 60 |
| `tutorial_basebuilding_smith` | 360×510 | 1702 | **6** | 60 |
| `tutorial_unitfunctions_smith` | 560×260 | 1164 | 0 | 60 |
| `tutorial_advanced_smith` | 360×360 | 1963 | **1** | 60 |
| `tutorial_protocols_smith` | 360×360 | 2085 | **1** | 60 |
| `tutorial_aicommander_smith` | 360×285 | 2906 | **1** | 60 |
| `camp_a02_cannes_smith` | 585×635 | 7729 | 8 | 60 |
| `camp_s01_leningradcanals_rao` | 410×410 | 4605 | 0 | 60 |
| `map_mp_2_black1b` | 592×460 | 3369 | 10 | 60 |

九张图、三百到七千七百个实例、地图尺寸从 235×310 到 592×460，全部 60 fps、无 FATAL。
V97 的视锥剔除在这里起作用：实例数不再是帧率的直接威胁。

### 改两处旧说法

1. **「教程图没有矿点」不成立。** V94 只查了 `tutorial_controls_smith` 和
   `tutorial_unitfunctions_smith` 两张，就写成了「两张教程图都不打这行」。实际六张
   教程图里有四张带矿点（`tutorial_basebuilding_smith` 6 个、`advanced` / `protocols` /
   `aicommander` 各 1 个）——所以电脑的经济链在基础建造那一关就能跑起来，不必非去
   cannes。s01 确实没有矿点（0），这一条没错。
2. **s01 的地图条目名带一层同名目录。** 写成
   `data/maps/official/camp_s01_leningradcanals/camp_s01_leningradcanals_rao.map`
   会得到 `native terrain ERROR: parse failed`；正确的是
   `data/maps/official/camp_s01_leningradcanals_rao/camp_s01_leningradcanals_rao.map`。
   地图条目名必须以 BIG 索引里的原字符串为准，不能按「文件夹 = 关卡号」去拼。
   （对战图 `v95_mp.big` 同理：反斜杠写法也会解析失败，用正斜杠。）

### 脚本

```bash
tools/map_sweep.sh            # 默认每张图等 12 秒
tools/map_sweep.sh 15         # 慢机型可以加长
ADB=/path/to/adb tools/map_sweep.sh
```

地图清单写在脚本里的 `MAPS` 数组（`big|地图条目|模型包`），加图只需加一行。
输出是一张四列表：地形尺寸、实例数、矿点数、帧率；解析失败会直接打成 `PARSE-FAIL`。

## V99 — 静态道具合批：把三千次绘制压成几百次

V97 的剔除只在近距离管用；镜头拉到能看见整张地图时，3553 个实例又全部进视野，
那次记下的待办就是「静态道具合批」。这一版做完了，同时也把 V93 以来一直写错的
一个调试参数挖了出来。

### 1. 哪些东西可以烘

场景里的树、石头、栏杆没有阵营、没有剪辑、没有建造比例，也不是建筑——它们的
变换在建图那一刻就定死了。判据（`ModelPass.batchable`）：

- `unitTeam < 0`（没有阵营色，`uPass` 恒为 0）
- 不是 `unitMove`（会走的单位一秒都不能烘）
- 不是 `unitStructure`（建筑会被打坏、会被占，几何不能锁死）
- 模型没有剪辑（`clipCurrent < 0`，否则每帧都要重新蒙皮）
- 没有建造缩放、没有建造切面、没有附加网格（施工架、卵舱）
- 模型带贴图（没贴图的那几个盒状道具留在老路径上，这样合批的收益才是干净的）

cannes 上 3553 个实例里有 3328 个满足条件。

### 2. 烘进世界坐标，但法线不转

每个实例的变换是 `T(x,y,z) · Ry(-yaw) · S(scale)`，烘焙时直接算：

```java
final float ca = (float) Math.cos(-yaw), sa = (float) Math.sin(-yaw);
vb.put(x + (ca * px + sa * pz) * scale);
vb.put(y + py * scale);
vb.put(z + (-sa * px + ca * pz) * scale);
```

**法线保持网格空间，不跟着转**。这不是省事，是刻意的：现存的逐实例路径也只把
旋转放进 MVP，法线从未跟着转，所以整张地图的植被光照其实一直是"模型朝北"的。
烘焙时如果顺手把法线转正，画面会变好一点，但 A/B 就不再是同一张图，"合批有没有
画错"这个唯一能查的问题会被光照差异盖掉。等哪天单独修这个（记在下面），再一起改。

### 3. 一个模型一整块不行，要按地图切格

第一版按模型合并，结果**近距离反而变差**：cannes 上 36 个块在视野里，画了 2273 个
道具——因为一个模型的包围球罩住整张地图，只要看见一棵树就把整片林子都提交了。

改成先按地图格子切：世界盒是 -1..1，固定 6×6 格，每格一个块，单块半径 0.13~0.46。
效果立刻出来：

| cannes，默认视角 | 可见块 | 块内道具 | 逐实例绘制 |
| --- | --- | --- | --- |
| 不切格（每模型一块） | 36/64 | 1823 | — |
| 固定 6×6 格 | 28/470 | 159 | 12 |

少于 12 个放置的模型不切（切了只是多几次绘制）。顶点数超过 60000 的块再按
`BATCH_VERTEX_LIMIT` 二次切，因为索引是 `GL_UNSIGNED_SHORT`。

### 4. 内存：第一次直接把进程干掉了

32 MB 预算、默认堆上限 256 MB 的机器上：

```
java.lang.OutOfMemoryError: Failed to allocate a 923667 byte allocation
    with 62096 free bytes and 60KB until OOM, target footprint 268435456
    at com.qzrsa.ra3port.gles.ModelPass.bakeModel(ModelPass.java:1247)
```

三处改动：

1. `android:largeHeap="true"`——这是游戏，几万个解码后的顶点 + 一份合并副本，
   256 MB 的成长上限不够；
2. 预算改成动态：`min(64 MB, 剩下堆的一半)`，实测合并 44.9 MB 后还剩 236 MB；
3. 整个烘焙包在 `try { } catch (OutOfMemoryError)` 里：拿不到就退回逐实例路径并打
   一行日志。合批是优化，不是功能，不该让进程陪葬。

### 5. 实测

cannes，`--es lookat 0,0 --ef camdist 3.0 --ef pitch 1.45`（整张地图入画）：

| | 帧率 | 绘制调用 | 提交实例 |
| --- | --- | --- | --- |
| `--ez nopropbatch true`（老路径） | `48.5 ms (21 fps)` | 3553 | 3553 |
| 默认（合批） | `33.3 ms (30 fps)` | 470 + 225 | 3553 |

默认视角两边都是 60 fps；合批这边是 `draws=115+12 merged=3328`。

**全图视角仍然只有 30 fps**，而这一次能定性：48.5 → 33.3 省掉的是每实例的绘制开销
（约 13 µs × 3328 ≈ 43 ms 里的一大半），剩下 33 ms 与绘制次数无关——470 次和 297 次
绘制实测同为 33.3 ms，说明瓶颈在顶点/填充，不在调用。再往下要 LOD／远景 impostor，
不是合批能解决的。

### 6. 画面对得上

同一机位（`freeze` + 关闭战斗）下开/关合批各截一张，逐像素比：1920×1080 共 2.07 M
像素，差值 > 8 的有 880 个（0.04%），全部落在左上角宿主机读数与信息文字那几行，
以及地物边缘的亚像素；两块差异最密的区域放大到 480×480 后肉眼完全一致。

证据：`docs/v99_batch_near.png`（默认视角）、`docs/v99_batch_wide.png`（整图俯视）、
`docs/v99_batch_tutorial.png`（教程图回归）。

### 7. 顺手纠正：`--ef camdist` 单用是空操作

这一轮一开始按老习惯写 `--ef camdist 2.4` 想拉远，帧率一点没变，日志里
`camera: distance 0.160` 戳穿了真相：`camdist` 只在 `--es lookat` 分支里被读取
（`if (camDist > 0f) renderer.setCamDistance(camDist)`），单写等于没写。README 的
"拍照三件套"那条已经改成 `--es lookat <x,z> --ef camdist …`。

### 8. 回归

`tools/map_sweep.sh` 九张图全部 60 fps、无 FATAL、无 OOM：教程图 1164~2906 实例、
cannes 7729、s01 4605、对战图 3369。教程图合并后仍然是 `60 fps`。

### 9. 下一步（按优先级）

- 植被法线跟着实例旋转（现在整图的光照方向是错的，但改之前先单独做一版 A/B）。
- 全图视角 30 fps 的剩余部分是像素/顶点，不是绘制：远景道具要 LOD 或 impostor。
- 预算外的 225 个道具是模型特别大的那几类，逐实例画仍然够快；如果以后要全烘，
  得让它们走「一个模型一条 VBO + 实例矩阵」的路子，而不是世界坐标烘焙。

## V100 — 先把「瓶颈在顶点」证死，再让远景道具变盒子

V99 结尾写了「剩下 33 ms 与绘制次数无关，瓶颈在顶点/填充」。这句话这一版被推翻了
一半：**填充几乎不占**，占的是顶点提交。先测，再改。

### 1. 帧时间被垂直同步量化了

`onDrawFrame` 里的帧时间是两次进入之间的墙钟差，所以屏幕 60 Hz 时它只会落在
16.6 的整数倍附近。整图视角一直打印 `33.3 ms (30 fps)`，看着像「正好 30 帧」，
其实是「真实耗时落在 17~33 之间，被进到 33.3」。

两个开关把它拆开：

- `--ez finish true`：帧末 `glFinish()`，CPU 必须等 GPU 画完，测出来的才是真耗时；
- `--ef res 0.5|0.25`：`glViewport` 缩到四分之一/十六分之一像素，只有填充变小，
  顶点数、绘制次数一切不变。

cannes 整图机位（`--es lookat 0,0 --ef camdist 3.0 --ef pitch 1.45`）：

| 配置 | 帧时间 | 提交顶点（道具+地形） | 绘制 |
| --- | --- | --- | --- |
| 默认 | 33.9 ms (30 fps) | 1.78 M + 555 k | 470 + 225 |
| `finish` | 56.7 ms | 同上 | 同上 |
| `finish` + `res 0.5` | 49.4 ms | 同上 | 同上 |
| `finish` + `res 0.25` | 45.0~47.9 ms | 同上 | 同上 |
| `finish` + `nocull` | 66.5 ms | 同上 | 同上 |
| `nopropbatch`（不合并） | 48.7 ms | 同上 | 3553 |

结论三条：

1. 像素从 2.07 M 降到 0.13 M，只省下 9~12 ms —— **填充不是主项**；
2. 合并把绘制从 3553 降到 695，省下 15 ms，约 5 µs 一次调用 —— 绘制次数是次项；
3. 顶点数一个没动，帧时间就下不去 —— 主项是**提交的顶点**（1.78 M 个道具顶点）。

顺带纠错：`nocull` 反而更慢（66.5 vs 56.7），因为它在整图机位下把 470 个块
全部提交，剔除本来是免费的。

### 2. 远景道具：包围盒替身

一格的树在整图里只有几个像素，它的 500 多个顶点一个都看不出来。所以：

- 建图烘合批时，**同一个格子里再烘一份盒子**：每个道具八个顶点、三十六个索引，
  位置尺寸直接用模型自己的包围盒（`modelBox`：xyz 各 min/max，在 `setModels`
  里顺手量出来），颜色用这张贴图的均值（`modelVoid`，白色 1×1 贴图 + `uTint` 实现）；
- 盒子四角的法线朝外偏上，光照后像一团而不是一个立方体；
- 什么时候用它：**按格子**判断，取模型自身半宽在屏幕上的直径
  `2·hw·pxPerUnit/距离`，小于 `LOD_PX = 10` 像素就画盒子。按格子而不是按实例，
  是因为一格必须一次绘制；判据用模型尺寸而不是格子半径，否则一个格子几百像素宽
  永远不会触发；
- `pxPerUnit = 视口高 / (2·tan(fov/2))`，由渲染器每帧交给 ModelPass。

不写进盒子的两件事：yaw 丢掉了（正方形管子绕 Y 转还是它自己），法线不随实例转
（和 V99 的烘焙保持一致，等单独那版一起改）。

### 3. 实测

同样的机位、同样的旗标：

| 整图视角（cannes） | 帧时间 | 顶点 | 盒子 |
| --- | --- | --- | --- |
| `--ez nolod true` | 33.5 ms (30 fps) | 1.78 M + 555 k | 0 |
| 默认（LOD 开） | 21.9 ms (46 fps) | 0.81 M + 555 k | 369 格 / 2955 个道具 |

默认视角两边都是 60 fps，只有 11 格（218 个道具）落到盒子上，帧时间一致
（16.6 / 16.7 ms）——近景没有被牵连。

### 4. 画面对得上多少

同一机位 `freeze` + `noanim` + `combat false` 各截一张逐像素比：

| 视角 | 差异 > 8 的像素 | 占比 |
| --- | --- | --- |
| 整图 | 19 596 / 2.07 M | 0.95% |
| 默认（近景） | 1 152 / 2.07 M | 0.06%，全部在 y<111 那条顶栏（宿主机读数文字） |

整图的 0.95% 全落在道具自己的几像素范围里：把差异最密的一块放大三倍看，左边
（盒子）少了树冠的层次、几个小物件变成平色的方块，其余地形、建筑、单位完全一致。
这是「十个像素的树」能留住的全部信息，所以这个阈值就停在这里。

证据：`docs/v100b_wide_on.png` / `v100b_wide_off.png`（整图）、
`docs/v100_lod_pair.png`（差异最密处 3× 并排）、`docs/v100b_near_on/off.png`（近景）、
`docs/v100_mid.png`（中距离，191 格在画盒子，没有可见的切换圈）、
`docs/v100b_tutorial.png`（教程图回归）。

### 5. 还剩下什么

整图 21.9 ms 里，顶点仍是 0.81 M + 555 k：地形一家就 555 k，四个顶点属性每个都要
走一遍变换；道具这边剩下的 289 个（未满足合批条件）+ 225 个（预算外的大模型）
也还在。下一步按性价比排：

- 地形 555 k 顶点是网格分辨率的直接结果，降一半就省一半，但要先确认画面能接受；
- 那 225 个大模型改「一条 VBO + 实例矩阵」，能连顶点一起省（现在是每实例一份）；
- 植被法线跟着实例转（光照方向错，单独一版 A/B）。

## V101 — 太阳跟着实例的偏航转

V99 记过一条：「法线保持网格空间不转，整张地图的植被光照其实是模型朝北」，
并注明改动前要先单独做一版 A/B。这一版就是那版。

### 1. 错在哪

顶点着色器里 `ndl = dot(normalize(aNormal), normalize(uLightDir))`：`aNormal` 是
**网格空间**的法线，`uLightDir` 是**世界空间**的太阳。实例的旋转只进了 MVP，
没进法线，所以一棵树转到任何朝向，受光面都留在原地。

### 2. 怎么改（两条路径必须同时改）

设实例偏航为 `yaw`，模型矩阵按 `Ry(-yaw)` 转。要让
`dot(n_mesh, L_mesh) == dot(n_world, L_world)`，只能是 `L_mesh = Ry(+yaw)·L_world`：

- **逐实例路径**：每次绘制多一条 `glUniform3f(uLightDir, …)`，
  `L_mesh = (ca·Lx − sa·Lz, Ly, sa·Lx + ca·Lz)`，其中 `ca = cos(−yaw)`,
  `sa = sin(−yaw)`（和位置用的同一对常数）。建筑附加网格（施工架、卵舱）也走同一段。
- **合批路径**：几何已经烘在世界坐标，法线在烘焙时用同一个 `Ry(−yaw)` 转一次，
  绘制前把 `uLightDir` 复位成世界太阳。远景色块的法线是放射状的，本身与朝向无关。

验算一例：网格法线 `(1,0,0)`、`yaw = 90°` → `ca=0, sa=−1`，世界法线变成 `(0,0,1)`；
`L_mesh = (Lz, Ly, −Lx)`，与 `(1,0,0)` 点乘得 `Lz`，正是 `dot((0,0,1), L)`。对得上。

### 3. 两条路径画得一样吗

同一机位（cannes 码头，`--es lookat -0.15,0.12 --ef camdist 0.9 --ef pitch 0.85`，
`freeze`+`noanim`）开/关合批各截一张逐像素比：**1 790 / 2.07 M（0.086%）**，
余量全在边缘抗锯齿——说明烘焙法线和逐实例旋转太阳给出的是同一张图。

### 4. 改前改后

同一机位 `--ez nolightyaw true`（还原旧行为）对比默认：**111 893 / 2.07 M（5.4%）**
像素不同，全部是道具自身的明暗变化——围栏的板面、沙袋、棕榈的树冠不再千篇一律地
朝着同一个方向受光。帧时间 18.6 ms 对 18.7 ms，一个 uniform 的代价在噪声里。

证据：`docs/v101_light_on.png` / `v101_light_off.png`、`docs/v101_light_pair.png`
（差异最密处 ×2 并排）、`docs/v101_merged.png` / `v101_unmerged.png`（一致性校验）。

回归：`tools/map_sweep.sh` 九图全部 60 fps。

### 5. 下一步

- 地形 555 k 顶点是整图视角剩下的最大一块（网格分辨率的直接结果）。
- 预算外的 225 个大模型改「一条 VBO + 实例矩阵」，省的是每实例一份顶点内存。

## V102 — 六张教程图逐个看过：两处山崖贴图，外加一个被证伪的猜测

一直记着「五张教程图未逐个验证」。这一版把它们逐张起进程截图看了一遍，没改代码，
记两个问题和一个被数据推翻的猜测。

### 1. 先查了一个猜测：边界格是不是「没有 tile」被当成 0 号

`tutorial_advanced` 的地图北缘有一条紫红色带，块状边缘、断续阶梯，第一眼像
「没有 tile index 的格子被兜底成了 0 号图集块」。为此在 `buildMesh` 里加了统计和
「向邻近格借 tile」的兜底，跑起来一看：

```
（没有 terrain tiles 这一行——bare = 0）
```

**整张图没有一个格子是空 tile**。紫带不是兜底错，这条兜底分支一次都不会执行，
于是把它回退了：留一段永不运行、也没有任何地图验证过的代码，比不留更糟。

### 2. 真正的原因：陡坡上的一张地面贴图被拉直了

紫带（`tutorial_advanced` 北缘）和 `tutorial_aicommander` 中间那根竖条纹「墙」，
形状都是**平行四边形**，而地面格是轴对齐的方块——说明它们不在水平面上，而是在
**崖面上**。地形每个格子只取一个 tile 的 UV 铺满整个四边形，坡一陡，这张地面贴图
就被沿坡拉长，颜色也随之走样（紫带那张恰好抽到一块偏紫的图集块）。

零售版在陡坡上换的是崖面贴图/暗化，这属于「按坡度改 shading」的事，不是 tile
索引的 bug。登记为待办，不在这一版动。

### 3. 结论

- 六张教程图（controls / basebuilding / unitfunctions / advanced / protocols /
  aicommander）全部起得来、60 fps、无 FATAL；
- 待办：陡坡按坡度换贴图或压暗（`tutorial_advanced` 北缘、`tutorial_aicommander`
  中部崖壁是现成的两张对照样本）。

## V103 — 静态几何搬进显存，顺手把「帧率读数」这个谎拆了

V100 把「瓶颈在顶点提交」证出来了，却没有说为什么不提交也这么贵：顶点一直住在
`ByteBuffer.allocateDirect` 里，那是客户端内存，驱动每帧都要把它整块拷进显存才
能开始画。地形一份 25.4 MB，合批道具一份 46 MB，近景一帧拷 40 多 MB。

### 1. 缓冲对象

`glGenBuffers` / `glBufferData` 一次，之后每帧只 `glBindBuffer`：

- **地形**：`mesh` 建完就上传，按数组身份判断「换图了没有」，换图重新上传，
  上报 `terrain VBO: 25.4 MB on the GPU (555384 verts)`；
- **合批道具与远景盒子**：第一次画到某一格时上传，然后把 Java 那份扔掉
  （`ensureStaticVbo` 里 `verts[b] = null`）—— 显存已经拥有了它，两份都留着才是
  当初需要「合批预算」的原因。整图视角 `gpu=49.0MB/540`（540 次上传）；
- **模型网格**：没有动画的模型（道具、建筑）上传一次，动画模型仍然逐帧蒙皮，
  留在客户端数组里；换地图（`setModels`）时把旧的显存副本全部 `glDeleteBuffers`。

两条路径混用有个必须写下来的坑：**绑定了缓冲对象之后，`glVertexAttribPointer`
最后一个参数就变成字节偏移**，再传 `FloatBuffer` 会把它的地址当成偏移读，画面直接
变成乱三角形。所以 `bindClientArrays` 先把 `GL_ARRAY_BUFFER` 和
`GL_ELEMENT_ARRAY_BUFFER` 解绑回 0，`unbindArrays` 在每次切回客户端绘制前再解一次。

### 2. 帧率读数一直是谎的

顺手发现上一版留了个错：帧时间是两次进 `onDrawFrame` 的墙钟间隔，而 GPU 是流水线，
CPU 把命令交完就返回，于是**整图视角不带 `finish` 打印 `16.6 ms / 60 fps`，带
`finish` 是 32 ms**。V100 表里的「21.9 ms (46 fps)」就是这种读数，它证明不了任何
帧率，只能证明「CPU 提交时间短于 16.6」。以后所有帧时间结论一律带 `--ez finish`。

### 3. 实测（cannes，都带 `finish`）

整图机位 `--es lookat 0,0 --ef camdist 3.0 --ef pitch 1.45`：

| 配置 | 帧时间 | 提交顶点（道具+地形） | 绘制 |
| --- | --- | --- | --- |
| 客户端数组（`novbo`） | 45~50 ms | 0.81 M + 555 k | 470 + 225 |
| 显存缓冲对象 | 32~36 ms | 同上 | 同上 |
| 显存缓冲 + `res 0.25` | 25.1 ms | 0.54 M + 555 k | 同上 |
| 显存缓冲 + `nopropbatch`（3553 次绘制） | 60.0 ms | 1.78 M + 555 k | 0 + 3553 |

默认视角（近景）：

| 配置 | 帧时间 |
| --- | --- |
| 客户端数组 | 18.6~19.6 ms |
| 显存缓冲对象 | 16.7 ms —— 真 60 fps |

三条结论：

1. 一帧省 13 ms，且**顶点数一个没变**——省的是「驱动把客户端数组拷进显存」这件事，
   和 V100「瓶颈在提交」是同一件事的两半：不是顶点多，是每帧都在重新搬运它们；
2. `res 0.25`（像素降到 1/16）再省 7~10 ms，说明剩下的大头仍然是顶点与填充各半，
   但注意这一栏远景盒子触发得更多（`far=459/3304`，判据按屏幕像素算），不是纯填充对比；
3. 不合批时 3553 次绘制 = 60 ms，合批 + 显存两条加在一起才是现在的 32 ms。

### 4. 画面对得上多少

同一机位 `freeze` + `noanim` + `combat false`，`novbo` 开/关各截一张逐像素比：

| 视角 | 差异 > 8 的像素 | 占比 | 位置 |
| --- | --- | --- | --- |
| 整图 | 1280 / 2.07 M | 0.06% | 全部在左上角 (130..274, 11..112)，宿主机读数文字 |

场景里一个像素都没变。这说明上传的字节和原来客户端数组里的是同一份，没有错位。

### 5. 附带收益：合批不再吃 Java 堆

上传之后 Java 那份被扔掉，帧日志里 `heap=221 MB`（largeHeap 512 MB 里剩的）。
V99 当时因为 256 MB 堆只剩 6 万字节而 OOM、不得不砍掉 225 个大模型组；现在
合批占的是显存，Java 堆只剩「烘焙那一瞬间」的临时峰值。预算暂时不动（它守的正是
那个瞬时峰值），但「砍掉的组」现在只是一次性成本，下一版可以把预算调大试。

### 6. 九图回归

`tools/map_sweep.sh` 九张图全部 60 fps，教程图截图正常。证据：
`docs/v103_wide_gpu.png` / `v103_wide_cpu.png`（整图开/关）、`docs/v103_tutorial.png`。

### 7. 顺手试了「把合批预算调大」——没用，退回

显存化之后合批不再长期占 Java 堆，看起来可以放宽那个 64 MB 的天花板。改到
128 MB 重跑 cannes 整图：`draws=470+225 merged=3328`、`gpu=49.0 MB`、帧时间
30~36 ms，**和 64 MB 一模一样**，日志里也没有 `budget cut` 了。

也就是说整图那 225 次逐实例绘制根本不是预算砍掉的，而是**根本不合条件**的道具
（只摆了一个的、有阵营的、会动的、没贴图的）。64 MB 从来没在这张图上成为约束，
放宽它只是把「烘焙瞬时峰值」的风险翻倍而收益为零，所以退回 64 MB，把这个否证
留在注释里，省得下次有人再试。

## V104 — 把帧时间的账摊开，结果和前三版的假设都不一样

V100 到 V103 一直在说「瓶颈是提交顶点」，一路把静态几何从客户端内存搬进显存。
这一版先不优化，只把整图机位的 33 ms 拆开算，结果发现前几版优化的是一块小头。

### 1. 四个开关，一条一条减

新增 `--ez noterrain`、`--ez noprops`、`--ez nologic`，cannes 整图机位
（`--es lookat 0,0 --ef camdist 3.0 --ef pitch 1.45`，全部带 `--ez finish`）：

| 配置 | 帧时间 |
| --- | --- |
| 全帧 | 33.5 ms（30 fps） |
| 去掉道具 | 16.7 ms |
| 去掉逻辑（AI / 战斗 / 建造队列） | 37.4 ms |
| 只剩水面与 HUD（再去掉地形） | 16.6 ms |

两句话：**地形那半个百万顶点值不到 2 ms，逻辑几乎为零，道具占 21 ms。**
V100 表格里「地形 555 k 顶点是单项最大，降一半省一半」的推断是错的——它从来没
成为过瓶颈，只是一直被整块提交。

地形单独的干净数字来自无动画对照组：整图机位 `noanim` 时地面在 18.6 ms、去掉
地面 16.7 ms（这已经是垂直同步下限），所以 **地形 ≤ 2 ms**。

### 2. 顺着道具再切两刀，两把都崩了

- **填充假说**：`--ef res 0.25` 只画 1/16 像素，35.2 → 25.1 ms。填充值约 10 ms，
  是大头之一，但那是分辨率的事，不是几何能改的。
- **overdraw 假说**：`--ez noalpha true` 关掉所有模型的 alpha 裁剪。片元着色器里
  的 `discard` 会让驱动放弃提前深度测试，三千棵树每帧都在给看不见的像素着色——
  听起来完全说得通。实测 37.6 对 38.6 ms，**没有差别**，假说否证，代码没有留下。

### 3. 真正的大头：动画单位每帧重新蒙皮

对照组一跑就露了：`--ez noanim true`（画 bind pose，`clipCurrent` 全为 -1）时，
同一个机位是 **18.6 ms**，比动画在跑的 33.5 ms 少了 15 ms。

原因不在动画采样，而在绘制路径：静态模型 V103 已经进了显存，**动画模型的顶点
每帧蒙皮进一个 per-instance 的客户端缓冲，再整块交给驱动**。整图上 225 个逐实例
绘制里有 190 个是带动画的单位，每个都是「native 蒙皮约 150 μs + 几十万顶点从
Java 内存拷进显存」。

### 4. 两个改法，一个图省事、一个真省钱

**地形分块 + 视锥剔除。** 建网格时按 32×32 quad（64×64 格）切块，每块记下顶点
区间和包围球，绘制时按六个裁剪平面剔除。cannes 默认视角：100 块里画 26 块，
地形顶点 **555 384 → 159 744**；逐像素比对差 562 个（0.027%，全落在左上角宿主机
读数框内，地形区域零差异）。整图机位 100/100 全画，和改之前一样。

**远处单位的姿态冻结，且共享一份。** 屏幕上直径不到 60 px 的单位，一步动画是一两
个像素的事，所以：

- 同一个模型的这类实例**共用一份冻结姿态**（按模型建，取动画第 0 帧），不再是每个
  实例一份；
- 这份姿态**上传到缓冲对象一次**，之后照静态网格一样从显存画。

第一版只做了「冻结」没做「上传」，33.5 → 33.5 ms，一动不动；加日志才看见
`held=190/0`——190 个实例在用冻结姿态，**没有一个是从显存画的**。原因是
`ensureModelVbo()` 开头就拒绝所有带动画的模型（「它们的顶点会变」），而冻结姿态
恰恰是「顶点不变」的那个特例。补一个只上传索引的 `ensureModelIbo()`：动画模型的
三角形本来就不变。

修完：**整图机位 33.5 ms（30 fps）→ 19.5~21.2 ms（47~51 fps）**，日志 `held=190/190`。

### 5. 画面对得上多少

同一机位、`--ez freeze`、`--ei frame 5`（把动画钉在第 5 帧，两次截图才可比）：

| 视角 | 差异 > 8 的像素 | 占比 |
| --- | --- | --- |
| 整图 | 1 464 / 2.07 M | 0.07% |
| 中距（camdist 1.6） | 1 623 / 2.07 M | 0.08% |

差异全部落在单位自己身上：冻结姿态用的是第 0 帧，屏幕上那些单位只有几像素宽，
看上去就是「站着」。默认近景视角 `held=0`，一个单位都没被牵扯，仍是 16.7 ms
真 60 fps。

### 6. 账本（cannes 整图机位，全部 glFinish）

| 项 | 量级 | 说明 |
| --- | --- | --- |
| 动画单位 | ~15 ms | 每帧蒙皮 + 客户端上传，这版削到只剩 35 个近处实例 |
| 填充 | ~10 ms | 2.07 M 像素，`res 0.25` 才能省，不是几何问题 |
| 绘制次数 | ~5 ms | 695 次，要更少得上实例化绘制 |
| 地形 | < 2 ms | 555 k 顶点，分块后默认视角只交 160 k |
| 逻辑 / HUD | ~0 | 关掉 AI 与战斗，帧时间不动 |

整图 19.5 ms 之后，下一块大的就是填充；填充要么降分辨率（真糊），要么少画。
九图回归全部 60 fps（`tools/map_sweep.sh`）。

证据：`docs/v104_near_on/off.png`（地形剔除 A/B）、`docs/v104_wide_on/off.png`、
`docs/v104_mid_on/off.png`（姿态冻结 A/B，固定动画第 5 帧）。

## V105 — 崖面那条「紫带」不是崖面，是四张没加载的沥青贴图

V102 把 `tutorial_advanced` 北缘那条淡紫带诊断成「陡坡上的地面贴图被沿坡拉直」，
并登记为「按坡度换贴图或压暗」。这一版先去量坡度，量出来才发现判断是错的。

### 1. 先量坡度：那条带根本不陡

在 `buildMesh` 里给每个 quad 记一个 `1 - normal.y` 直方图：

```
terrain slope: 32041 quads - flat 96.5% gentle 1.2% steep 1.9% wall 0.4%
```

淡紫带占了画面很大一块，可全图只有 2.3% 的 quad 是陡的。把机位拉到那条带跟前
（`--es lookat "-0.55,-0.6" --ef camdist 0.18`）放大看：**紫色区域是水平的、没有
任何贴图细节**，边界是阶梯状但那是高度场的台阶，不是崖面的坡度。所以它不是「被
拉长的贴图」，是一块**纯色地砖**。

### 2. 纯色从哪来：按名字查贴图

建图时数每个图集块被多少格用到、块内亮度标准差多少（`logTileStats`），每块只占
1.0%，这张图 23 张纹理各 64 个 sub-cell，用得确实很散，统计本身没结论。换一条路：
**查贴图在不在 Terrain.big 里**（`tools/terrain_tex_map.py`）：

```
[ 4] Asphalt05         MISSING -> palette
[ 5] Asphalt02         MISSING -> palette
[ 7] Pavement_Geneva02 MISSING -> palette
[22] Asphalt03         MISSING -> palette
```

四张，覆盖 8 554 格 = 全图 6.6% 的格子。它们掉进 `palette_color()` 的兜底分支，
而这条分支对认不出类别的名字给的是 **FNV 哈希出来的浅色**——于是「沥青」变成了
淡紫。名字认不出有两层原因：

- `Asphalt05` 在包里叫 `art\terrain\tmisc_asphalt05.tga`（多了 `misc_` 前缀）；
- `Pavement_Geneva02` 在包里叫 `tpave_geneva02.tga`（`pavement` 缩成 `pave`）。

### 3. 修法：两条改名规则 + 兜底色

`find_terrain_tga` 原来是「归一化完全相同 / 加一个 `t` 前缀 / 同族首尾数字不同」。
现在加了两条，且都要求唯一命中：

1. **后缀命中**：包里的名字以地图里的名字结尾（`tmisc_asphalt05` ⊃ `asphalt05`），
   且必须只有一个候选（`05` 单独会撞上一串族名）；
2. **`pavement` → `pave` 改写**：`Pavement_Geneva02` → `pavegeneva02`。

兜底颜色也从「哈希浅色」换成中性土灰 (124,118,106)，并打 `missing: …`。理由很直接：
一块淡紫看着像「有意的地砖」，一块土灰看着像「缺了」，而缺了的事实写在日志里。

修完九张图的命中率：

| 地图 | 纹理 | 命中 | 靠改名/同族 |
| --- | --- | --- | --- |
| tutorial_controls | 18 | 18 | Heidel09(alias)、Gibraltar5(family) |
| tutorial_basebuilding | 30 | 30 | Heidel09(alias)、SteelDeck01(suffix) |
| tutorial_unitfunctions | 30 | 30 | CapeCod01(alias)、Asphalt02(suffix) |
| tutorial_advanced | 23 | 23 | Asphalt05/02/03(suffix)、Geneva02(alias) |
| tutorial_protocols | 34 | 34 | Gibraltar1/2/3(family) |
| tutorial_aicommander | 28 | 28 | — |
| cannes | 45 | 45 | Amsterdam03、Heidel07、Geneva01(alias) |
| s01_leningrad | 40 | 40 | Geneva01/05(alias)、Asphalt01(suffix) |
| mp_2_black1b | 46 | 46 | SteelDeck01(suffix) |

### 4. 顺手把陡坡的贴图也换了

淡紫带解决之后，`tutorial_aicommander` 中部那道真正的崖壁还在：近垂直的 quad 顶着
脚下那张草皮贴图，被沿坡拉成竖条纹。地图自己通常带岩石/砾石/崖壁贴图，所以：

- 坡度 `1 - normal.y > 0.38`（约 70°）的 quad 改用按名字找到的第一张
  `cliff/rock/stone/gravel/boulder/rubble` 纹理，**保留原 cell 的 sub-cell**
  （否则整面墙会平铺同一个 32 px 方块）；
- 找不到这类贴图的地图（`tutorial_controls`、`tutorial_aicommander`）退回按坡度
  压暗 + 去饱和，`1 - normal.y` 在 0.25~0.62 之间线性淡入。

实测各图换贴图的 quad 占比：cannes 1.6%、s01 3.2%（那确实是真的 `Cliff_CapeCod01`）、
mp_2 2.1%、advanced 0.4%、aicommander 0 张（退回着色）。`--ez nocliffshade true`
把换贴图与着色一起关掉做 A/B。

### 5. 代价

顶点数、绘制次数、shader 一概没动，只有图集内容变了。cannes 整图机位（`--ez finish`）
**19.3 ms（52 fps）**，与 V104 的 19.5~21.2 ms 同档；`res 0.25` 仍是 16.7 ms。
建图时多一次「数块 + 查名」，实测在解码线程里看不出来。九图回归全部 60 fps。

证据：`docs/v105_adv_on.png`（修复前）、`docs/v105_adv_tex.png`（修复后，同一机位）、
`docs/v105_tex_pair.png`（上：修复前 下：修复后）、`docs/v105_cannes.png`、
`docs/v105_cliff_pair.png`（aicommander 崖壁 关/开着色）。

### 6. 剩下的

- 阶梯边界还在：2 格一个 quad，高度台阶就是 2 格宽的斜条，这是网格步长 `step=2`
  的直接结果，要更细就得把顶点数翻倍；
- 崖面贴图仍是被沿坡拉长的（换的只是「拉长的草」变成「拉长的砾石」），真正的崖面
  需要独立投影，属于下一档；
- 填充仍是整图 19 ms 里最大的一块。

## V106 — 把陡壁切成一格一个 quad，并实测「换电脑拷进来的地图」

V105 收尾时留了两条：崖面仍被沿坡拉长，阶梯边界是 `step=2` 的直接结果。这一版只动
网格，不动贴图与着色逻辑：近垂直的 2 格 quad 切成 4 个 1 格 quad。

### 1. 改法

- `buildMesh` 里先按 `1 - normal.y > 0.62` 判陡壁，命中的 quad 用
  `emitQuad()` 分别画四个子格；子格各自取脚下 cell 的贴图与自己的法线。
- 缓冲按 `quadCount * 1.25` 预留，细分预算 `quadCount / 4`；超预算的地图只切前
  若干个并在日志里记 `cliff mesh: N quads split into 4`。
- `--ez nosubdiv true` 只关细分，崖面贴图/着色照旧，做干净的 A/B。
- 坡度直方图改按**实际提交**的 quad 计数（细分后 `builtQuads`），分母不再是网格数，
  否则百分比会超过 100%。

### 2. 实测

`cannes` 整图（默认机位，带 `--ez finish`）：

```
terrain slope: 97859 quads (92564 grid) - flat 65.9% gentle 18.1% steep 11.9% wall 4.1%
cliff texture: Rock_Yucatan03 base=320 on 3331 quads (3.4%)
cliff mesh: 1765 quads split into 4 (+5295 quads, 5.7% more vertices)
```

地形顶点多 5.7%，但帧时间没有稳定差异：细分开 20.4 / 22.7 / 22.8 ms，关
19.4 / 21.2 / 22.4 ms（同一机位三次，抖动盖过差值）。`tutorial_aicommander`
近景从 58 944 涨到 65 586 地形顶点，60 fps 不变；九图回归全 60 fps。

视觉上 `docs/v106_sub_pair.png`（左关右开）里崖面竖条纹变窄，台阶边缘细了一格，
没有出现裂缝或漏面。代价是建图顶点和显存多 5%，换来的只是观感——这属于「便宜的
修正」，不是性能主线。

### 3. 顺手回答的问题：换电脑拷进来的地图能不能直接用

能，条件是地图格式与主程序数据齐全。做了一次端到端实测：

1. 用 `big_tool.py extract` 从 `MapsTutorial.big` 取出一张地图；
2. 用 `build/make_custom_big.py` 重新打成 `ImportedFromPC.big`，条目故意改成
   `data\maps\custom\imported_from_pc.map`（新目录、新文件名）；
3. 推进应用外部目录，启动对局界面：日志出现
   `match map Custom <- ImportedFromPC.big!data\maps\custom\imported_from_pc.map
   hint -1 pack tutorial.pak`，即**自动扫描到、自动挑了模型包**；
4. 正常打开，日志 `native terrain 360x285 … tex 28/28 from Terrain.big`，
   截图 `docs/v106_import3.png` 地形/建筑/小地图都在。

中间踩了两次测试脚本自己的坑，不是移植代码的问题：第一次打包器把索引里的
`data_offset` 写成 16 而数据放在 64，原生层读到的是索引字节；第二次用 adb 直接
传 `--es mapname` 时反斜杠被 shell 吞掉，应传正斜杠（UI 走的正是正斜杠，
`TerrainViewerActivity` 会转回反斜杠）。

边界要说清楚：

- 必须是标准 BIG4/BIGF、地图是 RA3 的双层 RefPack 流；`Terrain.big` 要在同目录，
  否则地形贴图全掉进兜底色。
- `.pak` 按文件夹名猜，猜不到就退回最大的包或 tutorial 包：地图能开，但模型可能
  变成占位盒。`gamedata.txt` 决定造价/血量，缺了只是侧栏没数字。
- 路径与地图名任意，`KNOWN_MAPS` 只影响显示名和默认阵营提示，未知地图走通用
  `camp_a`/`camp_s`/`camp_j` 规则或 auto。
- 任务脚本、触发器和胜利条件尚未完整移植，所以「能用」指当前移植范围内的
  地形渲染、布阵、建造与战斗，不等于原版战役 1:1。

证据：`docs/v106_sub_on.png`、`docs/v106_sub_off.png`、`docs/v106_sub_pair.png`、
`docs/v106_import3.png`。

## V107 — 多核：先量清哪一段是 CPU、哪一段是 GPU

用户问「手机端能不能尽量用多核」。先回答事实：PC 零售版的 SAGE/RNA 老引擎主要吃
一到两个核，Android 这边原本的 GL 线程一条到底，native 层也没有 OpenMP/pthread。
所以「多核」在这个移植里有明确边界——能被拆的只有 CPU 侧的活，GL 提交必须留在
渲染线程。

### 先证明热点，别猜

第一版直接把「逐实例蒙皮」投进线程池，结果 `skin` 只有 140 µs，而 4 线程分发本身
花了 855 µs，帧时间一点没动。这是抓错了对象。加分段计时后拿到真实分布
（cannes，camdist 3.0）：

| 阶段 | 耗时 | 能否并行 |
| --- | --- | --- |
| 逻辑/游戏更新 | 0.0–0.1 ms | 是，但几乎为零 |
| 地形 | 0.1–0.2 ms | 已批处理，无收益 |
| 模型（含蒙皮、矩阵、GL 提交） | 6.6–7.2 ms | 部分 |
| 尾段（含诊断用 `glFinish`） | 7.0–7.5 ms | 不能 |

第二版补上「每帧蒙皮调用次数」才看清：蒙皮是**每帧 1462 次、共 2.0 ms**，之前看到的
159 µs 是单次均值。4 线程把它压到 0.84 ms，并行确实有效，只是总量不大。

再把逐实例矩阵也算进同一批任务（每个实例一次 `rotateM`，每次两个三角函数，3553 个
实例就是七千多次三角运算）。这一步把 Java 侧 `mcpu` 从 722 µs 降到 590 µs。

### 线程协调比活本身贵

四种线程数对比（同场景、三轮均值，`wall` 是整段姿态阶段的墙钟）：

| skinthreads | wall | mcpu | frame |
| --- | --- | --- | --- |
| 1 | 259 µs | 223 µs | 16.70 ms |
| 2 | 541 µs | 218 µs | 16.67 ms |
| 4 | 1231 µs | 160 µs | 16.70 ms |
| 8 | 1904 µs | 207 µs | 16.70 ms |

结论反直觉：**线程越多，这一段整体越慢**。活只有 0.2–0.7 ms，而每多一线程就多约
0.6 ms 的唤醒与回收。所以默认值定成 2：第二个核吃掉大部分，开销还压得住。

### 一个必须记住的测量陷阱

我一度用 `glFinish` 观察「GPU 落后多少」，读到 21–23 ms / 47 fps，差点得出「性能不够」。
但关掉这个诊断开关后帧时间立刻回到 16.7 ms。**47 fps 是测量工具造出来的**，不是游戏
本身。此后凡是看帧率，都不带 `--ez finish true`。

这台设备本身也锁在 vsync 上（开着 `glFinish` 也恒定 16.70 ms），半分辨率同样不提速，
说明瓶颈在顶点与 draw 提交、而非像素填充。这是「CPU 并行拿不到帧率」的另一半原因：
已经顶到 60 fps 的上限了。

### 顺手修掉的回归

把 `updateAnimation()` 也接进任务队列后，4 张教程图直接崩：

```
ArrayIndexOutOfBoundsException: length=27; index=27
    at ModelPass.updateAnimation(ModelPass.java:1419)
```

原因是任务数组按**实例数**分配，而 `updateAnimation()` 按**模型数**遍历。教程图开局
只有 27 个单位、却有 100+ 个模型，于是越界。改成 `Math.max(count, modelCount)`。

### 回归

九图全部 60 fps、零崩溃（`--ei skinthreads` 用默认 2）：

| 地图 | crash | fps |
| --- | --- | --- |
| tutorial_controls_smith | 0 | 60 |
| tutorial_basebuilding_smith | 0 | 60 |
| tutorial_unitfunctions_smith | 0 | 60 |
| tutorial_advanced_smith | 0 | 60 |
| tutorial_protocols_smith | 0 | 60 |
| tutorial_aicommander_smith | 0 | 60 |
| camp_a02_cannes_smith | 0 | 60 |
| camp_s01_leningradcanals_rao | 0 | 60 |
| map_mp_2_black1b | 0 | 60 |

要说明的是，V106 那次九图只报了地形尺寸与对象数、没等帧日志，所以这 4 张教程图的
崩溃当时没暴露；这次补上了崩溃计数列。

### 新增开关与接口

- `--ei skinthreads N`：1–8，默认 2；1 走原来的串行路径，供 A/B。
- native 侧：JNI 模型缓存加锁，蒙皮 scratch 改成每线程一份，否则并行会互相覆盖。
- 帧日志加了分段读数：`seg=逻辑/地形/模型/尾段 head=帧首 mcpu=Java 侧 gl=提交 bat=合并批`。

证据：`docs/v107_cannes.png`、`docs/v107_tut.png`。

## V108 — 多核那条路，先把实现修对，再决定要不要走

V107 的结论是「多核收益 0.2~0.7 ms、帧率提升为零」，并据此把默认线程数定成 2。
那个结论**建立在一个有缺陷的实现上**，所以它既不能证明多核有用，也不能证明多核没用。
这一版先把实现里的三处错误找出来，再看修完之后到底值不值。

### 三处错误

1. **worker 在轮询，不是在等唤醒。** `LockSupport.parkNanos(200_000L)` 意味着渲染
   线程把活派出去之后，worker 可能还要睡掉小半个轮询周期才醒来。日志里
   `smt=2/3506us` 这种尖峰就是它：一次丢失唤醒，整帧付账。改成发布
   `skinGeneration` 之后显式 `unpark`，400 µs 只作兜底。
2. **渲染线程在自旋里空等。** 注释写着「渲染线程也分担一片」，代码里却只有
   `while (skinDone < n) onSpinWait()`。等于白占一个核去看别人干活。现在
   `runSlice(n)` 真的跑最后一片，`slices` 也相应改成 `workers + 1`。
3. **`worthIt` 判据根本不存在。** 哪怕这一帧只有 1 次蒙皮、20 个实例，也照样
   起线程、发代际、自旋等待。现在按「每线程至少 128 个矩阵」等门槛决定，不够就
   走串行。

修完的效果（cannes，同一视角）：

| 场景 | 修前 fanout | 修后 fanout | 串行 |
| --- | --- | --- | --- |
| 空闲 | 2069 µs | 583–802 µs | 765–833 µs |
| 200 单位 | 1275 µs | 675–854 µs | 679–782 µs |

也就是说，V107 那 2 ms 的「多核开销」大部分是**轮询睡着的代价**，不是并行本身。

### 修完之后的诚实数字

同场景连续 12 帧取均值和最小值（`build/v108_stat.sh`，200 单位、开战）：

| 线程 | 均值 | 最好 |
| --- | --- | --- |
| 1（串行） | **600 µs** | 294 µs |
| 2 | 1603 µs | 617 µs |
| 3 | 1249 µs | 311 µs |

串行最快，而且差距不是噪声。原因在任务粒度：一帧的并行工作量只有
「1–2 次蒙皮 × 170 µs + 约 3500 个实例的矩阵」，合计 600 µs 上下；而唤醒、
代际发布、完成计数、自旋收尾这一套握手，在这颗 SoC 上就要花掉几百微秒到 1 ms。
**分得越细越亏**，这与「充分利用多核」的直觉正好相反。

### 这颗 SoC 的拓扑也帮不上忙

`/proc/cpuinfo` 报 8 核，但频率是 **cpu0–3 2.0 GHz / cpu4–6 2.8 GHz / cpu7 3.36 GHz**。
普通优先级线程大概率被丢到 2.0 GHz 的小核上，于是：

- `NORM_PRIORITY - 1` → 4 个 worker 挤在小核，1152–1548 µs（比串行慢一倍）。
- `NORM_PRIORITY + 2` → 反过来跟渲染线程抢核，200 单位涨到 1840–2028 µs。

两个方向都试过，都不是解法；这本身就是「切片太小、调度不划算」的证据。

### 结论与取舍

- **默认串行**（`NORM_PRIORITY`，线程数 1）。默认值不是猜的，是上表选出来的。
- `--ei skinthreads 2/3` 仍然可达并行路径，供以后任务变重时复测（例如单位数继续
  上涨、蒙皮调用变成 20+ 次/帧，那时并行才会真正翻盘）。
- 帧日志新增一列：`smt=2/675us fanout` 与 `smt=1/600us serial`。
  **没有这一列，两种运行会打印出一样的墙钟时间**——这正是 V107 误判的根源。

### 回归

九图全部 60 fps、崩溃 0、应用自身异常 0（`build/v108_crash.sh`）：

| 地图 | 崩溃 | 异常 | fps |
| --- | --- | --- | --- |
| tutorial_controls_smith | 0 | - | 60 |
| tutorial_basebuilding_smith | 0 | - | 60 |
| tutorial_unitfunctions_smith | 0 | - | 60 |
| tutorial_advanced_smith | 0 | - | 60 |
| tutorial_protocols_smith | 0 | - | 60 |
| tutorial_aicommander_smith | 0 | - | 60 |
| camp_a02_cannes_smith | 0 | - | 60 |
| camp_s01_leningradcanals_rao | 0 | - | 60 |
| map_mp_2_black1b | 0 | - | 60 |

顺带记一个坑：崩溃统计不能拿全局 logcat 去 grep `Exception`。这台三星设备每次
启动都会从 `VpnManagerService` 抛一条 `NullPointerException`，九张图会全部被误报。
脚本改成先取 `Start proc <pid>:com.qzrsa.ra3port`，再只在该 pid 的行里统计。

### 下一步

帧内还有 8.6–10 ms 没用（`head` 7–8 ms vs 16.7 ms 预算），所以「再加线程」不是
当前的瓶颈。真正的余量应该花在画质或战场规模上；如果哪天单位数与蒙皮次数把
`head` 推到 14 ms 以上，再回头看这张表，那时并行的账会不一样。

## V109 — 为联网先把模拟改成确定的

「以后要做多人联网」不是一句待办，而是一条**现在就生效的架构约束**。RTS 联网的常规做法
是 lockstep：各端只交换操作指令，各自把同一串指令算一遍，靠「算出来的结果完全一致」
来省掉带宽。这个前提要求模拟**可复现**。而 V108 之前的模拟有两处做不到。

### 两处硬伤

1. **模拟跟着帧率走。** `dt = 帧间隔`，`updateUnits(dt)`、`stepCombat(dt)` 全部拿它当步长。
   同一场战斗，60 fps 的手机和卡到 45 fps 的手机走的是**两套不同的物理**——步长不同，
   移动距离、命中判定的时序全都会差开。这不是精度问题，是两台机器根本不在算同一个东西。
2. **单位初始冷却用 `Math.random()`。** 每个单位出生时带一段随机的武器冷却余量。
   全局随机流的取数位置谁也复现不了，所以两个客户端从第一发子弹开始就不一样。

### 改法

**固定 tick。** 加一个累加器，把真实时间攒起来，只在攒够一个完整步长时才推进一步：

```java
tickAccumNanos += (long) (elapsedNanos * timeScale);
while (tickAccumNanos >= tickNanos) { tickAccumNanos -= tickNanos; ++ticks; }
return ticks * TICK_SECONDS;   // 永远是 1/30 的整数倍
```

`TICK_HZ = 30`，与零售版逻辑帧一致。关键点是**返回值永远是步长的整数倍**，绝不会
是原始帧间隔。一台 60 fps、一台 45 fps，模拟推进的步长都是 1/30 秒，只是每帧推几步
不同——结果一致。

倍速的处理也跟着改了：`timeScale` 不再乘在 dt 上，而是决定往累加器里**喂多少真实时间**。
如果让每一步变成两倍长，2 倍速下算出来的物理就是另一套；现在步长恒定，变的只是每秒
走几步。

`MAX_TICKS_PER_FRAME = 4` 是防雪崩的：卡帧后要追的 tick 数会滚雪球，所以最多补 4 步，
剩下的欠账丢弃——宁可让时间落后一点，也不能让追赶队列无限增长。超过 500 ms 的帧
（切应用、编译着色器）直接不算游戏时间。

**可播种随机。** 改成 splitmix64，按 `(seed, 槽位)` 取值，而不是顺序流：

```java
private float unitRandomAt(int index) {
    long z = matchSeed + (index + 1L) * 0x9E3779B97F4A7C15L;
    z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
    z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
    return (float) ((z ^ (z >>> 31)) >>> 40) / (float) (1 << 24);
}
```

按索引取而不是顺序取，是因为顺序流的第 n 个数取决于前面消耗了多少个数——生成顺序、
部署时机一变，后面全部错位。按槽位算，每个数都是独立的纯函数。全程整数运算，
ARM / x86 / 任何 JVM 都逐位相同。

**仲裁改为整数节拍。** 战斗仲裁（5 Hz）和 AI 思考（1 Hz）原来是浮点累加器
`clock += dt`。`1/30 × 6` 在 float 下并不精确等于 `0.2`，所以「第几步开火」可能因为
舍入差一步。改成整数计数 `combatClockTicks`、`AI_TICK_TICKS`，6 就是 6，没有歧义。

### 状态哈希：让分叉自己报出位置

光确定性还不够，得能**发现**分叉。加 `stateHash()`：FNV-1a 折叠 tick、每单位位置、
阵营、血量，每秒打一次。

位置先量化到 **1/1024 世界单位**再哈希。原因：Java 规范只要求 `Math.sin` 等函数
1 ulp 精度，不要求逐位一致，ARM 与 x86 的末位可以不同。直接哈希 float 位模式会把
两台实际一致的机器判成不同步。1/1024 世界单位约等于单位身高的 1/15，远小于一像素，
既吸收了末位差异，又抓得住任何真正会改变战局的分歧。

日志键在**绝对 tick 的整数倍**上，不是「距上次 30 步」。后者从第一帧落在哪开始，两次
运行会打出 571 和 570，根本没法比。

### 实测

`tools/lockstep_check.sh`，cannes + 60 单位 + 开战，跑三次：

| 运行 | 种子 | tick 630 | tick 660 |
| --- | --- | --- | --- |
| A（第 1 次） | 5392963 | `485e1da41c3493b1` | `0605e06ba39c2847` |
| A（第 2 次） | 5392963 | `485e1da41c3493b1` | `0605e06ba39c2847` |
| B | 999999 | 不同 | 不同 |

- **同种子逐位相同**：两次独立启动、独立进程，tick 630 和 660 的哈希完全一致。
- **异种子必然分叉**：种子 B 从 tick 600 起就不一样，证明哈希读的是模拟状态而不是 tick 号。
- **节拍准确**：`simTick` 序列 362→422→482→542→602→662，每段 60 步，正好 **30 tick/秒**。
- **不拖性能**：帧 16.6 ms / 60 fps，姿态阶段 718 µs，与 V108 同档。

九图回归全部 60 fps、崩溃 0、应用自身异常 0。

### 还差什么才能真的联机

这一版只解决了「各端能算出一样的结果」，这是**必要前提，不是联机功能**。剩下的是：

| 项 | 状态 |
| --- | --- |
| 固定步长模拟 | 已完成 |
| 可播种确定性随机 | 已完成 |
| 状态哈希 / 分叉检测 | 已完成 |
| 指令序列化与输入队列 | 未做 |
| 帧同步（等齐各端再推进） | 未做 |
| 大厅 / 房间 / NAT 穿透 | 未做 |
| 断线重连、迟到加入（存档+哈希校验） | 未做 |

架构上的好处是：指令队列接在 `advanceSimClock` 返回的 tick 数上，每个 tick 从队列取
一条指令即可，渲染与模拟已经是解耦的，不需要再重构。

开关：`--el seed N` 设种子；`--ez nohash true` 关掉哈希日志。

## V110 — 地形与贴图：三个都被数据推翻的假设

这一版没有加功能，只做一件事：**把地形的三个关键常量从「假设」换成「从文件里读出来」**。
三处假设全是错的，而每一处都足以让整张地图看起来像坏了。

### 一、每个贴图 64 个子格 → 实际是 16

代码里写着「RA3 v27 blend tiles 是每贴图 8×8 个 32px 子格，tile = 贴图索引 × 64 + 子格」。
从 cannes 的文件头直接读出来的数字是：

| 字段 | 值 |
| --- | --- |
| `TextureCellCount` | **720** |
| 贴图数 | 45 |
| 每条贴图记录的 `cellCount` | **16**（45 条全是 16） |

720 = 45 × 16，**每个 256px 贴图被裁成 4×4 个 64px 子格**，不是 8×8 个 32px。
按 64 算会得到 `sub` 最大 63，而真实范围只有 0..15，于是**每个格子的子格索引几乎全部越界**，
被钳到边缘 —— 这正是第一版截图里「整片地图是同一种灰色石板」的原因。

同一处还连着两个连带错误：

- `TILE_PX = 32f` 是 UV 步长，应为 **64f**。不改就会只采样到子格的四分之一。
- `pickCliffTile()` 里写死 `base = i * 64`，在 720 格的表里直接越界，导致悬崖贴图**永远选不中**
  （修前日志：找不到；修后：`cliff texture: Rock_Yucatan03 base=80`，80 = 5 × 16，对上了）。

### 二、tile 值就是格子索引 → 实际是分层编码

真实编码是：

```
tile = layer * 720 + textureIndex * 16 + subCell
```

用 cannes 的 371475 个格子验证：

| 层 | 格子数 |
| --- | --- |
| 0 | 307752 |
| 1 | 41499 |
| 2 | 17453 |
| 3 | 4771 |

而且 `textureIndex` 全部落在 0..44、`subCell` 全部落在 0..15，**没有任何越界**。
RA3 是四层混合地形，`Blends` 数组里 79% 是 0（单贴图格），非零才表示要叠加。

旧代码直接拿 `tiles[i]` 去索引 UV 表，任何 layer ≥ 1 的格子都会读到表外。
现在两处都按 `% (贴图数 × 16)` 去掉层号：

- `map_file.cpp` 的 minimap 着色（原来 `tile / 64`，几乎把所有格子都算成最后一张贴图）；
- `TerrainRenderer.emitQuad`（按 `uv.length / 2` 取模，不需要额外传常量）。

### 三、一个 quad 用一格贴图 → 必须按覆盖格数跨子格

几何上 `step = 2`，一个 quad 覆盖 **2×2 个地图格**，但 UV 只取了左上那一格，
也就是 1 个子格铺满 4 格。

先量了一下这个损失有多大：

| 统计 | 结果 |
| --- | --- |
| 水平相邻格贴图相同 | **0.0%** |
| 垂直相邻格贴图相同 | **0.0%** |
| 2×2 块四格全同 | **0.0%** |

相邻格**没有一个**共用贴图，所以丢掉 3/4 等于在每 2×2 格重复同一块裁切，
屏幕上就是规则的棋盘条纹与色块。

不能简单把 `step` 改成 1：顶点数会从 55 万涨到 222 万，缓冲区约 **106MB**，手机上直接崩。
正确的修法是 **UV 跨度跟着 quad 实际覆盖的格数走**：`emitQuad` 里读 `gx1-gx0`、`gy1-gy0`，
2 格就用 2×2 个子格（128px），悬崖细分拆成 1 格就用 1 格。纹理连续、不重复、不多耗顶点。

另外子格必须 **2×2 对齐**，否则 2×2 窗口会跨过贴图边界取到隔壁贴图；
对齐最多损失 4 个子格中的 1 个变化，比接缝便宜得多。

### 四、水面：cannes 根本不该有全局水面

修完贴图之后仍然有大片蓝色矩形。查下去发现不是贴图，是**水面判错了**。

`GlobalWaterSettings` 说 cannes 水位 **200 世界单位 = 6400 高度图单位**，
而这张图的高度范围是 **0..6349** —— 水位比全图最高点还高。

| 地图 | 高度范围 | 陆地高于水位 |
| --- | --- | --- |
| s01 (运河) | 0..8960 | **53.4%** |
| cannes (海岸) | 0..6349 | **0.0%** |

一张海岸图 100% 在水平面以下，不可能。继续查 chunk 才发现差别：

| chunk | cannes | s01 |
| --- | --- | --- |
| `StandingWaterAreas` | 1 个，类型含 **`FXOceanRA3`** | 1 个，普通水区 |
| `StandingWaveAreas` | **4 个**（`FXShorelineDense01`） | 空 |

**cannes 的海是用局部水域表达的**，不是全局平面。旧的保护逻辑（“水位会淹掉大部分建筑就压低它”）
把 6400 强行改成 3160，在一张本该没有全局水面的图上画了一整片水，于是全图被淹成灰蓝色。

修法：native 扫 `StandingWaterAreas`，发现 `Ocean` 类型就置 `water_areal`，透到 Java 的 `env[13]`，
有局部水域时**不画全局水面**。

验证（日志）：

- cannes：`water: map uses standing areas, global plane off` → `water off`
- 教程图：`water level 6400 kept: only 821/2156 placements below it` → `water on@h6400`
- s01：`StandingWaveAreas` 为空，照旧走全局水面

也就是说这个判定**只关掉该关的**，没有误伤。

### 结果

| 项 | 修前 | 修后 |
| --- | --- | --- |
| 地形贴图种类 | 整片一种灰石板 | 沙/草/岩/铺装/过渡混合 |
| 2×2 重复条纹 | 全图 | 消失 |
| cannes 水面 | 整图淹没 | 关闭，露出真实地形 |
| 教程图 / s01 水面 | 正常 | 正常（未受影响） |
| 帧率 | 60 fps | 60 fps |
| 九图回归 | — | 崩溃 0、自身异常 0 |

截图：`build/shot_cannes.png`（修前）、`build/shot_cannes_fix.png`（贴图修好后）、
`build/shot_cannes_water.png`（水面修好后）。

### 留下的问题

- 局部水域（`FXOceanRA3` 与 4 个波浪区）**还没有网格化**，所以 cannes 现在看不见海面，
  只是不再错误地淹掉陆地。下一步应该按这些区域的边界生成水面网格。
- 四层混合地形目前只画 layer 0 之外的第一层，`Blends` 权重没有参与混合。
  这对单贴图格（79%）没有影响，但在过渡带会缺一点层次。

## V111 — 把局部水域真正网格化，并证明贴图链路是对的

V110 把 cannes 的全局水面关掉了，代价是**海也一起没了**。这一版把它按地图自己的多边形补回来，
顺手把「贴图还有条纹」这个疑虑查到底。

### StandingWaterAreas 的真实结构

这个 chunk 之前只被当成一个「有没有 Ocean 字样」的模糊检测。逐字节读出来是这样：

```
u32 count
  u32 id
  u16len name
  f32  depth
  3 bytes（未知，宽度不重要）
  u16len rippleBump        "WaterRippleBump"
  u16len environment       "SkyEnv"
  u32  vertexCount
  (x, z) f32 × vertexCount
  u32  surfaceHeight       200
  u16len type              "FXOceanRA3"
  u16len depthLut          "LUTDepthTint.tga"
```

cannes 的 blob 是 222 字节，按这个布局**正好消耗到最后一个字节**（`consumed 222 of 222`）。
多边形 16 个顶点，**不闭合**（最后一点不重复第一点）。

两处踩过的坑：

- `depth` 后面是 **3 字节**，不是 1 字节也不是 4 字节。按 1 字节读会让后面所有字符串错位，
  解析在 `rdstr` 处越界失败，JNI 静默返回 null，日志里连一行都没有——排查起来像「代码没生效」。
- `rippleBump` 之后**只有一个**字符串（environment），我一开始以为有两个（tex + env）。

### 网格化

用三角形扇形（fan）从顶点 0 展开：16 个顶点 → 14 个三角形。日志 `water: 1 area(s), 14 tris`。

坐标是**地图世界单位**，需要 `/ WORLD_SCALE` 换成格数，再走和地形完全相同的
`mapX/mapZ`，水面才会和地面严丝合缝地贴在一起，而不是浮在另一个尺度上。

高度用**每个区域自己的** `surfaceHeight`（cannes 是 200），不是全局 `waterHeight`——
这正是问题所在：全局那个平面覆盖整张图，区域这个只覆盖多边形。

实测坐标落点：

| 顶点 | 世界坐标 | 渲染坐标 |
| --- | --- | --- |
| 0 | (−108, 2213) | (−0.955, −0.303) |
| 9 | (3454, 4598) | (0.167, 0.448) |
| 15 | (−84, −72) | (−0.948, −1.023) |

地形本身占 x −0.921..0.918、z −1.0..0.997，多边形覆盖的是**左半边加下半部分**，
正是海岸线的形状，没有溢出地图。

验证方式是把镜头移到地图边缘：远处的淡蓝色平面就是海，陆地从中升起，海岸线是对的。

### 「贴图还有条纹」——查了，是对的

俯视截图里地形呈现明显的斜向条纹，看着像 bug。查完结论是**没问题**，两件事要分开：

**一、子格接缝。** 16 个子格是不是同一条纹理的无缝裁切？量了接缝处的像素差：

| 位置 | 平均差 | 最大差 |
| --- | --- | --- |
| x=64 接缝 | 17.7 | 50 |
| x=128 接缝 | 19.1 | 87 |
| x=192 接缝 | 15.1 | 65 |
| **纹理内部相邻像素（基线）** | **18.1** | 80 |

接缝处的差值和纹理内部正常相邻像素**完全同一量级**。也就是说 16 个子格拼起来是无缝的，
`4×4 of 64px` 的解读成立，UV 链路没有错。

**二、条纹本身是美术。** 把单个 256px 贴图叠上 4×4 网格导出来看，斜纹图案本来就画在贴图里
（那一片是 `Pavement_SaintPetersburg02`，铺装石材，斜向拼缝是它该有的样子）。
不是 UV 拉伸，也不是重复贴图。

顺带确认了高度不是原因：cannes 高度只有 0..6349（约 198 世界单位），而地图跨度
585 格 × 8 = 4680 世界单位，高度跨度比约 1:24，本来就平坦，`HEIGHT_EXAGGERATION = 2`
翻倍后仍然平坦。

### 一个 Java/JNI 的坑

`nativeWaterAreas` 声明成 `Object[][]`，JNI 侧用 `NewObjectArray(count, Object.class, …)`
造出来的运行时类型是 `Object[]`，强转 `Object[][]` 直接 `ClassCastException`。
外层数组的元素类必须传 `[Ljava/lang/Object;`，类型才对得上。
表象是「地形加载失败」加一条 `terrain viewer error`，和解析失败长得一模一样。

### 结果

| 项 | 修前 | 修后 |
| --- | --- | --- |
| cannes 海面 | 无（全局平面被关） | 按多边形生成，14 三角形 |
| cannes 陆地 | 无（被全局平面淹没） | 正常，海岸线正确 |
| 教程图 / s01 水面 | 正常 | 正常（未受影响） |
| 帧率 | 60 fps | 60 fps |
| 九图回归 | — | 崩溃 0、自身异常 0 |

截图：`build/shot_cannes_sea.png`（俯视）、`build/shot_sea_corner.png`（海边远景）、
`build/shot_sea_zoom.png`（海岸近景）、`build/sub_tex2.png`（单贴图 4×4 网格）。

### 留下的问题

- `StandingWaveAreas`（cannes 有 4 个）还没用上，所以海面是静态的，没有浪。
- 水面是单色半透明，`LUTDepthTint.tga` 深度染色还没接，浅水区和深水区颜色一样。
- 四层混合地形的 `Blends` 权重仍未参与混合，过渡带少一点层次。

## V112 — tile 编码：前两版都读错了，低 6 位是位置不是索引

这一版改的是一行公式，但它推翻了 V110 和 V111 共同依赖的一个理解。两次都错在同一个地方：
**tile 值的低 6 位不是「子格索引」，而是「这个格子在 8×8 周期里的位置」**。

### 正确编码

公开的 `BlendTileData.cs` 给出公式：

```
rowFirst  = (y % 8 / 2) * 16 + (y % 2) * 2
position  = (x % 8 / 2) * 4 + (x % 2) + rowFirst
tileValue = position + 64 * textureIndex
```

拿 cannes 全部 371475 个格子验证：**371475/371475 全部满足**，`textureIndex` 落在 0..44，
没有一格例外。这不是「大致吻合」，是精确成立。

把位置码拆位再看：

| 位 | 含义 |
| --- | --- |
| bit0 | rx（0..1） |
| bit1 | ry（0..1） |
| bits2-3 | bx（0..3） |
| bits4-5 | by（0..3） |

反推 `x%8 = bx*2+rx`、`y%8 = by*2+ry`，**64/64 组合全部往返成功**。

结论：位置码是 **8×8 网格的一个置换**，仅此而已。一张 256px 贴图铺在 8×8 个格子上，
每格 32px（256/8=32），位置码只负责说明「我在这张图的第几格」。

### 前两版错在哪，为什么几乎看不出来

V110 的读法是 `tile = layer*720 + tex*16 + sub`。它能「几乎工作」是因为：

- 720 = 45×16，恰好等于我瞎猜的「层数 × 格子数」；
- `tile % 720` 在数值上刚好把高层剥掉，所以**贴图索引大体是对的**；
- 但拿 `%16` 当子格索引，取到的那块裁切**与这个格子所在的位置毫无关系**。

结果就是 V110 里量到的那个异常：**相邻格贴图相同率 0.0%**。当时我把它解释成「每个格子
都不同，所以 step=2 丢信息」，现在看根因更深一层——相邻格本来就该是同一张贴图的**相邻
格子**（位置码连续），而不是随机不同的裁切。

V111 我量了子格接缝，发现「16 个子格无缝」，据此判断贴图链路没问题。那个测量本身是对的，
但结论下早了：接缝确实无缝，可**取裁切的逻辑是错的**，所以画面上是正确的贴图被切错了位置。

### 改动

native：

- `sub_size` 32（原 64），`cells_per_side` 8（原 4）；
- UV 表按 `textureIndex * 64 + position` 建，每个位置码反解成 `(cx, cy)` 后取 32px 起点；
- minimap 着色改为 `tile / 64` 取贴图索引（原先是除以 720×... 一套凑出来的值）。

Java：

- `TILE_PX` 回到 **32f**（V110 我改成 64 是错的）；
- `emitQuadInner` 直接用 `t[gy0*w+gx0]` 索引 UV 表，不再做取模与 2×2 对齐；
- 悬崖替换只保留低 6 位位置码，`cliffTileBase` 由 `blocks/names.length` 算出 64。

### 验证

日志对比最能说明问题：

| 项 | 修前（V111） | 修后（V112） |
| --- | --- | --- |
| UV 表使用 | `720 of 720 blocks used` | **`2294 of 2880 blocks used`** |
| 说明 | 全部撞在凑出来的上限 | 2880 = 45×64，2294 与 distinct tile 值数一致 |
| 悬崖贴图 | `base=80` | **`base=320`** = 5×64，索引 5 = `Rock_Yucatan03` |

`2294 of 2880` 这一条是决定性的：uv 表长度变成 2880，而实际用到 2294 个不同值，
**与我从文件里统计出的 distinct tile 数量完全相同**。说明映射是双射，没有碰撞。

画面：俯视下地面读作「灰色铺砖 + 红色斑块 + 绿色植被」的连续表面，不再是洗牌状的条纹拼块。
帧 16.6 ms / 60 fps 未退化（UV 表从 1440 浮点涨到 5760，相对帧预算可忽略）。
九图回归崩溃 0、自身异常 0。

### 为什么这一版值得记

同一个地方错了两次，两次都能自圆其说，而且都有测量支撑。教训不是「测量没用」，
而是**测量只能否证，不能确证**：V111 测出「子格无缝」，那只证明「裁切之间没有接缝」，
并不能证明「选中了正确的裁切」。真正的对照必须来自**编码本身的数学性质**
（64/64 往返 + 100% 格子满足公式），而不是画面观感。

### 留下的问题（未变）

- `StandingWaveAreas` 未使用，海面无浪；
- `LUTDepthTint.tga` 未接，浅水深水同色；
- `Blends` / `ThreeWayBlends` 权重仍未参与混合——单贴图格（79%）不受影响，
  但过渡带目前是硬切而非渐变。这是下一项。

## V113 — 地形混合：把 Blends 表和 BlendInfo 读出来了

前几版一直把 `blends` 数组整块跳过（`bo += area*2*3`），所以 20.6% 的双贴图格子被当成单贴图硬切。
这一版把表读出来，并在着色器里做两纹理混合。

### 结构

`BlendTileData` 尾部在纹理表之后还有两块，之前完全没读：

```
u32 magic1, i32 magic2            8 字节
BlendInfo[blendsCount]            每记录 18 字节
    i32  secondaryTextureTile     ← 第二张贴图的 tile 值
    u8[6] blendDirection          ← 6 个方向位，每字节 0/1
    u32  i3, u32 i4
```

`blendsCount` = 头部第 2 个字段减 1（头部存 18287，实际 18286 条）。

**字节数精确吻合，不是近似**：

| 地图 | 纹理数 | 记录数 | 18×N+8 | 尾部实际 |
| --- | --- | --- | --- | --- |
| cannes | 45 | 18286 | 329156 | **329156** |
| s01 | 40 | 10635 | 191438 | **191438** |

8 字节头的第一个 u32 在 cannes 上是 `0x41F00000`（正好是 30.0f），一度让我以为它是魔数；
**s01 上是 `0x20090909`**，不是浮点数也不是固定值，所以代码里不能用它做校验，只能跳过。
（实测两图 `tail - N*18` 都等于 8，头部确实存在且宽度恒定。）

### blends 是 1-based，用数据判定的

`blends[y*W+x]` 是 `BlendInfo` 表的索引，但要确定用 `rec[b]` 还是 `rec[b-1]`。
判据是「混合格的主次贴图必须不同」，否则没有混合的意义：

| 读法 | 主次不同 | 主次相同 | 越界 |
| --- | --- | --- | --- |
| `rec[b]`（0-based） | 71554 | 4828 | **1** |
| `rec[b-1]`（1-based） | **76350** | **33** | **0** |

1-based 是唯一没有越界、且几乎全部主次不同的读法。33 个相同是数据本身如此（相邻同贴图但方向位仍置位的边角情况）。

### 权重来自方向位

每个记录的 6 个字节是 6 条边，置位数为 1 的有 5730 条、2 的 8167 条、3 的 3387 条、4 的 1002 条。
按置位数给权重：

```
weight = 0.25 + 0.125 * (edges - 1)     // 1 边 → 0.25，4 边 → 0.625
```

**这是近似，不是零售版行为**。零售引擎用这 6 位选一张角遮罩（corner mask）贴图做真正的渐变；
我们目前没有那张遮罩表，用权重做线性混合是不完美但单调的替代——至少双纹理格不再硬切。
这一点必须写明，免得后来的人以为这就是原版效果。

### 实现

顶点格式从 12 浮点扩到 15：`pos3 + color4 + uv2 + normal3 + uvB2 + blend1`。
shader 里只有 `vBlend > 0.001` 时才做第二次采样，所以 79% 的单贴图格只付一次 fetch。

`emit` 有 6 个调用点且签名很长，为避免改 6 处，用 `quadUvB[2]` / `quadBlend` 两个字段承载「当前 quad 的
次纹理坐标与权重」，由 `emitQuadInner` 每 quad 设置一次、`emit` 逐顶点读取。

### 验证

native 与 Python 两套独立实现给出同一个数字：

```
I ra3port: native terrain 585x635 ... | 76383 blend cells, 18286 records
```

`tools/blend_records.py` 独立解析得到 76383 个混合格、18286 条记录，**逐项一致**。

- 帧率：16.6 ms / 60 fps，与 V112 相同（多出的顶点字段与条件采样没有可测代价）。
- 九图回归：崩溃 0、自身异常 0。
- s01 同样精确吻合（10635 × 18 + 8 = 191438），说明不是只对 cannes 成立。
### 一个容易搞混的数：cellCount

头部 `TextureCellCount` 是 **720**（cannes）/ **640**（s01），都等于 `纹理数 × 16`。
但 tile 值的查找空间是 `纹理数 × 64`（2880 / 2560）。

两个数都对，含义不同：

- `cellCount` 是零售版的记账单位，每张贴图记 16 格；
- tile 值低 6 位是位置码，需要 64 个入口。

实测最大 tile 值 2866 < 2880、且每个 `tile // 64 ≤ 44`，两者一致。
**UV 表按 `纹理数 × 64` 建是对的**，不要按 `cellCount` 建，否则 3/4 的位置码会越界。

### 现状与遗留

| 项 | 状态 |
| --- | --- |
| Blends 表解析 | 完成，两图字节数精确吻合 |
| 索引基准 | 判定为 1-based，有数据支撑 |
| 双纹理混合 | 完成，仅 20.6% 格子付额外采样 |
| 权重精度 | **近似**，缺 CornerMask 表 |
| 帧率 / 回归 | 60 fps，九图 0 崩溃 |

## V114 — 地图包自制贴图 + 多图画面基线

### 问题

V113 之前贴图只在 `Terrain.big` 里找。第三方地图自带 `Additional/Arts/Terrain/*.tga` 时，
找不到就走 `palette_color(name)` 按名字猜色，地面变成纯色块。格式解析是通用的，缺口只在查找路径。

### 实现

- `parse_terrain` 增加重载，接收额外归档列表；JNI 把**地图包自身**作为额外归档传入。
- `find_texture_anywhere` 先按后加载优先遍历地图包，再回退 retail。
- **地图包只接受精确匹配**：retail 的 alias/suffix/family 模糊规则若用于地图包，
  一张 `Grass_CapeCod05.tga` 会串走 11 张 `Grass_CapeCod*` 贴图。这些规则只服务于
  retail 的命名漂移，不能用于作者明确命名的自制贴图。
- 日志用 `tex N/M (K from map archive)` 标出自制贴图命中数，便于审计。

### 验证

用 `tools/make_big.py` 造测试包：原地图 + 一张刺眼红色的 `Grass_CapeCod05.tga`。

| 阶段 | 日志 | 画面 |
| --- | --- | --- |
| 未限制模糊匹配 | `tex 28/28 (11 from map archive)`，11 条 family 别名 | 大片红色 |
| 精确匹配后 | `tex 28/28 (1 from map archive)`，无别名 | 红色只落在该贴图区域 |
| 原始第三方包 | `tex 28/28 from Terrain.big` | 正常，无红色 |

新工具：`tools/visual_baseline.sh`、`tools/contact_sheet.py`。固定相机逐图截图 + 记录贴图/混合指标，
`build/baseline/contact.png` 是十图总览。十图贴图命中全部 100%（18/18 到 46/46），无缺失。

### 基线暴露的遗留

- s01 出现大片纯灰水面：`StandingWaveAreas` 与 `LUTDepthTint` 仍未实现。
- 部分教程图被游戏自身的「胜利」弹窗遮住，属于基线噪声，不代表地形错误。
- 九图 0 崩溃 0 异常；60 fps 未退化。

## V115 — 水面绘制的顶点数与步幅

多图基线里 s01 有一大片纯灰蓝区域，第一次判断为「水面没有波纹/深度染色」，**这是误判**。
用 `--ez water false` 关掉水面后灰区完全不变；清屏色按环境光算到浅蓝灰，
那条笔直的斜边就是地图边界——灰区是**地图外的天空背景**，不是水。
s01 的 `StandingWaterAreas` 虽然只有一个 `FXOceanRA3` 区域，但按高度图逐格检查，
只有 2 个格子低于 `surfaceHeight=200`，实际水面几乎不可见。

但同一条路径上发现一个确定的 bug：

- 绘制写死 `glDrawArrays(TRIANGLES, 0, 6)`，只画 2 个三角形。
  cannes 的海域是 16 顶点 / 14 三角形（42 顶点），**绝大多数海面根本没画**。
- V113 把顶点格式改成 15 浮点后，水面缓冲仍是 12 浮点/顶点，
  后三个属性越界读到下一个顶点的位置。虽然水面 `uTextured=0` 时不采样，属于隐患而非当次故障。

修法：水面改为与地形相同的 15 浮点布局（`uvB=0, blend=0`），
按实际顶点数绘制；日志补 `N verts`。cannes 日志从 `14 tris` 变为 `14 tris, 42 verts`。

十图画面基线重跑无变化/无异常。仍遗留：水面无涟漪、无深度染色（`LUTDepthTint.tga` 在 Terrain.big 内，
`WaterRippleBump` 不在现有包内）。

## V116 — 深度染色水面 + README 纠错

### 纠错

V115 把 s01 的灰蓝大区块当成水面。A/B（`--ez water false`）证明关掉水面后它完全不变：
那是**地图外的天空背景**（清屏色按环境光算到浅蓝灰），斜边就是地图边界。
s01 的真实水域按高度图逐格只有 2 格低于 `surfaceHeight=200`。

### 水面改动

- 从 `Terrain.big` 解码 `LUTDepthTint.tga`（100×1，现有 JNI 即可，不需新接口），上传为独立纹理单元。
- 水面顶点 `uv.x` = 相对水深（`(surfaceHeight - 高度图值)/256`，钳到 0..1），`uv.y` = 世界相位。
- fragment 用 LUT 做浅→深色带，叠两个正弦小扰动近似 `WaterRippleBump`（该贴图不在现有包里）。
- 网格化：按 2×2 地图格逐格检查，只画低于水面的格子；比原来的多边形扇形多出真实深度变化。
  cannes：`290 tris / 870 verts`，60 fps 未退化；s01：`4 tris / 12 verts`（真实水域就这么小）。
- 十图画面基线重跑，无新增异常。

### README

删掉了「源码级原生移植不可行 / 兼容层路线可行」这种把两条路线混为一谈的结论段，
改为两条路线的对照；「当前进展（V4）」更新为 V115；已知限制里补明原生路线不需要 Box64/Wine。

## V117 — BlendDirection 全解析 + 方向感知权重

### 从枚举到数据：6 个字节到底是什么

V113 只知道 `blendDirection` 是 6 个 0/1 标志，用置位数给常数权重。
这次从 MapCoreLibMod 的 `BlendInfo` / `BlendDirection` 源码确认了两件事：

1. `ToBlendDirection` 是 `if (bytes[i] == 1) x |= 1 << i`，
   所以第 5 字节出现的 2/3（cannes 上约 1000 条）**不会被置位**，是无效噪声。
   native 侧 V113 已经用 `== 1`，无需改；错的是我临时分析脚本里的 `sum(dirs)`。
2. `BlendDirection` 是一个 `[Flags] byte` 枚举，12 个命名值：
   `Left/Right/Top/Bottom` 四边、`TopLeft/TopRight/BottomLeft/BottomRight` 四外角、
   `ExceptTopLeft` 等四内角。

把实测的 18 种字节模式按 C# 规则转成 mask，**12 个枚举值全部命中**：
16 种模式直接对应命名值，剩余 2 种（`mask=0x21`，24 条）是非法组合。

### 方向语义由邻居数据确定

用 `tools/dir_probe.py` 对 cannes 与 imported_from_pc 逐格统计：
对每个混合格，看 8 邻居里哪一个是次贴图。

| 枚举 | 次贴图出现的邻居 | 吻合率 |
| --- | --- | --- |
| Bottom | S | 91~93% |
| Top | N | 96% |
| Left | E（注意反向） | 90~92% |
| Right | W | 96% |
| TopLeft | N + NE + E | 95% |
| BottomRight | S + SW + W | 95% |
| ExceptTopRight | SE（内角） | 93% |

`Left` 指向东、`Right` 指向西——方向名是相对于次贴图块而非当前格。
两条基线图上结论一致，不是某一图的巧合。

### 实现

- `TerrainData` 加 `blend_dir`（每格 6-bit mask），JNI 新增
  `nativeTerrainBlendDirs`，Activity 传给 `setTerrainBlends(secondary, weights, dirs)`。
- **顶点格式不变**（仍 15 浮点）。在 `emit` 里按顶点在 quad 内的局部位置
  `(x,z)` 算 `blendShape(dir,x,z)`，把权重按方向放大到 0.6~1.4 倍，
  由 GPU 在三角形内插值出空间渐变。
- 次贴图侵入侧的顶点权重高、对侧低，因此边界不再是整格均匀叠加。

这仍是**近似**：零售版用 BlendDirection 索引一张 CornerMask 角遮罩图集，
该图集不在 `Terrain.big` 内（只有 82 张彩色 `transition_*.tga`）。
但相比 V113 的常数权重，六个字节第一次真正参与了几何形状。

### 验证

native 日志 `76383 blend cells, 18286 records` 未变；十图画面基线无新增异常，
贴图命中 100%，帧率稳定 60 fps。新增分析工具 `tools/dir_probe.py`。

## V118 - CornerMask 之谜终结：没有图集，混合 mask 是程序化的

### 搜索过程与证据

V117 留下的假设是「零售版用 BlendDirection 索引一张 CornerMask 角遮罩图集」。这次把它
彻底查清，结论是**该图集不存在**：

1. 扫描零售目录全部 36 个 .big、17784 个条目，文件名含 mask/corner/blend 的只有
   phasemask shader（HUD 用的），没有地形遮罩纹理。
2. Terrain.big 的 41 张彩色 transition_*.tga（256x256 32bpp，RefPack 内层压缩）逐张
   解码 alpha 通道：heidelberg 系全 0、iceland 系常数 28、kremlin 系有 0..255 渐变。
   导出 RGB 与 alpha 分开看：kremlin01 是「雪地里一块不规则泥地」的**整幅装饰过渡贴图**，
   不是 12 选 1 的角遮罩，alpha 也不承载 mask 形状。这类贴图与 BlendInfo 表无关。
3. WorldBuilder 主程序（必须渲染地形混合）字符串扫描：有
   TerrainTextureAtlas / TerrainTextureCell / TerrainTextureTile、BlendTileData、
   terrainTextureStrings，**没有** CornerMask/BlendDirection/BlendInfo。
4. MapCoreLibMod 的 BlendInfo 只做 bytes[i]==1 置位，无渲染代码——V117 里「索引
   CornerMask 图集」的说法本来就是推测，撤回。

BlendDirection 的 12 个命名值（4 边 + 4 外角 + 4 内角）与 dir_probe 实测的邻居方位
（90~96% 吻合）合起来指向唯一自洽的解释：**mask 在零售 shader 里按这 12 个分支程序化
生成**——边是单向带、外角是两条边带的并、内角是单个楔形。这也解释了为什么资源里
找不到遮罩图集。

### 实现：fragment 逐像素程序化 mask

- **blend LUT 纹理**：每格一个 RGBA texel（地图尺寸，cannes 585x635）。
  R = 6-bit BlendDirection，G = 8-bit 权重，B/A = 16-bit 次贴图 cell 索引。
  buildMesh 里在 GL 线程创建，NEAREST 采样；日志 "blend LUT 585x635,
  76383 weighted cells (20.6% of grid)"。
- **fragment**：世界坐标 vWorld = aPos.xz（varying highp）->
  gx = wx * max(w,ht)/2 + w/2 与 native 的 mapX 精确互逆 ->
  floor 取格、fract 取格内位置 -> 采样 LUT -> blendMask(dir, p)。
  形状函数：边 = smoothstep(0.4, 1.0, 坐标)（从边到中心淡出），
  外角 = 两带 max，内角 = 两带 min（楔形）。
- **次贴图 UV 解析重建**：cell 索引 = texIdx*64 + pos，pos 逆排列出 8x8 内坐标
  （rx/ry 细位、bx/by 粗位）。全部用 mod/floor 算术——第一版用位运算（& 与 >>），
  Adreno 的 GLSL ES 1.00 编译器拒绝（位运算符仅 pack/unpack shader 允许），整个
  fragment 编译失败、地形整屏消失，logcat 抓到 9 条 ERROR 后改成算术版。
  采样点 = cell 基点 + 0.5px inset + p x 31px，与主贴图 UV 的 inset 策略一致，
  **每格连续采样**。
- 顶点格式不变（15 浮点）；CPU 侧 blendShape/quadDir 删除，aBlend 只带原始权重
  作分支开关（无 blend 的 79% 格不进分支、不付 LUT 采样）。

### 顺带修复与精度坑

- **跨格 quad 次贴图拉伸**：V117 及之前，跨 2 格 quad 的次贴图 UV 是左下格的 cell
  拉伸两格。现在每像素用自己的 cell 索引，不再拉伸。
- **fp16 精度**：格索引在 130 附近，mediump（fp16）的 fract 会量化成 0.125 步长
  （带状 mask 变 8 级阶梯）；16-bit cell 索引解码 A*65280 也超 fp16 上限。
  fragment 用条件宏 GL_FRAGMENT_PRECISION_HIGH 开 highp，varying/uGrid/uAtlas 均 highp。
- LUT 采样坐标 V 分量除以 gridHeight（初版误用 worldToCell，靠 texel 对齐检查抓出）。

### 验证

- shader 编译 0 错误；cannes 60 fps 稳定（frame 16.7 ms）。
- 与 V117 基线逐像素对比：差异 0.66%，全部落在动画单位、装饰 prop 边缘与系统浮层，
  地形像素无回归。
- 十图基线重跑：10/10 shot-ok，贴图命中全部 100%，无新增异常。

## V119 - MissionObjectives 解析 + 任务目标卡 + native CSF 解码

### 新逆向:MissionObjectives v3

Sage 地图的第 226 号 chunk(名字表里的 MissionObjectives),布局:

- `u32 count`,然后每条记录:
  - `u16-len` 编辑器名称(`Objective 01 - Rescue Convention Center`)
  - `u16-len` 标题 CSF 键(`MISSIONOBJ:A02_Objective_1`,**混合大小写**)
  - `u16-len` 描述 CSF 键(`MISSIONOBJ:A02_OBJECTIVE_1_DESC`)
  - `u8 isBonus`(1 仅出现在名字叫 BonusObjective 的记录上,8 图全吻合)
  - `u32 type`(0..4;3 = 隐藏路线目标如 S01_Objective_1B,4 = 教程目标)

八图逐字节精确对账:cannes 618/618、s01 443/443、五个教程图、一个库图 count=0。
库图(kb/*.map)与 cannes 的封装不同:外层 `EAR\0`+u32 长度+RefPack,canne 是裸
RefPack——两种都要兼容。MapCoreLibMod 没解析这个资产,格式全部自逆。

### CSF 键的大小写陷阱

地图存 `MISSIONOBJ:A02_Objective_1`,CSF 表里是全大写 `MISSIONOBJ:A02_OBJECTIVE_1`。
查找必须忽略大小写,否则标题全部落空(描述键恰好全大写,第一轮只测描述会漏掉)。

### native 侧

- `MissionObjectives` 解析并入 `parse_terrain`(带独立 try,坏数据不拖垮地形),
  `TerrainData::mission_objectives` 字段,`nativeMissionObjectives` JNI 导出为
  `\u0001` 分隔的行(字段都是 ASCII,\u0001 安全)。
- 新文件 `native/src/csf.cpp`:CSF 解码器。头 24 字节(16 头 + 2 保留 dword),
  LBL/RTS 块,16 位单位按位取反得 UTF-16LE,转 UTF-8。同时接受原始 ` FSC` 流和
  RefPack 压缩条目(ChineseT.big 是裸流,English.big 是 10FB 压缩)。
  `nativeCsfStrings(big, entry)` 导出 `LABEL\u0001text` 数组。桌面 probe 验证:
  中文 10484 标签(与 tools/csf.py 完全一致),英文 10401。
- 新 probe 子命令:`objectives <big> <entry>` 与 `csf <file> [filter]`。

### 应用侧

- TerrainViewerActivity:`buildObjectivesPanel` 黄铜风格任务卡(复用结果卡样式),
  顶部左侧;isBonus=1 的行加 ★ 金色前缀;bonus 排在最后。
- `loadCsfLabels` 静态缓存(按 big 路径),优先 ChineseT.big、回退 English.big,
  全部在后台线程;标签查找忽略大小写。
- 卡片加载完 1.2 秒自动弹出,10 秒后自动收起,点卡片收起,大厅旁的「目标」chip
  可随时唤回; skirmish/自定义图无 chunk 时 chip 不出现。

## V120 - TriggerAreas 多边形叠加层 + 修复五个扁平色绘制器的 V115 遗留 stride bug

### 新逆向：TriggerAreas chunk

Sage 地图的触发区域资产，此前未解析。结构（八图逐字节精确对账：cannes 996/996、
s01 1220/1220）：

- `u32 count`，随后每条记录：
  - `u16 名长 + 名`（编辑器标题，如 "TRIG - Island B"）
  - `u16 pad`（八图全部为 0）
  - `u32 unk`（递减的 id 型计数器，用途不明）
  - `u32 顶点数 npts`
  - `npts × (x, y) float`——SAGE 世界单位，**每格 10 单位**（cannes 坐标最大
    4704/5878，除以 10 后全部落在 585×635 网格内；除以 8 会越界，据此定标）
  - `u32 flag`（八图全部为 0）
- 典型区域：InfoBox 提示框（4 点矩形）、岛屿判定（3 点三角形）、"Intro -
  Reveal Shroud"（7 点**凹多边形**，环绕全图外围）。

顺带确认 **WaypointsList 只有 u32 ID 对（count + count×2 个 u32），无坐标无名字**
——真正带位置的 waypoint 对象在 ObjectsList 里，渲染用不上，暂不解析。

### 实现

- **native**（map_file.cpp）：TriggerAreas 解析加入 parse_terrain 尾部容错块
  （坏块不拖垮地形）；TerrainData 增加 TriggerArea 结构。
- **JNI**：`nativeTriggerAreas`（打包 float[]：count + 每区域 npts/flag/unk/坐标对）
  + `nativeTriggerAreaNames`（String[] 对齐）。load_terrain 有全局缓存，两次调用
  零额外解析。
- **渲染**（TerrainRenderer）：`buildTriggerAreas` 在 buildMesh 里把每个顶点
  `/10` 转格坐标、钳进网格、对高度图**双线性采样**再 `mapY + 0.0045` 抬升，
  保证轮廓贴地（terrain mesh 画在 2x2 格 quad 中点上，精确格高会沉进面下）。
  每区域输出 GL_LINES 轮廓 + 扇形三角半透明填充（alpha 0.30），绘制在
  地形之后、对象之前，开深度测试。
- **凹多边形处理**：第一遍扫描先量 bbox，跨度 >= 200 格的区域（如 Reveal
  Shroud）**跳过填充只画轮廓**——扇形三角化会把凹多边形的凸包整个填满，
  首测时把全图染成了洋红。

### 顺带修复：V115 顶点格式 12→15 的漏改（五个绘制器全中）

V115 把地形顶点从 12 浮点扩到 15 浮点（STRIDE 60），但五个扁平色绘制器仍按
旧 12 浮点写入，从第二个顶点起全部错位：

| 绘制器 | 影响 |
|---|---|
| drawPlacementGhost | 摆放幽灵框错位 + `/12` 顶点数错 |
| drawHpBars | 血条错位，且 `written += 12` 对 6 顶点 quad **双倍计数**，多画一倍垃圾三角形 |
| drawTracers | 曳光带错位 |
| deckVert/deckSide | 甲板错位 |
| putMarkVertex | 选中环/路径错位 |

全部补齐 `uvB2+blend1` 三个零浮点，HP 条计数改 `+= 6/18`，ghost 顶点数改
`/FLOATS_PER_VERTEX`。基线跑 combat false 从来看不到它们——正是"基线覆盖不
到的路径"类 bug。

### 调试过程中的坑

- 第一遍扫描初版漏写 `o++`（读了 npts 不前进），`ok` 判定全 false、o 错位
  级联，线顶点数瞬间爆炸到 14354——靠 bbox 日志立即定位。
- 相机/小地图驱动测试：小地图控件 bounds 用 uiautomator 拿（[1632,84]
  [1896,363]）；「目标」chip 与小地图右上重叠，点小地图东北角会误开目标卡。

### 验证

- 实机：跳转大会堂区域，洋红半透明色块精确覆盖其 bbox（网格 150..256,
  451..536），轮廓线贴合地面，建筑位于块内。
- 十图基线 10/10 shot-ok，terrain rgba_crc32 与既往完全一致，零回归。
- cannes 14 区域 / s01 19 区域全部解析，142/112 线顶点符合 npts 总和。

## V121 —— 洋红大色块的真凶：V120 触发区域无条件绘制

- **现象**：用户报 `v120_cc3.png` 贴图颜色异常，画面左半到中部一大片纯洋红。
  颜色均匀、完全遮住地面纹理，却压着树和单位——看起来像图集缺页或通道错位。
- **排查路线**：
  - grep 到 `putAreaVertex` 的顶点色就是 `(1f, 0.35f, 0.85f)`，正是这片洋红。
    所以不是贴图，是 V120 自己加的 TriggerAreas 叠加层。
  - 同场景另一张 `v120_cc2.png` 完全正常 → 排除"数据错/图集缺页"（那种错是恒定的），
    说明是**几何随视角变化**。
  - 像素量化：cc / cc3 均 27.94%，cc2 仅 0.02%。同一局同一位置，仅相机角度不同。
- **真因**：cannes 的 `area[0]` 是 348..448 × 122..308 格的三点三角形（170×186 格，
  约 1.6 万格²）。凸性没问题、单三角形扇出也不重叠，但相机一拉远它就铺满半个
  屏幕——V120 的 alpha 0.30 直接盖住地面，读起来就是"贴图坏了"。
- **修复**：
  1. 叠加层**默认关闭**（`showAreaOverlay=false`），右上「目标」下面的「区域」chip
     手动开关，开启后显示 `区域 ✓` + 黄铜亮色；无区域的地图 chip 不出现。
  2. 填充加 `isConvexPolygon()` 判据——凹多边形扇出的三角形会互相重叠，层层 0.30
     叠成不透明，这是另一条独立糊屏路径（cannes 的 `area[1]` 110×101 格即被抓到 `fill false`）。
  3. 填充尺寸上限 200 → **80 格**：凸性判据救不了"凸但很大"，只能靠尺寸门槛，
     大区域纯轮廓、小区域才淡填充。
  4. 填充 alpha 0.30 → **0.18**，两块小区域重叠时也不至于像地上破了个洞。
- **验证**：
  - 日志：cannes 14 个区域里 `fill true` 从 12 降到 7，`area[1]`（凹）与
    `area[0]`（170×186 大三角）都被排除。
  - 十图基线 10/10 shot-ok，terrain `rgba_crc32` 与 atlas `atlas_crc32` 与 V120
    逐字节一致（本次只改 Java 绘制，零 native 变更）。
  - 十图洋红像素占比全部 0.00%。
  - 手动开启：广场视角 0.00%，远景 `dist 7` 0.07%（那一块是真实显示的区域，半透明）。
- **教训**：自己加的调试叠加层用高饱和洋红当"看得见"的颜色，用户第一反应必然是
  "渲染坏了"。调试可视化要么默认关闭、要么用低饱和色，别让它进默认画面。

## V122 —— PlayerScriptsList 全解：脚本树 + 条件 + 动作名（三图 100% 对账）

- **突破点**：`PlayerScriptsList` 里 chunk 类型字段不是常量，而是**本图名字表的索引**。
  一开始按 cannes 的 73/74/75 写死，s01 直接报 `idx 70`、第三方图报 `idx 43`。
  改成先读名字表再解析，一次通三图。
- **名字表顺带暴露了整个脚本体系**：cannes 的 70..94 是
  `teamOnDestroyedScript / PlayerScriptsList / ScriptList / ScriptGroup / Script /
  OrCondition / Condition / CONDITION_TRUE / ScriptAction / TEAM_DELETE / NAMED_DELETE /
  SET_FLAG / ScriptActionFalse / PLAYER_SET_MONEY / SET_COUNTER / ...`。
  也就是说 **条件名和动作名本身就是名字表条目**，不需要逆枚举字典。
- **结构**：
  - 容器 = 连续 `[u32 ScriptList][u16 v1][u32 size][tree]`；`size` 是树的字节数，
    不是玩家数（cannes 首个 114974，还有一个 size=0 的空玩家）。
  - 节点 = `[u32 group|script][u16 ver][u32 size][u16 名长][ASCII 名][body]`，
    总长 `10+size`；body = `u16 子节点数 + 子节点 + tail`。名字是单字节 ASCII。
  - 条件/动作块同构：`[u32 type][u16 ver][u32 size][body]`，
    **类型在 body+5 的 u8**，同样索引名字表。
- **对账**（本轮最强证据）：
  - cannes 163924/163924 字节、311 节点；s01 235599/235599、494 节点；
    第三方图 37184/37184、92 节点 —— 全部零残留。
  - 258+456+86 个脚本的**动作序列全部精确走到脚本末尾**；
    cannes 1011 + s01 1701 个动作类型字节**全部映射成功、零未映射**。
    偏移错一位就会变成乱码，不会整齐地全是 `SET_FLAG`。
- **两个不能假设的地方**：
  1. 脚本体开头是注释 + 5 个标志字节，条件区/动作区必须**在 body 里搜索**，
     取"能连续走到末尾"的那段；直接按固定偏移读会得到 0 条件 0 动作。
  2. 少数节点 `size` 不含 10 字节前缀（265 个间隙里 8 个差 10、1 个差 20），
     跳转落空时 +10 重新锚定。
- **语义自检**：`Setup - CoOp` → 条件 `PLAYER_IS_HUMAN_OR_AI_PERSONALITY` → `SET_FLAG×2`；
  `Setup - Econ (Hard)` → `CONDITION_TRUE` → `PLAYER_SET_MONEY×2`；
  `Setup - Navy Un-Bribable` → `CONDITION_TRUE` → `TEAM_CHANGE_OBJECT_STATUS×7`；
  `Setup - Difficulty - EASY` → `TEAM_DELETE×4 + NAMED_DELETE×38`（按难度删初始单位）。
- **工具**：`tools/script_tree.py`（树 + 对账 + CSV）、`tools/script_dump.py`
  （可读 条件 → 动作）。中间探查用的 scripts_probe/scan/node 三个一次性脚本已删。
- **顺带修**：`tools/visual_baseline.sh` 传的是 `--ef camdist 3.0`，而 Activity 读
  `dist`，参数一直没生效；且 distance 是按地图跨度自适应的 0.16..0.80，写死 3.0
  会远 10 倍并破坏每图取景。删掉该参数，与历来基线的实际行为保持一致。
- 文档：格式细节与新工具见 `docs/SCRIPT_FORMAT.md`。
- **未解**：动作/条件 `body+5` 之后的参数值格式（命名键值对，长度随动作变化）。
  不影响"什么条件下做什么"的可读性。

## V123 — `PlayerScriptsList` 进 native，viewer 可下钻

V122 只做到了 Python 侧解析。这一版把它落进原生层，并在手机上做成了可读面板。

### 移植

`native/src/map_file.cpp` 新增 `parse_scripts()`（树）、`script_lines()`（摊平
成 tab 分隔的行，供 JNI 传输）；`split_chunks()` 里的名字表读取被抽成
`read_asset_names()` 复用——脚本的节点类型就是名字表索引，必须能单独拿到。

对账方式是把 C++ 和 Python 的输出直接 diff：

| 地图 | 行数 | 结果 |
|---|---|---|
| cannes | 1723 | 一致 |
| s01 | 2888 | 一致 |
| 第三方图 | 539 | 一致 |

`native_probe.exe scriptmap <地图>` 输出与 `build/scripts_py.py` 同格式，diff 即
验证（临时脚本不入库）。

### 三个坑

1. 类型索引按图变化（cannes 73/74/75、s01 70/84/71、第三方 43/53/44），必须查表。
2. `size` 以节点头为起点，跨度 `10 + size`；少数节点不含前缀，要 +10 重锚。
3. 条件/动作区必须在 body 里搜索"能走到末尾"的那一段；而且**比较要用严格大于**
   ——同一段里每个起点都能走到同一个终点，用 `>=` 会让最后一段覆盖整段，症状是
   "每个脚本只剩 1 条件 1 动作"。第一次移植就是这么错的，日志抓出来才发现。

### 查看器

新增 `ScriptBrowser`（Java）：玩家 → 组 → 子组/脚本 → 条件+动作，四层下钻带返回
栈，右上第 4 个 chip「脚本」控制显示。只排版当前层，因此 s01 的 2888 行也不需要
2888 个 View。

排版上踩了一个规律：`ScrollView` 固定高度时会用该高度去测量子 View，`getHeight()`
拿到的还是旧盒子；所以先降回 `WRAP_CONTENT` 让文本按自然高度排一次，再在 post 里
按 `getHeight()` 夹到上限（280dp）。地板高度写成 dp(60) 起步，避免首次闪一大块空。

`nativeScripts(big, entry)` 不经过 terrain 缓存，直接读 .big 里的 .map 条目，因此
打开面板不会打断正在跑的地形。

### 实测

| 地图 | 玩家 | 脚本 | 条件 | 动作 |
|---|---|---|---|---|
| cannes | 10 | 258 | 275 | 683 |
| s01 | 8 | 456 | 684 | 1701 |
| 第三方 `imported_from_pc` | 9 | 86 | 98 | 335 |

面板读数与 `script_dump.py` 的统计一致；`Autosaves - Objective 1 Complete` 显示为
`IF FLAG / IF FLAG / → CAMPAIGN_CREATE_AUTO_SAVE`，语义正确。十图视觉基线
10/10，terrain 与 atlas CRC 与 V122 逐字节一致（零回归）。

## V124 —— 建筑/单位/载具"贴图颜色不对"：主体记录选错 + 光照溢出

用户反馈"建筑单位载具贴图颜色都不对"。查下来不是贴图本身错，而是三件事叠在一起。

**一、模型包里装的根本不是那台车。** 一个 stem 是容器，记录表里既有主体也有
挂件（履带、翼板、灯泡、旗杆、警告贴花）。打包器原来的规则是「取第一条，
除非有名字正好叫 `NEWSKIN`」，于是记录表以 `FX_*` 起头的 stem 整台车被一颗
灯泡代表：

| 资产 | 原来装进去的 | 真正的机体 |
| --- | --- | --- |
| `suscoutvehicle_skn` | `fx_lights` 2 KB | `terrordrone` 344 KB |
| `suheavyantivehicleinfantry_skn` | `commando` 18 KB | `teslatrooper` 218 KB |
| `suantinavyshiptech2_skn` | `fxglows1` 3.7 KB | 本体 200 KB |
| `juantistructureship_skn` | `fx_shield` 26 KB | `japanantistructureship` 404 KB |
| `junavyscoutship` | `additivefx` 10 KB | 本体 120 KB |
| `juegg` | `barracksegg` 1.6 KB | `eggbase01` 97 KB |
| `sbairfield_scaffold` | `flag_01` 1.4 KB | `newskin_fence` 118 KB |
| `*_refinery_platform` | `bib` 2 KB | `platform` 276–576 KB |

改成「优先精确 `newskin`，否则最大的非噪声记录」，噪声按 `_` 切词整词判定
（`fx*`/`glow*`/`decal*`/`flare*`/`volume*`/`light`/`lights`/`gib`/`hint`/`*_col`）。
**不能按子串**：`light` 当子串会吃掉 `japanlighttransportvehicle02`，那是日本
轻型运输船的车体。

**二、挂件没合进去。** `RA3MPK06` 本来带部件表，运行时合并成一次绘制，之前只有
施工脚手架用到。现在按模块词（`tread/chassis/arm/wing/turret/barrel/shield/bib/
cylinder/object/plane/...`）补挂件，体积上限是最大件的 75%，最多 8 件——上限是
为了不把"两个备选机体"同时画出来（苏军反装甲步兵同时带 `commando` 和
`teslatrooper`，日军蛋形建筑同时带 `barracksegg` 和 `eggbase01`，这两个名字
都不是模块词）。天启 6 件、雅典娜 2 件、基地车 2 件；`SovietScoutVehicle`
顶点数从几十涨到 3380。

**三、光照溢出让浅色建筑糊成白纸。** 模型原来用 `env*0.35+0.22` 当环境光加
`0.95` 平行光，cannes（ambient 0.54 / sun 1.27）最亮面到 1.36，白墙乘 albedo
0.85 直接截顶。改成按「最亮面恰好不溢出」定标：环境光 `0.38+0.12*mean(amb)`，
平行光按地图自己的暖冷比例分到 `1.02-环境光`。cannes 得 0.44/0.575，s01
（ambient 声明 0）得 0.38/0.64。对比 `build/v124_light_ab.png`：左图屋顶全白，
右图窗户、板缝、女儿墙都在。

顺带两处：`tech3` 这类没自己贴图的变体回退到 `tech1` 的图（天启 Tech3 之前
整台车没有涂装）；确实无图的类型（`AlliedOutpost`、`CS_BeachWall*`、
`AP_MirageTree01`）从 1×1 纯色改成 64×64 程序化颗粒（按类型名做种的 ±7% 噪声 +
随高度微明暗），不再像浇铸塑料。

工程侧：`build_map_pack.sh` 里 WB 包的条目名写死成 `data\worldbuilder.manifest` /
`data\worldbuilder.bin`，实际同样叫 `data\static.bin`，装饰步骤一直是失败的
（部署的包里那 168 个街景类型是更早某次成功构建留下的）。新增
`tools/pak_replace.py`（按类型替换，保留街景）与 `tools/pak_union.py`（六张教程图
并包），改 20 个机体不必重抽 84 MB。

**验证**：十图基线 10/10，terrain 与 atlas CRC 与 V123 逐字节一致；战斗模式
60 fps（verts 约 50 万，GPU 46 MB）。部署后 cannes.pak 195 类型、tutorial.pak 104、
s01.pak 20、s01_anim.pak 144。

**仍缺**：`AlliedOutpost`/`SovietOutpost` 的漫反射图在 `StaticStream.big` 与
`WBStatic_12.big` 里都不存在（两份清单 2.4 万条记录全查过，没有
`Texture:*Outpost*`），只有网格、骨架和动画。
