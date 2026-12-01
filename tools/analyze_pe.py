#!/usr/bin/env python3
"""Reproducible static triage of the Windows RA3 binaries (PE32/x86).

Records the facts needed to plan a native reimplementation: architecture,
sections, DLL imports, entry point and selected strings. No code execution.
"""

import argparse
import hashlib
import json
from pathlib import Path

import pefile

MACHINE_NAMES = {
    0x014c: "x86",
    0x0200: "IA64",
    0x8664: "x86-64",
    0xaa64: "ARM64",
}

KEYWORDS = (
    b"Direct3D", b"d3d9", b"D3DX", b"wine", b"Wine", b"DirectSound",
    b"DSOUND", b"CreateWindow", b"MessageBox", b"ra3", b"Sage", b"BIG4",
    b"WorldBuilder", b"Mod", b"Map", b"render", b"Render",
)


def ascii_strings(data, min_len=6):
    out = []
    cur = bytearray()
    for byte in data:
        if 32 <= byte < 127:
            cur.append(byte)
        else:
            if len(cur) >= min_len:
                out.append(cur.decode("ascii"))
            cur.clear()
    return out


def triage(path):
    path = Path(path)
    raw = path.read_bytes()
    pe = pefile.PE(data=raw, fast_load=False)
    machine = pe.FILE_HEADER.Machine
    sections = []
    for s in pe.sections:
        sections.append({
            "name": s.Name.decode("ascii", errors="replace").rstrip("\0"),
            "virtual_address": hex(s.VirtualAddress),
            "virtual_size": s.Misc_VirtualSize,
            "raw_size": s.SizeOfRawData,
            "characteristics": hex(s.Characteristics),
        })
    imports = {}
    if hasattr(pe, "DIRECTORY_ENTRY_IMPORT"):
        for entry in pe.DIRECTORY_ENTRY_IMPORT:
            dll = entry.dll.decode("ascii", errors="replace")
            funcs = [imp.name.decode("ascii", errors="replace") if imp.name
                     else f"ordinal_{imp.ordinal}" for imp in entry.imports]
            imports[dll] = funcs
    exports = []
    if hasattr(pe, "DIRECTORY_ENTRY_EXPORT"):
        exports = [e.name.decode("ascii", errors="replace") for e in
                   pe.DIRECTORY_ENTRY_EXPORT.symbols if e.name]
    strings = [s for s in ascii_strings(raw)
               if any(k.decode("ascii") in s for k in KEYWORDS)]
    return {
        "path": str(path),
        "sha256": hashlib.sha256(raw).hexdigest(),
        "size": len(raw),
        "machine": MACHINE_NAMES.get(machine, hex(machine)),
        "entry_point_rva": hex(pe.OPTIONAL_HEADER.AddressOfEntryPoint),
        "image_base": hex(pe.OPTIONAL_HEADER.ImageBase),
        "subsystem": pe.OPTIONAL_HEADER.Subsystem,
        "sections": sections,
        "import_count": sum(len(v) for v in imports.values()),
        "imports": imports,
        "export_count": len(exports),
        "exports_sample": exports[:40],
        "keyword_strings_count": len(strings),
        "keyword_strings_sample": strings[:60],
    }


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("binary")
    ap.add_argument("--out", help="write JSON to this file")
    args = ap.parse_args()
    result = triage(args.binary)
    text = json.dumps(result, ensure_ascii=False, indent=2)
    if args.out:
        out = Path(args.out)
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(text, encoding="utf-8")
        print(f"wrote {out}")
    else:
        print(text)


if __name__ == "__main__":
    main()
