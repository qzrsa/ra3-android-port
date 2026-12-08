#include "big_archive.hpp"
#include "refpack.hpp"
#include "tga.hpp"
#include "map_file.hpp"
#include "csf.hpp"
#include "skudef.hpp"
#include "big_set.hpp"
#include "w3dhierarchy.hpp"
#include "w3dmesh.hpp"
#include "w3danim.hpp"
#include "dds.hpp"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <cstdio>
#include <fstream>
#include <iomanip>
#include <iostream>
#include <map>
#include <set>
#include <sstream>
#include <string>
#include <vector>

namespace {

std::string lower(const std::string& in) {
    std::string out = in;
    for (char& c : out) {
        if (c >= 65 && c <= 90) c = static_cast<char>(c - 65 + 97);
    }
    return out;
}

std::string hex32(uint32_t value) {
    std::ostringstream oss;
    oss << std::hex << std::setfill('0') << std::setw(8) << value;
    return oss.str();
}

/** "abairfield_bld_skn" + ("_bld_skn" -> "_bld_skl") -> "abairfield_bld_skl". */
std::string replace_suffix(const std::string& in, const std::string& from, const std::string& to) {
    if (in.size() < from.size()) return {};
    if (in.compare(in.size() - from.size(), from.size(), from) != 0) return {};
    return in.substr(0, in.size() - from.size()) + to;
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
        if (cmd == "bigpack") {
            // bigpack <out.big> <entry> <file> [<entry> <file> ...]
            // Writes a minimal BIG4 archive so one extracted asset can be handed
            // to the app without pushing a multi-hundred-MB retail .big.
            if (argc < 5 || ((argc - 3) % 2) != 0) {
                std::cerr << "usage: bigpack <out.big> <entry> <file> [...]\n";
                return 2;
            }
            struct Item { std::string name; std::vector<uint8_t> data; };
            std::vector<Item> items;
            for (int i = 3; i + 1 < argc; i += 2) {
                std::ifstream in(argv[i + 1], std::ios::binary);
                if (!in) throw std::runtime_error(std::string("cannot open ") + argv[i + 1]);
                items.push_back({argv[i], std::vector<uint8_t>(
                        std::istreambuf_iterator<char>(in), std::istreambuf_iterator<char>())});
            }

            auto put_be = [](std::string& s, uint32_t v) {
                s.push_back(static_cast<char>((v >> 24) & 0xff));
                s.push_back(static_cast<char>((v >> 16) & 0xff));
                s.push_back(static_cast<char>((v >> 8) & 0xff));
                s.push_back(static_cast<char>(v & 0xff));
            };
            auto put_le = [](std::string& s, uint32_t v) {
                s.push_back(static_cast<char>(v & 0xff));
                s.push_back(static_cast<char>((v >> 8) & 0xff));
                s.push_back(static_cast<char>((v >> 16) & 0xff));
                s.push_back(static_cast<char>((v >> 24) & 0xff));
            };

            size_t index_size = 0;
            for (const auto& item : items) index_size += 8 + item.name.size() + 1;
            uint32_t at = static_cast<uint32_t>(16 + index_size);

            std::string index;
            for (const auto& item : items) {
                put_be(index, at);
                put_be(index, static_cast<uint32_t>(item.data.size()));
                index.append(item.name);
                index.push_back('\0');
                at += static_cast<uint32_t>(item.data.size());
            }

            std::string header;
            header.append("BIG4", 4);
            put_le(header, at);                              // archive size
            header.push_back(static_cast<char>((items.size() >> 24) & 0xff));
            header.push_back(static_cast<char>((items.size() >> 16) & 0xff));
            header.push_back(static_cast<char>((items.size() >> 8) & 0xff));
            header.push_back(static_cast<char>(items.size() & 0xff));  // count, big-endian
            put_be(header, static_cast<uint32_t>(index_size));

            std::ofstream out(argv[2], std::ios::binary);
            out.write(header.data(), static_cast<std::streamsize>(header.size()));
            out.write(index.data(), static_cast<std::streamsize>(index.size()));
            for (const auto& item : items) {
                out.write(reinterpret_cast<const char*>(item.data.data()),
                          static_cast<std::streamsize>(item.data.size()));
            }
            out.close();
            std::cout << "packed " << items.size() << " entries, "
                      << (header.size() + index.size() + (at - 16 - index_size))
                      << " bytes -> " << argv[2] << "\n";
            return 0;
        }
        if (cmd == "list") {
            if (argc < 3) return 2;
            BigArchive big(argv[2]);
            const std::string filter = argc >= 4 ? argv[3] : std::string();
            size_t shown = 0;
            for (const auto& e : big.entries()) {
                if (!filter.empty() && e.name.find(filter) == std::string::npos) continue;
                std::cout << e.name << "\t" << e.size << "\n";
                ++shown;
            }
            std::cerr << "listed " << shown << " of " << big.entries().size() << "\n";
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
        if (cmd == "dds") {
            // dds <file.dds> [out.rgba] - independent check of the C++ decoder.
            if (argc < 3) return 2;
            const auto image = ra3::decode_dds(read_file(argv[2]));
            if (!image.ok) throw std::runtime_error("dds decode failed: " + image.error);
            std::cout << "dds " << image.width << "x" << image.height << " "
                      << image.format << " mips=" << image.mip_count
                      << " source=" << image.source_offset
                      << " rgba_crc32=" << hex32(crc32(image.rgba)) << "\n";
            if (argc > 3) {
                std::ofstream out(argv[3], std::ios::binary);
                out.write(reinterpret_cast<const char*>(image.rgba.data()),
                          static_cast<std::streamsize>(image.rgba.size()));
                std::cout << "wrote " << argv[3] << "\n";
            }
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
        if (cmd == "sku") {
            if (argc < 3) return 2;
            const auto chain = load_sku_chain(argv[2]);
            if (!chain.ok) throw std::runtime_error("skudef: " + chain.error);
            std::cout << "exe " << chain.exe << "\n";
            std::cout << "layers " << chain.layers.size() << " (base first)\n";
            for (const auto& layer : chain.layers) {
                std::cout << "  " << layer.path << " bigs=" << layer.bigs.size() << "\n";
            }
            std::cout << "bigs " << chain.bigs.size() << " (load order, later wins)\n";
            for (size_t i = 0; i < chain.bigs.size(); ++i) {
                std::cout << "  [" << i << "] " << chain.bigs[i] << "\n";
            }
            return 0;
        }
        if (cmd == "skufind") {
            if (argc < 4) return 2;
            BigSet set;
            std::string chain_error;
            const bool complete = set.add_sku_chain(argv[2], &chain_error);
            std::cout << "archives " << set.archive_count()
                      << " entries " << set.entry_count();
            if (!complete) std::cout << " (incomplete: " << chain_error << ")";
            std::cout << "\n";
            for (int i = 3; i < argc; ++i) {
                const auto hit = set.find(argv[i]);
                if (!hit.ok()) {
                    std::cout << argv[i] << " -> not found\n";
                    continue;
                }
                std::cout << argv[i] << " -> [" << hit.archive_index << "] "
                          << set.path_at(hit.archive_index)
                          << " size=" << hit.entry->size << "\n";
            }
            return 0;
        }
        if (cmd == "skuoverlap") {
            if (argc < 3) return 2;
            const auto chain = load_sku_chain(argv[2]);
            if (!chain.ok) throw std::runtime_error("skudef: " + chain.error);
            BigSet set;
            std::string chain_error;
            set.add_sku_chain(argv[2], &chain_error);
            // Which normalized names live in more than one archive, i.e. which
            // retail files the later patch archives actually shadow.
            std::map<std::string, std::vector<size_t>> seen;
            for (size_t a = 0; a < set.archive_count(); ++a) {
                for (const auto& entry : set.archive(a).entries()) {
                    seen[normalize_entry_name(entry.name)].push_back(a);
                }
            }
            size_t overlaps = 0;
            for (const auto& kv : seen) {
                if (kv.second.size() > 1) ++overlaps;
            }
            std::cout << "archives " << set.archive_count() << " unique " << seen.size()
                      << " shadowed " << overlaps << "\n";
            size_t shown = 0;
            for (const auto& kv : seen) {
                if (kv.second.size() < 2) continue;
                if (shown++ >= 12) break;
                std::cout << "  " << kv.first << " <-";
                for (const size_t a : kv.second) std::cout << " [" << a << "]";
                std::cout << "\n";
            }
            return 0;
        }
        if (cmd == "hier") {
            if (argc < 3) return 2;
            const std::vector<uint8_t> payload = read_file(argv[2]);
            const auto hierarchy = parse_w3d_hierarchy(payload);
            if (!hierarchy.ok) throw std::runtime_error("hierarchy parse failed: " + hierarchy.error);
            std::cout << "version=" << hierarchy.version
                      << " bones=" << hierarchy.bones.size()
                      << " payload=" << payload.size() << "\n";
            float lo[3] = {1e30f, 1e30f, 1e30f}, hi[3] = {-1e30f, -1e30f, -1e30f};
            for (size_t i = 0; i < hierarchy.bones.size(); ++i) {
                const auto& bone = hierarchy.bones[i];
                const float* w = hierarchy.world(i);
                for (int a = 0; a < 3; ++a) {
                    lo[a] = std::min(lo[a], w[3 + a * 4]);
                    hi[a] = std::max(hi[a], w[3 + a * 4]);
                }
                std::cout << "  [" << i << "] id=0x" << std::hex << bone.id << std::dec
                          << " parent=" << bone.parent
                          << " pivot=(" << bone.pivot[0] << ", " << bone.pivot[1] << ", "
                          << bone.pivot[2] << ")"
                          << " quat=(" << bone.quat[0] << ", " << bone.quat[1] << ", "
                          << bone.quat[2] << ", " << bone.quat[3] << ")\n";
            }
            std::cout << "rest world bbox (" << lo[0] << ", " << lo[1] << ", " << lo[2]
                      << ") .. (" << hi[0] << ", " << hi[1] << ", " << hi[2] << ")\n";
            if (argc > 3) {
                std::cout << (write_hierarchy_obj(hierarchy, argv[3]) ? "wrote " : "failed ")
                          << argv[3] << "\n";
            }
            return 0;
        }
        if (cmd == "chunks") {
            if (argc < 4) return 2;
            BigArchive big(argv[2]);
            const BigEntry* entry = big.find(argv[3]);
            if (!entry) throw std::runtime_error("entry not found");
            const auto chunks = map_chunks(big.read(*entry));
            std::cout << "chunks " << chunks.size() << "\n";
            for (const auto& chunk : chunks) {
                std::cout << chunk.name << " v" << chunk.version
                          << " size=" << chunk.data.size() << " ";
                const size_t shown = std::min<size_t>(chunk.data.size(), 48);
                char hex[4];
                for (size_t i = 0; i < shown; ++i) {
                    std::snprintf(hex, sizeof(hex), "%02x", chunk.data[i]);
                    std::cout << hex;
                }
                std::cout << "\n";
            }
            return 0;
        }
        if (cmd == "chunkdump") {
            if (argc < 6) return 2;
            BigArchive big(argv[2]);
            const BigEntry* entry = big.find(argv[3]);
            if (!entry) throw std::runtime_error("entry not found");
            const auto chunks = map_chunks(big.read(*entry));
            const std::string want = argv[4];
            for (const auto& chunk : chunks) {
                if (chunk.name != want) continue;
                std::ofstream out(argv[5], std::ios::binary);
                out.write(reinterpret_cast<const char*>(chunk.data.data()),
                          static_cast<std::streamsize>(chunk.data.size()));
                std::cout << "chunk " << chunk.name << " v" << chunk.version
                          << " wrote " << chunk.data.size() << " bytes\n";
                return 0;
            }
            throw std::runtime_error("chunk not found: " + want);
        }
        if (cmd == "heights") {
            if (argc < 4) return 2;
            BigArchive big(argv[2]);
            const BigEntry* entry = big.find(argv[3]);
            if (!entry) throw std::runtime_error("entry not found");
            const std::string terrain_big = argc > 4 ? argv[4] : std::string();
            const auto terrain = parse_terrain(big.read(*entry), terrain_big);
            if (!terrain.ok) throw std::runtime_error("terrain parse failed: " + terrain.error);
            std::cout << "heights " << terrain.width << "x" << terrain.height
                      << " elev=" << terrain.min_elevation << ".." << terrain.max_elevation
                      << "\n";
            if (argc > 5) {
                std::ofstream out(argv[5], std::ios::binary);
                out.write(reinterpret_cast<const char*>(terrain.elevations.data()),
                          static_cast<std::streamsize>(terrain.elevations.size() * 2));
                std::cout << "wrote " << argv[5] << " bytes="
                          << terrain.elevations.size() * 2 << "\n";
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
        if (cmd == "objectives") {
            // objectives <big> <entry> [terrainbig]
            if (argc < 4) return 2;
            BigArchive big(argv[2]);
            const BigEntry* entry = big.find(argv[3]);
            if (!entry) throw std::runtime_error("entry not found");
            const std::string terrain_big = argc > 4 ? argv[4] : "";
            const auto terrain = parse_terrain(big.read(*entry), terrain_big, {});
            std::cout << "objectives count=" << terrain.mission_objectives.size()
                      << "\n";
            for (const auto& o : terrain.mission_objectives) {
                std::cout << "  name=\"" << o.name << "\" title_key=\"" << o.title_key
                          << "\" desc_key=\"" << o.desc_key
                          << "\" bonus=" << o.is_bonus << " type=" << o.type << "\n";
            }
            return 0;
        }
        if (cmd == "areas") {
            // areas <big> <entry> [terrainbig] - dump TriggerAreas polygons
            if (argc < 4) return 2;
            BigArchive big(argv[2]);
            const BigEntry* entry = big.find(argv[3]);
            if (!entry) throw std::runtime_error("entry not found");
            const std::string terrain_big = argc > 4 ? argv[4] : "";
            const auto terrain = parse_terrain(big.read(*entry), terrain_big, {});
            std::cout << "areas count=" << terrain.trigger_areas.size() << "\n";
            for (const auto& a : terrain.trigger_areas) {
                std::cout << "  \"" << a.name << "\" unk=" << a.unk
                          << " flag=" << a.flag << " npts=" << a.pts.size() / 2
                          << " pts=";
                for (size_t k = 0; k < a.pts.size(); k += 2) {
                    std::cout << "(" << a.pts[k] << "," << a.pts[k + 1] << ")";
                }
                std::cout << "\n";
            }
            return 0;
        }
        if (cmd == "scripts") {
            // scripts <big> <entry> - dump the PlayerScriptsList trees as the
            // same tab-separated lines the viewer consumes.
            if (argc < 4) return 2;
            BigArchive big(argv[2]);
            const BigEntry* entry = big.find(argv[3]);
            if (!entry) throw std::runtime_error("entry not found");
            const auto players = parse_scripts(big.read(*entry));
            std::cout << "players=" << players.size() << "\n";
            std::cout << script_lines(players);
            return 0;
        }
        if (cmd == "scriptmap") {
            // scriptmap <extracted.map> - same dump, straight from a loose map
            // entry, so the parser can be diffed against the Python tool.
            if (argc < 3) return 2;
            std::ifstream in(argv[2], std::ios::binary);
            if (!in) throw std::runtime_error(std::string("cannot open ") + argv[2]);
            std::vector<uint8_t> data(
                (std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
            const auto players = parse_scripts(data);
            std::cout << "players=" << players.size() << "\n";
            std::cout << script_lines(players);
            return 0;
        }
        if (cmd == "csf") {
            // csf <file> [filter] - decode a raw or RefPack-packed CSF stream
            if (argc < 3) return 2;
            std::ifstream in(argv[2], std::ios::binary);
            if (!in) throw std::runtime_error(std::string("cannot open ") + argv[2]);
            std::vector<uint8_t> data(
                (std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
            const auto entries = parse_csf(data);
            std::cout << "csf labels=" << entries.size() << "\n";
            const char* filter = argc > 3 ? argv[3] : nullptr;
            for (const auto& e : entries) {
                if (filter && e.label.find(filter) == std::string::npos) continue;
                std::cout << "  " << e.label << " = " << e.text << "\n";
            }
            return 0;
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
        if (cmd == "objectlist") {
            if (argc < 4) return 2;
            BigArchive big(argv[2]);
            const BigEntry* entry = big.find(argv[3]);
            if (!entry) throw std::runtime_error("entry not found");
            const auto objects = parse_objects(big.read(*entry));
            for (const auto& object : objects) {
                std::cout << object.name << "|" << object.x << "|" << object.y << "|"
                          << object.z << "|" << object.angle << '\n';
            }
            return 0;
        }
        if (cmd == "waypoints") {
            if (argc < 4) return 2;
            BigArchive big(argv[2]);
            const BigEntry* entry = big.find(argv[3]);
            if (!entry) throw std::runtime_error("entry not found");
            const auto waypoints = parse_waypoints(big.read(*entry));
            std::cout << "waypoints count=" << waypoints.size() << "\n";
            for (const auto& wp : waypoints) {
                if (wp.name.empty()) continue;
                std::cout << "  " << wp.name << " @" << wp.x << "," << wp.y
                          << " angle=" << wp.angle << '\n';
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
        if (cmd == "pairscan") {
            // pairscan <staticbig> <manifest>
            //
            // Dumps the manifest bytes between the end of the named 48-byte
            // record section and the name table as [u32 type][u32 id] pairs.
            // Goal: find where the PackedImages atlas ids live, so a
            // PackedTextureImage record can be tied to the atlas that stores
            // its pixels.
            if (argc < 4) return 2;
            BigArchive big(argv[2]);
            const BigEntry* entry = big.find(argv[3]);
            if (!entry) throw std::runtime_error("entry not found");
            std::vector<uint8_t> data = big.read(*entry);
            if (is_refpack(data)) data = refpack_decompress(data).data;
            const auto cat = catalog_manifest(data);
            if (!cat.ok) throw std::runtime_error("manifest parse failed: " + cat.error);
            const size_t gap_start = cat.records_end;
            const size_t gap_end = cat.name_base;
            std::cout << "gap " << (gap_end - gap_start) << " bytes at 0x"
                      << std::hex << gap_start << "..0x" << gap_end << std::dec << "\n";
            auto u32at = [&data](size_t off) {
                return static_cast<uint32_t>(data[off]) |
                       (static_cast<uint32_t>(data[off + 1]) << 8) |
                       (static_cast<uint32_t>(data[off + 2]) << 16) |
                       (static_cast<uint32_t>(data[off + 3]) << 24);
            };
            std::map<uint32_t, int> atlas_hits;
            for (const auto& rec : cat.records)
                if (rec.type_hash == 0x21e727dau &&
                    rec.name.rfind("Texture:PackedImages_", 0) == 0)
                    atlas_hits[rec.id_hash] = 0;
            const size_t npairs = (gap_end - gap_start) / 8;
            for (size_t i = 0; i < npairs; ++i) {
                const uint32_t t = u32at(gap_start + i * 8);
                const uint32_t id = u32at(gap_start + i * 8 + 4);
                if (atlas_hits.count(id)) atlas_hits[id] = static_cast<int>(i);
            }
            int found = 0;
            for (const auto& kv : atlas_hits)
                if (kv.second) ++found;
            std::cout << "atlas ids present in gap: " << found << " of "
                      << atlas_hits.size() << "\n";
            // Print a window around the first hit.
            for (const auto& kv : atlas_hits) {
                if (!kv.second) continue;
                const size_t lo = kv.second > 6 ? kv.second - 6 : 0;
                const size_t hi = kv.second + 7 < npairs ? kv.second + 7 : npairs;
                for (size_t i = lo; i < hi; ++i) {
                    const uint32_t t = u32at(gap_start + i * 8);
                    const uint32_t id = u32at(gap_start + i * 8 + 4);
                    std::printf("[%zu] %08x %08x%s\n", i, t, id,
                                i == kv.second ? "  <-- atlas" : "");
                }
                break;
            }
            // Where do the Button image ids sit inside the gap, and what
            // surrounds them? If each image id is followed by the atlas that
            // stores it, this prints the binding directly.
            std::map<uint32_t, const ManifestRecord*> btn;
            for (const auto& rec : cat.records)
                if (rec.type_hash == 0x56626220u &&
                    rec.name.rfind("PackedTextureImage:Button_", 0) == 0)
                    btn[rec.id_hash] = &rec;
            std::vector<uint32_t> types;
            std::map<uint32_t, int> type_counts;
            for (size_t i = 0; i < npairs; ++i) {
                const uint32_t t = u32at(gap_start + i * 8);
                ++type_counts[t];
                if (types.size() < 32 && type_counts.size() <= 32) {}
            }
            std::cout << "pair type histogram (top):" << "\n";
            std::vector<std::pair<int, uint32_t>> hist;
            for (const auto& kv : type_counts) hist.push_back({kv.second, kv.first});
            std::sort(hist.rbegin(), hist.rend());
            for (size_t i = 0; i < hist.size() && i < 12; ++i)
                std::printf("  type %08x x%d\n", hist[i].second, hist[i].first);
            int btn_found = 0;
            for (size_t i = 0; i < npairs && btn_found < 5; ++i) {
                const uint32_t id = u32at(gap_start + i * 8 + 4);
                if (!btn.count(id)) continue;
                ++btn_found;
                std::printf("button %s at pair [%zu]:\n", btn[id]->name.c_str(), i);
                const size_t lo = i > 4 ? i - 4 : 0;
                const size_t hi = i + 9 < npairs ? i + 9 : npairs;
                for (size_t j = lo; j < hi; ++j) {
                    const uint32_t t = u32at(gap_start + j * 8);
                    const uint32_t id2 = u32at(gap_start + j * 8 + 4);
                    std::printf("  [%zu] %08x %08x%s\n", j, t, id2, j == i ? "  <-- this button" : "");
                }
            }
            // Atlas texture id occurrence indices vs Button image id occurrence
            // indices, so the chunk-order interleaving can be compared.
            std::vector<size_t> texpos, imgpos;
            for (size_t i = 0; i < npairs; ++i) {
                const uint32_t t = u32at(gap_start + i * 8);
                const uint32_t id = u32at(gap_start + i * 8 + 4);
                if (t == 0x21e727dau && atlas_hits.count(id)) texpos.push_back(i);
                if (t == 0x56626220u && btn.count(id)) imgpos.push_back(i);
            }
            std::cout << "atlas texture pair count: " << texpos.size()
                      << " first=" << (texpos.empty() ? SIZE_MAX : texpos.front())
                      << " last=" << (texpos.empty() ? SIZE_MAX : texpos.back()) << "\n";
            std::cout << "button image pair count: " << imgpos.size()
                      << " first=" << (imgpos.empty() ? SIZE_MAX : imgpos.front())
                      << " last=" << (imgpos.empty() ? SIZE_MAX : imgpos.back()) << "\n";
            std::cout << "atlas tex positions:";
            for (size_t i = 0; i < texpos.size() && i < 90; ++i) std::printf(" %zu", texpos[i]);
            std::cout << "\nbutton img positions:";
            for (size_t i = 0; i < imgpos.size() && i < 90; ++i) std::printf(" %zu", imgpos[i]);
            std::cout << "\n";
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
            // `manifest <big> <entry> all` dumps every record; the default keeps
            // the summary short.
            const bool print_all = argc > 4;
            for (size_t i = 0; i < cat.records.size() && (print_all || i < 10); ++i) {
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

        if (cmd == "anim") {
            // anim <payload.raw> — dump the W3DAnimation header and block table.
            if (argc < 3) return 2;
            const auto d = read_file(argv[2]);
            auto u32 = [&](size_t o) -> uint32_t {
                if (o + 4 > d.size()) throw std::runtime_error("truncated animation");
                return static_cast<uint32_t>(d[o]) | (static_cast<uint32_t>(d[o + 1]) << 8) |
                       (static_cast<uint32_t>(d[o + 2]) << 16) |
                       (static_cast<uint32_t>(d[o + 3]) << 24);
            };
            if (d.size() < 32) throw std::runtime_error("animation too short");
            const uint32_t version = u32(0);
            const uint32_t unknown4 = u32(4);
            const uint32_t frames = u32(8);
            const uint32_t unknown12 = u32(12);
            const uint32_t animated = u32(16);
            const uint32_t fps = u32(20);
            std::cout << "version=" << version << " u4=" << unknown4 << " frames=" << frames
                      << " u12=" << unknown12 << " animated_bones=" << animated
                      << " u20=" << fps << " size=" << d.size() << "\n";
            if (24 + static_cast<size_t>(animated) * 4 > d.size()) {
                throw std::runtime_error("block table out of range");
            }
            std::vector<uint32_t> blocks(animated);
            for (uint32_t i = 0; i < animated; ++i) blocks[i] = u32(24 + i * 4);
            for (uint32_t i = 0; i < animated; ++i) {
                const uint32_t start = blocks[i];
                const uint32_t end =
                    i + 1 < animated ? blocks[i + 1] : static_cast<uint32_t>(d.size());
                if (start >= end || end > d.size()) {
                    std::cout << "  [" << i << "] bad range " << start << ".." << end << "\n";
                    continue;
                }
                std::cout << "  [" << i << "] @" << start << " .." << end << " (" << (end - start)
                          << "b) tag=0x" << std::hex << u32(start) << std::dec << "\n";
                if (u32(start) == 0x60d8cf69u) {
                    // Verified layout: two (keyCount, dataOffset) pairs, and the
                    // two blobs fill the block exactly - 4-byte keys first, then
                    // 2-byte keys. Keys are raw floats (radians for rotations).
                    const uint32_t f32Count = u32(start + 28);
                    const uint32_t f32Off = u32(start + 32);
                    const uint32_t u16Count = u32(start + 20);
                    const uint32_t u16Off = u32(start + 24);
                    std::cout << "      scalar channel: " << f32Count << " float keys @" << f32Off
                              << " + " << u16Count << " u16 keys @" << u16Off;
                    if (f32Off + f32Count * 4 == end && u16Off + u16Count * 2 == end) {
                        std::cout << "  (fills block exactly)";
                    }
                    std::cout << "\n      keys:";
                    for (uint32_t k = 0; k < 10 && f32Off + (k + 1) * 4 <= end; ++k) {
                        const uint32_t bits = u32(f32Off + k * 4);
                        float value = 0;
                        std::memcpy(&value, &bits, 4);
                        std::cout << ' ' << std::fixed << std::setprecision(3) << value;
                    }
                    std::cout << std::defaultfloat << "\n";
                } else {
                    // The other tag seen so far; its field order is still open, so
                    // dump the header words verbatim.
                    std::cout << "      words:";
                    for (size_t k = 1; k <= 10 && start + (k + 1) * 4 <= end; ++k) {
                        std::cout << ' ' << u32(start + k * 4);
                    }
                    std::cout << "\n";
                }
            }
            return 0;
        }

        if (cmd == "animdec") {
            // animdec <payload.raw> [bone]
            //
            // Adaptive Delta channel decode (tag 0x77f97305), arithmetic lifted
            // from the engine itself. The factory at 0x9b51f0 dispatches on the
            // bits field to vtable 0xc6bce0 (4-bit) or 0xc6bcf4 (8-bit); the
            // 8-bit evaluator 0x9a5810 contains the dequantiser loop at
            // 0x9a0420:
            //
            //     movzx eax, byte ptr [ebx]            ; packet[0] = filter index
            //     movss xmm0, [eax*4 + 0xcb8840]       ; filtertable[index]
            //     mulss xmm0, [esi + 0x14]             ; * Scale
            //     mulss xmm0, xmm1                     ; * 0.0625 ([0xc0a134])
            //     movsx ebp, byte ptr [ebx + eax + 1]  ; signed 8-bit delta
            //     mulss xmm2, xmm0 / addss ...         ; accumulate
            //     add ebx, 0x11                        ; next component: +17 bytes
            //
            // so value += delta * filtertable[idx] * Scale * 0.0625. The 0.0625
            // is the constant that was missing from earlier attempts; without it
            // every track leaves the unit sphere inside one packet.
            if (argc < 3) return 2;
            const auto d = read_file(argv[2]);
            auto u32 = [&](size_t o) -> uint32_t {
                if (o + 4 > d.size()) throw std::runtime_error("truncated animation");
                return static_cast<uint32_t>(d[o]) | (static_cast<uint32_t>(d[o + 1]) << 8) |
                       (static_cast<uint32_t>(d[o + 2]) << 16) |
                       (static_cast<uint32_t>(d[o + 3]) << 24);
            };
            auto f32 = [&](size_t o) -> float {
                const uint32_t bits = u32(o);
                float v = 0;
                std::memcpy(&v, &bits, 4);
                return v;
            };
            // 256 entries: 0..15 are powers of ten, 16..255 fall off as
            // 1 - sin(90 * i / 240). Generated lazily by 0x99bda0 into the
            // global table at 0xcb8840, which is exactly what the dequantiser
            // at 0x9a0426 reads.
            std::vector<float> table(256);
            {
                const float decade[16] = {1e-8f, 1e-7f, 1e-6f, 1e-5f, 1e-4f, 1e-3f,
                                          1e-2f, 1e-1f, 1e0f,  1e1f,  1e2f,  1e3f,
                                          1e4f,  1e5f,  1e6f,  1e7f};
                for (int i = 0; i < 16; ++i) table[i] = decade[i];
                const double kPi = 3.14159265358979323846;
                for (int i = 0; i < 240; ++i) {
                    const double ratio = static_cast<double>(i) / 240.0;
                    table[16 + i] = static_cast<float>(1.0 - std::sin(0.5 * kPi * ratio));
                }
            }
            const uint32_t frames = u32(8);
            const uint32_t animated = u32(16);
            const int want = argc > 3 ? std::atoi(argv[3]) : -1;
            for (uint32_t i = 0; i < animated; ++i) {
                const uint32_t start = u32(24 + i * 4);
                if (u32(start) != 0x77f97305u) continue;
                const uint32_t bone = u32(start + 16);
                const float scale = f32(start + 20);
                const uint32_t baseOff = u32(start + 28);
                const uint32_t streamBytes = u32(start + 36);
                const uint32_t streamOff = u32(start + 40);
                if (want >= 0 && static_cast<int>(bone) != want) continue;
                if (streamOff + streamBytes > d.size() || baseOff + 16 > d.size()) {
                    std::cout << "  bone " << bone << " out of range\n";
                    continue;
                }
                float acc[4];
                for (int c = 0; c < 4; ++c) acc[c] = f32(baseOff + c * 4);
                const uint32_t packets = streamBytes / 68;
                std::cout << "bone=" << bone << " frames=" << frames << " scale=" << scale
                          << " packets=" << packets << " base=(" << acc[0] << ',' << acc[1] << ','
                          << acc[2] << ',' << acc[3] << ")\n";
                for (uint32_t p = 0; p < packets; ++p) {
                    std::cout << "  packet " << p << " idx=";
                    for (int c = 0; c < 4; ++c) {
                        std::cout << static_cast<int>(d[streamOff + p * 68 + c * 17]) << ' ';
                    }
                    std::cout << "\n";
                    for (uint32_t k = 0; k < 16; ++k) {
                        for (int c = 0; c < 4; ++c) {
                            const size_t off = streamOff + p * 68 + c * 17 + 1 + k;
                            const int8_t delta = static_cast<int8_t>(d[off]);
                            const int idx = d[streamOff + p * 68 + c * 17];
                            acc[c] += static_cast<float>(delta) * table[idx] * scale * 0.0625f;
                        }
                        const uint32_t f = p * 16 + k;
                        if (f >= frames) break;
                        const float n = std::sqrt(acc[0] * acc[0] + acc[1] * acc[1] +
                                                  acc[2] * acc[2] + acc[3] * acc[3]);
                        std::cout << "    f" << std::setw(2) << f << "  " << std::fixed
                                  << std::setprecision(4) << acc[0] << ' ' << acc[1] << ' '
                                  << acc[2] << ' ' << acc[3] << "  |q|=" << n << "\n";
                    }
                }
                std::cout << std::defaultfloat;
            }
            return 0;
        }

        if (cmd == "animtrans") {
            // animtrans <anim.raw> [frame ...] -- dump the compact (VectorLen<4)
            // tracks with their raw block header so the axis assignment can be
            // inferred. The normal anim decoder pads a scalar track to four
            // floats; here we print the original scalar component.
            if (argc < 3) return 2;
            const auto anim = ra3::load_animation(argv[2]);
            if (!anim.ok) throw std::runtime_error("animation parse failed: " + anim.error);
            const auto payload = read_file(argv[2]);
            auto rd32u = [&](size_t off) -> uint32_t {
                if (off + 4 > payload.size()) return 0;
                const uint8_t* p = payload.data() + off;
                return static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8) |
                       (static_cast<uint32_t>(p[2]) << 16) | (static_cast<uint32_t>(p[3]) << 24);
            };
            auto rdf32u = [&](size_t off) -> float {
                const uint32_t bits = rd32u(off);
                float value = 0.0f;
                std::memcpy(&value, &bits, sizeof(value));
                return value;
            };
            std::vector<size_t> frames;
            for (int i = 3; i < argc; ++i) frames.push_back(static_cast<size_t>(std::atoi(argv[i])));
            if (frames.empty()) { frames.push_back(0); frames.push_back(anim.frames / 2); }
            std::cout << std::fixed << std::setprecision(5);
            for (size_t i = 0; i < anim.channels.size(); ++i) {
                const auto& ch = anim.channels[i];
                if (ch.components == 4) continue;
                size_t start = 0;
                for (uint32_t b = 0; b < rd32u(16); ++b) {
                    const size_t s = rd32u(24 + b * 4);
                    if (s + 60 <= payload.size() && rd32u(s) == 0x77f97305u &&
                        rd32u(s + 16) == ch.pivot &&
                        std::fabs(rdf32u(s + 20) - ch.scale) < 1e-7f) {
                        start = s;
                        break;
                    }
                }
                std::cout << "ch" << i << " pivot=" << ch.pivot << " comps=" << ch.components
                          << " axis=" << ch.axis << " bits=" << ch.bits << " scale=" << ch.scale
                          << " hdr=[";
                for (int k = 0; k < 15; ++k)
                    std::cout << (k ? "," : "") << rd32u(start + static_cast<size_t>(k) * 4);
                std::cout << "] base0=" << ch.initial[0] << " bytes=" << ch.stream.size()
                          << " vals=";
                const auto track = ra3::decode_channel(ch);
                for (size_t f : frames) {
                    const size_t at = f * 4;
                    std::cout << ' f' << f << '=' << (at < track.size() ? track[at] : 0.0f);
                }
                std::cout << "\n";
            }
            return 0;
        }

        if (cmd == "skinmesh") {
            // skinmesh <mesh.raw> <hierarchy.raw> [out.obj]
            if (argc < 4) return 2;
            auto mesh = ra3::parse_w3d_mesh(read_file(argv[2]));
            if (!mesh.ok) throw std::runtime_error("mesh parse failed: " + mesh.error);
            const auto hierarchy = parse_w3d_hierarchy(read_file(argv[3]));
            if (!hierarchy.ok) throw std::runtime_error("hierarchy parse failed: " + hierarchy.error);
            std::cout << "bones=" << hierarchy.bones.size()
                      << " skins=" << mesh.skins.size()
                      << " remap=" << mesh.bone_remap.size()
                      << " raw_bbox=(" << mesh.data_min[0] << ',' << mesh.data_min[1] << ','
                      << mesh.data_min[2] << ")..(" << mesh.data_max[0] << ',' << mesh.data_max[1]
                      << ',' << mesh.data_max[2] << ")\n";
            const size_t moved = ra3::bake_rest_pose(hierarchy, mesh);
            std::cout << std::fixed << std::setprecision(3)
                      << "baked=" << moved << " of " << mesh.vertices.size()
                      << " rest_bbox=(" << mesh.data_min[0] << ',' << mesh.data_min[1] << ','
                      << mesh.data_min[2] << ")..(" << mesh.data_max[0] << ',' << mesh.data_max[1]
                      << ',' << mesh.data_max[2] << ")\n";
            std::cout << "header_bbox=(" << mesh.bbox_min[0] << ',' << mesh.bbox_min[1] << ','
                      << mesh.bbox_min[2] << ")..(" << mesh.bbox_max[0] << ',' << mesh.bbox_max[1]
                      << ',' << mesh.bbox_max[2] << ")\n";
            if (argc > 4) {
                std::cout << (ra3::write_obj(mesh, argv[4], "") ? "wrote " : "failed ")
                          << argv[4] << "\n";
            }
            return 0;
        }

        if (cmd == "animplay") {
            // animplay <mesh.raw> <hierarchy.raw> <anim.raw> <outprefix> [frame...]
            //
            // Skins the mesh at the requested frames using the quaternion
            // tracks from the animation record, and writes one OBJ per frame.
            // Vertices are restored from a pristine copy every time, because
            // bake_pose rewrites them in place.
            if (argc < 6) return 2;
            auto mesh = ra3::parse_w3d_mesh(read_file(argv[2]));
            if (!mesh.ok) throw std::runtime_error("mesh parse failed: " + mesh.error);
            const auto hierarchy = parse_w3d_hierarchy(read_file(argv[3]));
            if (!hierarchy.ok) throw std::runtime_error("hierarchy parse failed: " + hierarchy.error);
            const auto anim = ra3::load_animation(argv[4]);
            if (!anim.ok) throw std::runtime_error("animation parse failed: " + anim.error);

            std::cout << "anim frames=" << anim.frames << " fps=" << anim.fps
                      << " channels=" << anim.channels.size()
                      << " bones=" << hierarchy.bones.size() << "\n";
            for (const auto& channel : anim.channels) {
                std::cout << "  channel pivot=" << channel.pivot << " frames=" << channel.frames
                          << " scale=" << channel.scale << " bytes=" << channel.stream.size()
                          << " bits=" << channel.bits << " comps=" << channel.components
                          << " base=(" << channel.initial[0] << ',' << channel.initial[1] << ','
                          << channel.initial[2] << ',' << channel.initial[3] << ")";
                if (channel.pivot >= hierarchy.bones.size()) std::cout << "  (no such bone)";
                std::cout << "\n";
            }

            const std::vector<ra3::W3dVertex> pristine = mesh.vertices;
            ra3::TranslationMode trans_mode = ra3::TranslationMode::Ignore;
            std::vector<size_t> frames;
            for (int i = 6; i < argc; ++i) {
                const std::string arg = argv[i];
                if (arg.rfind("trans=", 0) == 0) {
                    const int value = std::atoi(arg.c_str() + 6);
                    trans_mode = value == 1 ? ra3::TranslationMode::AddToPivot
                               : value == 2 ? ra3::TranslationMode::ReplacePivot
                               : value == 3 ? ra3::TranslationMode::ParentSpace
                               : value == 4 ? ra3::TranslationMode::OpenSage
                                            : ra3::TranslationMode::Ignore;
                } else {
                    frames.push_back(static_cast<size_t>(std::atoi(argv[i])));
                }
            }
            if (frames.empty()) {
                frames.push_back(0);
                frames.push_back(anim.frames / 2);
                frames.push_back(anim.frames ? anim.frames - 1 : 0);
            }

            for (size_t frame : frames) {
                std::vector<std::array<float, 4>> delta(hierarchy.bones.size(), {0, 0, 0, 1});
                std::vector<std::array<float, 3>> offset(hierarchy.bones.size(), {0, 0, 0});
                size_t driven = 0;
                for (const auto& channel : anim.channels) {
                    if (channel.pivot >= hierarchy.bones.size()) continue;
                    const std::vector<float> track = ra3::decode_channel(channel);
                    const size_t at = frame * 4;
                    if (at + 3 >= track.size()) continue;
                    if (channel.components == 4) {
                        delta[channel.pivot] = {track[at], track[at + 1], track[at + 2], track[at + 3]};
                    } else if (channel.axis < 3) {
                        offset[channel.pivot][channel.axis] = track[at];
                    }
                    ++driven;
                }

                std::vector<float> world;
                if (!ra3::animated_world_ex(hierarchy, delta, offset, trans_mode, world)) {
                    throw std::runtime_error("animated_world failed");
                }
                mesh.vertices = pristine;
                const size_t moved = ra3::bake_pose(hierarchy, mesh, world);
                std::ostringstream path;
                path << argv[5] << std::setw(2) << std::setfill('0') << frame << ".obj";
                const bool wrote = ra3::write_obj(mesh, path.str(), "");
                std::cout << std::fixed << std::setprecision(2) << "frame " << frame
                          << " driven=" << driven << " baked=" << moved << " bbox=("
                          << mesh.data_min[0] << ',' << mesh.data_min[1] << ',' << mesh.data_min[2]
                          << ")..(" << mesh.data_max[0] << ',' << mesh.data_max[1] << ','
                          << mesh.data_max[2] << ") " << (wrote ? "wrote " : "failed ")
                          << path.str() << "\n";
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

        if (cmd == "byid") {
            // byid <staticbig> <manifest> <hexhash> - every record whose id_hash
            // matches (used to resolve PackedTextureImage container refs to the
            // atlas Texture record).
            if (argc < 5) return 2;
            BigArchive sbig(argv[2]);
            const BigEntry* man_entry = sbig.find(argv[3]);
            if (!man_entry) throw std::runtime_error("stream entry not found");
            std::vector<uint8_t> man = sbig.read(*man_entry);
            if (is_refpack(man)) man = refpack_decompress(man).data;
            const auto cat = catalog_manifest(man);
            if (!cat.ok) throw std::runtime_error("manifest parse failed: " + cat.error);
            const uint32_t want = static_cast<uint32_t>(std::strtoul(argv[4], nullptr, 16));
            int hits = 0;
            for (const auto& rec : cat.records) {
                if (rec.id_hash != want) continue;
                ++hits;
                const char* kind = "?";
                if (rec.type_hash == 0xc2b1a262u) kind = "mesh";
                else if (rec.type_hash == 0x21e727dau) kind = "tex";
                else if (rec.type_hash == 0x61d7ea40u) kind = "hier";
                else if (rec.type_hash == 0x2448ae30u) kind = "anim";
                else if (rec.type_hash == 0x56626220u) kind = "img";
                std::printf("%-4s %9u id=%08x cont=%08x  %s\n", kind, rec.size,
                            rec.id_hash, rec.container_hash, rec.name.c_str());
            }
            std::cout << "hits=" << hits << std::endl;
            return 0;
        }

        if (cmd == "findrec") {
            // findrec <staticbig> <manifest> <substr> - name + type + size for
            // every record whose name contains the substring. Character art is
            // split across several W3DMesh records per unit (body, weapon,
            // newskin variant) and only the pair that shares a UV layout looks
            // right, so the full list matters.
            if (argc < 5) return 2;
            BigArchive sbig(argv[2]);
            const BigEntry* man_entry = sbig.find(argv[3]);
            if (!man_entry) throw std::runtime_error("stream entry not found");
            std::vector<uint8_t> man = sbig.read(*man_entry);
            if (is_refpack(man)) man = refpack_decompress(man).data;
            const auto cat = catalog_manifest(man);
            if (!cat.ok) throw std::runtime_error("manifest parse failed: " + cat.error);
            const std::string needle = lower(argv[4]);
            for (const auto& rec : cat.records) {
                if (lower(rec.name).find(needle) == std::string::npos) continue;
                const char* kind = "?";
                if (rec.type_hash == 0xc2b1a262u) kind = "mesh";
                else if (rec.type_hash == 0x21e727dau) kind = "tex";
                else if (rec.type_hash == 0x61d7ea40u) kind = "hier";
                else if (rec.type_hash == 0x2448ae30u) kind = "anim";
                else if (rec.type_hash == 0x56626220u) kind = "img";
                std::printf("%-4s %9u  id=%08x cont=%08x data=%08x  %s\n", kind, rec.size,
                            rec.id_hash, rec.container_hash, rec.data_hash, rec.name.c_str());
            }
            return 0;
        }

        if (cmd == "texlist") {
            // texlist <staticbig> <manifest> <bin> <substr>
            //
            // Lists every Texture record whose name contains the substring, with
            // the decoded size and the mean colour of the top mip. This is how
            // the pack builder's stem guess gets checked: a unit body and its
            // weapon both answer to the same prefix, and picking the wrong one
            // paints the whole model in the weapon's grey atlas.
            if (argc < 6) return 2;
            BigArchive sbig(argv[2]);
            const BigEntry* man_entry = sbig.find(argv[3]);
            const BigEntry* bin_entry = sbig.find(argv[4]);
            if (!man_entry || !bin_entry) throw std::runtime_error("stream entry not found");
            std::vector<uint8_t> man = sbig.read(*man_entry);
            if (is_refpack(man)) man = refpack_decompress(man).data;
            std::vector<uint8_t> bin = sbig.read(*bin_entry);
            if (is_refpack(bin)) bin = refpack_decompress(bin).data;
            const auto cat = catalog_manifest(man);
            if (!cat.ok) throw std::runtime_error("manifest parse failed: " + cat.error);
            const std::string needle = lower(argv[5]);
            uint64_t cur = 4;
            int hits = 0;
            for (const auto& rec : cat.records) {
                const uint64_t start = cur;
                cur += rec.size;
                if (rec.type_hash != 0x21e727dau) continue;
                if (lower(rec.name).find(needle) == std::string::npos) continue;
                ++hits;
                std::vector<uint8_t> payload(bin.begin() + start, bin.begin() + start + rec.size);
                const auto img = ra3::decode_dds(payload);
                if (!img.ok) {
                    std::cout << rec.name << " (dds failed: " << img.error << ")\n";
                    continue;
                }
                double r = 0, g = 0, b = 0;
                size_t n = 0;
                for (size_t i = 0; i + 3 < img.rgba.size(); i += 4 * 37) {
                    r += img.rgba[i];
                    g += img.rgba[i + 1];
                    b += img.rgba[i + 2];
                    ++n;
                }
                if (n == 0) n = 1;
                std::printf("%-52s %4ux%-4u %-4s mean %5.1f %5.1f %5.1f\n", rec.name.c_str(),
                            img.width, img.height, img.format.c_str(), r / n, g / n, b / n);
            }
            std::cout << "hits=" << hits << std::endl;
            return 0;
        }

        if (cmd == "icons") {
            // icons <staticbig> <manifest> <bin> [prefix] [outprefix]
            //
            // Dumps every PackedTextureImage record (default prefix
            // "PackedTextureImage:Button_") as: name + raw 36-byte descriptor
            // fields + decoded RGBA CRC. When [outprefix] is given, also writes
            // every 256x256 PackedImages_* atlas as <outprefix>_<NNN>.ppm so the
            // atlas a descriptor points at can be matched by eye / pixel diff.
            // The descriptor layout below was verified by comparing crops:
            //   [0]=0  [1]=1  [2]=w  [3]=h  [4]=x  [5]=y  [6]=atlasW  [7]=atlasH  [8]=0
            //   but WarFactory and PowerPlant share (x,y), so the atlas id is
            //   somewhere else — this dump exists to find it.
            std::string prefix = argc > 5 ? argv[5] : "PackedTextureImage:Button_";
            const char* outprefix = argc > 6 ? argv[6] : nullptr;
            BigArchive sbig(argv[2]);
            const BigEntry* man_entry = sbig.find(argv[3]);
            const BigEntry* bin_entry = sbig.find(argv[4]);
            if (!man_entry || !bin_entry) throw std::runtime_error("stream entry not found");
            std::vector<uint8_t> man = sbig.read(*man_entry);
            if (is_refpack(man)) man = refpack_decompress(man).data;
            std::vector<uint8_t> bin = sbig.read(*bin_entry);
            if (is_refpack(bin)) bin = refpack_decompress(bin).data;
            const auto cat = catalog_manifest(man);
            if (!cat.ok) throw std::runtime_error("manifest parse failed: " + cat.error);
            uint64_t cur = 4;
            int imgs = 0, texs = 0;
            for (const auto& rec : cat.records) {
                const uint64_t start = cur;
                cur += rec.size;
                if (rec.type_hash == 0x21e727dau && outprefix &&
                    rec.name.rfind("Texture:PackedImages_", 0) == 0) {
                    std::vector<uint8_t> payload(bin.begin() + start,
                                                 bin.begin() + start + rec.size);
                    const auto img = ra3::decode_dds(payload);
                    if (img.ok) {
                        char path[512];
                        std::snprintf(path, sizeof(path), "%s_%s.ppm", outprefix,
                                      rec.name.c_str() + strlen("Texture:PackedImages_"));
                        FILE* f = std::fopen(path, "wb");
                        if (f) {
                            std::fprintf(f, "P6\n%u %u\n255\n", img.width, img.height);
                            for (size_t i = 0; i + 3 < img.rgba.size(); i += 4)
                                std::fwrite(&img.rgba[i], 1, 3, f);
                            std::fclose(f);
                            ++texs;
                        }
                    }
                    continue;
                }
                if (rec.type_hash != 0x56626220u) continue;
                if (rec.name.find(prefix) != 0) continue;
                std::vector<uint8_t> d(bin.begin() + start, bin.begin() + start + rec.size);
                char buf[256];
                int n = 0;
                for (size_t i = 0; i < d.size() && n < 250; ++i)
                    n += std::snprintf(buf + n, sizeof(buf) - n, "%02x", d[i]);
                std::printf("%-60s %s\n", rec.name.c_str(), buf);
                ++imgs;
            }
            std::cout << "images=" << imgs << " atlases=" << texs << std::endl;
            return 0;
        }

        if (cmd == "texmatch") {
            // texmatch <staticbig> <manifest> <bin> <mesh.dump> [topN]
            //
            // Ranks every Texture record by how much of THIS mesh's surface
            // lands on opaque texels. The pack builder pairs mesh and texture by
            // name, and for characters that guess is wrong: the Soviet anti
            // vehicle infantry ends up wearing a 128x128 sheet whose white parts
            // cover only a quarter of the UV space, so four fifths of its faces
            // sample the empty black half and the soldier renders in stripes.
            // The right sheet is the one this metric likes.
            if (argc < 6) return 2;
            const int top_n = argc > 6 ? std::atoi(argv[6]) : 8;
            {
                std::ifstream mf(argv[5], std::ios::binary);
                if (!mf) throw std::runtime_error("cannot open mesh dump");
                std::vector<uint8_t> payload((std::istreambuf_iterator<char>(mf)),
                                             std::istreambuf_iterator<char>());
                const ra3::W3dMesh mesh = ra3::parse_w3d_mesh(payload);
                if (!mesh.ok) throw std::runtime_error("mesh parse failed: " + mesh.error);
                std::printf("mesh verts=%u tris=%u decl=%s\n",
                            static_cast<unsigned>(mesh.vertex_count),
                            static_cast<unsigned>(mesh.triangle_count), mesh.declaration.c_str());

                BigArchive sbig(argv[2]);
                const BigEntry* man_entry = sbig.find(argv[3]);
                const BigEntry* bin_entry = sbig.find(argv[4]);
                if (!man_entry || !bin_entry) throw std::runtime_error("stream entry not found");
                std::vector<uint8_t> man = sbig.read(*man_entry);
                if (is_refpack(man)) man = refpack_decompress(man).data;
                std::vector<uint8_t> bin = sbig.read(*bin_entry);
                if (is_refpack(bin)) bin = refpack_decompress(bin).data;
                const auto cat = catalog_manifest(man);
                if (!cat.ok) throw std::runtime_error("manifest parse failed: " + cat.error);

                struct Score {
                    double score;
                    std::string name;
                    uint32_t w, h;
                    double inside, outside;
                };
                // Rasterise the UV layout once: which cells of a 96x96 grid the
                // mesh actually covers. Coverage alone cannot identify a sheet
                // (any sheet with a seam scores about its own opaque ratio), but
                // correlation can: on the right sheet the covered cells are
                // opaque and the gutters between islands are empty.
                constexpr int GRID = 96;
                std::vector<uint8_t> covered(GRID * GRID, 0);
                for (size_t t = 0; t + 2 < mesh.indices.size(); t += 3) {
                    const uint32_t ia = mesh.indices[t], ib = mesh.indices[t + 1],
                                   ic = mesh.indices[t + 2];
                    if (ia >= mesh.vertices.size() || ib >= mesh.vertices.size() ||
                        ic >= mesh.vertices.size()) {
                        continue;
                    }
                    const double ux[3] = {mesh.vertices[ia].u * (GRID - 1),
                                          mesh.vertices[ib].u * (GRID - 1),
                                          mesh.vertices[ic].u * (GRID - 1)};
                    const double vy[3] = {(1.0 - mesh.vertices[ia].v) * (GRID - 1),
                                          (1.0 - mesh.vertices[ib].v) * (GRID - 1),
                                          (1.0 - mesh.vertices[ic].v) * (GRID - 1)};
                    const double den = (vy[1] - vy[2]) * (ux[0] - ux[2]) +
                                       (ux[2] - ux[1]) * (vy[0] - vy[2]);
                    if (std::fabs(den) < 1e-9) continue;
                    const int x0 = static_cast<int>(std::floor(std::min({ux[0], ux[1], ux[2]})));
                    const int x1 = static_cast<int>(std::ceil(std::max({ux[0], ux[1], ux[2]})));
                    const int y0 = static_cast<int>(std::floor(std::min({vy[0], vy[1], vy[2]})));
                    const int y1 = static_cast<int>(std::ceil(std::max({vy[0], vy[1], vy[2]})));
                    for (int y = std::max(0, y0); y <= std::min(GRID - 1, y1); ++y) {
                        for (int x = std::max(0, x0); x <= std::min(GRID - 1, x1); ++x) {
                            const double w0 = ((vy[1] - vy[2]) * (x - ux[2]) +
                                               (ux[2] - ux[1]) * (y - vy[2])) / den;
                            const double w1 = ((vy[2] - vy[0]) * (x - ux[2]) +
                                               (ux[0] - ux[2]) * (y - vy[2])) / den;
                            const double w2 = 1.0 - w0 - w1;
                            if (w0 >= -0.02 && w1 >= -0.02 && w2 >= -0.02) {
                                covered[y * GRID + x] = 1;
                            }
                        }
                    }
                }
                std::vector<Score> scores;
                uint64_t cur = 4;
                for (const auto& rec : cat.records) {
                    const uint64_t start = cur;
                    cur += rec.size;
                    if (rec.type_hash != 0x21e727dau) continue;
                    const std::string n = lower(rec.name);
                    if (n.find("_nrm") != std::string::npos || n.find("_spm") != std::string::npos ||
                        n.find("_srm") != std::string::npos) {
                        continue;
                    }
                    if (rec.size > 8u * 1024 * 1024) continue;
                    std::vector<uint8_t> blob(bin.begin() + start, bin.begin() + start + rec.size);
                    const auto img = ra3::decode_dds(blob);
                    if (!img.ok || img.width == 0) continue;
                    size_t in_hit = 0, in_tot = 0, out_hit = 0, out_tot = 0;
                    for (int y = 0; y < GRID; ++y) {
                        for (int x = 0; x < GRID; ++x) {
                            const uint32_t tx = static_cast<uint32_t>(
                                    (x + 0.5) / GRID * img.width);
                            const uint32_t ty = static_cast<uint32_t>(
                                    (y + 0.5) / GRID * img.height);
                            const size_t o = (static_cast<size_t>(ty) * img.width + tx) * 4;
                            const bool opaque = o + 3 < img.rgba.size() && img.rgba[o + 3] > 8;
                            if (covered[y * GRID + x]) {
                                in_tot += 1;
                                if (opaque) in_hit += 1;
                            } else {
                                out_tot += 1;
                                if (opaque) out_hit += 1;
                            }
                        }
                    }
                    if (in_tot == 0 || out_tot == 0) continue;
                    const double pin = static_cast<double>(in_hit) / in_tot;
                    const double pout = static_cast<double>(out_hit) / out_tot;
                    scores.push_back({pin - pout, rec.name, img.width, img.height, pin, pout});
                }
                std::sort(scores.begin(), scores.end(),
                          [](const Score& a, const Score& b) { return a.score > b.score; });
                for (int i = 0; i < top_n && i < static_cast<int>(scores.size()); ++i) {
                    std::printf("%+6.3f  in %5.1f%%  out %5.1f%%  %4ux%-4u  %s\n",
                                scores[i].score, scores[i].inside * 100.0,
                                scores[i].outside * 100.0, scores[i].w, scores[i].h,
                                scores[i].name.c_str());
                }
                std::printf("candidates=%zu\n", scores.size());
            }
            return 0;
        }

        if (cmd == "modelpack") {
            // modelpack <staticbig[;fallback...]> <manifest> <bin> <mapbig> <mapentry> <out.pak>
            if (argc < 8) return 2;
            // argv[2] may list several asset stores separated by ';'. The
            // shipping StaticStream.big is authoritative for everything it
            // carries, but a handful of meshes were only ever cut into the
            // WorldBuilder store (WBStatic_12.big) - the Tesla coil being the
            // loudest case: the retail archive ships its sheet, its collision
            // box and its skeleton, and never its W3D mesh, so the type used to
            // fall through to "no model, refunded". A fallback store only
            // contributes records the first store does not already have, so it
            // can add art but never shadow it.
            std::vector<uint8_t> bin;
            ManifestCatalog cat;
            {
                std::vector<std::string> stores;
                for (size_t at = 0; at <= std::string(argv[2]).size();) {
                    const std::string all = argv[2];
                    const size_t sep = all.find(';', at);
                    const size_t end = sep == std::string::npos ? all.size() : sep;
                    if (end > at) stores.push_back(all.substr(at, end - at));
                    if (sep == std::string::npos) break;
                    at = sep + 1;
                }
                std::set<std::string> known;
                for (size_t si = 0; si < stores.size(); ++si) {
                    BigArchive store(stores[si]);
                    const BigEntry* man_entry = store.find(argv[3]);
                    const BigEntry* bin_entry = store.find(argv[4]);
                    if (!man_entry || !bin_entry) throw std::runtime_error("stream entry not found");
                    std::vector<uint8_t> man = store.read(*man_entry);
                    if (is_refpack(man)) man = refpack_decompress(man).data;
                    std::vector<uint8_t> sbin = store.read(*bin_entry);
                    // static.bin uses the wide 90 FB RefPack header, so the
                    // record offsets only line up after decompression.
                    if (is_refpack(sbin)) sbin = refpack_decompress(sbin).data;
                    const ManifestCatalog scat = catalog_manifest(man);
                    if (!scat.ok) throw std::runtime_error("manifest parse failed: " + scat.error);
                    if (si == 0) {
                        cat = scat;
                        bin = sbin;
                        uint64_t body = 4;
                        for (const auto& r : cat.records) body += r.size;
                        // The shipping bin ends with an 8-byte trailer; drop it
                        // so appended records land exactly where the cumulative
                        // offsets expect them.
                        if (bin.size() > body) bin.resize(static_cast<size_t>(body));
                        for (const auto& r : cat.records) known.insert(lower(r.name));
                        continue;
                    }
                    uint64_t at = 4;
                    size_t added = 0;
                    for (const auto& r : scat.records) {
                        const std::string key = lower(r.name);
                        if (!known.count(key) && at + r.size <= sbin.size()) {
                            bin.insert(bin.end(), sbin.begin() + at, sbin.begin() + at + r.size);
                            cat.records.push_back(r);
                            known.insert(key);
                            ++added;
                        }
                        at += r.size;
                    }
                    std::cout << "fallback " << stores[si] << ": +" << added
                              << " records" << std::endl;
                }
            }

            std::vector<uint64_t> offsets(cat.records.size(), 0);
            {
                uint64_t cur = 4;
                for (size_t i = 0; i < cat.records.size(); ++i) {
                    offsets[i] = cur;
                    cur += cat.records[i].size;
                }
            }
            // Stem -> record index. Object type names reach the art through the
            // AB/SB/JB (buildings) and AU/SU/JU (units) faction prefixes.
            std::map<std::string, size_t> mesh_by_stem, tex_by_stem, hier_by_name, anim_by_name;
            // Every record of a stem, in manifest order, keyed by stem and by
            // its sub-object name (`sbbarracks_scaffold` -> NEWSKIN, NEWSKIN_WALL,
            // ADDITIONAL). The construction assets pick parts from here.
            std::map<std::string, std::vector<std::pair<std::string, size_t>>> mesh_parts;
            for (size_t i = 0; i < cat.records.size(); ++i) {
                const auto& rec = cat.records[i];
                if (rec.type_hash == 0xc2b1a262u) {
                    const std::string& n = rec.name;
                    if (n.size() < 9 || n.compare(0, 8, "W3DMesh:") != 0) continue;
                    const std::string body = n.substr(8);
                    const size_t dot = body.find('.');
                    const std::string part = dot == std::string::npos ? std::string() : body.substr(dot + 1);
                    const std::string stem = lower(dot == std::string::npos ? body : body.substr(0, dot));
                    mesh_parts[stem].push_back({lower(part), i});
                } else if (rec.type_hash == 0x21e727dau) {
                    const std::string& n = rec.name;
                    if (n.size() < 9 || n.compare(0, 8, "Texture:") != 0) continue;
                    tex_by_stem[lower(n.substr(8))] = i;
                } else if (rec.type_hash == 0x61d7ea40u) {
                    const std::string& n = rec.name;
                    if (n.size() < 14 || n.compare(0, 13, "W3DHierarchy:") != 0) continue;
                    hier_by_name[lower(n.substr(13))] = i;
                } else if (rec.type_hash == 0x2448ae30u) {
                    const std::string& n = rec.name;
                    if (n.size() < 14 || n.compare(0, 13, "W3DAnimation:") != 0) continue;
                    anim_by_name[lower(n.substr(13))] = i;
                }
            }

            // A stem is a container, not a mesh: its records are the body plus
            // everything hanging off it (treads, wing panels, gun barrels, the
            // odd light bulb). Picking the body used to mean "the first record,
            // unless one is literally called NEWSKIN", which quietly packed a
            // light gizmo as the vehicle for any stem whose list happened to
            // start with FX_LIGHTS: the Soviet scout vehicle drew as a 2 KB
            // bulb, the Tesla trooper wore a commando's body, the anti-structure
            // ship turned into its own shield, and every construction scaffold
            // became a single flag pole. Rank the candidates instead.
            //
            // Noise is matched per underscore-separated token, never as a bare
            // substring: "light" has to catch `light01` and `fx_lights` without
            // eating `japanlighttransportvehicle02`, which is a real body.
            auto part_tokens = [](const std::string& part) {
                std::vector<std::string> out;
                size_t at = 0;
                while (at <= part.size()) {
                    size_t sep = part.find('_', at);
                    if (sep == std::string::npos) sep = part.size();
                    if (sep > at) out.push_back(part.substr(at, sep - at));
                    at = sep + 1;
                }
                return out;
            };
            auto starts_with = [](const std::string& s, const char* head) {
                const std::string h(head);
                return s.size() >= h.size() && s.compare(0, h.size(), h) == 0;
            };
            auto part_is_noise = [&](const std::string& part) {
                for (const std::string& t : part_tokens(part)) {
                    if (t == "fx" || starts_with(t, "fx") || starts_with(t, "glow") ||
                        starts_with(t, "decal") || starts_with(t, "flare") ||
                        starts_with(t, "volume") || starts_with(t, "shadow") ||
                        t == "lights" || t == "light" || t == "gib" || t == "hint" ||
                        t == "additivefx" || t == "col") {
                        return true;
                    }
                }
                // `foo_col` is the collision shell the map never draws.
                return part.size() > 4 && part.compare(part.size() - 4, 4, "_col") == 0;
            };
            // Attachment names that belong on the body rather than replacing it.
            // A stem can also hold two alternative bodies (the Soviet heavy anti
            // vehicle infantry ships both a commando and a tesla trooper); those
            // never match a module word, so only the ranked body is drawn.
            auto part_is_module = [&](const std::string& part) {
                static const char* kWords[] = {
                        "tread", "track", "chassis", "arm", "wing", "wheel", "prop", "rotar",
                        "rotor", "turret", "barrel", "gun", "cannon", "roof", "cabin",
                        "cockpit", "deck", "hull", "shield", "bib", "container", "cargo",
                        "crane", "claw", "hook", "pipe", "engine", "door", "hatch", "antenna",
                        "dish", "cylinder", "object", "plane", "pad", "fence", "glass",
                        "window", "frame", "leg", "tail", "fin", "rudder", "nozzle",
                        "exhaust", "drum", "treads"};
                for (const std::string& t : part_tokens(part)) {
                    for (const char* w : kWords) {
                        if (t == w) return true;
                    }
                }
                return false;
            };
            auto body_record = [&](const std::string& stem) -> int {
                auto it = mesh_parts.find(stem);
                if (it == mesh_parts.end()) return -1;
                for (const auto& part : it->second) {
                    if (part.first == "newskin") return static_cast<int>(part.second);
                }
                int best = -1;
                uint32_t best_size = 0;
                for (const auto& part : it->second) {
                    if (part_is_noise(part.first)) continue;
                    const uint32_t size = cat.records[part.second].size;
                    if (best < 0 || size > best_size) {
                        best = static_cast<int>(part.second);
                        best_size = size;
                    }
                }
                // A stem of FX parts only (rocket trails, muzzle flashes) has no
                // body; leave it unresolved so the object stays untouched.
                return best;
            };
            for (const auto& kv : mesh_parts) {
                const int body = body_record(kv.first);
                if (body >= 0) mesh_by_stem[kv.first] = static_cast<size_t>(body);
            }
            // Everything the body does not cover and a module word claims, capped
            // well under the body so an alternative body can never sneak in.
            auto companions_of = [&](const std::string& stem, size_t body) {
                std::vector<size_t> out;
                auto it = mesh_parts.find(stem);
                if (it == mesh_parts.end()) return out;
                uint32_t largest = 1;
                for (const auto& part : it->second) {
                    largest = std::max(largest, cat.records[part.second].size);
                }
                std::vector<std::pair<uint32_t, size_t>> ranked;
                for (const auto& part : it->second) {
                    if (part.second == body) continue;
                    if (part_is_noise(part.first)) continue;
                    if (!part_is_module(part.first)) continue;
                    const uint32_t size = cat.records[part.second].size;
                    if (size * 4u > largest * 3u) continue;
                    ranked.push_back({size, part.second});
                }
                std::sort(ranked.begin(), ranked.end(),
                          [](const std::pair<uint32_t, size_t>& a,
                             const std::pair<uint32_t, size_t>& b) { return a.first > b.first; });
                for (size_t i = 0; i < ranked.size() && i < 8; ++i) out.push_back(ranked[i].second);
                return out;
            };

            BigArchive mbig(argv[5]);
            const BigEntry* m_entry = mbig.find(argv[6]);
            if (!m_entry) throw std::runtime_error("map entry not found");
            const auto objects = parse_objects(mbig.read(*m_entry));
            std::cout << "objects=" << objects.size() << " mesh_stems=" << mesh_by_stem.size()
                      << " textures=" << tex_by_stem.size()
                      << " skeletons=" << hier_by_name.size()
                      << " animations=" << anim_by_name.size() << std::endl;

            struct Packed {
                std::string type;
                std::string stem;
                size_t mesh_record = 0;
                // RA3MPK06 carries a part list. A W3D mesh is cut into one record
                // per material/sub-object (`SBBARRACKS_SCAFFOLD.NEWSKIN`,
                // `JUEGG.EGGBASE01`, ...) and the runtime merges them into one
                // draw. Ordinary types keep the single body record they always
                // had; the construction assets are the ones that need the rest.
                std::vector<size_t> parts;
                size_t tex_record = 0;
                bool has_tex = false;
                std::string tex_name;
                size_t hier_record = 0;
                bool has_hier = false;
                size_t anim_record = 0;
                bool has_anim = false;
                std::string anim_name;
            };
            // Texture and skeleton live next to the mesh under a related stem:
            //   sbwarfactory_bld_skn -> texture sbwarfactory_d, skeleton sbwarfactory_skl
            //   abairfield_bld_skn   -> skeleton abairfield_bld_skl (airfield only)
            auto is_colour_tex = [](const std::string& n) {
                for (const char* tail : {"_nrm", "_spm", "_srm", "_elec", "_col"}) {
                    const std::string t(tail);
                    if (n.size() > t.size() &&
                        n.compare(n.size() - t.size(), t.size(), t) == 0) return false;
                }
                return true;
            };
            // The mesh stem and the Texture: record rarely use exactly the
            // same name.  Known shapes:
            //   jbpowerplant_skn -> Texture:JBPowerPlant
            //   julighttransportvehicle -> Texture:JULightTransportVehicle_02
            //   juantistructureship_skn -> Texture:JUAntiStructureShip01
            //   jbconstructionyard_skn -> Texture:GB_Conyard01 (shared sheet)
            auto tex_for = [&](const std::string& stem) -> int {
                std::string base = stem;
                for (const char* tail : {"_bld_skn", "_skn", "_bld", "_col"}) {
                    const std::string t(tail);
                    if (base.size() > t.size() &&
                        base.compare(base.size() - t.size(), t.size(), t) == 0) {
                        base = base.substr(0, base.size() - t.size());
                        break;
                    }
                }
                for (const std::string& want : {base, base + "_d", base + "01",
                                                base + "02", base + "_01", base + "_02"}) {
                    auto it = tex_by_stem.find(want);
                    if (it != tex_by_stem.end() && is_colour_tex(want))
                        return static_cast<int>(it->second);
                }
                static const std::map<std::string, std::string> aliases = {
                    {"jbconstructionyard", "gb_conyard01"},
                    {"abconstructionyard", "gb_conyard01"},
                    {"sbconstructionyard", "gb_conyard01"},
                    // ... and the same three by their art stems. The construction
                    // yard mesh is `ABCONYARD_SKN`, so the type-name spelling
                    // above never matched and the yard packed without a sheet.
                    {"abconyard", "gb_conyard01"},
                    {"jbconyard", "gb_conyard01"},
                    {"sbconyard", "gb_conyard01"},
                    // The flak-cannon scaffold is `SS...` while its sheet follows
                    // the building's `SB...` spelling.
                    {"ssbasedefenseadvanced", "sbbasedefenseadvanced"},
                    // The ore node mesh is numbered, its sheet is not.
                    {"nborenode1", "nborenode"},
                };
                auto ai = aliases.find(base);
                if (ai != aliases.end()) {
                    auto it = tex_by_stem.find(ai->second);
                    if (it != tex_by_stem.end()) return static_cast<int>(it->second);
                }
                // Last resort: a colour sheet whose name is the mesh stem plus
                // a short variant suffix.  Never pick an FX/effect sheet here.
                for (const auto& kv : tex_by_stem) {
                    if (kv.first.size() <= base.size() || kv.first.size() > base.size() + 4) continue;
                    if (kv.first.compare(0, base.size(), base) != 0) continue;
                    if (!is_colour_tex(kv.first)) continue;
                    const std::string suffix = kv.first.substr(base.size());
                    bool variant = suffix == "_d" || suffix == "_01" || suffix == "_02";
                    if (!variant && suffix.size() <= 2) {
                        variant = true;
                        for (char c : suffix) if (c < '0' || c > '9') variant = false;
                    }
                    if (variant) return static_cast<int>(kv.second);
                }
                // Tech-variant vehicles: the art department only painted the
                // upgraded body when it actually changed. The Apocalypse keeps
                // its Tech1 sheet for Tech3, so a stem ending in `tech2`/`tech3`
                // has to fall back to `tech1` and then to the bare name, or the
                // whole tank packs without a sheet and draws as flat grey.
                for (const char* tail : {"tech3", "tech2", "tech1"}) {
                    const std::string t(tail);
                    if (base.size() > t.size() &&
                        base.compare(base.size() - t.size(), t.size(), t) == 0) {
                        const std::string bare = base.substr(0, base.size() - t.size());
                        for (const std::string& want : {bare + "tech1", bare}) {
                            auto it = tex_by_stem.find(want);
                            if (it != tex_by_stem.end() && is_colour_tex(want))
                                return static_cast<int>(it->second);
                        }
                        break;
                    }
                }
                return -1;
            };
            auto hier_for = [&](const std::string& stem) -> int {
                const std::string bare_a = replace_suffix(stem, "_bld_skn", "");
                const std::string bare_b = replace_suffix(stem, "_skn", "");
                const std::string bare_c = replace_suffix(stem, "_bld", "");
                for (const std::string& want : {replace_suffix(stem, "_bld_skn", "_bld_skl"),
                                                replace_suffix(stem, "_skn", "_skl"),
                                                bare_a + "_skl",
                                                bare_b + "_skl",
                                                bare_c + "_skl",
                                                stem + "_skl",
                                                bare_a,
                                                bare_b,
                                                bare_c,
                                                // The construction props are their own rig: a
                                                // scaffold's skeleton is named exactly after
                                                // the scaffold (`W3DHierarchy:SBBARRACKS_
                                                // SCAFFOLD`), with no `_skl` tail. Every
                                                // `replace_suffix` above returns empty for
                                                // such a stem, so the cage used to pack
                                                // without a skeleton and drew its vertices
                                                // in bone-local space - a scattered cage
                                                // twice the right size.
                                                stem}) {
                    if (want.empty()) continue;
                    auto hi = hier_by_name.find(want);
                    if (hi != hier_by_name.end()) return static_cast<int>(hi->second);
                }
                return -1;
            };
            // Animations are named after the object, not the mesh record: the
            // body mesh abairfield_bld_skn is driven by ABAIRFIELD_BLD_BLD and
            // the door mesh abairfield_door_skn by ABAIRFIELD_DOOR_OPN. Strip
            // the skin suffix and try the usual action words in turn.
            auto anim_for = [&](const std::string& stem) -> int {
                std::string base = stem;
                for (const char* tail : {"_bld_skn", "_skn", "_bld"}) {
                    const std::string t = tail;
                    if (base.size() > t.size() &&
                        base.compare(base.size() - t.size(), t.size(), t) == 0) {
                        base = base.substr(0, base.size() - t.size());
                        break;
                    }
                }
                // Same order as CLIP_ROLES in tools/anim_pack.py: buildings use
                // the construction/idle/door words, units add locomotion and
                // combat. Infantry spells the stance out (`_bida`, `_runa`) where
                // vehicles do not (`_idla`, `_mova`), so both are listed.
                //
                // `_gag` is deliberately absent. It is the retail easter egg -
                // `SBCONSTRUCTIONYARD_GAG` is a six-part walking mech, not the
                // yard - and it is the *only* animation the Soviet yard ships.
                // Driving the yard mesh with the mech's skeleton folded the
                // building into itself, which is the loudest "wrong model" the
                // scene has. A type with nothing else stays in its rest pose.
                for (const std::string& want : {base + "_bld_bld", base + "_bld", base + "_opn",
                                                base + "_idla", base + "_idlb", base + "_bida",
                                                base + "_aida", base + "_door", base + "_dooropen",
                                                base + "_mova", base + "_movb", base + "_wlka",
                                                base + "_runa", base + "_wmov", base + "_wlk",
                                                base + "_atka", base + "_atkb",
                                                base + "_upgrade", base,
                                                base + "_walk", base + "_idle"}) {
                    auto ai = anim_by_name.find(want);
                    if (ai != anim_by_name.end()) return static_cast<int>(ai->second);
                }
                return -1;
            };
            std::vector<Packed> pack;
            std::map<std::string, int> seen;
            for (const auto& obj : objects) {
                if (seen.count(obj.name)) continue;
                const std::string t = lower(obj.name);
                std::vector<std::string> bases;
                // "allied" is six characters: an earlier revision compared
                // seven, so every Allied object fell through to its raw type
                // name and the whole Allied side had no geometry.
                if (t.compare(0, 6, "allied") == 0) {
                    bases.push_back("ab" + t.substr(6));
                    bases.push_back("au" + t.substr(6));
                } else if (t.compare(0, 6, "soviet") == 0) {
                    bases.push_back("sb" + t.substr(6));
                    bases.push_back("su" + t.substr(6));
                } else if (t.compare(0, 5, "japan") == 0) {
                    bases.push_back("jb" + t.substr(5));
                    bases.push_back("ju" + t.substr(5));
                } else {
                    bases.push_back(t);
                }

                // Types whose art drops the tech suffix: SovietBaseDefenseAdvanced is
                // drawn by SBBASEDEFENSE, and the *Tech1/2/3 variants of a vehicle
                // often reuse the base body. Keep the original candidate first so a
                // real Tech1 asset still wins.
                {
                    std::vector<std::string> expanded;
                    for (const auto& b : bases) {
                        expanded.push_back(b);
                        for (const char* tail : {"advanced", "tech1", "tech2", "tech3"}) {
                            const std::string s = tail;
                            if (b.size() > s.size() + 2 &&
                                b.compare(b.size() - s.size(), s.size(), s) == 0) {
                                expanded.push_back(b.substr(0, b.size() - s.size()));
                            }
                        }
                    }
                    bases.swap(expanded);
                }

                // Art stems do not always follow the type name: the construction
                // yard drops its "structi", and every wall piece shares one
                // ABWALL/SBWALL/JBWALL mesh.
                if (t == "alliedconstructionyard") {
                    bases.insert(bases.begin(), "abconyard");
                } else if (t == "sovietconstructionyard") {
                    bases.insert(bases.begin(), "sbconyard");
                } else if (t == "japanconstructionyard") {
                    bases.insert(bases.begin(), "jbconyard");
                } else if (t == "sovietcommandotech1") {
                    // The mission-spawned Soviet commando is the generic
                    // "SUCommando" rig; its type name shares no prefix.
                    bases.insert(bases.begin(), "sucommando_skn");
                } else if (t.compare(0, 19, "sovietsupportbomber") == 0) {
                    // SovietSupportBomber_S07 variants all fly SUBomberAircraft.
                    bases.insert(bases.begin(), "subomberaircraft_skn");
                } else if (t.size() > 9 &&
                           (t.compare(t.size() - 9, 9, "wallpiece") == 0 ||
                            t.find("wallsegmentpiece") != std::string::npos)) {
                    if (t.compare(0, 6, "allied") == 0) bases.insert(bases.begin(), "abwall");
                    else if (t.compare(0, 6, "soviet") == 0) bases.insert(bases.begin(), "sbwall");
                    else if (t.compare(0, 5, "japan") == 0) bases.insert(bases.begin(), "jbwall");
                }

                // Suffix order alone is not enough: for the Allied war factory
                // "abwarfactory_bld" exists but is only the roof/door assembly
                // (325 verts), while the body is the bare "abwarfactory"
                // (389 KB). Take the biggest record among all candidates.
                int hit = -1;
                std::string hit_stem;
                uint32_t hit_size = 0;
                bool hit_skinned = false;
                const char* suffixes[] = {"_bld_skn", "_skn", "_bld", ""};
                for (size_t b = 0; b < bases.size(); ++b) {
                    for (size_t s = 0; s < 4; ++s) {
                        const std::string probe = bases[b] + suffixes[s];
                        auto it = mesh_by_stem.find(probe);
                        if (it == mesh_by_stem.end()) continue;
                        const uint32_t size = cat.records[it->second].size;
                        // A skinned body beats a bigger rigid shell: the skinned
                        // record is the one the engine animates and the one whose
                        // assembly matches the mesh header box.
                        const bool skinned = s < 2;
                        if (hit >= 0) {
                            if (skinned < hit_skinned) continue;
                            if (skinned == hit_skinned && size <= hit_size) continue;
                        }
                        hit = static_cast<int>(it->second);
                        hit_stem = probe;
                        hit_size = size;
                        hit_skinned = skinned;
                    }
                }
                if (hit < 0) {
                    std::cout << "unresolved " << obj.name << " (tried";
                    for (const auto& b : bases) std::cout << ' ' << b;
                    std::cout << ")" << std::endl;
                    seen[obj.name] = -1;
                    continue;
                }
                Packed entry;
                entry.type = obj.name;
                entry.stem = hit_stem;
                entry.mesh_record = static_cast<size_t>(hit);
                entry.parts.push_back(entry.mesh_record);
                // The body alone is not the object: a conyard carries its treads,
                // the Athena cannon its tracks and shield, a repair drone its
                // chassis and arm. The runtime merges every part into one draw,
                // so hand it the whole assembly.
                for (size_t extra : companions_of(hit_stem, entry.mesh_record)) {
                    entry.parts.push_back(extra);
                }
                const int hier = hier_for(hit_stem);
                if (hier >= 0) {
                    entry.hier_record = static_cast<size_t>(hier);
                    entry.has_hier = true;
                }
                const int tex = tex_for(hit_stem);
                if (tex >= 0) {
                    entry.has_tex = true;
                    entry.tex_record = static_cast<size_t>(tex);
                    entry.tex_name = cat.records[tex].name;
                }
                const int anim = anim_for(hit_stem);
                if (anim >= 0) {
                    entry.has_anim = true;
                    entry.anim_record = static_cast<size_t>(anim);
                    entry.anim_name = cat.records[entry.anim_record].name;
                }
                seen[obj.name] = static_cast<int>(pack.size());
                pack.push_back(entry);
            }

            // Optional trailing arguments add assets by exact stem, bypassing the
            // map's object list. The debug gallery needs buildings that no
            // tutorial map actually places (e.g. abairfield_bld_skn).
            for (int a = 8; a < argc; ++a) {
                const std::string spec = argv[a];
                size_t begin = 0;
                while (begin <= spec.size()) {
                    size_t comma = spec.find(',', begin);
                    if (comma == std::string::npos) comma = spec.size();
                    std::string item = spec.substr(begin, comma - begin);
                    begin = comma + 1;
                    if (item.empty()) continue;
                    // "TypeOverride:stem[=ANIM]" pins the pack entry name to the
                    // GameObject type - the extra-stem entries below default to
                    // the mesh stem, which the app's type lookup never matches.
                    std::string type_override;
                    const size_t colon = item.find(':');
                    if (colon != std::string::npos) {
                        type_override = item.substr(0, colon);
                        item = item.substr(colon + 1);
                    }
                    const std::string stem = lower(item);
                    // "stem=ANIMNAME" pins the clip instead of guessing it.
                    std::string want_anim;
                    std::string mesh_stem = stem;
                    // "stem/SUBA+SUBB" keeps only those sub-objects, "stem/*" keeps
                    // all of them. A construction asset (scaffold, egg) is spread
                    // over one record per material, and no single record is the
                    // whole thing - packing only the biggest one draws a few poles
                    // instead of a cage.
                    std::string want_parts;
                    const size_t slash = mesh_stem.find('/');
                    if (slash != std::string::npos) {
                        want_parts = mesh_stem.substr(slash + 1);
                        mesh_stem = mesh_stem.substr(0, slash);
                    }
                    const size_t eq = mesh_stem.find('=');
                    if (eq != std::string::npos) {
                        want_anim = lower(mesh_stem.substr(eq + 1));
                        mesh_stem = mesh_stem.substr(0, eq);
                    }
                    auto mi = mesh_by_stem.find(mesh_stem);
                    if (mi == mesh_by_stem.end()) {
                        std::cout << "no mesh for stem " << mesh_stem << std::endl;
                        continue;
                    }
                    Packed entry;
                    entry.type = type_override.empty() ? mesh_stem : type_override;
                    entry.mesh_record = mi->second;
                    entry.parts.push_back(mi->second);
                    if (want_parts.empty()) {
                        for (size_t extra : companions_of(mesh_stem, mi->second)) {
                            entry.parts.push_back(extra);
                        }
                    }
                    if (!want_parts.empty()) {
                        entry.parts.clear();
                        const bool all = want_parts == "*" || want_parts == "all";
                        std::vector<std::string> wanted;
                        if (!all) {
                            size_t at = 0;
                            while (at <= want_parts.size()) {
                                size_t sep = want_parts.find_first_of("+,", at);
                                if (sep == std::string::npos) sep = want_parts.size();
                                const std::string one = want_parts.substr(at, sep - at);
                                if (!one.empty()) wanted.push_back(lower(one));
                                at = sep + 1;
                            }
                        }
                        for (const auto& part : mesh_parts[mesh_stem]) {
                            bool keep = all;
                            for (const std::string& w : wanted) {
                                if (part.first == w) keep = true;
                            }
                            if (keep) entry.parts.push_back(part.second);
                        }
                        if (entry.parts.empty()) {
                            std::cout << "no parts for stem " << mesh_stem << " (" << want_parts
                                      << ")" << std::endl;
                            entry.parts.push_back(mi->second);
                        } else {
                            entry.mesh_record = entry.parts.front();
                        }
                    }
                    const int hier = hier_for(mesh_stem);
                    if (hier >= 0) {
                        entry.hier_record = static_cast<size_t>(hier);
                        entry.has_hier = true;
                    }
                    int tex = tex_for(mesh_stem);
                    // A scaffold has no sheet of its own: it is mapped into the
                    // building's sheet (NEWSKIN is literally that material), so
                    // fall back to the sheet of the stem it was cut from.
                    if (tex < 0) {
                        for (const char* tail : {"_scaffold_bld", "_scaffold", "_egg", "_bld_skn",
                                                 "_bld", "_skn"}) {
                            const std::string bare =
                                    replace_suffix(mesh_stem, tail, "");
                            if (bare == mesh_stem) continue;
                            tex = tex_for(bare);
                            if (tex >= 0) break;
                        }
                    }
                    if (tex >= 0) {
                        entry.has_tex = true;
                        entry.tex_record = static_cast<size_t>(tex);
                        entry.tex_name = cat.records[tex].name;
                    }
                    const int anim = want_anim.empty() ? anim_for(mesh_stem)
                                                       : ([&] {
                                                             auto ai = anim_by_name.find(want_anim);
                                                             return ai == anim_by_name.end()
                                                                        ? -1
                                                                        : static_cast<int>(ai->second);
                                                         })();
                    if (anim >= 0) {
                        entry.has_anim = true;
                        entry.anim_record = static_cast<size_t>(anim);
                        entry.anim_name = cat.records[entry.anim_record].name;
                    }
                    pack.push_back(entry);
                }
            }
            std::cout << "resolved_types=" << pack.size() << std::endl;
            for (const auto& e : pack) {
                std::cout << "  " << e.type << " <- " << e.stem << " ("
                          << cat.records[e.mesh_record].size << "b, parts "
                          << e.parts.size() << ", tex "
                          << (e.has_tex ? e.tex_name : std::string("no")) << ", skel "
                          << (e.has_hier ? "yes" : "no") << ", anim "
                          << (e.has_anim ? e.anim_name : std::string("no")) << ")" << std::endl;
            }

            FILE* out = std::fopen(argv[7], "wb");
            if (!out) throw std::runtime_error("cannot write pack");
            // RA3MPK06: an entry carries a part list and a clip table. A W3D
            // model is one record per material, and the runtime merges the parts
            // into a single draw, so a scaffold (frame, walls, pipes) or an egg
            // (pod, glow, type marker) arrives whole. Readers still accept 02-05.
            std::fwrite("RA3MPK06", 1, 8, out);
            const uint32_t count = static_cast<uint32_t>(pack.size());
            std::fwrite(&count, 4, 1, out);
            for (const auto& e : pack) {
                const uint32_t tex_size = e.has_tex ? cat.records[e.tex_record].size : 0u;
                const uint32_t hier_size = e.has_hier ? cat.records[e.hier_record].size : 0u;
                const uint32_t anim_size = e.has_anim ? cat.records[e.anim_record].size : 0u;
                const uint16_t name_len = static_cast<uint16_t>(e.type.size());
                std::fwrite(&name_len, 2, 1, out);
                std::fwrite(e.type.data(), 1, name_len, out);
                const uint16_t part_count = static_cast<uint16_t>(e.parts.size());
                std::fwrite(&part_count, 2, 1, out);
                for (const size_t p : e.parts) {
                    const uint32_t part_size = cat.records[p].size;
                    std::fwrite(&part_size, 4, 1, out);
                }
                std::fwrite(&tex_size, 4, 1, out);
                std::fwrite(&hier_size, 4, 1, out);
                const std::string clip =
                        e.has_anim ? e.anim_name.substr(13) : std::string();  // drop "W3DAnimation:"
                const uint16_t clip_count = e.has_anim ? 1 : 0;
                std::fwrite(&clip_count, 2, 1, out);
                if (clip_count) {
                    const uint16_t clip_len = static_cast<uint16_t>(clip.size());
                    std::fwrite(&anim_size, 4, 1, out);
                    std::fwrite(&clip_len, 2, 1, out);
                    if (clip_len) std::fwrite(clip.data(), 1, clip_len, out);
                }
            }
            uint64_t total = 0;
            size_t skinned = 0;
            size_t animated = 0;
            for (const auto& e : pack) {
                for (const size_t p : e.parts) {
                    const auto& rec = cat.records[p];
                    std::fwrite(bin.data() + offsets[p], 1, rec.size, out);
                    total += rec.size;
                }
                if (e.has_tex) {
                    const auto& trec = cat.records[e.tex_record];
                    std::fwrite(bin.data() + offsets[e.tex_record], 1, trec.size, out);
                    total += trec.size;
                }
                if (e.has_hier) {
                    const auto& hrec = cat.records[e.hier_record];
                    std::fwrite(bin.data() + offsets[e.hier_record], 1, hrec.size, out);
                    total += hrec.size;
                    ++skinned;
                }
                if (e.has_anim) {
                    const auto& arec = cat.records[e.anim_record];
                    std::fwrite(bin.data() + offsets[e.anim_record], 1, arec.size, out);
                    total += arec.size;
                    ++animated;
                }
            }
            std::fclose(out);
            std::cout << "pack=" << argv[7] << " types=" << pack.size()
                      << " with_skeleton=" << skinned
                      << " with_animation=" << animated
                      << " payload=" << total << " bytes" << std::endl;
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
