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
  "$ROOT/native/src/dds.cpp" \
  "$ROOT/native/src/map_file.cpp" \
  "$ROOT/native/src/skudef.cpp" \
  "$ROOT/native/src/big_set.cpp" \
  "$ROOT/native/src/w3dmesh.cpp" \
  "$ROOT/native/src/w3dhierarchy.cpp" \
  "$ROOT/native/src/w3danim.cpp" \
  "$ROOT/native/src/w3dskin.cpp" \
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
# Some reference TGAs ship RefPack-compressed, others are plain TGA. Only the
# former needs the extra unpack step; decode() handles both afterwards.
if [[ "$(od -An -tx1 -N2 "$TGA" | tr -d ' \n')" == "10fb" ]]; then
  "$ROOT/native/native_probe.exe" unpack "$TGA"
fi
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
