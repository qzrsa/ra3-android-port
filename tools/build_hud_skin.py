#!/usr/bin/env python3
"""Export the retail HUD command-row icons from the PackedImages atlases.

Positions below were verified pixel-by-pixel against the decoded atlases
(tools/icons_work/atl/img_NNN.ppm, 256x256 unless the header says otherwise):

  wrench  atlas 001 (171,167) 83x81   retail repair-mode glyph
  sellX   atlas 001 (3,36)    31x32   retail sell button (red X on olive plate)
  funds   atlas 002 (1,1)     83x81   retail credits glyph ($)
  power   atlas 074 (86,84)   82x82   retail power-off glyph (orange bolt)
  bombard atlas 072 (1,193)  60x60   ability tile: strike marker onto ground
  shock   atlas 074 (129,129) 60x60   ability tile: electric discharge

The sell tile is the whole little button, frame included: cropping from y=30
(the old box) caught the black plate above it, which is what put a dark bar
over the red arrows in the sidebar.

Outputs (into --out):
  hud_tiles.png   packed sheet, one tile per record, native size
  hud_tiles.json  {"Name": [x, y, w, h]} inside hud_tiles.png
"""
from __future__ import annotations

import argparse
import json
import struct
import zlib

# name -> (atlas, x, y, w, h)   (sellX bounds from a red-pixel scan of atlas 001)
TILES = {
    "wrench": (1, 171, 167, 83, 81),
    "sellX": (1, 3, 36, 31, 32),
    "funds": (2, 1, 1, 83, 81),
    "power": (74, 86, 84, 82, 82),
    # Commander-power tiles, picked out of the red ability set: a drop marker
    # over cargo for the paradrop and a blast streak for the artillery call.
    "bombard": (72, 1, 193, 60, 60),
    "shock": (74, 129, 129, 60, 60),
}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--atlas-dir", default="tools/icons_work/atl")
    ap.add_argument("--out", default="tools/icons_work/hud")
    args = ap.parse_args()

    def read_png(w, h, rgba):
        def chunk(typ, data):
            c = struct.pack(">I", len(data)) + typ + data
            return c + struct.pack(">I", zlib.crc32(typ + data) & 0xFFFFFFFF)
        raw = b"".join(b"\x00" + rgba[y * w * 4:(y + 1) * w * 4]
                       for y in range(h))
        return (b"\x89PNG\r\n\x1a\n"
                + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0))
                + chunk(b"IDAT", zlib.compress(raw, 9))
                + chunk(b"IEND", b""))

    pad = 2
    total_w = sum(t[3] for t in TILES.values()) + pad * (len(TILES) + 1)
    total_h = max(t[4] for t in TILES.values()) + pad * 2
    sheet = bytearray(total_w * total_h * 4)
    index = {}
    cx = pad
    for name, (n, x, y, w, h) in TILES.items():
        d = open(f"{args.atlas_dir}/img_{n:03d}.ppm", "rb").read()
        hdr = d.split(b"\n", 3)
        aw, ah = map(int, hdr[1].split())
        pix = hdr[3]
        assert x + w <= aw and y + h <= ah, (name, aw, ah)
        for yy in range(h):
            so = ((y + yy) * aw + x) * 3
            do = ((pad + yy) * total_w + cx) * 4
            for xx in range(w):
                sheet[do:do + 3] = pix[so + xx * 3:so + xx * 3 + 3]
                sheet[do + 3] = 0xFF
                do += 4
        index[name] = [cx, pad, w, h]
        cx += w + pad

    open(f"{args.out}/hud_tiles.png", "wb").write(
        read_png(total_w, total_h, bytes(sheet)))
    json.dump(index, open(f"{args.out}/hud_tiles.json", "w"), indent=1)
    print(f"tiles: {len(index)}  sheet: {total_w}x{total_h}")


if __name__ == "__main__":
    main()
