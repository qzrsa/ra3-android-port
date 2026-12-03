#!/usr/bin/env python3
"""Reverse the SCHl chunk framing by locating all 4CC occurrences.

For each 4CC hit, read the following u32 (LE and BE) and check whether
4CC+8+size lands on another 4CC hit -> consistent framing.
"""
import struct, sys, os, glob, re
from collections import Counter

files = sorted(glob.glob("v67_tmp/data/movies/*.snd"))[:60]
blob = open(files[0], "rb").read()
print("file: %s (%d bytes)" % (os.path.basename(files[0]), len(blob)))

# all plausible 4CC hits: 4 uppercase-ish ASCII
hits = {}
for m in re.finditer(rb"[A-Za-z]{4}", blob[:200000]):
    cc = m.group().decode()
    if cc in ("SCHl", "GSTR", "SCCl", "SCDl") or cc.isupper():
        hits.setdefault(cc, []).append(m.start())

print("\n4CC occurrences in first 200KB:")
for cc, offs in sorted(hits.items(), key=lambda kv: -len(kv[1])):
    print("  %-6s x%-4d first at %#x" % (cc, len(offs), offs[0]))

# framing test: [4CC][u32 size LE], data follows; next chunk at +8+size
def test_framing(cc, off):
    """Return size if framing is consistent (next chunk 4CC follows)."""
    size_le = struct.unpack_from("<I", blob, off+4)[0]
    for label, size in (("LE", size_le), ("BE", struct.unpack_from(">I", blob, off+4)[0])):
        nxt = off + 8 + size
        if 0 < size < len(blob) and nxt < len(blob) - 3:
            nxtcc = blob[nxt:nxt+4]
            if nxtcc in (b"SCHl", b"GSTR", b"SCCl", b"SCDl"):
                return label, size, nxtcc
    return None

print("\nframing test on known chunks (first file):")
for cc in ("SCHl", "GSTR", "SCCl", "SCDl"):
    if cc not in hits:
        continue
    off = hits[cc][0]
    r = test_framing(cc, off)
    print("  %-6s @%#x -> %s" % (cc, off, r))

# dump the region between SCHl and first nested chunk with offsets
print("\nfirst 0x60 bytes annotated:")
for i in range(0, 0x60, 4):
    v = struct.unpack_from("<I", blob, i)[0]
    asc = blob[i:i+4].decode("latin1")
    print("  +%03x  %-4s  %08x  (LE %d / BE %d)" % (i, asc, v, v,
          struct.unpack_from(">I", blob, i)[0]))

# sample second file to confirm framing generalizes
if len(files) > 1:
    b2 = open(files[1], "rb").read()
    print("\nsecond file %s:" % os.path.basename(files[1]))
    for m in re.finditer(rb"[A-Za-z]{4}", b2[:4000]):
        cc = m.group().decode()
        if cc.isupper():
            v = struct.unpack_from("<I", b2, m.start()+4)[0]
            print("  %-6s @%#x sizeLE=%d" % (cc, m.start(), v))
