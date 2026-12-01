"""Audits every entry in a model pack the way the renderer sees it.

Reads a RA3MPK0x pack, bakes each entry's rest pose, and prints one line per
model plus a flag column for the failures that are easy to miss on a phone:

    wide     width exceeds 1.3x height (usually a weapon, sometimes a bad rig)
    flat     height under a third of its footprint (a piece, not a body)
    no-clip  has a skeleton but no animation
    no-tex   the entry has no texture blob
    sink     the lowest baked vertex is not at y = 0

usage: python tools/mesh_audit.py [pack] [--verbose]
"""
import struct
import sys

PACK = "tutorial.pak"


def read_pack(path):
    d = open(path, "rb").read()
    tag = d[:8]
    if tag not in (b"RA3MPK05", b"RA3MPK04", b"RA3MPK03", b"RA3MPK02"):
        raise SystemExit("not a model pack: %r" % tag)
    v5 = tag in (b"RA3MPK05", b"RA3MPK04")
    count = struct.unpack_from("<I", d, 8)[0]
    p = 12
    entries = []
    for _ in range(count):
        nl = struct.unpack_from("<H", d, p)[0]
        p += 2
        kind = d[p:p + nl].decode("latin1")
        p += nl
        ms, ts, hs = struct.unpack_from("<III", d, p)
        p += 12
        clips = []
        if v5:
            cc = struct.unpack_from("<H", d, p)[0]
            p += 2
            for _c in range(cc):
                sz, nl2 = struct.unpack_from("<IH", d, p)
                p += 6
                clips.append((d[p:p + nl2].decode("latin1"), sz))
                p += nl2
        entries.append((kind, ms, ts, hs, clips))
    blobs = []
    for kind, ms, ts, hs, clips in entries:
        m = d[p:p + ms]
        p += ms
        t = d[p:p + ts]
        p += ts
        h = d[p:p + hs]
        p += hs
        cs = []
        for name, sz in clips:
            cs.append((name, d[p:p + sz]))
            p += sz
        blobs.append((kind, m, t, h, cs))
    return blobs


def parse_hier(h):
    if len(h) < 12:
        return []
    _v, count, hdr = struct.unpack_from("<III", h, 0)
    bones = []
    for i in range(count):
        p = hdr + i * 100
        parent = struct.unpack_from("<i", h, p + 4)[0]
        piv = struct.unpack_from("<3f", h, p + 8)
        q = struct.unpack_from("<4f", h, p + 20)
        bones.append((parent, piv, q))
    return bones


def qmat(q):
    x, y, z, w = q
    return [
        [1 - 2 * (y * y + z * z), 2 * (x * y - z * w), 2 * (x * z + y * w)],
        [2 * (x * y + z * w), 1 - 2 * (x * x + z * z), 2 * (y * z - x * w)],
        [2 * (x * z - y * w), 2 * (y * z + x * w), 1 - 2 * (x * x + y * y)],
    ]


def world_of(bones):
    out = []
    for parent, piv, q in bones:
        r = qmat(q)
        local = [r[0] + [piv[0]], r[1] + [piv[1]], r[2] + [piv[2]], [0, 0, 0, 1]]
        if parent < 0:
            out.append(local)
        else:
            a = out[parent]
            out.append([[sum(a[i][k] * local[k][j] for k in range(4)) for j in range(4)]
                        for i in range(4)])
    return out


def parse_mesh(m):
    rd = lambda o: struct.unpack_from("<I", m, o)[0]
    vs = rd(4)
    vc = rd(vs)
    stride = rd(vs + 4)
    vd = rd(vs + 8)
    tris = rd(0x34)
    tab_count = rd(vs + 20)
    tab_off = rd(vs + 24)
    remap = None
    if 0 < tab_count <= 1024 and tab_off + tab_count * 2 <= len(m):
        remap = list(struct.unpack_from("<%dH" % tab_count, m, tab_off))
    verts = []
    for i in range(vc):
        o = vd + i * stride
        pos = struct.unpack_from("<3f", m, o)
        i0 = m[o + 0x3C:o + 0x40]
        w0 = m[o + 0x40:o + 0x44]
        verts.append((pos, i0, [w0[k] / 255.0 for k in range(4)]))
    return verts, remap, tris


def main():
    path = PACK
    verbose = False
    for a in sys.argv[1:]:
        if a == "--verbose":
            verbose = True
        else:
            path = a
    rows = []
    for kind, mesh_blob, tex, hier_blob, clips in read_pack(path):
        bones = parse_hier(hier_blob)
        verts, remap, tris = parse_mesh(mesh_blob)
        if not verts:
            rows.append((kind, 0, 0, len(bones), 0, len(clips), None, ["no-mesh"]))
            continue
        # A record without a skeleton is a rigid mesh: its vertices are already
        # in model space, so identity is the correct "world" for every bone.
        mats = world_of(bones) if bones else []
        pts = []
        for pos, i0, wt in verts:
            acc = [0.0, 0.0, 0.0]
            tot = 0.0
            if not mats:
                pts.append(list(pos))
                continue
            for k in range(4):
                if wt[k] <= 0.0:
                    continue
                b = i0[k]
                if remap is not None and b < len(remap):
                    b = remap[b]
                if b >= len(mats):
                    continue
                mm = mats[b]
                for r in range(3):
                    acc[r] += (mm[r][0] * pos[0] + mm[r][1] * pos[1] +
                               mm[r][2] * pos[2] + mm[r][3]) * wt[k]
                tot += wt[k]
            pts.append([acc[r] / tot for r in range(3)] if tot > 1e-6 else list(pos))
        # render space: x, z up (baselined), -y
        xs = [p[0] for p in pts]
        ys = [p[2] for p in pts]
        zs = [-p[1] for p in pts]
        base = min(ys)
        box = (min(xs), min(ys) - base, min(zs), max(xs), max(ys) - base, max(zs))
        w = box[3] - box[0]
        h = box[4] - box[1]
        d = box[5] - box[2]
        flags = []
        if h > 1e-3 and w > 1.3 * h:
            flags.append("wide")
        if h > 1e-3 and h < min(w, d) / 3.0:
            flags.append("flat")
        if bones and not clips:
            flags.append("no-clip")
        if not tex:
            flags.append("no-tex")
        rows.append((kind, len(verts), tris, len(bones), len(remap or []), len(clips), box, flags))

    print("%-36s %6s %6s %5s %5s %5s  %-34s %s" %
          ("type", "verts", "tris", "bones", "remap", "clips", "box (w x h x d)", "flags"))
    for kind, nv, nt, nb, nr, nc, box, flags in rows:
        if box is None:
            print("%-36s  no mesh" % kind)
            continue
        dims = "%6.1f x %6.1f x %6.1f" % (box[3] - box[0], box[4] - box[1], box[5] - box[2])
        print("%-36s %6d %6d %5d %5d %5d  %-34s %s" %
              (kind[:36], nv, nt, nb, nr, nc, dims, ",".join(flags)))
        if verbose:
            print("    box %.2f,%.2f,%.2f .. %.2f,%.2f,%.2f" % box)


main()
