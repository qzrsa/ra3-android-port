#!/usr/bin/env python3
"""Does an AudioEvent name's string-table hash land on the audio file name?
Check both variable segments of `aaaa.bbbb.cccc.dddd.cdata`."""
import collections
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from big_tool import BigArchive  # noqa: E402
from audio_map import load_string_hashes, STRINGHASH_XML, AUDIO_BIG  # noqa: E402

BS = chr(92)


def main():
    by_hash, by_text = load_string_hashes(STRINGHASH_XML)
    a = BigArchive(AUDIO_BIG)
    seg2 = collections.defaultdict(list)
    seg3 = collections.defaultdict(list)
    for e in a.entries:
        p = e["name"].rsplit(BS, 1)[-1].split(".")
        if len(p) != 5:
            continue
        seg2[int(p[2], 16)].append(e["name"])
        seg3[int(p[3], 16)].append(e["name"])
    a.close()

    h = by_text.get("A01_CoastalGun_Fire")
    print("A01_CoastalGun_Fire hash %s (0x%x)  seg2:%s seg3:%s"
          % (h, h, h in seg2, h in seg3))

    in2 = sum(1 for k in seg2 if k in by_hash)
    in3 = sum(1 for k in seg3 if k in by_hash)
    print("seg2 hashes named by stringhashes: %d / %d (%.0f%%)"
          % (in2, len(seg2), 100.0 * in2 / len(seg2)))
    print("seg3 hashes named by stringhashes: %d / %d (%.0f%%)"
          % (in3, len(seg3), 100.0 * in3 / len(seg3)))

    print("\nseg2 samples:")
    for k in list(seg2)[:4]:
        print("  %10d  %-44s %s" % (k, by_hash.get(k), seg2[k][0].rsplit(BS, 1)[-1]))
    print("seg3 samples:")
    for k in list(seg3)[:4]:
        print("  %10d  %-44s %s" % (k, by_hash.get(k), seg3[k][0].rsplit(BS, 1)[-1]))

    unnamed2 = [k for k in seg2 if k not in by_hash][:6]
    print("\nunnamed seg2 (first 6):", [hex(k) for k in unnamed2])


if __name__ == "__main__":
    main()
