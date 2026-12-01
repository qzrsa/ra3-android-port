# 原生层（C++17）状态

## 已实现

- `native/include/big_archive.hpp` + `native/src/big_archive.cpp`：BIG4/BIGF 流式读取、条目校验、原始字节提取、CRC32、TGA 头部探测。无平台相关代码，可在 Android/PC 共用。
- `native/android/ra3_jni.cpp`：JNI 桥，暴露 `nativeInfo(path)` 与 `nativeSelftest(path,name,expectedCrc)`；`jni_md.h` 提供最小 Linux/JNI 宏定义。
- `native/tools/native_probe.cpp`：PC 端 CLI（`info`/`extract`/`crc`/`selftest`/`tga`），`native/verify.sh` 是可复现验证脚本。
- `android/app/src/main/jniLibs/arm64-v8a/libra3native.so`：用 NDK r27c 交叉编译的 ARM64 原生库，AGP 直接打包，无需在工程里启用 CMake/NDK。

## 构建命令

```bash
# PC 端（Zig 0.13）
zig c++ -std=c++17 -O2 -Inative/include \
  native/tools/native_probe.cpp native/src/big_archive.cpp -o native/native_probe.exe
bash native/verify.sh <zig.exe> \
  "D:/Command and Conquer Red Alert 3/Data/Maps12.big" \
  'data\mapmetadata.manifest' <extracted-tga-path>

# Android arm64（NDK r27c）
clang++ --target=aarch64-linux-android34 -std=c++17 -O2 -shared -fPIC \
  -static-libstdc++ -Inative/include -Inative/android -I<jdk>/include \
  native/android/ra3_jni.cpp native/src/big_archive.cpp -o libra3native.so
```

## 实测结果

| 项 | 结果 |
| --- | --- |
| PC 原生 CRC vs Python `zlib.crc32` | `acd0176c` 一致（Maps12.big / `data\mapmetadata.manifest`，187 字节） |
| 原生库 ELF | ARM64（e_machine=183），依赖仅 `libc.so`/`libdl.so`/`libm.so` |
| APK 内容 | `lib/arm64-v8a/libra3native.so` |
| 手机（192.168.11.111:5555）JNI 加载 | 成功；logcat：`native info: native OK magic=BIG4 entries=1 index=53 first=data\gamestrings.csf crc32=52dce7b0` |
| 手机 Java↔C++ 交叉校验 | `native selftest: native crc32=52dce7b0 size=383779 MATCH` |
| 界面截图 | `docs/native-test.png` |

## 纹理管线（已完成）

`10 fb ...` 是 EA RefPack 压缩头，不是 TGA 头。解压后是标准 TGA，详见 `docs/REFPACK_TGA_FORMAT.md`。

- `native/include/refpack.hpp` + `native/src/refpack.cpp`：FB10 解压（2/3/4 字节命令 + 结束命令，重叠回指）。
- `native/include/tga.hpp` + `native/src/tga.cpp`：truecolor 24/32 位、type 2/10（RLE）→ top-left RGBA8888。
- `probe_texture(packed)`：一站式"RefPack→TGA→RGBA"并给出 CRC32，同时兼容未压缩标准 TGA，供 JNI 在设备端验证。
- JNI 像素接口：`nativeTextureSize` / `nativeTexturePixels` 把 RGBA8888 传给 Java 层的 GLES 渲染器（见 `docs/GLES_RENDER.md`）。
- `native_probe.cpp` 新增 `unpack` / `decode` / `bigtex` 命令。

| 项 | 结果 |
| --- | --- |
| C++ vs Python 解压+解码（`bb_dirt01.tga`） | RGBA CRC32 `94cf7696` 一致 |
| C++ vs Python（`dirt_romania01.tga`） | RGBA CRC32 `b12ce5ba` 一致 |
| 从 BIG 条目直接解码（`Terrain.big`） | RGBA CRC32 `94cf7696` 一致 |
| 手机 ARM64 JNI 纹理解码 | `native texture 256x256 packed=259701 decoded=262188 rgba_crc32=94cf7696 MATCH` |
| 界面截图 | `docs/texture-test.png` |

## 构建命令（含新源码）

```bash
# PC 端（Zig 0.13）
zig c++ -std=c++17 -O2 -Inative/include \
  native/tools/native_probe.cpp native/src/big_archive.cpp \
  native/src/refpack.cpp native/src/tga.cpp -o native/native_probe.exe

# Android arm64（NDK r27c）
clang++ --target=aarch64-linux-android34 -std=c++17 -O2 -shared -fPIC \
  -static-libstdc++ -Inative/include -Inative/android -I<jdk>/include \
  native/android/ra3_jni.cpp native/src/big_archive.cpp \
  native/src/refpack.cpp native/src/tga.cpp -o libra3native.so
```

`bash native/verify.sh` 已更新为一次编译并依次跑 `selftest` / `unpack` / `decode`。
