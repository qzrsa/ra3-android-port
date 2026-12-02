#!/usr/bin/env python3
"""Structural variants on a handful of known (string -> hash) pairs."""
import re, struct, zlib

pairs = []
with open("../wbsh/data/stringhashes.xml", encoding="utf-8") as f:
    for m in re.finditer(r'<StringAndHash Hash="(\d+)" Text="([^"]*)"', f.read()):
        pairs.append((int(m.group(1)), m.group(2)))

# focus on short, distinctive strings
sample = [(h, t) for h, t in pairs if 4 <= len(t) <= 12][:2000]
print(f"sample: {len(sample)}")

def variants(t):
    b = t.encode("utf-8")
    u16le = t.encode("utf-16-le")
    u16be = t.encode("utf-16-be")
    out = {}
    out["crc32"] = zlib.crc32(b) & 0xFFFFFFFF
    out["crc32_nul"] = zlib.crc32(b + b"\0") & 0xFFFFFFFF
    out["crc32_u16le"] = zlib.crc32(u16le) & 0xFFFFFFFF
    out["crc32_u16le_nul"] = zlib.crc32(u16le + b"\0\0") & 0xFFFFFFFF
    out["crc32_u16be"] = zlib.crc32(u16be) & 0xFFFFFFFF
    out["crc32_u16be_nul"] = zlib.crc32(u16be + b"\0\0") & 0xFFFFFFFF
    out["crc32_len_prefix"] = zlib.crc32(bytes([len(b)]) + b) & 0xFFFFFFFF
    out["crc32_len_prefix4"] = zlib.crc32(struct.pack("<I", len(b)) + b) & 0xFFFFFFFF
    out["crc32_len_suffix"] = zlib.crc32(b + struct.pack("<I", len(b))) & 0xFFFFFFFF
    # java hashCode with trailing NUL char
    h = 0
    for ch in t + "\0":
        h = (31 * h + ord(ch)) & 0xFFFFFFFF
    out["java_nul"] = h
    h = 0
    for ch in t:
        h = (31 * h + ord(ch)) & 0xFFFFFFFF
    out["java"] = h
    # djb2 with nul
    h = 5381
    for x in b + b"\0":
        h = (h * 33 + x) & 0xFFFFFFFF
    out["djb2_nul"] = h
    # reversed
    out["crc32_rev"] = zlib.crc32(b[::-1]) & 0xFFFFFFFF
    out["djb2_rev"] = (lambda s: (lambda f: f(f, s))(lambda self, x: 5381 if not x else (self(self, x[:-1]) * 33 + x[-1]) & 0xFFFFFFFF))(b[::-1])
    # fnv1a with nul
    h = 0x811C9DC5
    for x in b + b"\0":
        h = (h ^ x) * 0x01000193 & 0xFFFFFFFF
    out["fnv1a_nul"] = h
    # crc32 of the hash reversed string? skip
    # xor of bytes * 31 chain starting 0 with nul
    h = 0
    for x in b + b"\0":
        h = (h * 31 + x) & 0xFFFFFFFF
    out["h31_nul"] = h
    h = 0
    for x in b:
        h = (h * 31 + x) & 0xFFFFFFFF
    out["h31"] = h
    # crc32 with init 0xFFFFFFFF but no final xor -> that's crc32_low of full init
    return out

counts = {}
for h, t in sample:
    v = variants(t)
    for k, val in v.items():
        if val == h:
            counts[k] = counts.get(k, 0) + 1

for k, c in sorted(counts.items(), key=lambda kv: -kv[1]):
    print(f"{k:<22} {c}/{len(sample)}")
if not counts:
    print("no structural variant matched")
    # print a few examples for manual inspection
    for h, t in sample[:5]:
        print(f"  {t!r} -> {hex(h)}")
        v = variants(t)
        print("   ", {k: hex(x) for k, x in v.items()})
