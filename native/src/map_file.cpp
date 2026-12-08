#include "map_file.hpp"
#include "big_archive.hpp"
#include "refpack.hpp"
#include "tga.hpp"

#include <algorithm>
#include <array>
#include <cctype>
#include <cmath>
#include <cstring>
#include <functional>
#include <iomanip>
#include <map>
#include <sstream>

namespace ra3 {
namespace {

uint32_t le32(const uint8_t* p) {
    return uint32_t(p[0]) | (uint32_t(p[1]) << 8) |
           (uint32_t(p[2]) << 16) | (uint32_t(p[3]) << 24);
}

float lf32(const uint8_t* p) {
    const uint32_t bits = le32(p);
    float value = 0.0f;
    std::memcpy(&value, &bits, sizeof(value));
    return value;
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

/**
 * assetIndex -> chunk name, straight out of the CkMp name table.
 *
 * <p>Needed on its own by the script parser: inside a script tree the chunk
 * types are *name-table indices* (`ScriptGroup`, `Script`, `SET_FLAG`), and
 * those indices move from map to map, so the table is the only place the
 * vocabulary can come from. `end_pos` receives the offset of the first chunk
 * header so the caller can keep reading.
 */
std::map<uint32_t, std::string> read_asset_names(const std::vector<uint8_t>& inner,
                                                size_t* end_pos = nullptr) {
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
    if (end_pos) *end_pos = pos;
    return names;
}

std::map<std::string, RawChunk> split_chunks(const std::vector<uint8_t>& inner) {
    size_t pos = 0;
    const auto names = read_asset_names(inner, &pos);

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
    if (lower.find("asphalt") != std::string::npos) return {{96, 96, 98}};
    if (lower.find("pavement") != std::string::npos ||
        lower.find("pave") != std::string::npos ||
        lower.find("concrete") != std::string::npos ||
        lower.find("road") != std::string::npos) {
        return {{150, 148, 140}};
    }
    // Unknown names used to get a hash-derived pastel, which looked like a
    // deliberate tile: the lavender shelf on `tutorial_advanced` was four
    // asphalt textures that had fallen through to this branch. A neutral
    // ground colour makes a miss look like a miss, and the log names it.
    return {{124, 118, 106}};
}

std::string normalized_name(const std::string& name) {
    std::string out;
    for (unsigned char c : name) {
        if (std::isalnum(c)) out.push_back(static_cast<char>(std::tolower(c)));
    }
    return out;
}

/**
 * Find a terrain TGA by comparing normalized stems.
 *
 * <p>The names in a map and the names in `Terrain.big` disagree in two ways,
 * and both of them used to end in the palette fallback - which for a name the
 * palette cannot classify is a hash-derived pastel, so the miss was invisible
 * as a bug and visible only as a lavender shelf on the map:
 *
 *   - a family prefix: the map says `Asphalt05`, the archive holds
 *     `art\terrain\tmisc_asphalt05.tga`
 *   - a long-form family word: the map says `Pavement_Geneva02`, the archive
 *     holds `tpave_geneva02.tga`
 *
 * <p>So: exact first (with or without the 't' prefix), then a unique suffix
 * match, then the `pavement`/`pave` respelling, then the same-family sibling
 * that the old code already had. `how` reports which rule answered, so the
 * atlas can be audited from the log instead of by eye.
 */
const BigEntry* find_terrain_tga(const BigArchive& big, const std::string& name,
                                 std::string* how) {
    const std::string want = normalized_name(name);
    if (how) how->clear();
    if (want.empty()) return nullptr;
    const BigEntry* family = nullptr;
    const BigEntry* suffix = nullptr;
    int suffix_hits = 0;
    // Alias for the long form: Pavement_Geneva02 in the map is tpave_geneva02
    // in the archive, and the same is true of Pavement_Yucatan01.
    std::string alias = want;
    const std::string long_word = "pavement";
    const size_t lw = alias.find(long_word);
    if (lw != std::string::npos) alias.replace(lw, long_word.size(), "pave");
    // Two textures referenced by the tutorial map (Pavement_Heidel09,
    // Pavement_Gibraltar5) are absent from the retail Terrain.big, so remember a
    // same-family sibling (shared prefix without the trailing digits) as fallback.
    std::string prefix = want;
    while (!prefix.empty() && std::isdigit(static_cast<unsigned char>(prefix.back()))) {
        prefix.pop_back();
    }
    for (const auto& entry : big.entries()) {
        const std::string& path = entry.name;
        if (path.size() < 5) continue;
        const size_t slash = path.find_last_of("\\/");
        const std::string base = slash == std::string::npos
                                     ? path : path.substr(slash + 1);
        if (base.size() < 5 || base.substr(base.size() - 4) != ".tga") continue;
        const std::string stem = normalized_name(base.substr(0, base.size() - 4));
        if (stem == want || stem == "t" + want) {
            if (how) *how = "exact";
            return &entry;
        }
        if (!alias.empty() && (stem == alias || stem == "t" + alias)) {
            if (how) *how = "alias";
            return &entry;
        }
        // An archive name like `tmisc_asphalt05` ends with the map's own name;
        // only trust it when exactly one entry answers, because `05` alone
        // would match a dozen families.
        if (stem.size() > want.size() && stem.compare(stem.size() - want.size(),
                                                      want.size(), want) == 0) {
            suffix = &entry;
            ++suffix_hits;
        }
        if (!family && prefix.size() > 6) {
            const std::string with_t = "t" + prefix;
            if (stem.rfind(prefix, 0) == 0 || stem.rfind(with_t, 0) == 0) {
                family = &entry;
            }
        }
    }
    if (suffix && suffix_hits == 1) {
        if (how) *how = "suffix";
        return suffix;
    }
    if (family) {
        if (how) *how = "family";
        return family;
    }
    if (how) *how = "missing";
    return nullptr;
}

std::vector<uint8_t> decode_texture(const std::vector<uint8_t>& packed) {
    const auto raw = is_refpack(packed) ? refpack_decompress(packed).data : packed;
    return decode_tga(raw).pixels;
}

/**
 * Finds a terrain TGA in the map's own archives first, then in retail Terrain.
 *
 * <p>A custom map ships its ground textures next to the data it needs, and RA3
 * resolves them from the map's own archive stack: Additional/Arts/Terrain wins
 * over the retail sheet. Passing the map archive through here is what lets a
 * third-party map show its own textures instead of falling back to a flat
 * palette colour. The map's entries are tried in reverse (last loaded wins), the
 * same override order BigSet uses.
 *
 * <p>Returns the owning archive alongside the entry, because the caller has to
 * read the bytes from the same archive the entry came from.
 */
struct TextureHit {
    const BigArchive* archive = nullptr;
    const BigEntry* entry = nullptr;
    bool from_map = false;
    bool ok() const { return archive != nullptr && entry != nullptr; }
};

TextureHit find_texture_anywhere(
    const std::vector<const BigArchive*>& map_archives,
    const BigArchive* retail, const std::string& name, std::string* how) {
    TextureHit hit;
    for (auto it = map_archives.rbegin(); it != map_archives.rend(); ++it) {
        if (!*it) continue;
        std::string local;
        if (const BigEntry* e = find_terrain_tga(**it, name, &local)) {
            // A map archive is authoritative only for textures it actually
            // ships. The alias/suffix/family fallbacks exist to cope with
            // naming drift in the retail sheet; accepting them here would let
            // one custom TGA hijack a whole family of unrelated textures.
            if (local == "exact" || local.empty()) {
                if (how) *how = "exact";
                hit.archive = *it;
                hit.entry = e;
                hit.from_map = true;
                return hit;
            }
        }
    }
    if (retail) {
        std::string local;
        if (const BigEntry* e = find_terrain_tga(*retail, name, &local)) {
            if (how) *how = local.empty() ? std::string("exact") : local;
            hit.archive = retail;
            hit.entry = e;
            return hit;
        }
    }
    if (how) *how = "missing";
    return hit;
}
std::array<uint8_t, 3> average_rgba(const std::vector<uint8_t>& pixels) {
    uint64_t r = 0, g = 0, b = 0, n = 0;
    const size_t stride = std::max<size_t>(1, pixels.size() / 4096);
    for (size_t i = 0; i + 3 < pixels.size(); i += 4 * stride) {
        r += pixels[i];
        g += pixels[i + 1];
        b += pixels[i + 2];
        ++n;
    }
    if (n == 0) return {{0, 0, 0}};
    return {{static_cast<uint8_t>(r / n), static_cast<uint8_t>(g / n),
             static_cast<uint8_t>(b / n)}};
}

std::array<uint8_t, 3> texture_average(const std::vector<uint8_t>& packed_tga) {
    const auto decoded = is_refpack(packed_tga)
                             ? refpack_decompress(packed_tga).data
                             : packed_tga;
    const auto image = decode_tga(decoded);
    if (!image.valid) return {{0, 0, 0}};
    return average_rgba(image.pixels);
}

}  // namespace

TerrainData parse_terrain(const std::vector<uint8_t>& packed,
                          const std::string& terrain_big,
                          const std::vector<std::string>& extra_texture_archives) {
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
        // Per-cell 1-based index into the BlendInfo table below. Kept rather
        // than skipped: it is the only thing that says which cells mix two
        // textures.
        std::vector<uint16_t> blends_raw(area, 0);
        std::memcpy(blends_raw.data(), bd.data() + bo, area * 2);
        bo += area * 2;
        bo += area * 2 * 2;  // ThreeWayBlends (singleEdge), CliffTextures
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
        // TextureCellCount, blends+1, cliff+1, textureCount. The second field is
        // the BlendInfo record count plus one - the retail parser subtracts one
        // and the arithmetic checks out to the byte on cannes.
        const uint32_t blends_count = le32(bd.data() + bo + 4);
        bo += 16;
        // Read texture count from the fourth u32 before skipping.
        const uint32_t texture_count = le32(bd.data() + bo - 4);
        if (texture_count > 256) throw std::runtime_error("too many terrain textures");
        out.cell_starts.reserve(texture_count);
        out.cell_counts.reserve(texture_count);
        for (uint32_t i = 0; i < texture_count; ++i) {
            if (bo + 18 > bd.size()) throw std::runtime_error("texture record truncated");
            out.cell_starts.push_back(le32(bd.data() + bo));
            out.cell_counts.push_back(le32(bd.data() + bo + 4));
            bo += 16;  // cellStart, cellCount, cellSize, magic
            const uint16_t len = static_cast<uint16_t>(bd[bo] | (bd[bo + 1] << 8));
            bo += 2;
            if (bo + len > bd.size()) throw std::runtime_error("texture name truncated");
            out.texture_names.emplace_back(
                reinterpret_cast<const char*>(bd.data() + bo), len);
            bo += len;
        }

        // BlendInfo table: two magic u32s, then `blendsCount` 18-byte records of
        //   i32  secondaryTextureTile
        //   u8[6] blendDirection  (six byte flags, 1 = active; other values
        //                          such as 2/3 are ignored by the retail
        //                          ToBlendDirection, which tests == 1)
        //   u32  i3, u32 i4
        // Record width and count confirmed by consuming cannes' tail exactly:
        // 18286 * 18 + 8 = 329156 bytes, and the header's "blends+1" field is
        // 18287. The first magic is 0x41F00000, which is 30.0f - the retail
        // parser treats it as a plain constant.
        {
            out.blend_tile.assign(area, 0);
            out.blend_weight.assign(area, 0);
            out.blend_dir.assign(area, 0);
            const size_t rec_start = bo + 8;
            const size_t remain = bd.size() > rec_start ? bd.size() - rec_start : 0;
            const uint32_t rec_count = static_cast<uint32_t>(remain / 18);
            const uint32_t declared = blends_count > 0 ? blends_count - 1u : 0u;
            const uint32_t usable = std::min(rec_count, declared);
            if (usable > 0) {
                int blending = 0;
                for (uint32_t i = 0; i < area; ++i) {
                    const uint32_t idx = blends_raw[i];
                    if (idx == 0 || idx > usable) continue;
                    const uint8_t* rec =
                        bd.data() + rec_start + (static_cast<size_t>(idx) - 1) * 18;
                    const int32_t secondary = static_cast<int32_t>(
                        static_cast<uint32_t>(rec[0]) |
                        (static_cast<uint32_t>(rec[1]) << 8) |
                        (static_cast<uint32_t>(rec[2]) << 16) |
                        (static_cast<uint32_t>(rec[3]) << 24));
                    if (secondary < 0) continue;
                    int edges = 0;
                    uint8_t dir_mask = 0;
                    for (int e = 0; e < 6; ++e) {
                        if (rec[4 + e] == 1) {
                            ++edges;
                            dir_mask |= static_cast<uint8_t>(1u << e);
                        }
                    }
                    if (edges == 0) continue;
                    // 1 edge -> 1/4 coverage, 4 edges -> 3/4. Kept below 1 on
                    // purpose: a cell that is entirely the second texture is
                    // what the tile value itself should be, not a blend.
                    const float w = 0.25f + 0.125f * static_cast<float>(edges - 1);
                    out.blend_tile[i] = static_cast<uint16_t>(secondary);
                    out.blend_dir[i] = dir_mask;
                    out.blend_weight[i] = static_cast<uint8_t>(
                        std::min(1.0f, std::max(0.0f, w)) * 255.0f);
                    ++blending;
                }
                char note[160];
                std::snprintf(note, sizeof(note),
                              "%d blend cells, %u records", blending, usable);
                out.blend_note = note;
            }
        }

        // RA3 blend tiles. The encoding is NOT "texture * cells + sub-cell" -
        // that reading survived two revisions and was wrong both times. The
        // real formula, confirmed against all 371475 cells of cannes:
        //
        //   rowFirst  = (y % 8 / 2) * 16 + (y % 2) * 2
        //   position  = (x % 8 / 2) * 4 + (x % 2) + rowFirst     // 0..63
        //   tileValue = position + 64 * textureIndex
        //
        // So the low 6 bits are a *positional* code, not an index into a
        // per-texture cell table. They pick which 64px quarter of the 256px
        // sheet belongs at this spot of the 8x8 world period. That is what
        // makes the ground read as one continuous surface: the same texture
        // assembles from 16 different crops in a fixed spatial pattern, so its
        // repeat period is 8 cells (512px) rather than 1 cell (64px).
        //
        // Why the old reading almost worked: it happened to divide by 720
        // (45 textures * 16) which equals 64 * 11.25, and the remainder was
        // then used as a cell index. Texture indices came out roughly right for
        // the low ones by accident, while the crop chosen for each cell was
        // unrelated to where that cell sat - which is exactly why adjacent
        // cells never agreed (0.0% shared a tile) and the ground looked like a
        // shuffled patchwork of stripes.
        constexpr uint32_t tex_size = 256;
        // 8x8 cells per texture, 32px each. Verified: 256/8 = 32, and the
        // position code round-trips to (x%8, y%8) on 64/64 combinations.
        constexpr uint32_t cells_per_side = 8;
        constexpr uint32_t sub_size = tex_size / cells_per_side;   // 32
        constexpr uint32_t positions_per_texture = 64;              // the code space
        constexpr uint32_t textures_per_row = 4;
        const uint32_t texture_count_total =
            static_cast<uint32_t>(out.texture_names.size());
        out.atlas_width = textures_per_row * tex_size;
        const uint32_t tex_rows =
            (texture_count_total + textures_per_row - 1) / textures_per_row;
        uint32_t padded_height = tex_size;
        while (padded_height < tex_rows * tex_size) padded_height <<= 1;
        out.atlas_height = padded_height;
        out.atlas.assign(static_cast<size_t>(out.atlas_width) * out.atlas_height * 4, 0);

        std::vector<std::array<uint8_t, 3>> colors;
        colors.reserve(out.texture_names.size());
        std::unique_ptr<BigArchive> terrain;
        if (!terrain_big.empty()) {
            try { terrain.reset(new BigArchive(terrain_big)); }
            catch (const std::exception&) { terrain.reset(); }
        }
        // The map's own archives, searched before retail so a custom map's
        // Additional/Arts/Terrain textures win over a same-named retail one.
        std::vector<std::unique_ptr<BigArchive>> extra_owned;
        for (const auto& path : extra_texture_archives) {
            try {
                extra_owned.emplace_back(new BigArchive(path));
            } catch (const std::exception&) {
                // A map that names an unreadable archive should still load.
            }
        }
        std::vector<const BigArchive*> extra;
        extra.reserve(extra_owned.size());
        for (const auto& a : extra_owned) extra.push_back(a.get());
        const size_t atlas_row_bytes = static_cast<size_t>(out.atlas_width) * 4;
        int matched = 0;
        int matched_custom = 0;
        int missing = 0;
        std::string aliases;
        for (size_t i = 0; i < out.texture_names.size(); ++i) {
            const auto& name = out.texture_names[i];
            std::array<uint8_t, 3> color = palette_color(name);
            std::vector<uint8_t> pixels;
            std::string how;
            const TextureHit hit = find_texture_anywhere(extra, terrain.get(), name,
                                                         &how);
            if (hit.ok()) {
                try {
                    pixels = decode_texture(hit.archive->read(*hit.entry));
                    if (pixels.size() != tex_size * tex_size * 4u) pixels.clear();
                } catch (const std::exception&) {
                    pixels.clear();
                }
                if (!pixels.empty()) {
                    ++matched;
                    if (hit.from_map) ++matched_custom;
                    if (how != "exact") {
                        aliases += " " + name + "=" + hit.entry->name.substr(
                            hit.entry->name.find_last_of("\\/") + 1) + "(" + how + ")";
                    }
                }
            }
            if (pixels.empty()) {
                ++missing;
                if (missing == 1) out.texture_note = "missing:";
                if (missing <= 6) out.texture_note += " " + name;
            }
            if (!pixels.empty()) {
                const auto sampled = average_rgba(pixels);
                if (sampled[0] || sampled[1] || sampled[2]) color = sampled;
            }
            colors.push_back(color);

            const uint32_t col = static_cast<uint32_t>(i) % textures_per_row;
            const uint32_t row = static_cast<uint32_t>(i) / textures_per_row;
            for (uint32_t y = 0; y < tex_size; ++y) {
                uint8_t* dst = out.atlas.data() +
                               (static_cast<size_t>(row) * tex_size + y) * atlas_row_bytes +
                               static_cast<size_t>(col) * tex_size * 4;
                if (pixels.empty()) {
                    for (uint32_t x = 0; x < tex_size; ++x) {
                        dst[x * 4 + 0] = color[0];
                        dst[x * 4 + 1] = color[1];
                        dst[x * 4 + 2] = color[2];
                        dst[x * 4 + 3] = 255;
                    }
                } else {
                    std::memcpy(dst, pixels.data() + static_cast<size_t>(y) * tex_size * 4,
                                tex_size * 4);
                }
            }
        }

        // One line per map: how many of its textures came out of the archive,
        // and which ones had to be found under another name. A palette-filled
        // texture is a hole in the ground, so the count belongs in the log.
        {
            char head[160];
            if (matched_custom > 0) {
                std::snprintf(head, sizeof(head),
                              "tex %d/%d (%d from map archive)",
                              matched, static_cast<int>(out.texture_names.size()),
                              matched_custom);
            } else {
                std::snprintf(head, sizeof(head), "tex %d/%d from Terrain.big",
                              matched, static_cast<int>(out.texture_names.size()));
            }
            out.texture_note = std::string(head) + aliases +
                (out.texture_note.empty() ? "" : " " + out.texture_note);
        }

        // Expose the top-left UV of every tile value so the renderer can map a
        // blend tile straight onto its 32x32 atlas cell.
        out.tile_u.assign(static_cast<size_t>(texture_count_total) * positions_per_texture, 0.0f);
        out.tile_v.assign(static_cast<size_t>(texture_count_total) * positions_per_texture, 0.0f);
        // One entry per (texture, positional code), keyed exactly the way the
        // tile value is built: index = textureIndex * 64 + position.
        //
        // The position code is a permutation of the 8x8 grid, so inverting it
        // gives the cell coordinate inside the texture's 8-cell period, and the
        // UV is simply that coordinate times one 32px cell. There is no "pick
        // one of 16 crops" step: the texture is laid over all 64 cells of the
        // period, which is what makes the ground continuous and puts the repeat
        // at 8 cells instead of 1.
        for (uint32_t t = 0; t < texture_count_total; ++t) {
            const uint32_t col = t % textures_per_row;
            const uint32_t row = t / textures_per_row;
            for (uint32_t pos = 0; pos < positions_per_texture; ++pos) {
                // Inverse of position = 4*bx + rx + 16*by + 2*ry.
                const uint32_t rx = pos & 1;
                const uint32_t ry = (pos >> 1) & 1;
                const uint32_t bx = (pos >> 2) & 3;     // 0..3
                const uint32_t by = (pos >> 4) & 3;     // 0..3
                const uint32_t cx = bx * 2 + rx;        // 0..7
                const uint32_t cy = by * 2 + ry;        // 0..7
                const float px = static_cast<float>(col * tex_size + cx * sub_size);
                const float py = static_cast<float>(row * tex_size + cy * sub_size);
                out.tile_u[t * positions_per_texture + pos] = px / out.atlas_width;
                out.tile_v[t * positions_per_texture + pos] = py / out.atlas_height;
            }
        }

        const float span = static_cast<float>(out.max_elevation - out.min_elevation);
        out.rgba.resize(static_cast<size_t>(area) * 4);
        for (uint32_t y = 0; y < out.height; ++y) {
            for (uint32_t x = 0; x < out.width; ++x) {
                const uint32_t cell = y * out.width + x;
                const uint16_t tile = out.tiles[cell];
                // tileValue = position + 64 * textureIndex, so the texture index
                // is a plain division by 64. The low 6 bits are the positional
                // code and are not needed for flat colouring.
                const size_t texture_index =
                    colors.empty() ? 0 : std::min<size_t>(
                        static_cast<uint32_t>(tile) / positions_per_texture,
                        colors.size() - 1);
                const auto& base = colors.empty() ? palette_color("unknown")
                                                  : colors[texture_index];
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

        // MissionObjectives v3: u32 count, then per record
        //   u16-len name, u16-len title CSF key, u16-len desc CSF key,
        //   u8 isBonus, u32 type. Consumed to the last byte on eight maps
        //   (cannes 618/618, s01 443/443, five tutorial maps, one library
        //   map); type values seen are 0..4 and isBonus==1 only on records
        //   named BonusObjective. A parse failure must not kill the terrain,
        //   so this block keeps its own try.
        const auto objs = chunks.find("MissionObjectives");
        if (objs != chunks.end() && objs->second.data.size() >= 4) {
            try {
                const auto& d = objs->second.data;
                size_t p = 0;
                const uint32_t count = le32(d.data());
                p += 4;
                for (uint32_t i = 0; i < count && p + 6 <= d.size(); ++i) {
                    const auto rd16 = [&](std::string& s) {
                        if (p + 2 > d.size()) return false;
                        const uint16_t n =
                            static_cast<uint16_t>(d[p] | (d[p + 1] << 8));
                        p += 2;
                        if (p + n > d.size()) return false;
                        s.assign(reinterpret_cast<const char*>(d.data()) + p, n);
                        p += n;
                        return true;
                    };
                    TerrainData::MissionObjective o;
                    if (!rd16(o.name) || !rd16(o.title_key) || !rd16(o.desc_key)) {
                        break;
                    }
                    if (p + 5 > d.size()) break;
                    o.is_bonus = d[p];
                    o.type = le32(d.data() + p + 1);
                    p += 5;
                    out.mission_objectives.push_back(std::move(o));
                }
            } catch (const std::exception&) {
                // Objectives are optional decoration; ignore malformed ones.
            }
        }

        // TriggerAreas v1: u32 count, then per record u16-len name,
        // u16 pad, u32 unk, u32 pointCount, pointCount * (x, y) float,
        // u32 flag. Consumed to the last byte on cannes (996/996) and
        // s01 (1220/1220). Same deal as objectives: optional, so a bad
        // chunk must not fail the terrain.
        const auto areas = chunks.find("TriggerAreas");
        if (areas != chunks.end() && areas->second.data.size() >= 4) {
            try {
                const auto& d = areas->second.data;
                size_t p = 0;
                const uint32_t count = le32(d.data());
                p += 4;
                for (uint32_t i = 0; i < count && p + 2 <= d.size(); ++i) {
                    const uint16_t nl =
                        static_cast<uint16_t>(d[p] | (d[p + 1] << 8));
                    p += 2;
                    if (p + nl + 10 > d.size()) break;
                    TerrainData::TriggerArea a;
                    a.name.assign(reinterpret_cast<const char*>(d.data()) + p,
                                  nl);
                    p += nl;
                    // u16 pad skipped implicitly; unk and point count follow.
                    a.unk = le32(d.data() + p + 2);
                    const uint32_t npts = le32(d.data() + p + 6);
                    p += 10;
                    if (p + 8ull * npts + 4 > d.size()) break;
                    a.pts.resize(static_cast<size_t>(npts) * 2);
                    for (uint32_t k = 0; k < npts * 2; ++k) {
                        float f;
                        std::memcpy(&f, d.data() + p + k * 4, 4);
                        a.pts[k] = f;
                    }
                    p += 8ull * npts;
                    a.flag = le32(d.data() + p);
                    p += 4;
                    out.trigger_areas.push_back(std::move(a));
                }
            } catch (const std::exception&) {
                // Trigger areas are optional decoration; ignore malformed ones.
            }
        }
        out.ok = true;
    } catch (const std::exception& exc) {
        out.error = exc.what();
    }
    return out;
}

namespace {

/** The script chunk types, as name-table indices resolved for this map. */
struct ScriptTypes {
    uint32_t list = 0;
    uint32_t group = 0;
    uint32_t script = 0;
    uint32_t action = 0;
    uint32_t action_false = 0;
    uint32_t condition = 0;
    uint32_t or_condition = 0;
    bool usable() const { return group && script && action && condition; }
};

ScriptTypes script_types(const std::map<uint32_t, std::string>& names) {
    // First name wins, in index order, so the answer is stable across runs.
    std::map<std::string, uint32_t> inverse;
    for (const auto& kv : names) inverse.emplace(kv.second, kv.first);
    const auto get = [&inverse](const char* key) {
        const auto it = inverse.find(key);
        return it == inverse.end() ? 0u : it->second;
    };
    ScriptTypes t;
    t.list = get("ScriptList");
    t.group = get("ScriptGroup");
    t.script = get("Script");
    t.action = get("ScriptAction");
    t.action_false = get("ScriptActionFalse");
    t.condition = get("Condition");
    t.or_condition = get("OrCondition");
    return t;
}

uint16_t le16(const uint8_t* p) {
    return static_cast<uint16_t>(p[0] | (p[1] << 8));
}

struct ScriptWalk {
    const std::vector<uint8_t>& d;
    const std::map<uint32_t, std::string>& names;
    const ScriptTypes& t;
    mutable int resized = 0;   // nodes whose size omitted the 10-byte prefix
    mutable int unmapped = 0;  // type bytes with no name-table entry
};

/** True when a real node header starts at `o`; fills the parsed fields. */
bool script_header_at(const ScriptWalk& w, size_t o, uint32_t* idx, uint32_t* size,
                      uint16_t* nlen, std::string* name) {
    const auto& d = w.d;
    if (o + 12 > d.size()) return false;
    const uint32_t id = le32(d.data() + o);
    if (id != w.t.group && id != w.t.script) return false;
    if (le16(d.data() + o + 4) > 8) return false;
    const uint32_t sz = le32(d.data() + o + 6);
    const uint16_t nl = le16(d.data() + o + 10);
    if (nl < 2 || nl > 80 || o + 12 + nl > d.size()) return false;
    if (sz < 12u + nl) return false;
    const uint8_t first = d[o + 12];
    if (!((first >= 'A' && first <= 'Z') || (first >= 'a' && first <= 'z'))) return false;
    for (uint16_t i = 0; i < nl; ++i) {
        const uint8_t ch = d[o + 12 + i];
        if (ch < 32 || ch >= 127) return false;
    }
    *idx = id;
    *size = sz;
    *nlen = nl;
    name->assign(reinterpret_cast<const char*>(d.data()) + o + 12, nl);
    return true;
}

struct RawBlock {
    uint32_t idx = 0;
    size_t body = 0;
    size_t end = 0;
};

/** One condition/action block at `o`, if it really is one and fits. */
bool block_at(const ScriptWalk& w, size_t o, size_t limit, uint32_t a, uint32_t b,
              RawBlock* out) {
    if (o + 10 > limit) return false;
    const uint32_t id = le32(w.d.data() + o);
    if (id != a && (b == 0 || id != b)) return false;
    const uint32_t sz = le32(w.d.data() + o + 6);
    if (sz < 8 || o + 10 + static_cast<size_t>(sz) > limit) return false;
    out->idx = id;
    out->body = o + 10;
    out->end = o + 10 + sz;
    return true;
}

/**
 * The longest run of consecutive blocks of the accepted types in [start, end),
 * starting anywhere. Taking the run that reaches furthest is what rejects the
 * false positives a plain index match would accept - the body's comment and
 * flag bytes can contain the same four-byte id by accident.
 */
size_t longest_run(const ScriptWalk& w, size_t start, size_t end, uint32_t a,
                   uint32_t b, std::vector<RawBlock>* out) {
    std::vector<RawBlock> best;
    size_t best_fin = start;
    RawBlock blk;
    for (size_t o = start; o + 10 <= end; ++o) {
        if (!block_at(w, o, end, a, b, &blk)) continue;
        std::vector<RawBlock> run;
        size_t p = o;
        while (block_at(w, p, end, a, b, &blk)) {
            run.push_back(blk);
            p = blk.end;
        }
        // Strictly greater: on a tie the *earlier* run wins, and since every
        // later start inside the same run also reaches the same end, a `>=`
        // here would keep only the run's last block.
        if (!run.empty() && p > best_fin) {
            best.swap(run);
            best_fin = p;
        }
    }
    if (out) *out = std::move(best);
    return best_fin;
}

/** The name-table name of a block, from the type byte at body + 5. */
std::string step_type(const ScriptWalk& w, size_t body) {
    if (body + 6 > w.d.size()) return std::string();
    const auto it = w.names.find(w.d[body + 5]);
    if (it == w.names.end()) {
        ++w.unmapped;
        return std::string();
    }
    return it->second;
}

void read_steps(const ScriptWalk& w, size_t start, size_t end, ScriptNode* node) {
    std::vector<RawBlock> conds;
    const size_t after_cond =
        longest_run(w, start, end, w.t.condition, w.t.or_condition, &conds);
    for (const auto& c : conds) {
        if (c.idx == w.t.condition) {
            ScriptStep s;
            s.type = step_type(w, c.body);
            node->conditions.push_back(std::move(s));
            continue;
        }
        // An OrCondition wraps its members in plain Condition blocks.
        size_t p = c.body;
        RawBlock inner;
        while (block_at(w, p, c.end, w.t.condition, 0, &inner)) {
            ScriptStep s;
            s.type = step_type(w, inner.body);
            node->conditions.push_back(std::move(s));
            p = inner.end;
        }
    }
    std::vector<RawBlock> acts;
    longest_run(w, after_cond, end, w.t.action, w.t.action_false, &acts);
    for (const auto& a : acts) {
        ScriptStep s;
        s.type = step_type(w, a.body);
        s.on_false = (w.t.action_false != 0 && a.idx == w.t.action_false);
        node->actions.push_back(std::move(s));
    }
}

/** Parse sibling nodes in [pos, limit); returns the offset reading stopped at. */
size_t parse_script_nodes(const ScriptWalk& w, size_t pos, size_t limit,
                          std::vector<ScriptNode>* out, int depth) {
    if (depth > 24) return pos;
    while (pos + 12 <= limit) {
        uint32_t idx = 0;
        uint32_t size = 0;
        uint16_t nlen = 0;
        std::string name;
        if (!script_header_at(w, pos, &idx, &size, &nlen, &name)) break;
        const size_t body = pos + 12 + nlen;
        size_t end = pos + 10 + static_cast<size_t>(size);
        if (end > limit) end = limit;
        // Some nodes store `size` without the 10-byte prefix; when the straight
        // jump misses the next header, stepping one prefix further lands on it.
        if (end < limit) {
            uint32_t i2 = 0;
            uint32_t s2 = 0;
            uint16_t n2 = 0;
            std::string nm2;
            if (!script_header_at(w, end, &i2, &s2, &n2, &nm2) &&
                script_header_at(w, end + 10, &i2, &s2, &n2, &nm2)) {
                end += 10;
                ++w.resized;
            }
        }
        ScriptNode node;
        node.name = name;
        node.is_group = (idx == w.t.group);
        const size_t consumed =
            parse_script_nodes(w, std::min(body + 2, end), end, &node.children, depth + 1);
        if (!node.is_group && consumed < end) read_steps(w, consumed, end, &node);
        out->push_back(std::move(node));
        pos = end;
    }
    return pos;
}

void count_scripts(const std::vector<ScriptNode>& nodes, PlayerScripts* p) {
    for (const auto& n : nodes) {
        if (n.is_group) {
            ++p->groups;
        } else {
            ++p->scripts;
        }
        p->conditions += static_cast<uint32_t>(n.conditions.size());
        p->actions += static_cast<uint32_t>(n.actions.size());
        count_scripts(n.children, p);
    }
}

}  // namespace

std::vector<PlayerScripts> parse_scripts(const std::vector<uint8_t>& packed) {
    std::vector<PlayerScripts> players;
    const auto inner = map_inner_stream(packed);
    const auto names = read_asset_names(inner);
    const ScriptTypes types = script_types(names);
    if (!types.usable()) return players;
    const auto chunks = split_chunks(inner);
    const auto hit = chunks.find("PlayerScriptsList");
    if (hit == chunks.end()) return players;
    const auto& d = hit->second.data;
    ScriptWalk walk{d, names, types};
    size_t pos = 0;
    while (pos + 10 <= d.size()) {
        if (le32(d.data() + pos) != types.list) break;
        const uint32_t size = le32(d.data() + pos + 6);
        const size_t end = std::min(pos + 10 + static_cast<size_t>(size), d.size());
        PlayerScripts player;
        player.bytes = size;
        parse_script_nodes(walk, pos + 10, end, &player.roots, 0);
        count_scripts(player.roots, &player);
        players.push_back(std::move(player));
        pos = end;
    }
    return players;
}

std::string script_lines(const std::vector<PlayerScripts>& players) {
    std::ostringstream out;
    for (size_t i = 0; i < players.size(); ++i) {
        const auto& p = players[i];
        out << "P\t" << i << '\t' << p.bytes << '\t' << p.groups << '\t'
            << p.scripts << '\t' << p.conditions << '\t' << p.actions << '\n';
        const std::function<void(const std::vector<ScriptNode>&, int)> walk =
            [&](const std::vector<ScriptNode>& nodes, int depth) {
                for (const auto& n : nodes) {
                    out << (n.is_group ? "G" : "S") << '\t' << depth << '\t'
                        << n.name << '\n';
                    for (const auto& c : n.conditions) {
                        out << "C\t" << (depth + 1) << '\t' << c.type << '\n';
                    }
                    for (const auto& a : n.actions) {
                        out << "A\t" << (depth + 1) << '\t' << a.type << '\t'
                            << (a.on_false ? "false" : "do") << '\n';
                    }
                    walk(n.children, depth + 1);
                }
            };
        walk(p.roots, 0);
    }
    return out.str();
}

std::vector<MapObject> parse_objects(const std::vector<uint8_t>& packed) {
    std::vector<MapObject> objects;
    const auto inner = map_inner_stream(packed);
    const auto chunks = split_chunks(inner);
    const auto hit = chunks.find("ObjectsList");
    if (hit == chunks.end()) throw std::runtime_error("map lacks ObjectsList");
    const auto& data = hit->second.data;
    size_t pos = 0;
    while (pos + 10 <= data.size()) {
        const uint32_t asset_index = le32(data.data() + pos);
        if (asset_index == 0) throw std::runtime_error("zero object asset index");
        pos += 4;
        const uint16_t version = static_cast<uint16_t>(data[pos] | (data[pos + 1] << 8));
        pos += 2;
        const uint32_t size = le32(data.data() + pos);
        pos += 4;
        if (size < 26 || size > data.size() - pos) {
            throw std::runtime_error("object payload truncated");
        }
        const size_t end = pos + size;
        MapObject object;
        object.version = version;
        std::memcpy(&object.x, data.data() + pos, 4);
        std::memcpy(&object.y, data.data() + pos + 4, 4);
        std::memcpy(&object.z, data.data() + pos + 8, 4);
        std::memcpy(&object.angle, data.data() + pos + 12, 4);
        object.road_type = le32(data.data() + pos + 16);
        const uint16_t name_len =
            static_cast<uint16_t>(data[pos + 20] | (data[pos + 21] << 8));
        if (name_len == 0 || pos + 22 + name_len > end) {
            throw std::runtime_error("object name truncated");
        }
        object.name.assign(reinterpret_cast<const char*>(data.data() + pos + 22), name_len);
        objects.push_back(std::move(object));
        pos = end;
    }
    if (pos != data.size()) throw std::runtime_error("trailing bytes after objects");
    return objects;
}

namespace {

/**
 * True for the names retail uses for a multiplayer spawn: `Player_1_Start`.
 *
 * <p>Every other waypoint in a map is a script marker (patrol corners, camera
 * dolly points, cinematic faces) and has no business placing a base, so the
 * filter is deliberately narrow: a wrong match would drop a yard in the middle
 * of a patrol route.
 */
bool is_spawn_name(const std::string& s) {
    if (s.size() < 14) return false;
    if (s.compare(0, 7, "Player_") != 0) return false;
    if (s.compare(s.size() - 6, 6, "_Start") != 0) return false;
    for (size_t i = 7; i + 6 < s.size(); ++i) {
        if (!std::isdigit(static_cast<unsigned char>(s[i]))) return false;
    }
    return true;
}

/**
 * The name out of a waypoint's property dictionary.
 *
 * <p>The blob is a `count` then a run of typed fields, and only the string
 * fields carry a shape this port reads: `0x03 <key byte> 0x00 0x00 <u16 len>
 * <ascii>`. The key byte is an index into the map's own asset-name table, so it
 * differs from map to map and cannot be compared to a constant - what can be
 * compared is the value, and the value is what we want. Fields are walked
 * front to back so a name that matches wins outright instead of being guessed
 * from position.
 */
std::string waypoint_name(const uint8_t* p, size_t n) {
    for (size_t i = 0; i + 6 <= n;) {
        if (p[i] != 0x03 || p[i + 2] != 0x00 || p[i + 3] != 0x00) {
            ++i;
            continue;
        }
        const size_t len = size_t(p[i + 4]) | (size_t(p[i + 5]) << 8);
        if (len == 0 || len > 63 || i + 6 + len > n) {
            ++i;
            continue;
        }
        bool printable = true;
        for (size_t k = 0; k < len; ++k) {
            const unsigned char c = p[i + 6 + k];
            if (c < 32 || c > 126) { printable = false; break; }
        }
        if (!printable) {
            ++i;
            continue;
        }
        const std::string s(reinterpret_cast<const char*>(p + i + 6), len);
        if (is_spawn_name(s)) return s;
        i += 6 + len;
    }
    return {};
}

}  // namespace

std::vector<MapWaypoint> parse_waypoints(const std::vector<uint8_t>& packed) {
    std::vector<MapWaypoint> out;
    const auto inner = map_inner_stream(packed);
    const auto chunks = split_chunks(inner);
    const auto hit = chunks.find("ObjectsList");
    if (hit == chunks.end()) return out;
    const auto& data = hit->second.data;
    size_t pos = 0;
    while (pos + 10 <= data.size()) {
        pos += 4;  // asset index, always "Object" here
        pos += 2;  // version
        const uint32_t size = le32(data.data() + pos);
        pos += 4;
        if (size < 22 || size > data.size() - pos) break;
        const size_t end = pos + size;
        const uint8_t* body = data.data() + pos;
        const uint16_t name_len = static_cast<uint16_t>(body[20] | (body[21] << 8));
        if (name_len > 0 && size_t(22) + name_len <= size) {
            const std::string type(reinterpret_cast<const char*>(body + 22), name_len);
            if (type.find("Waypoint") != std::string::npos) {
                MapWaypoint wp;
                wp.x = lf32(body);
                wp.y = lf32(body + 4);
                wp.angle = lf32(body + 12);
                wp.name = waypoint_name(body + 22 + name_len, size - 22 - name_len);
                out.push_back(std::move(wp));
            }
        }
        pos = end;
    }
    return out;
}

MapEnvironment parse_environment(const std::vector<uint8_t>& packed) {
    MapEnvironment env;
    try {
        const auto inner = map_inner_stream(packed);
        const auto chunks = split_chunks(inner);

        const auto light = chunks.find("GlobalLighting");
        if (light != chunks.end() && light->second.data.size() >= 40) {
            // v11: u32 flag, then 56-byte light records holding ambient RGB,
            // diffuse RGB and a normalized direction vector in the first 9 floats.
            const uint8_t* p = light->second.data.data();
            for (int i = 0; i < 3; ++i) env.ambient[i] = lf32(p + 4 + i * 4);
            for (int i = 0; i < 3; ++i) env.diffuse[i] = lf32(p + 16 + i * 4);
            for (int i = 0; i < 3; ++i) env.direction[i] = lf32(p + 28 + i * 4);
            const float len = std::sqrt(env.direction[0] * env.direction[0] +
                                        env.direction[1] * env.direction[1] +
                                        env.direction[2] * env.direction[2]);
            if (len > 1e-4f) {
                for (float& c : env.direction) c /= len;
                env.lighting_found = true;
            }
        }

        const auto water = chunks.find("GlobalWaterSettings");
        if (water != chunks.end() && water->second.data.size() >= 8) {
            env.water_enabled = le32(water->second.data.data()) != 0;
            env.water_height = lf32(water->second.data.data() + 4);
        }
        // StandingWaterAreas: u32 count, then per area
        //   u32 id, u16-len name, f32 depth, 3 unknown bytes,
        //   u16-len ripple bump name, u16-len environment,
        //   u32 vertexCount, vertexCount * (x, z) f32,
        //   u32 surfaceHeight, u16-len type name, u16-len depth LUT
        // Layout recovered by consuming cannes' 222-byte blob to the last byte;
        // the 3 unknown bytes are the trailing 75 3d 00 of a field whose exact
        // width does not matter here, only its size.
        const auto areas = chunks.find("StandingWaterAreas");
        if (areas != chunks.end() && areas->second.data.size() >= 4) {
            const auto& d = areas->second.data;
            size_t p = 0;
            const auto rd32 = [&](uint32_t& out) {
                if (p + 4 > d.size()) return false;
                out = le32(d.data() + p); p += 4; return true;
            };
            const auto rdstr = [&](std::string& out) {
                if (p + 2 > d.size()) return false;
                const uint16_t n = static_cast<uint16_t>(d[p] | (d[p + 1] << 8));
                p += 2;
                if (p + n > d.size()) return false;
                out.assign(reinterpret_cast<const char*>(d.data() + p), n);
                p += n;
                return true;
            };
            uint32_t count = 0;
            if (rd32(count) && count > 0 && count < 4096) {
                env.water_area_count = static_cast<int>(count);
                for (uint32_t i = 0; i < count; ++i) {
                    uint32_t id = 0;
                    std::string name, bump, environment, type, lut;
                    if (!rd32(id) || !rdstr(name)) break;
                    if (p + 4 + 3 > d.size()) break;
                    p += 4 + 3;                   // depth, then 3 unknown bytes
                    if (!rdstr(bump) || !rdstr(environment)) break;
                    uint32_t verts = 0;
                    if (!rd32(verts) || verts < 3 || verts > 8192) break;
                    if (p + static_cast<size_t>(verts) * 8 > d.size()) break;
                    MapEnvironment::WaterArea area;
                    area.points.resize(static_cast<size_t>(verts) * 2);
                    for (uint32_t v = 0; v < verts; ++v) {
                        area.points[v * 2] = lf32(d.data() + p);
                        area.points[v * 2 + 1] = lf32(d.data() + p + 4);
                        p += 8;
                    }
                    uint32_t height = 0;
                    if (!rd32(height) || !rdstr(type) || !rdstr(lut)) break;
                    area.height = static_cast<float>(height);
                    area.type = type;
                    env.water_areas.push_back(std::move(area));
                }
                // The ocean type is what marks a map as area-based. A plain
                // pond does not need the global plane suppressed.
                for (const auto& a : env.water_areas) {
                    if (a.type.find("Ocean") != std::string::npos) {
                        env.water_areal = true;
                        break;
                    }
                }
            }
        }

        const auto fog = chunks.find("FogSettings");
        if (fog != chunks.end() && fog->second.data.size() >= 24) {
            const uint8_t* p = fog->second.data.data();
            env.fog_enabled = le32(p) != 0;
            env.fog_far = lf32(p + 8);
            for (int i = 0; i < 3; ++i) env.fog_color[i] = lf32(p + 12 + i * 4);
        }

        const auto cams = chunks.find("NamedCameras");
        if (cams != chunks.end() && cams->second.data.size() >= 20) {
            const uint8_t* p = cams->second.data.data();
            const uint32_t count = le32(p);
            if (count > 0) {
                for (int i = 0; i < 3; ++i) env.camera[i] = lf32(p + 4 + i * 4);
                const uint16_t name_len =
                    static_cast<uint16_t>(p[16] | (p[17] << 8));
                const size_t avail = cams->second.data.size();
                if (18 + name_len <= avail && name_len < 96) {
                    env.camera_name.assign(
                        reinterpret_cast<const char*>(p + 18), name_len);
                    env.has_camera = true;
                }
            }
        }
        env.ok = env.lighting_found || env.has_camera || env.water_enabled;
    } catch (const std::exception& exc) {
        env.error = exc.what();
    }
    return env;
}

std::vector<MapChunk> map_chunks(const std::vector<uint8_t>& packed) {
    const auto inner = map_inner_stream(packed);
    const auto chunks = split_chunks(inner);
    std::vector<MapChunk> out;
    out.reserve(chunks.size());
    for (const auto& kv : chunks) {
        MapChunk chunk;
        chunk.name = kv.first;
        chunk.version = kv.second.version;
        chunk.data = kv.second.data;
        out.push_back(std::move(chunk));
    }
    return out;
}

}  // namespace ra3
