#!/usr/bin/env python3
"""Scan ALL of .text for imul immediates (skipdata mode) + mov-imm32 constants
near string loops. Previous scan died at first undecodable byte."""
from collections import Counter
from capstone import Cs, CS_ARCH_X86, CS_MODE_32, CS_OP_IMM, CS_OP_REG, CS_OP_MEM

GAME = r"D:\Command and Conquer Red Alert 3\Data\ra3_1.12.game"
data = open(GAME, "rb").read()
md = Cs(CS_ARCH_X86, CS_MODE_32)
md.detail = True
md.skipdata = True

text0, text1 = 0x1000, 0x7c6000
imul_consts = Counter()
mov_consts = Counter()
imul_3op = 0
for insn in md.disasm(data[text0:text1], text0):
    if insn.mnemonic == "imul" and len(insn.operands) == 3:
        imul_3op += 1
        for op in insn.operands:
            if op.type == CS_OP_IMM:
                c = op.imm & 0xFFFFFFFF
                if c not in (0, 1, 0xFFFFFFFF):
                    imul_consts[c] += 1
    elif insn.mnemonic == "mov" and len(insn.operands) == 2:
        if insn.operands[0].type == CS_OP_REG and insn.operands[1].type == CS_OP_IMM:
            c = insn.operands[1].imm & 0xFFFFFFFF
            if c not in (0, 1, 0xFFFFFFFF) and insn.operands[0].reg != 41:  # not ebp-ish
                mov_consts[c] += 1

print(f"imul 3-op total: {imul_3op}")
print(f"distinct imul immediates: {len(imul_consts)}")
for c, n in imul_consts.most_common(30):
    print(f"  imul {c:#010x} x{n}")
KNOWN = {0x01000193: "FNV", 33: "djb2", 31: "java", 65599: "sdbm",
         0x9E3779B9: "golden", 0x5BD1E995: "murmur", 0x1B873593: "murmur-seed",
         0xCC9E2D51: "murmur2", 0x85EBCA6B: "fmix", 0xC2B2AE35: "fmix2"}
print("known constants:")
for c, n in imul_consts.most_common():
    if c in KNOWN:
        print(f"  {c:#010x} ({KNOWN[c]}) x{n}")

# hash-ish mov constants: 0x10000..0x1000003 range, 31/33, primes
print("\nhash-range mov constants (0x20..0x1000100):")
for c, n in sorted(mov_consts.items()):
    if 0x20 <= c <= 0x1000100 and n >= 3:
        print(f"  mov {c:#010x} x{n}")

with open("imul_consts.txt", "w") as f:
    for c, n in imul_consts.most_common():
        f.write(f"{c:#x} {n}\n")
print(f"\nsaved {len(imul_consts)} constants")
