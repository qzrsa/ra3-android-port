#!/usr/bin/env python3
"""Reads compiled `GameObject` definitions out of the static asset stream.

`static.manifest` is a catalog of `Type:Instance` assets, and 505 of its
records are `GameObject:*` - the per-unit definition that carries health, cost,
armor, weapons and the module list. The payload is not XML: RA3 ships the
compiled form, which is a flat table of 12-byte property records followed by a
value heap:

    u32 key_hash      hash of the property name
    u32 type_hash     0x763177A4 int32, 0x645864F3 float32, ... (type tag)
    u32 value_offset  byte offset into the payload

The value heap mixes numeric slots with tagged strings ("Name:...",
"Type:...", "Desc:...") and nested tables, so a property is read by seeking to
its offset and decoding according to `type_hash`.

Three keys are pinned down by cross-checking known objects against the
published skirmish stats (see `docs/OBJECT_DEFS.md`):

    0x39BC62CF  MaxHealth   float. Conscript 100, Peacekeeper 150, War Bear 150,
                            attack dog 30, Guardian tank 480, destroyer 1200,
                            construction yard 4000, airfield 2000
    0x5011B1A4  BuildCost   int. Conscript 100, Peacekeeper 200, barracks 500,
                            power plant 800, airfield 1000, war factory 2000,
                            refinery 2000, construction yard 5000
    0xCA4CE4C8  BuildTime   float, seconds. Conscript 4, Peacekeeper 5,
                            power plant 10, airfield 15, construction yard 25
                            (0 for the Soviet yard, which is deployed from the
                            MCV rather than built)

The root table has a fixed layout, so a field always sits at the same slot
(0xFC for BuildTime, 0x63C for BuildCost) and appears exactly once per object.

usage:
  python tools/object_defs.py                            # HP / cost / time of all 505
  python tools/object_defs.py --prop 0x39bc62cf          # any one property
  python tools/object_defs.py --dump SovietScoutInfantry # explore a payload
  python tools/object_defs.py --csv objects.csv
  python tools/object_defs.py --stats gamedata.txt       # ship to the app
"""

from __future__ import annotations

import argparse
import os
import re
import struct
import sys

from build_decor_pack import read_records

T_INT = 0x763177A4
T_FLOAT = 0x645864F3
PROP = {
    "hp": (0x39BC62CF, T_FLOAT),
    "cost": (0x5011B1A4, T_INT),
    "time": (0xCA4CE4C8, T_FLOAT),
}

# Every GameObject's root property table is 127 slots of 12 bytes, verified on
# all 505 records: slot 1 always points at 0x5F4, the byte just past the table.
TABLE_SLOTS = 127


def load(manifest: str, binpath: str):
    """Return {instance_name: payload bytes} for every GameObject record."""
    data = open(binpath, "rb").read()
    out = {}
    for _type_hash, name, off, size in read_records(manifest):
        if not name.startswith("GameObject:"):
            continue
        out[name[11:]] = data[off:off + size]
    return out


def properties(payload: bytes):
    """Yield (key, type, offset) for the object's own root properties.

    The root table has a fixed capacity of 127 slots - all 505 GameObjects put
    their second record's value exactly at 0x5F4 = 127 * 12, which is why that
    is the end of the table rather than a count field.

    Empty slots (all three fields zero) are hash-table tombstones, and a
    nonzero key with offset 0 is a value the schema declares but the object
    leaves unset, so neither carries anything to read.
    """
    for i in range(TABLE_SLOTS):
        off = i * 12
        if off + 12 > len(payload):
            break
        key, typ, val = struct.unpack_from("<III", payload, off)
        if key == 0 and typ == 0:
            continue
        if val == 0 or val >= len(payload):
            continue
        yield key, typ, val


