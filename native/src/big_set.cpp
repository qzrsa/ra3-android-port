#include "big_set.hpp"
#include "skudef.hpp"

#include <cctype>

namespace ra3 {

std::string normalize_entry_name(const std::string& name) {
    std::string out;
    out.reserve(name.size());
    for (const char c : name) {
        const unsigned char u = static_cast<unsigned char>(c);
        out.push_back(c == '\\' ? '/' : static_cast<char>(std::tolower(u)));
    }
    return out;
}

bool BigSet::add(const std::string& path, std::string* error) {
    try {
        Loaded loaded;
        loaded.archive = std::make_unique<BigArchive>(path);
        loaded.path = path;
        for (const auto& entry : loaded.archive->entries()) {
            // First occurrence wins inside one archive, so the index mirrors the
            // sequential find() the single-archive reader already uses.
            loaded.by_name.emplace(normalize_entry_name(entry.name), &entry);
        }
        index_.push_back(std::move(loaded));
        return true;
    } catch (const std::exception& exc) {
        if (error) *error = std::string(path) + ": " + exc.what();
        return false;
    }
}

bool BigSet::add_sku_chain(const std::string& skudef_path, std::string* error) {
    const SkuChain chain = load_sku_chain(skudef_path);
    if (!chain.ok) {
        if (error) *error = chain.error.empty() ? "skudef chain failed" : chain.error;
        return false;
    }
    bool all_ok = true;
    const std::string dir = skudef_path.find_last_of("/\\") == std::string::npos
                                ? std::string()
                                : skudef_path.substr(0, skudef_path.find_last_of("/\\") + 1);
    for (const auto& big : chain.bigs) {
        std::string resolved = big;
        if (!(resolved.size() > 1 && resolved[1] == ':') && resolved[0] != '/' &&
            resolved[0] != '\\') {
            resolved = dir + big;
        }
        std::string one_error;
        if (!add(resolved, &one_error)) {
            all_ok = false;
            // A patch archive that is missing is worth knowing about but must not
            // abort the whole stack; keep the error text of the first failure.
            if (error && error->empty()) *error = one_error;
        }
    }
    return all_ok;
}

BigSet::Hit BigSet::find(const std::string& name) const {
    const std::string key = normalize_entry_name(name);
    for (size_t i = index_.size(); i-- > 0;) {
        const auto it = index_[i].by_name.find(key);
        if (it != index_[i].by_name.end()) {
            Hit hit;
            hit.archive = index_[i].archive.get();
            hit.entry = it->second;
            hit.archive_index = i;
            return hit;
        }
    }
    return Hit{};
}

std::vector<uint8_t> BigSet::read(const std::string& name) const {
    const Hit hit = find(name);
    if (!hit.ok()) return {};
    return hit.archive->read(*hit.entry);
}

size_t BigSet::entry_count() const {
    size_t total = 0;
    for (const auto& loaded : index_) total += loaded.by_name.size();
    return total;
}

}  // namespace ra3
