#!/usr/bin/env python3
"""Extract the in-game HUD APT components (ig_hud / ig_libhud) from Apt.big."""
import subprocess
import sys

W = r"D:\WorkBuddy\spaces\2026_12_01_09-44-45\ra3-android-port"
APT = r"D:\Command and Conquer Red Alert 3\Data\Apt.big"
BS = chr(92)

for comp in ("ig_hud", "ig_libhud"):
    for ext in ("bin", "imp", "manifest", "relo"):
        name = "data" + BS + "aptui" + BS + comp + "." + ext
        r = subprocess.run([sys.executable, W + BS + "tools" + BS + "big_tool.py",
                            "extract", APT, "--name", name,
                            "--out", W + BS + "apt_tmp"],
                           capture_output=True, text=True)
        print(name, "->", (r.stdout or r.stderr).strip().splitlines()[-1:]
              or "ok")
