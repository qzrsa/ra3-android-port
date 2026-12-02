#!/usr/bin/env python3
"""Extract RA3 command-bar button icons from the PackedImages atlases.

The retail asset stream (StaticStream.big) stores 86 256x256 RGB atlases named
PackedImages_001..086.  Every UI tile is described by a 36-byte
PackedTextureImage record (w, h, x, y + atlas size 256x256) in the static
manifest, but the record does NOT name its atlas.  Empirically (verified
pixel-by-pixel on atlases 006-010):

  * PackedTextureImage records appear in the manifest in case-insensitive
    alphabetical name order.
  * 106x106 Button_* records cycle through slots TL(1,1) TR(109,1) BL(1,109)
    BR(109,109); a record at TL opens a new atlas.  Records whose position
    breaks the cycle (mixed-size strays) do not consume a slot.
  * Anchor: Button_AlliedAirfield_on opens atlas 006 (pixel-verified).

Outputs (into --out):
  button_icons.png   packed NxM tile sheet, one 106x106 RGBA tile per type
  button_icons.json  {"<type>": [col, row]}
  contact_sheet.png  labelled sheet for visual verification

Usage:
  python tools/build_icons.py --dump icons_work/icons_all.txt \
      --atlas-dir icons_work/atl --gamedata gamedata.txt --out <dir>
"""
from __future__ import annotations

import argparse
import json
import re
import struct
import sys

TL, TR, BL, BR = (1, 1), (109, 1), (1, 109), (109, 109)
GRID_106 = [TL, TR, BL, BR]
# 82x82 icons pack as a 3x3 grid inside one atlas
GRID_82 = [(x, y) for y in (1, 85, 169) for x in (1, 85, 169)]
ANCHOR_NAME = "Button_AlliedAirfield_on"
ANCHOR_ATLAS = 6
TILE = 106

# buildable type -> button record name overrides (abbreviation / re-spelling)
ALIAS = {
    "japanconstructionyard": "Button_JapanConYard",
    "sovietconstructionyard": "Button_SovietConYard_small",
    "japanbasedefenseadvanced": "Button_JapanBaseDefenseAdv",
    "sovietbasedefenseadvanced": "Button_SovietBaseDefenseAdv_small",
    "japancommandotech1": "Button_JapanCommandoTech1",
    "sovietcommandotech1": "Button_SovietCommando_small",
    "alliedcommandotech1": "Button_AlliedCommandoTech1_on_02",
    "sovietpowerplantadvanced": "Button_SovietPowerPlantAdv_small",
    "japanantivehiclevehicletech1": "Button_JapanAntiVehicleVehicleTech1",
    "japanantivehiclevehicletech1_naval": "Button_JapanAntiVehicleVehicleTech1",
    "japanantivehiclevehicletech3": "Button_JapanAntiVehicleVehicleTech3",
    "sovietantivehiclevehicletech1": "Button_SovietAntiVehicleVehicleTech1_small",
    "sovietantivehiclevehicletech3": "Button_SovietAntiVehicleVehicleTech3_small",
    "sovietantiairvehicletech1": "Button_SovietAntiAirVehicleTech1_small",
    "sovietantivehicleinfantry": "Button_SovietAntiVehicleInfantry_small",
    "sovietheavyantivehicleinfantry": "Button_SovietHeavyAntiVehicleInfantry_small",
    "sovietantistructurevehicle": "Button_SovietAntiStructureVehicle_small",
    "sovietantistructureship": "Button_SovietAntiStructureShip_small",
    "sovietantinavyshiptech1": "Button_SovietAntiNavyShipTech1_small",
    "sovietantinavyshiptech2": "Button_SovietAntiNavyShipTech2_small",
    "sovietantiairship": "Button_SovietAntiAirShip_small",
    "sovietantiairship_ground": "Button_SovietAntiAirShip_small",
    "sovietantigroundaircraft": "Button_SovietAntiGroundAircraft_small",
    "sovietbomberaircraft": "Button_SovietBomberAircraft_small",
    "sovietfighteraircraft": "Button_SovietFighterAircraft_small",
    "sovietnavalyard": "Button_SovietNavalYard_small",
    "sovietsuperweapon": "Button_SovietSuperWeapon_small",
    "sovietsuperweaponadvanced": "Button_SovietSuperWeaponAdv_small",
    "sovietsurveyor": "Button_SovietSurveyor_small",
    "sovietsurveyor_naval": "Button_SovietSurveyor_small",
    "sovietscoutvehicle": "Button_SovietScoutVehicle_small",
    "sovietsciencelab": None,
    # no dedicated button asset exists for these; nearest visible variant
    "alliedattackdrone": "UnitTypeIcon_BurstDrone",
    "sovietpowerplant": "Button_SovietPowerPlant_small",
    "sovietantivehiclevehicletech2": "Button_SovietAntiVehicleVehicleTech3_small",
    "alliedantiairvehicletech1": "Button_AlliedAntiInfantryVehicle_on",
    "japanantiairship": "Button_JapanAntiAirVehicleTech1_heli",
    "japanantiairship_ground": "Button_JapanAntiAirVehicleTech1_heli",
    "japanantiairvehicletech1": "Button_JapanAntiAirVehicleTech1_walker",
    "japanantiinfantryvehicle": "Button_JapanAntiInfantryVehicle_mecha",
    # miners / naval variants reuse their land icons
    "alliedminer": "Button_AlliedHarvester_on",
    "alliedminer_naval": "Button_AlliedHarvester_on",
    "japanminer": "Button_JapanHarvester",
    "japanminer_naval": "Button_JapanHarvester",
    "sovietminer": "Button_SovietHarvester_small",
    "sovietminer_naval": "Button_SovietHarvester_small",
    "alliedmcv_naval": "Button_AlliedMCV_on",
    "japanmcv_naval": "Button_JapanMCV",
    "sovietmcv_naval": "Button_SovietMCV_small",
    "alliedantiinfantryvehicle_ground": "Button_AlliedAntiInfantryVehicle_on",
    # Japan egg builds all use the egg icon
    "japanbarracksegg": "Button_JapanEgg",
    "japanbasedefenseegg": "Button_JapanEgg",
    "japanbasedefenseadvancedegg": "Button_JapanEgg",
    "japannavalyardegg": "Button_JapanEgg",
    "japanpowerplantegg": "Button_JapanEgg",
    "japanrefineryegg": "Button_JapanEgg",
    "japansuperweaponegg": "Button_JapanEgg",
    "japansuperweaponadvancedegg": "Button_JapanEgg",
    "japantechstructureegg": "Button_JapanEgg",
    "japanwarfactoryegg": "Button_JapanEgg",
    "japansuperweaponadvanced": "Button_JapanSuperWeaponAdv",
}


