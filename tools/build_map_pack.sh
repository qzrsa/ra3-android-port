#!/usr/bin/env bash
# Build a model pack for one map, in three steps that used to be typed by hand:
#
#   1. native_probe modelpack  - resolve every ObjectsList type to its mesh,
#                                texture, skeleton and one animation clip
#   2. tools/anim_pack.py      - attach the whole clip set (idle/walk/run/attack)
#   3. tools/build_decor_pack.py - optional: add scenery from the WorldBuilder
#                                stream (trees, statues, walls, street props)
#   4. report                  - entry count, size, and which types are stranded
#
# Usage:
#   tools/build_map_pack.sh <game-data-dir> <staticbig> <mapbig> <mapentry> <out.pak> [wbdatabig]
#
# Example:
#   tools/build_map_pack.sh "/d/Command and Conquer Red Alert 3/Data" \
#       StaticStream.big MapsCampaign.big \
#       'data\maps\official\camp_s01_leningradcanals_rao\camp_s01_leningradcanals_rao.map' \
#       s01_anim.pak
#
# The pack is what the app loads through `--es modelpack`. A pack built for one
# map carries only that map's object types: the Leningrad campaign level needs
# 144 types (20 units/buildings + 124 WorldBuilder props) and about 59 MB once
# every prop carries a diffuse sheet.
set -euo pipefail

if [ $# -lt 5 ]; then
    sed -n '2,22p' "$0" | sed 's/^# \{0,1\}//'
    exit 2
fi

DATA=$1
STATIC=$2
MAPBIG=$3
MAPENTRY=$4
OUT=$5
WBDATA=${6-}
# Extra modelpack stems (SovietMiner:suharvester_skn ...) ride on $7+.
shift 5
if [ -n "$WBDATA" ]; then shift; fi   # drop the WBDATA positional
EXTRA_STEMS="$@"

# The map archive usually lives next to the game data, but a trimmed map .big
# kept elsewhere is common while iterating. Accept an absolute path instead of
# gluing it onto $DATA.
case "$MAPBIG" in
    /*|[A-Za-z]:[\/]*) MAPPATH="$MAPBIG" ;;
    *) MAPPATH="$DATA/$MAPBIG" ;;
esac

ROOT=$(cd "$(dirname "$0")/.." && pwd)
PROBE="$ROOT/native/native_probe.exe"
[ -x "$PROBE" ] || PROBE="$ROOT/native/native_probe"
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

echo "== 1/4 resolve types from $MAPENTRY"
"$PROBE" modelpack "$DATA/$STATIC" 'data\static.manifest' 'data\static.bin' \
    "$MAPPATH" "$MAPENTRY" "$WORK/raw.pak" $EXTRA_STEMS

echo "== 2/4 attach clip sets"
# anim_pack.py needs the decompressed streams; both are RefPack inside the .big.
"$PROBE" stream "$DATA/$STATIC" 'data\static.manifest' "$WORK/static_manifest.raw" >/dev/null
"$PROBE" stream "$DATA/$STATIC" 'data\static.bin' "$WORK/static.bin.raw" >/dev/null
python3 "$ROOT/tools/anim_pack.py" \
    --static-bin "$WORK/static.bin.raw" \
    --manifest "$WORK/static_manifest.raw" \
    --pack "$WORK/raw.pak" \
    --out "$OUT"

if [ -n "$WBDATA" ]; then
    echo "== 3/4 add WorldBuilder scenery from $WBDATA"
    "$PROBE" objectlist "$MAPPATH" "$MAPENTRY" > "$WORK/objects.txt"
    # The WorldBuilder store names its streams `data\static.*`, not
    # `data\worldbuilder.*`; asking for the latter made every decor pass die
    # with "entry not found" and silently shipped a pack with no street props.
    "$PROBE" stream "$DATA/$WBDATA" 'data\static.manifest' \
        "$WORK/wb.manifest" >/dev/null
    python3 "$ROOT/tools/build_decor_pack.py" \
        --wb-big "$DATA/$WBDATA" \
        --manifest "$WORK/wb.manifest" \
        --object-list "$WORK/objects.txt" \
        --base "$OUT" --out "$WORK/with_decor.pak"
    mv "$WORK/with_decor.pak" "$OUT"
fi

echo "== done: $OUT"
ls -l "$OUT"
