#!/usr/bin/env python3
"""Decode EA XAS ADPCM (codec 4) audio out of a RA3 `.cdata` / `.mus` entry.

Layout, per channel block (ffmpeg `adpcm_ea_xas`):

    16-byte header   4 groups x (LE16 a, LE16 b)
                     a: sample0 in bits 15..4, coefficient index in bits 3..0
                     b: sample1 in bits 15..4, shift index in bits 3..0
                     shift = 20 - index
    60-byte body     15 rounds x 4 groups x 1 byte
                     high nibble -> sample m, low nibble -> sample m+1
                     m runs 2,4,...,30
    => 76 bytes / 128 samples / 4 interleaved groups of 32

Prediction is second order: `pred = s[-1]*c0 + s[-2]*c1`, output
`clip16((level + pred + 0x80) >> 8)`.

Usage:
    python tools/xas_decode.py <archive.big> <entry-name> --wav out.wav
    python tools/xas_decode.py <archive.big> <entry-name> --envelope env.png
"""
import argparse
import math
import os
import struct
import sys
import wave

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from big_tool import BigArchive  # noqa: E402
from blend_probe import is_refpack, refpack_decompress  # noqa: E402

# ffmpeg libavcodec/adpcm.c :: ea_adpcm_table (20 entries; coeffs are
# table[k] and table[k+4] for k = a & 0x0F).
EA_ADPCM_TABLE = [
    0, 240, 460, 392,
    0, 0, -208, -220,
    0, 1, 3, 4,
    7, 8, 10, 11,
    0, -1, -3, -4,
]

BLOCK_SAMPLES = 128
BLOCK_BYTES = 76


def _sext(v, bits):
    """ffmpeg sign_extend(): truncate to `bits` first, then sign-extend.

    The mask matters: the low nibble arrives as a whole byte (0xF1 -> 1), so
    without it every second sample gets multiplied by 241 instead of 1 and the
    predictor rails to full scale."""
    v &= (1 << bits) - 1
    m = 1 << (bits - 1)
    return (v ^ m) - m


def _clip16(v):
    return -32768 if v < -32768 else (32767 if v > 32767 else v)


def read_entry(path, name):
    """Return (header_fields, payload_bytes) for one archive entry, unwrapping
    a RefPack layer when present."""
    a = BigArchive(path)
    e = a.get(name)
    if e is None:
        raise KeyError("no such entry: %s" % name)
    with open(path, "rb") as f:
        f.seek(e["offset"])
        raw = f.read(e["size"])
    if is_refpack(raw):
        raw = refpack_decompress(raw)
    if len(raw) < 16:
        raise ValueError("too short for a .mus header")
    codec = raw[0]
    ch = raw[1] // 4 + 1
    rate = struct.unpack_from(">H", raw, 2)[0]
    samples = struct.unpack_from(">I", raw, 4)[0]
    dsize = struct.unpack_from(">I", raw, 8)[0]
    return (codec, ch, rate, samples, dsize), raw[16:]


def decode_block(buf, off, channels):
    """Decode one 76*ch byte interleaved block. Returns list of channel lists."""
    out = [[0] * BLOCK_SAMPLES for _ in range(channels)]
    pos = off
    for c in range(channels):
        s = out[c]
        coeff0 = [0] * 4
        coeff1 = [0] * 4
        shift = [0] * 4
        for n in range(4):
            a = struct.unpack_from("<H", buf, pos)[0]
            pos += 2
            k = a & 0x0F
            coeff0[n] = EA_ADPCM_TABLE[k]
            coeff1[n] = EA_ADPCM_TABLE[k + 4]
            s[n * 32 + 0] = _sext(a & 0xFFF0, 16)

            b = struct.unpack_from("<H", buf, pos)[0]
            pos += 2
            shift[n] = 20 - (b & 0x0F)
            s[n * 32 + 1] = _sext(b & 0xFFF0, 16)

        for m in range(2, 32, 2):
            for n in range(4):
                base = n * 32
                byte = buf[pos]
                pos += 1

                level = _sext(byte >> 4, 4) * (1 << shift[n])
                pred = s[base + m - 1] * coeff0[n] + s[base + m - 2] * coeff1[n]
                s[base + m] = _clip16((level + pred + 0x80) >> 8)

                level = _sext(byte, 4) * (1 << shift[n])
                pred = s[base + m] * coeff0[n] + s[base + m - 1] * coeff1[n]
                s[base + m + 1] = _clip16((level + pred + 0x80) >> 8)
    return out


