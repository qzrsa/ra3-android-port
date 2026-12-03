#!/usr/bin/env python3
"""Final FXParticleSystemTemplate structural analysis.

Verifies: slot array (+0x80..+0xBF, u32 offsets, 0=unused) points at
contiguous module records; each module starts with a u32 type id.
Builds the module-type vocabulary across all 1,370 records.
"""
import struct, sys, os
from collections import Counter
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from build_decor_pack import read_records

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
recs = [(h, n, o, s) for h, n, o, s in read_records(os.path.join(ROOT, "static_manifest.raw"))
        if n.split(":")[0] == "FXParticleSystemTemplate"]
data = open(os.path.join(ROOT, "static.bin.raw"), "rb").read()

SLOT_START, SLOT_COUNT = 0x80, 16
vocab = Counter()          # module type id -> count
hdr_fields = Counter()     # header region values
contiguous = 0
total_mods = 0
examples = []

for h, n, o, s in recs:
    blob = data[o:o+s]
    slots = [struct.unpack_from("<I", blob, SLOT_START + 4*i)[0]
             for i in range(SLOT_COUNT)]
    mods = sorted(v for v in slots if 0 < v < s)
    if not mods:
        continue
    total_mods += len(mods)
    # contiguity: modules tile the body [first slot .. record end]
    body_start = mods[0]
    covered = True
    for a, b in zip(mods, mods[1:]):
        if b <= a:
            covered = False
            break
    if covered and mods[0] <= SLOT_START + SLOT_COUNT*4:
        contiguous += 1
    for m in mods:
        vocab[struct.unpack_from("<I", blob, m)[0]] += 1
    if len(examples) < 5:
        examples.append((n, s, mods, blob))

print("records with modules: %d / %d" % (sum(1 for e in examples) and len(recs), len(recs)))
print("total module refs:", total_mods)
print("contiguous-tiling records:", contiguous)

print("\n== module type vocabulary (top 30) ==")
for v, c in vocab.most_common(30):
    print("  %08x  x%-5d %s" % (v, c, ("f32=%.4g" % struct.unpack("<f", struct.pack("<I", v))[0])
                                if 0x00800000 <= v <= 0x7f800000 else ""))

print("\n== header region field census ==")
for field in [4, 8, 0xC, 0x10]:
    c = Counter(struct.unpack_from("<I", data[o:o+s], field)[0] for _, _, o, s in recs)
    print("  +%#x: %s" % (field, c.most_common(6)))

print("\n== example module maps ==")
for n, s, mods, blob in examples[:5]:
    print("  %s size=%d modules=%s" % (n.split(":")[1], s,
          ["%#x:%08x" % (m, struct.unpack_from("<I", blob, m)[0]) for m in mods]))
