#!/usr/bin/env python3
"""Verify SCDl audio-frame tiling + GSTR header semantics across .snd files."""
import struct, sys, os, glob
from collections import Counter

files = sorted(glob.glob("v67_tmp/data/movies/*.snd"))

def parse(blob):
    """Return (schl_size, gstr_off, sccl_off, scdl_frames)."""
    if blob[:4] != b"SCHl":
        return None
    schl = struct.unpack_from("<I", blob, 4)[0]
    frames = []
    off = 0x3C  # first SCDl data (after SCCl entry)
    # walk SCDl frames: [4CC][u32LE size]
    while off + 8 <= len(blob):
        if blob[off:off+4] != b"SCDl":
            return ("bad frame at %#x" % off, None, None, None)
        size = struct.unpack_from("<I", blob, off+4)[0]
        if size == 0 or off + 8 + size > len(blob):
            return ("bad size %d at %#x" % (size, off), None, None, None)
        frames.append((off, size))
        off += 8 + size
    return (schl, 0x8, 0x28, frames)

ok, bad = 0, 0
tot_frames = 0
sizes = Counter()
for f in files:
    blob = open(f, "rb").read()
    r = parse(blob)
    if not r or isinstance(r[0], str):
        bad += 1
        if bad <= 3:
            print("%s: %s" % (os.path.basename(f), r[0]))
        continue
    ok += 1
    tot_frames += len(r[3])
    sizes.update(s for _, s in r[3])

print("files parsed OK: %d / %d, total SCDl frames: %d" % (ok, len(files), tot_frames))
print("frame size stats: min=%d max=%d, distinct=%d" %
      (min(sizes), max(sizes), len(sizes)))
print("most common sizes:", sizes.most_common(5))

# GSTR content: first 24 bytes after GSTR header, compare mm (music) vs th (talkie)
print("\nGSTR payload comparison (first 24 bytes):")
seen = {}
for f in files[:200]:
    blob = open(f, "rb").read()
    kind = os.path.basename(f)[4:6]  # mm / th
    g = blob[0x10:0x28]
    seen.setdefault(kind, Counter())[g.hex()] += 1
for kind, c in seen.items():
    print("  %s: %d distinct GSTR payloads, top:" % (kind, len(c)))
    for h, n in c.most_common(2):
        print("    x%-3d %s" % (n, h))

# GSTR as f32 BE?
blob = open(files[0], "rb").read()
g = blob[0x10:0x28]
print("\nGSTR first 24B as BE f32:", ["%.4g" % struct.unpack_from(">f", g, i)[0] for i in range(0, 24, 4)])
print("GSTR first 24B as LE f32:", ["%.4g" % struct.unpack_from("<f", g, i)[0] for i in range(0, 24, 4)])
# SCDl frame header: what's in the first 16 bytes of frame data?
off, size = parse(open(files[0], "rb").read())[3][0]
print("\nfirst SCDl frame @%#x size=%d, data head:" % (off, size))
d = open(files[0], "rb").read()[off+8:off+8+16]
print("  " + d.hex())
print("  BE f32:", ["%.4g" % struct.unpack_from(">f", d, i)[0] for i in range(0, 16, 4)])
