"""Minimal SAGE CSF reader.

Layout (little endian):

    " FSC" u32 version u32 labels u32 strings   u32 u32
    per label:  " LBL" u32 stringCount u32 nameLen char[nameLen]
                per string: " RTS" u32 byteLen <byteLen bytes> (u32 extra if
                the top bit of stringCount says "has extra")

`byteLen` counts **16-bit units**, not bytes. Every unit is stored bitwise
complemented, so `[` becomes `0xFFA4` and `请` becomes `0x7408`; complementing
the stream gives back plain UTF-16LE. That is the only reading that produces
text - the `0xFF` high byte you see on ASCII runs is just `0x00XX ^ 0xFFFF`.
"""
import struct
import sys


def read(path):
    data = open(path, "rb").read()
    if data[:4] != b" FSC":
        raise SystemExit("not a CSF: %r" % data[:4])
    version, nlabels, nstrings = struct.unpack_from("<III", data, 4)
    off = 16
    # Two reserved dwords before the first label in every build seen so far.
    off += 8
    out = []
    for _ in range(nlabels):
        if data[off:off + 4] != b" LBL":
            raise SystemExit("bad label magic at %d: %r" % (off, data[off:off + 4]))
        count = struct.unpack_from("<I", data, off + 4)[0]
        name_len = struct.unpack_from("<I", data, off + 8)[0]
        off += 12
        name = data[off:off + name_len].decode("latin-1")
        off += name_len
        values = []
        for _ in range(count & 0x7FFFFFFF):
            if data[off:off + 4] != b" RTS":
                raise SystemExit("bad value magic at %d: %r" % (off, data[off:off + 4]))
            units = struct.unpack_from("<I", data, off + 4)[0]
            off += 8
            values.append(data[off:off + units * 2])
            off += units * 2
            if count & 0x80000000:
                off += 4          # extra "audio file" dword
        out.append((name, values))
    return version, out


def decode(raw):
    """Complement every 16-bit unit and read the result as UTF-16LE."""
    if len(raw) % 2:
        raw += b"\x00"
    units = struct.unpack("<%dH" % (len(raw) // 2), raw)
    return "".join(chr(u ^ 0xFFFF) for u in units).rstrip("\x00")


def main():
    path = sys.argv[1] if len(sys.argv) > 1 else "csf_tmp/data/gamestrings.csf"
    version, labels = read(path)
    print("version %d, %d labels" % (version, len(labels)), file=sys.stderr)
    want = sys.argv[2:]
    for name, values in labels:
        if want and not any(w.lower() in name.lower() for w in want):
            continue
        for raw in values:
            print("%-46s %s" % (name, decode(raw)))


if __name__ == "__main__":
    main()
