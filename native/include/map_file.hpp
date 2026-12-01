#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace ra3 {

/** Parsed header of a RA3 .map (double RefPack + EAR/CkMp chunk stream). */
struct MapInfo {
    bool ok = false;
    uint32_t packed_size = 0;
    uint32_t outer_size = 0;
    uint32_t inner_size = 0;
    std::string outer_magic;
    std::string inner_magic;
    uint32_t header_a = 0;  // u32 at AssetList + 19
    uint32_t header_b = 0;  // u32 at AssetList + 23
    std::vector<std::string> field_names;
    std::string asset_list_tail_hex;  // first 16 bytes after AssetList header
    std::string error;
};

/** Parse and validate a packed .map entry. */
MapInfo parse_map(const std::vector<uint8_t>& packed);

/** Return the fully decompressed inner chunk stream (for future geometry parsing). */
std::vector<uint8_t> map_inner_stream(const std::vector<uint8_t>& packed);

}  // namespace ra3
