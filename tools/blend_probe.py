"""Slice RA3 BlendTileData straight out of a .map so the tile encoding can be
checked against what the renderer assumes, instead of guessed at.

The RefPack and CkMp walks below mirror native/src/refpack.cpp and
map_file.cpp: this is a second implementation on purpose, so that if the two
disagree about where BlendTileData starts, the disagreement shows up here
rather than as a silently wrong texture on screen.
"""
import struct
import sys
from collections import Counter


def is_refpack(b):
    return len(b) >= 6 and b[1] == 0xFB and b[0] in (0x10, 0x90)


def refpack_decompress(d):
    """Mirrors native/src/refpack.cpp exactly."""
    if not is_refpack(d):
        raise ValueError("not a RefPack stream")
    wide = d[0] == 0x90
    declared = struct.unpack_from(">I", d, 2)[0] if wide else (
        d[2] << 16 | d[3] << 8 | d[4])
    pos = 6 if wide else 5
    n = len(d)
    out = bytearray()
    while pos < n:
        b0 = d[pos]
        pos += 1
        literals = length = distance = 0
        end = False
        if b0 <= 0x7F:
            literals = b0 & 3
            length = ((b0 >> 2) & 7) + 3
            distance = ((b0 & 0x60) << 3) + d[pos] + 1
            pos += 1
        elif b0 <= 0xBF:
            b1, b2 = d[pos], d[pos + 1]
            pos += 2
            literals = (b1 >> 6) & 3
            length = (b0 & 0x3F) + 4
            distance = ((b1 & 0x3F) << 8) + b2 + 1
        elif b0 <= 0xDF:
            b1, b2, b3 = d[pos], d[pos + 1], d[pos + 2]
            pos += 3
            literals = b0 & 3
            length = ((b0 & 0x0C) << 6) + b3 + 5
            distance = ((b0 & 0x10) << 12) + (b1 << 8) + b2 + 1
        elif b0 <= 0xFB:
            literals = ((b0 & 0x1F) << 2) + 4
        else:
            literals = b0 & 3
            end = True

        out += d[pos:pos + literals]
        pos += literals
        if length:
            if distance == 0 or distance > len(out):
                raise ValueError(f"match distance {distance} out of range")
            for _ in range(length):
                out.append(out[-distance])
        if end:
            break
    if declared and len(out) != declared:
        raise ValueError(f"size mismatch got {len(out)} want {declared}")
    return bytes(out)


def split_chunks(inner):
    pos = 4
    num_names = struct.unpack_from("<I", inner, pos)[0]
    pos += 4
    names = {}
    for i in range(num_names, 0, -1):
        ln = inner[pos]
        pos += 1
        names[i] = inner[pos:pos + ln].decode("latin-1")
        pos += ln
        pos += 4  # index, must equal i
    chunks = {}
    while pos + 10 <= len(inner):
        idx = struct.unpack_from("<I", inner, pos)[0]
        pos += 4
        if idx not in names:
            break
        # Field order is index, version, size - not size then version.
        ver = struct.unpack_from("<H", inner, pos)[0]
        pos += 2
        ln = struct.unpack_from("<I", inner, pos)[0]
        pos += 4
        if ln > len(inner) - pos:
            break
        chunks[names[idx]] = (inner[pos:pos + ln], ver)
        pos += ln
    return chunks


def main():
    d = open(sys.argv[1], "rb").read()
    outer = refpack_decompress(d)
    print(f"packed={len(d)} outer={len(outer)} magic={outer[:4]!r}")
    inner = refpack_decompress(outer[8:])
    print(f"inner={len(inner)} magic={inner[:4]!r}")
    chunks = split_chunks(inner)

    print("\nchunks:")
    for k, (v, ver) in chunks.items():
        print(f"  {k:30s} len={len(v):8d} ver={ver}")

    data, ver = chunks["BlendTileData"]
    print(f"\nBlendTileData len={len(data)} ver={ver}")
    num_tiles = struct.unpack_from("<I", data, 0)[0]
    print(f"numTiles={num_tiles}")
    tiles = struct.unpack_from(f"<{num_tiles}H", data, 4)
    print(f"first 24 tiles: {list(tiles[:24])}")
    print(f"distinct={len(set(tiles))} min={min(tiles)} max={max(tiles)}")

    # Texture table, read from the header after the bit arrays.
    bo = 4 + num_tiles * 2 + num_tiles * 2 * 3
    width = height = None
    for k, (v, _) in chunks.items():
        if k == "HeightMapData":
            width = struct.unpack_from("<I", v, 0)[0]
            height = struct.unpack_from("<I", v, 4)[0]
    print(f"\nwidth={width} height={height} area={width * height if width else 0}")

    def skip_bits():
        nonlocal bo
        bo += ((width + 7) // 8) * height

    if ver > 6:
        skip_bits()
    if ver >= 10:
        skip_bits()
    if ver >= 11:
        skip_bits()
    if ver >= 14 and ver < 25:
        skip_bits()
    if ver >= 15:
        skip_bits()
    if ver >= 16 and ver < 25:
        bo += width * height
    if ver >= 17:
        skip_bits()
    if ver >= 24:
        skip_bits(); skip_bits(); skip_bits()
    if ver >= 25:
        bo += width * height
    print(f"texture header at {bo}, bytes there: {data[bo:bo + 16].hex()}")
    cell_count, blends1, cliffs1, tex_count = struct.unpack_from("<4I", data, bo)
    print(f"TextureCellCount={cell_count} blends+1={blends1} cliff+1={cliffs1}"
          f" textureCount={tex_count}")
    # Tile values are layered: tile = layer * cellCount + tex * perTex + sub,
    # where perTex is cellCount / textureCount. Decoding needs cellCount, so this
    # comes after the header rather than before it.
    per_tex = max(1, cell_count // tex_count) if tex_count else 16
    print(f"per-texture cells={per_tex}, sub range 0..{per_tex - 1}")
    print("\ntop 15 by count:")
    for v, n in Counter(tiles).most_common(15):
        layer, cell = divmod(v, cell_count)
        tex, sub = divmod(cell, per_tex)
        print(f"  tile={v:5d} count={n:7d}   layer={layer} tex={tex:2d} sub={sub:2d}")
    bo += 16
    print(f"\n{'idx':>3} {'cellStart':>9} {'cellCount':>9}  name")
    for i in range(tex_count):
        start, count, size, magic = struct.unpack_from("<4I", data, bo)
        bo += 16
        ln = struct.unpack_from("<H", data, bo)[0]
        bo += 2
        name = data[bo:bo + ln].decode("latin-1")
        bo += ln
        print(f"{i:3d} {start:9d} {count:9d}  {name}")


if __name__ == "__main__":
    main()
