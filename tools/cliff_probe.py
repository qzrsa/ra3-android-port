#!/usr/bin/env python3
"""What the map itself says about cliffs: BlendTileData's CliffTextures array.

The chunk layout (docs/MAP_FORMAT.md) is

    u32 numTiles, u16 tiles[area], u16 blends[area], u16 threeWay[area],
    u16 cliffTextures[area], then the bit arrays

so every cell carries three tile indices, not one. This port has always read
only `tiles`, which is why a level shelf of the *cliff* tile renders as a flat
lavender rectangle: the cell is on a cliff and retail draws it with the cliff
tile, while the ground tile it also carries happens to be the flat one.

This script answers three questions about a map:

  1. how often cliffTextures differs from tiles, and by how much;
  2. whether those cells are the steep ones (slope from the heightmap);
  3. how steep a cell has to be before the cliff tile is used.

usage: python tools/cliff_probe.py <map.map>
"""

from __future__ import annotations

import os
import struct
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from scan_textures import refpack_expand


def load_inner(path: str) -> bytes:
    raw = open(path, "rb").read()
    outer = refpack_expand(raw)
    if outer[:4] == b"EAR\x00":
        n, = struct.unpack_from("<I", outer, 4)
        inner = refpack_expand(outer[8:8 + n])
    else:
        inner = outer
    assert inner[:4] == b"CkMp", "not CkMp"
    return inner[4:]


def split_chunks(d: bytes) -> dict:
    nnames, = struct.unpack_from("<I", d, 0)
    pos = 4
    names = {}
    for i in range(nnames, 0, -1):
        nlen = d[pos]
        nm = d[pos + 1:pos + 1 + nlen].decode("ascii", "replace")
        names[i] = nm
        pos = pos + 1 + nlen + 4
    out = {}
    while pos + 10 <= len(d):
        idx, ver, size = struct.unpack_from("<IHI", d, pos)
        if idx not in names or size > len(d) - pos - 10:
            break
        out[names[idx]] = (ver, d[pos + 10:pos + 10 + size])
        pos = pos + 10 + size
    return out


def main():
    path = sys.argv[1]
    chunks = split_chunks(load_inner(path))
    hver, h = chunks["HeightMapData"]
    width, height = struct.unpack_from("<II", h, 0)
    border_count, = struct.unpack_from("<I", h, 12)
    ho = 16 + border_count * (16 if hver >= 6 else 8)
    area, = struct.unpack_from("<I", h, ho)
    ho += 4
    elev = struct.unpack_from("<%dH" % area, h, ho)
    print("map %dx%d area %d, heights %d..%d" % (width, height, area, min(elev), max(elev)))

    bver, b = chunks["BlendTileData"]
    bo = 0
    num, = struct.unpack_from("<I", b, bo)
    bo += 4
    assert num == area, (num, area)
    tiles = struct.unpack_from("<%dH" % area, b, bo)
    bo += area * 2
    blends = struct.unpack_from("<%dH" % area, b, bo)
    bo += area * 2
    three = struct.unpack_from("<%dH" % area, b, bo)
    bo += area * 2
    cliff = struct.unpack_from("<%dH" % area, b, bo)

    # Slope of each cell, in heightmap units per cell (before any vertical
    # exaggeration): a plain central difference on the 4-neighbourhood.
    def slope(i):
        x, y = i % width, i // width
        if x == 0 or y == 0 or x == width - 1 or y == height - 1:
            return 0.0
        dhx = (elev[i + 1] - elev[i - 1]) * 0.5
        dhy = (elev[i + width] - elev[i - width]) * 0.5
        return (dhx * dhx + dhy * dhy) ** 0.5

    same = diff = 0
    cliff_zero = 0
    slope_cliff = []
    slope_plain = []
    for i in range(area):
        s = slope(i)
        if cliff[i] == 0 or cliff[i] == 0xffff:
            cliff_zero += 1
            if i % 7 == 0:
                slope_plain.append(s)
        elif cliff[i] == tiles[i]:
            same += 1
        else:
            diff += 1
            slope_cliff.append(s)
    print("cliffTextures: zero/ffff %d, equals tile %d, differs %d"
          % (cliff_zero, same, diff))

    def quant(v, edges=(0.5, 1, 2, 3, 5, 8, 12)):
        lo = 0.0
        out = []
        for e in edges:
            out.append(sum(1 for x in v if lo <= x < e))
            lo = e
        out.append(sum(1 for x in v if x >= lo))
        return out

    edges = (0.5, 1, 2, 3, 5, 8, 12)
    print("slope histogram (heightmap units/cell)")
    print("  bands      ", " ".join("<%g" % e for e in edges) + " >=%g" % edges[-1])
    print("  cliff cells", quant(slope_cliff, edges))
    print("  plain (1/7)", quant(slope_plain, edges))
    # Which tile indices the cliff cells use, and how far they sit from the
    # ground tile - a cliff tile is a different texture (>= 64 apart), not a
    # sub-cell of the same texture.
    far = sum(1 for i in range(area)
              if cliff[i] not in (0, 0xffff) and abs(cliff[i] - tiles[i]) >= 64)
    print("cliff tile in a different texture than the ground tile: %d cells" % far)


if __name__ == "__main__":
    main()
