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
import os
import re
import struct
import subprocess
import sys
import tempfile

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
    for want in (base + "_bld_skl", stem + "_skl", base + "_skl", base + "_bld", stem, base):
        hit = skeletons.get(want)
        if hit:
            return hit
    return None


# The pairs worth trying, best first: a building's own `_BLD` mesh and `_BLD` rig
# go together (`ABNAVALYARD_BLD.NEWSKIN` is 2182 vertices on a 29-bone rig),
# while the bare stem is usually the yard's crane on a 10-bone rig. Names alone
# cannot tell which is which, so the caller verifies the bake instead.
def mesh_candidates(stem):
    base = strip_skin(stem)
    out = []
    for name in (stem, base + "_bld_skn", base + "_skn", base + "_bld", base):
        if name not in out:
            out.append(name)
    return out


def hier_candidates(stem):
    base = strip_skin(stem)
    out = []
    for name in (base + "_bld_skl", base + "_skl", base + "_bld", stem, base):
        if name not in out:
            out.append(name)
    return out


def bake_matches(probe, mesh_path, hier_path, header_box):
    """True when this mesh and this rig put every vertex back on the header box.

    The probe's `skinmesh` bakes the rest pose and prints both boxes; a rig that
    belongs to another mesh lands somewhere else entirely. This is the same
    criterion V89 used to tell a rigid binding from a skeleton-less mesh.
    """
    if not probe:
        return None
    with tempfile.TemporaryDirectory() as tmp:
        m = os.path.join(tmp, "m.raw")
        h = os.path.join(tmp, "h.raw")
        open(m, "wb").write(open(mesh_path, "rb").read())
        open(h, "wb").write(open(hier_path, "rb").read())
        try:
            res = subprocess.run([probe, "skinmesh", m, h], capture_output=True,
                                 text=True, timeout=60)
        except Exception:
            return None
    text = res.stdout
    rest = re.search(r"rest_bbox=\(([^)]*)\)\.\.\(([^)]*)\)", text)
    if not rest:
        return None
    rest_box = tuple(float(v) for v in rest.group(1).split(",")) + \
               tuple(float(v) for v in rest.group(2).split(","))
    return max(abs(a - b) for a, b in zip(rest_box, header_box)) < 1e-3


def header_bbox(blob_bytes):
    """The mesh header keeps the assembler's own idea of the model's extent."""
    if len(blob_bytes) < 36:
        return None
    return struct.unpack_from("<6f", blob_bytes, 12)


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
    ap.add_argument("--probe", default=os.path.join("native", "native_probe.exe"),
                    help="host probe used to verify a mesh/rig pairing")
    args = ap.parse_args()

    probe = args.probe if os.path.isfile(args.probe) else None
    if not probe:
        print("warning: no probe found, mesh/rig pairing cannot be verified",
              flush=True)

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

        def blob(entry):
            offset, size = entry
            return bin_data[offset:offset + size]

        def body_of(name):
            parts = meshes[name]
            if want_parts in ("*", "all"):
                return list(parts)
            if want_parts:
                wanted = [w for w in want_parts.replace(",", "+").split("+") if w]
                keep = [p for p in parts if p[0] in wanted]
                if not keep:
                    raise SystemExit(f"stem {name} has no part named {want_parts}")
                return keep
            # Body only: the record spelled NEWSKIN, or the only record there is.
            body = [p for p in parts if p[0] in ("newskin", "")]
            return body or [max(parts, key=lambda p: p[1][1])]

        # Pick the mesh and the rig *together*, by baking. A name such as
        # `abnavalyard` matches two very different objects: the bare stem is the
        # yard's crane on a 10-bone rig, while `ABNAVALYARD_BLD.NEWSKIN` is the
        # 2182-vertex yard on its own 29-bone rig. Pairing them by name gave a
        # baked box that no longer matched the mesh header, which is exactly the
        # symptom V89 chased in the renderer. Here the header box decides.
        used = stem
        chosen = body_of(stem)
        hier = pick_skeleton(skeletons, stem, None)
        if probe and not want_parts:
            verified = None
            for mesh_name in mesh_candidates(stem):
                if mesh_name not in meshes:
                    continue
                parts = body_of(mesh_name)
                box = header_bbox(blob(parts[0][1]))
                if box is None:
                    continue
                for hier_name in hier_candidates(mesh_name):
                    if hier_name not in skeletons:
                        continue
                    with tempfile.NamedTemporaryFile(suffix=".raw", delete=False) as fm:
                        fm.write(blob(parts[0][1]))
                        mesh_path = fm.name
                    with tempfile.NamedTemporaryFile(suffix=".raw", delete=False) as fh:
                        fh.write(blob(skeletons[hier_name]))
                        hier_path = fh.name
                    try:
                        ok = bake_matches(probe, mesh_path, hier_path, box)
                    finally:
                        os.unlink(mesh_path)
                        os.unlink(hier_path)
                    if ok:
                        verified = (mesh_name, parts, hier_name)
                        break
                if verified:
                    break
            if verified:
                used, chosen, hier_name = verified
                hier = skeletons[hier_name]
                if used != stem:
                    print(f"  paired {stem} -> {used} + {hier_name} "
                          f"(bake reproduces {tuple(round(v, 2) for v in box)})",
                          flush=True)
            else:
                print(f"  warning: no mesh/rig pair for {stem} reproduces its "
                      f"header box; keeping {stem}", flush=True)

        tex = pick_sheet(sheets, used, None)
        clip = pick_clip(clips, used, None)

        new = PackEntry(
            kind,
            [blob(p[1]) for p in chosen],
            blob(tex) if tex else b"",
            blob(hier) if hier else b"",
            [(clip[0], blob((clip[1], clip[2])))] if clip else [],
        )
        entries = [e for e in entries if e.kind != kind]
        entries.append(new)
        print(f"  {kind} <- {used}: {len(chosen)} part(s) "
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
