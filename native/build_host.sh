#!/usr/bin/env bash
# Rebuilds the host probe (native_probe.exe) from every source in the layer.
# usage: native/build_host.sh <zig-exe>
set -euo pipefail
ZIG="${1:?path to zig}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"

"$ZIG" c++ -std=c++17 -O2 -I"$ROOT/native/include" \
  "$ROOT/native/tools/native_probe.cpp" \
  "$ROOT/native/src/big_archive.cpp" \
  "$ROOT/native/src/refpack.cpp" \
  "$ROOT/native/src/tga.cpp" \
  "$ROOT/native/src/dds.cpp" \
  "$ROOT/native/src/map_file.cpp" \
  "$ROOT/native/src/csf.cpp" \
  "$ROOT/native/src/skudef.cpp" \
  "$ROOT/native/src/big_set.cpp" \
  "$ROOT/native/src/w3dmesh.cpp" \
  "$ROOT/native/src/w3dhierarchy.cpp" \
  "$ROOT/native/src/w3danim.cpp" \
  "$ROOT/native/src/w3dskin.cpp" \
  -o "$ROOT/native/native_probe.exe"
echo "built $ROOT/native/native_probe.exe"
