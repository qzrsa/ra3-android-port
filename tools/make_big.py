"""Build a test BIG that carries a custom terrain texture next to a map.

This is deliberately not a general packer: tools/bigpack.py already writes the
BIG4 layout correctly. What this adds is a synthetic TGA with a colour that
cannot be confused with retail, so the "map archive wins over Terrain.big"
lookup can be verified from a log line and a screenshot.

usage: python tools/make_big.py out.big map.map [TextureName]
"""

import os
import struct
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from bigpack import write_big


def make_tga(r, g, b, size=256):
    """Uncompressed 24-bit TGA, top-left origin, BGR rows."""
    header = struct.pack("<BBBHHBHHHHBB", 0, 0, 2, 0, 0, 0, 0, 0,
                         size, size, 24, 0x20)
    rows = []
    for y in range(size):
        shade = 1.0 - (y / size) * 0.20
        row = bytes([int(b * shade), int(g * shade), int(r * shade)]) * size
        rows.append(row)
    return header + b"".join(rows)


if __name__ == "__main__":
    out_big = sys.argv[1]
    map_path = sys.argv[2]
    name = sys.argv[3] if len(sys.argv) > 3 else "Grass_CapeCod05"
    tga_path = os.path.join(os.path.dirname(out_big), name + ".tga")
    with open(tga_path, "wb") as f:
        f.write(make_tga(220, 30, 30))  # loud red, never a retail grass colour
    total = write_big(out_big, [
        ("data\\maps\\custom\\imported_from_pc.map", map_path),
        ("additional\\arts\\terrain\\" + name + ".tga", tga_path),
    ])
    print(f"map={map_path} texture={name} total={total}")
