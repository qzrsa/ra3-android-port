#!/usr/bin/env python3
"""Replace a subset of a model pack's entries, keeping everything else.

`build_map_pack.sh` rebuilds a pack from the static stream, but the *scenery*
half of a pack comes from the WorldBuilder store and takes minutes to extract.
When only the unit/building entries changed - a new body-part rule, a repaired
sheet - there is no reason to redo that: take the shipping pack, drop the types
the fresh pack carries, and append the new ones.

usage: python tools/pak_replace.py <shipping.pak> <fresh.pak> <out.pak>
"""

from __future__ import annotations

import sys

from anim_pack import read_pack, write_pack


def main() -> int:
    if len(sys.argv) != 4:
        print(__doc__.strip().splitlines()[-1])
        return 2
    base_path, fresh_path, out_path = sys.argv[1:]
    base = read_pack(base_path)[1]
    fresh = read_pack(fresh_path)[1]
    replaced = {e.kind.lower() for e in fresh}
    kept = [e for e in base if e.kind.lower() not in replaced]
    out = kept + fresh
    write_pack(out_path, out)
    print("%s: %d entries, %d replaced, %d new -> %d total"
          % (out_path, len(base), len(base) - len(kept), len(fresh), len(out)))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
