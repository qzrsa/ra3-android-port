#!/usr/bin/env python3
"""Look up FXParticleSystemTemplate module-header hashes in stringhashes.xml.

Module records are pointed at by the slot array (+0x80..+0xBF); each module
starts with a u32 that we hope is a name hash.
"""
import re, struct, sys, os
from collections import Counter
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from build_decor_pack import read_records

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
XML = os.path.join(ROOT, "v33_tmp", "stringhashes.xml")

pairs = {}
for m in re.finditer(r'<StringHashTable [^>]*id="(\w+)"[^>]*>(.*?)</StringHashTable>',
                     open(XML, encoding="utf-8-sig").read(), re.S):
    tid, body = m.group(1), m.group(2)
    for h, t in re.findall(r'<StringAndHash Hash="(\d+)" Text="([^"]*)"', body):
        pairs.setdefault(int(h), set()).add((tid, t))
print("loaded %d distinct hashes" % len(pairs))

recs = [(h, n, o, s) for h, n, o, s in read_records(os.path.join(ROOT, "static_manifest.raw"))
        if n.split(":")[0] == "FXParticleSystemTemplate"]
data = open(os.path.join(ROOT, "static.bin.raw"), "rb").read()

headers = Counter()          # module first-u32 -> count
labeled = {}
unlabeled = Counter()
for h, n, o, s in recs:
    blob = data[o:o+s]
    for i in range(0x80, min(0xC0, s-4), 4):
        off = struct.unpack_from("<I", blob, i)[0]
        if off == 0 or off + 4 > s:
            continue
        hdr = struct.unpack_from("<I", blob, off)[0]
        headers[hdr] += 1
        if hdr in pairs:
            labeled.setdefault(hdr, (off, pairs[hdr]))
        else:
            unlabeled[hdr] += 1

print("\n== module headers that ARE known string hashes ==")
for hdr, c in headers.most_common():
    if hdr in pairs:
        off, pl = labeled[hdr]
        names = "; ".join("%s:%s" % (t, s) for t, s in sorted(pl))
        print("  %08x x%-4d (slot->%#x)  %s" % (hdr, c, off, names[:100]))

print("\n== module headers NOT in table (top 20) ==")
for hdr, c in unlabeled.most_common(20):
    print("  %08x x%d" % (hdr, c))

print("\nlabeled: %d distinct, unlabeled: %d distinct" %
      (len(labeled), len(unlabeled)))
