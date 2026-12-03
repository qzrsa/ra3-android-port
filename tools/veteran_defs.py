#!/usr/bin/env python3
"""Reads the unit veterancy tables out of the static asset stream.

Each combat object in RA3 has four `ExperienceLevelTemplate` records named
`<Type>ExperienceLevel_1..4` - one per veteran rank. The payload is a flat
struct whose first fields land at the same offsets in every record:

    0x00  u32  0                      name offset (unresolved)
    0x04  u32  level                  1..4, the rank this record describes
    0x08  u32  experience             cumulative XP needed to *hold* this rank
    0x0c  u32  value                  XP this unit is worth to whoever kills it
    0x34  f32  x 3                    1.0 at every rank - not the rank bonus
    0x2c  u32  count                  attached-attribute list, 0 for rank 1
    0x30  u32  offset                 ... and where its array sits

The 0x34/0x38/0x3c triple reads 1.0 for every rank of every unit, so the rank
bonus is not in this record: it is carried by the `AttributeModifier` assets
(see `docs/VETERANCY.md`). What is here is the economy of the system, and it
is perfectly regular across all 66 objects:

    value(rank N) = N x value(rank 1)          e.g. 200 / 400 / 600 / 800
    need(rank N)  = 3 x value(rank 1) x (N-1)  e.g. 600 / 1200 / 1800

so a unit is worth `N x V` when it dies and each rank costs `3 x V` to reach -
nine kills of an equal-value unit to take a soldier from green to heroic.

Rank 1 deliberately records `1` in the 0x08 slot rather than 0: it is a floor,
not a threshold. Two families are irregular and are exported as recorded
(transport/miner/engineer, whose 0x08 is hand-tuned rather than formulaic).

usage:
  python tools/veteran_defs.py                  # report + write the app asset
  python tools/veteran_defs.py --out path.json  # write somewhere else
  python tools/veteran_defs.py --report         # report only
"""

from __future__ import annotations

import argparse
import json
import os
import re
import struct
import sys

from build_decor_pack import read_records

MANIFEST = "static_manifest.raw"
BIN = "static.bin.raw"
PREFIX = "ExperienceLevelTemplate:"
SUFFIX = re.compile(r"ExperienceLevel_([1-4])$")

# Where the app reads it from. The build packs src/main/assets verbatim.
APP_ASSET = os.path.join("android", "app", "src", "main", "assets",
                         "veteran.json")


def levels(data: bytes, recs) -> dict[str, dict[int, tuple[int, int]]]:
    """base type -> {rank: (need, value)} for every four-rank family."""
    out: dict[str, dict[int, tuple[int, int]]] = {}
    for _, name, off, size in recs:
        if not name.startswith(PREFIX):
            continue
        m = SUFFIX.search(name)
        if not m or size < 0x10:
            continue
        base = name[len(PREFIX):m.start()]
        rank = int(m.group(1))
        need, value = struct.unpack_from("<II", data, off + 0x08)
        out.setdefault(base, {})[rank] = (need, value)
    return out


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=APP_ASSET)
    ap.add_argument("--report", action="store_true")
    args = ap.parse_args()

    data = open(BIN, "rb").read()
    recs = list(read_records(MANIFEST))
    fam = levels(data, recs)

    table: dict[str, list[int]] = {}
    full = 0
    irregular: list[str] = []
    for base, ranks in sorted(fam.items()):
        if 1 not in ranks:
            continue
        v = ranks[1][1]
        if v <= 0:
            continue
        # Three thresholds: rank 2, 3 and 4. A family that stops at rank 1
        # (the MCV, the support aircraft, most structures) keeps the formula's
        # values so it can still be promoted if the port ever does that.
        need = [3 * v, 6 * v, 9 * v]
        if 2 in ranks and 3 in ranks and 4 in ranks:
            got = [ranks[2][0], ranks[3][0], ranks[4][0]]
            if got == need:
                full += 1
            else:
                irregular.append("%s recorded %s vs 3V/6V/9V %s"
                                 % (base, got, need))
        # Keep the recorded thresholds when they exist and disagree: the port
        # promotes on the game's numbers, not on the formula.
        if 2 in ranks:
            need[0] = ranks[2][0] or need[0]
        if 3 in ranks:
            need[1] = ranks[3][0] or need[1]
        if 4 in ranks:
            need[2] = ranks[4][0] or need[2]
        table[base.lower()] = [v, need[0], need[1], need[2]]

    print("%d families, %d follow 3V/6V/9V exactly" % (len(table), full))
    for line in irregular:
        print("  irregular:", line)
    sample = ["AlliedAntiInfantryInfantry", "SovietAntiInfantryInfantry",
              "JapanAntiInfantryInfantry", "AlliedAntiVehicleVehicleTech1"]
    for s in sample:
        row = table.get(s.lower())
        if row:
            print("  %-32s V=%-5d %s" % (s, row[0], row[1:]))

    if args.report:
        return 0
    os.makedirs(os.path.dirname(args.out) or ".", exist_ok=True)
    with open(args.out, "w", encoding="utf-8") as f:
        json.dump(table, f, separators=(",", ":"), sort_keys=True)
    print("wrote %s (%d bytes)" % (args.out, os.path.getsize(args.out)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
