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


# Damage-type ids. The same id space is used by a warhead's `DamageType` and by
# an ArmorTemplate's multiplier rows, so one table serves both. The names are
# read off the weapons that carry each id (V38), which is stronger evidence than
# the armour percentages V36 used - see docs/OBJECT_DEFS.md.
DAMAGE_TYPES = {
    0x01: "crush",
    0x05: "repair",
    0x06: "suicide",
    0x0D: "sonic",
    0x0E: "none",
    0x14: "rocket",
    0x15: "small_arms",
    0x16: "cannon",
    0x17: "detonate",
    0x18: "sniper",
    0x1C: "melee",
    0x1D: "gun",
    0x1E: "0x1e",
    0x1F: "high_explosive",
    0x20: "torpedo",
    0x21: "fragment",
    0x22: "spectrum",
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


def csf_by_prefix(csf_path: str, prefix: str) -> dict:
    """{TYPE_UPPER: text} for every `gamestrings.csf` label under `prefix`.

    The game itself joins object -> display string the same way: the label is
    the type name upper cased, so `AlliedBarracks` is `NAME:ALLIEDBARRACKS`
    (新兵训练营) and `DESC:ALLIEDBARRACKS` is its flavour text. Only 129 of the
    505 objects carry a name, which is not a gap in the parsing - the rest are
    debris, upgrades and scripted props that never show a name on screen.
    See `docs/CSF_STRINGS.md`.
    """
    if not csf_path:
        return {}
    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    import csf

    _version, labels = csf.read(csf_path)
    out = {}
    for name, values in labels:
        if name.startswith(prefix) and values:
            out[name[len(prefix):]] = csf.decode(values[0])
    return out


def display_names(csf_path: str) -> dict:
    return csf_by_prefix(csf_path, "NAME:")


def weapons_for(name: str, weapons) -> list:
    """Weapon templates whose name starts with an object's type name.

    The payload links object -> weapon by a 32-bit hash we cannot compute, but
    every shipped weapon is named `<unit><Role>`, e.g.
    `SovietAntiInfantryInfantryAK47`, so the prefix is a reliable join for
    combat units. Buildings have no weapon of their own and come back empty.
    """
    return sorted(w for w in weapons if w.startswith(name)
                  or ("_" in name and w.startswith(name.split("_")[0])))


# --- WeaponTemplate ---------------------------------------------------------
# A weapon payload has the same three-part shape as a GameObject's, only the
# root table is 105 slots instead of 127:
#
#   0x000 .. 0x4EC  root table, 105 x (key, type, value offset)
#   0x4EC .. pool-4  sub-objects: runs of 12-byte records, each run closed by an
#                    all-zero record, the last one just stops at the pool
#   pool            scalar values, dense, in root order
#
# The pool start is not a header field: root slot 0 always points at it, and
# every sub-object's own records have to land below it, which is what makes the
# split self-consistent on all 334 records.
WEAPON_SLOTS = 105
W_ATTACK_RANGE = 0xA8A3BBFE
W_MIN_RANGE = 0x9797D067
W_SPEED = 0xE16286CB

# The warhead lives in its own sub-object ("nugget" in the SDK docs) - a weapon
# can carry several, e.g. a direct hit plus a splash. `Damage` and `Radius` are
# floats, `Radius` -1 meaning "no splash"; `DamageType` shares the id space of
# the ArmorTemplate multiplier tables, which is how these ids are named below.
NUG_DAMAGE = 0x7C33E4E9
NUG_RADIUS = 0x1182EA06
NUG_DAMAGE_TYPE = 0x46486FF1
NUG_DEATH_TYPE = 0xC608ED36


def load_weapons(manifest: str, binpath: str):
    """{instance name: payload} for every `WeaponTemplate` record."""
    data = open(binpath, "rb").read()
    out = {}
    for _type_hash, name, off, size in read_records(manifest):
        if name.startswith("WeaponTemplate:"):
            out[name[15:]] = data[off:off + size]
    return out


def pool_start(payload: bytes) -> int:
    """Offset where the scalar value heap begins (root slot 0's value)."""
    _k, _t, off = struct.unpack_from("<III", payload, 0)
    if 12 * WEAPON_SLOTS <= off < len(payload):
        return off
    # Fall back to the lowest value offset in the root table.
    offs = [struct.unpack_from("<III", payload, i * 12)[2]
            for i in range(WEAPON_SLOTS)]
    offs = [o for o in offs if o >= 12 * WEAPON_SLOTS]
    return min(offs) if offs else len(payload)


def sub_objects(payload: bytes):
    """Yield each sub-object as a list of (key, type, offset) records."""
    stop = pool_start(payload) - 4
    off = 12 * WEAPON_SLOTS
    while off < stop:
        recs = []
        while off < stop:
            key, typ, val = struct.unpack_from("<III", payload, off)
            if key == 0 and typ == 0 and val == 0:
                off += 12
                break
            recs.append((key, typ, val))
            off += 12
        if recs:
            yield recs


def _as_float(payload: bytes, off: int):
    if off <= 0 or off + 4 > len(payload):
        return None
    return round(struct.unpack_from("<f", payload, off)[0], 4)


def _as_uint(payload: bytes, off: int):
    if off <= 0 or off + 4 > len(payload):
        return None
    return struct.unpack_from("<I", payload, off)[0]


def weapon_nuggets(payload: bytes):
    """[(damage, radius, damage_type, death_type)] in payload order."""
    out = []
    for recs in sub_objects(payload):
        fields = {k: (t, o) for k, t, o in recs}
        if NUG_DAMAGE not in fields:
            continue
        dmg = _as_float(payload, fields[NUG_DAMAGE][1])
        rad = _as_float(payload, fields[NUG_RADIUS][1]) if NUG_RADIUS in fields else None
        dtype = _as_uint(payload, fields[NUG_DAMAGE_TYPE][1]) if NUG_DAMAGE_TYPE in fields else None
        death = _as_uint(payload, fields[NUG_DEATH_TYPE][1]) if NUG_DEATH_TYPE in fields else None
        out.append((dmg, rad, dtype, death))
    return out


def weapon_header(payload: bytes):
    """(attack range, minimum range, projectile speed) from the root table."""
    vals = {}
    for i in range(WEAPON_SLOTS):
        key, _typ, off = struct.unpack_from("<III", payload, i * 12)
        if key in (W_ATTACK_RANGE, W_MIN_RANGE, W_SPEED):
            vals[key] = _as_float(payload, off)
    return (vals.get(W_ATTACK_RANGE), vals.get(W_MIN_RANGE), vals.get(W_SPEED))


# Warheads are separate assets named `<weapon stem>Warhead`; a weapon that fires
# a projectile keeps its damage there instead of inline. The stems differ by a
# word or two (`...MissileGroundLauncher` -> `...MissileLauncherGroundWarhead`),
# so the join takes the longest shared prefix rather than an exact suffix swap.
def warhead_for(name: str, warheads):
    best, best_len = None, 0
    for wh in warheads:
        stem = wh[:-len("Warhead")]
        n = 0
        while n < len(stem) and n < len(name) and stem[n] == name[n]:
            n += 1
        if n > best_len and n >= 12 and n >= len(name) * 3 // 5:
            best, best_len = wh, n
    return best


def weapon_rows(manifest: str, binpath: str):
    """One row per (object type, weapon) with its decoded damage numbers.

    Columns: type, weapon, range, damage, radius, damage type, death type,
    source ("inline" when the warhead sits in the weapon's own payload,
    "warhead" when it is a separate asset, empty when neither exists).
    """
    objects = load(manifest, binpath)
    weapons = load_weapons(manifest, binpath)
    warheads = sorted(n for n in weapons if n.endswith("Warhead"))
    names = sorted(weapons)
    rows = []
    for type_name in objects:
        for wname in weapons_for(type_name, names):
            if wname.endswith("Warhead"):
                continue        # a warhead asset, not something a unit fires
            payload = weapons[wname]
            rng, _min_rng, _speed = weapon_header(payload)
            nuggets = weapon_nuggets(payload)
            source = "inline"
            if not nuggets:
                wh = warhead_for(wname, warheads)
                if wh is None:
                    continue
                nuggets = weapon_nuggets(weapons[wh])
                source = "warhead"
            if not nuggets:
                continue
            # A warhead can list several nuggets (direct hit plus splash); the
            # biggest one is the weapon's headline damage.
            dmg, rad, dtype, death = max(nuggets, key=lambda n: n[0] or 0)
            rows.append((type_name, wname, rng or 0, dmg or 0, rad if rad is not None else -1,
                         dtype or 0, death or 0, source))
    return rows


def armor_by_type(manifest: str, binpath: str):
    """{object type: [(damage type id, multiplier)]} via the `<type>Armor` asset.

    Units do not name their armour anywhere readable - the link is a hash - but
    every armoured object ships an ArmorTemplate called `<type>Armor`, and that
    name is the join. 452 of the 505 objects match.
    """
    armors = armor_templates(manifest, binpath)
    objects = load(manifest, binpath)
    out = {}
    for type_name in objects:
        table = armors.get(type_name + "Armor")
        if table is None:
            continue
        out[type_name] = armor_table(table)
    return out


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
    ap.add_argument("--csf", help="gamestrings.csf to take display names from "
                                  "(adds the zh column to --stats)")
    ap.add_argument("--armor", metavar="NAME",
                    help="dump ArmorTemplate damage multipliers ('*' for all)")
    ap.add_argument("--builds", action="store_true",
                    help="list every object a Command_Construct can produce")
    ap.add_argument("--weapondata", metavar="PATH",
                    help="write type weapon range damage radius dtype death source")
    ap.add_argument("--armordata", metavar="PATH",
                    help="write per-type damage multipliers the app applies")
    args = ap.parse_args()

    objs = load(args.manifest, args.bin)
    print("loaded %d GameObject definitions" % len(objs), file=sys.stderr)

    if args.weapondata:
        rows = weapon_rows(args.manifest, args.bin)
        with open(args.weapondata, "w", encoding="utf-8") as fh:
            fh.write("# type\tweapon\trange\tdamage\tradius\tdtype\tdeath\tsource\n")
            for r in rows:
                fh.write("%s\t%s\t%g\t%g\t%g\t%d\t%d\t%s\n"
                         % (r[0].lower(), r[1], r[2], r[3], r[4], r[5], r[6], r[7]))
        sources = {}
        for r in rows:
            sources[r[7]] = sources.get(r[7], 0) + 1
        print("wrote %s (%d rows, %s)" % (args.weapondata, len(rows), sources),
              file=sys.stderr)

    if args.armordata:
        tables = armor_by_type(args.manifest, args.bin)
        with open(args.armordata, "w", encoding="utf-8") as fh:
            fh.write("# type\tdtype:mult,...\n")
            for name in sorted(tables):
                cells = ",".join("%d:%g" % (tid, mul) for tid, mul in tables[name])
                fh.write("%s\t%s\n" % (name.lower(), cells))
        print("wrote %s (%d types)" % (args.armordata, len(tables)), file=sys.stderr)

    if (args.weapondata or args.armordata) and not (args.csv or args.stats):
        return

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
        zh = display_names(args.csf) if args.csf else {}
        desc = csf_by_prefix(args.csf, "DESC:") if args.csf else {}
        with open(args.stats, "w", encoding="utf-8") as fh:
            fh.write("# type\thp\tcost\ttime\tconstructible\tside\tkind\ttech"
                     "\tweapons\tlabel\tzh\tdesc\n")
            for name, hp, cost, time in rows:
                side, kind, tech = classify(name)
                wl = ",".join(weapons_for(name, weapons))
                fh.write("%s\t%g\t%g\t%g\t%d\t%s\t%s\t%d\t%s\t%s\t%s\t%s\n"
                         % (name.lower(), hp or 0, cost or 0, time or 0,
                            1 if name in can_build else 0, side, kind, tech, wl,
                            label(name), zh.get(name.upper(), ""),
                            desc.get(name.upper(), "")))
        matched = sum(1 for name, _hp, _cost, _time in rows
                      if name.upper() in zh)
        print("wrote %s%s" % (args.stats,
                              " (%d of %d objects translated)" % (matched, len(rows))
                              if zh else ""),
              file=sys.stderr)


if __name__ == "__main__":
    main()
