#!/usr/bin/env python3
"""Scan .text for imul-with-immediate inside string-processing loops.

A polynomial hash h = h*M + c compiles to:  imul eax, eax, M  (or mov+imul).
Collect every distinct 32-bit immediate used with imul in .text, then test
each as multiplier M in families 1/3 over all string encodings. Also collect
xor-with-register patterns for FNV-style.
"""
import re
import struct
from collections import Counter
from capstone import Cs, CS_ARCH_X86, CS_MODE_32

GAME = r"D:\Command and Conquer Red Alert 3\Data\ra3_1.12.game"
data = open(GAME, "rb").read()
md = Cs(CS_ARCH_X86, CS_MODE_32)
md.detail = True

text0, text1 = 0x1000, 0x7c6000
imul_consts = Counter()
imul_sites = []
for insn in md.disasm(data[text0:text1], text0):
    if insn.mnemonic == "imul" and len(insn.operands) == 3:
        op = insn.operands[2]
        if op.type == 1:  # X86_OP_IMM
            c = op.imm & 0xFFFFFFFF
            if c not in (0, 1, 0xFFFFFFFF):
                imul_consts[c] += 1
                imul_sites.append((insn.address, c))

print(f"distinct imul immediates: {len(imul_consts)}")
for c, n in imul_consts.most_common(40):
    print(f"  {c:#010x}  x{n}")

# common hash multipliers for reference
KNOWN = {0x01000193: "FNV", 33: "djb2", 31: "java", 65599: "sdbm",
         0x9E3779B9: "golden", 0x5BD1E995: "murmur", 0x1B873593: "murmur-seed",
         0xCC9E2D51: "murmur2", 0x85EBCA6B: "fmix", 0xC2B2AE35: "fmix2",
         0x21F0AAAD: "splitmix", 0x735A2D97: "splitmix2", 0xED5AD4BB: "xorshift*"}
print("\nknown-hash constants present:")
for c, n in imul_consts.most_common():
    if c in KNOWN:
        print(f"  {c:#010x} ({KNOWN[c]}) x{n}")

# save all constants for the next stage
with open("imul_consts.txt", "w") as f:
    for c, n in imul_consts.most_common():
        f.write(f"{c:#010x} {n}\n")
print(f"\nsaved {len(imul_consts)} constants to imul_consts.txt")
