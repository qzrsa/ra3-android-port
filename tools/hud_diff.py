"""Pixel-diff the HUD regions of two same-resolution screenshots.

`shot_diff.py` deliberately masks the interface out, because a shader change
should only be measured on the 3D viewport. UI work is the opposite case: the
viewport is noise (units move, water scrolls) and the panels are the signal.

The phone's own performance overlay is excluded: its CPU/ RAM readouts change
every frame and are not drawn by this project. Credits, timers and group counts
do change legitimately, so the report separates "strong" differences (frame
art, borders, glyph shape) from small ones (digits).

usage: python tools/hud_diff.py before.png after.png [out.png]

Regions are expressed as fractions of the frame so the same tool works on a
720p and a 1080p capture.
"""
import sys

from PIL import Image, ImageChops, ImageDraw

# name -> (x0, y0, x1, y1), in fractions of width/height
REGIONS = {
    "ability column": (0.035, 0.28, 0.14, 0.93),
    "right sidebar":  (0.78, 0.02, 1.00, 1.00),
    "group bar":      (0.27, 0.87, 0.78, 1.00),
    "top chips":      (0.90, 0.00, 1.00, 0.26),
}


def main():
    before = Image.open(sys.argv[1]).convert("RGB")
    after = Image.open(sys.argv[2]).convert("RGB")
    if before.size != after.size:
        after = after.resize(before.size, Image.Resampling.LANCZOS)
    w, h = before.size

    overlay = after.copy()
    draw = ImageDraw.Draw(overlay)
    for name, (fx0, fy0, fx1, fy1) in REGIONS.items():
        box = (int(w * fx0), int(h * fy0), int(w * fx1), int(h * fy1))
        a = before.crop(box)
        b = after.crop(box)
        d = ImageChops.difference(a, b).convert("L")
        hist = d.histogram()
        total = sum(hist)
        changed = sum(hist[16:])
        strong = sum(hist[64:])
        print("%-16s changed>16 %6.2f%%   strong>64 %6.2f%%" %
              (name, 100.0 * changed / total, 100.0 * strong / total))
        draw.rectangle(box, outline=(255, 60, 60), width=2)
        draw.text((box[0] + 4, box[1] + 4), name, fill=(255, 60, 60))

    out = sys.argv[3] if len(sys.argv) > 3 else "build/ui/hud_diff.png"
    overlay.save(out, optimize=True)
    print("regions drawn to", out)


if __name__ == "__main__":
    main()
