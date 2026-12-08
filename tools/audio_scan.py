#!/usr/bin/env python3
"""Survey the audio entries of a BIG archive: what codec, what rate, what wrapper.

The 16-byte `.mus` header (big endian) is:

    byte 0    codec   2=PCM(P6B0) 3=XMA 4=XAS ADPCM 5=EL31 6=L32P 7=L32S
    byte 1    (channels-1)*4
    2..3      sample rate
    4..7      sample count
    8..11     data size
    12..15    sample count (repeat)

`docs/AUDIO_FORMAT.md` used to claim every entry in `EnglishAudio.big` needs
`mus.exe` to unpack. This tool is the counter-evidence: the overwhelming
majority of the 11,924 entries carry that header verbatim, and only a minority
are RefPack-wrapped (which our own `refpack_decompress` already handles).

Usage:
    python tools/audio_scan.py "D:/.../EnglishAudio.big"
    python tools/audio_scan.py "D:/.../EnglishAudio.big" --csv audio.csv
    python tools/audio_scan.py "D:/.../StaticStream.big" --limit 500
"""
import argparse
import collections
import csv
import os
import struct
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from blend_probe import is_refpack, refpack_decompress  # noqa: E402
from big_tool import BigArchive  # noqa: E402

CODEC_NAMES = {
    2: "PCM",
    3: "XMA",
    4: "XAS-ADPCM",
    5: "EL31-EALayer3",
    6: "L32P",
    7: "L32S",
}


def read_mus_header(b):
    """Return (codec, channels, rate, samples, data_size) if `b` starts with a
    plausible `.mus` header, else None."""
    if len(b) < 16:
        return None
    codec = b[0]
    if codec not in CODEC_NAMES:
        return None
    ch = b[1] // 4 + 1
    if ch > 8:
        return None
    rate = struct.unpack_from(">H", b, 2)[0]
    if rate < 4000 or rate > 192000:
        return None
    samples = struct.unpack_from(">I", b, 4)[0]
    size = struct.unpack_from(">I", b, 8)[0]
    if samples == 0 or size == 0:
        return None
    return codec, ch, rate, samples, size


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("archive")
    ap.add_argument("--csv", help="write per-entry rows here")
    ap.add_argument("--limit", type=int, default=0,
                    help="only inspect the first N entries")
    args = ap.parse_args()

    archive = BigArchive(args.archive)
    entries = [(e["offset"], e["size"], e["name"]) for e in archive.entries]
    if args.limit:
        entries = entries[: args.limit]

    rows = []
    plain = collections.Counter()      # (codec, rate)
    after_refpack = collections.Counter()
    unknown = []
    total_bytes = 0

    with open(args.archive, "rb") as f:
        for off, size, name in entries:
            f.seek(off)
            raw = f.read(min(size, 64))
            total_bytes += size
            wrapper = "plain"
            hdr = read_mus_header(raw)
            if hdr is None and len(raw) >= 6 and is_refpack(raw):
                wrapper = "refpack"
                f.seek(off)
                full = f.read(size)
                try:
                    dec = refpack_decompress(full)
                    hdr = read_mus_header(dec[:64])
                except Exception:
                    hdr = None
            if hdr is None:
                unknown.append((name, size, raw[:8].hex()))
                rows.append([name, size, "?", "?", "?", "?", "?"])
                continue
            codec, ch, rate, samples, dsize = hdr
            bucket = plain if wrapper == "plain" else after_refpack
            bucket[(codec, rate)] += 1
            rows.append([name, size, wrapper, CODEC_NAMES[codec], ch, rate,
                         samples])
            if len(rows) % 2000 == 0:
                print("  … %d" % len(rows), file=sys.stderr)

    print("%s" % args.archive)
    print("  entries %d, stored %.1f MB" % (len(entries), total_bytes / 1e6))

    def table(title, counter):
        if not counter:
            print("  %s: none" % title)
            return
        print("  %s (%d):" % (title, sum(counter.values())))
        for (codec, rate), n in counter.most_common(8):
            print("    %-14s %6d Hz  %6d" % (CODEC_NAMES[codec], rate, n))

    table("plain .mus header", plain)
    table("RefPack then .mus header", after_refpack)
    print("  unidentified: %d" % len(unknown))
    for name, size, head in unknown[:8]:
        print("    %8d  %s  %s" % (size, head, name))

    if args.csv:
        with open(args.csv, "w", newline="", encoding="utf-8") as fh:
            w = csv.writer(fh)
            w.writerow(["name", "stored_bytes", "wrapper", "codec", "channels",
                        "rate", "samples"])
            w.writerows(rows)
        print("  wrote %s" % args.csv)


if __name__ == "__main__":
    main()
