#!/usr/bin/env python3
"""Which of a map's terrain textures can actually be found in Terrain.big.

The atlas builder falls back to a palette colour for a texture it cannot
decode, and for a name it cannot classify that palette colour is a hash-derived
pastel. A shelf of that pastel is what the "lavender ledge" turned out to be, so
the question worth asking is which names are missing, not what colour to paint
them.

usage: python tools/terrain_tex_map.py <map.map> [Terrain.big]
"""

from __future__ import annotations

import os
import struct
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from cliff_probe import load_inner, split_chunks
from big_tool import BigArchive  # noqa: E402


def normalized(name: str) -> str:
    """Stem of the file name, letters and digits only: `tGrass_Yucatan02.tga`
    in the archive has to answer to `Grass_Yucatan02` in the map."""
    stem = name.rsplit(".", 1)[0]
    return "".join(c.lower() for c in stem if c.isalnum())


def main():
    path = sys.argv[1]
    terrain_big = sys.argv[2] if len(sys.argv) > 2 else None
    chunks = split_chunks(load_inner(path))
    _, b = chunks["BlendTileData"]
    area, = struct.unpack_from("<I", b, 0)
    bo = 4 + area * 2 * 4
    # Bit arrays sit between the three u16 arrays and the texture records:
    # impassability, to-players, passage widths, extra passability, visibility,
    # buildability, air, tiberium (v27), each (width+7)/8 * height bytes, then
    # one byte per cell of shrubbery density.
    width, height = struct.unpack_from("<II", chunks["HeightMapData"][1], 0)
    bo += ((width + 7) // 8) * height * 8
    bo += area
    cell_count, blends_plus, cliff_plus, tex_count = struct.unpack_from("<IIII", b, bo)
    bo += 16
    names = []
    for _ in range(tex_count):
        cell_start, cell_n, cell_size, magic = struct.unpack_from("<IIII", b, bo)
        bo += 16
        nlen, = struct.unpack_from("<H", b, bo)
        bo += 2
        names.append(b[bo:bo + nlen].decode("ascii", "replace"))
        bo += nlen
    print("map %d cells, %d textures, cells/texture %d" % (area, tex_count, cell_count))

    have = {}
    if terrain_big:
        arc = BigArchive(terrain_big)
        for e in arc.entries:
            name = e["name"]
            key = normalized(name.rsplit("\\", 1)[-1].rsplit("/", 1)[-1])
            have.setdefault(key, name)
        print("terrain big entries: %d" % len(have))

    missing = []
    for i, n in enumerate(names):
        key = normalized(n)
        hit = have.get(key) or have.get("t" + key)
        cells = 0
        if not hit:
            missing.append(i)
        print("  [%2d] %-24s %s" % (i, n, hit if hit else "MISSING -> palette"))
    if missing:
        print("missing texture indices:", missing)
        # Which cells use a missing texture: tile // 64.
        tiles = struct.unpack_from("<%dH" % area, b, 4)
        counts = {}
        for t in tiles:
            counts[t // 64] = counts.get(t // 64, 0) + 1
        for i in missing:
            print("  missing [%d] %s covers %d cells (%.1f%%)"
                  % (i, names[i], counts.get(i, 0), 100.0 * counts.get(i, 0) / area))


if __name__ == "__main__":
    main()
