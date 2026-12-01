#!/usr/bin/env python3
"""Build a RA3 model pack for map decorations (trees, props, street furniture).

Unit and building meshes live in `StaticStream.big`, but RA3 keeps scenery in
the WorldBuilder stream (`WBData_12.big` / `WBData.big`). A map's ObjectsList
names those props, while `native_probe modelpack` only searches the static
manifest, so they were silently dropped and the terrain looked empty.

This tool streams payloads straight out of the BIG archive (the worldbuilder
bin is >1 GiB, so it is never loaded whole), pairs each prop with an exact-name
diffuse texture when one exists, and either writes a standalone pack or merges
the entries into an existing RA3MPK05 pack.

Usage:
  python tools/build_decor_pack.py \
      --wb-big "D:/.../WBData_12.big" \
      --manifest v31_tmp/worldbuilder.manifest \
      --object-list v31_tmp/objects.txt \
      --base s01_anim.pak --out s01_anim_decor.pak
"""

from __future__ import annotations

import argparse
import struct
import sys

from anim_pack import PackEntry, read_pack

TAG_TEXTURE = 0x21E727DA
TAG_MESH = 0xC2B1A262
TAG_HIER = 0x61D7EA40
NON_COLOR = ("_nrm", "_spm", "_srm", "_elec", "_col")


