#!/usr/bin/env python3
"""Locate the retail commander-power tiles and export a labelled contact sheet.

The 54 ``Button_PlayerPower_*`` records live in the 82x82 nine-up atlases
(tools/build_icons.py describes the packing rule).  This script reuses that
walker, crops each record out of its atlas and lays them out in one sheet so
the tiles can be matched to powers by eye.

Outputs (into --out):
  power_sheet.png   labelled grid, one tile per power
  power_tiles.json  {"Power_Name": [x, y, w, h]} inside power_tiles.png
  power_tiles.png   packed strip, native 82x82 size, for the app asset

Usage:
  python tools/power_icons.py --atlas-dir tools/icons_work/atl \
      --out tools/icons_work/power
"""
from __future__ import annotations

import argparse
import json
import os
import struct
import sys
import zlib

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from build_icons import load_records, walk_groups, ANCHOR_ATLAS  # noqa: E402


def read_ppm(path):
    """P6, three header lines: magic / "<w> <h>" / maxval, then binary."""
    d = open(path, "rb").read()
    parts = d.split(b"\n", 3)
    w, h = (int(v) for v in parts[1].split())
    return w, h, parts[3]


def crop(img, W, H, x, y, w, h):
    rows = []
    for yy in range(y, y + h):
        off = (yy * W + x) * 3
        row = img[off:off + w * 3]
        rgba = bytearray()
        for i in range(0, len(row), 3):
            rgba += row[i:i + 3] + b"\xff"
        rows.append(bytes(rgba))
    return b"".join(rows)


def png(w, h, rgba):
    def chunk(typ, data):
        c = struct.pack(">I", len(data)) + typ + data
        return c + struct.pack(">I", zlib.crc32(typ + data) & 0xFFFFFFFF)
    raw = b"".join(b"\x00" + rgba[y * w * 4:(y + 1) * w * 4] for y in range(h))
    return (b"\x89PNG\r\n\x1a\n"
            + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(raw, 9))
            + chunk(b"IEND", b""))


