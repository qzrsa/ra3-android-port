#include "csf.hpp"
#include "refpack.hpp"

#include <cstring>
#include <stdexcept>

namespace ra3 {
namespace {

void append_utf16_unit(std::string& out, uint16_t u) {
    // UTF-16LE -> UTF-8. CSF files use BMP characters only (game strings);
    // surrogate pairs are still handled by the simple two-unit branch.
    if (u < 0x80) {
        out.push_back(static_cast<char>(u));
    } else if (u < 0x800) {
        out.push_back(static_cast<char>(0xC0 | (u >> 6)));
        out.push_back(static_cast<char>(0x80 | (u & 0x3F)));
    } else {
        out.push_back(static_cast<char>(0xE0 | (u >> 12)));
        out.push_back(static_cast<char>(0x80 | ((u >> 6) & 0x3F)));
        out.push_back(static_cast<char>(0x80 | (u & 0x3F)));
    }
}

}  // namespace

std::vector<CsfEntry> parse_csf(const std::vector<uint8_t>& packed) {
    std::vector<uint8_t> data;
    if (packed.size() >= 4 && std::memcmp(packed.data(), " FSC", 4) == 0) {
        data = packed;
    } else if (packed.size() >= 2 && packed[0] == 0x10 && packed[1] == 0xfb) {
        data = refpack_decompress(packed).data;
    } else {
        throw std::runtime_error("csf payload is neither FSC nor RefPack");
    }
    if (data.size() < 24 || std::memcmp(data.data(), " FSC", 4) != 0) {
        throw std::runtime_error("csf stream too short");
    }
    const auto rd32 = [&data](size_t pos) -> uint32_t {
        return uint32_t(data[pos]) | (uint32_t(data[pos + 1]) << 8) |
               (uint32_t(data[pos + 2]) << 16) | (uint32_t(data[pos + 3]) << 24);
    };
    const uint32_t nlabels = rd32(8);
    size_t pos = 24;  // magic + version + labels + strings + two reserved dwords
    std::vector<CsfEntry> out;
    out.reserve(nlabels);
    for (uint32_t i = 0; i < nlabels; ++i) {
        if (pos + 12 > data.size() ||
            std::memcmp(data.data() + pos, " LBL", 4) != 0) {
            throw std::runtime_error("csf label magic broken");
        }
        const uint32_t raw_count = rd32(pos + 4);
        const uint32_t count = raw_count & 0x7fffffffu;
        const uint32_t name_len = rd32(pos + 8);
        pos += 12;
        if (pos + name_len > data.size()) {
            throw std::runtime_error("csf label name truncated");
        }
        CsfEntry entry;
        entry.label.assign(reinterpret_cast<const char*>(data.data()) + pos,
                           name_len);
        pos += name_len;
        for (uint32_t v = 0; v < count; ++v) {
            if (pos + 8 > data.size() ||
                std::memcmp(data.data() + pos, " RTS", 4) != 0) {
                throw std::runtime_error("csf value magic broken");
            }
            const uint32_t units = rd32(pos + 4);
            pos += 8;
            if (pos + static_cast<size_t>(units) * 2 > data.size()) {
                throw std::runtime_error("csf value truncated");
            }
            if (v == 0) {
                for (uint32_t u = 0; u < units; ++u) {
                    const size_t at = pos + static_cast<size_t>(u) * 2;
                    const uint16_t raw = static_cast<uint16_t>(
                        data[at] | (data[at + 1] << 8));
                    append_utf16_unit(entry.text, static_cast<uint16_t>(~raw));
                }
            }
            pos += static_cast<size_t>(units) * 2;
            if (raw_count & 0x80000000u) {
                pos += 4;  // optional audio-file dword after each value
            }
        }
        out.push_back(std::move(entry));
    }
    return out;
}

}  // namespace ra3
