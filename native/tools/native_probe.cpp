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
                         "map <big> <name>\n";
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
        if (cmd == "map") {
            if (argc < 4) return 2;
            BigArchive big(argv[2]);
            const BigEntry* entry = big.find(argv[3]);
            if (!entry) throw std::runtime_error("entry not found");
            const auto info = parse_map(big.read(*entry));
            if (!info.ok) throw std::runtime_error("map parse failed: " + info.error);
            std::cout << "map packed=" << info.packed_size
                      << " outer=" << info.outer_size
                      << " inner=" << info.inner_size
                      << " outer_magic=" << info.outer_magic
                      << " inner_magic=" << info.inner_magic
                      << " header_a=" << info.header_a
                      << " header_b=" << info.header_b
                      << " fields=" << info.field_names.size() << "\n";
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
