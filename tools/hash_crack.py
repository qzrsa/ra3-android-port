#!/usr/bin/env python3
"""Dictionary attack on the SAGE key-hash function.

stringhashes.xml gives 60,792 (Text -> Hash) pairs in the same hash space as
the field-name hashes (0x39BC62CF etc.). If we identify the forward function,
every field name becomes readable.

Strategy: try a wide family of hash functions over multiple string encodings
and check what fraction of the 60,792 pairs each function reproduces.
"""
import re
import struct
import zlib
import sys

PAIRS_FILE = "../wbsh/data/stringhashes.xml"

def load_pairs(path=PAIRS_FILE):
    pairs = []
    with open(path, "r", encoding="utf-8") as f:
        for m in re.finditer(r'<StringAndHash Hash="(\d+)" Text="([^"]*)"', f.read()):
            pairs.append((int(m.group(1)), m.group(2)))
    return pairs

# ---------- hash candidates ----------

def h_crc32(s):
    return zlib.crc32(s.encode("utf-8")) & 0xFFFFFFFF

def h_crc32_noxor(s):
    return zlib.crc32(s.encode("utf-8")) & 0xFFFFFFFF ^ 0xFFFFFFFF ^ 0xFFFFFFFF  # placeholder

def h_crc32_be(s):
    # non-reflected CRC32, poly 0x04C11DB7
    crc = 0xFFFFFFFF
    for b in s.encode("utf-8"):
        crc ^= b << 24
        for _ in range(8):
            if crc & 0x80000000:
                crc = ((crc << 1) ^ 0x04C11DB7) & 0xFFFFFFFF
            else:
                crc = (crc << 1) & 0xFFFFFFFF
    return crc ^ 0xFFFFFFFF

def h_crc32_be_noinit(s):
    crc = 0
    for b in s.encode("utf-8"):
        crc ^= b << 24
        for _ in range(8):
            if crc & 0x80000000:
                crc = ((crc << 1) ^ 0x04C11DB7) & 0xFFFFFFFF
            else:
                crc = (crc << 1) & 0xFFFFFFFF
    return crc

def h_fnv1(s):
    h = 0x811C9DC5
    for b in s.encode("utf-8"):
        h = ((h * 0x01000193) & 0xFFFFFFFF) ^ b
    return h

def h_fnv1a(s):
    h = 0x811C9DC5
    for b in s.encode("utf-8"):
        h = (h ^ b) * 0x01000193 & 0xFFFFFFFF
    return h

def h_djb2(s):
    h = 5381
    for b in s.encode("utf-8"):
        h = (h * 33 + b) & 0xFFFFFFFF
    return h

def h_djb2_xor(s):
    h = 5381
    for b in s.encode("utf-8"):
        h = ((h * 33) & 0xFFFFFFFF) ^ b
    return h

def h_sdbm(s):
    h = 0
    for b in s.encode("utf-8"):
        h = (b + (h << 6) + (h << 16) - h) & 0xFFFFFFFF
    return h

def h_jenkins_oaat(s):
    h = 0
    for b in s.encode("utf-8"):
        h = (h + b) & 0xFFFFFFFF
        h = (h + (h << 10)) & 0xFFFFFFFF
        h ^= h >> 6
    h = (h + (h << 3)) & 0xFFFFFFFF
    h ^= h >> 11
    h = (h + (h << 15)) & 0xFFFFFFFF
    return h

def h_java_hashcode(s):
    h = 0
    for b in s.encode("utf-16-le")[:-2]:  # drop trailing NUL of UTF-16
        pass
    # Java hashes UTF-16 code units (chars), not bytes
    h = 0
    for ch in s:
        h = (31 * h + ord(ch)) & 0xFFFFFFFF
    return h

def h_java_hashcode_bytes(s):
    h = 0
    for b in s.encode("utf-8"):
        h = (31 * h + b) & 0xFFFFFFFF
    return h

