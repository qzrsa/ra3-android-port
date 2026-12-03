#!/usr/bin/env python3
"""Test hashing over mangled/class-name variants:
  '.?AVName@@', 'Name@@', '.?AVName', 'Name', with/without decoration,
  plus FNV/djb2/crc families. TYPEID table first (260 entries, class names)."""
import re

txt = open("../wbsh/data/stringhashes.xml", encoding="utf-8").read()
tables = {}
for m in re.finditer(r'<StringHashTable [^>]*id="(\w+)"[^>]*>(.*?)(?=<StringHashTable|</StringHashTable>)', txt, re.S):
    tables[m.group(1)] = [(int(h), t) for h, t in re.findall(r'<StringAndHash Hash="(\d+)" Text="([^"]*)"', m.group(2))]
M32 = 0xFFFFFFFF

def variants(t):
    out = {}
    out["plain"] = t.encode("utf-8")
    out["mangled"] = (".?AV" + t + "@@").encode("utf-8")
    out["mangled_noprefix"] = (t + "@@").encode("utf-8")
    out["mangled_suffix"] = (".?AV" + t).encode("utf-8")
    out["plain_at"] = (t + "@@").encode("utf-8")
    out["lower"] = t.lower().encode("utf-8")
    out["upper"] = t.upper().encode("utf-8")
    out["u16"] = t.encode("utf-16-le")
    out["u16_mangled"] = (".?AV" + t + "@@").encode("utf-16-le")
    return out

def fns(b):
    out = {}
    h = 5381
    for x in b:
        h = (h * 33 + x) & M32
    out["djb2"] = h
    h = 0
    for x in b:
        h = (h * 31 + x) & M32
    out["java"] = h
    h = 0x811C9DC5
    for x in b:
        h = ((h ^ x) * 0x01000193) & M32
    out["fnv1a"] = h
    h = 0x811C9DC5
    for x in b:
        h = ((h * 0x01000193) & M32) ^ x
    out["fnv1"] = h
    import zlib
    out["crc32"] = zlib.crc32(b) & M32
    h = 0
    for x in b:
        h = (x + (h << 6) + (h << 16) - h) & M32
    out["sdbm"] = h
    return out

for tname, pairs in tables.items():
    for vname in variants(pairs[0][1] if pairs else "X"):
        for fname in fns(b""):
            ok = sum(1 for h, t in pairs if fns(variants(t)[vname])[fname] == h)
            if ok:
                print(f"HIT table={tname} variant={vname} fn={fname}: {ok}/{len(pairs)}")
print("done")
