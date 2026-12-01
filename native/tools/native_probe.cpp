#include "big_archive.hpp"
#include "refpack.hpp"
#include "tga.hpp"
#include "map_file.hpp"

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
