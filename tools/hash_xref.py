#!/usr/bin/env python3
"""Find code xrefs to the mangled-name string '?CalculateHashValue@EAStringC@@'
at VA 0x8a558c. Also dump the name table region around it to understand what
table it belongs to (function-name registry? RTTI? script binding?)."""
import struct
from capstone import Cs, CS_ARCH_X86, CS_MODE_32

GAME = r"D:\Command and Conquer Red Alert 3\Data\ra3_1.12.game"
data = open(GAME, "rb").read()
md = Cs(CS_ARCH_X86, CS_MODE_32)

NAME_VA = 0x8a558c
name_bytes = struct.pack("<I", NAME_VA)

# scan .text for the address constant
text0, text1 = 0x1000, 0x7c6000
hits = []
for va in range(text0, text1, 1):
    if data[va:va+4] == name_bytes:
        hits.append(va)
print(f"raw address hits in .text: {len(hits)}")
for h in hits[:20]:
    print(f"  {h:#x}")

# also scan .data/.rdata for pointer tables
for va in range(0x7c7000, 0x931000, 4):
    if data[va:va+4] == name_bytes:
        print(f"ptr in data @ {va:#x}")

# dump the name-table region: what other names live near 0x8a558c?
print("\n--- names near 0x8a558c ---")
lo, hi = 0x8a5500, 0x8a5700
strs = []
cur = lo
while cur < hi:
    end = data.find(b"\0", cur)
    if end < 0 or end > hi:
        break
    s = data[cur:end]
    if 4 < len(s) < 90 and all(32 <= b < 127 for b in s):
        strs.append((cur, s.decode("latin1")))
    cur = end + 1
for off, s in strs:
    print(f"  {off:#x}  {s}")
