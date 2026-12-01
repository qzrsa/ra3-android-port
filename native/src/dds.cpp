#include "dds.hpp"

#include <algorithm>
#include <cstring>

namespace ra3 {
namespace {

uint32_t rd32(const uint8_t* p) {
    return static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8) |
           (static_cast<uint32_t>(p[2]) << 16) | (static_cast<uint32_t>(p[3]) << 24);
}

void write_px(std::vector<uint8_t>& out, size_t index, uint8_t r, uint8_t g, uint8_t b, uint8_t a) {
    const size_t o = index * 4;
    if (o + 3 >= out.size()) return;
    out[o] = r;
    out[o + 1] = g;
    out[o + 2] = b;
    out[o + 3] = a;
}

// DXT1 colour block: two RGB565 endpoints plus 16 two-bit selectors.
void decode_color_block(const uint8_t* block, uint8_t colors[4][4], bool& transparent_used) {
    const uint16_t c0 = static_cast<uint16_t>(block[0] | (block[1] << 8));
    const uint16_t c1 = static_cast<uint16_t>(block[2] | (block[3] << 8));
    auto expand = [](uint16_t c, uint8_t* out) {
        const uint8_t r = static_cast<uint8_t>((c >> 11) & 0x1f);
        const uint8_t g = static_cast<uint8_t>((c >> 5) & 0x3f);
        const uint8_t b = static_cast<uint8_t>(c & 0x1f);
        out[0] = static_cast<uint8_t>((r << 3) | (r >> 2));
        out[1] = static_cast<uint8_t>((g << 2) | (g >> 4));
        out[2] = static_cast<uint8_t>((b << 3) | (b >> 2));
        out[3] = 255;
    };
    expand(c0, colors[0]);
    expand(c1, colors[1]);
    if (c0 > c1) {
        for (int i = 0; i < 3; ++i) {
            colors[2][i] = static_cast<uint8_t>((2 * colors[0][i] + colors[1][i]) / 3);
            colors[3][i] = static_cast<uint8_t>((colors[0][i] + 2 * colors[1][i]) / 3);
        }
        colors[2][3] = 255;
        colors[3][3] = 255;
    } else {
        for (int i = 0; i < 3; ++i) {
            colors[2][i] = static_cast<uint8_t>((colors[0][i] + colors[1][i]) / 2);
            colors[3][i] = 0;
        }
        colors[2][3] = 255;
        colors[3][3] = 0;          // punch-through alpha
        transparent_used = true;
    }
}

void blit_block(DdsImage& image, uint32_t bx, uint32_t by, const uint8_t colors[4][4],
                const uint8_t* selectors) {
    for (uint32_t py = 0; py < 4; ++py) {
        const uint32_t y = by + py;
        if (y >= image.height) break;
        for (uint32_t px = 0; px < 4; ++px) {
            const uint32_t x = bx + px;
            if (x >= image.width) continue;
            const uint32_t bit = py * 4 + px;
            const uint32_t sel = (selectors[bit >> 2] >> ((bit & 3) * 2)) & 0x3;
            write_px(image.rgba, static_cast<size_t>(y) * image.width + x,
                     colors[sel][0], colors[sel][1], colors[sel][2], colors[sel][3]);
        }
    }
}

void decode_dxt1(DdsImage& image, const uint8_t* data, size_t size) {
    const uint32_t bw = (image.width + 3) / 4;
    const uint32_t bh = (image.height + 3) / 4;
    for (uint32_t by = 0; by < bh; ++by) {
        for (uint32_t bx = 0; bx < bw; ++bx) {
            const size_t off = (static_cast<size_t>(by) * bw + bx) * 8;
            if (off + 8 > size) return;
            uint8_t colors[4][4];
            bool transparent = false;
            decode_color_block(data + off, colors, transparent);
            blit_block(image, bx * 4, by * 4, colors, data + off + 4);
        }
    }
}

// DXT2/DXT4 store colour already multiplied by alpha. GLES expects straight
// alpha, so divide it back out; otherwise dark fringes appear wherever a
// partially transparent texel is blended.
void write_straight(std::vector<uint8_t>& rgba, size_t index,
                    const uint8_t colors[4], uint8_t a, bool premultiplied) {
    if (!premultiplied || a == 0) {
        write_px(rgba, index, colors[0], colors[1], colors[2], a);
        return;
    }
    const int r = std::min(255, static_cast<int>(colors[0]) * 255 / a);
    const int g = std::min(255, static_cast<int>(colors[1]) * 255 / a);
    const int b = std::min(255, static_cast<int>(colors[2]) * 255 / a);
    write_px(rgba, index, static_cast<uint8_t>(r), static_cast<uint8_t>(g),
             static_cast<uint8_t>(b), a);
}

// DXT3 (and its premultiplied sibling DXT2) carries an explicit 4-bit alpha
// per texel in the first 64 bits of the block. Treating it as DXT5's
// interpolated alpha turns sharp cut-outs into soft gradients.
void decode_dxt3(DdsImage& image, const uint8_t* data, size_t size, bool premultiplied) {
    const uint32_t bw = (image.width + 3) / 4;
    const uint32_t bh = (image.height + 3) / 4;
    for (uint32_t by = 0; by < bh; ++by) {
        for (uint32_t bx = 0; bx < bw; ++bx) {
            const size_t off = (static_cast<size_t>(by) * bw + bx) * 16;
            if (off + 16 > size) return;
            const uint8_t* block = data + off;
            uint8_t colors[4][4];
            bool transparent = false;
            decode_color_block(block + 8, colors, transparent);
            for (uint32_t py = 0; py < 4; ++py) {
                const uint32_t y = by * 4 + py;
                if (y >= image.height) break;
                for (uint32_t px = 0; px < 4; ++px) {
                    const uint32_t x = bx * 4 + px;
                    if (x >= image.width) continue;
                    const uint32_t bit = py * 4 + px;
                    const uint8_t nibble = (block[bit >> 1] >> ((bit & 1) * 4)) & 0xf;
                    const uint8_t a = static_cast<uint8_t>(nibble * 17);
                    const uint32_t sel = (static_cast<uint32_t>(block[12 + (bit >> 2)]) >>
                                          ((bit & 3) * 2)) & 0x3;
                    write_straight(image.rgba, static_cast<size_t>(y) * image.width + x,
                                   colors[sel], a, premultiplied);
                }
            }
        }
    }
}

void decode_dxt5(DdsImage& image, const uint8_t* data, size_t size, bool premultiplied) {
    const uint32_t bw = (image.width + 3) / 4;
    const uint32_t bh = (image.height + 3) / 4;
    for (uint32_t by = 0; by < bh; ++by) {
        for (uint32_t bx = 0; bx < bw; ++bx) {
            const size_t off = (static_cast<size_t>(by) * bw + bx) * 16;
            if (off + 16 > size) return;
            const uint8_t* block = data + off;
            const uint8_t a0 = block[0];
            const uint8_t a1 = block[1];
            uint8_t alphas[8];
            alphas[0] = a0;
            alphas[1] = a1;
            if (a0 > a1) {
                for (int i = 0; i < 6; ++i) {
                    alphas[2 + i] = static_cast<uint8_t>(
                        ((6 - i) * a0 + (1 + i) * a1) / 7);
                }
            } else {
                for (int i = 0; i < 4; ++i) {
                    alphas[2 + i] = static_cast<uint8_t>(
                        ((4 - i) * a0 + (1 + i) * a1) / 5);
                }
                alphas[6] = 0;
                alphas[7] = 255;
            }
            uint64_t bits = 0;
            for (int i = 0; i < 6; ++i) bits |= static_cast<uint64_t>(block[2 + i]) << (8 * i);
            uint8_t colors[4][4];
            bool transparent = false;
            decode_color_block(block + 8, colors, transparent);
            for (uint32_t py = 0; py < 4; ++py) {
                const uint32_t y = by * 4 + py;
                if (y >= image.height) break;
                for (uint32_t px = 0; px < 4; ++px) {
                    const uint32_t x = bx * 4 + px;
                    if (x >= image.width) continue;
                    const uint32_t bit = py * 4 + px;
                    const uint32_t sel = (static_cast<uint32_t>(block[12 + (bit >> 2)]) >>
                                          ((bit & 3) * 2)) & 0x3;
                    const uint8_t a = alphas[(bits >> (3 * bit)) & 0x7];
                    write_straight(image.rgba, static_cast<size_t>(y) * image.width + x,
                                   colors[sel], a, premultiplied);
                }
            }
        }
    }
}

void decode_uncompressed(DdsImage& image, const uint8_t* data, size_t size,
                         uint32_t bits, uint32_t rm, uint32_t gm, uint32_t bm, uint32_t am) {
    auto extract = [](uint32_t value, uint32_t mask) -> uint8_t {
        if (mask == 0) return 255;
        int shift = 0;
        while (((mask >> shift) & 1u) == 0 && shift < 32) ++shift;
        const uint32_t field = (value & mask) >> shift;
        uint32_t field_max = mask >> shift;
        if (field_max == 0) return 0;
        return static_cast<uint8_t>((field * 255 + field_max / 2) / field_max);
    };
    const uint32_t bytes_per_pixel = bits / 8;
    if (bytes_per_pixel == 0 || bytes_per_pixel > 4) {
        image.error = "unsupported pixel size";
        image.ok = false;
        return;
    }
    for (uint32_t y = 0; y < image.height; ++y) {
        for (uint32_t x = 0; x < image.width; ++x) {
            const size_t off = (static_cast<size_t>(y) * image.width + x) * bytes_per_pixel;
            if (off + bytes_per_pixel > size) return;
            uint32_t value = 0;
            for (uint32_t i = 0; i < bytes_per_pixel; ++i) value |= static_cast<uint32_t>(data[off + i]) << (8 * i);
            write_px(image.rgba, static_cast<size_t>(y) * image.width + x,
                     extract(value, rm), extract(value, gm), extract(value, bm), extract(value, am));
        }
    }
}

}  // namespace

