#!/usr/bin/env python3
"""Exponent probe: find groups of strings differing ONLY in the first char.

For polynomial family 1 (h = h*M + c):  h_x - h_y = (c_x - c_y) * M^(n-1)
For family 3 ((h+c)*M):                 exponent is n
For u16 encoding exponents double (+1 per code unit).
For NUL-terminated: exponent +1.

If some exponent e gives a CONSISTENT M^e across all groups -> structure found,
then solve M from M^e (e-th root mod 2^32, 4 roots for even e, try all).
"""
import re
from collections import defaultdict

txt = open("../wbsh/data/stringhashes.xml", encoding="utf-8").read()
pairs = [(int(h), t) for h, t in re.findall(r'<StringAndHash Hash="(\d+)" Text="([^"]*)"', txt)]
M32 = 0xFFFFFFFF

def inv(a):
    if a % 2 == 0:
        return None
    return pow(a, -1, 1 << 32)

# group by suffix (everything after first char)
groups = defaultdict(list)
for h, t in pairs:
    if len(t) >= 3:
        groups[t[1:]].append((t[0], h))

multi_char = {s: g for s, g in groups.items() if len(set(c for c, h in g)) >= 3}
print(f"groups with >=3 distinct first chars: {len(multi_char)}")
for s, g in list(multi_char.items())[:10]:
    chars = sorted(set(c for c, h in g))
    print(f"  suffix={s!r} chars={chars}")

# for each group, for candidate exponents, compute M^e from all pairs and check consistency
results = defaultdict(list)
for suffix, g in multi_char.items():
    by_char = {c: h for c, h in g}
    chars = sorted(by_char)
    base_c, base_h = chars[0], by_char[chars[0]]
    for e in range(2, 13):
        vals = []
        ok = True
        for c in chars[1:]:
            dc = (ord(c) - ord(base_c)) & M32
            iv = inv(dc)
            if iv is None:
                ok = False
                break
            me = ((by_char[c] - base_h) & M32) * iv & M32
            vals.append(me)
        if ok and len(set(vals)) == 1:
            results[e].append((suffix, vals[0], chars))

for e in sorted(results):
    entries = results[e]
    print(f"\nexponent {e}: {len(entries)} consistent groups")
    for suffix, me, chars in entries[:8]:
        print(f"  suffix={suffix!r} M^{e}={me:#x} chars={chars}")
    # cross-group consistency
    all_same = len(set(me for _, me, _ in entries)) == 1
    print(f"  cross-group consistent: {all_same}")
    if all_same:
        print(f"  *** M^{e} = {entries[0][1]:#x} globally ***")