def read_records(manifest_path: str):
    """Return [(type_hash, name, offset, size)] from a decoded manifest.

    The worldbuilder manifest has one leading record whose name_end is 0, so a
    naive "collect nonzero ends" walk loses that record and shifts every later
    name and payload offset by one entry. We follow the same aligned walk as
    native_probe's catalog_manifest: use every 48-byte slot to find the name
    table, then accept slots only while their cumulative end keeps increasing.
    """
    data = open(manifest_path, "rb").read()
    n = len(data)
    ends = [struct.unpack_from("<I", data, off + 24)[0]
            for off in range(48, n - 47, 48)]
    if not ends:
        raise SystemExit("manifest has no fixed-size records")

    sample = [v for v in ends[:64] if 0 < v < n]
    best_base, best_score = n // 4, -1
    for base in range(n // 4, max(n // 4 + 1, n - max(sample))):
        score = sum(1 for v in sample if base + v < n and data[base + v] == 0)
        if score > best_score:
            best_base, best_score = base, score
    for candidate in range(max(0, best_base - 24), min(n, best_base + 25)):
        score = sum(1 for v in sample if candidate + v < n and data[candidate + v] == 0)
        if score > best_score:
            best_base, best_score = candidate, score
    base = best_base

    names = []
    p = base
    while p < n:
        q = data.find(b"\0", p)
        names.append(data[p:q].decode("latin1"))
        p = q + 1

    out = []
    cur = 4
    prev = -1
    off = 48
    while off + 48 <= base:
        type_hash = struct.unpack_from("<I", data, off)[0]
        name_end = struct.unpack_from("<I", data, off + 24)[0]
        size = struct.unpack_from("<I", data, off + 32)[0]
        end = base + name_end
        if name_end <= prev or end >= n or data[end] != 0:
            break
        idx = len(out) + 1
        name = names[idx] if idx < len(names) else ""
        out.append((type_hash, name, cur, size))
        cur += size
        prev = name_end
        off += 48
    return out


def big_entry_offset(big_path: str, entry_name: str):
    """Return (file_offset, size) of a BIG entry without reading its payload."""
    with open(big_path, "rb") as fh:
        head = fh.read(16)
        if head[:4] != b"BIG4":
            raise SystemExit(f"{big_path}: not a BIG4 archive")
        count, index_size = struct.unpack_from(">II", head, 8)
        fh.seek(16)
        index = fh.read(index_size)
    pos = 0
    for _ in range(count):
        offset, size = struct.unpack_from(">II", index, pos)
        pos += 8
        end = index.find(b"\0", pos)
        name = index[pos:end].decode("latin1")
        pos = end + 1
        if name == entry_name:
            return offset, size
    raise SystemExit(f"{big_path}: entry {entry_name!r} not found")


def read_payload(fh, bin_file_offset: int, record_offset: int, size: int):
    # `record_offset` already includes the 4-byte stream header (read_records
    # starts its running sum at 4); adding another 4 shifts every W3D header
    # by one u32 and the runtime silently rejects the mesh.
    fh.seek(bin_file_offset + record_offset)
    blob = fh.read(size)
    if len(blob) != size:
        raise SystemExit(f"short read at {record_offset}: {len(blob)} of {size}")
    return blob


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--wb-big", required=True, help="WBData.big / WBData_12.big")
    ap.add_argument("--manifest", required=True, help="decoded data\\worldbuilder.manifest")
    ap.add_argument("--object-list", required=True, help="native_probe objectlist output")
    ap.add_argument("--base", help="optional existing RA3MPK05 pack to extend")
    ap.add_argument("--out", required=True)
    args = ap.parse_args()

    records = read_records(args.manifest)
    by_name = {}
    for type_hash, name, offset, size in records:
        by_name.setdefault(name.lower(), (type_hash, offset, size))
    print(f"manifest: {len(records)} records, {len(by_name)} names", flush=True)

    bin_offset, bin_size = big_entry_offset(args.wb_big, "data\\worldbuilder.bin")
    print(f"worldbuilder.bin at {bin_offset}, {bin_size} bytes", flush=True)

    names = []
    for line in open(args.object_list, errors="replace"):
        name = line.split("|", 1)[0].strip()
        if name and name not in names:
            names.append(name)
    print(f"object list: {len(names)} unique types", flush=True)

    entries = []
    if args.base:
        _, entries = read_pack(args.base)
        print(f"base pack: {len(entries)} entries", flush=True)
    existing = {e.kind.lower() for e in entries}

    added = 0
    with_textures = 0
    unresolved = []
    with open(args.wb_big, "rb") as fh:
        for name in names:
            key = name.lower()
            if key in existing:
                continue
            mesh = by_name.get("w3dmesh:" + key)
            if not mesh:
                unresolved.append(name)
                continue
            mesh_blob = read_payload(fh, bin_offset, mesh[1], mesh[2])
            tex_blob = b""
            hier_blob = b""
            for suffix in ("", "_d", "01", "02"):
                tex = by_name.get("texture:" + key + suffix)
                if tex and tex[0] == TAG_TEXTURE and not key.endswith(NON_COLOR):
                    tex_blob = read_payload(fh, bin_offset, tex[1], tex[2])
                    with_textures += 1
                    break
            for candidate in (key + "_skl", key):
                hier = by_name.get("w3dhierarchy:" + candidate)
                if hier and hier[0] == TAG_HIER:
                    hier_blob = read_payload(fh, bin_offset, hier[1], hier[2])
                    break
            entries.append(PackEntry(name, mesh_blob, tex_blob, hier_blob, []))
            existing.add(key)
            added += 1

    with open(args.out, "wb") as fh:
        fh.write(b"RA3MPK05")
        fh.write(struct.pack("<I", len(entries)))
        for entry in entries:
            kind = entry.kind.encode("latin1")
            fh.write(struct.pack("<H", len(kind)))
            fh.write(kind)
            fh.write(struct.pack("<III", len(entry.mesh), len(entry.tex), len(entry.hier)))
            fh.write(struct.pack("<H", len(entry.clips)))
            for clip_name, blob in entry.clips:
                encoded = clip_name.encode("latin1")
                fh.write(struct.pack("<IH", len(blob), len(encoded)))
                fh.write(encoded)
        for entry in entries:
            fh.write(entry.mesh)
            fh.write(entry.tex)
            fh.write(entry.hier)
            for _, blob in entry.clips:
                fh.write(blob)

    print(f"wrote {args.out}: {len(entries)} entries, +{added} decorations, "
          f"{with_textures} with texture, {len(unresolved)} unresolved", flush=True)
    for name in unresolved[:12]:
        print(f"  no worldbuilder mesh: {name}", flush=True)
    if len(unresolved) > 12:
        print(f"  ... and {len(unresolved) - 12} more", flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