def load_records(dump_path):
    recs = []
    for line in open(dump_path):
        m = re.match(r"(PackedTextureImage:\S+)\s+([0-9a-f]+)", line)
        if not m:
            continue
        f = struct.unpack("<9I", bytes.fromhex(m.group(2))[:36])
        recs.append({"name": m.group(1).split(":", 1)[1],
                     "w": f[2], "h": f[3], "x": f[4], "y": f[5]})
    return recs


def walk_groups(buttons):
    """Group manifest records into atlases.

    Any record at TL(1,1) opens a new atlas.  106x106 records cycle the 2x2
    grid; 82x82 records pack as a 3x3 grid (e.g. the six PlayerPower skill
    atlases between the Japan and Soviet building blocks).

    A few records are stored out of alphabetical order (e.g.
    Button_SovietPowerPlant_small sits just before Button_SovietPowerPlantAdv
    but packs into the PowerPlantAdv atlas at TR).  Such out-of-order 106px
    records are buffered and re-attached to the nearest group - next first,
    then previous - with a free matching slot.
    """
    groups = []
    strays = []  # (record, group_count_when_seen)
    cur = None
    started = False
    for r in buttons:
        if not started:
            if r["name"] != ANCHOR_NAME:
                continue
            started = True
        grid = GRID_106 if (r["w"], r["h"]) == (106, 106) else \
            GRID_82 if (r["w"], r["h"]) == (82, 82) else None
        if grid is None:
            strays.append((r, len(groups)))
            continue
        key = (r["x"], r["y"])
        if key == TL:
            cur = {"used": {key}, "members": [r]}
            groups.append(cur)
            continue
        if cur is not None and key in grid and key not in cur["used"] \
                and (r["w"], r["h"]) == (cur["members"][0]["w"], cur["members"][0]["h"]):
            cur["used"].add(key)
            cur["members"].append(r)
            continue
        strays.append((r, len(groups)))
    # Re-attach out-of-order 106px records.  The record sits just before its
    # own atlas's TL in the stream, so ONLY the immediate next group is
    # tried; anything that does not fit there is a genuine stray (special
    # structures / stance buttons packed elsewhere) and is dropped.
    def try_attach(r, gi):
        key = (r["x"], r["y"])
        if key not in GRID_106 or gi >= len(groups):
            return False
        g = groups[gi]
        if (g["members"][0]["w"], g["members"][0]["h"]) != (106, 106):
            return False
        if key in g["used"]:
            return False
        g["used"].add(key)
        g["members"].append(r)
        return True
    still = []
    for r, gi in strays:
        if not try_attach(r, gi):
            still.append(r)
    return groups, still


def build_index(dump_path):
    recs = load_records(dump_path)
    buttons = [r for r in recs if r["name"].startswith("Button_")]
    groups, strays = walk_groups(buttons)
    index = {}
    for gi, g in enumerate(groups):
        atlas = ANCHOR_ATLAS + gi
        for r in g["members"]:
            index[r["name"]] = (atlas, r["x"], r["y"], r["w"], r["h"])
    # Unit-type icons live in atlases past the Button block (6..66).  The
    # BurstDrone icon (25x32 @ 1,200) was located by pixel scan: atlas 078
    # shows the white drone silhouette at exactly this rect.  Used for
    # alliedattackdrone, which has no Button_* asset at all (it is a
    # carrier-launched pseudo unit, $10 / 0s, never in the real build bar).
    for r in recs:
        if r["name"] == "UnitTypeIcon_BurstDrone":
            index[r["name"]] = (78, r["x"], r["y"], r["w"], r["h"])
    return index, strays


