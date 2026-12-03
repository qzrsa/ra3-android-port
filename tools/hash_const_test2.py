#!/usr/bin/env python3
"""Fast exhaustive: sample 60 pairs per table to prune, full-verify survivors."""
import re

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

consts = []
for line in open("imul_consts.txt"):
    c = int(line.split()[0], 16)
    if c not in (0, 1, 0xFFFFFFFF):
        consts.append(c)
# add classic constants not necessarily in imul list
for c in [31, 33, 37, 131, 65599, 16777619, 0x9E3779B9, 0x5BD1E995, 0x1B873593,
          0xCC9E2D51, 0x85EBCA6B, 0xC2B2AE35, 0x21F0AAAD, 0x735A2D97, 0xED5AD4BB,
          0x1505, 0x84222325, 2166136261, 0x811C9DC5, 0x01000193]:
    if c not in consts:
        consts.append(c)
print(f"{len(consts)} constants")

hits = []
for tname, pairs in tables.items():
    sample = pairs[:60]
    full = pairs
    for mode in ["u8", "u16", "u8_upper", "u16_upper", "u8_nul", "u16_nul", "u8_rev", "u16_rev"]:
        for M in consts:
            for family in (1, 3):
                ok = 0
                for h, t in sample:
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
                if ok == len(sample):
                    # full verify
                    okf = 0
                    for h, t in full:
                        c = enc(t, mode)
                        p = 0
                        if family == 1:
                            for x in c:
                                p = (p * M + x) & M32
                        else:
                            for x in c:
                                p = (p + x) * M & M32
                        if p == h:
                            okf += 1
                    print(f"HIT table={tname} mode={mode} family={family} M={M:#x}: {okf}/{len(full)}")
                    hits.append((tname, mode, family, M))
print("done, hits:", hits)
