"""Stitch the per-map baseline screenshots into one reviewable sheet."""
import os
import sys
from PIL import Image, ImageDraw

folder = sys.argv[1]
names = []
for fn in sorted(os.listdir(folder)):
    if fn.endswith(".png") and fn != "contact.png":
        names.append(fn[:-4])
if not names:
    raise SystemExit("no baseline screenshots found")

tw, th = 512, 288
cols = 2
rows = (len(names) + cols - 1) // cols
sheet = Image.new("RGB", (cols * tw, rows * (th + 24)), (24, 24, 24))
draw = ImageDraw.Draw(sheet)
for i, name in enumerate(names):
    img = Image.open(os.path.join(folder, name + ".png")).convert("RGB")
    img = img.resize((tw, th), Image.LANCZOS)
    x = (i % cols) * tw
    y = (i // cols) * (th + 24)
    sheet.paste(img, (x, y + 24))
    draw.text((x + 6, y + 5), name, fill=(240, 240, 240))
out = os.path.join(folder, "contact.png")
sheet.save(out)
print(f"wrote {out}: {len(names)} maps, {sheet.width}x{sheet.height}")
