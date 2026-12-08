#!/usr/bin/env python3
"""Look for the link between a gameplay sound event and the `.cdata` blob that
holds it.

`global.bin` carries 5,234 `AudioEvent` records. If a record's payload contains
one of the four 32-bit hashes used in `EnglishAudio.big` entry names, we can map
"tank fires" -> file without any retail tooling.
"""
import collections
import os
import struct
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from build_decor_pack import read_records  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MANIFEST = os.path.join(ROOT, "build", "global_manifest.raw")
BIN = os.path.join(ROOT, "v67_tmp", "global.bin.raw")


def main():
    recs = [(n, o, s) for h, n, o, s in read_records(MANIFEST)]
    print("records", len(recs))
    by_type = collections.Counter(n.split(":")[0] for n, o, s in recs)
    for t, c in by_type.most_common(12):
        print("  %-34s %d" % (t, c))

    samples = [r for r in recs if r[0].startswith("AudioEvent:")][:4]
    data = open(BIN, "rb").read()
    for n, o, s in samples:
        blob = data[o:o + s]
        print("\n=== %s  size=%d ===" % (n, s))
        for i in range(0, min(s, 96), 4):
            v = struct.unpack_from("<I", blob, i)[0]
            f = struct.unpack_from("<f", blob, i)[0]
            txt = ""
            if 32 <= v < 127 or (v >> 8 and all(32 <= ((v >> (8 * k)) & 0xFF) < 127 for k in range(4))):
                txt = repr(struct.pack("<I", v))
            print("  +%3d  %08x  %12d  %10.3f  %s" % (i, v, v, f, txt))


if __name__ == "__main__":
    main()
