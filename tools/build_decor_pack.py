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

from anim_pack import PackEntry, read_pack, write_pack

TAG_TEXTURE = 0x21E727DA
TAG_MESH = 0xC2B1A262
TAG_HIER = 0x61D7EA40
NON_COLOR = ("_nrm", "_spm", "_srm", "_elec", "_col")

# Container parts that must not be drawn:
#   *contact_point  - placement helpers baked next to walls, invisible in game
#   *fill           - the "damaged / under construction" body, a near duplicate
#                     of the CIV skin sitting in the same box
#   night_glow      - emissive window overlay, would double-render every pane
SKIP_PART = ("contact_point", "fill", "night_glow")

# Props whose map name is the city's sidewalk slab. RA3 ships six segment
# meshes; the map names its own (StPetersburgSidewalk01, HavanaSidewalk04 ...)
# and no GameObject record ties the two together, so the city prefix is the
# only handle: St Petersburg build, Havana build, Santa Monica (Allied), Cannes.
SIDEWALK_BY_CITY = (
    ("stpetersburg", "st_sidewalksegment01"),
    ("havana", "hb_sidewalksegment01"),
    ("santamonic", "am_sidewalksegment01"),
    ("cannes", "th_sidewalksegment01"),
)
SIDEWALK_FALLBACK = "st_sidewalksegment01"

# Map-type city prefixes. The WorldBuilder names scenery per city, and the
# texture family uses a two letter code: St Petersburg -> ST, Havana -> HV,
# Santa Monica -> AM, Cannes -> TH.
CITY_CODE = (
    ("stpetersburg", "st"),
    ("leningrad", "st"),
    ("havana", "hv"),
    ("santamonic", "am"),
    ("cannes", "th"),
)

# Street furniture has no sheet of its own; the city paints all of it out of a
# shared props atlas. The list names the props seen so far - the Leningrad pass
# covered benches and signs, the Cannes pass added crates, drums, sandbags,
# poolside cloth and harbour clutter.
PROP_NOUNS = {
    "mailbox", "trashcan", "bench", "light", "sign", "busstop", "vendorcart",
    "hydrant", "treegrate", "phone", "kiosk", "newspaper", "planter", "table",
    "chainbarrier", "barrier", "crate", "barrel", "sovietcrate", "oildrum",
    "sovietoildrum", "sandbags", "towel", "tennisnet", "volleynet", "net",
    "cargocontainer", "container", "streetlight", "portstructure", "pipes",
    "underseapowerpipes", "fence", "sovietfence", "pallet", "rack", "shelf",
    "umbrella", "chair", "lounger", "cooler", "bbq",
}

# Greenery and rocks repeat across cities with the same noun, so a texture from
# another city's set is a better stand-in than a flat colour.
SHARED_NOUNS = {"tree", "bush", "plant", "grass", "rocks", "smallrocks", "flower",
                "flowers", "shrub", "sidewalk", "fern", "palm", "ivy", "vine",
                "cactus", "largerocks", "hedge", "reeds"}

# Shared props atlases, in the order the writer should prefer them. Cities that
# ship no atlas of their own borrow their region's: the Cannes and Santa Monica
# maps are painted from the same Mediterranean sheets.
ATLAS_SUFFIXES = ("props01", "props02", "props03", "props04", "sovietprops01",
                  "deckprops", "allyprops01", "alliedprops01")
REGION_ATLAS = {"ca": "th", "gi": "gi", "cs": "cs", "sp": "sp", "yu": "yu"}

# Nouns whose objects are structures rather than clutter: they are never
# repainted from a props atlas, because a crate sheet on a facade reads worse
# than the renderer's flat category colour.
KEEP_FLAT = ("building", "wall", "road", "terrain", "water", "bridge", "house",
             "hotel", "tower", "dome", "station", "depot", "fort", "gate",
             "pier", "cliff", "rockwall", "billboard")

# Noun rewrites that the asset team spelled differently between the object and
# the sheet it uses.
NOUN_ALIAS = {
    "shuttlebuilding": "shuttle",
    "seawallpiece": "wallpiece",
    # ST_WALL01..08 are the fortress' stone walls; the only St Petersburg wall
    # sheet is ST_WallPiece01, which is what the pieces are painted with.
    "wall": "wallpiece",
    "smallrocks": "rocks",
}


def split_name(name: str):
    """('st', 'statue', 4) for 'ST_STATUE04' - city code, noun, trailing index."""
    low = name.lower()
    parts = [p for p in low.replace("-", "_").split("_") if p]
    if not parts:
        return "", "", 0
    code = parts[0]
    rest = "".join(parts[1:])
    digits = ""
    while rest and rest[-1].isdigit():
        digits = rest[-1] + digits
        rest = rest[:-1]
    return code, rest, int(digits) if digits else 0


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


