#!/usr/bin/env bash
# Verifies the fixed-tick clock and the state hash, which are the two things
# networking needs before anything else can be built on top.
#
# Usage: tools/lockstep_check.sh [seconds]
#
# What "correct" looks like:
#   - tick=N/FRAME reports 0 or 1 ticks on a 60 fps device at 1x speed, and
#     simTick advances by about 30 per second of match time.
#   - two runs with the same seed produce the same hash at the same tick.
#     Two runs with different seeds must produce different hashes, which proves
#     the hash is actually reading the simulation and not just the tick number.
set -u
ADB=/d/LDPlayer9/adb.exe
SERIAL=${SERIAL:-192.168.11.111:5555}
EXTRA=/sdcard/Android/data/com.qzrsa.ra3port/files
PKG=com.qzrsa.ra3port
ACT=$PKG/.gles.TerrainViewerActivity
WAIT=${1:-26}

launch() {
  local seed=$1
  MSYS_NO_PATHCONV=1 $ADB -s $SERIAL shell am force-stop $PKG >/dev/null 2>&1
  MSYS_NO_PATHCONV=1 $ADB -s $SERIAL logcat -c
  MSYS_NO_PATHCONV=1 $ADB -s $SERIAL shell am start -n $ACT \
    --es bigpath "$EXTRA/cannes.big" \
    --es mapname "data/maps/official/camp_a02_cannes_smith/camp_a02_cannes_smith.map" \
    --es terrainbig "$EXTRA/Terrain.big" \
    --es modelpack "$EXTRA/cannes.pak" \
    --es lookat "0,0" --ef camdist 3.0 --ef pitch 1.45 \
    --ez combat true --ei aiarmy 60 --el seed $seed >/dev/null 2>&1
  sleep $WAIT
}

report() {
  local tag=$1
  printf '\n=== %s ===\n' "$tag"
  printf 'tick pacing: '
  MSYS_NO_PATHCONV=1 $ADB -s $SERIAL logcat -d -s ra3port \
    | grep -oE 'tick=[0-9]+/[0-9]+' | tail -6 | tr '\n' ' '
  echo
  printf 'state hashes:\n'
  MSYS_NO_PATHCONV=1 $ADB -s $SERIAL logcat -d -s ra3port \
    | grep -oE 'state tick=[0-9]+ hash=[0-9a-f]+' | tail -4
}

launch 5392963
report "seed A (run 1)"
launch 5392963
report "seed A (run 2, must match run 1)"
launch 999999
report "seed B (must differ from A)"
