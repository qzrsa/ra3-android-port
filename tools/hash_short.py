#!/usr/bin/env python3
"""Shortest strings in the pair data + structural self-consistency checks.

For FNV-1-style (h = (h*M) ^ c) with unknown seed: length-1 strings give
h = (s*M) ^ c  =>  s*M = h ^ c  =>  for two len-1 strings, h1^c1 == h2^c2.
For FNV-1a-style (h = (h^c)*M): len-1 gives h = (s^c)*M; brute force (u,M).
"""
import re
from collections import Counter

txt = open("../wbsh/data/stringhashes.xml", encoding="utf-8").read()
pairs = [(int(h), t) for h, t in re.findall(r'<StringAndHash Hash="(\d+)" Text="([^"]*)"', txt)]

lens = Counter(len(t) for h, t in pairs)
print("length distribution (short end):", sorted(lens.items())[:12])

short = [(h, t) for h, t in pairs if len(t) <= 3]
print(f"\nlen<=3: {len(short)}")
for h, t in short[:40]:
    print(f"  {t!r:<20} {h:#010x}")

# FNV-1 self-consistency: h ^ c must be equal for all len-1 strings
len1 = [(h, t) for h, t in pairs if len(t) == 1]
print(f"\nlen-1 strings: {len(len1)}")
if len1:
    vals = [(h ^ ord(t[0]), t) for h, t in len1]
    c = Counter(v for v, t in vals)
    print("distinct (h^c) values:", len(c), "-> FNV-1-style viable" if len(c) == 1 else "-> not FNV-1-style")
    # also u16 code unit
    vals16 = [(h ^ (ord(t[0]) & 0xFFFF), t) for h, t in len1]
    c16 = Counter(v for v, t in vals16)
    print("distinct (h^c16):", len(c16))

# len-2 for FNV-1a brute force feasibility
len2 = [(h, t) for h, t in pairs if len(t) == 2]
print(f"\nlen-2 strings: {len(len2)}")
for h, t in len2[:20]:
    print(f"  {t!r:<20} {h:#010x}")
