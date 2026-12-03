#!/usr/bin/env python3
"""Test non-polynomial hashes: MurmurHash3_x86_32, xxHash32, CityHash-ish,
over u8/u16 encodings, seed sweep. These don't cancel algebraically so we
must test directly."""
import re

txt = open("../wbsh/data/stringhashes.xml", encoding="utf-8").read()
tables = {}
for m in re.finditer(r'<StringHashTable [^>]*id="(\w+)"[^>]*>(.*?)(?=<StringHashTable|</StringHashTable>)', txt, re.S):
    tables[m.group(1)] = [(int(h), t) for h, t in re.findall(r'<StringAndHash Hash="(\d+)" Text="([^"]*)"', m.group(2))]
M32 = 0xFFFFFFFF

def murmur3_x86_32(data, seed=0):
    def rotl(x, r):
        return ((x << r) | (x >> (32 - r))) & M32
    h = seed
    nblocks = len(data) // 4
    for i in range(nblocks):
        k = int.from_bytes(data[i*4:i*4+4], "little")
        k = (k * 0xcc9e2d51) & M32
        k = (k ^ (k >> 15)) & M32
        k = (k * 0x1b873593) & M32
        h ^= k
        h = (rotl(h, 13) * 5 + 0xe6546b64) & M32
    tail = data[nblocks*4:]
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
    h ^= len(data)
    h ^= h >> 16
    h = (h * 0x85ebca6b) & M32
    h ^= h >> 13
    h = (h * 0xc2b2ae35) & M32
    h ^= h >> 16
    return h

def xxhash32(data, seed=0):
    P1, P2, P3, P4, P5 = 2654435761, 2246822519, 3266489917, 668265263, 374761393
    def rotl(x, r):
        return ((x << r) | (x >> (32 - r))) & M32
    n = len(data)
    i = 0
    h = (seed + P5 + n) & M32 if n >= 16 else (seed + P5 + n) & M32
    if n >= 16:
        v1 = (seed + P1 + P2) & M32
        v2 = (seed + P2) & M32
        v3 = seed
        v4 = (seed - P1) & M32
        while i + 16 <= n:
            for vi, v in enumerate((v1, v2, v3, v4)):
                k = int.from_bytes(data[i+vi*4:i+vi*4+4], "little")
                v = (v + k * P2) & M32
                v = rotl(v, 17) * P1 & M32
                if vi == 0: v1 = v
                elif vi == 1: v2 = v
                elif vi == 2: v3 = v
                else: v4 = v
            i += 16
        h = (rotl(v1, 1) + rotl(v2, 7) + rotl(v3, 12) + rotl(v4, 18)) & M32
    else:
        h = (seed + P5) & M32 if False else h
    h = (h + n) & M32
    while i + 4 <= n:
        k = int.from_bytes(data[i:i+4], "little")
        h = (h + k * P3) & M32
        h = (rotl(h, 17) * P4) & M32
        i += 4
    while i < n:
        h = (h + data[i] * P5) & M32
        h = (rotl(h, 11) * P1) & M32
        i += 1
    h ^= h >> 15
    h = (h * P2) & M32
    h ^= h >> 13
    h = (h * P3) & M32
    h ^= h >> 16
    return h

def sdbm(s):
    h = 0
    for c in s:
        h = (c + (h << 6) + (h << 16) - h) & M32
    return h

def loselose(s):
    h = 0
    for c in s:
        h = (h + c) & M32
    return h

def fnv1a(s, seed=0x811C9DC5):
    h = seed
    for c in s:
        h = ((h ^ c) * 0x01000193) & M32
    return h

CANDS = {
    "murmur3": lambda b: murmur3_x86_32(b, 0),
    "murmur3_s1": lambda b: murmur3_x86_32(b, 1),
    "xxh32": lambda b: xxhash32(b, 0),
    "xxh32_s1": lambda b: xxhash32(b, 1),
    "sdbm": sdbm,
    "loselose": loselose,
}

for tname, pairs in tables.items():
    for mode in ["u8", "u16"]:
        for cname, fn in CANDS.items():
            ok = 0
            for h, t in pairs:
                b = t.encode("utf-16-le") if mode == "u16" else t.encode("utf-8")
                if fn(b) == h:
                    ok += 1
            if ok:
                print(f"HIT table={tname} mode={mode} {cname}: {ok}/{len(pairs)}")
print("done")
