#!/usr/bin/env python3
"""Final structural sweep: FNV-1a/FNV-1/djb2 over string variants:
plain, reversed, len-prefixed (u32/u16/ascii), len-suffixed, upper/lower,
NUL-terminated, u16 code units. Any hit verify-globally."""
import re

txt = open("../wbsh/data/stringhashes.xml", encoding="utf-8").read()
tables = {}
for m in re.finditer(r'<StringHashTable [^>]*id="(\w+)"[^>]*>(.*?)(?=<StringHashTable|</StringHashTable>)', txt, re.S):
    tables[m.group(1)] = [(int(h), t) for h, t in re.findall(r'<StringAndHash Hash="(\d+)" Text="([^"]*)"', m.group(2))]
M32 = 0xFFFFFFFF

def variants(t):
    b = t.encode("utf-8")
    u16 = t.encode("utf-16-le")
    out = {}
    out["u8"] = b
    out["u8_rev"] = b[::-1]
    out["u8_upper"] = t.upper().encode("utf-8")
    out["u8_lower"] = t.lower().encode("utf-8")
    out["u8_nul"] = b + b"\0"
    out["u16"] = u16
    out["u16_rev"] = u16[::-1]
    out["u16_upper"] = t.upper().encode("utf-16-le")
    out["u16_nul"] = u16 + b"\0\0"
    out["u32len_u8"] = len(b).to_bytes(4, "little") + b
    out["u16len_u8"] = len(b).to_bytes(2, "little") + b
    out["u8len_u8"] = bytes([len(b)]) + b
    out["u8_u32len"] = b + len(b).to_bytes(4, "little")
    out["u16len_u16"] = len(t).to_bytes(2, "little") + u16
    out["u32len_u16"] = len(t).to_bytes(4, "little") + u16
    out["u8_asciilen"] = bytes([len(b)]) + b  # dup guard
    return out

def fam_fns():
    def fnv1a(b):
        h = 0x811C9DC5
        for x in b:
            h = ((h ^ x) * 0x01000193) & M32
        return h
    def fnv1(b):
        h = 0x811C9DC5
        for x in b:
            h = ((h * 0x01000193) & M32) ^ x
        return h
    def fnv1a_seed0(b):
        h = 0
        for x in b:
            h = ((h ^ x) * 0x01000193) & M32
        return h
    def fnv1_seed0(b):
        h = 0
        for x in b:
            h = ((h * 0x01000193) & M32) ^ x
        return h
    def djb2(b):
        h = 5381
        for x in b:
            h = (h * 33 + x) & M32
        return h
    def djb2_seed0(b):
        h = 0
        for x in b:
            h = (h * 33 + x) & M32
        return h
    def djb2_x(b):
        h = 5381
        for x in b:
            h = ((h * 33) & M32) ^ x
        return h
    return {"fnv1a": fnv1a, "fnv1": fnv1, "fnv1a_s0": fnv1a_seed0,
            "fnv1_s0": fnv1_seed0, "djb2": djb2, "djb2_s0": djb2_seed0, "djb2_x": djb2_x}

FAMS = fam_fns()
hits = []
for tname, pairs in tables.items():
    for vname in variants(pairs[0][1]):
        for fname, fn in FAMS.items():
            ok = sum(1 for h, t in pairs if fn(variants(t)[vname]) == h)
            if ok:
                hits.append((tname, vname, fname, ok))
                print(f"HIT table={tname} variant={vname} fam={fname}: {ok}/{len(pairs)}")
print("done")