# The tiles the port actually ships.  The three protocol trees are not
# parallel: the Allies and Soviets each carry a tier of building-click
# superweapons, the Empire carries two of its own, and the counts differ
# (5 / 6 / 5).  Key -> retail record name (the power it was drawn for).
SELECT = {
    # Allied
    "paradrop":    "Paradrop2",          # paras over a supply crate
    "precision":   "PrecisionStrike",    # dive-bomber silhouette
    "cryo":        "CryoSatellite1",     # snowflake in orbit
    "chronorift":  "ChronoRift1",        # torn ring with shift arrows
    "particle":    "ParticleCannon",     # collider beam
    # Soviet
    "orbital":     "OrbitalRefuse1",     # burning debris pod
    "magnetic":    "MagneticSatellite1", # lift arrows
    "singularity": "MagneticSingularity",# collapsing gravity well
    "desolator":   "DesolatorBomb1",     # green radiation bloom
    "ironcurtain": "IronCurtain",        # the red dome
    "vacuum":      "VacuumBomb",         # implosion bloom
    # Japan
    "balloon":     "BalloonAttack1",     # falling balloon bombs
    "final":       "FinalSquadron1",     # kamikaze wing
    "emperor":     "EmperorRage1",       # oni mask
    "psionic":     "Telekenetic",        # psionic decimator emitter
    "nano":        "Nanoswarm",          # nanite dome
}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dump", default="tools/icons_work/icons_all.txt")
    ap.add_argument("--atlas-dir", default="tools/icons_work/atl")
    ap.add_argument("--out", default="tools/icons_work/power")
    ap.add_argument("--app-assets", default="android/app/src/main/assets")
    args = ap.parse_args()
    os.makedirs(args.out, exist_ok=True)

    recs = load_records(args.dump)
    buttons = [r for r in recs if r["name"].startswith("Button_")]
    groups, _ = walk_groups(buttons)
    index = {}
    for gi, g in enumerate(groups):
        atlas = ANCHOR_ATLAS + gi
        for r in g["members"]:
            index[r["name"]] = (atlas, r["x"], r["y"], r["w"], r["h"])

    powers = sorted(n for n in index if n.startswith("Button_PlayerPower_"))
    print(f"resolved {len(powers)} of 54 power buttons")

    tiles = {}
    sheet = []
    for n in powers:
        atlas, x, y, w, h = index[n]
        W, H, img = read_ppm(f"{args.atlas_dir}/img_{atlas:03d}.ppm")
        if (W, H) != (256, 256):
            print(f"  ! {n}: atlas {atlas} is {W}x{H}")
        tiles[n] = (atlas, x, y, w, h, crop(img, W, H, x, y, w, h))
        sheet.append(n)

    # Packed strip for the app: 82px wide columns, four rows.
    S = 82
    cols = 4
    rows = (len(sheet) + cols - 1) // cols
    sw, sh = cols * S, rows * S
    strip = bytearray(sw * sh * 4)
    pos = {}
    for i, n in enumerate(sheet):
        cx, cy = (i % cols) * S, (i // cols) * S
        data = tiles[n][5]
        for yy in range(S):
            dst = ((cy + yy) * sw + cx) * 4
            strip[dst:dst + S * 4] = data[yy * S * 4:(yy + 1) * S * 4]
        pos[n.replace("Button_PlayerPower_", "")] = [cx, cy, S, S]
    open(f"{args.out}/power_tiles.png", "wb").write(png(sw, sh, bytes(strip)))
    json.dump(pos, open(f"{args.out}/power_tiles.json", "w"), indent=1)
    print(f"strip {sw}x{sh} -> {args.out}/power_tiles.png")

    # Labelled sheet: tile + 4x text drawn as blocks is overkill; instead emit
    # a numbered grid so names can be read off the printed list.
    grid = 3  # 3 tiles per row
    cell = S + 4
    gw = grid * cell
    gh = ((len(sheet) + grid - 1) // grid) * cell
    out = bytearray(b"\x20\x20\x20\xff" * (gw * gh))
    for i, n in enumerate(sheet):
        cx, cy = (i % grid) * cell, (i // grid) * cell
        data = tiles[n][5]
        for yy in range(S):
            dst = ((cy + yy) * gw + cx) * 4
            out[dst:dst + S * 4] = data[yy * S * 4:(yy + 1) * S * 4]
    open(f"{args.out}/power_sheet.png", "wb").write(png(gw, gh, bytes(out)))

    # ---- App asset: just the twelve shipped powers, keyed by role.
    if args.app_assets:
        keys = list(SELECT)
        S2 = 82
        cols2 = 4
        rows2 = (len(keys) + cols2 - 1) // cols2
        aw, ah = cols2 * S2, rows2 * S2
        strip2 = bytearray(aw * ah * 4)
        table = {}
        for i, k in enumerate(keys):
            name = "Button_PlayerPower_" + SELECT[k]
            if name not in index:
                print(f"  ! {k}: {name} did not resolve")
                continue
            atlas, x, y, w, h = index[name]
            W2, H2, img = read_ppm(f"{args.atlas_dir}/img_{atlas:03d}.ppm")
            data = crop(img, W2, H2, x, y, w, h)
            cx, cy = (i % cols2) * S2, (i // cols2) * S2
            for yy in range(h):
                dst = ((cy + yy) * aw + cx) * 4
                strip2[dst:dst + w * 4] = data[yy * w * 4:(yy + 1) * w * 4]
            table[k] = [cx, cy, w, h]
        os.makedirs(args.app_assets, exist_ok=True)
        open(f"{args.app_assets}/power_tiles.png", "wb").write(
            png(aw, ah, bytes(strip2)))
        json.dump(table, open(f"{args.app_assets}/power_tiles.json", "w"),
                  indent=1)
        print(f"app asset {aw}x{ah} -> {args.app_assets}/power_tiles.png "
              f"({len(table)} tiles)")

    for i, n in enumerate(sheet):
        atlas, x, y, w, h, _ = tiles[n]
        print(f"{i:2d} {n.replace('Button_PlayerPower_', ''):24s} atlas {atlas:3d} "
              f"@{x:3d},{y:3d} {w}x{h}")


if __name__ == "__main__":
    main()
