#!/usr/bin/env python3
"""Deep-probe FXParticleSystemTemplate payloads (1,370 records).

Variable-size records (observed 532-668B). Goal: find the container layout,
emitter count, and per-emitter record shape so other models can decode
particle effects without re-deriving it.
"""
import struct, sys, os
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from build_decor_pack import read_records

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MANIFEST = os.path.join(ROOT, "static_manifest.raw")
BIN = os.path.join(ROOT, "static.bin.raw")

recs = [(h, n, o, s) for h, n, o, s in read_records(MANIFEST)
        if n.split(":")[0] == "FXParticleSystemTemplate"]

sizes = [s for _, _, _, s in recs]
print("records:", len(recs))
print("size min/med/max:", min(sizes), sorted(sizes)[len(sizes)//2], max(sizes))

data = open(BIN, "rb").read()
by_size = {}
for h, n, o, s in recs:
    by_size.setdefault(s, []).append((n, o))

# dump two extremes + one mid
for target in [min(sizes), max(sizes), sorted(sizes)[len(sizes)//2]]:
    n, o = by_size[target][0]
    blob = data[o:o+target]
    print("\n=== %s  size=%d ===" % (n, target))
    for i in range(0, min(target, 0x140), 16):
        chunk = blob[i:i+16]
        hexs = " ".join("%02x" % b for b in chunk)
        asc = "".join(chr(b) if 32 <= b < 127 else "." for b in chunk)
        print("%08x  %-47s  |%s|" % (i, hexs, asc))
    if target > 0x140:
        print("... (%d more bytes)" % (target - 0x140))

# look for repeated sub-record markers: scan first 64 bytes of every record
# for a plausible "emitter count" at +4 and per-emitter stride
from collections import Counter
c4 = Counter(struct.unpack_from("<I", data[o:o+4])[0] for _, n, o, s in recs)
print("\n+u32 values at +0 (first 8):", c4.most_common(8))
c44 = Counter(struct.unpack_from("<I", data[o+4:o+8])[0] for _, n, o, s in recs)
print("+u32 values at +4 (first 8):", c44.most_common(8))

# hypothesis: record = header + N * fixed-size emitter entries.
# test: does size - header divide evenly for a fixed header?
# collect (size, +4count) pairs
pairs = Counter((s, struct.unpack_from("<I", data[o+4:o+8])[0]) for _, n, o, s in recs)
print("\n(size, count@+4) top 12:")
for (s, c), k in pairs.most_common(12):
    print("  size=%d count=%d -> %d records" % (s, c, k))
