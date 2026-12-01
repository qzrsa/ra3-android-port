#include "tga.hpp"

#include <cstring>

namespace ra3 {
namespace {

void bgr_to_rgba(const uint8_t* src, uint8_t bpp, uint8_t* dst) {
    if (bpp == 32) {
        dst[0] = src[2];
        dst[1] = src[1];
        dst[2] = src[0];
        dst[3] = src[3];
    } else {  // 24 bpp
        dst[0] = src[2];
        dst[1] = src[1];
        dst[2] = src[0];
        dst[3] = 255;
    }
}

}  // namespace

RgbaImage decode_tga(const std::vector<uint8_t>& data) {
    RgbaImage image;
    if (data.size() < 18) {
        image.error = "header too short";
        return image;
    }

    const uint8_t id_length = data[0];
    const uint8_t cmap_type = data[1];
    const uint8_t image_type = data[2];
    const uint16_t width = uint16_t(data[12] | (data[13] << 8));
    const uint16_t height = uint16_t(data[14] | (data[15] << 8));
    const uint8_t bpp = data[16];
    const uint8_t descriptor = data[17];

    if (cmap_type != 0) {
        image.error = "color-mapped TGA not supported";
        return image;
    }
    if (image_type != 2 && image_type != 10) {
        image.error = "unsupported image type";
        return image;
    }
    if (bpp != 24 && bpp != 32) {
        image.error = "unsupported bpp";
        return image;
    }
    if (width == 0 || height == 0) {
        image.error = "zero dimension";
        return image;
    }

    const bool top_origin = (descriptor & 0x20) != 0;
    image.width = width;
    image.height = height;
    image.pixels.resize(size_t(width) * height * 4);

    size_t pos = 18 + id_length;
    const size_t pixel_bytes = bpp / 8;
    const size_t count = size_t(width) * height;
    std::vector<uint8_t> raw(count * pixel_bytes);
    std::vector<uint8_t> packet(4);

    auto read_pixel = [&](uint8_t* dst) -> bool {
        if (pos + pixel_bytes > data.size()) return false;
        std::memcpy(dst, data.data() + pos, pixel_bytes);
        pos += pixel_bytes;
        return true;
    };

    if (image_type == 2) {  // uncompressed
        for (size_t i = 0; i < count; ++i) {
            if (!read_pixel(raw.data() + i * pixel_bytes)) {
                image.error = "truncated pixel data";
                return image;
            }
        }
    } else {  // type 10: RLE
        for (size_t i = 0; i < count;) {
            if (pos >= data.size()) {
                image.error = "truncated RLE packet";
                return image;
            }
            const uint8_t header_byte = data[pos++];
            const size_t run = size_t(header_byte & 0x7f) + 1;
            if (i + run > count) {
                image.error = "RLE run overflow";
                return image;
            }
            if (header_byte & 0x80) {  // repeated packet
                if (!read_pixel(packet.data())) {
                    image.error = "truncated RLE pixel";
                    return image;
                }
                for (size_t k = 0; k < run; ++k) {
                    std::memcpy(raw.data() + (i + k) * pixel_bytes, packet.data(), pixel_bytes);
                }
            } else {  // raw packet
                for (size_t k = 0; k < run; ++k) {
                    if (!read_pixel(raw.data() + (i + k) * pixel_bytes)) {
                        image.error = "truncated RLE pixel";
                        return image;
                    }
                }
            }
            i += run;
        }
    }

    const size_t row_bytes = size_t(width) * 4;
    for (size_t row = 0; row < height; ++row) {
        const size_t src_row = top_origin ? row : (height - 1 - row);
        for (size_t col = 0; col < width; ++col) {
            bgr_to_rgba(raw.data() + (src_row * width + col) * pixel_bytes, bpp,
                        image.pixels.data() + row * row_bytes + col * 4);
        }
    }
    image.valid = true;
    return image;
}

}  // namespace ra3
