#!/usr/bin/env python3
"""Filter hash candidates: loop window contains imul (multiply-based hash).
Dump full disassembly of each for manual algorithm identification."""
from capstone import Cs, CS_ARCH_X86, CS_MODE_32, CS_OP_IMM

GAME = r"D:\Command and Conquer Red Alert 3\Data\ra3_1.12.game"
data = open(GAME, "rb").read()
md = Cs(CS_ARCH_X86, CS_MODE_32)
md.detail = True
md.skipdata = True

text0, text1 = 0x1000, 0x7c6000
insns = []
for insn in md.disasm(data[text0:text1], text0):
    insns.append(insn)

LOAD_OPS = ("movzx", "movsx")
cands = []
for i, ins in enumerate(insns):
    if not ins.mnemonic.startswith(LOAD_OPS):
        continue
    window = insns[i:i+60]
    has_back_jump = False
    has_imul = False
    for j, w in enumerate(window):
        if w.mnemonic.startswith("j") and j > 5:
            try:
                tgt = int(w.op_str.split()[0], 16)
                if tgt <= ins.address:
                    has_back_jump = True
            except Exception:
                pass
        if w.mnemonic == "imul":
            has_imul = True
    if has_back_jump and has_imul:
        start = ins.address
        for k in range(i - 1, max(0, i - 200), -1):
            if insns[k].mnemonic in ("ret", "int3"):
                start = insns[k + 1].address
                break
        cands.append(start)

cands = sorted(set(cands))
print(f"multiply-hash candidates: {len(cands)}")
for start in cands:
    # find end: next ret after start
    end = start
    for ins in insns:
        if ins.address >= start and ins.mnemonic == "ret":
            end = ins.address
            break
    size = end - start + 1
    if size > 400:
        continue
    print(f"\n=== func {start:#x} size={size} ===")
    for ins in insns:
        if start <= ins.address <= end:
            print(f"  {ins.address:#08x}  {ins.mnemonic} {ins.op_str}")
