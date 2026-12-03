#!/usr/bin/env python3
"""Summarize every Data/*.big archive: entry count, name patterns, magic types.

usage: python tools/scan_archives.py
"""

from __future__ import annotations

import os
import sys
from collections import Counter

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from big_tool import BigArchive

DATA = "D:/Command and Conquer Red Alert 3/Data"


def main():
    for fn in sorted(os.listdir(DATA)):
        if not fn.endswith(".big"):
            continue
        path = os.path.join(DATA, fn)
        try:
            arch = BigArchive(path)
        except Exception as ex:
            print("%-24s ERROR %s" % (fn, ex))
            continue
        exts = Counter()
        dirs = Counter()
        for e in arch.entries:
            n = e["name"]
            exts[n.rsplit(".", 1)[-1] if "." in n else "(none)"] += 1
            dirs[n.split("\\")[1] if "\\" in n else n] += 1
        print("=== %s: %d entries ===" % (fn, len(arch.entries)))
        print("  dirs: %s" % dict(dirs.most_common(6)))
        print("  exts: %s" % dict(exts.most_common(8)))


if __name__ == "__main__":
    main()
