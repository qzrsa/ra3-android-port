#!/usr/bin/env python3
"""Exhaustive: test every imul immediate constant as multiplier M in
polynomial families 1/3, over encodings u8/u16/upper/NUL, all four tables.
Then dump disassembly around 0x01010101 sites (dword-wise hashing?)."""
import re
from collections import Counter

txt = open("../wbsh/data/stringhashes.xml", encoding="utf-8").read()
tables = {}
for m in re.finditer(r'<StringHashTable [^>]*id="(\w+)"[^>]*>(.*?)(?=<StringHashTable|</StringHashTable>)', txt, re.S):
    tables[m.group(1)] = [(int(h), t) for h, t in re.findall(r'<StringAndHash Hash="(\d+)" Text="([^"]*)"', m.group(2))]
M32 = 0xFFFFFFFF

def enc(t, mode):
    if mode == "u8":
        return list(t.encode("utf-8"))
    if mode == "u16":
        return [ord(c) for c in t]
    if mode == "u8_upper":
        return list(t.upper().encode("utf-8"))
    if mode == "u16_upper":
        return [ord(c) for c in t.upper()]
    if mode == "u8_nul":
        return list(t.encode("utf-8")) + [0]
    if mode == "u16_nul":
        return [ord(c) for c in t] + [0]
    if mode == "u8_rev":
        return list(t.encode("utf-8"))[::-1]
    if mode == "u16_rev":
        return [ord(c) for c in t][::-1]
    raise ValueError(mode)

# read constants
consts = []
for line in open("imul_consts.txt"):
    c = int(line.split()[0], 16)
    if c not in (0, 1, 0xFFFFFFFF):
        consts.append(c)
print(f"testing {len(consts)} constants x 8 encodings x 2 families x {sum(len(v) for v in tables.values())} pairs")

hits = []
for tname, pairs in tables.items():
    for mode in ["u8", "u16", "u8_upper", "u16_upper", "u8_nul", "u16_nul", "u8_rev", "u16_rev"]:
        for M in consts:
            for family in (1, 3):
                ok = 0
                for h, t in pairs:
                    c = enc(t, mode)
                    p = 0
                    if family == 1:
                        for x in c:
                            p = (p * M + x) & M32
                    else:
                        for x in c:
                            p = (p + x) * M & M32
                    if p == h:
                        ok += 1
                        if ok > 0:
                            break
                if ok:
                    hits.append((tname, mode, family, M, ok))
                    print(f"HIT: table={tname} mode={mode} family={family} M={M:#x} ok={ok}/{len(pairs)}")
if not hits:
    print("no constant x encoding x family hit")

# also brute-force small M range (2..4096) for u8 family 1 — cheap
print("\nbrute M in 2..65535, u8+u16, family1+3:")
for tname, pairs in tables.items():
    for mode in ["u8", "u16"]:
        for M in range(2, 65536):
            for family in (1, 3):
                ok = 0
                for h, t in pairs[:50]:
                    c = enc(t, mode)
                    p = 0
                    if family == 1:
                        for x in c:
                            p = (p * M + x) & M32
                    else:
                        for x in c:
                            p = (p + x) * M & M32
                    if p == h:
                        ok += 1
                if ok >= 3:
                    print(f"  cand: table={tname} mode={mode} family={family} M={M} ok={ok}/50")
                    break
