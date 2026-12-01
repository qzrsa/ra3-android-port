#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace ra3 {

/** Decoded 32-bit RGBA image. */
struct RgbaImage {
    uint16_t width = 0;
    uint16_t height = 0;
    std::vector<uint8_t> pixels;  // width * height * 4, top-left origin
    bool valid = false;
    std::string error;
};

/** Decode a standard TGA (type 2 / 10, 24 or 32 bpp) into top-left RGBA8888. */
RgbaImage decode_tga(const std::vector<uint8_t>& data);

}  // namespace ra3
