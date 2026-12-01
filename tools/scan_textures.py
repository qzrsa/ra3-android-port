#!/usr/bin/env python3
"""Scan .big archives for RefPack-compressed TGA textures and verify decodability.

Usage: python tools/scan_textures.py <data-dir> [--json out.json]

For each .tga entry: verify the 10 FB header, expand the RefPack stream, check the
TGA header and the 18 + w*h*4 + 26 size identity, and report support statistics.
"""
import argparse
import json
import sys
import zlib
from pathlib import Path

from big_tool import BigArchive


def refpack_expand(data: bytes) -> bytes:
    if len(data) >= 18 and data[0] == 0 and data[1] == 0 and data[2] in (2, 10):
        return data  # already an uncompressed standard TGA
    if len(data) < 5 or data[0] != 0x10 or data[1] != 0xFB:
        raise ValueError("not RefPack 10 FB")
    declared = int.from_bytes(data[2:5], "big")
    out = bytearray()
    pos = 5
    n = len(data)
    while pos < n:
        b0 = data[pos]
        pos += 1
        if b0 <= 0x7F:
            literals = b0 & 3
            length = ((b0 >> 2) & 7) + 3
            if pos >= n:
                raise ValueError("truncated command")
            distance = ((b0 & 0x60) << 3) + data[pos] + 1
            pos += 1
        elif b0 <= 0xBF:
            if pos + 2 > n:
                raise ValueError("truncated command")
            b1, b2 = data[pos], data[pos + 1]
            pos += 2
            literals = (b1 >> 6) & 3
            length = (b0 & 0x3F) + 4
            distance = ((b1 & 0x3F) << 8) + b2 + 1
        elif b0 <= 0xDF:
            if pos + 3 > n:
                raise ValueError("truncated command")
            b1, b2, b3 = data[pos], data[pos + 1], data[pos + 2]
            pos += 3
            literals = b0 & 3
            length = ((b0 & 0x0C) << 6) + b3 + 5
            distance = ((b0 & 0x10) << 12) + (b1 << 8) + b2 + 1
        elif b0 <= 0xFB:
            literals = ((b0 & 0x1F) << 2) + 4
            length = 0
            distance = 0
        else:
            literals = b0 & 3
            out += data[pos:pos + literals]
            break
        out += data[pos:pos + literals]
        pos += literals
        if length:
            for _ in range(length):
                out.append(out[-distance])
        if len(out) > declared:
            raise ValueError("decompressed size overrun")
    if len(out) != declared:
        raise ValueError(f"size mismatch {len(out)} != {declared}")
    return bytes(out)


def check_tga(data: bytes) -> dict:
    if len(data) < 18:
        raise ValueError("TGA header too short")
    width = int.from_bytes(data[12:14], "little")
    height = int.from_bytes(data[14:16], "little")
    image_type = data[2]
    cmap = data[1]
    bpp = data[16]
    if cmap != 0 or image_type not in (2, 10) or bpp not in (24, 32):
        raise ValueError(f"unsupported TGA type={image_type} cmap={cmap} bpp={bpp}")
    expected = 18 + width * height * (bpp // 8) + 26
    if len(data) != expected:
        raise ValueError(f"length mismatch {len(data)} != {expected}")
    if data[-18:-2] != b"TRUEVISION-XFILE":
        raise ValueError("missing TGA footer")
    return {
        "width": width,
        "height": height,
        "image_type": image_type,
        "bpp": bpp,
        "origin_top": bool(data[17] & 0x20),
    }


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("data_dir")
    parser.add_argument("--json", default=None)
    args = parser.parse_args()

    root = Path(args.data_dir)
    total = ok = 0
    failures = []
    samples = []
    archives = 0
    for big_path in sorted(root.glob("*.big")):
        archives += 1
        with BigArchive(big_path) as big:
            for entry in big.entries:
                if not entry["name"].lower().endswith(".tga"):
                    continue
                total += 1
                try:
                    raw = big.read_entry(entry)
                    decoded = refpack_expand(raw)
                    info = check_tga(decoded)
                    ok += 1
                    if len(samples) < 8:
                        samples.append({
                            "archive": big_path.name,
                            "entry": entry["name"],
                            **info,
                            "rgba_crc32": f"{zlib.crc32(decoded[18:-26]):08x}",
                        })
                except Exception as exc:
                    failures.append({
                        "archive": big_path.name,
                        "entry": entry["name"],
                        "error": str(exc),
                    })

    result = {
        "archives": archives,
        "tga_entries": total,
        "decodable": ok,
        "failed": total - ok,
        "coverage": round(ok / total, 4) if total else 0.0,
        "samples": samples,
        "first_failures": failures[:20],
    }
    out = json.dumps(result, ensure_ascii=False, indent=2)
    print(out if len(out) < 6000 else json.dumps(
        {k: v for k, v in result.items() if k != "first_failures"},
        ensure_ascii=False, indent=2))
    if args.json:
        Path(args.json).write_text(out, encoding="utf-8")
    return 0 if ok == total else 1


if __name__ == "__main__":
    sys.exit(main())