def scan(payload: bytes):
    """Yield (key, type, offset) over the whole payload, table or not.

    `BuildCost` is not a root property: it sits in a module subtable that starts
    somewhere after 0x5F4. Those subtables are the same 12-byte record shape but
    their capacity is not recorded anywhere yet, so a lookup cannot walk them
    structurally - it sweeps the payload instead and takes the first match.
    Cheap and correct for scalars; it also explains why `--dump` uses
    `properties()` and not this.
    """
    for i in range(0, len(payload) - 11, 12):
        key, typ, off = struct.unpack_from("<III", payload, i)
        if off == 0 or off >= len(payload):
            continue
        if key == 0 and typ == 0:
            continue
        yield key, typ, off


def scalar(payload: bytes, key: int, want: int | None = None):
    """First value stored under `key`, decoded by its type tag.

    `want` restricts the match to one type tag: the same hash can appear with a
    different type in another module, and a property is only meaningful at the
    type the object actually uses.
    """
    for k, typ, off in scan(payload):
        if k != key:
            continue
        if want is not None and typ != want:
            continue
        if typ == T_INT:
            return struct.unpack_from("<i", payload, off)[0]
        if typ == T_FLOAT:
            return round(struct.unpack_from("<f", payload, off)[0], 3)
        return None
    return None


def stats(payload: bytes):
    """(hp, cost, time) for one object, any field left unset comes back None."""
    out = []
    for field in ("hp", "cost", "time"):
        key, typ = PROP[field]
        out.append(scalar(payload, key, typ))
    return tuple(out)


# Damage-type ids as they appear in an ArmorTemplate's multiplier table. Every
# entry is 8 bytes: u32 damage type id, float multiplier. The names come from
# cross-checking the published armour tables for the Peacekeeper (100/150/100/
# 100/20/10/20/100/1000/100 %) and its riot shield (20/20/5/0/5/5/5/5/20/5000 %)
# against the two decoded tables - see docs/OBJECT_DEFS.md. 0x22 and 0x20 are
# still unnamed: nothing in the two reference tables pins them down.
DAMAGE_TYPES = {
    0x0D: "torpedo",
    0x14: "ap",
    0x15: "small_arms",
    0x16: "rocket",
    0x18: "sniper",
    0x1C: "melee",
    0x1D: "cannon",
    0x1E: "spectrum",
    0x1F: "high_explosive",
    0x21: "fragment",
    0x23: "electric",
    0x25: "toxin",
}


def armor_table(payload: bytes):
    """[(damage_type_id, multiplier)] for one ArmorTemplate payload."""
    rows = []
    for off in range(0, len(payload) - 7, 8):
        tid, mul = struct.unpack_from("<If", payload, off)
        if 1 <= tid <= 0x40 and 0.0 <= mul <= 50.0:
            rows.append((tid, round(mul, 3)))
    return rows


def armor_templates(manifest: str, binpath: str):
    """{name: payload} for every ArmorTemplate record."""
    data = open(binpath, "rb").read()
    out = {}
    for _type_hash, name, off, size in read_records(manifest):
        if name.startswith("ArmorTemplate:"):
            out[name[14:]] = data[off:off + size]
    return out


def buildables(manifest: str):
    """Object types that some `LogicCommand:Command_Construct<Type>` can make."""
    out = set()
    for _type_hash, name, _off, _size in read_records(manifest):
        if name.startswith("LogicCommand:Command_Construct"):
            out.add(name[len("LogicCommand:Command_Construct"):])
    return out


def weapon_names(manifest: str):
    """Every `WeaponTemplate` instance name, without the type prefix."""
    return [name[15:] for _t, name, _o, _s in read_records(manifest)
            if name.startswith("WeaponTemplate:")]


# Side prefixes. RA3 names every shipped object after the side that owns it, so
# the first token is enough - there is no side field to read.
SIDES = ("Allied", "Soviet", "Japan")

