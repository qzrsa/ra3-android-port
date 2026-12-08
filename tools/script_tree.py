#!/usr/bin/env python3
"""Parse PlayerScriptsList into groups (ScriptGroup) and scripts (Script).

The chunk-type indices are name-table indices, so they differ per map - cannes
has ScriptList 73 / ScriptGroup 74 / Script 75, s01 has 70 / 84 / 71, a custom
map 43 / 53 / 44. Reading the table first is what makes this generic.

Framing, read off cannes' 163924-byte payload and then checked on every node:

  PlayerScriptsList payload
    repeat: [u32 ScriptList][u16 ver=1][u32 size][tree]
  node
    [u32 ScriptGroup|Script][u16 ver][u32 size][u16 nameLen][ascii name][body]
    body = [u16 numChildren][children...][tail]

`size` counts nameLen+name+body, so a node spans 10+size bytes from its own
start. Verified by walking to EOF: cannes 311 nodes / 163924 bytes, s01 494 /
235599, a custom map 92 / 37184 - no leftover bytes on any of them.

usage: script_tree.py <map> [--csv out.csv] [-v]
"""
import argparse
import csv
import os
import struct
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from map_chunks import load_inner

# cannes' indices, used only as a fallback when no name table is supplied.
GROUP, SCRIPT = 74, 75


def chunks(d):
    """[u16 assetIndex][u16 version][u32 dataSize][payload] until EOF."""
    nnames, = struct.unpack_from("<I", d, 0)
    names = {}
    pos = 4
    for i in range(nnames, 0, -1):
        nlen = d[pos]
        names[i] = d[pos + 1:pos + 1 + nlen].decode("ascii", "replace")
        pos = pos + 1 + nlen + 4
    out = []
    while pos + 10 <= len(d):
        aidx, ver, size = struct.unpack_from("<HII", d, pos)
        out.append((names.get(aidx, "?%d" % aidx), ver, size,
                    d[pos + 10:pos + 10 + size]))
        pos += 10 + size
    return out


def payload_of(path, want="PlayerScriptsList"):
    for name, ver, size, payload in chunks(load_inner(path)):
        if name == want:
            return payload
    raise SystemExit("chunk %s not found" % want)


def hexdump(b, n=256, base=0):
    for i in range(0, min(n, len(b)), 16):
        row = b[i:i + 16]
        print("  %06x  %-47s  %s"
              % (base + i, " ".join("%02x" % c for c in row),
                 "".join(chr(c) if 32 <= c < 127 else "." for c in row)))


def read_names(d):
    """assetIndex -> name, straight out of the map's CkMp name table."""
    n, = struct.unpack_from("<I", d, 0)
    pos = 4
    names = {}
    for i in range(n, 0, -1):
        ln = d[pos]
        nm = d[pos + 1:pos + 1 + ln].decode("ascii", "replace")
        idx, = struct.unpack_from("<I", d, pos + 1 + ln)
        names[idx] = nm
        pos = pos + 1 + ln + 4
    return names


def script_ids(names):
    """The chunk-type indices are name-table indices, so they move per map."""
    inv = {}
    for k, v in names.items():
        inv.setdefault(v, k)
    return {
        "list": inv.get("ScriptList"),
        "group": inv.get("ScriptGroup"),
        "script": inv.get("Script"),
        "action": inv.get("ScriptAction"),
        "actionFalse": inv.get("ScriptActionFalse"),
    }


def header_at(d, o, ids=None):
    """Return (idx, size, nameLen, name) when a header really starts at o."""
    if o + 12 > len(d):
        return None
    idx, = struct.unpack_from("<I", d, o)
    ok = (idx == GROUP or idx == SCRIPT) if ids is None else (
        idx == ids["group"] or idx == ids["script"])
    if not ok:
        return None
    ver, = struct.unpack_from("<H", d, o + 4)
    if ver > 8:
        return None
    size, = struct.unpack_from("<I", d, o + 6)
    nlen, = struct.unpack_from("<H", d, o + 10)
    if not (2 <= nlen <= 80) or o + 12 + nlen > len(d):
        return None
    raw = d[o + 12:o + 12 + nlen]
    if not all(32 <= c < 127 for c in raw):
        return None
    if not (65 <= raw[0] <= 90 or 97 <= raw[0] <= 122):
        return None
    if size < 12 + nlen:
        return None
    return idx, size, nlen, raw.decode()


