#!/usr/bin/env python3
"""Print every script of a map as readable conditions -> actions.

Condition and action blocks share one shape:

  block = [u32 Condition|OrCondition|ScriptAction|ScriptActionFalse]
          [u16 ver][u32 size][body]
  body  = [u32 ?][u8 ?=3][u8 typeIndex][u16 0][params...]

`typeIndex` at body+5 is the whole point: it indexes the map's name table, so
the action name comes straight out of the file (SET_FLAG, SET_TIMER,
NAMED_DELETE, ...) with no enum table to guess at. Checked on three maps -
every action run terminates exactly on the script end and all 2712 action type
bytes resolve to a real name, so a wrong offset would have shown up as
garbage rather than cricket scores of SET_FLAG.

The condition and action runs are *located* inside the script body rather than
assumed: the body opens with a comment and five flag bytes first, so the first
block that can be walked to the end is the real one.

usage: script_dump.py <map> [--player N] [--grep TEXT] [--csv out.csv]
"""
import argparse
import csv
import os
import struct
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import importlib.util

spec = importlib.util.spec_from_file_location("st", os.path.join(
    os.path.dirname(os.path.abspath(__file__)), "script_tree.py"))
st = importlib.util.module_from_spec(spec)
spec.loader.exec_module(st)


def blocks(d, pos, end, want):
    """Walk a run of [idx][ver][size] blocks that all belong to `want`."""
    out = []
    while pos + 10 <= end:
        idx, = struct.unpack_from("<I", d, pos)
        if idx not in want:
            return out, pos
        ver, = struct.unpack_from("<H", d, pos + 4)
        size, = struct.unpack_from("<I", d, pos + 6)
        if size < 8 or pos + 10 + size > end:
            return out, pos
        out.append((idx, pos, pos + 10, pos + 10 + size))
        pos = pos + 10 + size
    return out, pos


def type_name(d, body, names):
    if body + 6 > len(d):
        return None
    return names.get(d[body + 5])


def find_run(d, start, end, want):
    """Longest run of blocks among `want` starting anywhere in [start,end).

    Taking the run that reaches furthest is what rejects the false positives a
    plain index match would accept.
    """
    best = ([], start)
    for o in range(start, max(start, end - 10)):
        idx, = struct.unpack_from("<I", d, o)
        if idx not in want:
            continue
        out, fin = blocks(d, o, end, want)
        if out and fin > best[1]:
            best = (out, fin)
    return best


def describe(d, node, names, ids):
    """(condition names, [(action name, 'do'|'false')])."""
    start = node["end"] - node["tail"]
    cond_ids = {ids["cond"]}
    if ids["orCond"]:
        cond_ids.add(ids["orCond"])
    conds, after_c = find_run(d, start, node["end"], cond_ids)
    flat = []
    for idx, _, cb, ce in conds:
        if idx == ids["cond"]:
            flat.append(type_name(d, cb, names))
        else:
            inner, _ = blocks(d, cb, ce, {ids["cond"]})
            flat.extend(type_name(d, b, names) for _, _, b, _ in inner)
    act_ids = {ids["action"]}
    if ids["actionFalse"]:
        act_ids.add(ids["actionFalse"])
    acts, _ = find_run(d, after_c, node["end"], act_ids)
    return flat, [(type_name(d, b, names),
                   "false" if idx == ids["actionFalse"] else "do")
                  for idx, _, b, _ in acts]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("map")
    ap.add_argument("--player", type=int, default=-1)
    ap.add_argument("--grep", default=None)
    ap.add_argument("--csv")
    args = ap.parse_args()
    d, names, ids, players, flat, _, _ = st.read_map(args.map)
    inv = {}
    for k, v in names.items():
        inv.setdefault(v, k)
    ids["orCond"] = inv.get("OrCondition")
    ids["cond"] = inv.get("Condition")
    if ids["cond"] is None:
        raise SystemExit("map has no Condition chunk type")

    rows = []
    total_a = total_c = 0
    for pi, (off, size, roots) in enumerate(players):
        if args.player >= 0 and pi != args.player:
            continue
        print("\n===== player %d (tree %d bytes) =====" % (pi, size))

        def walk(nodes, depth):
            nonlocal total_a, total_c
            for n in nodes:
                hit = (not args.grep
                       or args.grep.lower() in n["name"].lower())
                if n["idx"] == ids["script"]:
                    if not hit:
                        continue
                    conds, acts = describe(d, n, names, ids)
                    total_a += len(acts)
                    total_c += len(conds)
                    print("%s* %s" % ("  " * depth, n["name"]))
                    if conds:
                        print("%s    条件: %s" % ("  " * depth,
                                                  ", ".join(str(c) for c in conds)))
                    for nm, kind in acts:
                        print("%s    %s %s" % ("  " * depth,
                                               "否则" if kind == "false" else "→",
                                               nm))
                    rows.append([pi, n["name"], " | ".join(
                        str(c) for c in conds), " | ".join(
                        str(nm) for nm, _ in acts)])
                else:
                    if hit or args.grep is None:
                        print("%s# %s" % ("  " * depth, n["name"]))
                    walk(n["kids"], depth + 1)

        walk(roots, 1)
    print("\ntotals: %d conditions, %d actions shown" % (total_c, total_a))
    if args.csv:
        with open(args.csv, "w", newline="", encoding="utf-8") as f:
            w = csv.writer(f)
            w.writerow(["player", "script", "conditions", "actions"])
            w.writerows(rows)
        print("wrote %s (%d rows)" % (args.csv, len(rows)))


if __name__ == "__main__":
    main()
