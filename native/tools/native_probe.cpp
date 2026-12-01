#include "big_archive.hpp"
#include "refpack.hpp"
#include "tga.hpp"
#include "map_file.hpp"
#include "w3dmesh.hpp"
#include "dds.hpp"

#include <algorithm>
#include <cstdint>
#include <fstream>
#include <iomanip>
#include <iostream>
#include <sstream>
#include <string>
#include <vector>

namespace {

std::string hex32(uint32_t value) {
    std::ostringstream oss;
    oss << std::hex << std::setfill('0') << std::setw(8) << value;
    return oss.str();
}

std::vector<uint8_t> read_file(const std::string& path) {
    std::ifstream in(path, std::ios::binary);
    if (!in) throw std::runtime_error("cannot open " + path);
    return std::vector<uint8_t>((std::istreambuf_iterator<char>(in)),
                                std::istreambuf_iterator<char>());
}

}  // namespace

namespace {

/**
 * RA3 asset stream manifest.
 *
 * Layout (verified on StaticStream.big / data\static.manifest):
 *   [48-byte records][NUL separated name table]
 * The first section uses a fixed 48-byte record with the asset type hash at
 * +0x00, the id hash at +0x04, the container hash at +0x08, the data hash at
 * +0x0C, the cumulative table end offset of the asset name at +0x18 and the
 * recorded asset size at +0x20. Later sections switch to shorter pair records
 * (8 bytes: [type hash][id hash]) that carry no name offset at all, so only the
 * leading section can be paired with a name; the walker reports where it stops.
 */
struct ManifestRecord {
    uint32_t type_hash = 0;
    uint32_t id_hash = 0;
    uint32_t container_hash = 0;
    uint32_t data_hash = 0;
    uint32_t name_end = 0;
    uint32_t size = 0;
    std::string name;
};

struct ManifestCatalog {
    bool ok = false;
    size_t name_base = 0;
    size_t records_end = 0;
    std::vector<std::string> names;
    std::vector<ManifestRecord> records;
    std::string error;
};

ManifestCatalog catalog_manifest(const std::vector<uint8_t>& data) {
    ManifestCatalog out;
    const size_t n = data.size();
    if (n < 4096) {
        out.error = "too small";
        return out;
    }
    // Stage 1: collect the name-end offsets carried by the leading fixed-size
    // record section (they are cumulative, so they are all distinct).
    std::vector<uint32_t> ends;
    ends.reserve(4096);
    for (size_t off = 48; off + 48 <= n && ends.size() < 4096; off += 48) {
        const uint32_t v = static_cast<uint32_t>(data[off + 24]) |
                           (static_cast<uint32_t>(data[off + 25]) << 8) |
                           (static_cast<uint32_t>(data[off + 26]) << 16) |
                           (static_cast<uint32_t>(data[off + 27]) << 24);
        if (v > 0 && static_cast<size_t>(v) < n) ends.push_back(v);
    }
    if (ends.empty()) {
        out.error = "no record offsets";
        return out;
    }
    // Stage 2: brute force the base. A correct base makes every name_end land on
    // the NUL that terminates its name, so the score is essentially binary:
    // 3000/3000 at the right base versus a couple of hundred anywhere else.
    const size_t coarse = ends.size() < 64 ? ends.size() : 64;
    size_t best_base = 0;
    size_t best_score = 0;
    for (size_t base = n / 4; base + 64 < n; ++base) {
        size_t score = 0;
        for (size_t i = 0; i < coarse; ++i) {
            const size_t p = base + ends[i];
            if (p < n && data[p] == 0) ++score;
        }
        if (score > best_score) {
            best_score = score;
            best_base = base;
        }
    }
    // Refine against every collected offset.
    size_t refined = best_base;
    size_t refined_score = 0;
    const size_t lo = best_base > 24 ? best_base - 24 : 0;
    for (size_t base = lo; base <= best_base + 24 && base < n; ++base) {
        size_t score = 0;
        for (uint32_t v : ends) {
            const size_t p = base + v;
            if (p < n && data[p] == 0) ++score;
        }
        if (score > refined_score) {
            refined_score = score;
            refined = base;
        }
    }
    if (refined_score * 4 < ends.size() * 3) {
        out.error = "no consistent name base";
        return out;
    }
    best_base = refined;
    out.name_base = best_base;
    for (size_t p = best_base; p < n;) {
        size_t q = p;
        while (q < n && data[q] != 0) ++q;
        out.names.emplace_back(reinterpret_cast<const char*>(&data[p]), q - p);
        p = q + 1;
    }
    // Stage 3: walk the fixed-size section while the name offsets stay aligned.
    //
    // The name table opens with a stray empty string (names[0] == ""), so record
    // k is named by names[k + 1], not names[k]. The cumulative name_end values
    // still bound the walk because they are the same numbers either way; only
    // the text lookup shifts by one. Cross-check: the 1,001 "Texture:*" names
    // live at indices 157..1428 while the 1,001 texture-typed records occupy
    // 156..1427, and switching to names[k + 1] takes the prefix/type agreement
    // from 99.5% to 100.0%.
    int64_t prev = -1;
    size_t off = 48;
    while (off + 48 <= best_base) {
        ManifestRecord rec;
        const uint8_t* r = &data[off];
        auto u32 = [r](int i) {
            return static_cast<uint32_t>(r[i]) | (static_cast<uint32_t>(r[i + 1]) << 8) |
                   (static_cast<uint32_t>(r[i + 2]) << 16) |
                   (static_cast<uint32_t>(r[i + 3]) << 24);
        };
        rec.type_hash = u32(0);
        rec.id_hash = u32(4);
        rec.container_hash = u32(8);
        rec.data_hash = u32(12);
        rec.name_end = u32(24);
        rec.size = u32(32);
        const size_t end = best_base + rec.name_end;
        if (static_cast<int64_t>(rec.name_end) <= prev || end >= n || data[end] != 0) break;
        const size_t name_index = out.records.size() + 1;
        if (name_index < out.names.size()) rec.name = out.names[name_index];
        out.records.push_back(rec);
        prev = rec.name_end;
        off += 48;
    }
    out.records_end = off;
    out.ok = !out.records.empty();
    if (!out.ok) out.error = "no aligned records";
    return out;
}

}  // namespace

