#!/usr/bin/env python3
"""Dump C++-style type/module names from a PE binary for port mapping.

These names come from RTTI and runtime registration strings. They are used
to build a behavior-equivalent native reimplementation: each name maps to a
subsystem that must exist in the Android port.
"""

import re
import sys
from pathlib import Path

PATTERN = re.compile(
    rb"[A-Za-z_][A-Za-z0-9_:]{4,}(?:Data|Module|System|Object|Map|Manager|"
    rb"Condition|Update|Create|Info|Template|Factory|Handle)",
)


def main():
    if len(sys.argv) != 3:
        raise SystemExit("usage: extract_type_names.py BINARY OUTPUT")
    data = Path(sys.argv[1]).read_bytes()
    names = sorted({m.group().decode("ascii") for m in PATTERN.finditer(data)})
    out = Path(sys.argv[2])
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text("\n".join(names) + "\n", encoding="utf-8")
    print(f"wrote {len(names)} names to {out}")


if __name__ == "__main__":
    main()
