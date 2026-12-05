"""Decode the texture blobs a model pack carries, one PNG per entry.

`tools/inspect_pak_tex.py` does the same job but only understands the
RA3MPK05 header, where an entry holds one mesh. Packs are now RA3MPK06
(part counts), so this reuses `mesh_audit.read_pack` for the container and
`inspect_pak_tex.decode_dds` for the pixels - the two halves already exist,
they just had no way of meeting.

usage: python tools/dump_pak_tex.py <pack.pak> <outdir> [type-substring]
"""
import importlib.util
import os
import sys

from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))


def _load(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


audit = _load("mesh_audit_mod", os.path.join(HERE, "mesh_audit.py"))
tex = _load("inspect_pak_tex_mod", os.path.join(HERE, "inspect_pak_tex.py"))


def main():
    pack = sys.argv[1]
    outdir = sys.argv[2]
    want = sys.argv[3].lower() if len(sys.argv) > 3 else ""
    os.makedirs(outdir, exist_ok=True)
    done = 0
    for kind, _meshes, texblob, _hier, _clips in audit.read_pack(pack):
        if want and want not in kind.lower():
            continue
        if not texblob:
            print("%-34s no texture" % kind)
            continue
        dec = tex.decode_dds(texblob)
        if not dec:
            print("%-34s undecodable (%d bytes)" % (kind, len(texblob)))
            continue
        im, fmt = dec
        # How much of the sheet is actually painted: a sheet that is 90% black
        # is what turns a building into a stack of dark boxes on screen.
        px = im.convert("RGBA").getdata()
        n = im.width * im.height
        lum = 0.0
        dark = 0
        clear = 0
        for r, g, b, a in px:
            if a < 8:
                clear += 1
                continue
            v = (r * 299 + g * 587 + b * 114) // 1000
            lum += v
            if v < 24:
                dark += 1
        opaque = n - clear
        path = os.path.join(outdir, kind + ".png")
        im.save(path)
        print("%-34s %4dx%-4s %-4s  mean %5.1f  dark %5.1f%%  clear %5.1f%%"
              % (kind, im.width, im.height, fmt,
                 lum / max(1, opaque), 100.0 * dark / max(1, opaque),
                 100.0 * clear / n))
        done += 1
    print("%d textures -> %s" % (done, outdir))


if __name__ == "__main__":
    main()
