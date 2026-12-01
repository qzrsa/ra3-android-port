#include "map_file.hpp"
#include "refpack.hpp"

#include <algorithm>
#include <cstring>
#include <iomanip>
#include <sstream>

namespace ra3 {
namespace {

uint32_t le32(const uint8_t* p) {
    return uint32_t(p[0]) | (uint32_t(p[1]) << 8) |
           (uint32_t(p[2]) << 16) | (uint32_t(p[3]) << 24);
}

}  // namespace

std::vector<uint8_t> map_inner_stream(const std::vector<uint8_t>& packed) {
    // RA3 maps are double-RefPack: outer stream -> EAR header (magic + u32 + inner stream)
    // -> inner stream -> CkMp chunk list.
    const auto outer = refpack_decompress(packed).data;
    if (outer.size() < 12) throw std::runtime_error("map outer too short");
    if (std::memcmp(outer.data(), "EAR\0", 4) != 0) {
        throw std::runtime_error("map outer magic is not EAR");
    }
    if (!is_refpack(std::vector<uint8_t>(outer.begin() + 8, outer.end()))) {
        throw std::runtime_error("map inner stream is not RefPack");
    }
    return refpack_decompress(std::vector<uint8_t>(outer.begin() + 8, outer.end())).data;
}

MapInfo parse_map(const std::vector<uint8_t>& packed) {
    MapInfo info;
    info.packed_size = static_cast<uint32_t>(packed.size());
    try {
        const auto outer = refpack_decompress(packed).data;
        info.outer_size = static_cast<uint32_t>(outer.size());
        if (outer.size() < 12) throw std::runtime_error("map outer too short");
        info.outer_magic.assign(reinterpret_cast<const char*>(outer.data()), 4);
        if (info.outer_magic != std::string("EAR\0", 4)) {
            throw std::runtime_error("map outer magic is not EAR");
        }
        const std::vector<uint8_t> inner_packed(outer.begin() + 8, outer.end());
        if (!is_refpack(inner_packed)) throw std::runtime_error("inner is not RefPack");
        const auto inner = refpack_decompress(inner_packed).data;
        info.inner_size = static_cast<uint32_t>(inner.size());
        if (inner.size() < 4) throw std::runtime_error("map inner too short");
        info.inner_magic.assign(reinterpret_cast<const char*>(inner.data()), 4);
        if (info.inner_magic != "CkMp") throw std::runtime_error("inner magic is not CkMp");

        // CkMp header: repeated [u32 LE chunk-id][u8 name-length][name bytes].
        size_t pos = 4;
        while (pos + 5 <= inner.size()) {
            const uint8_t name_len = inner[pos + 4];
            if (name_len == 0 || name_len > 64 || pos + 5 + name_len > inner.size()) break;
            const std::string name(
                reinterpret_cast<const char*>(inner.data() + pos + 5), name_len);
            bool printable = true;
            for (char c : name) {
                if (c < 0x20 || c > 0x7e) { printable = false; break; }
            }
            if (!printable) break;
            info.field_names.push_back(name);
            pos += 5 + name_len;
        }

        const std::string asset_key = "AssetList";
        const auto it = std::search(inner.begin(), inner.end(),
                                    asset_key.begin(), asset_key.end());
        if (it != inner.end()) {
            const size_t p = static_cast<size_t>(it - inner.begin());
            if (p + 27 <= inner.size()) {
                info.header_a = le32(inner.data() + p + 19);
                info.header_b = le32(inner.data() + p + 23);
            }
            const size_t tail = p + 9;
            if (tail + 16 <= inner.size()) {
                std::ostringstream oss;
                oss << std::hex << std::setfill('0');
                for (size_t k = 0; k < 16; ++k) {
                    if (k) oss << ' ';
                    oss << std::setw(2) << unsigned(inner[tail + k]);
                }
                info.asset_list_tail_hex = oss.str();
            }
        }
        info.ok = !info.field_names.empty();
    } catch (const std::exception& exc) {
        info.error = exc.what();
    }
    return info;
}

}  // namespace ra3
