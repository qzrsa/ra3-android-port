#include "big_archive.hpp"
#include "refpack.hpp"
#include "tga.hpp"

#include <algorithm>
#include <array>
#include <cstring>
#include <iomanip>
#include <sstream>

namespace ra3 {
namespace {

uint32_t read_le32(const uint8_t* p) {
    return uint32_t(p[0]) | (uint32_t(p[1]) << 8) |
           (uint32_t(p[2]) << 16) | (uint32_t(p[3]) << 24);
}

uint32_t read_be32(const uint8_t* p) {
    return (uint32_t(p[0]) << 24) | (uint32_t(p[1]) << 16) |
           (uint32_t(p[2]) << 8) | uint32_t(p[3]);
}

}  // namespace

BigArchive::BigArchive(const std::string& path) : path_(path) {
    std::ifstream in(path_, std::ios::binary | std::ios::ate);
    if (!in) throw std::runtime_error("cannot open " + path_);
    const std::streamoff file_size = in.tellg();
    if (file_size < 16) throw std::runtime_error("archive too small");
    in.seekg(0);

    std::array<uint8_t, 16> header{};
    in.read(reinterpret_cast<char*>(header.data()), header.size());
    if (!in) throw std::runtime_error("short header");
    magic_.assign(reinterpret_cast<char*>(header.data()), 4);
    if (magic_ != "BIG4" && magic_ != "BIGF") {
        throw std::runtime_error("not a BIG archive: " + magic_);
    }
    archive_size_ = read_le32(header.data() + 4);
    const uint32_t count = read_be32(header.data() + 8);
    index_size_ = read_be32(header.data() + 12);
    if (archive_size_ != static_cast<uint32_t>(file_size)) {
        throw std::runtime_error("header size != file size");
    }
    if (count > 1000000 || index_size_ > 256u * 1024u * 1024u) {
        throw std::runtime_error("implausible index: count=" + std::to_string(count) +
                                 " index_size=" + std::to_string(index_size_) +
                                 " archives_size=" + std::to_string(archive_size_));
    }

    std::vector<uint8_t> index(index_size_);
    in.read(reinterpret_cast<char*>(index.data()), index.size());
    if (!in) throw std::runtime_error("short index");
    size_t pos = 0;
    for (uint32_t i = 0; i < count; ++i) {
        if (pos + 8 > index.size()) throw std::runtime_error("truncated entries");
        BigEntry entry;
        entry.offset = read_be32(index.data() + pos);
        entry.size = read_be32(index.data() + pos + 4);
        pos += 8;
        const size_t end = pos;
        while (pos < index.size() && index[pos] != 0) ++pos;
        if (pos >= index.size()) throw std::runtime_error("unterminated name");
        entry.name.assign(reinterpret_cast<const char*>(index.data() + end), pos - end);
        ++pos;
        if (entry.offset < 16 || uint64_t(entry.offset) + entry.size > archive_size_) {
            throw std::runtime_error("entry out of bounds: " + entry.name);
        }
        entries_.push_back(std::move(entry));
    }
}

const BigEntry* BigArchive::find(const std::string& name) const {
    for (const auto& entry : entries_) {
        if (entry.name == name) return &entry;
    }
    return nullptr;
}

std::vector<uint8_t> BigArchive::read(const BigEntry& entry) const {
    std::ifstream in(path_, std::ios::binary);
    if (!in) throw std::runtime_error("cannot reopen " + path_);
    in.seekg(entry.offset);
    std::vector<uint8_t> data(entry.size);
    in.read(reinterpret_cast<char*>(data.data()), data.size());
    if (!in) throw std::runtime_error("short entry read");
    return data;
}

void BigArchive::extract_to(const BigEntry& entry, const std::string& out_path) const {
    const auto data = read(entry);
    std::ofstream out(out_path, std::ios::binary);
    if (!out) throw std::runtime_error("cannot write " + out_path);
    out.write(reinterpret_cast<const char*>(data.data()), data.size());
}

uint32_t crc32(const uint8_t* data, size_t size) {
    static std::array<uint32_t, 256> table = [] {
        std::array<uint32_t, 256> t{};
        for (uint32_t i = 0; i < 256; ++i) {
            uint32_t c = i;
            for (int k = 0; k < 8; ++k) {
                c = (c & 1) ? (0xedb88320u ^ (c >> 1)) : (c >> 1);
            }
            t[i] = c;
        }
        return t;
    }();
    uint32_t crc = 0xffffffffu;
    for (size_t i = 0; i < size; ++i) {
        crc = table[(crc ^ data[i]) & 0xffu] ^ (crc >> 8);
    }
    return crc ^ 0xffffffffu;
}

uint32_t crc32(const std::vector<uint8_t>& data) {
    return crc32(data.data(), data.size());
}

TgaInfo probe_tga(const std::vector<uint8_t>& data) {
    TgaInfo info;
    if (data.size() < 18) return info;
    info.valid_header = true;
    info.image_type = data[2];
    info.width = static_cast<uint16_t>(data[12] | (data[13] << 8));
    info.height = static_cast<uint16_t>(data[14] | (data[15] << 8));
    info.bits = data[16];
    const uint8_t cmap = data[1];
    info.standard_tga = cmap <= 1 && (info.image_type == 1 || info.image_type == 2 ||
                       info.image_type == 3 || info.image_type == 9 ||
                       info.image_type == 10 || info.image_type == 11);
    std::ostringstream oss;
    oss << std::hex << std::setfill('0');
    for (size_t i = 0; i < 18; ++i) {
        if (i) oss << ' ';
        oss << std::setw(2) << static_cast<unsigned>(data[i]);
    }
    info.header_hex = oss.str();
    return info;
}

TextureProbe probe_texture(const std::vector<uint8_t>& packed) {
    TextureProbe probe;
    probe.packed_size = static_cast<uint32_t>(packed.size());
    try {
        std::vector<uint8_t> tga_data;
        if (is_refpack(packed)) {
            tga_data = refpack_decompress(packed).data;
        } else if (packed.size() >= 18 && packed[0] == 0 && packed[1] == 0 &&
                   (packed[2] == 2 || packed[2] == 10)) {
            tga_data = packed;  // already an uncompressed standard TGA
        } else {
            probe.error = "not RefPack compressed nor a standard TGA";
            return probe;
        }
        probe.decoded_size = static_cast<uint32_t>(tga_data.size());
        const auto image = decode_tga(tga_data);
        if (!image.valid) {
            probe.error = image.error;
            return probe;
        }
        probe.width = image.width;
        probe.height = image.height;
        probe.rgba_crc32 = crc32(image.pixels);
        probe.ok = true;
    } catch (const std::exception& exc) {
        probe.error = exc.what();
    }
    return probe;
}

}  // namespace ra3
