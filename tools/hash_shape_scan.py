#!/usr/bin/env python3
"""Find ALL string-hash-shaped functions: byte/wchar load loop + accumulator
update (add/xor/imul/rol/adc) + ret. Disassemble each candidate fully so we
can identify the exact algorithm (including non-FNV constants)."""
from capstone import Cs, CS_ARCH_X86, CS_MODE_32, CS_OP_IMM, CS_OP_REG, CS_OP_MEM
from collections import defaultdict

GAME = r"D:\Command and Conquer Red Alert 3\Data\ra3_1.12.game"
data = open(GAME, "rb").read()
md = Cs(CS_ARCH_X86, CS_MODE_32)
md.detail = True
md.skipdata = True

text0, text1 = 0x1000, 0x7c6000
insns = []
for insn in md.disasm(data[text0:text1], text0):
    insns.append(insn)
print(f"decoded {len(insns)} instructions")

# functions: start at 'push'/'sub esp' after int3 padding or ret; simple heuristic:
# scan for ret boundaries, then analyze each function body for hash shape
# simpler: find all movzx byte/word loads; look at surrounding +-40 insns for
# loop back-edge + accumulator op
LOAD_OPS = ("movzx", "movsx")
ACC_OPS = ("add", "xor", "imul", "rol", "ror", "adc", "sub")

cands = []
for i, ins in enumerate(insns):
    if ins.mnemonic.startswith(LOAD_OPS):
        # look ahead up to 60 insns for a backward jump + acc op
        window = insns[i:i+60]
        has_back_jump = False
        acc_ops = []
        for j, w in enumerate(window):
            if w.mnemonic.startswith("j") and j > 5:
                try:
                    tgt = int(w.op_str.split()[0], 16)
                    if tgt <= ins.address:
                        has_back_jump = True
                except Exception:
                    pass
            if w.mnemonic in ACC_OPS and w.operands and w.operands[0].type == CS_OP_REG:
                acc_ops.append(w.mnemonic)
        if has_back_jump and acc_ops:
            # find function start: walk back to previous ret/int3
            start = ins.address
            for k in range(i - 1, max(0, i - 200), -1):
                if insns[k].mnemonic == "ret" or insns[k].mnemonic == "int3":
                    start = insns[k + 1].address
                    break
            cands.append((start, ins.address, acc_ops))

# dedupe by function start
seen = set()
uniq = []
for start, load, acc in cands:
    if start in seen:
        continue
    seen.add(start)
    uniq.append((start, load, acc))
print(f"candidate hash-shaped functions: {len(uniq)}")
for start, load, acc in uniq:
    print(f"  func @ {start:#x} (loop load @ {load:#x}) acc={acc}")
