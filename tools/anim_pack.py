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
import struct
import sys
import zlib

TAG_MESH = 0xC2B1A262
TAG_ANIM = 0x2448AE30
TAG_HIER = 0x61D7EA40
TAG_TEX = 0x21E727DA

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
    # `_gag` is the retail easter egg, never a stance: SovietConstructionYard
    # ships one (`SBCONSTRUCTIONYARD_GAG`, a six-part walking mech) and no idle
    # at all, so matching it here drove the yard mesh with the mech skeleton and
    # folded the building into itself. Leaving it unmatched means a type with
    # nothing else keeps its rest pose, which is the correct thing to draw.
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


def longest_common(a: str, b: str) -> int:
    """Length of the longest substring shared by two lower-case names."""
    best = 0
    for i in range(len(a)):
        for j in range(i + best + 1, len(a) + 1):
            if a[i:j] in b:
                best = j - i
            else:
                break
    return best


def pick_stem(names, kind: str) -> str | None:
    """The stem a multi-part entry was cut from.

    Most parts agree on it; the two Soviet superweapon scaffolds share half of
    their parts, so a tie is broken by how much of the entry's own type name
    the stem spells out (`sbsuperweaponadvanced_scaffold` beats
    `sbsuperweapon_scaffold` for `SovietSuperweaponAdvancedScaffold`).
    """
    if not names:
        return None
    lowered = kind.lower().replace("_", "")
    ranked = sorted(set(names), key=lambda s: (names.count(s), longest_common(s, lowered)),
                    reverse=True)
    return ranked[0]


def is_colour_tex(name: str) -> bool:
    """False for normal/spec/emissive/collision sheets - the diffuse only."""
    return not name.endswith(("_nrm", "_spm", "_srm", "_elec", "_col"))


# Meshes whose sheet is not named after them. Same list as the probe's
# `tex_for`, which is where the pack was built.
TEX_ALIASES = {
    "jbconstructionyard": "gb_conyard01",
    "abconstructionyard": "gb_conyard01",
    "sbconstructionyard": "gb_conyard01",
    "abconyard": "gb_conyard01",
    "jbconyard": "gb_conyard01",
    "sbconyard": "gb_conyard01",
    "ssbasedefenseadvanced": "sbbasedefenseadvanced",
    "nborenode1": "nborenode",
}


def find_texture(stem: str, tex_by_stem):
    """Pick the diffuse sheet for a mesh stem, mirroring `tex_for` in the probe."""
    base = stem
    for tail in ("_scaffold_bld", "_scaffold", "_egg", "_bld_skn", "_bld", "_skn", "_col"):
        if base.endswith(tail) and len(base) > len(tail):
            base = base[: -len(tail)]
            break
    for want in (base, base + "_d", base + "01", base + "02", base + "_01", base + "_02"):
        hit = tex_by_stem.get(want)
        if hit and is_colour_tex(want):
            return hit, want
    alias = TEX_ALIASES.get(base)
    if alias:
        hit = tex_by_stem.get(alias)
        if hit:
            return hit, alias
    for name, hit in tex_by_stem.items():
        if not (len(base) < len(name) <= len(base) + 4) or not name.startswith(base):
            continue
        if not is_colour_tex(name):
            continue
        suffix = name[len(base):]
        if suffix in ("_d", "_01", "_02") or (len(suffix) <= 2 and suffix.isdigit()):
            return hit, name
    return None, None


def strip_skin(stem: str) -> str:
    base = stem
    for tail in ("_bld_skn", "_skn", "_bld"):
        if base.endswith(tail) and len(base) > len(tail):
            return base[: -len(tail)]
    return base


