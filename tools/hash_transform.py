#!/usr/bin/env python3
"""stored = T(base(s)) for simple transforms T (xor/add/rot/bswap/not const).
Solve the transform constant from len-2 pairs, verify globally. Base families:
djb2, java31, sdbm, fnv1a, fnv1, crc32 over u8/u16."""
import re

txt = open("../wbsh/data/stringhashes.xml", encoding="utf-8").read()
tables = {}
for m in re.finditer(r'<StringHashTable [^>]*id="(\w+)"[^>]*>(.*?)(?=<StringHashTable|</StringHashTable>)', txt, re.S):
    tables[m.group(1)] = [(int(h), t) for h, t in re.findall(r'<StringAndHash Hash="(\d+)" Text="([^"]*)"', m.group(2))]
M32 = 0xFFFFFFFF

def enc(t, mode):
    if mode == "u8":
        return t.encode("utf-8")
    if mode == "u16":
        return t.encode("utf-16-le")
    if mode == "u8_upper":
        return t.upper().encode("utf-8")
    if mode == "u16_upper":
        return t.upper().encode("utf-16-le")
    raise ValueError(mode)

def base_fns(b):
    out = {}
    h = 5381
    for x in b:
        h = (h * 33 + x) & M32
    out["djb2"] = h
    h = 0
    for x in b:
        h = (h * 31 + x) & M32
    out["java31"] = h
    h = 0
    for x in b:
        h = (x + (h << 6) + (h << 16) - h) & M32
    out["sdbm"] = h
    h = 0x811C9DC5
    for x in b:
        h = ((h ^ x) * 0x01000193) & M32
    out["fnv1a"] = h
    h = 0x811C9DC5
    for x in b:
        h = ((h * 0x01000193) & M32) ^ x
    out["fnv1"] = h
    import zlib
    out["crc32"] = zlib.crc32(b) & M32
    return out

def rotl(x, r):
    return ((x << r) | (x >> (32 - r))) & M32

for tname, pairs in tables.items():
    for mode in ["u8", "u16", "u8_upper", "u16_upper"]:
        bases = {}
        for h, t in pairs:
            bases[t] = base_fns(enc(t, mode))
        # for each base fn, test transforms on a few pairs then verify
        for fname in ["djb2", "java31", "sdbm", "fnv1a", "fnv1", "crc32"]:
            # xor const: from first pair
            h0, t0 = pairs[0]
            base0 = bases[t0][fname]
            xc = h0 ^ base0
            if all((bases[t][fname] ^ xc) == h for h, t in pairs):
                print(f"HIT {tname} {mode} {fname} ^ {xc:#x}")
            ac = (h0 - base0) & M32
            if all(((bases[t][fname] - ac) & M32) == h for h, t in pairs):
                print(f"HIT {tname} {mode} {fname} + {ac:#x}")
            # bswap
            if all((int.from_bytes(bases[t][fname].to_bytes(4, 'little'), 'big')) == h for h, t in pairs):
                print(f"HIT {tname} {mode} {fname} bswap")
            # not
            if all(((~bases[t][fname]) & M32) == h for h, t in pairs):
                print(f"HIT {tname} {mode} {fname} not")
            # rot by k
            for k in range(1, 32):
                if all(rotl(bases[t][fname], k) == h for h, t in pairs[:200]):
                    ok = sum(1 for h, t in pairs if rotl(bases[t][fname], k) == h)
                    if ok == len(pairs):
                        print(f"HIT {tname} {mode} {fname} rotl {k}")
print("done")
