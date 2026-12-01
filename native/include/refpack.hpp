#pragma once

#include <cstddef>
#include <cstdint>
#include <vector>

namespace ra3 {

/** EA RefPack LZ77 stream, as used inside RA3 .big entries.
 *
 *  Two headers occur in the retail data:
 *    10 FB <u24 be size>            command stream at offset 5
 *    90 FB <u32 be size>            command stream at offset 6   (large asset streams)
 */
struct RefPackResult {
    std::vector<uint8_t> data;
    uint32_t declared_size = 0;
    bool terminated = false;     // saw an 0xFC..0xFF end command
    size_t consumed = 0;         // input bytes consumed
    bool wide_header = false;    // 90 FB, 32-bit size field
};

/** True when the buffer starts with a supported RefPack signature. */
bool is_refpack(const std::vector<uint8_t>& data);

/** Expand a RefPack stream. Throws std::runtime_error on malformed input. */
RefPackResult refpack_decompress(const std::vector<uint8_t>& data);

}  // namespace ra3
