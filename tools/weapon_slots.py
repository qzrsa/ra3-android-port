"""Hunt for the reload/cadence fields inside the WeaponTemplate sub-objects.

The root table only holds 14 live floats (range, min range, speed, ...) - no
fire interval. So the cadence has to be one of the sub-object fields. Collect
every (key, type) seen anywhere in a weapon payload and print the ones whose
values look like a fire interval or a magazine size.
"""
import struct
import sys
from collections import defaultdict

sys.path.insert(0, "tools")
import object_defs as o

MAN, BIN = "../static_manifest.raw", "../static.bin.raw"
weapons = o.load_weapons(MAN, BIN)

FLOAT = 0x645864F3
INT = 0x763177A4

seen = defaultdict(lambda: {"n": 0, "vals": []})

for name, payload in weapons.items():
    if name.endswith("Warhead"):
        continue
    for recs in o.sub_objects(payload):
        for key, typ, off in recs:
            if 0 < off and off + 4 <= len(payload):
                if typ == FLOAT:
                    v = round(struct.unpack_from("<f", payload, off)[0], 4)
                elif typ == INT:
                    v = struct.unpack_from("<i", payload, off)[0]
                else:
                    continue
                if v == 0:
                    continue
                e = seen[(key, typ)]
                e["n"] += 1
                if len(e["vals"]) < 400:
                    e["vals"].append((v, name))

print("key          type   n     min      max    distinct")
for (key, typ), e in sorted(seen.items(), key=lambda kv: -kv[1]["n"]):
    vs = [v for v, _ in e["vals"]]
    if not vs:
        continue
    print("0x%08X  %-5s %4d  %8.4g %8.4g %6d"
          % (key, "float" if typ == FLOAT else "int", e["n"],
             min(vs), max(vs), len(set(vs))))

print("\n--- fire-interval shaped (0.05 .. 15) ---")
for (key, typ), e in sorted(seen.items(), key=lambda kv: -kv[1]["n"]):
    vals = [(v, n) for v, n in e["vals"] if 0.05 <= v <= 15]
    if len(vals) < 12:
        continue
    uniq = sorted(set(v for v, _ in vals))
    if len(uniq) < 3:
        continue
    print("0x%08X %-5s hits=%d uniq=%s"
          % (key, "float" if typ == FLOAT else "int", len(vals),
             ", ".join("%.3g" % u for u in uniq[:12])))
    print("      ", ", ".join("%s=%.4g" % (n, v) for v, n in sorted(vals)[:6]))