def parse(d, pos, limit, depth=0, out=None, stats=None, ids=None):
    nodes = []
    while pos + 12 <= limit:
        h = header_at(d, pos, ids)
        if h is None:
            break
        idx, size, nlen, name = h
        body = pos + 12 + nlen
        end = pos + 10 + size
        if end > limit:
            end = limit
        # size sometimes omits the 10-byte prefix: re-anchor on the real next
        # header if the straight jump does not land on one.
        if (end < limit and header_at(d, end, ids) is None
                and header_at(d, end + 10, ids)):
            end += 10
            stats["resized"] += 1
        kids, consumed = parse(d, body + 2, end, depth + 1, out, stats, ids)
        tail = end - consumed
        node = {"idx": idx, "name": name, "depth": depth,
                "start": pos, "end": end, "kids": kids, "tail": tail}
        nodes.append(node)
        if out is not None:
            out.append(node)
        pos = end
    return nodes, pos


def read_map(path):
    """(payload, names, ids, players, flat, consumed, stats)."""
    inner = load_inner(path)
    names = read_names(inner)
    ids = script_ids(names)
    d = None
    for nm, ver, size, payload in chunks(inner):
        if nm == "PlayerScriptsList":
            d = payload
            break
    if d is None:
        raise SystemExit("no PlayerScriptsList chunk")
    flat = []
    stats = {"resized": 0}
    players = []
    pos = 0
    while pos + 10 <= len(d):
        idx, ver, size = struct.unpack_from("<IHI", d, pos)
        if idx != ids["list"]:
            break
        roots, _ = parse(d, pos + 10, min(pos + 10 + size, len(d)), 0, flat,
                         stats, ids)
        players.append((pos, size, roots))
        pos = pos + 10 + size
    return d, names, ids, players, flat, pos, stats


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("map")
    ap.add_argument("--csv")
    ap.add_argument("-v", action="store_true")
    args = ap.parse_args()
    d, names, ids, players, flat, pos, stats = read_map(args.map)
    print("type ids: %s" % ids)
    print("players: %d, nodes: %d, consumed %d/%d bytes, resized %d"
          % (len(players), len(flat), pos, len(d), stats["resized"]))
    ng = sum(1 for n in flat if n["idx"] == ids["group"])
    ns = sum(1 for n in flat if n["idx"] == ids["script"])
    print("groups: %d, scripts: %d" % (ng, ns))
    print("player tree sizes: %s" % [p[1] for p in players])

    for i, (off, size, roots) in enumerate(players):
        print("\n=== player %d @0x%x size=%d: %d top-level groups ==="
              % (i, off, size, len(roots)))
        for r in roots:
            print("  %-40s %d children" % (r["name"], len(r["kids"])))

    if args.v:
        def walk(nodes, depth=1):
            for n in nodes:
                print("%s%s%s  [%d..%d, tail %d]"
                      % ("  " * depth,
                         "" if n["idx"] == ids["group"] else "- ",
                         n["name"], n["start"], n["end"], n["tail"]))
                walk(n["kids"], depth + 1)
        for i, (off, size, roots) in enumerate(players):
            print("\n--- player %d detail ---" % i)
            walk(roots)

    if args.csv:
        with open(args.csv, "w", newline="", encoding="utf-8") as f:
            w = csv.writer(f)
            w.writerow(["kind", "depth", "name", "start", "end", "tail"])
            for n in flat:
                w.writerow(["group" if n["idx"] == ids["group"] else "script",
                            n["depth"], n["name"], n["start"], n["end"],
                            n["tail"]])
        print("wrote %s (%d rows)" % (args.csv, len(flat)))


if __name__ == "__main__":
    main()
