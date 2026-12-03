#!/usr/bin/env python3
"""Algebraic solve of the SAGE hash multiplier.

For family h = h*M + c (djb2-style) over an encoding E:
  same-length pair (s1, s2): h1 - h2 = poly_E(s1, M) - poly_E(s2, M)   (seed cancels)
For length-2 pairs this is LINEAR in M -> direct solve.
Fallback: use length-3 pairs -> quadratic -> solve via brute force over M mod 2^k
with Hensel lifting, or just verify candidate M against ALL pairs.

Also covers family h = (h + c) * M (seed also cancels on same-length pairs).
Encodings: utf-8 bytes, utf-16le code units, uppercase variants, with/without NUL.
"""
import re

txt = open("../wbsh/data/stringhashes.xml", encoding="utf-8").read()
pairs = [(int(h), t) for h, t in re.findall(r'<StringAndHash Hash="(\d+)" Text="([^"]*)"', txt)]
print("total pairs:", len(pairs))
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
    raise ValueError(mode)

def poly_unit_diff(c1, c2, mult, family):
    """poly(s,M) - poly(s2,M) for family 1 (h*M+c) or family 3 ((h+c)*M)."""
    n = len(c1)
    d = 0
    if family == 1:
        p1 = p2 = 0
        for a, b in zip(c1, c2):
            p1 = (p1 * mult + a) & M32
            p2 = (p2 * mult + b) & M32
        d = (p1 - p2) & M32
    else:  # family 3
        p1 = p2 = 0
        for a, b in zip(c1, c2):
            p1 = (p1 + a) * mult & M32
            p2 = (p2 + b) * mult & M32
        d = (p1 - p2) & M32
    return d

def inv(a):
    if a % 2 == 0:
        return None
    return pow(a, -1, 1 << 32)

for mode in ["u8", "u16", "u8_upper", "u16_upper", "u8_nul", "u16_nul"]:
    by_len = {}
    for h, t in pairs:
        by_len.setdefault(len(enc(t, mode)), []).append((h, t))
    for family in (1, 3):
        # length-2 direct solve
        solved = None
        for L, group in by_len.items():
            if L != 2:
                continue
            for i in range(len(group)):
                for j in range(i + 1, len(group)):
                    (h1, t1), (h2, t2) = group[i], group[j]
                    c1, c2 = enc(t1, mode), enc(t2, mode)
                    dh = (h1 - h2) & M32
                    dc = (c1[0] - c2[0]) & M32
                    iv = inv(dc)
                    if iv is None:
                        continue
                    M = (dh - (c1[1] - c2[1])) * iv & M32
                    if M in (0, 1):
                        continue
                    solved = M
                    break
                if solved:
                    break
            if solved:
                break
        if solved:
            # verify against all pairs
            ok = 0
            for h, t in pairs:
                c = enc(t, mode)
                p = 0
                for x in c:
                    p = (p * solved + x) & M32 if family == 1 else (p + x) * solved & M32
                if p == h:
                    ok += 1
            print(f"mode={mode} family={family}: M={solved:#x} verify {ok}/{len(pairs)}")
        else:
            # length-3 quadratic solve: brute force M mod 2^16, lift
            cand = set()
            for L, group in by_len.items():
                if L != 3:
                    continue
                for i in range(min(len(group), 400)):
                    for j in range(i + 1, min(len(group), 400)):
                        (h1, t1), (h2, t2) = group[i], group[j]
                        c1, c2 = enc(t1, mode), enc(t2, mode)
                        # h1-h2 = A*M^2 + B*M (family1); try all M mod 2^16 and lift
                        # brute over 2^16 is fine per pair; but instead solve directly:
                        # A*M^2 + B*M - dh = 0 mod 2^32
                        A = (c1[0] - c2[0]) & M32
                        B = (c1[1] - c2[1] - c2[0] * 0) & M32  # recompute properly below
                        # proper expansion for family 1:
                        # p1 = ((c0*M + c1)*M + c2) = c0 M^2 + c1 M + c2
                        A = (c1[0] - c2[0]) & M32
                        B = (c1[1] - c2[1]) & M32
                        C = (c1[2] - c2[2] - (h1 - h2)) & M32
                        # solve A M^2 + B M + C = 0 mod 2^32 by brute force over M mod 2^16 + lift
                        for m16 in range(1, 1 << 16, 2 if (A % 2) else 1):
                            pass
                        break
                    break
            print(f"mode={mode} family={family}: no length-2 solve (len3 brute skipped)")
