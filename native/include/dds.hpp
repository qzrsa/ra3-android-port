#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace ra3 {

// A decoded mip-0 texture, always expanded to 8-bit RGBA.
struct DdsImage {
    bool ok = false;
    std::string error;
    uint32_t width = 0;
    uint32_t height = 0;
    std::string format;              // "DXT1" / "DXT5" / "A8R8G8B8" ...
    uint32_t mip_count = 0;
    std::vector<uint8_t> rgba;       // width * height * 4
    std::string source_offset;       // where the "DDS " magic was found
};

// Texture records in static.bin carry a small container prefix
// ([u32 0][u32 12][u32 dds_size]) before the real DDS blob, so the decoder
// scans for the "DDS " magic instead of assuming offset 0.
DdsImage decode_dds(const std::vector<uint8_t>& data);

// Traditional targa files also appear in the archives; unused placeholders keep
// the header self-contained for callers that only need the struct.
}  // namespace ra3
