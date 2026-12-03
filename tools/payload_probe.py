#!/usr/bin/env python3
"""Probe the payload layout of any asset type in the static stream.

The static manifest maps every `Type:Name` record to a byte range in
static.bin. Most payloads are compiled SAGE objects: a fixed-size slot
table (12-byte records: u32 key_hash, u32 type_hash, u32 value_offset)
followed by a value heap. This tool dumps the first few slots and the
heap head of a few samples per type so the layout can be read off the
hex, and reports which slots are shared across all samples of a type
(the fixed-slot signature that identifies a schema).

usage:
  python tools/payload_probe.py ExperienceLevelTemplate
  python tools/payload_probe.py W3DCollisionBox --samples 8
  python tools/payload_probe.py --list-types
"""

from __future__ import annotations

import argparse
import os
import struct
import sys
from collections import Counter, defaultdict

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from build_decor_pack import read_records

MANIFEST = "../static_manifest.raw"
BIN = "../static.bin.raw"


def load_index():
    recs = read_records(MANIFEST)
    idx = defaultdict(list)
    for _th, name, off, size in recs:
        t = name.split(":")[0]
        idx[t].append((name, off, size))
    return idx


def hexrow(d, base, width=16):
    rows = []
    for i in range(0, min(len(d), width), 16):
        chunk = d[i:i + 16]
        hexs = " ".join("%02x" % b for b in chunk)
        asc = "".join(chr(b) if 32 <= b < 127 else "." for b in chunk)
        rows.append("%08x  %-47s  |%s|" % (base + i, hexs, asc))
    return rows


def probe_type(idx, type_name, samples=4, heap=96):
    entries = idx.get(type_name, [])
    if not entries:
        print("no records of type %s" % type_name)
        return
    print("=== %s: %d records ===" % (type_name, len(entries)))
    shared = Counter()
    for name, off, size in entries[:samples]:
        d = open(BIN, "rb").read()[off:off + size]
        print("\n--- %s  (size %d) ---" % (name, size))
        for line in hexrow(d, 0, heap):
            print(line)
        # slot table hypothesis: 12-byte records
        n12 = min(len(d) // 12, 24)
        for i in range(n12):
            k, t, v = struct.unpack_from("<III", d, i * 12)
            if t in (0x763177A4, 0x645864F3, 0x6E6F6974, 0) and v < len(d):
                shared[(i, k, t)] += 1
    if shared:
        print("\nshared 12-byte slots (slot, key, type) across samples:")
        for (slot, k, t), n in shared.most_common(16):
            print("  slot %3d  key=%08x type=%08x  x%d/%d" % (slot, k, t, n, samples))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("type", nargs="?", help="asset type name to probe")
    ap.add_argument("--samples", type=int, default=4)
    ap.add_argument("--heap", type=int, default=96)
    ap.add_argument("--list-types", action="store_true")
    args = ap.parse_args()
    idx = load_index()
    if args.list_types or not args.type:
        for t, v in sorted(idx.items(), key=lambda kv: -len(kv[1])):
            print("%6d  %s" % (len(v), t))
        return
    probe_type(idx, args.type, args.samples, args.heap)


if __name__ == "__main__":
    main()
