#!/usr/bin/env python3
"""Seed solve for FNV-1a / FNV-1 over len-2 strings.

FNV-1a len-2: h = ((seed ^ c1) * M ^ c2) * M
  => seed = ((h * inv(M) ^ c2) * inv(M)) ^ c1      (M = 0x01000193)
FNV-1 len-2:  h = ((seed * M) ^ c1) * M ^ c2
  => seed = ((h ^ c2) * inv(M) ^ c1) * inv(M)

If all len-2 strings agree on seed -> hash found. Verify on all pairs.
Also try M = other imul constants (161 of them) — solve seed per (M, encoding).
"""
import re

txt = open("../wbsh/data/stringhashes.xml", encoding="utf-8").read()
tables = {}
for m in re.finditer(r'<StringHashTable [^>]*id="(\w+)"[^>]*>(.*?)(?=<StringHashTable|</StringHashTable>)', txt, re.S):
    tables[m.group(1)] = [(int(h), t) for h, t in re.findall(r'<StringAndHash Hash="(\d+)" Text="([^"]*)"', m.group(2))]
M32 = 0xFFFFFFFF

def inv(a):
    return pow(a, -1, 1 << 32) if a % 2 else None

consts = []
for line in open("imul_consts.txt"):
    c = int(line.split()[0], 16)
    if c not in (0, 1, 0xFFFFFFFF) and c % 2 == 1:
        consts.append(c)
for c in [0x01000193, 31, 33, 65599, 16777619, 0x9E3779B9]:
    if c not in consts:
        consts.append(c)
print(f"{len(consts)} odd constants")

def enc(t, mode):
    if mode == "u8":
        return list(t.encode("utf-8"))
    if mode == "u16":
        return [ord(c) for c in t]
    if mode == "u8_upper":
        return list(t.upper().encode("utf-8"))
    if mode == "u16_upper":
        return [ord(c) for c in t.upper()]
    raise ValueError(mode)

for tname, pairs in tables.items():
    len2 = [(h, t) for h, t in pairs if len(t) == 2]
    if not len2:
        continue
    for mode in ["u8", "u16", "u8_upper", "u16_upper"]:
        for M in consts:
            iv = inv(M)
            if iv is None:
                continue
            seeds = []
            for h, t in len2:
                c = enc(t, mode)
                # FNV-1a
                s = (((h * iv & M32) ^ c[1]) * iv & M32) ^ c[0]
                seeds.append(s)
            if len(set(seeds)) == 1:
                seed = seeds[0]
                print(f"FNV-1a HIT table={tname} mode={mode} M={M:#x} seed={seed:#x}")
                # full verify
                ok = 0
                for h, t in pairs:
                    cc = enc(t, mode)
                    hh = seed
                    for x in cc:
                        hh = ((hh ^ x) * M) & M32
                    if hh == h:
                        ok += 1
                print(f"  verify: {ok}/{len(pairs)}")
            # FNV-1
            seeds = []
            for h, t in len2:
                c = enc(t, mode)
                s = (((h ^ c[1]) * iv & M32) ^ c[0]) * iv & M32
                seeds.append(s)
            if len(set(seeds)) == 1:
                seed = seeds[0]
                print(f"FNV-1 HIT table={tname} mode={mode} M={M:#x} seed={seed:#x}")
                ok = 0
                for h, t in pairs:
                    cc = enc(t, mode)
                    hh = seed
                    for x in cc:
                        hh = ((hh * M) & M32) ^ x
                    if hh == h:
                        ok += 1
                print(f"  verify: {ok}/{len(pairs)}")
print("done")
