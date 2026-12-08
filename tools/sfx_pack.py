#!/usr/bin/env python3
"""Decode the retail XAS sounds a skirmish needs into plain 16-bit WAV.

The Android side plays these with SoundPool, so nothing is decoded at runtime.
Files keep their retail names (`SUHammer_cannonA.wav`) so the game can look a
sound up by "unit stem + action" without a second table; the Java layer decides
which stem belongs to which object.

Two knobs matter for size: every sound is resampled down (48 kHz mono is more
than a phone speaker needs) and at most N variants per sound kind are kept, so
a unit costs a handful of short files instead of its full voice library.

Usage:
    python tools/sfx_pack.py --out build/sfx
    python tools/sfx_pack.py --out build/sfx --rate 24000 --max-mb 30
"""
import argparse
import collections
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import xas_decode as X  # noqa: E402
from big_tool import BigArchive  # noqa: E402
from audio_map import load_string_hashes, STRINGHASH_XML, AUDIO_BIG  # noqa: E402

BS = chr(92)

# Unit / structure stems a skirmish actually triggers. The retail spelling is
# part of the name (six letters usually, sometimes more), so these are literal.
STEMS = [
    # Allied units
    "AUGuard", "AUJavel", "AUAthen", "AUPeace", "AUTanya", "AUEngin",
    "AUAircr", "AUApoll", "AUMCV", "AUIFV", "AUMirag", "AUCryoc", "AURipti",
    "AUVindi", "AUCentu", "AUAssau", "AUHydro", "AUDolph", "AUProsp",
    # Allied structures
    "ABConst", "ABPower", "ABRefin", "ABBarra", "ABWarFa", "ABAirFi",
    "ABOutPo", "ABSeapo", "ABTech", "ABTurre", "ABWall",
    # Soviet units
    "SUConsc", "SUSickl", "SUHammer", "SUApoca", "SUBullf", "SUKirov",
    "SUTesla", "SUDread", "SUMCV", "SUFlakt", "SUFlakT", "SUNatas",
    "SUTerror", "SUSting", "SUV4", "SUAkula", "SUMigFi", "SUHind", "SUBear",
    "SUOreCo", "SUEngineer",
    # Soviet structures
    "SBConst", "SBPower", "SBRefin", "SBBarra", "SBWarFa", "SBAirfi",
    "SBNaval", "SBOutPo", "SBTech", "SBTesla", "SBReact", "SBIronC",
    # Empire units
    "JUEngin", "JUShino", "JUYurik", "JUImper", "JUChopper", "JUTankB",
    "JUNagin", "JUSeaWi", "JUBurst", "JUMecha", "JUTsuna", "JUShogu",
    "JUKingO", "JURocke", "JUStrik", "JUSudden", "JUYari", "JUMCV", "JUFinal",
    # Empire structures
    "JBConst", "JBPower", "JBRefin", "JBBarra", "JBWarFa", "JBAirFi",
]

# Sound kinds to keep, with the fragments that identify them and how many
# variants of each. Order matters: the first group that matches a retail name
# claims it, so a voice line is never mistaken for a weapon report.
GROUPS = [
    ("select", ["voiselect", "selecta", "select"], 2),
    ("attack", ["voiattack", "voiatt"], 1),
    ("die",    ["voidie", "diea", "die"], 1),
    ("fire",   ["cannon", "weafire", "wea1fire", "weapfire",
                "mgfire", "rocketfire", "torpedofire", "beamend"], 2),
]

# EVA announcements are whole-faction, not per-unit: the same event is spoken
# by Aeva (Allied), Seva (Soviet) and Ieva (Empire). Exact "Stem_Event" names
# are used - a fragment match here would pick up the dozens of "Ready" and
# "Detected" lines that share words with these events. The Java layer selects
# the stem for the player's faction, so all three must ship.
EVA_STEMS = ("Aeva", "Seva", "Ieva")
EVA_EVENTS = (
    "ConComplete",             # construction finished
    "BaseUndAttack",           # base under attack
    "InsufficFunds",           # not enough money
    "LowPower",                # power blackout
    "ReinforcementsAcquired",  # reinforcements arrived
    "UnitLost",                # unit destroyed
    "OreMineDepleted",         # ore field exhausted
    "YouAreVictorious",        # victory
    "YouHaveLost",             # defeat
)


