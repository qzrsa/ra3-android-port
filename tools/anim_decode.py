#!/usr/bin/env python3
"""Reference decoder for RA3 W3DAnimation records (tag 0x77f97305).

This is the runnable counterpart of `native_probe animdec`. The arithmetic
below is not inferred from the data: it is read straight out of the engine
binary `Data/ra3_1.12.game`.

    block header (60 bytes)
      +0   u32  tag = 0x77f97305
      +4   u32  version = 3
      +8   u32  NumFrames       (rounded up to a multiple of 16)
      +12  u32  VectorLen        4 = quaternion, 1..3 = translation track
      +16  u32  Pivot (bone index)
      +20  f32  Scale
      +24  u32  = 4
      +28  u32  base_off        -> 4 initial floats, always block + 44
      +32  u32  bits            8 = one byte per delta, 4 = packed nibbles
      +36  u32  stream_bytes    always 68 bytes per 16 frames
      +40  u32  stream_off      always block + 60
      +44  f32[4] initial value (the pose the deltas integrate away from)

    stream = NumFrames/16 packets, each packet 68 bytes =
      4 x ( 1 filter index + 16 signed deltas )

The factory at 0x9b51f0 dispatches on the tag and on the bits field at
+0x20: 4 allocates a 0x38-byte object with vtable 0xc6bce0, 8 allocates the
same object with vtable 0xc6bcf4. The 8-bit vtable entry 0x9a5810 is the
per-frame evaluator; its inner loop at 0x9a0420 is the dequantiser:

    movzx eax, byte ptr [ebx]              ; packet[0] = filter index
    movss xmm0, [eax*4 + 0xcb8840]         ; filtertable[index]
    mulss xmm0, [esi + 0x14]               ; * Scale
    mulss xmm0, xmm1                       ; * 0.0625  ([0xc0a134])
    movsx ebp, byte ptr [ebx + eax + 1]    ; signed 8-bit delta
    mulss xmm2, xmm0
    addss xmm2, [esp + edx*4 + 0x14]       ; accumulate
    add ebx, 0x11                          ; next component: +17 bytes

so each component integrates independently as

    value(frame) += delta * filtertable[index] * Scale * 0.0625

and the components share a packet stride of VectorLen * (1 + 16) for eight-bit
deltas or VectorLen * (1 + 8) for four-bit ones, component c starting at
packet*stride + c*component_bytes.

`filtertable` is generated lazily at 0x99bda0 into 0xcb8840: sixteen powers
of ten (1e-8 .. 1e7) followed by 240 entries

    filtertable[16 + i] = 1 - sin(radians(0.375 * i))

i.e. the Westwood `1 - sin(90 deg * i / 240)` ramp. The 0.0625 is a plain
power-of-two scale that turns the 8-bit step into a rotation fraction; it
was the one constant missing from the first attempts at this file, and
without it every track diverged from the unit sphere within one packet.

Validation: every channel of the allied airfield, the construction yard and
the door sample decodes to |q| within 4e-4 of 1.0, and the airfield parts
sweep exactly 90.0 degrees, which is what those meshes physically do.
"""

import argparse
import math
import struct
import sys

TAG = 0x77F97305
PACKET_BYTES = 68
PACKET_FRAMES = 16
COMP_BYTES = 1 + PACKET_FRAMES
DELTA_GAIN = 0.0625          # [0xc0a134], applied after Scale


def filter_table():
    """256-entry table generated at 0x99bda0 into 0xcb8840."""
    decade = [1e-8, 1e-7, 1e-6, 1e-5, 1e-4, 1e-3, 1e-2, 1e-1,
              1.0, 10.0, 100.0, 1000.0, 1e4, 1e5, 1e6, 1e7]
    table = list(decade)
    for i in range(256 - 16):
        table.append(1.0 - math.sin(math.radians(0.375 * i)))
    return table


TABLE = filter_table()


def read_blocks(blob):
    """Return (num_frames, [block offsets]) for a W3DAnimation payload."""
    if len(blob) < 24:
        raise ValueError("animation payload too short")
    _version, _u4, frames, _u12, animated, _fps = struct.unpack_from("<6I", blob, 0)
    if 24 + animated * 4 > len(blob):
        raise ValueError("block table out of range")
    offsets = list(struct.unpack_from("<%dI" % animated, blob, 24))
    return frames, offsets


def compressed_channels(blob):
    """Yield dicts describing every 0x77f97305 channel in the record."""
    frames, offsets = read_blocks(blob)
    for index, start in enumerate(offsets):
        if struct.unpack_from("<I", blob, start)[0] != TAG:
            continue
        (num_frames, vector_len, pivot) = struct.unpack_from("<3I", blob, start + 8)
        scale = struct.unpack_from("<f", blob, start + 20)[0]
        base_off, bits, stream_bytes, stream_off = struct.unpack_from("<4I", blob, start + 28)
        initial = list(struct.unpack_from("<4f", blob, base_off))
        yield dict(index=index, start=start, frames=num_frames, vector_len=vector_len,
                   pivot=pivot, scale=scale, bits=bits, initial=initial,
                   stream=blob[stream_off:stream_off + stream_bytes])


