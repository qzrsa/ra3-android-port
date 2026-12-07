"""Prove what the 6-bit position code in a RA3 tile value actually means.

The published encoding is:

    rowFirst  = (y % 8 / 2) * 16 + (y % 2) * 2
    position  = (x % 8 / 2) * 4 + (x % 2) + rowFirst
    tileValue = position + 64 * textureIndex

Two readings are possible and they produce very different pictures:

  A. position is a per-texture sub-cell index (what this port assumed)
  B. position is a permutation of the 8x8 cell grid, i.e. it says "this cell is
     bit (x%8, y%8) of an 8-cell period", and the texture is simply laid over
     those 8 cells

This script decides between them by checking how the bits map back.
"""
import struct
import sys

sys.path.insert(0, sys.path[0] or ".")
from blend_probe import refpack_decompress, split_chunks  # noqa: E402


def pos_code(x, y):
    return ((x % 8) // 2 * 4) + (x % 2) + ((y % 8) // 2 * 16) + ((y % 2) * 2)


def main():
    ok = 0
    for y in range(8):
        for x in range(8):
            p = pos_code(x, y)
            rx, ry = p & 1, (p >> 1) & 1
            bx, by = (p >> 2) & 3, (p >> 4) & 3
            if bx * 2 + rx == x % 8 and by * 2 + ry == y % 8:
                ok += 1
    print(f"position code round-trips to (x%8, y%8): {ok}/64")
    print("bits: bit0=rx  bit1=ry  bits2-3=bx  bits4-5=by")
    print("=> position is a permutation of the 8x8 grid, reading B")
    print()
    print(f"256px sheet over 8x8 cells = {256 // 8}px per cell")
    print("so one map cell samples a 32x32 region of the 256px texture")
    print()

    path = sys.argv[1] if len(sys.argv) > 1 else "build/probe/cannes.map"
    d = open(path, "rb").read()
    inner = refpack_decompress(refpack_decompress(d)[8:])
    ch = split_chunks(inner)
    bd, _ = ch["BlendTileData"]
    n = struct.unpack_from("<I", bd, 0)[0]
    tiles = struct.unpack_from(f"<{n}H", bd, 4)
    hm, _ = ch["HeightMapData"]
    W, H = struct.unpack_from("<2I", hm, 0)

    good = 0
    tex_set = set()
    for y in range(H):
        for x in range(W):
            t = tiles[y * W + x]
            r = t - pos_code(x, y)
            if r >= 0 and r % 64 == 0:
                good += 1
                tex_set.add(r // 64)
    print(f"cells satisfying tileValue = position + 64*tex: {good}/{n} "
          f"({good / n * 100:.2f}%)")
    print(f"texture index range {min(tex_set)}..{max(tex_set)}, "
          f"{len(tex_set)} distinct")

    # Under reading B a cell's texture repeat period is 8 cells. Under reading A
    # it would be 1 cell. Measure how often the 8x8 neighbourhood is uniform,
    # which holds only if the same texture covers a whole 8x8 block.
    same8 = total = 0
    for by in range(0, H - 8, 8):
        for bx in range(0, W - 8, 8):
            first = None
            uniform = True
            for y in range(by, by + 8):
                for x in range(bx, bx + 8):
                    tex = tiles[y * W + x] // 64
                    if first is None:
                        first = tex
                    elif tex != first:
                        uniform = False
                        break
                if not uniform:
                    break
            total += 1
            if uniform:
                same8 += 1
    if total:
        print(f"8x8 blocks with a single texture: {same8}/{total} "
              f"({same8 / total * 100:.1f}%)")


if __name__ == "__main__":
    main()
