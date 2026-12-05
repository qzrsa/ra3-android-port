"""Pull one model pack entry back out into raw W3D blobs.

The host probe works on `.raw` payloads (mesh / hierarchy / animation), while
the packs the app loads are RA3MPK06 containers. This is the bridge: dump the
blobs of one entry so `skinmesh` and `animplay` can be pointed at them.

usage: python tools/pak_entry_raw.py <pack.pak> <type> <outdir>
"""
import importlib.util
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))


def _load(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


audit = _load("mesh_audit_mod", os.path.join(HERE, "mesh_audit.py"))


def main():
    pack, want, outdir = sys.argv[1], sys.argv[2], sys.argv[3]
    os.makedirs(outdir, exist_ok=True)
    for kind, meshes, texb, hier, clips in audit.read_pack(pack):
        if kind != want:
            continue
        for i, m in enumerate(meshes):
            open(os.path.join(outdir, "mesh%d.raw" % i), "wb").write(m)
        if texb:
            open(os.path.join(outdir, "tex.dds"), "wb").write(texb)
        if hier:
            open(os.path.join(outdir, "hier.raw"), "wb").write(hier)
        for name, blob in clips:
            open(os.path.join(outdir, name + ".raw"), "wb").write(blob)
        print("%s: %d parts, tex=%d, hier=%d, clips=%s"
              % (kind, len(meshes), len(texb), len(hier), [n for n, _ in clips]))
        return
    raise SystemExit("no entry named " + want)


if __name__ == "__main__":
    main()
