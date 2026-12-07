#!/usr/bin/env python3
"""Verify MissionObjectives chunk structure across several maps."""
import sys, struct, os, tempfile

sys.path.insert(0, "tools")
from big_tool import BigArchive
from map_chunks import load_inner
from scan_textures import refpack_expand


def load_inner2(path):
    raw = open(path, "rb").read()
    if raw[:2] == b"\x10\xfb":
        outer = refpack_expand(raw)
    elif raw[:4] == b"EAR\x00":
        outer = raw
    else:
        outer = refpack_expand(raw)
    if outer[:4] == b"EAR\x00":
        n, = struct.unpack_from("<I", outer, 4)
        inner = refpack_expand(outer[8:8 + n])
    else:
        inner = outer
    assert inner[:4] == b"CkMp", f"not CkMp: {inner[:8]}"
    return inner[4:]


def parse_objectives(inner):
    nnames, = struct.unpack_from("<I", inner, 0)
    pos = 4
    names = {}
    for i in range(nnames, 0, -1):
        ln = inner[pos]
        names[i] = inner[pos + 1:pos + 1 + ln].decode("ascii", "replace")
        pos += 1 + ln + 4
    out = None
    while pos + 10 <= len(inner):
        idx, ver, size = struct.unpack_from("<IHI", inner, pos)
        pos += 10
        if names.get(idx) == "MissionObjectives":
            out = (ver, inner[pos:pos + size])
        pos += size
    return out


def decode_objectives(ver, d):
    print(f"  v{ver}, {len(d)} bytes")
    count, = struct.unpack_from("<I", d, 0)
    print(f"  count={count}")
    pos = 4
    for r in range(count):
        def rstr():
            nonlocal pos
            ln, = struct.unpack_from("<H", d, pos)
            pos += 2
            s = d[pos:pos + ln].decode("ascii", "replace")
            pos += ln
            return s
        name = rstr()
        title = rstr()
        desc = rstr()
        tail = d[pos:pos + 5]
        print(f"  [{r}] name={name!r}")
        print(f"      title={title!r}")
        print(f"      desc={desc!r}")
        print(f"      tail(5)={tail.hex()}")
        pos += 5
    print(f"  consumed {pos}/{len(d)} {'OK' if pos == len(d) else 'MISMATCH'}")


for path in ("build/probe/cannes.map", "kb/lib_camp_restrictions.map"):
    print(f"=== {path} ===")
    inner = load_inner2(path)
    obj = parse_objectives(inner)
    if not obj:
        print("  no MissionObjectives chunk")
    else:
        decode_objectives(*obj)

for big in ("build/probe/s01.big", "build/probe/tutorial.big"):
    print(f"=== {big} ===")
    ar = BigArchive(big)
    for e in ar.entries:
        if e["name"].endswith(".map"):
            p = os.path.join(tempfile.gettempdir(), "m.map")
            open(p, "wb").write(ar.read_entry(e))
            inner = load_inner2(p)
            obj = parse_objectives(inner)
            if not obj:
                print(f"  {e['name']}: no MissionObjectives chunk")
            else:
                print(f"  {e['name']}:")
                decode_objectives(*obj)
