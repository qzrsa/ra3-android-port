#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace ra3 {

/**
 * One compressed quaternion channel of a `W3DAnimation` record.
 *
 * The block tag is `0x77f97305`. The payload is `packet_count` packets of 68
 * bytes; packet `p` holds four components, component `c` starting at
 * `p*68 + c*17` and laid out as one filter index byte plus sixteen signed
 * deltas. The engine integrates each component independently:
 *
 *     value(frame) += delta * filtertable[index] * Scale * 0.0625
 *
 * where `filtertable` is the 256-entry ramp (16 powers of ten followed by
 * 240 x `1 - sin(radians(0.375 * i))`). The `0.0625` lives at `0xc0a134` and
 * is the only constant that cannot be derived from the file itself.
 */
struct W3dAnimChannel {
    uint32_t pivot = 0;      ///< bone index this channel drives
    uint32_t frames = 0;     ///< NumFrames from the block header
    float scale = 0.0f;      ///< quantisation base
    uint32_t bits = 8;       ///< 8 for the shipping data, 4 is the other flavour
    /** # of components per frame: 4 = quaternion, 1..3 = translation track. */
    uint32_t components = 4;
    /**
     * Field +4 of the compressed block: 0/1/2 = translation X/Y/Z,
     * 3 = quaternion. Without it a scalar track cannot be assigned to an axis.
     */
    uint32_t axis = 3;
    float initial[4] = {0, 0, 0, 1};
    std::vector<uint8_t> stream;
};

/** A parsed `W3DAnimation` record: the frame count plus every quaternion channel. */
struct W3dAnimation {
    bool ok = false;
    std::string error;
    uint32_t frames = 0;
    float fps = 24.0f;
    std::vector<W3dAnimChannel> channels;

    /** Decoded track for `bone`, or an empty vector when the bone is not animated. */
    std::vector<float> sample(uint32_t bone) const;  // frames * 4 floats, xyzw
};

/**
 * Parse a raw `W3DAnimation` payload (the bytes of one `static.bin` record).
 *
 * Only the compressed channel tag is kept; `0x60d8cf69` channels are skipped
 * because they already carry plain keyframes.
 */
W3dAnimation parse_animation(const std::vector<uint8_t>& payload);

/** Parse straight from a file, for the host probe. */
W3dAnimation load_animation(const std::string& path);

/**
 * Decode one channel into `frames * 4` floats.
 *
 * Values are normalised per frame; the raw integration is already unit to
 * within 4e-5, so normalising only removes accumulated 8-bit noise.
 */
std::vector<float> decode_channel(const W3dAnimChannel& channel);

/** The 256-entry filter table, generated exactly like the engine does. */
const float* animation_filter_table();

}  // namespace ra3