def h_murmur3_x86_32(s, seed=0):
    data = s.encode("utf-8")
    length = len(data)
    h = seed
    nblocks = length // 4
    for i in range(nblocks):
        k = struct.unpack_from("<I", data, i * 4)[0]
        k = (k * 0xCC9E2D51) & 0xFFFFFFFF
        k = ((k << 15) | (k >> 17)) & 0xFFFFFFFF
        k = (k * 0x1B873593) & 0xFFFFFFFF
        h ^= k
        h = ((h << 13) | (h >> 19)) & 0xFFFFFFFF
        h = (h * 5 + 0xE6546B64) & 0xFFFFFFFF
    tail = data[nblocks * 4:]
    k = 0
    if len(tail) >= 3: k ^= tail[2] << 16
    if len(tail) >= 2: k ^= tail[1] << 8
    if len(tail) >= 1:
        k ^= tail[0]
        k = (k * 0xCC9E2D51) & 0xFFFFFFFF
        k = ((k << 15) | (k >> 17)) & 0xFFFFFFFF
        k = (k * 0x1B873593) & 0xFFFFFFFF
        h ^= k
    h ^= length
    h ^= h >> 16
    h = (h * 0x85EBCA6B) & 0xFFFFFFFF
    h ^= h >> 13
    h = (h * 0xC2B2AE35) & 0xFFFFFFFF
    h ^= h >> 16
    return h

def h_murmur2(s, seed=1):
    data = s.encode("utf-8")
    length = len(data)
    m = 0x5BD1E995
    r = 24
    h = (seed ^ length) & 0xFFFFFFFF
    nblocks = length // 4
    for i in range(nblocks):
        k = struct.unpack_from("<I", data, i * 4)[0]
        k = (k * m) & 0xFFFFFFFF
        k = ((k << r) | (k >> (32 - r))) & 0xFFFFFFFF
        h = (h * m) & 0xFFFFFFFF
        h ^= k
        h = (h * m) & 0xFFFFFFFF
    tail = data[nblocks * 4:]
    k = 0
    if len(tail) >= 3: k ^= tail[2] << 16
    if len(tail) >= 2: k ^= tail[1] << 8
    if len(tail) >= 1:
        k ^= tail[0]
        h ^= k
        h = (h * m) & 0xFFFFFFFF
    h ^= h >> 13
    h = (h * m) & 0xFFFFFFFF
    h ^= h >> 15
    return h

def h_elf(s):
    h = 0
    g = 0
    for b in s.encode("utf-8"):
        h = (h << 4) + b
        g = h & 0xF0000000
        if g:
            h ^= g >> 24
            h &= ~g & 0xFFFFFFFF
    return h & 0xFFFFFFFF

def h_pjw(s):
    h = 0
    for b in s.encode("utf-8"):
        h = (h << 4) + b
        g = h & 0xF0000000
        if g:
            h ^= g >> 24
            h &= ~g & 0xFFFFFFFF
    return h & 0xFFFFFFFF

def h_bkdr(s, seed=131):
    h = 0
    for b in s.encode("utf-8"):
        h = (h * seed + b) & 0xFFFFFFFF
    return h

def h_bernstein(s):
    return h_djb2(s)

def h_sum32(s):
    return sum(s.encode("utf-8")) & 0xFFFFFFFF

def h_xorfold(s):
    b = s.encode("utf-8")
    h = 0
    for i in range(0, len(b) - 3, 4):
        h ^= struct.unpack_from("<I", b, i)[0]
    return h

def h_one_at_a_time_str(s):
    return h_jenkins_oaat(s)

def h_crc32_low(s):
    # crc32 with init 0, no final xor
    crc = 0
    for b in s.encode("utf-8"):
        crc ^= b
        for _ in range(8):
            crc = (crc >> 1) ^ (0xEDB88320 if crc & 1 else 0)
    return crc

def h_lo(s):
    # DJB2 variant with seed 0
    h = 0
    for b in s.encode("utf-8"):
        h = (h * 33 + b) & 0xFFFFFFFF
    return h

def h_fnv1_alt(s):
    # FNV-1 without final xor of bytes (same as fnv1 above)
    return h_fnv1(s)

def h_identity(s):
    return 0

def h_first4(s):
    b = s.encode("utf-8")[:4]
    return struct.unpack("<I", b.ljust(4, b"\0"))[0]

def h_last4(s):
    b = s.encode("utf-8")
    return struct.unpack("<I", b[-4:].ljust(4, b"\0"))[0]

def h_len_hash(s):
    # hash of length only
    return len(s) & 0xFFFFFFFF

def h_rot_sum(s):
    b = s.encode("utf-8")
    h = 0
    for i, x in enumerate(b):
        h = ((h << 5) | (h >> 27)) & 0xFFFFFFFF
        h = (h + x) & 0xFFFFFFFF
    return h

def h_adler32(s):
    return zlib.adler32(s.encode("utf-8")) & 0xFFFFFFFF

def h_md5_low(s):
    import hashlib
    return struct.unpack("<I", hashlib.md5(s.encode("utf-8")).digest()[:4])[0]

def h_sha1_low(s):
    import hashlib
    return struct.unpack("<I", hashlib.sha1(s.encode("utf-8")).digest()[:4])[0]

