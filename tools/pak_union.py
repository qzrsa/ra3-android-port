#!/usr/bin/env python3
"""Union several model packs into one, later entries winning on a type clash.

A pack is built per map, but the game loads one pack per map *family* (the six
tutorial maps share `tutorial.pak`). This merges the per-map builds so every
type any of them places is present exactly once.

usage: python tools/pak_union.py <out.pak> <in1.pak> [in2.pak ...]
"""

from __future__ import annotations

import sys

from anim_pack import read_pack, write_pack


def main() -> int:
    if len(sys.argv) < 3:
        print(__doc__.strip().splitlines()[-1])
        return 2
    out_path, *inputs = sys.argv[1:]
    order = []
    by_kind = {}
    for path in inputs:
        for entry in read_pack(path)[1]:
            key = entry.kind.lower()
            if key not in by_kind:
                order.append(key)
            by_kind[key] = entry
    merged = [by_kind[k] for k in order]
    write_pack(out_path, merged)
    print("%s: %d types from %d packs" % (out_path, len(merged), len(inputs)))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
