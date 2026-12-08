#!/usr/bin/env python3
"""List the real names of every sound in EnglishAudio.big.

Segment 2 of the file name is the string-table hash, so all 11,920 blobs can be
named. This dumps them and can grep, which answers "do we even have a cannon
sound?" without guessing.
"""
import argparse
import collections
import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from big_tool import BigArchive  # noqa: E402
from audio_map import load_string_hashes, STRINGHASH_XML, AUDIO_BIG  # noqa: E402

BS = chr(92)


def all_named():
    by_hash, _ = load_string_hashes(STRINGHASH_XML)
    a = BigArchive(AUDIO_BIG)
    out = []
    for e in a.entries:
        p = e["name"].rsplit(BS, 1)[-1].split(".")
        if len(p) != 5:
            continue
        h = int(p[2], 16)
        out.append((by_hash.get(h, "<%08x>" % h), e["name"], e["size"]))
    a.close()
    out.sort()
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--grep", action="append", default=[])
    ap.add_argument("--limit", type=int, default=40)
    args = ap.parse_args()

    rows = all_named()
    print("named sounds: %d" % len(rows))

    groups = collections.Counter()
    for name, _f, _s in rows:
        m = re.match(r"([A-Za-z]{1,4})", name)
        groups[m.group(1) if m else "?"] += 1
    print("prefixes:", groups.most_common(14))

    for pat in args.grep:
        hit = [r for r in rows if pat.lower() in r[0].lower()]
        print("\n-- %s (%d) --" % (pat, len(hit)))
        for name, f, s in hit[:args.limit]:
            print("  %-46s %8d" % (name, s))


if __name__ == "__main__":
    main()
