#!/usr/bin/env python3
"""Walk MSVC RTTI to find EAStringC vtable, then disassemble hash-like methods."""
import struct
from capstone import Cs, CS_ARCH_X86, CS_MODE_32

GAME = r"D:\Command and Conquer Red Alert 3\Data\ra3_1.12.game"
data = open(GAME, "rb").read()
# sections (from earlier): .text va=0x1000 raw=0x1000; .rdata va=0x7c7000 raw=0x7c7000
# .data va=0x8ab000 raw=0x8ab000  -> file offset == VA for all (identity mapping)
def off(va):
    return va  # identity for this binary

md = Cs(CS_ARCH_X86, CS_MODE_32)
md.detail = False

# 1. type descriptor: name ".?AVEAStringC@@" preceded by [self ptr][0]
name = b".?AVEAStringC@@"
idx = 0
tds = []
while True:
    idx = data.find(name, idx)
    if idx < 0:
        break
    td_start = idx - 12  # x86: vfptr(4) + spare(4) + name
    if td_start < 0:
        continue
    self_ptr = struct.unpack_from("<I", data, td_start)[0]
    spare = struct.unpack_from("<I", data, td_start + 4)[0]
    if self_ptr == td_start and spare == 0:
        tds.append(td_start)
        print(f"type descriptor @ {td_start:#x} (self_ptr ok)")
    idx += 1

if not tds:
    print("no TD found; searching pointers to name instead")
    # find any 4-byte value equal to (idx-12) pattern
    name_off = data.find(name)
    td_guess = name_off - 12
    for probe in range(td_guess - 64, td_guess + 64):
        v = struct.unpack_from("<I", data, probe)[0]
        if v == probe:  # self-referential
            print(f"self-ref TD @ {probe:#x}")
            tds.append(probe)

# 2. RTTICompleteObjectLocator: [signature=1][offset][cdOffset][type desc ptr][self]
#    search .rdata/.data for pointers to our TD
td_ptrs = []
for td in tds:
    # scan data-ish regions for the TD address
    for region in [(0x7c7000, 0x8ab000), (0x8ab000, 0x931000)]:
        va0, va1 = region
        for va in range(va0, va1, 4):
            v = struct.unpack_from("<I", data, va)[0]
            if v == td:
                td_ptrs.append(va)
                print(f"pointer to TD {td:#x} found @ {va:#x}")
print(f"col loc candidates: {len(td_ptrs)}")

# 3. From COL, the vtable is right before it: vtable[-1] = COL addr, vtable[0..] = methods
for col in td_ptrs[:20]:
    # COL layout x86: sig(4) offset(4) cdOff(4) tdPtr(4) self(4) -> 20 bytes
    sig, off_, cdo, tdp, self_ = struct.unpack_from("<IIIII", data, col)
    if sig != 1:
        print(f"{col:#x}: sig={sig} (skip)")
        continue
    print(f"\nCOL @ {col:#x}: td={tdp:#x} self={self_:#x}")
    # vtable starts at col (vtable[-1] slot holds COL)
    # dump first 40 method pointers
    for i in range(40):
        m = struct.unpack_from("<I", data, col + 4 * i)[0]
        if 0x1000 <= m < 0x7c6000 + 0x1000:
            pass
        print(f"  vtable[{i}] @ {col+4*i:#x} -> {m:#x}")
