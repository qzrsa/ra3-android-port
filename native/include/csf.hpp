#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace ra3 {

/** One decoded CSF label: its ASCII name and the first value as UTF-8. */
struct CsfEntry {
    std::string label;
    std::string text;
};

/**
 * Decode a SAGE CSF (" FSC") stream. Accepts either a raw stream or a
 * RefPack-compressed payload (the .big entries are stored either way).
 *
 * Layout: " FSC" u32 version u32 labels u32 strings u32 u32, then per label
 * " LBL" u32 stringCount u32 nameLen char[nameLen], per string " RTS"
 * u32 byteLen byteLen*2 bytes (u32 extra when the top bit of stringCount
 * is set). Every 16-bit unit is stored bitwise complemented; complementing
 * again yields UTF-16LE. Only the first value of each label is kept - the
 * viewer needs one string per label.
 *
 * Throws std::runtime_error on a broken stream. An empty label list is valid.
 */
std::vector<CsfEntry> parse_csf(const std::vector<uint8_t>& data);

}  // namespace ra3
