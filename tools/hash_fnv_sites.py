#!/usr/bin/env python3
"""Disassemble context around every imul 0x01000193 (FNV) site to find the
string-hash loop: shape is [string ptr in] -> loop(movzx byte/word, xor, imul)
-> [hash out]. Print each site's 40 surrounding instructions."""
from capstone import Cs, CS_ARCH_X86, CS_MODE_32, CS_OP_IMM

GAME = r"D:\Command and Conquer Red Alert 3\Data\ra3_1.12.game"
data = open(GAME, "rb").read()
md = Cs(CS_ARCH_X86, CS_MODE_32)
md.detail = True
md.skipdata = True

text0, text1 = 0x1000, 0x7c6000
sites = []
buf = data[text0:text1]
for insn in md.disasm(buf, text0):
    if insn.mnemonic == "imul" and len(insn.operands) == 3:
        for op in insn.operands:
            if op.type == CS_OP_IMM and (op.imm & 0xFFFFFFFF) == 0x01000193:
                sites.append(insn.address)
print(f"FNV sites: {len(sites)}")

for addr in sites:
    # disassemble 500 bytes before and 300 after
    start = max(text0, addr - 500)
    insns = list(md.disasm(data[start:addr + 300], start))
    # find index of our imul
    target = None
    for i, ins in enumerate(insns):
        if ins.address == addr:
            target = i
            break
    if target is None:
        continue
    ctx = insns[max(0, target - 25):target + 20]
    # heuristics: string-hash loop has movzx/movsxd byte or word load + xor + imul + loop
    has_movzx = any(i.mnemonic.startswith("movzx") or i.mnemonic.startswith("movsx") for i in ctx)
    has_xor = any(i.mnemonic == "xor" for i in ctx)
    has_loop = any(i.mnemonic.startswith("j") for i in ctx)
    score = has_movzx + has_xor + has_loop
    if score >= 2:
        print(f"\n--- {addr:#x} (movzx={has_movzx} xor={has_xor} loop={has_loop}) ---")
        for ins in ctx:
            print(f"  {ins.address:#08x}  {ins.mnemonic} {ins.op_str}")
