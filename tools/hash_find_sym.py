#!/usr/bin/env python3
"""Find mangled CalculateHashValue / Hash symbols and the RTTI type descriptor
for EAStringC, then locate code that hashes strings (imul/xor loops)."""
import struct
from capstone import Cs, CS_ARCH_X86, CS_MODE_32

GAME = r"D:\Command and Conquer Red Alert 3\Data\ra3_1.12.game"
data = open(GAME, "rb").read()

# 1. find all mangled symbols containing Hash
import re
pat = re.compile(rb"\?\?\$?[0-9A-Z@$*]+[A-Za-z]*Hash[A-Za-z0-9_]*@@?[A-Z0-9@]*")
seen = set()
for m in pat.finditer(data):
    s = m.group()
    if s not in seen:
        seen.add(s)
        print(f"{m.start():#08x}  {s.decode('latin1')}")

print("\n--- CalculateHashValue mangled ---")
pat2 = re.compile(rb"CalculateHashValue[A-Za-z0-9_@?$]*")
for m in pat2.finditer(data):
    # get context
    lo = max(0, m.start()-24)
    print(f"{m.start():#08x}  ...{data[lo:m.end()+16]!r}")

print("\n--- RTTI type descriptor '.?AVEAStringC@@' ---")
idx = 0
while True:
    idx = data.find(b".?AVEAStringC@@", idx)
    if idx < 0:
        break
    print(f"type desc name @ {idx:#x}")
    idx += 1

print("\n--- RTTI class hierarchy descriptors referencing EAStringC ---")
# RTTIClassHierarchyDescriptor: signature(0), offset(4), count(8), array ptr(12)
# BaseClassDescriptor: type desc ptr, offset, flags/size...
# Simpler: find pointers to the type descriptor in .rdata
# First find the type descriptor address: name is at +C in TD; TD starts where?
# Search for the sequence: [4 bytes self-ptr][0][...] then ".?AVEAStringC@@"
for m in re.finditer(rb"\.\\\?AVEAStringC@@", data):
    name_off = m.start()
    # TD header: 8/12 bytes before name
    cand = name_off - 12
    # type descriptor self pointer == address of TD start
    self_ptr = struct.unpack_from("<I", data, cand)[0]
    td_va_guess = None
    # sections: .rdata va=0x7c7000 raw=0x7c7000 (identity mapping!)
    # so file offset == VA in this binary for .rdata
    print(f"name@{name_off:#x} TD start candidate @{cand:#x} selfptr={self_ptr:#x}")