DdsImage decode_dds(const std::vector<uint8_t>& data) {
    DdsImage image;
    if (data.size() < 128) {
        image.error = "too small";
        return image;
    }
    size_t base = 0;
    bool found = false;
    const size_t scan = data.size() < 4096 ? data.size() - 4 : 4096;
    for (size_t i = 0; i + 4 <= scan; ++i) {
        if (data[i] == 'D' && data[i + 1] == 'D' && data[i + 2] == 'S' && data[i + 3] == ' ') {
            base = i;
            found = true;
            break;
        }
    }
    if (!found) {
        image.error = "no DDS magic";
        return image;
    }
    image.source_offset = std::to_string(base);
    const uint8_t* header = data.data() + base;
    if (data.size() < base + 128) {
        image.error = "truncated header";
        return image;
    }
    const uint32_t header_size = rd32(header + 4);
    if (header_size != 124) {
        image.error = "bad header size";
        return image;
    }
    image.height = rd32(header + 12);
    image.width = rd32(header + 16);
    image.mip_count = rd32(header + 28);
    const uint32_t pf_flags = rd32(header + 80);
    const uint32_t four_cc = rd32(header + 84);
    const uint32_t bits = rd32(header + 88);
    const uint32_t rm = rd32(header + 92);
    const uint32_t gm = rd32(header + 96);
    const uint32_t bm = rd32(header + 100);
    const uint32_t am = rd32(header + 104);
    if (image.width == 0 || image.height == 0 || image.width > 4096 || image.height > 4096) {
        image.error = "bad dimensions";
        return image;
    }
    image.rgba.assign(static_cast<size_t>(image.width) * image.height * 4, 0);
    const uint8_t* pixels = header + 128;
    const size_t pixel_size = data.size() - base - 128;

    char cc[5] = {0, 0, 0, 0};
    if (pf_flags & 0x4) {
        cc[0] = static_cast<char>(four_cc & 0xff);
        cc[1] = static_cast<char>((four_cc >> 8) & 0xff);
        cc[2] = static_cast<char>((four_cc >> 16) & 0xff);
        cc[3] = static_cast<char>((four_cc >> 24) & 0xff);
    }
    image.format = cc[0] ? std::string(cc) : ("RGB" + std::to_string(bits));

    if (std::strcmp(cc, "DXT1") == 0) {
        decode_dxt1(image, pixels, pixel_size);
    } else if (std::strcmp(cc, "DXT5") == 0) {
        decode_dxt5(image, pixels, pixel_size, false);
    } else if (std::strcmp(cc, "DXT4") == 0) {
        decode_dxt5(image, pixels, pixel_size, true);
    } else if (std::strcmp(cc, "DXT3") == 0) {
        decode_dxt3(image, pixels, pixel_size, false);
    } else if (std::strcmp(cc, "DXT2") == 0) {
        decode_dxt3(image, pixels, pixel_size, true);
    } else {
        decode_uncompressed(image, pixels, pixel_size, bits, rm, gm, bm, am);
    }
    image.ok = image.error.empty();
    return image;
}

}  // namespace ra3
