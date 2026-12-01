#!/usr/bin/env python3
"""Upgrade a RA3MPK02 model pack to RA3MPK03 by attaching animation clips.

The pack builder in `native_probe modelpack` already assigns clips, but the
packs shipped so far were built before the animation channel was decoded. This
script retrofits an existing pack instead of rebuilding it:

  1. parse `data\\static.manifest` for every record's name, offset and size
  2. index the `W3DMesh` records by content so each pack entry can be traced
     back to the stem it was cut from
  3. pick the clip with the engine's naming convention
     (`abairfield_bld_skn` -> `ABAIRFIELD_BLD_BLD`,
      `abairfield_door_skn` -> `ABAIRFIELD_DOOR_OPN`)
  4. write RA3MPK03: the same entries plus one animation blob each

Usage:
  python tools/anim_pack.py --static-bin static.bin.raw \\
      --manifest static_manifest.raw --pack tutorial.pak --out tutorial_anim.pak
"""

from __future__ import annotations

import argparse
import hashlib
import struct
import sys

TAG_MESH = 0xC2B1A262
TAG_HIER = 0x61D7EA40
TAG_ANIM = 0x2448AE30

# Candidate clips for a mesh stem, most specific first. Meshes are named for the
# skeleton they use, clips for the action: a "_bld_skn" body is built by
# "<stem>_bld_bld", a door by "<stem>_opn", an idle rig by "<stem>_idla".
CLIP_SUFFIXES = ("_bld_bld", "_bld", "_opn", "_idla", "_gag", "_door", "_upgrade",
                 "_atk", "", "_walk", "_idle")


