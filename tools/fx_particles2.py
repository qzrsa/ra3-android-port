#!/usr/bin/env python3
"""Systematic FXParticleSystemTemplate deconstructor.

Hypotheses tested per record:
  H1: +4 = emitter count N; record = fixed header + N equal sub-records
  H2: an offset table (run of increasing u32s) points at embedded sub-records
  H3: +8 is a secondary count (material/texture list)
"""
import struct, sys, os
from collections import Counter
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from build_decor_pack import read_records

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MANIFEST = os.path.join(ROOT, "static_manifest.raw")
BIN = os.path.join(ROOT, "static.bin.raw")

recs = [(h, n, o, s) for h, n, o, s in read_records(MANIFEST)
        if n.split(":")[0] == "FXParticleSystemTemplate"]
data = open(BIN, "rb").read()

def u32(blob, i):
    return struct.unpack_from("<I", blob, i)[0]

def f32(blob, i):
    return struct.unpack_from("<f", blob, i)[0]

# ---- H1: equal sub-records after fixed header? ----
print("== H1: (size - header) / count@+4 integer for common headers ==")
hdr_hits = Counter()
for h, n, o, s in recs:
    blob = data[o:o+s]
    cnt = u32(blob, 4)
    if cnt == 0:
        continue
    for hdr in range(0x40, 0xC0, 4):
        rest = s - hdr
        if rest > 0 and rest % cnt == 0:
            hdr_hits[hdr] += 1
for hdr, k in hdr_hits.most_common(10):
    print("  header=%#x fits %d/%d records" % (hdr, k, len(recs)))

# ---- H2: offset-table detection ----
print("\n== H2: increasing-u32 runs in +0x80..+0xC0 ==")
table_stats = Counter()
examples = []
for h, n, o, s in recs:
    blob = data[o:o+s]
    cnt = u32(blob, 4)
    # find maximal run of strictly increasing u32s, all < s
    best = []
    run = []
    for i in range(0x80, min(0xC0, s - 4), 4):
        v = u32(blob, i)
        if v < s and (not run or v > run[-1][0]):
            run.append((v, i))
        else:
            if len(run) > len(best):
                best = run
            run = [] if v >= s or (run and v <= run[-1][0]) else [(v, i)]
    if len(run) > len(best):
        best = run
    if len(best) >= 2:
        table_stats[(len(best), best[0][1])] += 1
        if len(examples) < 6:
            examples.append((n, s, cnt, best))
for (ln, start), k in table_stats.most_common(10):
    print("  run_len=%d start=%#x -> %d records" % (ln, start, k))

print("\nexamples (name, size, count@+4, [(offset, idx)]):")
for n, s, cnt, best in examples:
    print("  %s size=%d cnt=%d table=%s" % (n, s, cnt, [(hex(v), hex(i)) for v, i in best]))

# ---- what sits at the first table offset? ----
print("\n== content at first table offset (first 6 records with table) ==")
for n, s, cnt, best in examples[:6]:
    blob = data[o:o+s] if False else None
for h, n, o, s in recs[:0]:
    pass
shown = 0
for h, n, o, s in recs:
    blob = data[o:o+s]
    cnt = u32(blob, 4)
    run = []
    for i in range(0x80, min(0xC0, s - 4), 4):
        v = u32(blob, i)
        if v < s and (not run or v > run[-1][0]):
            run.append((v, i))
        else:
            if len(run) >= 2:
                break
            run = []
    if len(run) >= 2 and shown < 6:
        off = run[0][0]
        print("\n-- %s size=%d cnt=%d first<_start>=%#x" % (n, s, cnt, off))
        sub = blob[off:off+48]
        for i in range(0, 48, 4):
            print("   +%03x  %08x  (%d)  %s" % (off + i, u32(blob, off + i),
                  u32(blob, off + i), ("%.4g" % f32(blob, off + i)) if abs(u32(blob, off+i)) < 0x7fffffff and u32(blob, off+i) & 0xff000000 or u32(blob, off+i) == 0 else ""))
        shown += 1
