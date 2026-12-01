#pragma once

#include "big_archive.hpp"

#include <map>
#include <memory>
#include <string>
#include <vector>

namespace ra3 {

/**
 * Entry names are compared case-insensitively with either slash, because the
 * retail archives use `data\maps\...` while a mod may write `Data/Maps/...`.
 */
std::string normalize_entry_name(const std::string& name);

/**
 * A load-ordered stack of BIG archives.
 *
 * SAGE resolves an asset by scanning archives from last loaded to first, so the
 * newest patch - or a mod appended with add-big - shadows retail data. This type
 * reproduces that without any special casing for mods: a mod is just one more
 * archive at the end of the stack.
 */
class BigSet {
public:
    struct Hit {
        const BigArchive* archive = nullptr;
        const BigEntry* entry = nullptr;
        size_t archive_index = 0;
        bool ok() const { return entry != nullptr; }
    };

    /** Appends one archive. Returns false and fills {@p error} when unreadable. */
    bool add(const std::string& path, std::string* error = nullptr);
    /** Appends every archive of a SkuDef chain, in load order. */
    bool add_sku_chain(const std::string& skudef_path, std::string* error = nullptr);

    /** Later archives win, matching the engine's override order. */
    Hit find(const std::string& name) const;
    /** Reads a whole asset, or returns an empty vector when absent. */
    std::vector<uint8_t> read(const std::string& name) const;

    size_t archive_count() const { return index_.size(); }
    const BigArchive& archive(size_t i) const { return *index_[i].archive; }
    const std::string& path_at(size_t i) const { return index_[i].path; }
    size_t entry_count() const;

private:
    struct Loaded {
        std::unique_ptr<BigArchive> archive;
        std::string path;
        std::map<std::string, const BigEntry*> by_name;
    };

    std::vector<Loaded> index_;
};

}  // namespace ra3
