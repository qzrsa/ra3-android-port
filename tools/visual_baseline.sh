#!/usr/bin/env bash
# Multi-map VISUAL baseline. crash_sweep.sh only counts crashes; this captures
# a fixed-camera screenshot and the terrain metrics for every map, so a change
# that "looks right on cannes" cannot silently wreck the other maps.
set -u
ADB=/d/LDPlayer9/adb.exe
SERIAL=192.168.11.111:5555
EXTRA=/sdcard/Android/data/com.qzrsa.ra3port/files
PKG=com.qzrsa.ra3port
ACT=$PKG/.gles.TerrainViewerActivity
OUT=build/baseline
mkdir -p "$OUT"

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
  "ImportedFromPC.big|data/maps/custom/imported_from_pc.map|cannes.pak"
)

: > "$OUT/metrics.txt"
for row in "${MAPS[@]}"; do
  IFS='|' read -r big map pack <<< "$row"
  name=$(basename "$map" .map)
  MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" shell am force-stop $PKG >/dev/null 2>&1
  MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" logcat -c
  MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" shell am start -n $ACT \
    --es bigpath "$EXTRA/$big" --es mapname "$map" \
    --es terrainbig "$EXTRA/Terrain.big" --es modelpack "$EXTRA/$pack" \
    --ef pitch 1.45 --ez combat false >/dev/null 2>&1
  # No `dist` on purpose. The Activity reads "dist", and distance is adaptive
  # per map (defaultDistanceFor: 0.16..0.80 from the cell span). The old
  # `--ef camdist 3.0` was a typo that never did anything, and now that the
  # name is right, 3.0 would be ~10x too far anyway - a fixed value would also
  # break the per-map framing. Leaving it out keeps what every baseline so far
  # actually used.
  sleep 13
  MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" shell screencap -p /sdcard/ra3_base.png >/dev/null 2>&1
  MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" pull /sdcard/ra3_base.png "$OUT/$name.png" >/dev/null 2>&1
  line=$(MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" logcat -d -s ra3port 2>/dev/null | grep -m1 'native terrain')
  printf '%-40s %s\n' "$name" "${line:-NO_TERRAIN_LOG}" >> "$OUT/metrics.txt"
  printf '%-40s %s\n' "$name" "$(test -s "$OUT/$name.png" && echo shot-ok || echo SHOT-MISSING)"
done

python tools/contact_sheet.py "$OUT" || true
echo "baseline -> $OUT/contact.png + $OUT/metrics.txt"
