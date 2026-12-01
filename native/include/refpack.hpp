#pragma once

#include <cstddef>
#include <cstdint>
#include <vector>

namespace ra3 {

/** EA RefPack (FB10) LZ77 stream, as used inside RA3 .big entries. */
struct RefPackResult {
    std::vector<uint8_t> data;
    uint32_t declared_size = 0;  // 3-byte big-endian field at offset 2
    bool terminated = false;     // saw an 0xFC..0xFF end command
    size_t consumed = 0;         // input bytes consumed
};

/** True when the buffer starts with the 10 FB signature. */
bool is_refpack(const std::vector<uint8_t>& data);

/** Expand a RefPack stream. Throws std::runtime_error on malformed input. */
RefPackResult refpack_decompress(const std::vector<uint8_t>& data);

}  // namespace ra3
