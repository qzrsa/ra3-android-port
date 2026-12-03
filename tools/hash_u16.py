#!/usr/bin/env python3
"""Test hash functions over UTF-16 code units (wchar_t) — SAGE/EAStringC is a
wide-string class. Previous attempts all hashed UTF-8 bytes; that may be why
every family failed. Also test length-prefixed and NUL-terminated variants."""
import re

txt = open("../wbsh/data/stringhashes.xml", encoding="utf-8").read()
# all four tables
tables = {}
for m in re.finditer(r'<StringHashTable [^>]*id="(\w+)"[^>]*>(.*?)(?=<StringHashTable|</StringHashTable>)', txt, re.S):
    tables[m.group(1)] = [(int(h), t) for h, t in re.findall(r'<StringAndHash Hash="(\d+)" Text="([^"]*)"', m.group(2))]
print("tables:", {k: len(v) for k, v in tables.items()})
pairs = tables.get("StringHashBin_TYPEID", [])
print("using TYPEID pairs:", len(pairs))

M32 = 0xFFFFFFFF

def encodings(t):
    yield "u16le", t.encode("utf-16-le")
    yield "u16le_nul", t.encode("utf-16-le") + b"\0\0"
    yield "u16be", t.encode("utf-16-be")
    yield "u16be_nul", t.encode("utf-16-be") + b"\0\0"

def hash_families(b):
    out = {}
    # djb2 family
    for name, h0, mult in [("djb2", 5381, 33), ("djb2_x", 5381, 33)]:
        pass
    out["djb2"] = (lambda s: (lambda f: f(f, s))(lambda self, x: 5381 if not x else (self(self, x[:-1]) * 33 + x[-1]) & M32))(b)
    out["djb2_seed0"] = (lambda s: (lambda f: f(f, s))(lambda self, x: 0 if not x else (self(self, x[:-1]) * 33 + x[-1]) & M32))(b)
    out["java31"] = (lambda s: (lambda f: f(f, s))(lambda self, x: 0 if not x else (self(self, x[:-1]) * 31 + x[-1]) & M32))(b)
    out["sdbm"] = (lambda s: (lambda f: f(f, s))(lambda self, x: 0 if not x else (self(self, x[:-1]) * 65599 + x[-1]) & M32))(b)
    out["fnv1a"] = (lambda s: (lambda f: f(f, s))(lambda self, x: 0x811C9DC5 if not x else ((self(self, x[:-1]) ^ x[-1]) * 0x01000193 & M32)))(b)
    out["fnv1"] = (lambda s: (lambda f: f(f, s))(lambda self, x: 0x811C9DC5 if not x else ((self(self, x[:-1]) * 0x01000193 & M32) ^ x[-1])))(b)
    out["crc32"] = __import__("zlib").crc32(b) & M32
    return out

best = {}
for h, t in pairs:
    for enc, b in encodings(t):
        for fname, hv in hash_families(b).items():
            key = f"{fname}|{enc}"
            if hv == h:
                best[key] = best.get(key, 0) + 1

print("\nhits:")
for k, c in sorted(best.items(), key=lambda kv: -kv[1]):
    print(f"  {k:<24} {c}/{len(pairs)}")
if not best:
    print("  none. sample:")
    for h, t in pairs[:3]:
        print(f"  {t!r} -> {h:#010x}")
        for enc, b in encodings(t):
            for fname, hv in hash_families(b).items():
                print(f"    {fname}|{enc} = {hv:#010x}")
