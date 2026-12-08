#!/usr/bin/env python3
"""Which archive holds which top-level asset folder - a map of the install."""
import collections
import glob
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from big_tool import BigArchive  # noqa: E402

BS = chr(92)
top = collections.Counter()
samples = {}
for p in sorted(glob.glob(r"D:/Command and Conquer Red Alert 3/Data/*.big")):
    try:
        a = BigArchive(p)
    except Exception:
        continue
    for e in a.entries:
        parts = e["name"].replace("/", BS).split(BS)
        if len(parts) >= 2:
            k = parts[0] + BS + parts[1]
            top[k] += 1
            samples.setdefault(k, (os.path.basename(p), e["name"]))
    a.close()

for k, c in top.most_common(30):
    print("%7d  %-38s %-22s %s" % (c, k, samples[k][0], samples[k][1][-52:]))
