"""Dump one texture's 4x4 sub-cell grid from the atlas as a single image.

If the 16 sub-cells are consecutive crops of one 256px sheet, the assembled
image is a normal seamless texture. If they are 16 unrelated crops, or if the
grid is being addressed wrong, the seams show up here and nowhere else.
"""
import struct
import sys
import zlib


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
    rgba_path, out, tex_index = sys.argv[1], sys.argv[2], int(sys.argv[3])
    AW, AH = 1024, 4096
    raw = open(rgba_path, "rb").read()
    assert len(raw) == AW * AH * 4, f"atlas is {len(raw)} bytes"

    col, row = tex_index % 4, tex_index // 4
    ox, oy = col * 256, row * 256
    # Draw the 256x256 texture, then overlay a grid every 64px so the 4x4 cut
    # is visible without obscuring the pixels.
    S = 3
    rows = []
    for y in range(256):
        line = bytearray()
        for x in range(256):
            o = ((oy + y) * AW + (ox + x)) * 4
            r, g, b = raw[o], raw[o + 1], raw[o + 2]
            if x % 64 == 0 or y % 64 == 0:
                r, g, b = min(255, r + 60), g // 3, b // 3
            line += bytes([r, g, b]) * S
        for _ in range(S):
            rows.append(bytes(line))
    write_png(out, 256 * S, 256 * S, rows)
    print(f"wrote {out} texture {tex_index} at ({ox},{oy}), grid = 64px sub-cells")


if __name__ == "__main__":
    main()
