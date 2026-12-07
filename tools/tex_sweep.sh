#!/usr/bin/env bash
# Per-map texture accounting: how many of each map's terrain textures came out
# of Terrain.big, and which texture the cliff treatment borrowed.
set -u
ADB=/d/LDPlayer9/adb.exe
SERIAL=192.168.11.111:5555
EXT=/sdcard/Android/data/com.qzrsa.ra3port/files
PKG=com.qzrsa.ra3port
ACT=$PKG/.gles.TerrainViewerActivity
MAPS=(
 "MapsTutorial.big|data/maps/official/tutorial_controls_smith/tutorial_controls_smith.map|tutorial.pak"
 "MapsTutorial.big|data/maps/official/tutorial_basebuilding_smith/tutorial_basebuilding_smith.map|tutorial.pak"
 "MapsTutorial.big|data/maps/official/tutorial_unitfunctions_smith/tutorial_unitfunctions_smith.map|tutorial.pak"
 "MapsTutorial.big|data/maps/official/tutorial_advanced_smith/tutorial_advanced_smith.map|tutorial.pak"
 "MapsTutorial.big|data/maps/official/tutorial_protocols_smith/tutorial_protocols_smith.map|tutorial.pak"
 "MapsTutorial.big|data/maps/official/tutorial_aicommander_smith/tutorial_aicommander_smith.map|tutorial.pak"
 "cannes.big|data/maps/official/camp_a02_cannes_smith/camp_a02_cannes_smith.map|cannes.pak"
 "s01.big|data/maps/official/camp_s01_leningradcanals_rao/camp_s01_leningradcanals_rao.map|s01.pak"
 "v95_mp.big|data/maps/official/map_mp_2_black1b/map_mp_2_black1b.map|cannes.pak"
)
for row in "${MAPS[@]}"; do
  IFS='|' read -r big map pack <<< "$row"
  MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" shell am force-stop $PKG >/dev/null 2>&1
  MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" logcat -c
  MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" shell am start -n $ACT --es bigpath "$EXT/$big" --es mapname "$map" --es terrainbig "$EXT/Terrain.big" --es modelpack "$EXT/$pack" --es gamedata "$EXT/gamedata.txt" >/dev/null 2>&1
  sleep 10
  echo "$(basename "$map" .map)"
  MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" logcat -d | grep ra3port | grep -E "native terrain" | tail -1 | sed 's/^.*ra3port : /   /'
  MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" logcat -d | grep ra3port | grep -E "cliff texture|terrain slope" | tail -2 | sed 's/^.*ra3port : /   /'
done
