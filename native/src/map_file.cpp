#include "map_file.hpp"
#include "big_archive.hpp"
#include "refpack.hpp"
#include "tga.hpp"

#include <algorithm>
#include <array>
#include <cctype>
#include <cmath>
#include <cstring>
#include <iomanip>
#include <map>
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

        // CkMp: u32 numAssetStrings, then for i = N..1:
        // [u8 name-length][ASCII name][u32 asset index == i].
        size_t pos = 4;
        if (pos + 4 > inner.size()) throw std::runtime_error("CkMp name count truncated");
        const uint32_t num_names = le32(inner.data() + pos);
        pos += 4;
        if (num_names > 4096) throw std::runtime_error("implausible asset name count");
        for (uint32_t i = num_names; i >= 1; --i) {
            if (pos >= inner.size()) throw std::runtime_error("asset name truncated");
            const uint8_t len = inner[pos++];
            if (len == 0 || pos + len + 4 > inner.size()) {
                throw std::runtime_error("asset name payload truncated");
            }
            info.field_names.emplace_back(
                reinterpret_cast<const char*>(inner.data() + pos), len);
            pos += len;
            if (le32(inner.data() + pos) != i) {
                throw std::runtime_error("asset index mismatch");
            }
            pos += 4;
        }
        info.header_a = num_names;
        uint32_t chunk_count = 0;
        while (pos + 10 <= inner.size()) {
            const uint32_t size = le32(inner.data() + pos + 6);
            pos += 10;
            if (size > inner.size() - pos) {
                throw std::runtime_error("chunk payload truncated");
            }
            pos += size;
            ++chunk_count;
        }
        if (pos != inner.size()) throw std::runtime_error("trailing bytes after chunks");
        info.header_b = chunk_count;
        info.ok = !info.field_names.empty();
    } catch (const std::exception& exc) {
        info.error = exc.what();
    }
    return info;
}

namespace {

struct RawChunk {
    uint16_t version = 0;
    std::vector<uint8_t> data;
};

std::map<std::string, RawChunk> split_chunks(const std::vector<uint8_t>& inner) {
    if (inner.size() < 8 || std::memcmp(inner.data(), "CkMp", 4) != 0) {
        throw std::runtime_error("inner stream is not CkMp");
    }
    size_t pos = 4;
    const uint32_t num_names = le32(inner.data() + pos);
    pos += 4;
    std::map<uint32_t, std::string> names;
    for (uint32_t i = num_names; i >= 1; --i) {
        if (pos >= inner.size()) throw std::runtime_error("asset name table truncated");
        const uint8_t len = inner[pos++];
        if (len == 0 || pos + len + 4 > inner.size()) {
            throw std::runtime_error("asset name entry truncated");
        }
        names[i] = std::string(reinterpret_cast<const char*>(inner.data() + pos), len);
        pos += len;
        const uint32_t index = le32(inner.data() + pos);
        pos += 4;
        if (index != i) throw std::runtime_error("asset index mismatch");
    }

    std::map<std::string, RawChunk> chunks;
    while (pos + 10 <= inner.size()) {
        const uint32_t index = le32(inner.data() + pos);
        pos += 4;
        const auto it = names.find(index);
        if (it == names.end()) throw std::runtime_error("unknown asset index");
        RawChunk chunk;
        chunk.version = static_cast<uint16_t>(inner[pos] | (inner[pos + 1] << 8));
        pos += 2;
        const uint32_t size = le32(inner.data() + pos);
        pos += 4;
        if (size > inner.size() - pos) throw std::runtime_error("chunk payload truncated");
        chunk.data.assign(inner.begin() + pos, inner.begin() + pos + size);
        pos += size;
        chunks[it->second] = std::move(chunk);
    }
    return chunks;
}

std::array<uint8_t, 3> palette_color(const std::string& name) {
    const std::string lower = [&] {
        std::string s = name;
        std::transform(s.begin(), s.end(), s.begin(),
                       [](unsigned char c) { return static_cast<char>(std::tolower(c)); });
        return s;
    }();
    if (lower.find("grass") != std::string::npos) return {{72, 132, 62}};
    if (lower.find("sand") != std::string::npos) return {{206, 183, 124}};
    if (lower.find("dirt") != std::string::npos) return {{143, 108, 74}};
    if (lower.find("snow") != std::string::npos || lower.find("ice") != std::string::npos) {
        return {{221, 230, 234}};
    }
    if (lower.find("rock") != std::string::npos) return {{126, 121, 113}};
    if (lower.find("pavement") != std::string::npos ||
        lower.find("concrete") != std::string::npos ||
        lower.find("road") != std::string::npos) {
        return {{150, 148, 140}};
    }
    uint32_t hash = 2166136261u;
    for (char c : name) hash = (hash ^ static_cast<uint8_t>(c)) * 16777619u;
    return {{static_cast<uint8_t>(80 + hash % 120),
             static_cast<uint8_t>(80 + (hash >> 8) % 120),
             static_cast<uint8_t>(80 + (hash >> 16) % 120)}};
}

std::array<uint8_t, 3> texture_average(const std::vector<uint8_t>& packed_tga) {
    const auto decoded = is_refpack(packed_tga)
                             ? refpack_decompress(packed_tga).data
                             : packed_tga;
    const auto image = decode_tga(decoded);
    if (!image.valid) return {{0, 0, 0}};
    uint64_t r = 0, g = 0, b = 0, n = 0;
    const size_t stride = std::max<size_t>(1, image.pixels.size() / 4096);
    for (size_t i = 0; i + 3 < image.pixels.size(); i += 4 * stride) {
        r += image.pixels[i];
        g += image.pixels[i + 1];
        b += image.pixels[i + 2];
        ++n;
    }
    if (n == 0) return {{0, 0, 0}};
    return {{static_cast<uint8_t>(r / n), static_cast<uint8_t>(g / n),
             static_cast<uint8_t>(b / n)}};
}

}  // namespace

