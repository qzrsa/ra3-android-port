"""Crop and upscale a region of a PNG so terrain texture detail can be inspected.

Written as a plain reader/writer pair rather than pulling in a dependency: the
only operations needed are decode, nearest-neighbour scale and re-encode.
"""
import struct
import sys
import zlib


def read_png(path):
    d = open(path, "rb").read()
    assert d[:8] == b"\x89PNG\r\n\x1a\n", "not a png"
    p = 8
    w = h = ct = None
    idat = b""
    while p < len(d):
        ln = struct.unpack(">I", d[p:p + 4])[0]
        typ = d[p + 4:p + 8]
        data = d[p + 8:p + 8 + ln]
        p += 12 + ln
        if typ == b"IHDR":
            w, h, _bit, ct = struct.unpack(">IIBB", data[:10])
        elif typ == b"IDAT":
            idat += data
        elif typ == b"IEND":
            break
    raw = zlib.decompress(idat)
    ch = {0: 1, 2: 3, 4: 2, 6: 4}[ct]
    stride = w * ch
    out = bytearray(h * stride)
    prev = bytearray(stride)
    pos = 0
    for y in range(h):
        f = raw[pos]
        pos += 1
        line = bytearray(raw[pos:pos + stride])
        pos += stride
        if f == 1:
            for i in range(ch, stride):
                line[i] = (line[i] + line[i - ch]) & 255
        elif f == 2:
            for i in range(stride):
                line[i] = (line[i] + prev[i]) & 255
        elif f == 3:
            for i in range(stride):
                a = line[i - ch] if i >= ch else 0
                line[i] = (line[i] + ((a + prev[i]) >> 1)) & 255
        elif f == 4:
            for i in range(stride):
                a = line[i - ch] if i >= ch else 0
                b = prev[i]
                c = prev[i - ch] if i >= ch else 0
                pa, pb, pc = abs(b - c), abs(a - c), abs(a + b - 2 * c)
                pr = a if pa <= pb and pa <= pc else (b if pb <= pc else c)
                line[i] = (line[i] + pr) & 255
        out[y * stride:(y + 1) * stride] = line
        prev = line
    return w, h, ch, bytes(out)


def write_png(path, w, h, rows):
    def chunk(t, d):
        return (struct.pack(">I", len(d)) + t + d +
                struct.pack(">I", zlib.crc32(t + d) & 0xFFFFFFFF))

    ihdr = struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0)
    data = b"".join(b"\x00" + r for r in rows)
    open(path, "wb").write(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) +
                           chunk(b"IDAT", zlib.compress(data, 6)) +
                           chunk(b"IEND", b""))


def main():
    src, dst = sys.argv[1], sys.argv[2]
    fx0, fy0, fx1, fy1 = (float(v) for v in sys.argv[3:7])
    scale = int(sys.argv[7]) if len(sys.argv) > 7 else 2
    w, h, ch, px = read_png(src)
    x0, y0 = int(w * fx0), int(h * fy0)
    x1, y1 = int(w * fx1), int(h * fy1)
    cw, chh = x1 - x0, y1 - y0
    rows = []
    for y in range(chh):
        row = bytearray()
        for x in range(cw):
            o = ((y0 + y) * w + (x0 + x)) * ch
            row += bytes([px[o], px[o + 1], px[o + 2]]) * scale
        for _ in range(scale):
            rows.append(bytes(row))
    write_png(dst, cw * scale, chh * scale, rows)
    print(f"wrote {dst} {cw * scale}x{chh * scale} (crop {cw}x{chh} from {w}x{h})")


if __name__ == "__main__":
    main()