def vertex_decl(mesh: bytes) -> str:
    """The W3D vertex declaration (`p0:00:3f32 n0:0c:3f32 i0:5c:4u8 ...`).

    A mesh that names an `i0` stream is bound to bones - either four bones and
    four weights (smooth) or four bone slots with an implicit 1.0 (rigid). A
    mesh without `i0` sits in model space and gains nothing from a skeleton.
    """
    if len(mesh) < 32:
        return ""
    vs = struct.unpack_from("<I", mesh, 4)[0]
    if vs + 28 > len(mesh):
        return ""
    dlen, doff = struct.unpack_from("<II", mesh, vs + 12)
    if dlen == 0 or doff + dlen > len(mesh):
        return ""
    return mesh[doff:doff + dlen].split(b"\0")[0].decode("latin1")


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--static-bin", required=True, help="decompressed data\\static.bin")
    ap.add_argument("--manifest", required=True, help="decompressed data\\static.manifest")
    ap.add_argument("--pack", required=True, help="model pack to upgrade")
    ap.add_argument("--out", required=True, help="RA3MPK06 pack to write")
    ap.add_argument("--repair-skeletons", action="store_true",
                    help="give an entry the hierarchy of the stem its mesh came "
                         "from when the pack arrived without one (a scaffold's "
                         "rig is named after the scaffold, not after a *_skl)")
    ap.add_argument("--repair-textures", action="store_true",
                    help="look the diffuse sheet up again for entries whose stem "
                         "never matched it (the construction yard's `ABCONYARD_SKN` "
                         "wants the shared `GB_Conyard01`)")
    args = ap.parse_args()

    print("reading manifest ...", flush=True)
    records = read_records(args.manifest)
    print(f"  {len(records)} records", flush=True)

    bin_data = open(args.static_bin, "rb").read()

    # Content index: a mesh blob is a byte range of static.bin, so (size, CRC)
    # identifies the record it came from. Hashing only the first 128 bytes used
    # to be enough for single-record entries; a multi-part container (scaffold,
    # egg) can start with a tiny shared marker part, and two of those collide -
    # the Soviet superweapon scaffold then came back as the war factory one.
    view = memoryview(bin_data)
    mesh_by_content = {}
    anim_by_name = {}
    hier_by_name = {}
    tex_by_stem = {}
    for type_hash, name, offset, size in records:
        if type_hash == TAG_MESH and name.startswith("W3DMesh:"):
            stem = name[8:].split(".", 1)[0].lower()
            key = (size, zlib.crc32(view[offset:offset + size]))
            mesh_by_content.setdefault(key, stem)
        elif type_hash == TAG_ANIM and name.startswith("W3DAnimation:"):
            anim_by_name[name[13:].lower()] = (offset, size, name[13:])
        elif type_hash == TAG_HIER and name.startswith("W3DHierarchy:"):
            hier_by_name[name[13:].lower()] = (offset, size)
        elif type_hash == TAG_TEX and name.startswith("Texture:"):
            tex_by_stem[name[8:].lower()] = (offset, size)
    print(f"  {len(mesh_by_content)} meshes indexed, {len(anim_by_name)} clips named, "
          f"{len(hier_by_name)} skeletons, {len(tex_by_stem)} sheets", flush=True)

    print("reading pack ...", flush=True)
    magic, entries = read_pack(args.pack)
    print(f"  {magic} with {len(entries)} entries", flush=True)

    out = []
    attached = 0
    repaired = 0
    sheets = 0
    missing = []
    for entry in entries:
        # A container arrives as several parts and must leave as several parts:
        # rebuilding the entry from `entry.mesh` (the first part) silently threw
        # away the rest, which is exactly what a scaffold or an egg cannot
        # afford - the frame without its walls, the pod without its shell.
        mesh = entry.meshes[0] if entry.meshes else b""
        # Every part can name the stem; the biggest one is the body and the
        # small ones are the shared material markers. Pick the stem that the
        # most parts agree on, largest part first.
        names = []
        for part in entry.meshes:
            hit = mesh_by_content.get((len(part), zlib.crc32(part)))
            if hit:
                names.append(hit)
        stem = pick_stem(names, entry.kind)
        base = strip_skin(stem) if stem else ""
        hier = entry.hier
        tex = entry.tex
        if tex == b"" and args.repair_textures and stem:
            found, sheet = find_texture(stem, tex_by_stem)
            if found:
                tex = bin_data[found[0]:found[0] + found[1]]
                sheets += 1
                print(f"  sheet: {entry.kind} <- Texture:{sheet.upper()} ({len(tex)}b)",
                      flush=True)
            else:
                print(f"  sheet: {entry.kind} <- {stem} (none found)", flush=True)
        # A clip can only move vertices that are bound to bones. The imperial
        # pod is a rigid mesh with no `i0` stream, so its `_unpack` clip (which
        # carries 0 channels anyway) would be dead weight.
        bound = any(" i0:" in " " + vertex_decl(part) for part in entry.meshes)
        clips = []
        if stem is None:
            missing.append(f"{entry.kind} (mesh {len(mesh)}b not in static.bin)")
        else:
            if hier == b"" and args.repair_skeletons and bound:
                # A construction prop is its own rig and its skeleton carries
                # the prop's name (`W3DHierarchy:SBBARRACKS_SCAFFOLD`). The old
                # lookup only ever tried `_skl` spellings, so every scaffold
                # packed skeleton-less and drew in bone-local space - a cage
                # scattered over twice its footprint instead of standing on it.
                for want in (base + "_skl", base, stem + "_skl", stem):
                    hit = hier_by_name.get(want)
                    if hit:
                        hier = bin_data[hit[0]:hit[0] + hit[1]]
                        repaired += 1
                        print(f"  skeleton: {entry.kind} <- W3DHierarchy:{want.upper()} "
                              f"({len(hier)}b)", flush=True)
                        break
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
            if not clips and bound:
                # Not every clip is spelled `<stem>_<action>`: a scaffold's only
                # clip is the scaffold itself, and the imperial pod's is
                # `<stem>_unpack`. Try the bare name last, exactly like the
                # probe's own candidate list does.
                hit = anim_by_name.get(base)
                if hit:
                    offset, size, clip_name = hit
                    clips.append((clip_name, bin_data[offset:offset + size]))
                else:
                    hit = anim_by_name.get(base + "_unpack")
                    if hit:
                        offset, size, clip_name = hit
                        clips.append((clip_name, bin_data[offset:offset + size]))
            if clips:
                attached += 1
            else:
                missing.append(f"{entry.kind} <- {stem} (no clip)")
        out.append(PackEntry(entry.kind, list(entry.meshes), tex, hier, clips))
    # RA3MPK06 carries a clip table per entry plus the part list: the runtime
    # needs both the blobs and their names to tell a one-shot build from a
    # looping idle, and needs the parts to keep a container in one piece.
    write_pack(args.out, out)

    clips_total = sum(len(e.clips) for e in out)
    print(f"wrote {args.out}: {len(out)} entries, {attached} animated, "
          f"{repaired} skeleton(s) repaired, {sheets} sheet(s) repaired, "
          f"{clips_total} clips", flush=True)
    for line in missing[:10]:
        print(f"  no clip: {line}", flush=True)
    if len(missing) > 10:
        print(f"  ... and {len(missing) - 10} more", flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
