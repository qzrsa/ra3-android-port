#!/usr/bin/env python3
"""Batch-dump the payload head of every unexplored static.bin type.

For each type (skipping the already-documented ones) print up to 3 samples:
name, size, first 48 bytes hex. Output goes to a file for offline reading.

usage: python tools/probe_all_types.py [--out file.txt]
"""

from __future__ import annotations

import argparse
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from build_decor_pack import read_records

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DONE = {"GameObject", "WeaponTemplate", "ArmorTemplate", "W3DMesh", "W3DHierarchy",
        "W3DAnimation", "W3DContainer", "W3DCollisionBox", "ExperienceLevelTemplate",
        "SpecialPowerTemplate", "LogicCommand", "ButtonSingleStateData",
        "JoypadCommandBarTemplate", "LogicCommandSet", "PlayerPowerButtonTemplate"}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default="probe_all.txt")
    args = ap.parse_args()
    recs = read_records(os.path.join(ROOT, "static_manifest.raw"))
    data = open(os.path.join(ROOT, "static.bin.raw"), "rb").read()
    by_type = {}
    for _th, name, off, size in recs:
        by_type.setdefault(name.split(":")[0], []).append((name, off, size))
    lines = []
    for t in sorted(by_type):
        if t in DONE:
            continue
        entries = by_type[t]
        lines.append("=== %s: %d records ===" % (t, len(entries)))
        for name, off, size in entries[:3]:
            d = data[off:off + size]
            lines.append("--- %s (size %d) ---" % (name, size))
            for i in range(0, min(len(d), 48), 16):
                chunk = d[i:i + 16]
                lines.append("%08x  %s" % (i, " ".join("%02x" % b for b in chunk)))
    out = os.path.join(ROOT, args.out)
    open(out, "w", encoding="utf-8").write("\n".join(lines))
    print("wrote %s (%d lines)" % (out, len(lines)))


if __name__ == "__main__":
    main()
