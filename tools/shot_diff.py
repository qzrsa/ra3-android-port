"""Pixel-diff two screenshots of the same camera, ignoring the HUD.

Two runs of the same `am start` line differ only in the frame, so a diff over
the 3D viewport is a direct measurement of what a shader change did. The HUD is
masked out because its clock, colours and CPU read-out change every launch.

usage: python tools/shot_diff.py <a.png> <b.png> <out.png>
"""
import sys

from PIL import Image, ImageChops

a = Image.open(sys.argv[1]).convert("RGB")
b = Image.open(sys.argv[2]).convert("RGB")
if a.size != b.size:
    b = b.resize(a.size, Image.Resampling.NEAREST)

# Keep only the 3D viewport: everything left of the sidebar and below the stat
# overlay. The viewer draws the world edge to edge, so this window is plenty.
w, h = a.size
box = (int(w * 0.06), int(h * 0.12), int(w * 0.74), int(h * 0.86))
a = a.crop(box)
b = b.crop(box)

d = ImageChops.difference(a, b).convert("L")
hist = d.histogram()
total = sum(hist)
changed = sum(hist[16:])
heavy = sum(hist[64:])
print("changed >16: %.2f%%   strong >64: %.2f%%" %
      (100.0 * changed / total, 100.0 * heavy / total))

# Amplify so a subtle shift is visible, and put the two frames side by side.
amp = d.point(lambda v: min(255, v * 6))
sheet = Image.new("RGB", (a.width, a.height * 3 + 8), (16, 16, 20))
sheet.paste(a, (0, 0))
sheet.paste(b, (0, a.height + 4))
sheet.paste(amp.convert("RGB"), (0, a.height * 2 + 8))
sheet.save(sys.argv[3])
print("wrote", sys.argv[3], sheet.size)
