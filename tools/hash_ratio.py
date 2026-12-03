#!/usr/bin/env python3
"""Ratio test: invariant under unknown per-char substitution tables.

If h = poly over T(c) (any injective per-char map, position-independent), then
for fixed first-char pair (x,y) vs (x,z):  (h_x - h_y) * inv(h_x - h_z)
is the SAME for every suffix group. This detects polynomial structure even
with unknown char substitution, case folding, or offset alphabets.
"""
import re
from collections import defaultdict

txt = open("../wbsh/data/stringhashes.xml", encoding="utf-8").read()
tables = {}
for m in re.finditer(r'<StringHashTable [^>]*id="(\w+)"[^>]*>(.*?)(?=<StringHashTable|</StringHashTable>)', txt, re.S):
    tables[m.group(1)] = [(int(h), t) for h, t in re.findall(r'<StringAndHash Hash="(\d+)" Text="([^"]*)"', m.group(2))]
M32 = 0xFFFFFFFF

def inv(a):
    return pow(a, -1, 1 << 32) if a % 2 else None

for tname, pairs in tables.items():
    groups = defaultdict(dict)
    for h, t in pairs:
        if len(t) >= 4:
            groups[t[1:]][t[0]] = h
    # collect groups with >= 3 distinct first chars
    rich = {s: d for s, d in groups.items() if len(d) >= 3}
    if not rich:
        continue
    print(f"=== {tname}: {len(rich)} rich groups ===")
    # for each ordered triple (x, y, z) of first chars appearing in many groups,
    # compute ratio r = (h_x - h_y) * inv(h_x - h_z) and check consistency
    triple_stats = defaultdict(list)
    for suffix, d in rich.items():
        chars = sorted(d)
        for i in range(len(chars)):
            for j in range(len(chars)):
                if i == j:
                    continue
                for k in range(len(chars)):
                    if k == i or k == j:
                        continue
                    x, y, z = chars[i], chars[j], chars[k]
                    dhx_y = (d[x] - d[y]) & M32
                    dhx_z = (d[x] - d[z]) & M32
                    iv = inv(dhx_z)
                    if iv is None:
                        continue
                    r = dhx_y * iv & M32
                    triple_stats[(x, y, z)].append((suffix, r))
    consistent = []
    for (x, y, z), entries in triple_stats.items():
        if len(entries) < 20:
            continue
        vals = set(r for _, r in entries)
        if len(vals) == 1:
            consistent.append((x, y, z, entries[0][1], len(entries)))
    for x, y, z, r, n in sorted(consistent, key=lambda t: -t[4])[:10]:
        print(f"  CONSISTENT ({x},{y},{z}): r={r:#x} across {n} groups")
    if not consistent:
        print("  no consistent triple ratios -> not polynomial over any per-char table")
