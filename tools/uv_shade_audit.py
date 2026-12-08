"""Measure what colour a model will actually render, before anyone runs the app.

`dump_pak_tex.py` judges the whole sheet, but a model only ever shows the part of
the sheet its UVs land on: a building whose UVs sit in the corner of a 512x512
atlas that happens to be black will read as black on screen while the sheet's
own average looks healthy. This samples the sheet AT the mesh's UVs, so the
number reported is the colour a player would see.

Three columns decide whether an entry is wrong:

  mean    average luminance of the sampled texels, 0-255
  dark    share of samples below 24 - the "black hole" signature
  uniq    distinct sampled texels; a handful means the UVs collapsed onto one
          spot and the model is flat-colour no matter how good the sheet is

A reference row also samples with v flipped, because the shader does `1.0 - v`
and a wrong-handed V shows up as "the detail is there but in the wrong place".

usage: python tools/uv_shade_audit.py <pack.pak> [type-substring]
"""
import importlib.util
import os
import re
import struct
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


def uv_offset(m):
    """Byte offset of the t0 stream, read out of the W3D declaration string."""
    p = m.find(b"p0:")
    if p < 0:
        return None
    e = m.find(b"\x00", p)
    hit = re.search(r"\bt0:([0-9A-Fa-f]{2}):", m[p:e].decode("latin1", "replace"))
    return int(hit.group(1), 16) if hit else None


def vert_section(m):
    vs = struct.unpack_from("<I", m, 4)[0]
    vc, stride, vd = struct.unpack_from("<III", m, vs)
    return vc, stride, vd


def sample(px, w, h, uvs, flip):
    lum = 0.0
    dark = 0
    clear = 0
    seen = set()
    n = 0
    for u, v in uvs:
        v = 1.0 - v if flip else v
        x = int(u * (w - 1)) % w
        y = int((1.0 - v) * (h - 1)) % h
        r, g, b, a = px[x, y]
        if a < 8:
            # An uncovered texel: the atlas has nothing painted here, so no
            # artist ever aimed a face at it. This is the honest signal for a
            # wrong V handedness - much better than brightness, because a
            # legitimately dark sheet (night clubs, bunkers) is not a bug.
            clear += 1
            seen.add((0, 0, 0))
            n += 1
            continue
        l = (r * 299 + g * 587 + b * 114) // 1000
        lum += l
        if l < 24:
            dark += 1
        seen.add((r >> 3, g >> 3, b >> 3))
        n += 1
    if not n:
        return None
    return lum / n, 100.0 * dark / n, len(seen), 100.0 * clear / n


def main():
    pack = sys.argv[1]
    want = sys.argv[2].lower() if len(sys.argv) > 2 else ""
    rows = []
    for kind, meshes, texblob, _h, _c in audit.read_pack(pack):
        if want and want not in kind.lower():
            continue
        if not texblob:
            rows.append((kind, None, None, "no texture"))
            continue
        dec = tex.decode_dds(texblob)
        if not dec:
            rows.append((kind, None, None, "no decode"))
            continue
        im, _fmt = dec
        px = im.convert("RGBA").load()
        w, h = im.size
        # Pool every part's UVs: the entry is drawn as one mesh, so one verdict.
        uvs = []
        for m in meshes:
            off = uv_offset(m)
            if off is None:
                continue
            try:
                vc, stride, vd = vert_section(m)
            except struct.error:
                continue
            step = max(1, vc // 1200)
            for i in range(0, vc, step):
                o = vd + i * stride + off
                if o + 8 <= len(m):
                    uvs.append(struct.unpack_from("<2f", m, o))
        if not uvs:
            rows.append((kind, None, None, "no uv"))
            continue
        a = sample(px, w, h, uvs, False)
        b = sample(px, w, h, uvs, True)
        rows.append((kind, a, b, None))

    print("%-30s %6s %6s %6s %5s | %6s  %s" %
          ("type", "mean", "dark%", "clear%", "uniq", "flip%", "note"))
    bad = 0
    flips = 0
    for kind, a, b, note in rows:
        if note:
            print("%-30s %6s %6s %6s %5s | %6s  %s" %
                  (kind, "-", "-", "-", "-", "-", note))
            continue
        mean, dark, uniq, clear = a
        fmean, fdark, funiq, fclear = b
        flag = ""
        if clear > 20:
            flag = "UV OFF SHEET %s" % ("(flip is %.0f%%)" % fclear if fclear < clear - 10 else "")
        elif mean < 45:
            flag = "TOO DARK"
        elif uniq < 40:
            flag = "FLAT (uv collapsed)"
        if flag:
            bad += 1
        if fclear < clear - 15:
            flips += 1
        print("%-30s %6.1f %5.1f%% %5.1f%% %5d | %5.1f%%  %s" %
              (kind, mean, dark, clear, uniq, fclear, flag))
    print("%d of %d entries need a look; %d would improve if V were flipped" %
          (bad, len(rows), flips))


if __name__ == "__main__":
    main()
