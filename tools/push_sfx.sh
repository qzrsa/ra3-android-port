#!/bin/sh
# Push the packed WAVs to the device.
#
# `adb push <dir>` nests the folder (sfx/sfx/) and batch pushes can silently
# drop files, so the reliable path is one tar: build it, push the single file,
# unpack on the device.
#
# Usage: tools/push_sfx.sh [serial] [local-dir]
set -eu

ADB="${ADB:-/c/Users/QZRS/Desktop/QtScrcpy-win-x64-v3.3.1/adb.exe}"
SERIAL="${1:-192.168.11.111:5555}"
SRC="${2:-build/sfx3}"
BASE=/sdcard/Android/data/com.qzrsa.ra3port/files

tar cf "$SRC.tar" -C "$SRC" .
"$ADB" -s "$SERIAL" shell "mkdir -p $BASE/sfx && rm -f $BASE/sfx/*.wav $BASE/sfx/sfx.index"
"$ADB" -s "$SERIAL" push "$SRC.tar" "$BASE/sfx.tar"
"$ADB" -s "$SERIAL" shell "cd $BASE/sfx && tar xf ../sfx.tar && rm -f ../sfx.tar && ls *.wav | wc -l"
rm -f "$SRC.tar"