# A structure is the only kind that cannot move, and the names say so: every
# production/defence building carries one of these words. `shipyard` also
# appears in `NavalYard`, so both spellings are listed.
STRUCTURE_WORDS = (
    "barracks", "powerplant", "refinery", "warfactory", "airfield", "navalyard",
    "constructionyard", "outpost", "bunker", "tower", "wall", "defen",
    "superweapon", "tesla", "turret", "crane", "repairbay", "techstructure",
    "shipyard", "commandcenter",
)


def classify(name: str):
    """(side, kind, tech) guessed from the object's own type name.

    The payload carries no side/kind field we can read, but RA3's naming is
    mechanical: `SovietAntiAirVehicleTech1`, `AlliedBarracks`, `JapanNavalYard`.
    Kind is decided by the *last* of the words infantry/vehicle in the name,
    because `AntiInfantryVehicle` is a vehicle and `AntiVehicleInfantry` is
    infantry.
    """
    low = name.lower()
    side = "neutral"
    for s in SIDES:
        if name.startswith(s):
            side = s.lower()
            break
    kind = "other"
    if any(w in low for w in STRUCTURE_WORDS):
        kind = "structure"
    elif "aircraft" in low:
        kind = "aircraft"
    elif "ship" in low or "submarine" in low or "naval" in low:
        kind = "naval"
    elif "engineer" in low or "commando" in low:
        # Engineers and commandos are named by role, not by class.
        kind = "infantry"
    elif "mcv" in low or "miner" in low or "surveyor" in low or "drone" in low:
        kind = "vehicle"
    else:
        vi = low.rfind("infantry")
        vv = low.rfind("vehicle")
        if vi >= 0 and vi > vv:
            kind = "infantry"
        elif vv >= 0:
            kind = "vehicle"
    tech = 0
    for t in (1, 2, 3):
        if "tech%d" % t in low:
            tech = t
    return side, kind, tech


def label(name: str) -> str:
    """`AlliedPowerPlantTurbine` -> "Power Plant Turbine", for the sidebar.

    The sidebar has no localisation strings yet, so the button text is the type
    name with the side dropped and the camel case opened up. Doing it here keeps
    the original capitalisation: the stats table lower cases its keys.
    """
    tail = name
    for s in SIDES:
        if tail.startswith(s) and len(tail) > len(s):
            tail = tail[len(s):]
            break
    tail = re.sub(r"(?<=[a-z0-9])(?=[A-Z])", " ", tail)
    tail = re.sub(r"(?<=[A-Za-z])(?=\d)", " ", tail)
    return tail


def weapons_for(name: str, weapons) -> list:
    """Weapon templates whose name starts with an object's type name.

    The payload links object -> weapon by a 32-bit hash we cannot compute, but
    every shipped weapon is named `<unit><Role>`, e.g.
    `SovietAntiInfantryInfantryAK47`, so the prefix is a reliable join for
    combat units. Buildings have no weapon of their own and come back empty.
    """
    return sorted(w for w in weapons if w.startswith(name))


def dump(name: str, payload: bytes):
    """Print every property of one object, ordered by value offset.

    Offsets increase in the order the writer emitted the tree, so a gap means
    a new module. Values whose type tag is unknown are printed as raw hex.
    """
    seen = {}
    for k, typ, off in properties(payload):
        seen.setdefault((off, k, typ), None)
    rows = sorted(seen)
    prev = None
    print("%-6s %-10s %-10s %s" % ("off", "key", "type", "value"))
    for off, k, typ in rows:
        if prev is not None and off - prev > 512:
            print("  --")
        prev = off
        raw = payload[off:off + 4]
        if typ == T_INT and len(raw) == 4:
            v = str(struct.unpack("<i", raw)[0])
        elif typ == T_FLOAT and len(raw) == 4:
            v = "%.3f" % struct.unpack("<f", raw)[0]
        elif 32 <= payload[off] < 127:
            end = payload.find(b"\0", off)
            v = repr(payload[off:end][:48].decode("latin1"))
        else:
            v = raw.hex()
        print("%05x  %08x   %08x   %s" % (off, k, typ, v))


