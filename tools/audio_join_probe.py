#!/usr/bin/env python3
"""Try to join `AudioEvent` records to the actual `.cdata` blobs.

`EnglishAudio.big` names every entry `aaaa.bbbb.cccc.dddd.cdata` with four
32-bit hashes. If an `AudioEvent` payload carries one of the last two words, the
join is trivial: read the four u32 at the right offset and look it up.

Prints, for each of the four name segments, how many AudioEvent records
contain that exact word anywhere in their payload.
"""
import collections
import os
import struct
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from big_tool import BigArchive  # noqa: E402
from build_decor_pack import read_records  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MANIFEST = os.path.join(ROOT, "build", "global_manifest.raw")
GBIN = os.path.join(ROOT, "v67_tmp", "global.bin.raw")
AUDIO = r"D:/Command and Conquer Red Alert 3/Data/EnglishAudio.big"


def audio_name_words():
    a = BigArchive(AUDIO)
    seg = [collections.Counter() for _ in range(4)]
    table = {}
    for e in a.entries:
        base = e["name"].rsplit("\\", 1)[-1]
        parts = base.split(".")
        if len(parts) != 5:
            continue
        words = [int(p, 16) for p in parts[:4]]
        for i, w in enumerate(words):
            seg[i][w] += 1
        table[words[2]] = e["name"]
        table[words[3]] = e["name"]
    a.close()
    return seg, table


def main():
    seg, table = audio_name_words()
    print("distinct words per name segment:")
    for i, c in enumerate(seg):
        print("  seg%d  distinct %6d   top %s" % (i, len(c), c.most_common(2)))

    data = open(GBIN, "rb").read()
    recs = [(n, o, s) for h, n, o, s in read_records(MANIFEST)
            if n.startswith("AudioEvent:")]
    print("AudioEvent records:", len(recs))

    hit = collections.Counter()
    found = []
    for n, o, s in recs:
        blob = data[o:o + s]
        words = [struct.unpack_from("<I", blob, i)[0]
                 for i in range(0, s - 3, 4)]
        for w in words:
            if w in table:
                hit[w] += 1
                if len(found) < 8:
                    found.append((n, hex(w), table[w].rsplit("\\", 1)[-1]))
    print("records with at least one matching word: %d"
          % len({1 for _ in range(len(found))}) if found else
          "records with at least one matching word: 0")
    print("distinct matched words:", len(hit))
    for f in found:
        print("  %-44s %s -> %s" % f)


if __name__ == "__main__":
    main()