TerrainData parse_terrain(const std::vector<uint8_t>& packed,
                          const std::string& terrain_big) {
    TerrainData out;
    try {
        const auto inner = map_inner_stream(packed);
        const auto chunks = split_chunks(inner);
        out.chunk_count = static_cast<uint32_t>(chunks.size());
        const auto hit_h = chunks.find("HeightMapData");
        const auto hit_b = chunks.find("BlendTileData");
        if (hit_h == chunks.end() || hit_b == chunks.end()) {
            throw std::runtime_error("map lacks HeightMapData or BlendTileData");
        }
        const auto& h = hit_h->second;
        const auto& b = hit_b->second;
        if (h.data.size() < 36) throw std::runtime_error("HeightMapData too short");
        out.width = le32(h.data.data());
        out.height = le32(h.data.data() + 4);
        const uint32_t border_count = le32(h.data.data() + 12);
        size_t ho = 16 + static_cast<size_t>(border_count) * (h.version >= 6 ? 16 : 8);
        if (ho + 4 > h.data.size()) throw std::runtime_error("HeightMap borders truncated");
        const uint32_t area = le32(h.data.data() + ho);
        ho += 4;
        if (area != out.width * out.height || ho + area * 2 > h.data.size()) {
            throw std::runtime_error("HeightMap area mismatch");
        }
        out.elevations.resize(area);
        out.min_elevation = 0xffff;
        for (uint32_t i = 0; i < area; ++i) {
            const uint16_t e = h.version >= 5
                                   ? static_cast<uint16_t>(h.data[ho + i * 2] |
                                                           (h.data[ho + i * 2 + 1] << 8))
                                   : h.data[ho + i];
            out.elevations[i] = e;
            out.min_elevation = std::min(out.min_elevation, e);
            out.max_elevation = std::max(out.max_elevation, e);
        }

        const auto& bd = b.data;
        if (bd.size() < 4 + area * 8) throw std::runtime_error("BlendTileData too short");
        size_t bo = 0;
        const uint32_t num_tiles = le32(bd.data() + bo);
        bo += 4;
        if (num_tiles != area) throw std::runtime_error("BlendTileData tile count mismatch");
        out.tiles.resize(area);
        std::memcpy(out.tiles.data(), bd.data() + bo, area * 2);
        bo += area * 2;
        bo += area * 2 * 3;  // Blends, ThreeWayBlends, CliffTextures (16-bit in RA3)
        const auto skip_bits = [&]() {
            const size_t row = (out.width + 7) / 8;
            if (bo + row * out.height > bd.size()) throw std::runtime_error("bit array truncated");
            bo += row * out.height;
        };
        const uint16_t v = b.version;
        if (v > 6) skip_bits();                              // Impassability
        if (v >= 10) skip_bits();                            // ImpassabilityToPlayers
        if (v >= 11) skip_bits();                            // PassageWidths
        if (v >= 14 && v < 25) skip_bits();                  // Taintability
        if (v >= 15) skip_bits();                            // ExtraPassability
        if (v >= 16 && v < 25) bo += area;                   // Flammability
        if (v >= 17) skip_bits();                            // Visibility
        if (v >= 24) {
            skip_bits(); skip_bits(); skip_bits();           // Build/Air/Tiberium
        }
        if (v >= 25) bo += area;                             // DynamicShrubberyDensity
        if (bo + 16 > bd.size()) throw std::runtime_error("texture header truncated");
        bo += 16;  // TextureCellCount, blends+1, cliff+1, textureCount
        // Read texture count from the fourth u32 before skipping.
        const uint32_t texture_count = le32(bd.data() + bo - 4);
        if (texture_count > 256) throw std::runtime_error("too many terrain textures");
        for (uint32_t i = 0; i < texture_count; ++i) {
            if (bo + 18 > bd.size()) throw std::runtime_error("texture record truncated");
            bo += 16;  // cellStart, cellCount, cellSize, magic
            const uint16_t len = static_cast<uint16_t>(bd[bo] | (bd[bo + 1] << 8));
            bo += 2;
            if (bo + len > bd.size()) throw std::runtime_error("texture name truncated");
            out.texture_names.emplace_back(
                reinterpret_cast<const char*>(bd.data() + bo), len);
            bo += len;
        }

        std::vector<std::array<uint8_t, 3>> colors;
        colors.reserve(out.texture_names.size());
        std::unique_ptr<BigArchive> terrain;
        if (!terrain_big.empty()) {
            try { terrain.reset(new BigArchive(terrain_big)); }
            catch (const std::exception&) { terrain.reset(); }
        }
        for (const auto& name : out.texture_names) {
            std::array<uint8_t, 3> color = palette_color(name);
            if (terrain) {
                std::string lower = name;
                std::transform(lower.begin(), lower.end(), lower.begin(),
                               [](unsigned char c) { return static_cast<char>(std::tolower(c)); });
                const std::string candidate =
                    "art\\terrain\\t" + lower + ".tga";
                if (const BigEntry* e = terrain->find(candidate)) {
                    try {
                        const auto sampled = texture_average(terrain->read(*e));
                        if (sampled[0] || sampled[1] || sampled[2]) color = sampled;
                    } catch (const std::exception&) {
                        // Keep palette fallback for this texture.
                    }
                }
            }
            colors.push_back(color);
        }

        const float span = static_cast<float>(out.max_elevation - out.min_elevation);
        out.rgba.resize(static_cast<size_t>(area) * 4);
        for (uint32_t y = 0; y < out.height; ++y) {
            for (uint32_t x = 0; x < out.width; ++x) {
                const uint32_t cell = y * out.width + x;
                const uint16_t tile = out.tiles[cell];
                const auto& base = colors.empty()
                                       ? palette_color("unknown")
                                       : colors[std::min<size_t>(tile, colors.size() - 1)];
                const float t = span > 0
                                    ? (out.elevations[cell] - out.min_elevation) / span
                                    : 0.5f;
                const uint32_t left = out.elevations[y * out.width + (x ? x - 1 : x)];
                const uint32_t right = out.elevations[y * out.width +
                                                      std::min(x + 1, out.width - 1)];
                float slope = (static_cast<float>(left) - static_cast<float>(right)) / 800.0f;
                slope = std::max(-0.35f, std::min(0.35f, slope));
                const float shade = 0.76f + 0.32f * t + slope;
                for (int c = 0; c < 3; ++c) {
                    out.rgba[cell * 4 + c] = static_cast<uint8_t>(
                        std::max(0.0f, std::min(255.0f, base[c] * shade)));
                }
                out.rgba[cell * 4 + 3] = 255;
            }
        }
        out.ok = true;
    } catch (const std::exception& exc) {
        out.error = exc.what();
    }
    return out;
}

}  // namespace ra3
