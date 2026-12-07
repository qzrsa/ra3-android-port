"""Correlate BlendDirection with the compass direction of the secondary texture."""
import struct, sys
from collections import Counter
sys.path.insert(0, 'tools')
from blend_probe import refpack_decompress, split_chunks

ENUM = {0x28: 'BottomRight', 0x2: 'Bottom', 0x24: 'BottomLeft', 0x11: 'Right',
        0x1: 'Left', 0x38: 'TopRight', 0x12: 'Top', 0x34: 'TopLeft',
        0x14: 'ExceptBottomRight', 0x18: 'ExceptBottomLeft',
        0x4: 'ExceptTopRight', 0x8: 'ExceptTopLeft', 0x21: 'Left|BtmRight'}
NBS = [(0, -1), (1, -1), (1, 0), (1, 1), (0, 1), (-1, 1), (-1, 0), (-1, -1)]
COMPASS = ['N', 'NE', 'E', 'SE', 'S', 'SW', 'W', 'NW']


def mask(pat):
    x = 0
    for i, b in enumerate(pat):
        if b == 1:
            x |= 1 << i
    return x


for name in ('cannes', 'third'):
    d = open(f'build/probe/{name}.map', 'rb').read()
    inner = refpack_decompress(refpack_decompress(d)[8:])
    ch = split_chunks(inner)
    bd = ch['BlendTileData'][0]
    hm = ch['HeightMapData'][0]
    W, H = struct.unpack_from('<2I', hm, 0)
    n = W * H
    off = 4
    tiles = struct.unpack_from(f'<{n}H', bd, off); off += n * 2
    blends = struct.unpack_from(f'<{n}H', bd, off); off += n * 2
    off += n * 2 * 2
    rb = (W + 7) // 8
    off += rb * H * 8 + W * H
    cc, b1, cl, tc = struct.unpack_from('<4I', bd, off); off += 16
    for _ in range(tc):
        off += 16
        ln = struct.unpack_from('<H', bd, off)[0]
        off += 2 + ln
    off += 8
    N = b1 - 1
    secs = [struct.unpack_from('<i', bd, off + i * 18)[0] for i in range(N)]
    dirs = [tuple(bd[off + i * 18 + 4:off + i * 18 + 10]) for i in range(N)]

    tally = {}
    for y in range(1, H - 1):
        for x in range(1, W - 1):
            i = y * W + x
            b = blends[i]
            if b == 0 or b > N:
                continue
            m = mask(dirs[b - 1])
            nm = ENUM.get(m, hex(m))
            st = secs[b - 1] // 64
            pt = tiles[i] // 64
            dct = tally.setdefault(nm, Counter())
            dct['cells'] += 1
            if st == pt:
                dct['same'] += 1
            for k, (dx, dy) in enumerate(NBS):
                nt = tiles[(y + dy) * W + (x + dx)] // 64
                if nt == st:
                    dct[f'n{k}'] += 1

    print(f'=== {name} ===')
    for nm, dct in sorted(tally.items(), key=lambda kv: -kv[1]['cells']):
        cells = dct['cells']
        ns = [f'{COMPASS[k]}:{dct[f"n{k}"] * 100 // cells}%'
              for k in range(8) if dct[f'n{k}']]
        print(f'  {nm:20s} n={cells:6d} same={dct["same"] * 100 // cells:2d}%  '
              f'secondary-neighbor {" ".join(ns)}')
