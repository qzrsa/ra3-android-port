#include "big_archive.hpp"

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
                         "tga <file>\n";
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
            const auto info = probe_tga(read_file(argv[2]));
            std::cout << "valid=" << info.valid_header
                      << " standard=" << info.standard_tga
                      << " w=" << info.width << " h=" << info.height
                      << " bpp=" << unsigned(info.bits)
                      << " type=" << unsigned(info.image_type)
                      << " header=" << info.header_hex << "\n";
            return info.valid_header ? 0 : 1;
        }
        std::cerr << "unknown command: " << cmd << "\n";
        return 2;
    } catch (const std::exception& exc) {
        std::cerr << "error: " << exc.what() << "\n";
        return 1;
    }
}