def h_sha256_low(s):
    import hashlib
    return struct.unpack("<I", hashlib.sha256(s.encode("utf-8")).digest()[:4])[0]

def h_fnv1a_64_low(s):
    h = 0xCBF29CE484222325
    for b in s.encode("utf-8"):
        h = (h ^ b) * 0x100000001B3 & 0xFFFFFFFFFFFFFFFF
    return h & 0xFFFFFFFF

def h_crc32c(s):
    # Castagnoli
    poly = 0x82F63B78
    crc = 0xFFFFFFFF
    for b in s.encode("utf-8"):
        crc ^= b
        for _ in range(8):
            crc = (crc >> 1) ^ (poly if crc & 1 else 0)
    return crc ^ 0xFFFFFFFF

def h_crc32c_noxor(s):
    poly = 0x82F63B78
    crc = 0
    for b in s.encode("utf-8"):
        crc ^= b
        for _ in range(8):
            crc = (crc >> 1) ^ (poly if crc & 1 else 0)
    return crc

def h_x17(s):
    h = 0
    for b in s.encode("utf-8"):
        h = ((h << 5) + h + b) & 0xFFFFFFFF  # h*33 + b, same as djb2
    return h

def h_js(s):
    h = 1315423911
    for b in s.encode("utf-8"):
        h ^= ((h << 5) + b + (h >> 2)) & 0xFFFFFFFF
        h &= 0xFFFFFFFF
    return h

def h_dek(s):
    h = len(s)
    for b in s.encode("utf-8"):
        h = ((h << 5) ^ (h >> 27) ^ b) & 0xFFFFFFFF
    return h

def h_bp(s):
    h = 0
    for i, b in enumerate(s.encode("utf-8")):
        if i & 1:
            h ^= b << 8
        else:
            h ^= b
        h = ((h << 5) | (h >> 27)) & 0xFFFFFFFF
        h ^= b
        h &= 0xFFFFFFFF
    return h

def h_rs(s):
    bits = 0
    for b in s.encode("utf-8"):
        bits ^= b
        bits = ((bits << 5) | (bits >> 27)) & 0xFFFFFFFF
        bits ^= b
        bits &= 0xFFFFFFFF
    return bits

def h_ap(s):
    h = 0xAAAAAAAA
    for i, b in enumerate(s.encode("utf-8")):
        if i & 1:
            h ^= ~((h << 11) ^ b ^ (h >> 5)) & 0xFFFFFFFF
        else:
            h ^= (h << 7) ^ b ^ (h >> 3)
        h &= 0xFFFFFFFF
    return h

def h_murmur3_x86_32_upper(s, seed=0):
    return h_murmur3_x86_32(s.upper(), seed)

def h_murmur3_x86_32_lower(s, seed=0):
    return h_murmur3_x86_32(s.lower(), seed)

def h_fnv1a_utf16le(s):
    h = 0x811C9DC5
    for b in s.encode("utf-16-le"):
        h = (h ^ b) * 0x01000193 & 0xFFFFFFFF
    return h

def h_crc32_utf16le(s):
    return zlib.crc32(s.encode("utf-16-le")) & 0xFFFFFFFF

def h_djb2_utf16le(s):
    h = 5381
    for b in s.encode("utf-16-le"):
        h = (h * 33 + b) & 0xFFFFFFFF
    return h

def h_fnv1a_utf16be(s):
    h = 0x811C9DC5
    for b in s.encode("utf-16-be"):
        h = (h ^ b) * 0x01000193 & 0xFFFFFFFF
    return h

def h_crc32_utf16be(s):
    return zlib.crc32(s.encode("utf-16-be")) & 0xFFFFFFFF

def h_java_hashcode_utf16be(s):
    h = 0
    for ch in s:
        h = (31 * h + ord(ch)) & 0xFFFFFFFF
    return h

def h_murmur3_utf16le(s, seed=0):
    return h_murmur3_x86_32(s.encode("utf-16-le"), seed)

def h_crc32_upper(s):
    return zlib.crc32(s.upper().encode("utf-8")) & 0xFFFFFFFF

def h_crc32_lower(s):
    return zlib.crc32(s.lower().encode("utf-8")) & 0xFFFFFFFF

def h_fnv1a_upper(s):
    return h_fnv1a(s.upper())

def h_fnv1a_lower(s):
    return h_fnv1a(s.lower())

def h_djb2_upper(s):
    return h_djb2(s.upper())

def h_djb2_lower(s):
    return h_djb2(s.lower())

