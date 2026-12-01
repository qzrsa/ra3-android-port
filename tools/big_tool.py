#!/usr/bin/env python3
"""Inspect and extract EA BIG4/BIGF archives (Red Alert 3, C&C3, BFME).

Header (16 bytes):
    char[4]   magic      'BIG4' or 'BIGF'
    uint32 LE archive_size
    uint32 BE entry_count
    uint32 BE index_size
Index entries, repeated entry_count times:
    uint32 BE data_offset
    uint32 BE stored_size
    cstring   name (NUL terminated)
Payload is stored verbatim at data_offset; some entries are individually
compressed by the game (names starting with 'bdata\\', 'L280'/'L253' magic).
This tool extracts raw bytes; decompression of game-specific codecs is out
of scope.
"""

import argparse
import json
import os
import struct
import sys
from pathlib import Path

MAX_INDEX = 256 * 1024 * 1024


class BigArchive:
    def __init__(self, path):
        self.path = Path(path)
        self.fp = self.path.open("rb")
        header = self.fp.read(16)
        if len(header) != 16 or header[:4] not in (b"BIG4", b"BIGF"):
            self.fp.close()
            raise ValueError(f"not a BIG archive: {self.path}")
        self.magic = header[:4].decode("ascii")
        self.archive_size = struct.unpack_from("<I", header, 4)[0]
        self.expected_count = struct.unpack_from(">I", header, 8)[0]
        self.index_size = struct.unpack_from(">I", header, 12)[0]
        if self.index_size > MAX_INDEX or self.archive_size != self.path.stat().st_size:
            self.fp.close()
            raise ValueError("header size mismatch / implausible index size")
        self.fp.seek(16)
        index = self.fp.read(self.index_size)
        if len(index) != self.index_size:
            self.fp.close()
            raise ValueError("truncated index")
        self.entries = []
        pos = 0
        for _ in range(self.expected_count):
            if pos + 8 > len(index):
                self.fp.close()
                raise ValueError("truncated entry table")
            offset, size = struct.unpack_from(">II", index, pos)
            pos += 8
            end = index.find(b"\0", pos)
            if end < 0:
                self.fp.close()
                raise ValueError("unterminated entry name")
            name = index[pos:end].decode("ascii", errors="replace")
            pos = end + 1
            if offset < 16 or offset + size > self.archive_size:
                self.fp.close()
                raise ValueError(f"entry out of bounds: {name}")
            self.entries.append({"name": name, "offset": offset, "size": size})

    def close(self):
        self.fp.close()

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.close()

    def get(self, name):
        for entry in self.entries:
            if entry["name"] == name:
                return entry
        return None

    def read_entry(self, entry):
        self.fp.seek(entry["offset"])
        return self.fp.read(entry["size"])

    def extract(self, entry, output_dir):
        # Archive names use Windows backslashes; contain them inside output_dir.
        safe = entry["name"].replace("\\", "/").lstrip("/")
        parts = [p for p in safe.split("/") if p not in ("", ".", "..")]
        if not parts:
            raise ValueError("unsafe entry name")
        target = Path(output_dir).joinpath(*parts)
        target.parent.mkdir(parents=True, exist_ok=True)
        remaining = entry["size"]
        self.fp.seek(entry["offset"])
        with target.open("wb") as out:
            while remaining:
                chunk = self.fp.read(min(1024 * 1024, remaining))
                if not chunk:
                    raise EOFError("unexpected end of archive")
                out.write(chunk)
                remaining -= len(chunk)
        return target

    def info(self):
        return {
            "path": str(self.path),
            "magic": self.magic,
            "size": self.archive_size,
            "entries": len(self.entries),
            "index_size": self.index_size,
            "payload_bytes": sum(e["size"] for e in self.entries),
        }


def cmd_info(args):
    with BigArchive(args.archive) as big:
        print(json.dumps(big.info(), ensure_ascii=False, indent=2))


def cmd_list(args):
    with BigArchive(args.archive) as big:
        entries = big.entries[: args.limit] if args.limit else big.entries
        if args.json:
            print(json.dumps(entries, ensure_ascii=False, indent=2))
        else:
            print(big.info())
            for i, e in enumerate(entries):
                print(f"{i + 1:6d}  {e['offset']:>12d}  {e['size']:>12d}  {e['name']}")


def cmd_extract(args):
    with BigArchive(args.archive) as big:
        if args.name:
            entry = big.get(args.name)
            if entry is None:
                raise SystemExit(f"entry not found: {args.name}")
            targets = [big.extract(entry, args.out)]
        else:
            entries = big.entries[: args.limit] if args.limit else big.entries
            targets = [big.extract(e, args.out) for e in entries]
        for target in targets:
            print(target)


def cmd_manifest(args):
    records = []
    for path in sorted(Path(args.directory).glob("*.big")):
        try:
            with BigArchive(path) as big:
                rec = big.info()
                rec["sample"] = [e["name"] for e in big.entries[:5]]
                records.append(rec)
        except Exception as exc:  # keep scanning other archives
            records.append({"path": str(path), "error": str(exc)})
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(records, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"wrote {len(records)} archive records to {out}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="cmd", required=True)
    p = sub.add_parser("info")
    p.add_argument("archive")
    p.set_defaults(func=cmd_info)
    p = sub.add_parser("list")
    p.add_argument("archive")
    p.add_argument("--limit", type=int, default=0)
    p.add_argument("--json", action="store_true")
    p.set_defaults(func=cmd_list)
    p = sub.add_parser("extract")
    p.add_argument("archive")
    p.add_argument("--out", default="extracted")
    p.add_argument("--name")
    p.add_argument("--limit", type=int, default=0)
    p.set_defaults(func=cmd_extract)
    p = sub.add_parser("manifest")
    p.add_argument("directory")
    p.add_argument("--out", default="asset-manifest.json")
    p.set_defaults(func=cmd_manifest)
    args = parser.parse_args()
    try:
        args.func(args)
    except (OSError, ValueError, EOFError) as exc:
        print(f"error: {exc}", file=sys.stderr)
        sys.exit(1)


if __name__ == "__main__":
    main()
