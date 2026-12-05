"""Append the entries of one RA3MPK0x model pack onto another.

Rebuilding a map pack from scratch means remembering every extra stem the
earlier build carried by hand - the tutorial pack had thirty-odd of them, and
one forgotten stem silently drops a building the player can still order. So new
models are appended to the pack in place instead: both files are RA3MPK06 and
every entry is self-contained, which makes the merge a concatenation of entry
lists followed by a concatenation of their blobs.

usage: python tools/pak_merge.py <base.pak> <extra.pak> <out.pak> [--only NAME,...]
"""
import struct
import sys

from anim_pack import write_pack  # same directory, same entry shape


class Entry:
    pass


def read_entries(path):
    d = open(path, "rb").read()
    tag = d[:8]
    if tag != b"RA3MPK06":
        raise SystemExit("%s is %r, only RA3MPK06 is supported" % (path, tag))
    count = struct.unpack_from("<I", d, 8)[0]
    p = 12
    heads = []
    for _ in range(count):
        nl = struct.unpack_from("<H", d, p)[0]
        p += 2
        kind = d[p:p + nl].decode("latin1")
        p += nl
        pc = struct.unpack_from("<H", d, p)[0]
        p += 2
        sizes = list(struct.unpack_from("<%dI" % pc, d, p))
        p += 4 * pc
        ts, hs = struct.unpack_from("<II", d, p)
        p += 8
        cc = struct.unpack_from("<H", d, p)[0]
        p += 2
        clip_heads = []
        for _ in range(cc):
            sz, nl2 = struct.unpack_from("<IH", d, p)
            p += 6
            clip_heads.append((d[p:p + nl2].decode("latin1"), sz))
            p += nl2
        heads.append((kind, sizes, ts, hs, clip_heads))
    out = []
    for kind, sizes, ts, hs, clip_heads in heads:
        e = Entry()
        e.kind = kind
        e.meshes = []
        for sz in sizes:
            e.meshes.append(d[p:p + sz])
            p += sz
        e.tex = d[p:p + ts]
        p += ts
        e.hier = d[p:p + hs]
        p += hs
        clips = []
        for name, sz in clip_heads:
            clips.append((name, d[p:p + sz]))
            p += sz
        e.clips = clips
        out.append(e)
    return out


def main():
    base, extra, out = sys.argv[1], sys.argv[2], sys.argv[3]
    only = None
    if "--only" in sys.argv:
        only = [s.strip().lower() for s in sys.argv[sys.argv.index("--only") + 1].split(",")]
    a = read_entries(base)
    b = read_entries(extra)
    have = {e.kind.lower() for e in a}
    added = []
    for e in b:
        if e.kind.lower() in have:
            print("skip duplicate %s" % e.kind)
            continue
        if only is not None and e.kind.lower() not in only:
            continue
        a.append(e)
        have.add(e.kind.lower())
        added.append(e.kind)
    write_pack(out, a)
    print("base=%d added=%d total=%d -> %s" % (len(a) - len(added), len(added), len(a), out))
    for name in added:
        print("  + %s" % name)


if __name__ == "__main__":
    main()
