#!/usr/bin/env bash
# Map smoke test: launch every map the device holds, one per process, and
# report what the log says about it.
#
# Each run is a fresh process, so a map that fails to parse cannot hide behind
# the previous one. The line we care about is `native terrain ... x y ...`,
# followed by `GLES terrain ...` (the mesh was built) and the frame rate.
#
#   tools/map_sweep.sh [seconds-per-map]
#
# adb path can be overridden: ADB=/path/to/adb tools/map_sweep.sh
set -u

ADB=${ADB:-/d/LDPlayer9/adb.exe}
SERIAL=${SERIAL:-192.168.11.111:5555}
EXTRA=${EXTERNAL_FILES:-/sdcard/Android/data/com.qzrsa.ra3port/files}
WAIT=${1:-12}
PKG=com.qzrsa.ra3port
ACT=$PKG/.gles.TerrainViewerActivity

# big|map entry|model pack. Forward slashes in the entry name: the native
# reader takes the archive path literally.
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

printf '%-44s %-6s %-10s %-8s %s\n' MAP TERRAIN OBJECTS ORE FPS
for row in "${MAPS[@]}"; do
  IFS='|' read -r big map pack <<< "$row"
  name=$(basename "$map" .map)
  MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" shell am force-stop $PKG >/dev/null 2>&1
  MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" logcat -c
  MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" shell am start -n $ACT \
    --es bigpath "$EXTRA/$big" --es mapname "$map" \
    --es terrainbig "$EXTRA/Terrain.big" --es modelpack "$EXTRA/$pack" >/dev/null 2>&1
  sleep "$WAIT"
  log=$(MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" logcat -d -s ra3port)
  t=$(echo "$log" | grep -o 'GLES terrain [0-9]*x[0-9]* .*objects=[0-9]*' | tail -1 \
      | sed -E 's/GLES terrain ([0-9]+)x([0-9]+).*objects=([0-9]+)/\1x\2/')
  o=$(echo "$log" | grep -o 'objects=[0-9]*' | tail -1 | cut -d= -f2)
  ore=$(echo "$log" | grep -o 'economy: [0-9]* ore nodes' | tail -1 | cut -d' ' -f2)
  fps=$(echo "$log" | grep -oE '\([0-9]+ fps\)' | tail -1)
  [ -z "$t" ] && t=PARSE-FAIL
  [ -z "$o" ] && o=-
  [ -z "$ore" ] && ore=0
  printf '%-44s %-6s %-10s %-8s %s\n' "${name:0:44}" "$t" "$o" "$ore" "${fps:-no-frame}"
done