def button_candidates(t, lower_index):
    """Button record names for a buildable type, best first (case-insensitive)."""
    want = [("button_" + t + "_on"), ("button_" + t), ("button_" + t + "_small")]
    if t in ALIAS and ALIAS[t]:
        want.insert(0, ALIAS[t].lower())
    out = []
    for w in want:
        real = lower_index.get(w)
        if real:
            out.append(real)
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dump", default="icons_work/icons_all.txt")
    ap.add_argument("--atlas-dir", default="icons_work/atl")
    ap.add_argument("--gamedata", default="gamedata.txt")
    ap.add_argument("--out", default="icons_work/out")
    args = ap.parse_args()
    index, strays = build_index(args.dump)
    print(f"groups anchored: atlas span -> {ANCHOR_ATLAS + max(0, 0)}..")
    # read buildable types
    types = []
    for line in open(args.gamedata):
        p = line.rstrip("\n").split("\t")
        if p[0].startswith("#"):
            continue
        if len(p) > 4 and p[4] == "1":
            types.append(p[0])
    print(f"buildable types: {len(types)}")

    atlas_cache = {}
    def atlas_img(n):
        if n not in atlas_cache:
            d = open(f"{args.atlas_dir}/img_{n:03d}.ppm", "rb").read()
            p = d.split(b"\n", 3)
            atlas_cache[n] = p[3]
        return atlas_cache[n]

    def crop(atlas, x, y, w, h):
        src = atlas_img(atlas)
        rows = []
        for yy in range(y, y + h):
            off = (yy * 256 + x) * 3
            row = src[off:off + w * 3]
            rgba = bytearray()
            for i in range(0, len(row), 3):
                rgba += row[i:i + 3] + b"\xff"
            rows.append(bytes(rgba))
        return b"".join(rows)

    # map types
    lower_index = {n.lower(): n for n in index}
    mapping = {}
    missing = []
    for t in types:
        hit = None
        for cand in button_candidates(t, lower_index):
            if cand in index:
                hit = (cand, index[cand])
                break
        if not hit:
            missing.append(t)
            continue
        mapping[t] = hit[1]
    print(f"mapped: {len(mapping)}  missing: {len(missing)}")
    for t in missing:
        print("  missing:", t)

    # pack tiles
    cols = 8
    rows_n = (len(mapping) + cols - 1) // cols
    W, H = cols * TILE, rows_n * TILE
    sheet = bytearray(W * H * 4)
    jidx = {}
    order = sorted(mapping)
    for i, t in enumerate(order):
        atlas, x, y, w, h = mapping[t]
        px = crop(atlas, x, y, w, h)
        # tiny unit-type icons (e.g. 25x32 BurstDrone) get an integer
        # nearest-neighbour upscale so they stay crisp at button size
        f = max(1, min((TILE - 8) // w, (TILE - 8) // h))
        if f > 1:
            up = bytearray()
            for r in range(h):
                row = px[r * w * 4:(r + 1) * w * 4]
                line = bytearray()
                for cix in range(w):
                    line += row[cix * 4:(cix + 1) * 4] * f
                up += line * f
            px, w, h = bytes(up), w * f, h * f
        cx, cy = (i % cols) * TILE, (i // cols) * TILE
        # centre smaller tiles (82px skills, 25px unit icons) inside the
        # 106px cell - the app crops fixed 106x106 cells off this sheet
        dx, dy = (TILE - w) // 2, (TILE - h) // 2
        for r in range(h):
            dst = ((cy + dy + r) * W + cx + dx) * 4
            sheet[dst:dst + w * 4] = px[r * w * 4:(r + 1) * w * 4]
        jidx[t] = [i % cols, i // cols]
    import os
    os.makedirs(args.out, exist_ok=True)
    # write PNG via zlib (no PIL dependency on the pack side; PIL if available)
    try:
        from PIL import Image
        img = Image.frombytes("RGBA", (W, H), bytes(sheet))
        img.save(f"{args.out}/button_icons.png")
        # contact sheet with labels
        from PIL import ImageDraw
        cs = Image.new("RGB", (W, H), (16, 16, 16))
        cs.paste(img, (0, 0), img)
        dr = ImageDraw.Draw(cs)
        for t, (cx, cy) in jidx.items():
            dr.text((cx * TILE + 2, cy * TILE + 2), t[:18], fill=(255, 220, 80))
        cs.save(f"{args.out}/contact_sheet.png")
        print("wrote contact_sheet.png")
    except ImportError:
        # raw fallback: .rgba + json
        open(f"{args.out}/button_icons.rgba", "wb").write(bytes(sheet))
        print("PIL unavailable; wrote raw rgba")
    json.dump(jidx, open(f"{args.out}/button_icons.json", "w"), indent=1)
    print("wrote button_icons.json")


if __name__ == "__main__":
    main()
