#!/usr/bin/env python3
"""Append assets to an existing RA3 model pack, from any asset store.

`native_probe modelpack` resolves a map's object list against one store. That is
usually the shipping `StaticStream.big`, and for a handful of types it simply
has nothing to resolve: the Tesla coil, for instance, ships its sheet, its
collision box and its skeleton in the retail stream and *no* W3D mesh at all.
The WorldBuilder store (`WBStatic_12.big`) keeps the mesh, because the editor has
to be able to place what the campaign never draws.

This script adds such a type to a pack that is already built, without touching
the 70 entries around it:

  1. index the store: meshes by stem and sub-object, sheets by name, skeletons
     and clips by name
  2. for each `--asset TYPE:STEM`, collect the body mesh (all parts, or the
     named ones), the sheet, the skeleton and the clip
  3. drop any existing entry of the same type, append the new one, write the
     pack back out

Usage:
  python tools/pak_add_asset.py \\
      --static-bin wb_static.bin.raw --manifest wb_static.manifest.raw \\
      --pack tutorial.pak --out tutorial_v92.pak \\
      --asset SovietBaseDefenseAdvanced:ssbasedefenseadvanced_skn
"""

from __future__ import annotations

import argparse
import struct
import sys

from anim_pack import (TAG_ANIM, TAG_HIER, TAG_MESH, TAG_TEX, PackEntry,
                       read_pack, read_records, write_pack)

SKIN_TAILS = ("_bld_skn", "_skn", "_bld", "_col")


def strip_skin(stem: str) -> str:
    for tail in SKIN_TAILS:
        if stem.endswith(tail) and len(stem) > len(tail):
            return stem[: -len(tail)]
    return stem


def is_colour_sheet(name: str) -> bool:
    for tail in ("_nrm", "_spm", "_srm", "_elec", "_col"):
        if name.endswith(tail):
            return False
    return True


def build_index(manifest_path: str):
    records = read_records(manifest_path)
    meshes = {}        # stem -> [(part, (offset, size))]
    sheets = {}        # lower name -> (offset, size)
    skeletons = {}     # lower name -> (offset, size)
    clips = {}         # lower name -> (name, offset, size)
    for type_hash, name, offset, size in records:
        if type_hash == TAG_MESH and name.startswith("W3DMesh:"):
            body = name[8:]
            dot = body.find(".")
            stem = (body if dot < 0 else body[:dot]).lower()
            part = "" if dot < 0 else body[dot + 1:].lower()
            meshes.setdefault(stem, []).append((part, (offset, size)))
        elif type_hash == TAG_TEX and name.startswith("Texture:"):
            sheets[name[8:].lower()] = (offset, size)
        elif type_hash == TAG_HIER and name.startswith("W3DHierarchy:"):
            skeletons[name[13:].lower()] = (offset, size)
        elif type_hash == TAG_ANIM and name.startswith("W3DAnimation:"):
            clips[name[13:].lower()] = (name[13:], offset, size)
    return meshes, sheets, skeletons, clips


def pick_sheet(sheets, stem, explicit):
    if explicit:
        hit = sheets.get(explicit.lower())
        if not hit:
            raise SystemExit(f"no sheet named {explicit}")
        return hit
    base = strip_skin(stem)
    for want in (base, base + "_d", base + "01", base + "_01", base + "02", base + "_02"):
        hit = sheets.get(want)
        if hit and is_colour_sheet(want):
            return hit
    # The coil's art stem is `SS...` (defence spelling) while its sheet follows
    # the building's `SB...` spelling. Try the sibling spelling before giving up.
    if base.startswith("ss"):
        alt = "sb" + base[2:]
        hit = sheets.get(alt)
        if hit and is_colour_sheet(alt):
            return hit
    # Structures and units share a prefix pair (`ab`/`au`, `jb`/`ju`): the mesh
    # record and the sheet do not always pick the same one - the Allied outpost
    # is cut as `AUOUTPOST` while its siblings are all `AB...`.
    for a, b in (("au", "ab"), ("ab", "au"), ("ju", "jb"), ("jb", "ju"),
                 ("su", "sb"), ("sb", "su")):
        if base.startswith(a):
            alt = b + base[2:]
            hit = sheets.get(alt)
            if hit and is_colour_sheet(alt):
                return hit
            break
    # An "advanced" variant is often a kit on the base structure and reuses its
    # sheet (the Allied superweapon advanced ships only channel masks).
    if base.endswith("advanced"):
        alt = base[: -len("advanced")]
        hit = sheets.get(alt)
        if hit and is_colour_sheet(alt):
            return hit
    return None


