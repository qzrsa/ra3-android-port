#!/usr/bin/env python3
"""Parametric hash search.

Family 1: h = seed; for c: h = h*mult + c   (djb2/java generalization)
For two same-length strings, seed cancels: h1 - h2 = poly(s1) - poly(s2).
So we can test multipliers without knowing the seed.

Family 2: h = seed; for c: h = (h ^ c) * mult  (FNV-1a generalization)
Test specific (seed, mult) combos directly.
"""
import re

txt = open("../wbsh/data/stringhashes.xml", encoding="utf-8").read()
m = re.search(r'<StringHashTable[^>]*id="StringHashBin_TYPEID"[^>]*>(.*?)(?=<StringHashTable|</StringHashTable>)', txt, re.S)
pairs = [(int(h), t) for h, t in re.findall(r'<StringAndHash Hash="(\d+)" Text="([^"]*)"', m.group(1))]
print("pairs:", len(pairs))

M32 = 0xFFFFFFFF

def poly_diff(s1, s2, mult):
    """poly(s) = sum c_i * mult^(n-1-i); return (poly(s1)-poly(s2)) mod 2^32"""
    n = len(s1)
    p1 = 0
    for c in s1.encode():
        p1 = (p1 * mult + c) & M32
    p2 = 0
    for c in s2.encode():
        p2 = (p2 * mult + c) & M32
    return (p1 - p2) & M32

# group by length
by_len = {}
for h, t in pairs:
    by_len.setdefault(len(t), []).append((h, t))

# candidate multipliers
MULTS = [31, 33, 37, 131, 65599, 16777619, 0x9E3779B9, 2246822519,
         3266489917, 668265263, 374761393, 2654435761, 63689, 378551,
         1000003, 1000000007, 0x5bd1e995, 0x1b873593, 0xcc9e2d51,
         65537, 65551, 65561, 61, 63, 127, 129, 257, 65537, 167772161]

print("\n=== family 1: h = h*mult + c (seed cancels on same-length pairs) ===")
for mult in MULTS:
    ok = total = 0
    for L, group in by_len.items():
        if len(group) < 2:
            continue
        for i in range(len(group)):
            for j in range(i + 1, len(group)):
                h1, s1 = group[i]
                h2, s2 = group[j]
                total += 1
                if (h1 - h2) & M32 == poly_diff(s1, s2, mult):
                    ok += 1
    if total:
        print(f"mult={mult:#x}: {ok}/{total} same-length pairs match")

# family 2: specific (seed, mult) combos
print("\n=== family 2: h = (h ^ c) * mult, direct ===")
SEEDS = [0, 1, 5381, 0x811C9DC5, 0xFFFFFFFF, 2166136261, 0x1505, 0x84222325]
def fnv_style(s, seed, mult):
    h = seed
    for c in s.encode():
        h = ((h ^ c) * mult) & M32
    return h

for seed in SEEDS:
    for mult in MULTS:
        hits = sum(1 for h, t in pairs if fnv_style(t, seed, mult) == h)
        if hits:
            print(f"seed={seed:#x} mult={mult:#x}: {hits}/{len(pairs)}")

# family 3: h = (h + c) * mult
print("\n=== family 3: h = (h + c) * mult ===")
def add_style(s, seed, mult):
    h = seed
    for c in s.encode():
        h = ((h + c) * mult) & M32
    return h

for seed in SEEDS:
    for mult in MULTS:
        hits = sum(1 for h, t in pairs if add_style(t, seed, mult) == h)
        if hits:
            print(f"seed={seed:#x} mult={mult:#x}: {hits}/{len(pairs)}")

# family 4: h = h*mult ^ c (djb2 xor variant)
print("\n=== family 4: h = (h*mult) ^ c ===")
def xor_style(s, seed, mult):
    h = seed
    for c in s.encode():
        h = ((h * mult) & M32) ^ c
    return h

for seed in SEEDS:
    for mult in MULTS:
        hits = sum(1 for h, t in pairs if xor_style(t, seed, mult) == h)
        if hits:
            print(f"seed={seed:#x} mult={mult:#x}: {hits}/{len(pairs)}")
