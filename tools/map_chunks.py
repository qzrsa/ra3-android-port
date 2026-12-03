#!/usr/bin/env python3
"""Dump every CkMp chunk of a RA3 map file (framing per docs/MAP_FORMAT.md).

Layout: "CkMp" magic, u32 numAssetStrings, then numAssetStrings name entries
(N..1: u8 len + ASCII name + u32 assetIndex == i), then chunks until EOF:
[u32 assetIndex][u16 version][u32 dataSize][payload[dataSize]].

usage: python tools/map_chunks.py <map.map>
"""

from __future__ import annotations

import argparse
import os
import struct
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from scan_textures import refpack_expand


def load_inner(path: str) -> bytes:
    raw = open(path, "rb").read()
    outer = refpack_expand(raw)
    if outer[:4] == b"EAR\x00":
        n, = struct.unpack_from("<I", outer, 4)
        inner = refpack_expand(outer[8:8 + n])
    else:
        inner = outer
    assert inner[:4] == b"CkMp", "not CkMp"
    return inner[4:]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("map")
    args = ap.parse_args()
    d = load_inner(args.map)
    nnames, = struct.unpack_from("<I", d, 0)
    names = {}
    pos = 4
    for i in range(nnames, 0, -1):
        nlen = d[pos]
        nm = d[pos + 1:pos + 1 + nlen].decode("ascii", "replace")
        idx, = struct.unpack_from("<I", d, pos + 1 + nlen)
        assert idx == i, (idx, i)
        names[i] = nm
        pos = pos + 1 + nlen + 4
    print("name table: %d entries, chunks start at %d" % (nnames, pos))
    count = 0
    while pos + 10 <= len(d):
        idx, ver, size = struct.unpack_from("<IHI", d, pos)
        if idx not in names or size > len(d) - pos - 10:
            print("stopping at %d: idx=%d ver=%d size=%d" % (pos, idx, ver, size))
            break
        payload = d[pos + 10:pos + 10 + size]
        print("--- [%d] %-28s v=%d %7d bytes ---" % (idx, names[idx], ver, size))
        count += 1
        pos = pos + 10 + size
    print("chunks:", count, "/ stream %d bytes" % len(d))


if __name__ == "__main__":
    main()