def pick_skeleton(skeletons, stem, explicit):
    if explicit:
        hit = skeletons.get(explicit.lower())
        if not hit:
            raise SystemExit(f"no skeleton named {explicit}")
        return hit
    base = strip_skin(stem)
    for want in (stem + "_skl", base + "_skl", stem, base):
        hit = skeletons.get(want)
        if hit:
            return hit
    return None


def pick_clip(clips, stem, explicit):
    if explicit:
        hit = clips.get(explicit.lower())
        if not hit:
            raise SystemExit(f"no clip named {explicit}")
        return hit
    base = strip_skin(stem)
    for want in (base + "_bld_bld", base + "_bld", base + "_idla", base):
        hit = clips.get(want)
        if hit:
            return hit
    return None


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--static-bin", required=True, help="decompressed static.bin")
    ap.add_argument("--manifest", required=True, help="decompressed static.manifest")
    ap.add_argument("--pack", required=True, help="existing RA3MPK0x pack")
    ap.add_argument("--out", required=True, help="pack to write")
    ap.add_argument("--asset", action="append", required=True,
                    metavar="TYPE:STEM", help="add (or replace) this type")
    args = ap.parse_args()

    bin_data = open(args.static_bin, "rb").read()
    meshes, sheets, skeletons, clips = build_index(args.manifest)
    print(f"store: {len(meshes)} stems, {len(sheets)} sheets, "
          f"{len(skeletons)} skeletons, {len(clips)} clips", flush=True)

    magic, entries = read_pack(args.pack)
    print(f"pack: {len(entries)} entries ({magic})", flush=True)

    for spec in args.asset:
        if ":" not in spec:
            raise SystemExit(f"--asset wants TYPE:STEM, got {spec!r}")
        kind, stem = spec.split(":", 1)
        stem = stem.lower()
        # "stem/*" keeps every sub-object, "stem/NEWSKIN+NEWSKIN_FENCE" keeps
        # the named ones, plain "stem" keeps the body record only.
        want_parts = ""
        if "/" in stem:
            stem, want_parts = stem.split("/", 1)

        if stem not in meshes:
            raise SystemExit(f"no mesh for stem {stem} in this store")

        parts = meshes[stem]
        chosen = []
        if want_parts in ("*", "all"):
            chosen = [p for p in parts]
        elif want_parts:
            wanted = [w for w in want_parts.replace(",", "+").split("+") if w]
            chosen = [p for p in parts if p[0] in wanted]
            if not chosen:
                raise SystemExit(f"stem {stem} has no part named {want_parts}")
        else:
            # Body first: the record spelled NEWSKIN (or, for single-record
            # stems, the only record there is).
            body = [p for p in parts if p[0] in ("newskin", "")]
            chosen = body or [max(parts, key=lambda p: p[1][1])]

        def blob(entry):
            offset, size = entry
            return bin_data[offset:offset + size]

        tex = pick_sheet(sheets, stem, None)
        hier = pick_skeleton(skeletons, stem, None)
        clip = pick_clip(clips, stem, None)

        new = PackEntry(
            kind,
            [blob(p[1]) for p in chosen],
            blob(tex) if tex else b"",
            blob(hier) if hier else b"",
            [(clip[0], blob((clip[1], clip[2])))] if clip else [],
        )
        entries = [e for e in entries if e.kind != kind]
        entries.append(new)
        print(f"  {kind} <- {stem}: {len(chosen)} part(s) "
              f"({new.mesh_bytes} b), sheet {tex and 'yes' or 'NO'}, "
              f"skeleton {hier and 'yes' or 'NO'}, clip {clip[0] if clip else 'NO'}",
              flush=True)

    write_pack(args.out, entries)
    total = sum(e.mesh_bytes + len(e.tex) + len(e.hier) +
                sum(len(c[1]) for c in e.clips) for e in entries)
    print(f"wrote {args.out}: {len(entries)} entries, {total} bytes")
    return 0


if __name__ == "__main__":
    sys.exit(main())
