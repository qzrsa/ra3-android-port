#!/usr/bin/env bash
# Reproducible host verification of the native layer.
# usage: native/verify.sh <zig-exe> <big-archive> <entry-name> <extracted-tga> [map-big] [map-entry] [terrain-big]
set -euo pipefail
ZIG="$1"
BIG="$2"
ENTRY="$3"
TGA="$4"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"

"$ZIG" c++ -std=c++17 -O2 -I"$ROOT/native/include" \
  "$ROOT/native/tools/native_probe.cpp" \
  "$ROOT/native/src/big_archive.cpp" \
  "$ROOT/native/src/refpack.cpp" \
  "$ROOT/native/src/tga.cpp" \
  "$ROOT/native/src/map_file.cpp" \
  -o "$ROOT/native/native_probe.exe"

EXPECTED=$(python - "$BIG" "$ENTRY" "$ROOT/tools" <<'PY'
import sys, zlib
sys.path.insert(0, sys.argv[3])
from big_tool import BigArchive
with BigArchive(sys.argv[1]) as big:
    entry = big.get(sys.argv[2])
    print(f"{zlib.crc32(big.read_entry(entry)):08x}")
PY
)
echo "python_crc32=$EXPECTED"
"$ROOT/native/native_probe.exe" selftest "$BIG" "$ENTRY" "$EXPECTED"
"$ROOT/native/native_probe.exe" unpack "$TGA"
"$ROOT/native/native_probe.exe" decode "$TGA"

if [[ $# -ge 6 ]]; then
  MAP_BIG="$5"
  MAP_ENTRY="$6"
  TERRAIN_BIG="${7:-}"
  echo "--- terrain ---"
  "$ROOT/native/native_probe.exe" map "$MAP_BIG" "$MAP_ENTRY" | head -2
  "$ROOT/native/native_probe.exe" objects "$MAP_BIG" "$MAP_ENTRY"
  "$ROOT/native/native_probe.exe" terrain "$MAP_BIG" "$MAP_ENTRY" "$TERRAIN_BIG"
fi
