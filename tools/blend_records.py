"""Decode the BlendInfo table and work out what a blends[] value indexes.

Layout confirmed against the published C# BlendTileData parser:

  u32 area
  u16 tiles[area], blends[area], singleEdge[area], cliff[area]
  bit arrays: impassable, toPlayers, passageWidth, extraPassable, visibility,
              buildability, toAir, tiberium          (8 x rowBytes*height)
  u8  dynamicShrubbery[area]
  u32 textureCellCount, blendsCount+1, cliffCount+1, textureCount
  textures...
  u32 magic1 (0x41F00000 = 30.0f), i32 magic2 (0)
  BlendInfo[blendsCount]        <- 18 bytes each:
      i32  secondaryTextureTile
      u8[6] blendDirection      (each byte 0 or 1)
      u32 i3, u32 i4

The question this script answers: does blends[y][x] index BlendInfo directly,
and does secondaryTextureTile hold a texture index or a full tile value?
"""
import struct
import sys
from collections import Counter

sys.path.insert(0, sys.path[0] or ".")
from blend_probe import refpack_decompress, split_chunks  # noqa: E402


def main():
    path = sys.argv[1] if len(sys.argv) > 1 else "build/probe/cannes.map"
    d = open(path, "rb").read()
    inner = refpack_decompress(refpack_decompress(d)[8:])
    ch = split_chunks(inner)
    bd, ver = ch["BlendTileData"]
    hm, _ = ch["HeightMapData"]
    W, H = struct.unpack_from("<2I", hm, 0)
    n = struct.unpack_from("<I", bd, 0)[0]
    assert n == W * H, f"area {n} vs {W}x{H}"

    off = 4
    tiles = struct.unpack_from(f"<{n}H", bd, off); off += n * 2
    blends = struct.unpack_from(f"<{n}H", bd, off); off += n * 2
    single = struct.unpack_from(f"<{n}H", bd, off); off += n * 2
    cliff = struct.unpack_from(f"<{n}H", bd, off); off += n * 2

    rowbytes = (W + 7) // 8
    off += rowbytes * H * 8          # 8 bit arrays
    off += W * H                     # dynamicShrubbery
    cell_count, blends1, cliffs1, tex_count = struct.unpack_from("<4I", bd, off)
    off += 16
    names = []
    for _ in range(tex_count):
        off += 16
        ln = struct.unpack_from("<H", bd, off)[0]
        off += 2
        names.append(bd[off:off + ln].decode("latin-1"))
        off += ln
    magic1, magic2 = struct.unpack_from("<Ii", bd, off)
    off += 8
    blends_count = blends1 - 1
    tail = len(bd) - off
    print(f"cellCount={cell_count} blendsCount={blends_count} textures={tex_count}")
    print(f"magic1={magic1:#x} ({struct.unpack('<f', struct.pack('<I', magic1))[0]}) "
          f"magic2={magic2}")
    print(f"records: {tail} bytes / 18 = {tail / 18:.3f} "
          f"(expect {blends_count})")

    recs = []
    for i in range(min(blends_count, tail // 18)):
        o = off + i * 18
        sec = struct.unpack_from("<i", bd, o)[0]
        dirs = list(bd[o + 4:o + 10])
        i3, i4 = struct.unpack_from("<II", bd, o + 10)
        recs.append((sec, dirs, i3, i4))
    print(f"\nfirst 8 records (secondaryTextureTile, direction, i3, i4):")
    for i, (sec, dirs, i3, i4) in enumerate(recs[:8]):
        print(f"  [{i:5d}] sec={sec:5d} dir={dirs} i3={i3:#010x} i4={i4:#010x}")

    secs = [r[0] for r in recs]
    print(f"\nsecondaryTextureTile range {min(secs)}..{max(secs)}")
    print(f"  as texture index (tile/64): {max(secs) // 64} max")
    print(f"  distinct values: {len(set(secs))}")
    print(f"  values >= texCount*64 ({tex_count * 64}): "
          f"{sum(1 for v in secs if v >= tex_count * 64)}")

    # Direction byte patterns
    dirpat = Counter(bytes(r[1]) for r in recs)
    print(f"\nblendDirection patterns (top 6):")
    for pat, cnt in dirpat.most_common(6):
        print(f"  {list(pat)} -> {cnt}")

    # Does blends[] index the record table directly?
    nz = [b for b in blends if b]
    print(f"\nblends[]: {len(nz)} non-zero, range {min(nz)}..{max(nz)}")
    print(f"  all < blendsCount ({blends_count})? "
          f"{all(b < blends_count for b in nz)}")
    print(f"  all >= 1 (1-based)? {all(b >= 1 for b in nz)}")

    # For cells with a blend, what is the relation between primary and secondary?
    print("\nsample cells with a blend:")
    shown = 0
    for y in range(0, H):
        for x in range(0, W):
            i = y * W + x
            b = blends[i]
            if b == 0 or shown >= 6:
                continue
            sec = recs[b - 1][0] if b - 1 < len(recs) else -1
            sec0 = recs[b][0] if b < len(recs) else -1
            pt = tiles[i] // 64
            print(f"  ({x:3d},{y:3d}) tile={tiles[i]:5d} tex={pt:2d} "
                  f"blend={b:5d} -> rec[{b-1}].sec={sec:5d} (tex {sec // 64:2d})  "
                  f"rec[{b}].sec={sec0:5d} (tex {sec0 // 64:2d})")
            shown += 1


if __name__ == "__main__":
    main()
