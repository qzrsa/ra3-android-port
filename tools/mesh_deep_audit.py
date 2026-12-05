"""Per-part look inside a model pack entry: does each part carry UVs?

`mesh_audit.py` answers "where is it and how big is it". This answers "will the
shader have anything to sample" - the failure that turns a building into a
stack of flat black boxes without any of the size flags firing:

    uvs=0        the part has no t0 stream, so every vertex reads one texel
    nrm=0        no n0 stream; lighting falls back to the facet normal
    uv-out       UVs leave 0..1 (a 512 sheet sampled at 2.0 shows one corner)

usage: python tools/mesh_deep_audit.py <pack.pak> [type-substring]
"""
import importlib.util
import os
import struct
import sys

HERE = os.path.dirname(os.path.abspath(__file__))


def _load(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


audit = _load("mesh_audit_mod", os.path.join(HERE, "mesh_audit.py"))
rd = lambda m, o: struct.unpack_from("<I", m, o)[0]


def slots(decl):
    """Split a W3D vertex declaration into {name: (offset, kind, count)}.

    The declaration is a space separated list of `name:offset:type` triples,
    e.g. `p0:00:3f32 n0:18:3f32 g0:34:3f32 t0:48:2f32 b0:40:3f32`
    (offsets are hex, the type carries the component count and a trailing
    `n` when the stream is normalised).
    """
    out = {}
    for tok in decl.split(" "):
        parts = tok.split(":")
        if len(parts) != 3:
            continue
        name, off, typ = parts
        n = 0
        i = 0
        while i < len(typ) and typ[i].isdigit():
            n = n * 10 + int(typ[i])
            i += 1
        if n == 0 or i >= len(typ):
            continue
        out[name] = (int(off, 16), typ[i], n)
    return out


def main():
    pack = sys.argv[1]
    want = sys.argv[2].lower() if len(sys.argv) > 2 else ""
    print("%-34s %-4s %-6s %-6s %-6s %s" %
          ("type", "part", "verts", "uvs", "nrm", "uv bbox"))
    for kind, meshes, _t, _h, _c in audit.read_pack(pack):
        if want and want not in kind.lower():
            continue
        for pi, m in enumerate(meshes):
            if not m:
                print("%-34s %-4d empty" % (kind[:34], pi))
                continue
            vs = rd(m, 4)
            vc = rd(m, vs)
            stride = rd(m, vs + 4)
            vd = rd(m, vs + 8)
            decl_off = rd(m, vs + 16)
            decl = ""
            if decl_off < len(m):
                end = m.find(b"\0", decl_off)
                decl = m[decl_off:end if end > 0 else len(m)].decode("latin1")
            sl = slots(decl)
            uvn = nrmn = 0
            umin = vmin = 1e9
            umax = vmax = -1e9
            for i in range(vc):
                o = vd + i * stride
                if "t0" in sl:
                    off, k, _n = sl["t0"]
                    p = m[o + off:o + off + 8]
                    if k == "f":
                        u, v = struct.unpack_from("<2f", p, 0)
                    elif k == "s":
                        u, v = struct.unpack_from("<2H", p, 0)
                        u, v = u / 65535.0, v / 65535.0
                    else:
                        u, v = p[0] / 255.0, p[1] / 255.0
                    uvn += 1
                    umin = min(umin, u)
                    umax = max(umax, u)
                    vmin = min(vmin, v)
                    vmax = max(vmax, v)
                if "n0" in sl:
                    nrmn += 1
            box = "" if uvn == 0 else "u %6.3f..%6.3f  v %6.3f..%6.3f" % (umin, umax, vmin, vmax)
            print("%-34s %-4d %-6d %-6d %-6d %s%s" %
                  (kind[:34], pi, vc, uvn, nrmn, box,
                   "  <- no uv" if uvn == 0 else ""))
            if uvn and (umin < -0.01 or umax > 1.01 or vmin < -0.01 or vmax > 1.01):
                print("%-34s %-4s declaration %s" % ("", "", decl))


if __name__ == "__main__":
    main()
