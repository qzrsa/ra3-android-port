#!/usr/bin/env python3
"""Decode every DDS inside a RA3MPK0x model pack into a labelled contact sheet.

Usage:
    python tools/inspect_pak_tex.py <pack.pak> <out.png> [type substring]

The decoder is deliberately independent of the C++ one: it is meant to be a
second opinion when a texture looks wrong on the device.
"""
import struct
import sys
from PIL import Image, ImageDraw


def expand565(c):
    r = (c >> 11) & 0x1f
    g = (c >> 5) & 0x3f
    b = c & 0x1f
    return ((r << 3) | (r >> 2), (g << 2) | (g >> 4), (b << 3) | (b >> 2))


def color_block(block):
    c0, c1 = struct.unpack_from('<HH', block, 0)
    c = [expand565(c0), expand565(c1)]
    if c0 > c1:
        c.append(tuple((2 * c[0][k] + c[1][k]) // 3 for k in range(3)))
        c.append(tuple((c[0][k] + 2 * c[1][k]) // 3 for k in range(3)))
    else:
        c.append(tuple((c[0][k] + c[1][k]) // 2 for k in range(3)))
        c.append((0, 0, 0))
    return c


def dxt1(blob, w, h):
    out = bytearray(w * h * 4)
    bw = (w + 3) // 4
    for by in range((h + 3) // 4):
        for bx in range(bw):
            off = (by * bw + bx) * 8
            if off + 8 > len(blob):
                return bytes(out)
            c = color_block(blob[off:off + 4])
            for py in range(4):
                y = by * 4 + py
                if y >= h:
                    break
                for px in range(4):
                    x = bx * 4 + px
                    if x >= w:
                        continue
                    sel = (blob[off + 4 + (py * 4 + px) // 4] >> (2 * ((py * 4 + px) % 4))) & 3
                    o = (y * w + x) * 4
                    out[o:o + 3] = bytes(c[sel])
                    out[o + 3] = 0 if (sel == 3 and blob[off + 2] <= blob[off + 3]) else 255
    return bytes(out)


def dxt3(blob, w, h, premultiplied):
    out = bytearray(w * h * 4)
    bw = (w + 3) // 4
    for by in range((h + 3) // 4):
        for bx in range(bw):
            off = (by * bw + bx) * 16
            if off + 16 > len(blob):
                return bytes(out)
            c = color_block(blob[off + 8:off + 12])
            for py in range(4):
                y = by * 4 + py
                if y >= h:
                    break
                for px in range(4):
                    x = bx * 4 + px
                    if x >= w:
                        continue
                    i = py * 4 + px
                    a = ((blob[off + i // 2] >> (4 * (i % 2))) & 0xf) * 17
                    sel = (blob[off + 12 + i // 4] >> (2 * (i % 4))) & 3
                    rgb = list(c[sel])
                    if premultiplied and a:
                        rgb = [min(255, v * 255 // a) for v in rgb]
                    o = (y * w + x) * 4
                    out[o:o + 3] = bytes(rgb)
                    out[o + 3] = a
    return bytes(out)


def dxt5(blob, w, h, premultiplied):
    out = bytearray(w * h * 4)
    bw = (w + 3) // 4
    for by in range((h + 3) // 4):
        for bx in range(bw):
            off = (by * bw + bx) * 16
            if off + 16 > len(blob):
                return bytes(out)
            a0, a1 = blob[off], blob[off + 1]
            if a0 > a1:
                a = [a0, a1] + [((6 - i) * a0 + (1 + i) * a1) // 7 for i in range(6)]
            else:
                a = [a0, a1] + [((4 - i) * a0 + (1 + i) * a1) // 5 for i in range(4)] + [0, 255]
            bits = int.from_bytes(blob[off + 2:off + 8], 'little')
            c = color_block(blob[off + 8:off + 12])
            for py in range(4):
                y = by * 4 + py
                if y >= h:
                    break
                for px in range(4):
                    x = bx * 4 + px
                    if x >= w:
                        continue
                    i = py * 4 + px
                    av = a[(bits >> (3 * i)) & 7]
                    sel = (blob[off + 12 + i // 4] >> (2 * (i % 4))) & 3
                    rgb = list(c[sel])
                    if premultiplied and av:
                        rgb = [min(255, v * 255 // av) for v in rgb]
                    o = (y * w + x) * 4
                    out[o:o + 3] = bytes(rgb)
                    out[o + 3] = av
    return bytes(out)


def decode_dds(blob):
    i = blob.find(b'DDS ')
    if i < 0:
        return None
    h = blob[i:]
    if len(h) < 128:
        return None
    hgt, w = struct.unpack_from('<II', h, 12)
    fourcc = h[84:88]
    px = h[128:]
    if fourcc == b'DXT1':
        rgba = dxt1(px, w, hgt)
    elif fourcc == b'DXT3':
        rgba = dxt3(px, w, hgt, False)
    elif fourcc == b'DXT2':
        rgba = dxt3(px, w, hgt, True)
    elif fourcc == b'DXT5':
        rgba = dxt5(px, w, hgt, False)
    elif fourcc == b'DXT4':
        rgba = dxt5(px, w, hgt, True)
    else:
        return None
    return Image.frombytes('RGBA', (w, hgt), rgba), fourcc.decode()


def entries(path):
    d = open(path, 'rb').read()
    assert d[:8] in (b'RA3MPK05', b'RA3MPK02', b'RA3MPK01'), d[:8]
    n = struct.unpack_from('<I', d, 8)[0]
    p = 12
    out = []
    for _ in range(n):
        ln = struct.unpack_from('<H', d, p)[0]
        p += 2
        name = d[p:p + ln].decode(errors='replace')
        p += ln
        ms, ts, hs = struct.unpack_from('<III', d, p)
        p += 12
        cc = struct.unpack_from('<H', d, p)[0]
        p += 2
        clips = 0
        for _ in range(cc):
            sz, ln2 = struct.unpack_from('<IH', d, p)
            p += 6 + ln2
            clips += sz
        out.append((name, ms, ts, hs, clips))
    return d, p, out


def main():
    pack, outpath = sys.argv[1], sys.argv[2]
    want = sys.argv[3] if len(sys.argv) > 3 else ''
    d, body, ents = entries(pack)
    off = body
    tiles = []
    for name, ms, ts, hs, cs in ents:
        if ts and want.lower() in name.lower():
            decoded = decode_dds(d[off + ms:off + ms + ts])
            if decoded:
                im, fmt = decoded
                tiles.append((name, im, fmt))
        off += ms + ts + hs + cs
    cols = 4
    cell = 200
    rows = max(1, (len(tiles) + cols - 1) // cols)
    sheet = Image.new('RGB', (cols * cell, rows * (cell + 24)), (28, 28, 32))
    draw = ImageDraw.Draw(sheet)
    bg = Image.new('RGBA', (128, 128), (70, 70, 78, 255))
    for i, (name, im, fmt) in enumerate(tiles):
        x = (i % cols) * cell
        y = (i // cols) * (cell + 24)
        thumb = im.convert('RGBA').resize((128, 128), Image.Resampling.NEAREST)
        bg.alpha_composite(thumb, (0, 0))
        sheet.paste(bg.convert('RGB'), (x + 36, y + 4))
        draw.text((x + 4, y + 134), f'{name[:27]}', fill=(235, 235, 235))
        draw.text((x + 4, y + 148), f'{im.width}x{im.height} {fmt}', fill=(150, 220, 180))
        # Separate full-size PNG for close inspection.
        im.save(outpath.replace('.png', '_' + name + '.png'))
    sheet.save(outpath)
    print(f'{len(tiles)} textures -> {outpath}')


if __name__ == '__main__':
    main()
