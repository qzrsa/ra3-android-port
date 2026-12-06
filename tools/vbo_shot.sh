#!/usr/bin/env bash
# Capture the same cannes camera with static geometry on the GPU and on the CPU.
#
#   tools/vbo_shot.sh [tag] [extra am start args...]
#
# `--ez freeze true --ez noanim true --ez combat false` pins the scene, so the
# two frames differ only in where the vertices live.
set -u

ADB=${ADB:-/d/LDPlayer9/adb.exe}
SERIAL=${SERIAL:-192.168.11.111:5555}
EXTRA=${EXTERNAL_FILES:-/sdcard/Android/data/com.qzrsa.ra3port/files}
PKG=com.qzrsa.ra3port
ACT=$PKG/.gles.TerrainViewerActivity
ROOT="D:/WorkBuddy/spaces/2026_12_01_09-44-45/ra3-android-port"
TAG=${1:-v103}
shift || true

BASE=(--es bigpath "$EXTRA/cannes.big"
      --es mapname "data/maps/official/camp_a02_cannes_smith/camp_a02_cannes_smith.map"
      --es terrainbig "$EXTRA/Terrain.big"
      --es modelpack "$EXTRA/cannes.pak"
      --ez freeze true --ez combat false --ez noanim true)

shoot() {
  local out=$1; shift
  MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" shell am force-stop $PKG >/dev/null 2>&1
  MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" logcat -c
  MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" shell am start -n $ACT "${BASE[@]}" "$@" >/dev/null 2>&1
  sleep 13
  MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" shell screencap -p /sdcard/vbo.png
  MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" pull /sdcard/vbo.png "$out" >/dev/null 2>&1
  MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" logcat -d -s ra3port \
    | grep -E 'terrain VBO' | tail -1 | sed "s|^|  ${out##*/}: |"
}

shoot "$ROOT/docs/${TAG}_gpu.png" "$@"
shoot "$ROOT/docs/${TAG}_cpu.png" "$@" --ez novbo true
