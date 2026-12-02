#!/usr/bin/env python3
"""Decodes the real recharge time and effect radius of the commander powers.

`static.manifest` carries 141 `SpecialPowerTemplate:*` records. Unlike the
`GameObject` payloads (a 12-byte property table), these are flat C++ structs,
so the interesting numbers sit at fixed byte offsets:

    0x04  u32   length of the record's display name
    0x08  u32   offset of the string heap ("NAME:SuperweaponTimer<Power>")
    0x20  f32   ReloadTime, seconds
    0x34  f32   effect radius, metres (0 for toggles, which target nothing)
    0xE4  f32   1e6 sentinel, same in every record

Both fields are pinned by cross-checking against each other and against the
game's own meter scale (10 m per cell, `WORLD_SCALE` in TerrainRenderer):

  * the six powers that carry a `SuperweaponTimer*` name are exactly the six
    structure superweapons, and they all land in the 180-360 s band while
    unit toggles sit at 2-60 s - a reload ladder, not a cost;
  * the radius column grows with the rank tier of the same power
    (Cryo 75/125/200, Balloon 100/150/200, ChronoRift 100/150/250), is 0 for
    every toggle, and its magnitudes (50-300 m) match the cell scale - a
    money cost would be 0 for toggles too, but it would not scale with tier.

The twelve retail powers this port ships are mapped to their templates below;
the L1 tier is used because a fresh skirmish commander starts at rank 1.

usage:
  python tools/power_defs.py                 # table on stdout
  python tools/power_defs.py --json out.json # write the asset the app loads
  python tools/power_defs.py --all           # every template, not just ours
"""

from __future__ import annotations

import argparse
import json
import os
import re
import struct
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from build_decor_pack import read_records  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MANIFEST = os.path.join(ROOT, "static_manifest.raw")
BIN = os.path.join(ROOT, "static.bin.raw")
ASSET = os.path.join(ROOT, "android", "app", "src", "main", "assets",
                     "power_defs.json")

OFF_RELOAD = 0x20
OFF_RADIUS = 0x34

# role key in AbilityBar -> retail SpecialPowerTemplate
ROLES = {
    # Allied protocol tree
    "paradrop": "SpecialPowerAirPower",
    "precision": "SpecialPowerPrecisionStrike",
    "cryo": "SpecialPowerCryoSatelliteLvl1",
    "chronorift": "SpecialPowerChronoRiftSelectLvl1",
    "particle": "SpecialPowerParticleCannon",
    # Soviet protocol tree
    "orbital": "SpecialPowerOrbitalRefuse_Rank1",
    "magnetic": "SpecialPowerMagneticSatelliteLvl1",
    "singularity": "SpecialPowerMagneticSingularity",
    "desolator": "SpecialPower_DesolatorBomb_Level1",
    "ironcurtain": "SpecialPowerIronCurtain",
    "vacuum": "SpecialPowerVacuumBomb",
    # Imperial protocol tree
    "balloon": "SpecialPowerJapanBalloonAttack_L1",
    "final": "SpecialPowerFinalSquadron_L1",
    "emperor": "SpecialPowerJapanEmperorsResolve_L1",
    "psionic": "SpecialPowerTelekineticProjectorDevice",
    "nano": "SpecialPowerNanoSwarmHive",
}

# Template reload of 0 means "no timer" (campaign-granted, or a toggled
# ability). The port still needs a gate, so these keep a hand-set cadence and
# are flagged in the asset as not decoded.
FALLBACK_RELOAD = {"paradrop": 120}


def load_powers():
    data = open(BIN, "rb").read()
    out = {}
    for _th, name, off, size in read_records(MANIFEST):
        if not name.startswith("SpecialPowerTemplate:"):
            continue
        payload = data[off:off + size]
        reload_s = struct.unpack_from("<f", payload, OFF_RELOAD)[0]
        radius = struct.unpack_from("<f", payload, OFF_RADIUS)[0]
        m = re.search(rb"NAME:[ -~]+", payload)
        timer = m.group().decode("latin1")[5:] if m else ""
        out[name[len("SpecialPowerTemplate:"):]] = {
            "reload": reload_s,
            "radius": radius,
            "timer": timer,
        }
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--json", nargs="?", const=ASSET)
    ap.add_argument("--all", action="store_true")
    args = ap.parse_args()

    powers = load_powers()
    print("%-14s %-40s %7s %8s  %s" % ("role", "template", "reload", "radius", "timer"))
    asset = {}
    for role, template in ROLES.items():
        p = powers.get(template)
        if p is None:
            print("%-14s %-40s  MISSING" % (role, template))
            continue
        reload_s = p["reload"]
        decoded = reload_s > 0
        if not decoded:
            reload_s = float(FALLBACK_RELOAD.get(role, 120))
        asset[role] = {
            "template": template,
            "reload": round(reload_s, 3),
            "radius": round(p["radius"], 3),
            "timer": p["timer"],
            "decoded": decoded,
        }
        print("%-14s %-40s %6.0fs %7.0fm  %s%s" % (
            role, template, reload_s, p["radius"], p["timer"] or "-",
            "" if decoded else "  (template has no timer, kept a gate)"))

    if args.all:
        print()
        for name, p in sorted(powers.items(), key=lambda kv: -kv[1]["reload"]):
            print("%-48s %6.0fs %7.0fm %s" % (name, p["reload"], p["radius"],
                                              p["timer"]))

    if args.json:
        with open(args.json, "w", encoding="utf-8") as fh:
            json.dump(asset, fh, ensure_ascii=False, indent=2, sort_keys=True)
            fh.write("\n")
        print("\nwrote", args.json)


if __name__ == "__main__":
    main()
