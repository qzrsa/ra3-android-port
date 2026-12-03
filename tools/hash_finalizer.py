#!/usr/bin/env python3
"""Finalizer-inversion attack.

Hypothesis: h_stored = finalize(poly(s)) where poly is djb2-like and finalize
is a known invertible avalanche (murmur fmix32 / splitmix / xorshift*).
Invert finalize on all stored hashes, then rerun the exponent probe on the
inverted values. If polynomial structure appears -> done.
"""
import re
from collections import defaultdict

txt = open("../wbsh/data/stringhashes.xml", encoding="utf-8").read()
pairs = [(int(h), t) for h, t in re.findall(r'<StringAndHash Hash="(\d+)" Text="([^"]*)"', txt)]
M32 = 0xFFFFFFFF

def inv(a):
    return pow(a, -1, 1 << 32) if a % 2 else None

# ---- invertible finalizers ----
def fmix32(h):
    h ^= h >> 16
    h = (h * 0x85ebca6b) & M32
    h ^= h >> 13
    h = (h * 0xc2b2ae35) & M32
    h ^= h >> 16
    return h

def unfmix32(h):
    # invert xor-shift chains
    h ^= h >> 16
    h = (h * inv(0x85ebca6b)) & M32
    h ^= h >> 13
    h = (h * inv(0xc2b2ae35)) & M32
    h ^= h >> 16
    return h

def splitmix(h):
    h = (h + 0x9e3779b9) & M32
    z = h
    z = ((z ^ (z >> 16)) * 0x21f0aaad) & M32
    z = ((z ^ (z >> 15)) * 0x735a2d97) & M32
    return z ^ (z >> 15)

def unsplitmix(h):
    z = h
    z ^= z >> 15
    z = (z * inv(0x735a2d97)) & M32
    z ^= z >> 15
    z = (z * inv(0x21f0aaad)) & M32
    z ^= z >> 16
    return (z - 0x9e3779b9) & M32

def xorshift_star(h):
    h ^= h >> 17
    h = (h * 0xed5ad4bb) & M32
    h ^= h >> 11
    return h

def unxorshift_star(h):
    h ^= h >> 11
    h = (h * inv(0xed5ad4bb)) & M32
    h ^= h >> 17
    return h

FINALIZERS = {"none": lambda x: x, "fmix32": unfmix32, "splitmix": unsplitmix,
              "xorshift_star": unxorshift_star}

def probe(pairs, finalizer):
    """exponent probe on (possibly inverted) hashes."""
    groups = defaultdict(list)
    for h, t in pairs:
        if len(t) >= 3:
            groups[t[1:]].append((t[0], finalizer(h)))
    consistent = defaultdict(list)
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
                consistent[e].append((suffix, vals[0]))
    return consistent

for fname, fin in FINALIZERS.items():
    consistent = probe(pairs, fin)
    for e, entries in sorted(consistent.items()):
        all_same = len(set(me for _, me in entries)) == 1
        if entries:
            print(f"{fname} invert + exponent {e}: {len(entries)} groups, cross-consistent={all_same}"
                  + (f"  M^{e}={entries[0][1]:#x}" if all_same else ""))
