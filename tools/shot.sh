#!/usr/bin/env bash
# Grabs one screenshot per map, several angles, so terrain and texture problems
# can be looked at rather than guessed at.
#
# Usage: tools/shot.sh <tag> <big> <map> <pack> [extra am-start args...]
set -u
ADB=/d/LDPlayer9/adb.exe
SERIAL=${SERIAL:-192.168.11.111:5555}
EXTRA=/sdcard/Android/data/com.qzrsa.ra3port/files
PKG=com.qzrsa.ra3port
ACT=$PKG/.gles.TerrainViewerActivity
TAG=$1; BIG=$2; MAP=$3; PACK=$4; shift 4

MSYS_NO_PATHCONV=1 $ADB -s $SERIAL shell am force-stop $PKG >/dev/null 2>&1
MSYS_NO_PATHCONV=1 $ADB -s $SERIAL logcat -c
MSYS_NO_PATHCONV=1 $ADB -s $SERIAL shell am start -n $ACT \
  --es bigpath "$EXTRA/$BIG" --es mapname "$MAP" \
  --es terrainbig "$EXTRA/Terrain.big" --es modelpack "$EXTRA/$PACK" \
  "$@" >/dev/null 2>&1
sleep 14
# Capture on the device, then pull. `exec-out screencap -p` lets the host's
# adb mix its own multi-display warning into the PNG stream, which corrupts the
# file; a shell redirection on the device keeps the bytes pure.
MSYS_NO_PATHCONV=1 $ADB -s $SERIAL shell screencap -p /sdcard/ra3_shot.png >/dev/null 2>&1
MSYS_NO_PATHCONV=1 $ADB -s $SERIAL pull /sdcard/ra3_shot.png "build/shot_$TAG.png" >/dev/null 2>&1
echo "build/shot_$TAG.png $(stat -c%s "build/shot_$TAG.png") bytes"
