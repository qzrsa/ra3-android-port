#!/usr/bin/env bash
# V108 regression: every map, fresh process, count crashes and report any
# exception class. A 60 fps reading with a crash behind it is worth nothing.
set -u
ADB=/d/LDPlayer9/adb.exe
SERIAL=192.168.11.111:5555
EXTRA=/sdcard/Android/data/com.qzrsa.ra3port/files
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

printf '%-42s %-6s %s\n' MAP CRASH EXCEPTION
for row in "${MAPS[@]}"; do
  IFS='|' read -r big map pack <<< "$row"
  name=$(basename "$map" .map)
  MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" shell am force-stop $PKG >/dev/null 2>&1
  MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" logcat -c
  MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" shell am start -n $ACT \
    --es bigpath "$EXTRA/$big" --es mapname "$map" \
    --es terrainbig "$EXTRA/Terrain.big" --es modelpack "$EXTRA/$pack" >/dev/null 2>&1
  sleep 11
  out=$(MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" logcat -d 2>/dev/null)
  # Only this app's pid counts. The device logs its own NullPointerExceptions
  # from VpnManagerService on every launch, and a plain "Exception" grep picks
  # them up: a regression report that blames the app for a Samsung service is
  # worse than no report.
  pid=$(printf '%s' "$out" | grep -oE "Start proc [0-9]+:com\.qzrsa\.ra3port" | grep -oE '[0-9]+' | tail -1)
  if [ -n "$pid" ]; then
    mine=$(printf '%s' "$out" | grep -E "^\S+ \S+ +$pid ")
  else
    mine=$(printf '%s' "$out" | grep -E 'qzrsa\.ra3port')
  fi
  c=$(printf '%s' "$mine" | grep -cE 'FATAL EXCEPTION|AndroidRuntime: .*Exception')
  exc=$(printf '%s' "$mine" | grep -oE 'java\.lang\.[A-Za-z]+Exception' | head -1)
  printf '%-42s %-6s %s\n' "$name" "$c" "${exc:--}"
done
