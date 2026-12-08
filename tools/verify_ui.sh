#!/usr/bin/env bash
# Install the current APK, launch the s01 campaign map, grab a 1920x1080 HUD
# screenshot and diff it against the pre-UI-work capture in build/shot_imp_a.png.
#
# The phone's wireless-debugging port changes between sessions; pass it as
# SERIAL=192.168.111.5:33319 when the automatic probe cannot decide.
set -u

ROOT=$(cd "$(dirname "$0")/.." && pwd)
ADB=${ADB:-/c/Users/QZRS/Desktop/QtScrcpy-win-x64-v3.3.1/adb.exe}
PKG=com.qzrsa.ra3port
ACT=$PKG/.gles.TerrainViewerActivity
EXTRA=/sdcard/Android/data/com.qzrsa.ra3port/files
BASE=${BASE:-build/shot_imp_a.png}
OUT=${OUT:-build/ui/after.png}

cd "$ROOT" || exit 1

if [ -z "${SERIAL:-}" ]; then
  SERIAL=$("$ADB" devices | awk '$2 == "device" {print $1; exit}')
fi
if [ -z "$SERIAL" ]; then
  echo "no authorised device: run 'adb pair' or enable USB debugging" >&2
  exit 2
fi
echo "device $SERIAL"

MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" install -r \
  android/app/build/outputs/apk/debug/app-debug.apk 2>&1 | tail -1
MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" shell am force-stop "$PKG" >/dev/null 2>&1
MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" logcat -c
MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" shell am start -n "$ACT" \
  --es bigpath "$EXTRA/s01.big" \
  --es mapname "data/maps/official/camp_s01_leningradcanals_rao/camp_s01_leningradcanals_rao.map" \
  --es terrainbig "$EXTRA/Terrain.big" \
  --es modelpack "$EXTRA/s01.pak" \
  --es animpack "$EXTRA/s01_anim.pak" \
  --ez combat false >/dev/null 2>&1
# The map auto-fights itself to a victory screen in about eight seconds; with
# combat off the HUD stays readable for a clean capture.
sleep 14

mkdir -p build/ui
# `exec-out` can splice adb's own warning into the PNG stream, so capture on
# the device first and pull the file.
MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" shell screencap -p /sdcard/ra3_ui.png >/dev/null 2>&1
MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" pull /sdcard/ra3_ui.png "$OUT" >/dev/null 2>&1
echo "$OUT $(stat -c%s "$OUT" 2>/dev/null) bytes"

if [ -f "$BASE" ]; then
  python tools/hud_diff.py "$BASE" "$OUT" build/ui/hud_regions.png
fi
echo "--- sfx routing ---"
MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" logcat -d -s ra3port | grep "sfx:" | head -6
