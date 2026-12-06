#!/usr/bin/env bash
# Frame-time forensics on one camera setup.
#
# The whole point: a vsync-locked frame is rounded up to the next refresh, so
# 17 ms and 33 ms both print as 33.3. This runs the same view four ways --
# plain, GPU-synced, and two render scales -- and prints the frame lines.
#
#   tools/frameprobe.sh [extra am start args...]
#
# Default view is cannes with the whole map in shot, which is the view that
# was stuck at 30 fps.
set -u

ADB=${ADB:-/d/LDPlayer9/adb.exe}
SERIAL=${SERIAL:-192.168.11.111:5555}
EXTRA=${EXTERNAL_FILES:-/sdcard/Android/data/com.qzrsa.ra3port/files}
WAIT=${WAIT:-14}
PKG=com.qzrsa.ra3port
ACT=$PKG/.gles.TerrainViewerActivity

BASE=(--es bigpath "$EXTRA/cannes.big"
      --es mapname "data/maps/official/camp_a02_cannes_smith/camp_a02_cannes_smith.map"
      --es terrainbig "$EXTRA/Terrain.big"
      --es modelpack "$EXTRA/cannes.pak"
      --es lookat "0,0" --ef camdist 3.0 --ef pitch 1.45
      --ez combat false)

run() {
  local label=$1; shift
  MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" shell am force-stop $PKG >/dev/null 2>&1
  MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" logcat -c
  MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" shell am start -n $ACT \
    "${BASE[@]}" "$@" >/dev/null 2>&1
  sleep "$WAIT"
  local line
  line=$(MSYS_NO_PATHCONV=1 "$ADB" -s "$SERIAL" logcat -d -s ra3port \
    | grep -E 'frame [0-9.]+ ms' | tail -1)
  printf '%-22s %s\n' "$label" "${line:-no frame line}"
}

run "plain" 
run "gpu finish" --ez finish true
run "res 0.5 + finish" --ef res 0.5 --ez finish true
run "res 0.25 + finish" --ef res 0.25 --ez finish true
run "res 1.0 + finish + nocull" --ez finish true --ez nocull true

# Second pass: same view, one variable per run. `nopropbatch` submits the same
# vertices as ~5x more draw calls, so the two paths together price a draw.
run "plain res 0.25" --ef res 0.25
run "finish, no merge" --ez finish true --ez nopropbatch true
run "plain, no merge" --ez nopropbatch true
run "finish (repeat)" --ez finish true
