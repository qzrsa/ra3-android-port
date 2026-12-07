#!/usr/bin/env bash
# Builds libra3native.so for arm64-v8a and installs it into the APK jniLibs dir.
# Requires: ANDROID_NDK (defaults to the NDK used during port bring-up) and JDK17.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
NDK="${ANDROID_NDK:-/d/WorkBuddy/spaces/2026_12_01_09-44-45/ndk/android-ndk-r27c}"
JDK="${JAVA_HOME:-/d/WorkBuddy/spaces/2026_12_01_09-44-45/jdk17}"
CXX="$(cygpath -m "$NDK")/toolchains/llvm/prebuilt/windows-x86_64/bin/clang++.exe"
OUT="$(cygpath -m "$ROOT")/android/app/src/main/jniLibs/arm64-v8a/libra3native.so"

"$CXX" \
  --target=aarch64-linux-android34 \
  -std=c++17 -O2 -fPIC -shared \
  -static-libstdc++ -Wl,--exclude-libs,ALL \
  -llog \
  -I"$(cygpath -m "$HERE")/include" -I"$(cygpath -m "$HERE")/android" \
  -I"$(cygpath -m "$JDK")/include" -I"$(cygpath -m "$JDK")/include/win32" \
  "$(cygpath -m "$HERE")/android/ra3_jni.cpp" \
  "$(cygpath -m "$HERE")/src/big_archive.cpp" \
  "$(cygpath -m "$HERE")/src/refpack.cpp" \
  "$(cygpath -m "$HERE")/src/tga.cpp" \
  "$(cygpath -m "$HERE")/src/map_file.cpp" \
  "$(cygpath -m "$HERE")/src/csf.cpp" \
  "$(cygpath -m "$HERE")/src/w3dmesh.cpp" \
  "$(cygpath -m "$HERE")/src/w3dhierarchy.cpp" \
  "$(cygpath -m "$HERE")/src/w3danim.cpp" \
  "$(cygpath -m "$HERE")/src/w3dskin.cpp" \
  "$(cygpath -m "$HERE")/src/skudef.cpp" \
  "$(cygpath -m "$HERE")/src/big_set.cpp" \
  "$(cygpath -m "$HERE")/src/dds.cpp" \
  -o "$OUT"

ls -l "$OUT"
