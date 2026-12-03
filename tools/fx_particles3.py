#!/usr/bin/env python3
"""Full annotated dump of a few FXParticleSystemTemplate records."""
import struct, sys, os
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from build_decor_pack import read_records

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MANIFEST = os.path.join(ROOT, "static_manifest.raw")
BIN = os.path.join(ROOT, "static.bin.raw")

recs = [(h, n, o, s) for h, n, o, s in read_records(MANIFEST)
        if n.split(":")[0] == "FXParticleSystemTemplate"]
data = open(BIN, "rb").read()

WANT = ["FXParticleSystemTemplate:FXDebrisWaterWave",
        "FXParticleSystemTemplate:CritHit"]
for h, n, o, s in recs:
    if n not in WANT:
        continue
    blob = data[o:o+s]
    print("=== %s  size=%d ===" % (n, s))
    for i in range(0, s, 4):
        v = struct.unpack_from("<I", blob, i)[0]
        tag = ""
        if i % 4 == 0:
            f = struct.unpack_from("<f", blob, i)[0]
            if 0.001 < abs(f) < 100000 and f == f:
                tag = "f32=%.4g" % f
        print("  +%03x  %08x  %s" % (i, v, tag))
    print()
