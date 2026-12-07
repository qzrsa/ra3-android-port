# V120 probe: TriggerAreas + WaypointsList structure verification across maps.
import sys, struct, os, tempfile
sys.path.insert(0, os.path.dirname(__file__))
from map_chunks import load_inner
from scan_textures import refpack_expand
from big_tool import BigArchive


def load_inner2(path):
    """Tolerant loader: RefPack wrapped either bare or behind an EAR\\0 tag."""
    try:
        return load_inner(path)
    except ValueError:
        raw = open(path, "rb").read()
        if raw[:4] == b"EAR\x00":
            return refpack_expand(raw[8:])
        if raw[:4] == b"CkMp":
            return raw[4:]
        return raw


def get_chunks(inner):
    nnames, = struct.unpack_from("<I", inner, 0)
    pos = 4
    names = {}
    for i in range(nnames, 0, -1):
        ln = inner[pos]
        names[i] = inner[pos+1:pos+1+ln].decode("ascii", "replace")
        pos += 1 + ln + 4
    out = {}
    while pos + 10 <= len(inner):
        idx, ver, size = struct.unpack_from("<IHI", inner, pos)
        pos += 10
        out[names.get(idx, f"?{idx}")] = inner[pos:pos+size]
        pos += size
    return out


def parse_areas(d):
    count, = struct.unpack_from("<I", d, 0)
    pos = 4
    recs = []
    for r in range(count):
        nl, = struct.unpack_from("<H", d, pos); pos += 2
        name = d[pos:pos+nl].decode("ascii", "replace"); pos += nl
        pad, unk, npts = struct.unpack_from("<HII", d, pos); pos += 10
        pts = list(struct.unpack_from(f"<{2*npts}f", d, pos)); pos += 8*npts
        flag, = struct.unpack_from("<I", d, pos); pos += 4
        recs.append((name, pad, unk, npts, pts, flag))
    return count, recs, pos, len(d)


def parse_wps(d):
    count, = struct.unpack_from("<I", d, 0)
    if len(d) < 4 + 8*count:
        return count, None, len(d)
    vals = struct.unpack_from(f"<{2*count}I", d, 4)
    return count, vals, len(d)


maps = ["build/probe/cannes.map"]
for big in ("build/probe/s01.big", "build/probe/tutorial.big"):
    ar = BigArchive(big)
    for e in ar.entries:
        if e["name"].endswith(".map"):
            p = os.path.join(tempfile.gettempdir(), "m2.map")
            open(p, "wb").write(ar.read_entry(e))
            maps.append(p)

for path in maps:
    tag = os.path.basename(path)
    try:
        ch = get_chunks(load_inner2(path))
    except Exception as ex:
        print(f"{tag}: load fail {ex}")
        continue
    if "TriggerAreas" in ch:
        count, recs, pos, sz = parse_areas(ch["TriggerAreas"])
        print(f"== {tag} TriggerAreas: {count} recs, {pos}/{sz} "
              f"{'OK' if pos == sz else 'MISMATCH'}")
        for name, pad, unk, npts, pts, flag in recs[:6]:
            xs = [round(v, 1) for v in pts[::2]]
            ys = [round(v, 1) for v in pts[1::2]]
            print(f"   {name!r} pad={pad} unk={unk} npts={npts} flag={flag}")
            print(f"     xs={xs}")
            print(f"     ys={ys}")
    else:
        print(f"== {tag}: no TriggerAreas")
    if "WaypointsList" in ch:
        c, vals, sz = parse_wps(ch["WaypointsList"])
        exp = 4 + 8*c
        print(f"   WaypointsList: {c} entries, {exp}/{sz} "
              f"{'OK' if exp == sz else 'MISMATCH'}")
        if vals:
            print(f"   pairs: {list(vals[:8])}... max={max(vals)}")
    print()
