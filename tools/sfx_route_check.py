"""Predict what the Java sfx router will pick, so logcat can be read against it."""
import collections
import os

files = [f[:-4] for f in os.listdir('build/sfx3') if f.endswith('.wav')]
stems = {}
for n in files:
    k, a = n.split('_', 1)
    stems.setdefault(k.lower(), collections.defaultdict(list))[a.lower()].append(n)

ALIAS = {
    "sovietantiinfantryinfantry": "suconsc",
    "sovietantivehicleinfantry": "suflakt",
    "sovietantivehiclevehicletech1": "suhammer",
    "sovietantivehiclevehicletech3": "suapoca",
    "sovietscoutvehicle": "susickl",
    "sovietantiairship": "subullf",
    "sovietantistructureship": "sudread",
    "sovietcommandotech1": "sunatas",
    "alliedantiinfantryinfantry": "aupeace",
    "alliedantivehiclevehicletech1": "auguard",
    "alliedantivehiclevehicletech3": "auathen",
    "alliedcommandotech1": "autanya",
    "alliedantiairship": "auhydro",
    "japanantivehiclevehicletech1": "jutsuna",
    "japanantivehicleinfantry": "jutankb",
    "japanantistructureship": "jushogu",
}
ACT = {
    "select": ["voiselect", "selecta", "select"],
    "attack": ["voiattack", "voiatt"],
    "die": ["voidie", "diea", "die"],
    "fire": ["cannon", "weafire", "wea1fire", "weapfire", "mgfire",
             "rocketfire", "torpedofire", "beamend"],
}


def cands(t):
    tl = t.lower()
    for side, pre, ln in (('a', 'allied', 6), ('s', 'soviet', 6), ('j', 'japan', 5)):
        if tl.startswith(pre):
            tail = tl[ln:]
            break
    else:
        return []
    out = []
    al = ALIAS.get(tl)
    if al:
        # Mirror Sfx.candidates(): retail spells one unit under several stems
        # ("SUHamme" for voice, "SUHammer" for the cannon), so the alias claims
        # every stem sharing its first six letters.
        trunk = al[:6]
        out.extend(k for k in stems if k.startswith(trunk))
    for k in stems:
        if k[0] != side or len(k) < 3:
            continue
        if tail.startswith(k[2:]):
            out.append(k)
    return sorted(out, key=lambda k: -len(k[2:]))


def pick(t, kind):
    for k in cands(t):
        for f in ACT[kind]:
            for a in stems[k]:
                if f in a:
                    return k, a
    return None


types = []
for line in open('build/weapondata.txt', encoding='utf-8', errors='replace'):
    if line.startswith('#'):
        continue
    p = line.split('\t')
    if p:
        types.append(p[0].strip())

print("%-36s %-10s %-22s %-10s" % ("type", "select", "fire", "die"))
rows = 0
for t in sorted(set(types)):
    s = pick(t, "select")
    f = pick(t, "fire")
    d = pick(t, "die")
    if not (s or f or d):
        continue
    rows += 1
    print("%-36s %-10s %-22s %-10s" % (
        t, s[0] if s else "-",
        (f[0] + "/" + f[1]) if f else "-", d[0] if d else "-"))
print("voiced types: %d of %d" % (rows, len(set(types))))
