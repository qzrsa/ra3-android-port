#!/usr/bin/env python3
r"""Build the "gameplay sound event -> .cdata blob" table.

How the join works (found 2026-12-08):

    EnglishAudio.big entry   data\audio\cdata\166b084d.53c81e47.<W>.XXXXXXXX.cdata
    WBStringHashes_12.big    <StringAndHash Hash="<W>" Text="A01_CoastalGun_Fire" />
    global.bin               AudioEvent:A01_CoastalGun_Fire

Three independent files, one shared 32-bit word. `166b084d` and `53c81e47` are
constant across all 11,920 entries (package ids), so segment 3 is the name hash
and segment 4 is the variation hash.

Usage:
    python tools/audio_map.py --out build/audio_map.csv
    python tools/audio_map.py --grep Fire --grep Explosion
"""
import argparse
import collections
import csv
import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from big_tool import BigArchive  # noqa: E402
from build_decor_pack import read_records  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
AUDIO_BIG = r"D:/Command and Conquer Red Alert 3/Data/EnglishAudio.big"
STRINGHASH_XML = r"C:/Users/QZRS/AppData/Local/Temp/sh/data/stringhashes.xml"
GLOBAL_MANIFEST = os.path.join(ROOT, "build", "global_manifest.raw")

HASH_RE = re.compile(rb'<StringAndHash Hash="(\d+)" Text="([^"]*)"')


def load_string_hashes(path):
    raw = open(path, "rb").read()
    by_hash = {}
    by_text = {}
    for h, t in HASH_RE.findall(raw):
        h = int(h)
        txt = t.decode("utf-8", "replace")
        by_hash.setdefault(h, txt)
        by_text.setdefault(txt, h)
    return by_hash, by_text


def load_audio_entries():
    """hash -> (name, stored_bytes) for every XAS entry."""
    a = BigArchive(AUDIO_BIG)
    table = collections.defaultdict(list)
    for e in a.entries:
        base = e["name"].rsplit("\\", 1)[-1]
        parts = base.split(".")
        if len(parts) != 5:
            continue
        h = int(parts[2], 16)
        table[h].append((e["name"], e["size"]))
    a.close()
    return table


def load_audio_events():
    recs = [(n.split(":", 1)[1], o, s) for h, n, o, s in read_records(GLOBAL_MANIFEST)
            if n.startswith("AudioEvent:")]
    return recs


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out")
    ap.add_argument("--grep", action="append", default=[])
    ap.add_argument("--limit", type=int, default=25)
    args = ap.parse_args()

    by_hash, by_text = load_string_hashes(STRINGHASH_XML)
    audio = load_audio_entries()
    events = load_audio_events()
    print("stringhashes %d, audio name hashes %d, AudioEvent %d"
          % (len(by_hash), len(audio), len(events)))

    rows = []
    miss = []
    for ev, _o, _s in events:
        # the AudioEvent name is the string-table key
        h = by_text.get(ev)
        if h is None or h not in audio:
            miss.append(ev)
            continue
        for name, size in audio[h]:
            rows.append([ev, h, name.rsplit("\\", 1)[-1], size])

    print("mapped %d events -> %d files, %d unmatched"
          % (len({r[0] for r in rows}), len(rows), len(miss)))
    if miss:
        print("first unmatched:", miss[:6])

    if args.grep:
        for pat in args.grep:
            hit = [r for r in rows if pat.lower() in r[0].lower()]
            print("\n-- %s (%d) --" % (pat, len(hit)))
            for r in hit[:args.limit]:
                print("  %-46s %8d  %s" % (r[0], r[3], r[2]))

    if args.out:
        with open(args.out, "w", newline="", encoding="utf-8") as fh:
            w = csv.writer(fh)
            w.writerow(["event", "name_hash", "file", "stored_bytes"])
            w.writerows(rows)
        print("\nwrote %s (%d rows)" % (args.out, len(rows)))


if __name__ == "__main__":
    main()
