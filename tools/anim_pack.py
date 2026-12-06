#!/usr/bin/env python3
"""Attach animation clips to a RA3 model pack.

The pack builder in `native_probe modelpack` does the same job, but the packs
shipped so far were built before the animation channel was decoded. This script
retrofits an existing pack instead of rebuilding it:

  1. parse `data\\static.manifest` for every record's name, offset and size
  2. index the `W3DMesh` records by content so each pack entry can be traced
     back to the stem it was cut from
  3. attach every clip the engine names after that stem, following its
     conventions: a `_bld_skn` body is built by `<stem>_bld_bld`, its door by
     `<stem>_opn`, its idle loop by `<stem>_idla`
  4. write RA3MPK05: the same entries, each with a small clip table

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
TAG_ANIM = 0x2448AE30

# Clips worth attaching. Buildings only ever use the first two groups; units add
# the locomotion and combat suffixes RA3 puts on infantry and vehicles.
#
# The suffixes are not free-form: the engine names every clip
# `<stem>_<action><variant>` where `<action>` is two letters (ID idle, MO move,
# RU run, WK walk, AT attack, OP open ...) and `<variant>` counts up from A.
# Infantry carries a leading stance letter instead (`_BIDA`, `_AIDA`, `_SIDA`),
# vehicles do not (`_IDLA`, `_MOVA`), so both spellings are listed and the first
# hit wins.
CLIP_ROLES = (
    ("_bld_bld", "build"),
    ("_bld", "build"),
    ("_idla", "idle"),
    ("_idlb", "idle"),
    ("_bida", "idle"),
    ("_aida", "idle"),
    ("_opn", "door"),
    ("_dooropen", "door"),
    ("_mova", "move"),
    ("_movb", "move"),
    ("_wlka", "move"),
    ("_runa", "move"),
    ("_atka", "attack"),
    ("_atkb", "attack"),
    ("_gag", "gag"),
)

# Which role the runtime prefers when it has to pick an idle loop: a unit that
# only carries `_MOVA` still needs something to stand in, so the order in
# CLIP_ROLES already puts idle before move.
ROLE_PRIORITY = {"build": 0, "idle": 1, "door": 2, "move": 3, "attack": 4, "gag": 5}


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


class PackEntry:
    """One object type: N mesh parts, one diffuse sheet, optional skeleton.

    RA3 splits a building or vehicle into a `W3DContainer` plus one `W3DMesh`
    record per part (`ST_BUILDING01.NEWSKIN_CIV01`, ...). Units collapse to a
    single part, scenery props often have two or three, and the shuttle bus has
    33. Parts share the container's model space - their bounding boxes already
    sit side by side - so the renderer can concatenate them without applying
    any per-part transform.
    """

    __slots__ = ("kind", "meshes", "tex", "hier", "clips")

    def __init__(self, kind, mesh, tex, hier, clips):
        self.kind = kind
        self.meshes = list(mesh) if isinstance(mesh, (list, tuple)) else [mesh]
        self.tex = tex
        self.hier = hier
        self.clips = clips          # [(name, blob)]

    @property
    def mesh(self):
        """First part; keeps the single-part callers unchanged."""
        return self.meshes[0] if self.meshes else b""

    @property
    def mesh_bytes(self):
        return sum(len(m) for m in self.meshes)


def read_pack(path: str):
    """Parse a model pack. Handles every format the runtime still accepts.

    RA3MPK06 adds a part list per entry (multi-mesh containers); the older
    formats describe exactly one mesh, which is read as a single part.
    """
    data = open(path, "rb").read()
    magic = data[:8].decode("latin1")
    if magic not in ("RA3MPK02", "RA3MPK03", "RA3MPK04", "RA3MPK05", "RA3MPK06"):
        raise SystemExit(f"{path}: unknown pack magic {magic!r}")
    v6 = magic == "RA3MPK06"
    v3 = magic in ("RA3MPK03", "RA3MPK04", "RA3MPK05")
    v4 = magic in ("RA3MPK04", "RA3MPK05")
    v5 = magic in ("RA3MPK05", "RA3MPK06")
    field_bytes = 16 if v3 else 12
    count = struct.unpack_from("<I", data, 8)[0]
    pos = 12
    heads = []
    for _ in range(count):
        name_len = struct.unpack_from("<H", data, pos)[0]
        pos += 2
        kind = data[pos:pos + name_len].decode("latin1")
        pos += name_len
        if v6:
            part_count = struct.unpack_from("<H", data, pos)[0]
            pos += 2
            part_sizes = list(struct.unpack_from("<%dI" % part_count, data, pos))
            pos += 4 * part_count
            tex_size, hier_size = struct.unpack_from("<II", data, pos)
            pos += 8
            mesh_sizes = part_sizes
        else:
            mesh_size, tex_size, hier_size = struct.unpack_from("<III", data, pos)
            mesh_sizes = [mesh_size]
        anim_size = 0
        clip = ""
        clip_specs = []
        if v5:
            pos += 0 if v6 else 12
            clip_count = struct.unpack_from("<H", data, pos)[0]
            pos += 2
            for _ in range(clip_count):
                csize, clen = struct.unpack_from("<IH", data, pos)
                pos += 6
                clip_specs.append((data[pos:pos + clen].decode("latin1"), csize))
                pos += clen
        elif v3:
            anim_size = struct.unpack_from("<I", data, pos + 12)[0]
            pos += field_bytes
            if v4:
                clip_len = struct.unpack_from("<H", data, pos)[0]
                pos += 2
                clip = data[pos:pos + clip_len].decode("latin1")
                pos += clip_len
        else:
            pos += field_bytes
        heads.append((kind, mesh_sizes, tex_size, hier_size, anim_size, clip, clip_specs))

    entries = []
    for kind, mesh_sizes, tex_size, hier_size, anim_size, clip, clip_specs in heads:
        at = pos
        meshes = []
        for size in mesh_sizes:
            meshes.append(data[at:at + size])
            at += size
        tex = data[at:at + tex_size]
        at += tex_size
        hier = data[at:at + hier_size]
        at += hier_size
        clips = []
        if v5:
            for name, csize in clip_specs:
                clips.append((name, data[at:at + csize]))
                at += csize
        elif anim_size:
            clips.append((clip, data[at:at + anim_size]))
            at += anim_size
        pos = at
        entries.append(PackEntry(kind, meshes, tex, hier, clips))
    return magic, entries


def write_pack(path: str, entries) -> None:
    """Write RA3MPK06: entries carry a part list instead of one mesh blob."""
    with open(path, "wb") as fh:
        fh.write(b"RA3MPK06")
        fh.write(struct.pack("<I", len(entries)))
        for entry in entries:
            kind = entry.kind.encode("latin1")
            fh.write(struct.pack("<H", len(kind)))
            fh.write(kind)
            fh.write(struct.pack("<H", len(entry.meshes)))
            for mesh in entry.meshes:
                fh.write(struct.pack("<I", len(mesh)))
            fh.write(struct.pack("<II", len(entry.tex), len(entry.hier)))
            fh.write(struct.pack("<H", len(entry.clips)))
            for name, blob in entry.clips:
                encoded = name.encode("latin1")
                fh.write(struct.pack("<IH", len(blob), len(encoded)))
                fh.write(encoded)
        for entry in entries:
            for mesh in entry.meshes:
                fh.write(mesh)
            fh.write(entry.tex)
            fh.write(entry.hier)
            for _, blob in entry.clips:
                fh.write(blob)


def strip_skin(stem: str) -> str:
    base = stem
    for tail in ("_bld_skn", "_skn", "_bld"):
        if base.endswith(tail) and len(base) > len(tail):
            return base[: -len(tail)]
    return base


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--static-bin", required=True, help="decompressed data\\static.bin")
    ap.add_argument("--manifest", required=True, help="decompressed data\\static.manifest")
    ap.add_argument("--pack", required=True, help="model pack to upgrade")
    ap.add_argument("--out", required=True, help="RA3MPK06 pack to write")
    args = ap.parse_args()

    print("reading manifest ...", flush=True)
    records = read_records(args.manifest)
    print(f"  {len(records)} records", flush=True)

    bin_data = open(args.static_bin, "rb").read()

    # Content index: a mesh blob is a byte range of static.bin, so (size, digest
    # of its first bytes) identifies the record it came from.
    mesh_by_digest = {}
    anim_by_name = {}
    for type_hash, name, offset, size in records:
        if type_hash == TAG_MESH and name.startswith("W3DMesh:"):
            stem = name[8:].split(".", 1)[0].lower()
            digest = hashlib.blake2b(bin_data[offset:offset + 128], digest_size=16).digest()
            mesh_by_digest[(size, digest)] = stem
        elif type_hash == TAG_ANIM and name.startswith("W3DAnimation:"):
            anim_by_name[name[13:].lower()] = (offset, size, name[13:])
    print(f"  {len(mesh_by_digest)} meshes indexed, {len(anim_by_name)} clips named", flush=True)

    print("reading pack ...", flush=True)
    magic, entries = read_pack(args.pack)
    print(f"  {magic} with {len(entries)} entries", flush=True)

    out = []
    attached = 0
    missing = []
    for entry in entries:
        # A container arrives as several parts and must leave as several parts:
        # rebuilding the entry from `entry.mesh` (the first part) silently threw
        # away the rest, which is exactly what a scaffold or an egg cannot
        # afford - the frame without its walls, the pod without its shell.
        mesh = entry.meshes[0] if entry.meshes else b""
        digest = hashlib.blake2b(mesh[:128], digest_size=16).digest()
        stem = mesh_by_digest.get((len(mesh), digest))
        clips = []
        if stem is None:
            missing.append(f"{entry.kind} (mesh {len(mesh)}b not in static.bin)")
        else:
            base = strip_skin(stem)
            seen = set()
            for suffix, _role in CLIP_ROLES:
                hit = anim_by_name.get(base + suffix)
                if not hit:
                    continue
                offset, size, clip_name = hit
                if clip_name in seen:
                    continue
                seen.add(clip_name)
                clips.append((clip_name, bin_data[offset:offset + size]))
            if clips:
                attached += 1
            else:
                missing.append(f"{entry.kind} <- {stem} (no clip)")
        out.append(PackEntry(entry.kind, list(entry.meshes), entry.tex, entry.hier, clips))

    # RA3MPK06 carries a clip table per entry plus the part list: the runtime
    # needs both the blobs and their names to tell a one-shot build from a
    # looping idle, and needs the parts to keep a container in one piece.
    write_pack(args.out, out)

    clips_total = sum(len(e.clips) for e in out)
    print(f"wrote {args.out}: {len(out)} entries, {attached} animated, "
          f"{clips_total} clips", flush=True)
    for line in missing[:10]:
        print(f"  no clip: {line}", flush=True)
    if len(missing) > 10:
        print(f"  ... and {len(missing) - 10} more", flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
