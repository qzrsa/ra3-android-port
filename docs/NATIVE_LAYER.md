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

## TGA 探测结论

从 `Terrain.big` 提取的 `art\terrain\bb_dirt01.tga` 头部为
`10 fb 04 00 2c e0 00 00 02 00 18 00 fb 01 00 01 20 08`，探测结果：
`valid=1 standard=0 w=507 h=256 bpp=32 type=4`。

这不是标准 TGA（color map type 0xfb、image type 4），说明 RA3 的纹理条目使用了自定义封装/压缩。**纹理解码尚未实现**，当前只做头部探测与原始字节提取。这是 V1 的剩余工作。