def read_records(manifest_path: str):
    """Return [(type_hash, name, offset, size)] straight from the manifest."""
    data = open(manifest_path, "rb").read()
    n = len(data)
    ends = []
    for off in range(48, n - 48, 48):
        v = struct.unpack_from("<I", data, off + 24)[0]
        if 0 < v < n:
            ends.append(v)
    if not ends:
        raise SystemExit("manifest has no fixed-size records")

    # The name table base is the offset that makes every name end land on a NUL.
    sample = ends[:48]
    top = n - max(ends)
    best_base, best_score = n // 4, -1
    for base in range(n // 4, max(n // 4 + 1, top)):
        score = 0
        for v in sample:
            if base + v < n and data[base + v] == 0:
                score += 1
        if score > best_score:
            best_base, best_score = base, score
    base = best_base
    for candidate in range(max(0, best_base - 24), min(n, best_base + 25)):
        score = sum(1 for v in ends if candidate + v < n and data[candidate + v] == 0)
        if score > best_score:
            base, best_score = candidate, score

    out = []
    cur = 4
    for i, end in enumerate(ends):
        off = 48 + i * 48
        type_hash = struct.unpack_from("<I", data, off)[0]
        size = struct.unpack_from("<I", data, off + 32)[0]
        pos = base + end
        start = pos
        while start > 0 and data[start - 1] != 0:
            start -= 1
        name = data[start:pos].decode("latin1")
        out.append((type_hash, name, cur, size))
        cur += size
    return out


def read_pack(path: str):
    """Parse a model pack into (magic, [(type, mesh, tex, hier, anim)])."""
    data = open(path, "rb").read()
    magic = data[:8].decode("latin1")
    if magic not in ("RA3MPK02", "RA3MPK03", "RA3MPK04"):
        raise SystemExit(f"{path}: unknown pack magic {magic!r}")
    has_anim = magic in ("RA3MPK03", "RA3MPK04")
    has_clip = magic == "RA3MPK04"
    field_bytes = 16 if has_anim else 12
    count = struct.unpack_from("<I", data, 8)[0]
    pos = 12
    entries = []
    for _ in range(count):
        name_len = struct.unpack_from("<H", data, pos)[0]
        pos += 2
        kind = data[pos:pos + name_len].decode("latin1")
        pos += name_len
        mesh_size, tex_size, hier_size = struct.unpack_from("<III", data, pos)
        anim_size = struct.unpack_from("<I", data, pos + 12)[0] if has_anim else 0
        pos += field_bytes
        clip = ""
        if has_clip:
            clip_len = struct.unpack_from("<H", data, pos)[0]
            pos += 2
            clip = data[pos:pos + clip_len].decode("latin1")
            pos += clip_len
        entries.append([kind, mesh_size, tex_size, hier_size, anim_size, clip])
    blobs = []
    for entry in entries:
        mesh_size, tex_size, hier_size, anim_size = entry[1:5]
        at = pos
        mesh = data[at:at + mesh_size]
        at += mesh_size
        tex = data[at:at + tex_size]
        at += tex_size
        hier = data[at:at + hier_size]
        at += hier_size
        anim = data[at:at + anim_size]
        at += anim_size
        pos = at
        blobs.append((mesh, tex, hier, anim))
    return magic, entries, blobs


def note(msg: str) -> None:
    print(msg, flush=True)


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--static-bin", required=True, help="decompressed data\\static.bin")
    ap.add_argument("--manifest", required=True, help="decompressed data\\static.manifest")
    ap.add_argument("--pack", required=True, help="RA3MPK02 pack to upgrade")
    ap.add_argument("--out", required=True, help="RA3MPK03 pack to write")
    args = ap.parse_args()

    note("reading manifest ...")
    records = read_records(args.manifest)
    note(f"  {len(records)} records")

    bin_data = open(args.static_bin, "rb").read()

    # Content index: a mesh blob is a byte range of static.bin, so (size, digest
    # of its first bytes) identifies the record it came from.
    mesh_by_digest = {}
    anim_by_name = {}
    for type_hash, name, offset, size in records:
        if type_hash == TAG_MESH and name.startswith("W3DMesh:"):
            body = name[8:]
            stem = body.split(".", 1)[0].lower()
            digest = hashlib.blake2b(bin_data[offset:offset + 128], digest_size=16).digest()
            mesh_by_digest[(size, digest)] = stem
        elif type_hash == TAG_ANIM and name.startswith("W3DAnimation:"):
            anim_by_name[name[13:].lower()] = (offset, size, name[13:])
    note(f"  {len(mesh_by_digest)} meshes indexed, {len(anim_by_name)} clips named")

    note("reading pack ...")
    magic, entries, blobs = read_pack(args.pack)
    note(f"  {magic} with {len(entries)} entries")

    out_entries = []
    out_blobs = []
    attached = 0
    missing = []
    for (kind, *_), (mesh, tex, hier, _old_anim) in zip(entries, blobs):
        clip_name = ""
        digest = hashlib.blake2b(mesh[:128], digest_size=16).digest()
        stem = mesh_by_digest.get((len(mesh), digest))
        anim = b""
        if stem is None:
            missing.append(f"{kind} (mesh {len(mesh)}b not in static.bin)")
        else:
            base = stem
            for tail in ("_bld_skn", "_skn", "_bld"):
                if base.endswith(tail) and len(base) > len(tail):
                    base = base[: -len(tail)]
                    break
            for suffix in CLIP_SUFFIXES:
                hit = anim_by_name.get(base + suffix)
                if hit:
                    offset, size, clip_name = hit
                    anim = bin_data[offset:offset + size]
                    attached += 1
                    break
            if not anim:
                missing.append(f"{kind} <- {stem} (no clip)")
        out_entries.append((kind, len(mesh), len(tex), len(hier), len(anim), clip_name))
        out_blobs.append((mesh, tex, hier, anim))

    with open(args.out, "wb") as fh:
        # RA3MPK04 keeps the clip name next to the blobs: the runtime needs it to
        # tell a one-shot construction animation from a looping door.
        fh.write(b"RA3MPK04")
        fh.write(struct.pack("<I", len(out_entries)))
        for kind, mesh_size, tex_size, hier_size, anim_size, clip in out_entries:
            encoded = kind.encode("latin1")
            fh.write(struct.pack("<H", len(encoded)))
            fh.write(encoded)
            fh.write(struct.pack("<IIII", mesh_size, tex_size, hier_size, anim_size))
            clip_bytes = clip.encode("latin1")
            fh.write(struct.pack("<H", len(clip_bytes)))
            fh.write(clip_bytes)
        for mesh, tex, hier, anim in out_blobs:
            fh.write(mesh)
            fh.write(tex)
            fh.write(hier)
            fh.write(anim)

    note(f"wrote {args.out}: {len(out_entries)} entries, {attached} with a clip")
    for line in missing[:12]:
        note(f"  no clip: {line}")
    if len(missing) > 12:
        note(f"  ... and {len(missing) - 12} more")
    return 0


if __name__ == "__main__":
    sys.exit(main())
