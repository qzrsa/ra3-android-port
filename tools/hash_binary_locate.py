#!/usr/bin/env python3
"""Locate the SAGE string hash function inside ra3_1.12.game via RTTI + vtable walk.

Strategy:
  1. Parse PE sections, find RTTI type descriptors for class EAStringC (and friends).
  2. From the type descriptor, walk the class hierarchy graph to find the vtable.
  3. Dump vtable method pointers, disassemble candidates that look hash-like
     (short loops over a string pointer with imul/xor).
  4. Cross-check candidates against known (string -> hash) pairs.
"""
import struct
import sys
from capstone import Cs, CS_ARCH_X86, CS_MODE_64, CS_MODE_32

GAME = r"D:\Command and Conquer Red Alert 3\Data\ra3_1.12.game"

def load_pe(path):
    data = open(path, "rb").read()
    # PE header
    e_lfanew = struct.unpack_from("<I", data, 0x3C)[0]
    assert data[e_lfanew:e_lfanew+4] == b"PE\0\0", "not PE"
    machine, nsec = struct.unpack_from("<HH", data, e_lfanew+4)
    opt_size = struct.unpack_from("<H", data, e_lfanew+20)[0]
    # optional header magic
    magic = struct.unpack_from("<H", data, e_lfanew+24)[0]
    if magic == 0x10B:  # PE32
        img_base = struct.unpack_from("<I", data, e_lfanew+28)[0]
        is64 = False
    elif magic == 0x20B:  # PE32+
        img_base = struct.unpack_from("<Q", data, e_lfanew+24+8)[0]
        is64 = True
    else:
        raise ValueError(f"unknown magic {magic:#x}")
    sec_off = e_lfanew + 24 + opt_size
    sections = []
    for i in range(nsec):
        o = sec_off + 40*i
        name = data[o:o+8].rstrip(b"\0").decode("latin1")
        vsize, vaddr, rawsize, rawptr = struct.unpack_from("<IIII", data, o+8)
        sections.append((name, vaddr, vsize, rawptr, rawsize))
    return data, img_base, is64, sections

def rva_to_off(sections, rva):
    for name, vaddr, vsize, rawptr, rawsize in sections:
        if vaddr <= rva < vaddr + max(vsize, rawsize):
            return rawptr + (rva - vaddr)
    return None

def read_cstr(data, off):
    end = data.index(b"\0", off)
    return data[off:end].decode("latin1")

def main():
    data, img_base, is64, sections = load_pe(GAME)
    mode = CS_MODE_64 if is64 else CS_MODE_32
    md = Cs(CS_ARCH_X86, mode)
    print(f"imagebase={img_base:#x} is64={is64} sections={len(sections)}")
    for s in sections:
        print(f"  {s[0]:<8} va={s[1]:#x} vsize={s[2]:#x} raw={s[3]:#x}")

    # find RTTI type descriptor names: MSVC RTTI uses ".?AVEAStringC@@" style
    # type descriptor: [vfptr][spare][name bytes...]
    hits = []
    for name in [b"EAStringC", b"StringHash", b"StringTable", b"Hash"]:
        idx = 0
        while True:
            idx = data.find(name, idx)
            if idx < 0:
                break
            hits.append((name.decode(), idx))
            idx += 1
    print(f"\nstring hits: {len(hits)}")
    for n, off in hits[:30]:
        print(f"  {n} @ file off {off:#x}")

    # RTTI type descriptor layout (x86/x64): 
    #   +0: ptr to type descriptor (self)  -> actually the descriptor starts with vfptr (to TD copy)
    #   +8/+4: spare (0)
    #   +C/+8: name string (mangled, NUL-terminated)
    # The RTTICompleteObjectLocator references the type descriptor.
    # Simpler: find all ".?AV..." mangled names near our hits and dump context.
    for n, off in hits:
        if n in ("EAStringC",):
            # dump surrounding bytes
            lo = max(0, off-64)
            ctx = data[lo:off+128]
            print(f"\ncontext around EAStringC @{off:#x}:")
            # print as hex with ascii
            for i in range(0, len(ctx), 16):
                chunk = ctx[i:i+16]
                hexs = " ".join(f"{b:02x}" for b in chunk)
                asc = "".join(chr(b) if 32 <= b < 127 else "." for b in chunk)
                print(f"  {lo+i:#08x}  {hexs:<48}  {asc}")

if __name__ == "__main__":
    main()