def h_sdbm_upper(s):
    return h_sdbm(s.upper())

def h_jenkins_upper(s):
    return h_jenkins_oaat(s.upper())

def h_jenkins_lower(s):
    return h_jenkins_oaat(s.lower())

def h_java_hashcode_upper(s):
    return h_java_hashcode(s.upper())

def h_java_hashcode_lower(s):
    return h_java_hashcode(s.lower())

def h_murmur3_seed1(s):
    return h_murmur3_x86_32(s, 1)

def h_murmur3_seed0x9747b28c(s):
    return h_murmur3_x86_32(s, 0x9747b28c)

def h_xxh32(s, seed=0):
    # xxHash32 (Yann Collet), simplified implementation
    data = s.encode("utf-8")
    P1 =2654435761; P2 = 2246822519; P3 = 3266489917
    P4 = 668265263; P5 = 374761393
    def rotl(x, r): return ((x << r) | (x >> (32 - r))) & 0xFFFFFFFF
    def round_(acc, inp):
        acc = (acc + inp * P2) & 0xFFFFFFFF
        acc = rotl(acc, 13)
        acc = (acc * P1) & 0xFFFFFFFF
        return acc
    length = len(data)
    if length >= 16:
        v1 = (P1 + seed) & 0xFFFFFFFF
        v2 = (P2 + seed) & 0xFFFFFFFF
        v3 = (P3 + seed) & 0xFFFFFFFF
        v4 = (P4 + seed) & 0xFFFFFFFF
        i = 0
        while i + 16 <= length:
            v1 = round_(v1, struct.unpack_from("<I", data, i)[0]); i += 4
            v2 = round_(v2, struct.unpack_from("<I", data, i)[0]); i += 4
            v3 = round_(v3, struct.unpack_from("<I", data, i)[0]); i += 4
            v4 = round_(v4, struct.unpack_from("<I", data, i)[0]); i += 4
        h = (rotl(v1, 1) + rotl(v2, 7) + rotl(v3, 12) + rotl(v4, 18)) & 0xFFFFFFFF
        h = merge_round(h, v1)
        h = merge_round(h, v2)
        h = merge_round(h, v3)
        h = merge_round(h, v4)
    else:
        h = (P5 + seed + length) & 0xFFFFFFFF
    i = 0
    while i + 4 <= length:
        h = (h + struct.unpack_from("<I", data, i)[0] * P3) & 0xFFFFFFFF
        h = rotl(h, 17) * P4 & 0xFFFFFFFF
        i += 4
    while i < length:
        h = (h + data[i] * P5) & 0xFFFFFFFF
        h = rotl(h, 11) * P1 & 0xFFFFFFFF
        i += 1
    h ^= h >> 15
    h = (h * P2) & 0xFFFFFFFF
    h ^= h >> 13
    h = (h * P3) & 0xFFFFFFFF
    h ^= h >> 16
    return h

def merge_round(acc, val):
    return (acc ^ round_(0, val)) * 1 + 0  # placeholder

# Fix xxh32 merge_round properly
def xxh32_merge_round(acc, val):
    return ((acc ^ round_(0, val)) * 2654435761 + 374761393) & 0xFFFFFFFF

# replace merge in h_xxh32
def h_xxh32(s, seed=0):
    data = s.encode("utf-8")
    P1 = 2654435761; P2 = 2246822519; P3 = 3266489917
    P4 = 668265263; P5 = 374761393
    def rotl(x, r): return ((x << r) | (x >> (32 - r))) & 0xFFFFFFFF
    def round_(acc, inp):
        acc = (acc + inp * P2) & 0xFFFFFFFF
        acc = rotl(acc, 13)
        acc = (acc * P1) & 0xFFFFFFFF
        return acc
    def merge_round(acc, val):
        return ((acc ^ round_(0, val)) * P1 + P5) & 0xFFFFFFFF
    length = len(data)
    if length >= 16:
        v1 = (P1 + seed) & 0xFFFFFFFF
        v2 = (P2 + seed) & 0xFFFFFFFF
        v3 = (seed) & 0xFFFFFFFF
        v4 = (P4 + seed) & 0xFFFFFFFF
        i = 0
        while i + 16 <= length:
            v1 = round_(v1, struct.unpack_from("<I", data, i)[0]); i += 4
            v2 = round_(v2, struct.unpack_from("<I", data, i)[0]); i += 4
            v3 = round_(v3, struct.unpack_from("<I", data, i)[0]); i += 4
            v4 = round_(v4, struct.unpack_from("<I", data, i)[0]); i += 4
        h = (rotl(v1, 1) + rotl(v2, 7) + rotl(v3, 12) + rotl(v4, 18)) & 0xFFFFFFFF
        h = merge_round(h, v1)
        h = merge_round(h, v2)
        h = merge_round(h, v3)
        h = merge_round(h, v4)
    else:
        h = (P5 + seed + length) & 0xFFFFFFFF
    i = 0
    while i + 4 <= length:
        h = (h + struct.unpack_from("<I", data, i)[0] * P3) & 0xFFFFFFFF
        h = rotl(h, 17) * P4 & 0xFFFFFFFF
        i += 4
    while i < length:
        h = (h + data[i] * P5) & 0xFFFFFFFF
        h = rotl(h, 11) * P1 & 0xFFFFFFFF
        i += 1
    h ^= h >> 15
    h = (h * P2) & 0xFFFFFFFF
    h ^= h >> 13
    h = (h * P3) & 0xFFFFFFFF
    h ^= h >> 16
    return h