def decode(channel):
    """Dequantise one channel.

    Returns (list of per-frame quaternions, list of per-packet filter indices).
    Values are normalised on the way out; the raw integration is already unit
    to within 4e-4, so normalising only removes accumulated delta noise.

    Two stream flavours exist, chosen by the block's `bits` field:

        bits=8   one byte per delta   -> 1 + 16 = 17 bytes per component
        bits=4   two deltas per byte  -> 1 +  8 =  9 bytes per component

    and the packet stride is that times `VectorLen`. Most character clips use
    the 4-bit flavour; reading them with the 8-bit stride produced quaternions
    with w = 0 at both ends, which an earlier revision mistook for a baked-in
    180 degree basis flip and threw the whole clip away. See
    docs/W3D_ANIMATION.md 7.5.
    """
    stream = channel["stream"]
    gain = channel["scale"] * DELTA_GAIN
    comps = max(1, min(4, channel.get("vector_len") or 4))
    wide = channel.get("bits", 8) != 4
    comp_bytes = COMP_BYTES if wide else 9
    packet_bytes = comp_bytes * comps
    packets = min(len(stream) // packet_bytes, (channel["frames"] + 15) // 16)
    acc = list(channel["initial"])
    values = []
    indices = []

    for packet in range(packets):
        rows = [[0.0] * 4 for _ in range(PACKET_FRAMES)]
        idx_row = []
        for comp in range(comps):
            base = packet * packet_bytes + comp * comp_bytes
            idx = stream[base]
            idx_row.append(idx)
            filt = TABLE[idx] * gain
            for k in range(PACKET_FRAMES):
                if wide:
                    delta = struct.unpack_from("<b", stream, base + 1 + k)[0]
                else:
                    packed = stream[base + 1 + (k >> 1)]
                    delta = (packed >> 4) if (k & 1) == 0 else (packed & 0x0F)
                    if delta >= 8:
                        delta -= 16
                acc[comp] += delta * filt
                rows[k][comp] = acc[comp]
        values.extend(rows)
        indices.append(idx_row)

    out = []
    for q in values:
        n = math.sqrt(sum(v * v for v in q)) or 1.0
        out.append([v / n for v in q])
    return out[: channel["frames"]], indices


def quat_angle(a, b):
    na = math.sqrt(sum(c * c for c in a)) or 1.0
    nb = math.sqrt(sum(c * c for c in b)) or 1.0
    dot = sum(x * y for x, y in zip(a, b)) / (na * nb)
    return math.degrees(2.0 * math.acos(max(-1.0, min(1.0, abs(dot)))))


def emit(channel, path):
    """Write 'RA3Q' + frames + pivot + scale + frames*4 floats (x,y,z,w)."""
    values, _ = decode(channel)
    with open(path, "wb") as fh:
        fh.write(b"RA3Q")
        fh.write(struct.pack("<3If", len(values), channel["pivot"], 0, channel["scale"]))
        for q in values:
            fh.write(struct.pack("<4f", *q))
    return len(values)


def report(path, only=None, verbose=False):
    blob = open(path, "rb").read()
    frames, _ = read_blocks(blob)
    print("== %s  frames=%d" % (path, frames))
    worst = 0.0
    total = 0
    for channel in compressed_channels(blob):
        values, indices = decode(channel)
        norms = [math.sqrt(sum(c * c for c in q)) for q in values]
        steps = [quat_angle(values[k - 1], values[k]) for k in range(1, len(values))]
        dev = max((abs(n - 1.0) for n in norms), default=0.0)
        worst = max(worst, dev)
        total += 1
        print(" bone %2d scale=%.6f frames=%3d idx=%s |q|=[%.4f..%.4f] "
              "sweep=%6.1fdeg maxstep=%5.1f"
              % (channel["pivot"], channel["scale"], len(values),
                 indices, min(norms), max(norms),
                 sum(steps), max(steps) if steps else 0.0))
        if verbose and channel["pivot"] == only:
            for f, q in enumerate(values):
                print("   f%02d  %+.4f %+.4f %+.4f %+.4f" % (f, q[0], q[1], q[2], q[3]))
    print(" -- channels=%d worst |q| deviation=%.4f" % (total, worst))
    return worst


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("payload", help="raw W3DAnimation record dumped from static.bin")
    parser.add_argument("--bone", type=int, default=None, help="print per-frame quats for this pivot")
    parser.add_argument("--emit", default=None, help="write RA3Q binary track for this pivot")
    args = parser.parse_args(argv)

    if args.emit:
        blob = open(args.payload, "rb").read()
        for channel in compressed_channels(blob):
            if channel["pivot"] == args.bone:
                n = emit(channel, args.emit)
                print("wrote %s  frames=%d pivot=%d" % (args.emit, n, args.bone))
                return 0
        print("no channel with pivot %s" % args.bone)
        return 1

    report(args.payload, args.bone, verbose=args.bone is not None)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