def decimate(samples, factor):
    """Cheap box-filter resample: good enough for effects, and it keeps the
    SoundPool footprint proportional to the factor."""
    if factor <= 1:
        return samples
    out = []
    n = len(samples)
    for i in range(0, n - factor + 1, factor):
        s = 0
        for j in range(factor):
            s += samples[i + j]
        out.append(s // factor)
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=os.path.join("build", "sfx"))
    ap.add_argument("--rate", type=int, default=24000,
                    help="output sample rate; retail is 48 kHz")
    ap.add_argument("--max-mb", type=float, default=32.0)
    args = ap.parse_args()

    os.makedirs(args.out, exist_ok=True)
    by_hash, _ = load_string_hashes(STRINGHASH_XML)

    a = BigArchive(AUDIO_BIG)
    named = []
    for e in a.entries:
        p = e["name"].rsplit(BS, 1)[-1].split(".")
        if len(p) != 5:
            continue
        n = by_hash.get(int(p[2], 16))
        if n:
            named.append((n, e["name"], e["size"]))
    a.close()
    print("named sounds: %d" % len(named))

    buckets = collections.defaultdict(list)
    for n, f, s in named:
        buckets[n.split("_")[0]].append((n, f, s))

    picked, missing = [], []
    for stem in STEMS:
        # Retail truncates stems inconsistently ("SUHamme" next to "SUHammer",
        # "SUApoc" next to "SUApoca"), so a wanted stem claims every bucket that
        # is a prefix of it or that it prefixes.
        got = []
        for b, items in buckets.items():
            if len(b) < 4:
                continue
            if b.startswith(stem) or stem.startswith(b):
                got.extend(items)
        if not got:
            missing.append(stem)
            continue
        for _kind, frags, cap in GROUPS:
            for frag in frags:
                hits = sorted(g for g in got if frag in g[0].lower())
                if not hits:
                    continue
                picked.extend(hits[:cap])
                break  # one fragment per kind is enough; they overlap a lot

    # EVA lines go in front of the unit voices: the size cap stops at the end,
    # and a broadcast is worth more than one more cannon variant.
    eva_picked = []
    for es in EVA_STEMS:
        for ev in EVA_EVENTS:
            want = es + "_" + ev
            hit = next((row for row in named if row[0] == want), None)
            if hit is None:
                print("  EVA missing: " + want)
                continue
            eva_picked.append(hit)
    picked = eva_picked + picked
    print("picked %d sounds (%d EVA), %d stems missing: %s"
          % (len(picked), len(eva_picked), len(missing), " ".join(missing)))

    seen = set()
    picked = [p for p in picked if not (p[0] in seen or seen.add(p[0]))]

    total = 0.0
    index = []
    for n, f, s in picked:
        if total / 1e6 > args.max_mb:
            print("size cap reached, stopping")
            break
        try:
            (codec, ch, rate, samples, dsize), payload = X.read_entry(AUDIO_BIG, f)
        except Exception as exc:
            print("  skip %-40s %s" % (n, exc))
            continue
        if codec != 4:
            continue
        chans = X.decode(payload, ch, samples)
        factor = max(1, int(round(rate / float(args.rate))))
        out_rate = rate // factor
        chans = [decimate(c, factor) for c in chans]
        wav = os.path.join(args.out, n + ".wav")
        X.write_wav(wav, chans, out_rate)
        sz = os.path.getsize(wav)
        total += sz
        index.append("%s\t%d\t%d\t%d\t%d" % (n, out_rate, len(chans[0]), samples, sz))

    with open(os.path.join(args.out, "sfx.index"), "w", encoding="utf-8") as fh:
        fh.write("\n".join(index) + "\n")
    print("wrote %d wav, %.1f MB -> %s" % (len(index), total / 1e6, args.out))


if __name__ == "__main__":
    main()
