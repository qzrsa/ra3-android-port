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

Two keys are pinned down by cross-checking known objects (see
`docs/OBJECT_DEFS.md`):

    0xB520DA85  MaxHealth   2000 for every barracks/refinery/airfield,
                            5000 for a construction yard, 0 for `_Collapse`
                            and `_Debris` husks
    0x5011B1A4  BuildCost   500 barracks, 2000 war factory, 5000 construction
                            yard, 800 power plant, 1000 airfield, 3000 super
                            weapon

usage:
  python tools/object_defs.py                            # HP / cost of all 505
  python tools/object_defs.py --prop 0xb520da85          # any one property
  python tools/object_defs.py --dump SovietScoutInfantry # explore a payload
  python tools/object_defs.py --csv objects.csv
"""

from __future__ import annotations

import argparse
import os
import struct
import sys

from build_decor_pack import read_records

T_INT = 0x763177A4
T_FLOAT = 0x645864F3
PROP = {"hp": 0xB520DA85, "cost": 0x5011B1A4}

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


def scalar(payload: bytes, key: int):
    """First value stored under `key`, decoded by its type tag."""
    for k, typ, off in scan(payload):
        if k != key:
            continue
        if typ == T_INT:
            return struct.unpack_from("<i", payload, off)[0]
        if typ == T_FLOAT:
            return round(struct.unpack_from("<f", payload, off)[0], 3)
        return None
    return None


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
    ap.add_argument("--csv", help="write type,hp,cost to this file")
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

    rows = []
    for name in sorted(objs):
        hp = scalar(objs[name], PROP["hp"])
        cost = scalar(objs[name], PROP["cost"])
        rows.append((name, hp, cost))
    print("%-40s %6s %6s" % ("object", "hp", "cost"))
    for name, hp, cost in rows:
        print("%-40s %6s %6s" % (name, "-" if hp is None else hp,
                                 "-" if cost is None else cost))
    if args.csv:
        with open(args.csv, "w", encoding="utf-8") as fh:
            fh.write("type,hp,cost\n")
            for name, hp, cost in rows:
                fh.write("%s,%s,%s\n" % (name, hp or 0, cost or 0))
        print("wrote %s" % args.csv, file=sys.stderr)


if __name__ == "__main__":
    main()
