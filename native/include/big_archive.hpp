#pragma once

#include <cstdint>
#include <fstream>
#include <stdexcept>
#include <string>
#include <vector>

namespace ra3 {

struct BigEntry {
    std::string name;
    uint32_t offset = 0;
    uint32_t size = 0;
};

/** Streaming reader for BIG4/BIGF archives; Android-compatible C++17. */
class BigArchive {
public:
    explicit BigArchive(const std::string& path);

    const std::string& magic() const { return magic_; }
    uint32_t archive_size() const { return archive_size_; }
    uint32_t index_size() const { return index_size_; }
    const std::vector<BigEntry>& entries() const { return entries_; }

    const BigEntry* find(const std::string& name) const;
    std::vector<uint8_t> read(const BigEntry& entry) const;
    void extract_to(const BigEntry& entry, const std::string& out_path) const;

private:
    std::string path_;
    std::string magic_;
    uint32_t archive_size_ = 0;
    uint32_t index_size_ = 0;
    std::vector<BigEntry> entries_;
};

/** CRC-32 (IEEE) so host and device can compare extracted bytes. */
uint32_t crc32(const uint8_t* data, size_t size);
uint32_t crc32(const std::vector<uint8_t>& data);

struct TgaInfo {
    bool valid_header = false;
    bool standard_tga = false;
    uint16_t width = 0;
    uint16_t height = 0;
    uint8_t bits = 0;
    uint8_t image_type = 0;
    std::string header_hex;
};

/** Identify TGA-style headers, including RA3's non-standard variant. */
TgaInfo probe_tga(const std::vector<uint8_t>& data);

/** Decode a RefPack-compressed TGA entry into statistics for device verification. */
struct TextureProbe {
    bool ok = false;
    uint32_t width = 0;
    uint32_t height = 0;
    uint32_t packed_size = 0;
    uint32_t decoded_size = 0;
    uint32_t rgba_crc32 = 0;
    std::string error;
};
TextureProbe probe_texture(const std::vector<uint8_t>& packed);

}  // namespace ra3
