#include "w3danim.hpp"

#include <cmath>
#include <cstring>
#include <fstream>

namespace ra3 {
namespace {

constexpr uint32_t TAG_W3D_ANIMATION = 0x77F97305u;
constexpr size_t PACKET_BYTES = 68;
constexpr size_t PACKET_FRAMES = 16;
constexpr size_t COMPONENT_BYTES = 1 + PACKET_FRAMES;  // index byte + 16 deltas
constexpr float DELTA_GAIN = 0.0625f;                  // [0xc0a134]

uint32_t rd32(const uint8_t* p) {
    return static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8) |
           (static_cast<uint32_t>(p[2]) << 16) | (static_cast<uint32_t>(p[3]) << 24);
}

float rdf32(const uint8_t* p) {
    const uint32_t bits = rd32(p);
    float value = 0.0f;
    std::memcpy(&value, &bits, sizeof(value));
    return value;
}

}  // namespace

const float* animation_filter_table() {
    static float table[256];
    static bool ready = false;
    if (!ready) {
        const float decade[16] = {1e-8f, 1e-7f, 1e-6f, 1e-5f, 1e-4f, 1e-3f,
                                  1e-2f, 1e-1f, 1e0f,  1e1f,  1e2f,  1e3f,
                                  1e4f,  1e5f,  1e6f,  1e7f};
        for (int i = 0; i < 16; ++i) table[i] = decade[i];
        // 0x99bda0: 1 - sin(i * 0.375deg), 240 entries writing to 0xcb8840.
        for (int i = 0; i < 240; ++i) {
            table[16 + i] = 1.0f - std::sin(static_cast<float>(i) * 0.375f *
                                           3.14159265358979323846f / 180.0f);
        }
        ready = true;
    }
    return table;
}

std::vector<float> decode_channel(const W3dAnimChannel& channel) {
    const float* table = animation_filter_table();
    const float gain = channel.scale * DELTA_GAIN;
    // Two flavours of stream: eight-bit deltas are one byte each (17 bytes per
    // component), four-bit deltas are nibbles (a filter byte plus eight packed
    // bytes = 9). The stride scales with the component count, so a translation
    // channel (VectorLen 1..3) is not four-component packets in disguise.
    const uint32_t comps = channel.components == 0 ? 4u
                          : (channel.components > 4u ? 4u : channel.components);
    const bool wide = channel.bits != 4;
    const size_t compBytes = wide ? static_cast<size_t>(COMPONENT_BYTES) : 9u;
    const size_t packetBytes = compBytes * comps;
    const size_t packets = packetBytes ? channel.stream.size() / packetBytes : 0;
    std::vector<float> out;
    out.reserve(packets * PACKET_FRAMES * 4);

    float acc[4] = {channel.initial[0], channel.initial[1], channel.initial[2],
                    channel.initial[3]};

    for (size_t p = 0; p < packets; ++p) {
        float rows[PACKET_FRAMES][4] = {};
        for (size_t c = 0; c < comps; ++c) {
            const size_t base = p * packetBytes + c * compBytes;
            const float filter = table[channel.stream[base]] * gain;
            if (wide) {
                for (size_t k = 0; k < PACKET_FRAMES; ++k) {
                    const int8_t delta =
                        static_cast<int8_t>(channel.stream[base + 1 + k]);
                    acc[c] += static_cast<float>(delta) * filter;
                    rows[k][c] = acc[c];
                }
            } else {
                // 16 four-bit deltas, high nibble first; -8..7 signed.
                for (size_t k = 0; k < PACKET_FRAMES; ++k) {
                    const uint8_t packed = channel.stream[base + 1 + (k >> 1)];
                    int delta = (k & 1) ? (packed & 0x0f) : (packed >> 4);
                    if (delta >= 8) delta -= 16;
                    acc[c] += static_cast<float>(delta) * filter;
                    rows[k][c] = acc[c];
                }
            }
        }
        for (size_t k = 0; k < PACKET_FRAMES; ++k) {
            if (comps == 4) {
                // Rotation: renormalise, the integer deltas only keep it close.
                const float len = std::sqrt(rows[k][0] * rows[k][0] +
                                            rows[k][1] * rows[k][1] +
                                            rows[k][2] * rows[k][2] +
                                            rows[k][3] * rows[k][3]);
                const float inv = len > 0.0f ? 1.0f / len : 1.0f;
                for (size_t c = 0; c < 4; ++c) out.push_back(rows[k][c] * inv);
            } else {
                // Translation: keep the numbers, pad so one frame stays 4 floats.
                out.push_back(rows[k][0]);
                out.push_back(comps > 1 ? rows[k][1] : 0.0f);
                out.push_back(comps > 2 ? rows[k][2] : 0.0f);
                out.push_back(0.0f);
            }
        }
    }

    const size_t want = static_cast<size_t>(channel.frames) * 4;
    if (out.size() > want) out.resize(want);
    return out;
}

std::vector<float> W3dAnimation::sample(uint32_t bone) const {
    for (const auto& channel : channels) {
        if (channel.pivot == bone) return decode_channel(channel);
    }
    return {};
}

W3dAnimation parse_animation(const std::vector<uint8_t>& payload) {
    W3dAnimation anim;
    if (payload.size() < 24) {
        anim.error = "animation payload shorter than the 24-byte header";
        return anim;
    }
    anim.frames = rd32(&payload[8]);
    const uint32_t animated = rd32(&payload[16]);
    anim.fps = static_cast<float>(rd32(&payload[20]));
    if (anim.fps <= 0.0f) anim.fps = 24.0f;

    if (24 + static_cast<size_t>(animated) * 4 > payload.size()) {
        anim.error = "block table runs past the payload";
        return anim;
    }

    for (uint32_t i = 0; i < animated; ++i) {
        const size_t start = rd32(&payload[24 + i * 4]);
        if (start + 60 > payload.size()) continue;
        if (rd32(&payload[start]) != TAG_W3D_ANIMATION) continue;

        W3dAnimChannel channel;
        channel.axis = rd32(&payload[start + 4]);
        channel.frames = rd32(&payload[start + 8]);
        channel.pivot = rd32(&payload[start + 16]);
        channel.scale = rdf32(&payload[start + 20]);
        const size_t baseOff = rd32(&payload[start + 28]);
        channel.bits = rd32(&payload[start + 32]);
        const size_t streamBytes = rd32(&payload[start + 36]);
        const size_t streamOff = rd32(&payload[start + 40]);
        channel.components = rd32(&payload[start + 12]);
        if (baseOff + 16 > payload.size()) continue;
        if (streamOff + streamBytes > payload.size()) continue;

        for (int c = 0; c < 4; ++c) channel.initial[c] = rdf32(&payload[baseOff + c * 4]);
        channel.stream.assign(payload.begin() + streamOff,
                              payload.begin() + streamOff + streamBytes);
        anim.channels.push_back(std::move(channel));
    }

    anim.ok = true;
    return anim;
}

W3dAnimation load_animation(const std::string& path) {
    std::ifstream file(path, std::ios::binary);
    if (!file) {
        W3dAnimation anim;
        anim.error = "cannot open " + path;
        return anim;
    }
    std::vector<uint8_t> blob((std::istreambuf_iterator<char>(file)),
                              std::istreambuf_iterator<char>());
    return parse_animation(blob);
}

}  // namespace ra3