int main(int argc, char** argv) {
    using namespace ra3;
    try {
        if (argc < 3) {
            std::cerr << "commands: info <big> | extract <big> <name> <out> | "
                         "crc <file> | selftest <big> <name> <expected_crc_hex> | "
                         "tga <file> | unpack <file> | decode <file> | bigtex <big> <name> | "
                         "map <big> <name> | terrain <big> <name> [terrainbig] [out.rgba] | "
                         "objects <big> <name>\n";
            return 2;
        }
        const std::string cmd = argv[1];
        if (cmd == "info") {
            BigArchive big(argv[2]);
            std::cout << "magic=" << big.magic() << " entries=" << big.entries().size()
                      << " index=" << big.index_size() << " archive_size=" << big.archive_size()
                      << "\n";
            for (size_t i = 0; i < big.entries().size() && i < 5; ++i) {
                std::cout << "  " << big.entries()[i].name << " @" << big.entries()[i].offset
                          << " size=" << big.entries()[i].size << "\n";
            }
            return 0;
        }
        if (cmd == "extract") {
            if (argc < 5) return 2;
            BigArchive big(argv[2]);
            const BigEntry* entry = big.find(argv[3]);
            if (!entry) throw std::runtime_error("entry not found");
            big.extract_to(*entry, argv[4]);
            std::cout << "extracted " << entry->size << " bytes to " << argv[4] << "\n";
            return 0;
        }
        if (cmd == "crc") {
            const auto data = read_file(argv[2]);
            std::cout << hex32(crc32(data)) << " " << data.size() << "\n";
            return 0;
        }
        if (cmd == "selftest") {
            if (argc < 5) return 2;
            BigArchive big(argv[2]);
            const BigEntry* entry = big.find(argv[3]);
            if (!entry) throw std::runtime_error("entry not found");
            const auto data = big.read(*entry);
            const uint32_t actual = crc32(data);
            std::cout << "crc32=" << hex32(actual) << " size=" << data.size()
                      << " expected=" << argv[4] << "\n";
            return actual == std::stoul(argv[4], nullptr, 16) ? 0 : 1;
        }
        if (cmd == "tga") {
            const auto raw = read_file(argv[2]);
            const auto info = probe_tga(raw);
            std::cout << "valid=" << info.valid_header
                      << " standard=" << info.standard_tga
                      << " w=" << info.width << " h=" << info.height
                      << " bpp=" << unsigned(info.bits)
                      << " type=" << unsigned(info.image_type)
                      << " header=" << info.header_hex
                      << " refpack=" << is_refpack(raw) << "\n";
            return info.valid_header ? 0 : 1;
        }
        if (cmd == "unpack") {
            const auto raw = read_file(argv[2]);
            if (!is_refpack(raw)) throw std::runtime_error("input is not RefPack compressed");
            const auto res = refpack_decompress(raw);
            std::cout << "declared=" << res.declared_size
                      << " decoded=" << res.data.size()
                      << " consumed=" << res.consumed
                      << " terminated=" << res.terminated
                      << " crc32=" << hex32(crc32(res.data)) << "\n";
            return res.data.size() == res.declared_size ? 0 : 1;
        }
        if (cmd == "stream") {
            if (argc < 4) return 2;
            BigArchive big(argv[2]);
            const BigEntry* entry = big.find(argv[3]);
            if (!entry) throw std::runtime_error("entry not found");
            const auto raw = big.read(*entry);
            std::cout << "entry=" << entry->name << " stored=" << raw.size() << "\n";
            std::vector<uint8_t> data;
            if (is_refpack(raw)) {
                const auto res = refpack_decompress(raw);
                std::cout << "refpack wide=" << res.wide_header
                          << " declared=" << res.declared_size
                          << " decoded=" << res.data.size()
                          << " crc32=" << hex32(crc32(res.data)) << "\n";
                data = res.data;
            } else {
                std::cout << "stored uncompressed crc32=" << hex32(crc32(raw)) << "\n";
                data = raw;
            }
            if (argc > 4) {
                std::ofstream out(argv[4], std::ios::binary);
                out.write(reinterpret_cast<const char*>(data.data()),
                          static_cast<std::streamsize>(data.size()));
                std::cout << "wrote " << argv[4] << "\n";
            }
            return 0;
        }
        if (cmd == "decode" || cmd == "bigtex") {
            std::vector<uint8_t> raw;
            if (cmd == "decode") {
                raw = read_file(argv[2]);
            } else {
                if (argc < 4) return 2;
                BigArchive big(argv[2]);
                const BigEntry* entry = big.find(argv[3]);
                if (!entry) throw std::runtime_error("entry not found");
                raw = big.read(*entry);
                std::cout << "entry=" << entry->name << " packed_size=" << entry->size << "\n";
            }
            const auto probe = probe_texture(raw);
            if (!probe.ok) throw std::runtime_error("texture decode failed: " + probe.error);
            std::cout << "tga=" << probe.width << "x" << probe.height
                      << " packed=" << probe.packed_size
                      << " decoded=" << probe.decoded_size
                      << " rgba_crc32=" << hex32(probe.rgba_crc32)
                      << " rgba_bytes=" << probe.width * probe.height * 4 << "\n";
            return 0;
        }
        if (cmd == "terrain") {
            if (argc < 4) return 2;
            BigArchive big(argv[2]);
            const BigEntry* entry = big.find(argv[3]);
            if (!entry) throw std::runtime_error("entry not found");
            const std::string terrain_big = argc > 4 ? argv[4] : std::string();
            const auto terrain = parse_terrain(big.read(*entry), terrain_big);
            if (!terrain.ok) throw std::runtime_error("terrain parse failed: " + terrain.error);
            std::cout << "terrain " << terrain.width << "x" << terrain.height
                      << " chunks=" << terrain.chunk_count
                      << " textures=" << terrain.texture_names.size()
                      << " elev=" << terrain.min_elevation << ".." << terrain.max_elevation
                      << " rgba_crc32=" << hex32(crc32(terrain.rgba))
                      << " rgba_bytes=" << terrain.rgba.size() << "\n";
            std::cout << "atlas " << terrain.atlas_width << "x" << terrain.atlas_height
                      << " cells=" << terrain.tile_u.size()
                      << " atlas_crc32=" << hex32(crc32(terrain.atlas)) << "\n";
            for (size_t i = 0; i < terrain.texture_names.size() && i < 8; ++i) {
                std::cout << "  " << terrain.texture_names[i] << " cellStart="
                          << terrain.cell_starts[i] << " cellCount=" << terrain.cell_counts[i]
                          << " uv=" << terrain.tile_u[terrain.cell_starts[i]] << ","
                          << terrain.tile_v[terrain.cell_starts[i]] << "\n";
            }
            if (argc > 5) {
                std::ofstream out(argv[5], std::ios::binary);
                out.write(reinterpret_cast<const char*>(terrain.rgba.data()),
                          static_cast<std::streamsize>(terrain.rgba.size()));
                std::cout << "wrote " << argv[5] << "\n";
            }
            return 0;
        }
        if (cmd == "atlas") {
            if (argc < 5) return 2;
            BigArchive big(argv[2]);
            const BigEntry* entry = big.find(argv[3]);
            if (!entry) throw std::runtime_error("entry not found");
            const auto terrain = parse_terrain(big.read(*entry), argv[4]);
            if (!terrain.ok) throw std::runtime_error("terrain parse failed: " + terrain.error);
            std::cout << "atlas " << terrain.atlas_width << "x" << terrain.atlas_height
                      << " bytes=" << terrain.atlas.size()
                      << " crc32=" << hex32(crc32(terrain.atlas)) << "\n";
            if (argc > 5) {
                std::ofstream out(argv[5], std::ios::binary);
                out.write(reinterpret_cast<const char*>(terrain.atlas.data()),
                          static_cast<std::streamsize>(terrain.atlas.size()));
                std::cout << "wrote " << argv[5] << "\n";
            }
            return 0;
        }
        if (cmd == "env") {
            if (argc < 4) return 2;
            BigArchive big(argv[2]);
            const BigEntry* entry = big.find(argv[3]);
            if (!entry) throw std::runtime_error("entry not found");
            const auto env = parse_environment(big.read(*entry));
            std::cout << "env lighting=" << env.lighting_found
                      << " ambient=" << env.ambient[0] << "," << env.ambient[1] << ","
                      << env.ambient[2]
                      << " diffuse=" << env.diffuse[0] << "," << env.diffuse[1] << ","
                      << env.diffuse[2]
                      << " dir=" << env.direction[0] << "," << env.direction[1] << ","
                      << env.direction[2] << "\n";
            std::cout << "    water=" << env.water_enabled << " height=" << env.water_height
                      << " fog=" << env.fog_enabled << " far=" << env.fog_far
                      << " camera=" << env.has_camera << " @(" << env.camera[0] << ","
                      << env.camera[1] << "," << env.camera[2] << ") name=\""
                      << env.camera_name << "\""
                      << (env.error.empty() ? "" : (" error=" + env.error).c_str())
                      << "\n";
            return env.ok ? 0 : 1;
        }
        if (cmd == "objects") {
            if (argc < 4) return 2;
            BigArchive big(argv[2]);
            const BigEntry* entry = big.find(argv[3]);
            if (!entry) throw std::runtime_error("entry not found");
            const auto objects = parse_objects(big.read(*entry));
            uint32_t crc = 0;
            for (const auto& object : objects) crc = crc32(
                reinterpret_cast<const uint8_t*>(object.name.data()), object.name.size());
            std::cout << "objects count=" << objects.size()
                      << " name_crc32=" << hex32(crc) << "\n";
            for (size_t i = 0; i < objects.size() && i < 8; ++i) {
                std::cout << "  " << objects[i].name << " @" << objects[i].x << ","
                          << objects[i].y << "," << objects[i].z
                          << " angle=" << objects[i].angle << "\n";
            }
            return 0;
        }
        if (cmd == "types") {
            if (argc < 4) return 2;
            BigArchive big(argv[2]);
            const BigEntry* entry = big.find(argv[3]);
            if (!entry) throw std::runtime_error("entry not found");
            const auto objects = parse_objects(big.read(*entry));
            std::vector<std::string> names;
            names.reserve(objects.size());
            for (const auto& object : objects) names.push_back(object.name);
            std::sort(names.begin(), names.end());
            std::cout << "objects count=" << objects.size()
                      << " distinct=" << 0 << "\n";
            size_t distinct = 0;
            for (size_t i = 0; i < names.size();) {
                size_t j = i;
                while (j < names.size() && names[j] == names[i]) ++j;
                ++distinct;
                std::cout << "  " << (j - i) << "\t" << names[i] << "\n";
                i = j;
            }
            std::cout << "distinct=" << distinct << "\n";
            return 0;
        }
        if (cmd == "manifest") {
            if (argc < 4) return 2;
            BigArchive big(argv[2]);
            const BigEntry* entry = big.find(argv[3]);
            if (!entry) throw std::runtime_error("entry not found");
            std::vector<uint8_t> data = big.read(*entry);
            const bool packed = is_refpack(data);
            if (packed) {
                const auto res = refpack_decompress(data);
                data = res.data;
            }
            std::cout << "manifest stored=" << entry->size << " refpack=" << packed
                      << " decoded=" << data.size() << "\n";
            const auto cat = catalog_manifest(data);
            if (!cat.ok) throw std::runtime_error("manifest parse failed: " + cat.error);
            std::cout << "name_base=" << cat.name_base
                      << " names=" << cat.names.size()
                      << " records=" << cat.records.size()
                      << " records_end=0x" << std::hex << cat.records_end << std::dec;
            {
                // Assets are concatenated into the .bin in record order, so the
                // running sum of the recorded sizes must equal the decoded bin
                // length (plus its 4-byte stream header). This is the check that
                // proves offsets are implicit.
                uint64_t sum = 0;
                for (const auto& rec : cat.records) sum += rec.size;
                std::cout << " size_sum=" << sum;
            }
            std::cout << "\n";
            // Per type hash summary in first appearance order.
            std::vector<std::pair<uint32_t, uint32_t>> order;
            for (const auto& rec : cat.records) {
                bool seen = false;
                for (auto& o : order) {
                    if (o.first == rec.type_hash) {
                        ++o.second;
                        seen = true;
                        break;
                    }
                }
                if (!seen) order.emplace_back(rec.type_hash, 1u);
            }
            for (const auto& o : order) {
                std::cout << "  type 0x" << std::hex << o.first << std::dec
                          << " records=" << o.second << "\n";
            }
            for (size_t i = 0; i < cat.records.size() && i < 10; ++i) {
                const auto& rec = cat.records[i];
                std::cout << "  [" << i << "] " << rec.name
                          << " id=0x" << std::hex << rec.id_hash << std::dec
                          << " size=" << rec.size << "\n";
            }
            for (size_t i = 0; i < cat.names.size() && i < 3; ++i) {
                std::cout << "  name[" << i << "]=" << cat.names[i] << "\n";
            }
            {
                // Extension census: tells us at a glance which asset kinds the
                // stream declares (models show up as .w3x).
                std::vector<std::pair<std::string, uint32_t>> ext;
                auto bump = [&ext](const std::string& key) {
                    for (auto& e : ext) {
                        if (e.first == key) {
                            ++e.second;
                            return;
                        }
                    }
                    ext.emplace_back(key, 1u);
                };
                for (const auto& name : cat.names) {
                    const size_t dot = name.rfind('.');
                    bump(dot == std::string::npos ? std::string("(none)") : name.substr(dot));
                }
                std::sort(ext.begin(), ext.end(),
                          [](const auto& a, const auto& b) { return a.second > b.second; });
                std::cout << "  extensions:";
                for (size_t i = 0; i < ext.size() && i < 10; ++i) {
                    std::cout << ' ' << ext[i].first << '=' << ext[i].second;
                }
                std::cout << "\n";
            }
            if (argc > 4) {
                const uint32_t want = static_cast<uint32_t>(std::stoul(argv[4], nullptr, 16));
                std::cout << "filter type=0x" << std::hex << want << std::dec << "\n";
                for (const auto& rec : cat.records) {
                    if (rec.type_hash != want) continue;
                    std::cout << "  " << rec.name << " container=0x" << std::hex
                              << rec.container_hash << " data=0x" << rec.data_hash
                              << std::dec << " size=" << rec.size << "\n";
                }
            }
            return 0;
        }
        if (cmd == "payload") {
            if (argc < 6) return 2;
            BigArchive big(argv[2]);
            const BigEntry* man_entry = big.find(argv[3]);
            const BigEntry* bin_entry = big.find(argv[4]);
            if (!man_entry || !bin_entry) throw std::runtime_error("entry not found");
            std::vector<uint8_t> man = big.read(*man_entry);
            if (is_refpack(man)) man = refpack_decompress(man).data;
            std::vector<uint8_t> bin = big.read(*bin_entry);
            if (is_refpack(bin)) bin = refpack_decompress(bin).data;
            const auto cat = catalog_manifest(man);
            if (!cat.ok) throw std::runtime_error("manifest parse failed: " + cat.error);
            const std::string want = argv[5];
            // Assets are concatenated in record order right after the 4-byte
            // stream header, so the offset is the running sum of all sizes.
            uint64_t offset = 4;
            const ManifestRecord* found = nullptr;
            for (const auto& rec : cat.records) {
                if (rec.name == want) {
                    found = &rec;
                    break;
                }
                offset += rec.size;
            }
            if (!found) {
                // Allow a unique substring match for convenience.
                offset = 4;
                size_t hits = 0;
                for (const auto& rec : cat.records) {
                    if (rec.name.find(want) != std::string::npos) {
                        found = &rec;
                        ++hits;
                    }
                    if (hits > 1) break;
                    offset += rec.size;
                }
                if (hits != 1) throw std::runtime_error("record not found or ambiguous: " + want);
            }
            std::cout << "record=" << found->name << " type=0x" << std::hex << found->type_hash
                      << std::dec << " bin_offset=" << offset << " size=" << found->size
                      << " bin_size=" << bin.size() << "\n";
            if (offset + found->size > bin.size())
                throw std::runtime_error("record payload out of bounds");
            const uint8_t* p = &bin[static_cast<size_t>(offset)];
            std::cout << "head:";
            for (size_t i = 0; i < 64 && i < found->size; ++i) {
                std::cout << ' ' << std::hex << std::setfill('0') << std::setw(2)
                          << static_cast<int>(p[i]);
            }
            std::cout << std::dec << "\n";
            std::cout << "crc32=" << hex32(crc32(std::vector<uint8_t>(
                                     p, p + found->size))) << "\n";
            if (argc > 6) {
                std::ofstream out(argv[6], std::ios::binary);
                out.write(reinterpret_cast<const char*>(p),
                          static_cast<std::streamsize>(found->size));
                std::cout << "wrote " << argv[6] << "\n";
            }
            return 0;
        }
        if (cmd == "mesh") {
            // mesh <payload-file> [out.obj]
            if (argc < 3) return 2;
            std::ifstream in(argv[2], std::ios::binary);
            if (!in) throw std::runtime_error("cannot open payload");
            std::vector<uint8_t> payload((std::istreambuf_iterator<char>(in)),
                                         std::istreambuf_iterator<char>());
            const auto mesh = ra3::parse_w3d_mesh(payload);
            if (!mesh.ok) throw std::runtime_error("parse failed: " + mesh.error);
            std::cout << "mesh_count=" << mesh.mesh_count
                      << " triangles=" << mesh.triangle_count
                      << " vertices=" << mesh.vertex_count
                      << " stride=" << mesh.stride
                      << " header=" << mesh.header_size << "\n";
            std::cout << "decl=" << mesh.declaration << "\n";
            std::cout << "shader=" << mesh.shader << " params=";
            for (const auto& p : mesh.params) std::cout << p << ' ';
            std::cout << "\n";
            std::cout << std::fixed << std::setprecision(3)
                      << "header_bbox=(" << mesh.bbox_min[0] << ',' << mesh.bbox_min[1] << ','
                      << mesh.bbox_min[2] << ")..(" << mesh.bbox_max[0] << ',' << mesh.bbox_max[1]
                      << ',' << mesh.bbox_max[2] << ")\n";
            std::cout << "data_bbox=(" << mesh.data_min[0] << ',' << mesh.data_min[1] << ','
                      << mesh.data_min[2] << ")..(" << mesh.data_max[0] << ',' << mesh.data_max[1]
                      << ',' << mesh.data_max[2] << ")\n";
            for (uint32_t i = 0; i + 2 < mesh.indices.size() && i < 3; i += 3) {
                std::cout << "  tri " << (i / 3) << ": " << mesh.indices[i] << ' '
                          << mesh.indices[i + 1] << ' ' << mesh.indices[i + 2] << "\n";
            }
            if (argc > 3) {
                const bool wrote = ra3::write_obj(mesh, argv[3], "");
                std::cout << "obj=" << argv[3] << " written=" << (wrote ? 1 : 0) << "\n";
            }
            return 0;
        }

        if (cmd == "tex") {
            // tex <payload-file> [out.ppm]
            if (argc < 3) return 2;
            std::ifstream in(argv[2], std::ios::binary);
            if (!in) throw std::runtime_error("cannot open payload");
            std::vector<uint8_t> payload((std::istreambuf_iterator<char>(in)),
                                         std::istreambuf_iterator<char>());
            const auto img = ra3::decode_dds(payload);
            if (!img.ok) throw std::runtime_error("dds failed: " + img.error);
            std::cout << "tex " << img.width << 'x' << img.height << " format=" << img.format
                      << " mips=" << img.mip_count << " magic_at=" << img.source_offset << "\n";
            if (argc > 3) {
                FILE* f = std::fopen(argv[3], "wb");
                if (!f) throw std::runtime_error("cannot write ppm");
                std::fprintf(f, "P6\n%u %u\n255\n", img.width, img.height);
                for (size_t i = 0; i + 3 < img.rgba.size(); i += 4) {
                    std::fwrite(&img.rgba[i], 1, 3, f);
                }
                std::fclose(f);
                std::cout << "ppm=" << argv[3] << "\n";
            }
            return 0;
        }

        if (cmd == "map") {
            if (argc < 4) return 2;
            BigArchive big(argv[2]);
            const BigEntry* entry = big.find(argv[3]);
            if (!entry) throw std::runtime_error("entry not found");
            const auto info = parse_map(big.read(*entry));
            if (!info.ok) throw std::runtime_error("map parse failed: " + info.error);
            std::string outer_magic = info.outer_magic;
            while (!outer_magic.empty() && outer_magic.back() == '\0') outer_magic.pop_back();
            std::cout << "map packed=" << info.packed_size
                      << " outer=" << info.outer_size
                      << " inner=" << info.inner_size
                      << " outer_magic=" << outer_magic
                      << " inner_magic=" << info.inner_magic
                      << " assets=" << info.header_a
                      << " chunks=" << info.header_b
                      << " names=" << info.field_names.size() << "\n";
            for (size_t i = 0; i < info.field_names.size() && i < 10; ++i) {
                std::cout << "  " << info.field_names[i] << "\n";
            }
            return 0;
        }
        std::cerr << "unknown command: " << cmd << "\n";
        return 2;
    } catch (const std::exception& exc) {
        std::cerr << "error: " << exc.what() << "\n";
        return 1;
    }
}
