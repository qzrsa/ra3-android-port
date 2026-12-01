#include "skudef.hpp"

#include <algorithm>
#include <cctype>
#include <fstream>

namespace ra3 {
namespace {

std::string trim(const std::string& text) {
    size_t begin = 0;
    size_t end = text.size();
    while (begin < end && static_cast<unsigned char>(text[begin]) <= ' ') ++begin;
    while (end > begin && static_cast<unsigned char>(text[end - 1]) <= ' ') --end;
    return text.substr(begin, end - begin);
}

std::string dir_of(const std::string& path) {
    const size_t slash = path.find_last_of("/\\");
    return slash == std::string::npos ? std::string() : path.substr(0, slash + 1);
}

std::string join_path(const std::string& base, const std::string& rel) {
    if (rel.empty()) return rel;
    if (rel.size() > 1 && rel[1] == ':') return rel;            // C:\...
    if (rel[0] == '/' || rel[0] == '\\') return rel;            // absolute
    if (base.empty()) return rel;
    const char last = base.back();
    if (last == '/' || last == '\\') return base + rel;
    return base + "/" + rel;
}

bool already_visited(const std::vector<SkuLayer>& layers, const std::string& path) {
    return std::any_of(layers.begin(), layers.end(),
                       [&](const SkuLayer& layer) { return layer.path == path; });
}

/** Parses one layer after its parent, so the chain stays base-first. */
void parse_layer(const std::string& path, int depth, SkuChain* chain) {
    if (depth > 24) {
        chain->error = "add-config chain too deep at " + path;
        return;
    }
    // A malformed SkuDef can reference itself; stop instead of recursing forever.
    if (already_visited(chain->layers, path)) return;

    std::ifstream in(path, std::ios::binary);
    if (!in) {
        chain->error = "cannot open " + path;
        return;
    }

    SkuLayer layer;
    layer.path = path;
    std::string line;
    while (std::getline(in, line)) {
        line = trim(line);
        if (line.empty() || line[0] == ';' || line[0] == '#') continue;
        const size_t space = line.find_first_of(" \t");
        std::string cmd = space == std::string::npos ? line : line.substr(0, space);
        const std::string arg =
            space == std::string::npos ? std::string() : trim(line.substr(space + 1));
        std::transform(cmd.begin(), cmd.end(), cmd.begin(),
                       [](unsigned char c) { return static_cast<char>(std::tolower(c)); });
        if (cmd == "add-big") {
            if (!arg.empty()) layer.bigs.push_back(arg);
        } else if (cmd == "add-config") {
            layer.parent = arg;
        } else if (cmd == "set-search-path") {
            layer.search_path = arg;
        } else if (cmd == "set-exe") {
            // The outermost layer wins, and it is parsed last.
            chain->exe = arg;
        }
    }

    if (!layer.parent.empty()) {
        parse_layer(join_path(dir_of(path), layer.parent), depth + 1, chain);
    }
    for (const auto& big : layer.bigs) chain->bigs.push_back(big);
    chain->layers.push_back(std::move(layer));
}

}  // namespace

SkuChain load_sku_chain(const std::string& skudef_path) {
    SkuChain chain;
    if (skudef_path.empty()) {
        chain.error = "empty skudef path";
        return chain;
    }
    parse_layer(skudef_path, 0, &chain);
    chain.ok = chain.error.empty() && !chain.layers.empty();
    return chain;
}

}  // namespace ra3
