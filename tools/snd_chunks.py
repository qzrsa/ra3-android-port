#!/usr/bin/env python3
"""Walk SCHl chunk containers in EnglishMovieAudio .snd files.

Observed: 'SCHl' + u32 then 'GSTR'/'SCCl'/'SCDl' chunks. Determine the
chunk framing (4CC + u32 size?) and dump the vocabulary across all files.
"""
import struct, sys, os, glob

files = sorted(glob.glob("v67_tmp/data/movies/*.snd"))
if not files:
    print("no files; extract first: big_tool.py extract EnglishMovieAudio.big --out v67_tmp/")
    sys.exit(1)

def walk(blob, start, end, depth=0):
    """Try [4CC][u32 size] chunks from start; return list of (4cc, off, size)."""
    chunks = []
    off = start
    while off + 8 <= end:
        cc = blob[off:off+4]
        if not all(32 <= c < 127 for c in cc):
            return None, off
        size = struct.unpack_from(">I", blob, off+4)[0]
        if size == 0 or off + 8 + size > end + 1:
            return None, off
        chunks.append((cc.decode("latin1"), off, size))
        off += 8 + size
    return chunks, off

from collections import Counter
vocab = Counter()
ok, bad = 0, 0
for f in files[:80]:
    blob = open(f, "rb").read()
    if blob[:4] != b"SCHl":
        print("%s: no SCHl magic" % f)
        continue
    n = struct.unpack_from(">I", blob, 4)[0]
    chunks, end = walk(blob, 8, len(blob))
    if chunks is None:
        bad += 1
        if bad <= 3:
            print("%s: walk failed at %#x after %d chunks; head=%s" %
                  (os.path.basename(f), end, len(chunks) if chunks else 0,
                   blob[:0x30].hex()))
        continue
    ok += 1
    for cc, o, s in chunks:
        vocab[(cc, o % 8)] += 1
    if ok <= 2:
        print("%s: %d chunks, sizes=%s" % (os.path.basename(f), len(chunks),
              [(c, s) for c, _, s in chunks][:12]))

print("\nwalked OK: %d, failed: %d" % (ok, bad))
print("\nchunk 4CC vocabulary:")
for (cc, _), c in vocab.most_common(20):
    print("  %-6s x%-5d (align %d)" % (cc, c, _))

# what's inside GSTR / SCCl / SCDl? dump one of each from the first file
if files:
    blob = open(files[0], "rb").read()
    chunks, _ = walk(blob, 8, len(blob))
    if chunks:
        seen = set()
        for cc, o, s in chunks:
            if cc in seen:
                continue
            seen.add(cc)
            print("\n-- first '%s' (off %#x, size %d) --" % (cc, o, s))
            body = blob[o+8:o+8+min(s, 64)]
            print("   " + body.hex())
            f32s = [struct.unpack_from(">f", body, i)[0] for i in range(0, min(s, 32), 4)]
            print("   f32BE:", ["%.4g" % v for v in f32s])
