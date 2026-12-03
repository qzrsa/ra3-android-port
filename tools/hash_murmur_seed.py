#!/usr/bin/env python3
"""MurmurHash3_x86_32 seed sweep (0..1023) over u8/u16 encodings, all tables."""
import re

txt = open("../wbsh/data/stringhashes.xml", encoding="utf-8").read()
tables = {}
for m in re.finditer(r'<StringHashTable [^>]*id="(\w+)"[^>]*>(.*?)(?=<StringHashTable|</StringHashTable>)', txt, re.S):
    tables[m.group(1)] = [(int(h), t) for h, t in re.findall(r'<StringAndHash Hash="(\d+)" Text="([^"]*)"', m.group(2))]
M32 = 0xFFFFFFFF

def murmur3(b, seed):
    def rotl(x, r):
        return ((x << r) | (x >> (32 - r))) & M32
    h = seed
    nblocks = len(b) // 4
    for i in range(nblocks):
        k = int.from_bytes(b[i*4:i*4+4], "little")
        k = (k * 0xcc9e2d51) & M32
        k = (k ^ (k >> 15)) & M32
        k = (k * 0x1b873593) & M32
        h ^= k
        h = (rotl(h, 13) * 5 + 0xe6546b64) & M32
    tail = b[nblocks*4:]
    k = 0
    if len(tail) >= 3:
        k ^= tail[2] << 16
    if len(tail) >= 2:
        k ^= tail[1] << 8
    if len(tail) >= 1:
        k ^= tail[0]
        k = (k * 0xcc9e2d51) & M32
        k = (k ^ (k >> 15)) & M32
        k = (k * 0x1b873593) & M32
        h ^= k
    h ^= len(b)
    h ^= h >> 16
    h = (h * 0x85ebca6b) & M32
    h ^= h >> 13
    h = (h * 0xc2b2ae35) & M32
    h ^= h >> 16
    return h

for tname, pairs in tables.items():
    for mode in ("u8", "u16"):
        for seed in range(0, 1024):
            ok = 0
            for h, t in pairs[:80]:
                b = t.encode("utf-8") if mode == "u8" else t.encode("utf-16-le")
                if murmur3(b, seed) == h:
                    ok += 1
            if ok >= 40:
                okf = sum(1 for h, t in pairs if murmur3(t.encode("utf-8") if mode == "u8" else t.encode("utf-16-le"), seed) == h)
                print(f"HIT table={tname} mode={mode} seed={seed}: {okf}/{len(pairs)}")
print("done")