def decode(payload, channels, samples):
    """Decode the whole payload; trims to the declared sample count."""
    per_ch = []
    blocks = len(payload) // (BLOCK_BYTES * channels)
    need = (samples + BLOCK_SAMPLES - 1) // BLOCK_SAMPLES
    for b in range(blocks):
        chans = decode_block(payload, b * BLOCK_BYTES * channels, channels)
        for c in range(channels):
            if len(per_ch) <= c:
                per_ch.append([])
            per_ch[c].extend(chans[c])
        if len(per_ch[0]) >= samples and b + 1 >= need:
            break
    return [ch[:samples] for ch in per_ch]


def stats(ch):
    n = len(ch)
    if not n:
        return {}
    peak = max(abs(v) for v in ch)
    rms = math.sqrt(sum(v * v for v in ch) / n)
    zc = sum(1 for i in range(1, n) if (ch[i - 1] < 0) != (ch[i] < 0))
    e0 = sum(v * v for v in ch[1:])
    e1 = sum((ch[i] - ch[i - 1]) ** 2 for i in range(1, n))
    return {"n": n, "peak": peak, "rms": rms,
            "zcr": zc / max(n - 1, 1),
            "smooth": e1 / max(e0, 1)}


def write_wav(path, chans, rate):
    with wave.open(path, "wb") as w:
        w.setnchannels(len(chans))
        w.setsampwidth(2)
        w.setframerate(rate)
        frames = bytearray()
        for i in range(len(chans[0])):
            for c in chans:
                frames += struct.pack("<h", max(-32768, min(32767, c[i])))
        w.writeframes(bytes(frames))


def write_envelope(path, ch, rate, width=900, height=240):
    """Draw the amplitude envelope so a wrong decode is obvious at a glance."""
    import zlib

    cols = []
    win = max(1, len(ch) // width)
    for x in range(width):
        seg = ch[x * win:(x + 1) * win]
        if not seg:
            cols.append(0)
            continue
        cols.append(max(abs(v) for v in seg))
    top = max(cols) or 1

    rows = []
    for y in range(height):
        row = bytearray()
        for x in range(width):
            v = cols[x] / top
            h = int(v * (height - 1))
            yy = height - 1 - h
            if abs(y - yy) <= 1 or (y > yy and y % 24 == 0):
                row += b"\x2a\x5c\x8a"
            else:
                row += b"\xf4\xf1\xea" if y % 24 == 0 else b"\xff\xff\xff"
        rows.append(bytes(row))

    raw = b"".join(b"\x00" + r for r in rows)

    def chunk(tag, data):
        c = struct.pack(">I", len(data)) + tag + data
        return c + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)

    png = (b"\x89PNG\r\n\x1a\n"
           + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0))
           + chunk(b"IDAT", zlib.compress(raw, 9))
           + chunk(b"IEND", b""))
    with open(path, "wb") as f:
        f.write(png)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("archive")
    ap.add_argument("name")
    ap.add_argument("--wav")
    ap.add_argument("--envelope")
    args = ap.parse_args()

    (codec, ch, rate, samples, dsize), payload = read_entry(args.archive, args.name)
    print("entry   %s" % args.name)
    print("codec   %d  channels %d  rate %d  samples %d  data %d"
          % (codec, ch, rate, samples, dsize))
    print("payload %d bytes -> %d blocks of %d*%d"
          % (len(payload), len(payload) // (BLOCK_BYTES * ch), BLOCK_BYTES, ch))
    if codec != 4:
        print("not XAS ADPCM, aborting")
        return 1

    chans = decode(payload, ch, samples)
    for i, c in enumerate(chans):
        st = stats(c)
        print("ch%d     peak %5d  rms %8.1f  zcr %.4f  smooth %.4f"
              % (i, st["peak"], st["rms"], st["zcr"], st["smooth"]))
    dur = len(chans[0]) / float(rate)
    print("duration %.3f s" % dur)

    if args.wav:
        write_wav(args.wav, chans, rate)
        print("wrote %s" % args.wav)
    if args.envelope:
        write_envelope(args.envelope, chans[0], rate)
        print("wrote %s" % args.envelope)
    return 0


if __name__ == "__main__":
    sys.exit(main())
