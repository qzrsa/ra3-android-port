"""Stitch the PNGs that `dump_pak_tex.py` wrote into one reviewable grid.

A model pack can carry two hundred diffuse sheets; opening them one by one is
how problems survive. This lays them out with their labels so a whole faction's
art can be judged in one look, and it composites over a mid-grey field instead
of black - a sheet that is 70% transparent shows up as flat grey rather than as
"nothing", which is the difference between "no art" and "art that happens to be
dark".

usage: python tools/tex_grid.py <texdir> <out.png> [cols] [cell] [name-substring...]
"""
import os
import sys

from PIL import Image, ImageDraw

texdir, outpath = sys.argv[1], sys.argv[2]
cols = int(sys.argv[3]) if len(sys.argv) > 3 else 8
cell = int(sys.argv[4]) if len(sys.argv) > 4 else 110
wants = [w.lower() for w in sys.argv[5:]]

names = sorted(fn[:-4] for fn in os.listdir(texdir) if fn.endswith(".png"))
if wants:
    names = [n for n in names if any(w in n.lower() for w in wants)]
if not names:
    raise SystemExit("no textures matched")

pad, label = 4, 14
rows = (len(names) + cols - 1) // cols
sheet = Image.new("RGB", (cols * (cell + pad), rows * (cell + label + pad)), (26, 26, 30))
draw = ImageDraw.Draw(sheet)
field = Image.new("RGBA", (cell, cell), (96, 96, 102, 255))
for i, name in enumerate(names):
    im = Image.open(os.path.join(texdir, name + ".png")).convert("RGBA")
    im.thumbnail((cell, cell), Image.Resampling.LANCZOS)
    tile = field.copy()
    tile.alpha_composite(im, ((cell - im.width) // 2, (cell - im.height) // 2))
    x = (i % cols) * (cell + pad)
    y = (i // cols) * (cell + label + pad)
    sheet.paste(tile.convert("RGB"), (x, y))
    draw.text((x + 2, y + cell + 2), name[:max(10, cell // 6)], fill=(232, 232, 236))
sheet.save(outpath)
print("%d textures -> %s (%dx%d)" % (len(names), outpath, sheet.width, sheet.height))