def main():
    # The decompressed streams are kept beside the repo, not inside it, so the
    # defaults resolve from the repo root instead of the caller's directory.
    base = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    ap = argparse.ArgumentParser()
    ap.add_argument("--manifest", default=os.path.join(base, "..", "static_manifest.raw"))
    ap.add_argument("--bin", default=os.path.join(base, "..", "static.bin.raw"))
    ap.add_argument("--prop", help="hex key hash to tabulate")
    ap.add_argument("--dump", help="print every property of one GameObject")
    ap.add_argument("--csv", help="write type,hp,cost,time to this file")
    ap.add_argument("--stats", help="write the tab-separated table the app reads")
    ap.add_argument("--armor", metavar="NAME",
                    help="dump ArmorTemplate damage multipliers ('*' for all)")
    ap.add_argument("--builds", action="store_true",
                    help="list every object a Command_Construct can produce")
    args = ap.parse_args()

    objs = load(args.manifest, args.bin)
    print("loaded %d GameObject definitions" % len(objs), file=sys.stderr)

    if args.dump:
        payload = objs.get(args.dump)
        if payload is None:
            raise SystemExit("no such GameObject: %s" % args.dump)
        dump(args.dump, payload)
        return

    if args.prop:
        key = int(args.prop, 16)
        for name in sorted(objs):
            v = scalar(objs[name], key)
            if v is not None:
                print("%-38s %s" % (name, v))
        return

    if args.armor:
        armors = armor_templates(args.manifest, args.bin)
        wanted = [n for n in sorted(armors)
                  if args.armor == "*" or args.armor.lower() in n.lower()]
        for name in wanted:
            print(name)
            print("   " + "  ".join(
                "%s=%.2f" % (DAMAGE_TYPES.get(tid, "0x%02x" % tid), mul)
                for tid, mul in armor_table(armors[name])))
        print("%d of %d tables" % (len(wanted), len(armors)), file=sys.stderr)
        return

    if args.builds:
        names = sorted(buildables(args.manifest))
        print("%-40s %6s %6s %6s" % ("constructible", "hp", "cost", "time"))
        for name in names:
            hp, cost, time = stats(objs[name]) if name in objs else (None, None, None)
            print("%-40s %6s %6s %6s" % (name, *["-" if v is None else v
                                                  for v in (hp, cost, time)]))
        print("%d constructible types" % len(names), file=sys.stderr)
        return

    rows = [(name,) + stats(objs[name]) for name in sorted(objs)]
    print("%-40s %6s %6s %6s" % ("object", "hp", "cost", "time"))
    for name, hp, cost, time in rows:
        print("%-40s %6s %6s %6s" % (name, *["-" if v is None else v
                                              for v in (hp, cost, time)]))
    if args.csv:
        with open(args.csv, "w", encoding="utf-8") as fh:
            fh.write("type,hp,cost,time\n")
            for name, hp, cost, time in rows:
                fh.write("%s,%s,%s,%s\n" % (name, hp or 0, cost or 0, time or 0))
        print("wrote %s" % args.csv, file=sys.stderr)
    if args.stats:
        # The app looks types up by the lowercased name the model pack carries,
        # so lowercasing here keeps that lookup to one hash map probe.
        can_build = buildables(args.manifest)
        weapons = weapon_names(args.manifest)
        with open(args.stats, "w", encoding="utf-8") as fh:
            fh.write("# type\thp\tcost\ttime\tconstructible\tside\tkind\ttech\tweapons\tlabel\n")
            for name, hp, cost, time in rows:
                side, kind, tech = classify(name)
                wl = ",".join(weapons_for(name, weapons))
                fh.write("%s\t%g\t%g\t%g\t%d\t%s\t%s\t%d\t%s\t%s\n"
                         % (name.lower(), hp or 0, cost or 0, time or 0,
                            1 if name in can_build else 0, side, kind, tech, wl,
                            label(name)))
        print("wrote %s" % args.stats, file=sys.stderr)


if __name__ == "__main__":
    main()