CANDIDATES = {
    "crc32": h_crc32,
    "crc32_le_init0": h_crc32_low,
    "crc32_be": h_crc32_be,
    "crc32_be_init0": h_crc32_be_noinit,
    "crc32c": h_crc32c,
    "crc32c_init0": h_crc32c_noxor,
    "crc32_upper": h_crc32_upper,
    "crc32_lower": h_crc32_lower,
    "crc32_utf16le": h_crc32_utf16le,
    "crc32_utf16be": h_crc32_utf16be,
    "fnv1": h_fnv1,
    "fnv1a": h_fnv1a,
    "fnv1a_upper": h_fnv1a_upper,
    "fnv1a_lower": h_fnv1a_lower,
    "fnv1a_utf16le": h_fnv1a_utf16le,
    "fnv1a_utf16be": h_fnv1a_utf16be,
    "djb2": h_djb2,
    "djb2_seed0": h_lo,
    "djb2_upper": h_djb2_upper,
    "djb2_lower": h_djb2_lower,
    "djb2_utf16le": h_djb2_utf16le,
    "djb2_xor": h_djb2_xor,
    "sdbm": h_sdbm,
    "sdbm_upper": h_sdbm_upper,
    "jenkins_oaat": h_jenkins_oaat,
    "jenkins_upper": h_jenkins_upper,
    "jenkins_lower": h_jenkins_lower,
    "java_hashcode": h_java_hashcode,
    "java_hashcode_upper": h_java_hashcode_upper,
    "java_hashcode_lower": h_java_hashcode_lower,
    "java_hashcode_bytes": h_java_hashcode_bytes,
    "murmur3": h_murmur3_x86_32,
    "murmur3_seed1": h_murmur3_seed1,
    "murmur3_upper": h_murmur3_x86_32_upper,
    "murmur3_lower": h_murmur3_x86_32_lower,
    "murmur3_utf16le": h_murmur3_utf16le,
    "murmur2": h_murmur2,
    "elf": h_elf,
    "pjw": h_pjw,
    "bkdr131": lambda s: h_bkdr(s, 131),
    "bkdr13131": lambda s: h_bkdr(s, 13131),
    "sum32": h_sum32,
    "xorfold4": h_xorfold,
    "adler32": h_adler32,
    "md5_low": h_md5_low,
    "sha1_low": h_sha1_low,
    "sha256_low": h_sha256_low,
    "fnv1a_64_low": h_fnv1a_64_low,
    "js": h_js,
    "dek": h_dek,
    "bp": h_bp,
    "rs": h_rs,
    "ap": h_ap,
    "xxh32": h_xxh32,
    "rot_sum": h_rot_sum,
    "first4": h_first4,
    "last4": h_last4,
}

def main():
    pairs = load_pairs()
    print(f"loaded {len(pairs)} known pairs", file=sys.stderr)
    # filter out empty strings
    pairs = [(h, t) for h, t in pairs if t]
    print(f"non-empty: {len(pairs)}", file=sys.stderr)

    results = []
    for name, fn in CANDIDATES.items():
        try:
            hits = sum(1 for h, t in pairs if fn(t) == h)
            rate = hits / len(pairs)
            if rate > 0:
                results.append((rate, name, hits))
        except Exception as e:
            pass
    results.sort(reverse=True)
    print(f"{'function':<24} {'hits':>8} {'rate':>8}")
    for rate, name, hits in results[:20]:
        print(f"{name:<24} {hits:>8} {rate:>8.4%}")
    if not results:
        print("no candidate matched even a single pair")

if __name__ == "__main__":
    main()
