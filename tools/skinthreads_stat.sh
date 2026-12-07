#!/usr/bin/env bash
# Mean and best pose-phase wall time per thread count, on one settled scene.
#
# The point of averaging over a dozen frames rather than reading one: a
# fan-out frame and a serial frame print the same wall time when the fan-out
# silently declines to engage, and a single sample cannot tell a 3.5 ms
# lost-wake-up spike from a steady cost. Both fooled an earlier reading.
#
#   tools/skinthreads_stat.sh [army] [threads...]
#
set -u
ADB=${ADB:-/d/LDPlayer9/adb.exe}
SERIAL=${SERIAL:-192.168.11.111:5555}
EXTRA=${EXTERNAL_FILES:-/sdcard/Android/data/com.qzrsa.ra3port/files}
ARMY=${1:-200}
shift $(( $# > 0 ? 1 : 0 ))
THREADS=("${@:-1 2 3}")
PKG=com.qzrsa.ra3port
ACT=$PKG/.gles.TerrainViewerActivity

run() {
  local threads=$1 army=$2
  MSYS_NO_PATHCONV=1 $ADB -s $SERIAL shell am force-stop $PKG >/dev/null 2>&1
  MSYS_NO_PATHCONV=1 $ADB -s $SERIAL logcat -c
  MSYS_NO_PATHCONV=1 $ADB -s $SERIAL shell am start -n $ACT \
    --es bigpath "$EXTRA/cannes.big" \
    --es mapname "data/maps/official/camp_a02_cannes_smith/camp_a02_cannes_smith.map" \
    --es terrainbig "$EXTRA/Terrain.big" \
    --es modelpack "$EXTRA/cannes.pak" \
    --es lookat "0,0" --ef camdist 3.0 --ef pitch 1.45 \
    --ez combat true --ei skinthreads $threads --ei aiarmy $army >/dev/null 2>&1
  sleep 42
  MSYS_NO_PATHCONV=1 $ADB -s $SERIAL logcat -d -s ra3port \
    | grep -E 'frame [0-9.]+ ms' | tail -12 \
    | grep -oE 'smt=[0-9]+/[0-9]+us' | sed -E 's/smt=([0-9]+)\/([0-9]+)us/\2/' \
    | awk -v t=$threads '{s+=$1; n++; if(min==""||$1<min)min=$1} END {printf "thr=%d n=%d mean=%.0f min=%d us\n", t, n, s/n, min}'
}

for t in "${THREADS[@]}"; do run "$t" "$ARMY"; done
