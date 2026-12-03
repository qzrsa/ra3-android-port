#!/usr/bin/env python3
"""Per-table analysis. The four StringHashTables may use different hash params;
mixing them poisons every statistical test. Re-run exponent + first-char probes
per table, plus 'same first char, different suffix' pairs (seed cancels)."""
import re
from collections import defaultdict

txt = open("../wbsh/data/stringhashes.xml", encoding="utf-8").read()
tables = {}
for m in re.finditer(r'<StringHashTable [^>]*id="(\w+)"[^>]*>(.*?)(?=<StringHashTable|</StringHashTable>)', txt, re.S):
    tables[m.group(1)] = [(int(h), t) for h, t in re.findall(r'<StringAndHash Hash="(\d+)" Text="([^"]*)"', m.group(2))]
M32 = 0xFFFFFFFF

def inv(a):
    return pow(a, -1, 1 << 32) if a % 2 else None

def table_report(name, pairs):
    print(f"\n=== {name}: {len(pairs)} pairs ===")
    # probe A: same suffix, different first char -> M^e
    groups = defaultdict(list)
    for h, t in pairs:
        if len(t) >= 3:
            groups[t[1:]].append((t[0], h))
    found = []
    for suffix, g in groups.items():
        by_char = {c: h for c, h in g}
        chars = sorted(by_char)
        if len(chars) < 3:
            continue
        base_c, base_h = chars[0], by_char[chars[0]]
        for e in range(1, 13):
            vals = []
            ok = True
            for c in chars[1:]:
                dc = (ord(c) - ord(base_c)) & M32
                iv = inv(dc)
                if iv is None:
                    ok = False
                    break
                vals.append(((by_char[c] - base_h) & M32) * iv & M32)
            if ok and len(set(vals)) == 1:
                found.append((e, suffix, vals[0]))
    by_e = defaultdict(list)
    for e, s, me in found:
        by_e[e].append(me)
    for e in sorted(by_e):
        same = len(set(by_e[e])) == 1
        print(f"  probeA exp={e}: {len(by_e[e])} groups consistent, cross={same}"
              + (f" M^{e}={by_e[e][0]:#x}" if same else ""))
    # probe B: same first char, different suffix (len equal) -> M^(e) on suffix diff
    groups2 = defaultdict(list)
    for h, t in pairs:
        if len(t) >= 4:
            groups2[t[0]].append((t[1:], h))
    found2 = []
    for fc, g in groups2.items():
        by_suf = {s: h for s, h in g}
        sufs = sorted(by_suf)
        if len(sufs) < 3:
            continue
        # strings of equal length only
        by_len = defaultdict(list)
        for s, h in g:
            by_len[len(s)].append((s, h))
        for L, gl in by_len.items():
            if len(gl) < 3:
                continue
            base_s, base_h = gl[0]
            for e in range(1, 13):
                vals = []
                ok = True
                for s, h in gl[1:]:
                    ds = 0
                    p1 = p2 = 0
                    for a, b in zip(base_s, s):
                        p1 = (p1 * 2 + (ord(a) != ord(b)))  # cheap diff proxy
                    # proper: diff of polynomials needs mult; instead use direct
                    # difference of hashes for single-position-diff suffixes
                    vals.append(None)
                break
            break
    # probe C: single-position differences among equal-length strings
    # find pairs (s1, s2) equal length differing in exactly 1 position
    by_len_all = defaultdict(list)
    for h, t in pairs:
        by_len_all[len(t)].append((t, h))
    single_pos = []
    for L, gl in by_len_all.items():
        if len(gl) > 3000:
            gl = gl[:3000]
        for i in range(len(gl)):
            for j in range(i + 1, len(gl)):
                s1, h1 = gl[i]
                s2, h2 = gl[j]
                diffs = [k for k in range(L) if s1[k] != s2[k]]
                if len(diffs) == 1:
                    k = diffs[0]
                    dc = (ord(s1[k]) - ord(s2[k])) & M32
                    iv = inv(dc)
                    if iv is not None:
                        single_pos.append(((h1 - h2) & M32) * iv & M32)
    if single_pos:
        c = defaultdict(int)
        for v in single_pos:
            c[v] += 1
        top = sorted(c.items(), key=lambda kv: -kv[1])[:5]
        print(f"  probeC single-pos-diff: {len(single_pos)} pairs, top M^e values: {[(hex(v), n) for v, n in top]}")

for name, pairs in tables.items():
    table_report(name, pairs)
