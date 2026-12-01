#include "refpack.hpp"

#include <stdexcept>

namespace ra3 {
namespace {

uint32_t be24(const uint8_t* p) {
    return (uint32_t(p[0]) << 16) | (uint32_t(p[1]) << 8) | uint32_t(p[2]);
}

}  // namespace

bool is_refpack(const std::vector<uint8_t>& data) {
    return data.size() >= 5 && data[0] == 0x10 && data[1] == 0xfb;
}

RefPackResult refpack_decompress(const std::vector<uint8_t>& data) {
    if (!is_refpack(data)) throw std::runtime_error("not a RefPack (10 FB) stream");

    RefPackResult result;
    result.declared_size = be24(data.data() + 2);
    // Flags 0x10: no compressed-size field, 3-byte decompressed size, stream at offset 5.
    size_t pos = 5;
    const size_t n = data.size();
    std::vector<uint8_t>& out = result.data;
    out.reserve(result.declared_size);

    while (pos < n) {
        const uint8_t b0 = data[pos++];
        size_t literals = 0;
        size_t length = 0;
        size_t distance = 0;
        bool end = false;

        if (b0 <= 0x7f) {
            literals = b0 & 3;
            length = ((b0 >> 2) & 7) + 3;
            if (pos >= n) throw std::runtime_error("truncated 2-byte RefPack command");
            distance = ((size_t(b0) & 0x60) << 3) + data[pos++] + 1;
        } else if (b0 <= 0xbf) {
            if (pos + 2 > n) throw std::runtime_error("truncated 3-byte RefPack command");
            const uint8_t b1 = data[pos++];
            const uint8_t b2 = data[pos++];
            literals = (b1 >> 6) & 3;
            length = (b0 & 0x3f) + 4;
            distance = ((size_t(b1) & 0x3f) << 8) + b2 + 1;
        } else if (b0 <= 0xdf) {
            if (pos + 3 > n) throw std::runtime_error("truncated 4-byte RefPack command");
            const uint8_t b1 = data[pos++];
            const uint8_t b2 = data[pos++];
            const uint8_t b3 = data[pos++];
            literals = b0 & 3;
            length = ((size_t(b0) & 0x0c) << 6) + b3 + 5;
            distance = ((size_t(b0) & 0x10) << 12) + (size_t(b1) << 8) + b2 + 1;
        } else if (b0 <= 0xfb) {
            literals = ((size_t(b0) & 0x1f) << 2) + 4;
        } else {
            literals = b0 & 3;
            end = true;
        }

        if (pos + literals > n) throw std::runtime_error("RefPack literal run overrun");
        out.insert(out.end(), data.begin() + pos, data.begin() + pos + literals);
        pos += literals;

        if (length) {
            if (distance == 0 || distance > out.size()) {
                throw std::runtime_error("RefPack match distance out of range");
            }
            for (size_t i = 0; i < length; ++i) {
                out.push_back(out[out.size() - distance]);
            }
        }

        if (result.declared_size && out.size() > result.declared_size) {
            throw std::runtime_error("RefPack output exceeds declared size");
        }
        if (end) {
            result.terminated = true;
            break;
        }
    }

    result.consumed = pos;
    if (result.declared_size && out.size() != result.declared_size) {
        throw std::runtime_error("RefPack output size mismatch: got " +
                                 std::to_string(out.size()) + " want " +
                                 std::to_string(result.declared_size));
    }
    return result;
}

}  // namespace ra3
