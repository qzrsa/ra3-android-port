#!/bin/sh
# 一轮验证：编译 -> 装机 -> 冷启动教程图 -> 截图 -> 裁右栏与命令键。
# 用法: tools/vshot.sh <tag>
set -e
TAG=${1:-v58}
ROOT="D:/WorkBuddy/spaces/2026_12_01_09-44-45/ra3-android-port"
A=D:/LDPlayer9/adb.exe
DEV=192.168.11.111:5555
GRADLE=/c/Users/QZRS/.gradle/wrapper/dists/gradle-8.2-bin/bbg7u40eoinfdyxsxr3z4i7ta/gradle-8.2/bin/gradle.bat

cd "$ROOT/android"
"$GRADLE" -p . assembleDebug -q 2>&1 | grep -i "error:" && exit 1 || true

MSYS_NO_PATHCONV=1 $A -s $DEV install -r app/build/outputs/apk/debug/app-debug.apk | tail -1
MSYS_NO_PATHCONV=1 $A -s $DEV shell am force-stop com.qzrsa.ra3port
MSYS_NO_PATHCONV=1 $A -s $DEV shell am start -n com.qzrsa.ra3port/.gles.TerrainViewerActivity \
  --es bigpath /sdcard/Android/data/com.qzrsa.ra3port/files/MapsTutorial.big \
  --es mapname "data/maps/official/tutorial_controls_smith/tutorial_controls_smith.map" \
  --es terrainbig /sdcard/Android/data/com.qzrsa.ra3port/files/Terrain.big \
  --es modelpack /sdcard/Android/data/com.qzrsa.ra3port/files/tutorial.pak \
  --es gamedata /sdcard/Android/data/com.qzrsa.ra3port/files/gamedata.txt >/dev/null
sleep 9
MSYS_NO_PATHCONV=1 $A -s $DEV shell screencap -p /sdcard/$TAG.png
MSYS_NO_PATHCONV=1 $A -s $DEV pull /sdcard/$TAG.png "$ROOT/docs/$TAG.png" | tail -1

python3 - "$ROOT/docs/$TAG.png" "$ROOT/docs/${TAG}_keys.png" <<'PY'
import sys
from PIL import Image
im = Image.open(sys.argv[1])
side = im.crop((1430, 0, im.width, im.height)); side.save(sys.argv[1].replace('.png','_side.png'))
crop = im.crop((1440, 418, 1890, 522))
crop = crop.resize((crop.width*3, crop.height*3), Image.NEAREST); crop.save(sys.argv[2])
print('size', im.size)
PY