def build_texture_index(records):
    """(name -> record) plus (city code, noun) -> [names] for fuzzy lookups."""
    by_low = {}
    by_noun = {}
    for type_hash, name, offset, size in records:
        low = name.lower()
        if not low.startswith("texture:") or type_hash != TAG_TEXTURE:
            continue
        stem = name[8:]
        if stem.lower().endswith(NON_COLOR):
            continue
        by_low[stem.lower()] = (type_hash, offset, size)
        code, noun, _idx = split_name(stem)
        by_noun.setdefault((code, noun), []).append(stem.lower())
    for names in by_noun.values():
        names.sort()
    return by_low, by_noun


def atlas_for(code: str, tex_by_low, any_city: bool = False) -> str:
    """Shared props atlas for a city, then its region, then any city's."""
    for city in (code, REGION_ATLAS.get(code, "")):
        if not city:
            continue
        for suffix in ATLAS_SUFFIXES:
            name = "%s_%s" % (city, suffix)
            if name in tex_by_low:
                return name
    if not any_city:
        return ""
    for name in sorted(tex_by_low):
        if any(name.endswith("_" + suffix) for suffix in ATLAS_SUFFIXES):
            return name
    return ""


def pick_texture(key: str, tex_by_low, tex_by_noun) -> str:
    """Best diffuse sheet for a map object type, or "" when nothing fits.

    Order matters: an exact sheet always wins, then the same city's sheet for
    the same noun (`ST_STATUE04` -> `ST_Statue01`, every street segment shares
    `ST_StreetSegment03`), then the city's shared props atlas (`ST_Props01`),
    and finally - only for greenery and rocks - any city's sheet with that
    noun, because a Havana bush beats a flat green cube.
    """
    key = key.lower()
    for suffix in ("", "_d", "01", "_01", "02", "_02", "03"):
        name = key + suffix
        if name in tex_by_low:
            return name
    if "sidewalk" in key:
        code = next((c for city, c in CITY_CODE if key.startswith(city)), "")
        for n in range(1, 7):
            if code:
                name = "%s_sidewalk%02d" % (code, n)
                if name in tex_by_low:
                    return name
        # No sheet for this city's slabs; any city's paving beats flat grey.
        for n in range(1, 7):
            for fallback in ("st_sidewalk%02d" % n, "cs_sidewalk%02d" % n,
                             "fi_sidewalk%02d" % n):
                if fallback in tex_by_low:
                    return fallback
    code, noun, _idx = split_name(key)
    for candidate in (noun, NOUN_ALIAS.get(noun, noun)):
        same_city = tex_by_noun.get((code, candidate))
        if same_city:
            return same_city[0]
    noun = NOUN_ALIAS.get(noun, noun)
    if noun in PROP_NOUNS:
        atlas = atlas_for(code, tex_by_low)
        if atlas:
            return atlas
    if noun in SHARED_NOUNS:
        for (other, other_noun) in sorted(tex_by_noun):
            if other_noun == noun:
                return tex_by_noun[(other, other_noun)][0]
    # Last resort for clutter whose noun we have never seen: the region's props
    # atlas paints more or less every small prop in the game, and a wrong atlas
    # still reads as "street furniture" while flat grey reads as a missing
    # asset. Structures are excluded - their own sheet exists, and a crate
    # atlas on a facade would be worse than the category colour.
    if not any(word in noun for word in KEEP_FLAT):
        atlas = atlas_for(code, tex_by_low, any_city=True)
        if atlas:
            return atlas
    return ""


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--wb-big", required=True, help="WBData.big / WBData_12.big")
    ap.add_argument("--manifest", required=True, help="decoded data\\worldbuilder.manifest")
    ap.add_argument("--object-list", required=True, help="native_probe objectlist output")
    ap.add_argument("--base", help="optional existing RA3MPK05 pack to extend")
    ap.add_argument("--out", required=True)
    ap.add_argument("--verbose", action="store_true", help="print every sheet choice")
    args = ap.parse_args()

    records = read_records(args.manifest)
    by_name = {}
    for type_hash, name, offset, size in records:
        by_name.setdefault(name.lower(), (type_hash, offset, size))
    tex_by_low, tex_by_noun = build_texture_index(records)
    print(f"manifest: {len(records)} records, {len(by_name)} names, "
          f"{len(tex_by_low)} diffuse sheets", flush=True)

    # The WorldBuilder store names its payload like the shipping one - both use
    # data\static.bin - so try the plain name before the older spelling.
    bin_name = None
    for candidate in ("data\\static.bin", "data\\worldbuilder.bin"):
        try:
            bin_offset, bin_size = big_entry_offset(args.wb_big, candidate)
            bin_name = candidate
            break
        except SystemExit:
            continue
    if bin_name is None:
        raise SystemExit(f"{args.wb_big}: no static.bin or worldbuilder.bin entry")
    print(f"{bin_name} at {bin_offset}, {bin_size} bytes", flush=True)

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

    all_names = list(by_name)
    part_prefix = {}
    for name in all_names:
        if not name.startswith("w3dmesh:"):
            continue
        dot = name.find(".", 8)
        if dot > 0:
            part_prefix.setdefault(name[8:dot], []).append(name)
    # Every stem a mesh can be addressed by: containers ("ST_BUILDING01") and
    # single records ("ST_STATUE01") alike.
    all_stems = sorted(part_prefix) + sorted(
        n[8:] for n in all_names
        if n.startswith("w3dmesh:") and "." not in n[8:])

    def parts_for(stem: str):
        """Container parts of `stem`, minus helpers, in a stable order."""
        chosen = []
        for name in sorted(part_prefix.get(stem, [])):
            part = name.split(".", 1)[1]
            if any(word in part for word in SKIP_PART):
                continue
            chosen.append(name)
        return chosen

    def resolve(key: str):
        """(list of mesh record names, texture stem) for a map object type."""
        single = by_name.get("w3dmesh:" + key)
        if single:
            return ["w3dmesh:" + key], key
        parts = parts_for(key)
        if parts:
            return parts, key
        # Map types such as ST_building05_01 are skins of the base container;
        # the suffix picks the diffuse sheet, not another mesh.
        for tail in ("_01", "_02", "_03", "_04", "_05"):
            if key.endswith(tail):
                base = key[: -len(tail)]
                parts = parts_for(base)
                if parts:
                    return parts, key
                if by_name.get("w3dmesh:" + base):
                    return ["w3dmesh:" + base], key
        if "sidewalk" in key:
            for city, segment in SIDEWALK_BY_CITY:
                if key.startswith(city) and by_name.get("w3dmesh:" + segment):
                    return ["w3dmesh:" + segment], key
            if by_name.get("w3dmesh:" + SIDEWALK_FALLBACK):
                return ["w3dmesh:" + SIDEWALK_FALLBACK], key
        # Some map types drop the city prefix the mesh keeps:
        # `ObservationPostTechStructure` vs `NUObservationPostTechStructure`,
        # `OilDerrick` vs `NBOILDERRICK`. Match on the stem's tail and only
        # accept a unique hit, so nothing is guessed between candidates.
        for candidate in (key,):
            if len(candidate) < 6:
                continue
            tails = [s for s in all_stems if s.endswith(candidate)]
            if len(tails) != 1:
                continue
            stem = tails[0]
            parts = parts_for(stem)
            if parts:
                return parts, key
            if by_name.get("w3dmesh:" + stem):
                return ["w3dmesh:" + stem], key
        # Props assembled from separately named pieces rather than parts of one
        # container: `SA_Billboard01` is `SA_BILLBOARDBOT` + `MID` + `UPP`. Only
        # accept a group whose remainders are short and purely alphabetic, so
        # `ST_WALL01..08` (numbered siblings) never collapses into one object.
        base = key.rstrip("0123456789")
        if len(base) >= 6 and base != key:
            group = [s for s in all_stems
                     if s.startswith(base) and s != base
                     and s[len(base):].isalpha() and len(s) - len(base) <= 6]
            if len(group) >= 2:
                names = []
                for stem in sorted(group):
                    names.extend(parts_for(stem) or
                                 (["w3dmesh:" + stem] if by_name.get("w3dmesh:" + stem) else []))
                if names:
                    return names, key
        return [], key

    added = 0
    with_textures = 0
    multi_part = 0
    unresolved = []
    with open(args.wb_big, "rb") as fh:
        for name in names:
            key = name.lower()
            if key in existing:
                continue
            mesh_names, tex_key = resolve(key)
            if not mesh_names:
                unresolved.append(name)
                continue
            meshes = []
            for mesh_name in mesh_names:
                rec = by_name.get(mesh_name)
                if not rec:
                    continue
                meshes.append(read_payload(fh, bin_offset, rec[1], rec[2]))
            if not meshes:
                unresolved.append(name)
                continue
            if len(meshes) > 1:
                multi_part += 1
            tex_blob = b""
            hier_blob = b""
            tex_name = pick_texture(tex_key, tex_by_low, tex_by_noun)
            if tex_name:
                rec = tex_by_low[tex_name]
                tex_blob = read_payload(fh, bin_offset, rec[1], rec[2])
                with_textures += 1
                if args.verbose and tex_name.lower() != tex_key:
                    print(f"  sheet {name} <- {tex_name}", flush=True)
            for candidate in (key + "_skl", key):
                hier = by_name.get("w3dhierarchy:" + candidate)
                if hier and hier[0] == TAG_HIER:
                    if len(meshes) == 1:
                        hier_blob = read_payload(fh, bin_offset, hier[1], hier[2])
                    break
            entries.append(PackEntry(name, meshes, tex_blob, hier_blob, []))
            existing.add(key)
            added += 1

    write_pack(args.out, entries)

    print(f"wrote {args.out}: {len(entries)} entries, +{added} decorations "
          f"({multi_part} multi-part), {with_textures} with texture, "
          f"{len(unresolved)} unresolved", flush=True)
    for name in unresolved:
        print(f"  no worldbuilder mesh: {name}", flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
