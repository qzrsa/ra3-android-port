#!/usr/bin/env python3
"""Write a BIG4 archive holding one or more entries.

The port loads a map through a `.big`, so testing a skirmish map means wrapping
that single `.map` entry in an archive first. The format is small enough that a
writer is fifteen lines of struct packing: "BIG4", u32 LE total size, u32 BE
entry count, u32 BE index size, then per entry u32 BE offset, u32 BE size and a
NUL-terminated name, then the payloads.

usage: python tools/bigpack.py out.big [name=path ...]

Example - wrap one skirmish map the way the game's own archives name it:
  python tools/bigpack.py v95_mp.big \\
      "data\\maps\\official\\map_mp_2_black1b\\map_mp_2_black1b.map=v95_mp.map"
"""

from __future__ import annotations

import struct
import sys


def write_big(out_path: str, entries) -> int:
    names = [name for name, _ in entries]
    payloads = [open(path, "rb").read() for _, path in entries]
    header_size = 16
    index_size = sum(8 + len(name.encode("ascii")) + 1 for name in names)
    offset = header_size + index_size
    index = bytearray()
    body = bytearray()
    for name, payload in zip(names, payloads):
        index += struct.pack(">II", offset, len(payload))
        index += name.encode("ascii") + b"\0"
        body += payload
        offset += len(payload)
    total = header_size + len(index) + len(body)
    with open(out_path, "wb") as out:
        out.write(b"BIG4")
        out.write(struct.pack("<I", total))
        out.write(struct.pack(">II", len(names), len(index)))
        out.write(index)
        out.write(body)
    return total


def main() -> int:
    if len(sys.argv) < 3:
        print(__doc__)
        return 2
    entries = []
    for spec in sys.argv[2:]:
        if "=" not in spec:
            print("expected name=path, got " + spec)
            return 2
        name, path = spec.split("=", 1)
        entries.append((name, path))
    total = write_big(sys.argv[1], entries)
    print("%s: %d entries, %d bytes" % (sys.argv[1], len(entries), total))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
