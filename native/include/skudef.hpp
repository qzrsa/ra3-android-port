#pragma once

#include <string>
#include <vector>

namespace ra3 {

/**
 * One `.SkuDef` layer.
 *
 * A SkuDef is the game's archive manifest. `RA3_chinese_t_1.12.SkuDef` only adds
 * the newest patches and then pulls the previous version in with `add-config`,
 * so the full archive list is a chain of 13 small files bottoming out at 1.0.
 */
struct SkuLayer {
    std::string path;
    std::vector<std::string> bigs;
    std::string search_path;
    std::string parent;  // add-config argument, empty for the base layer
};

/** The flattened result of walking an add-config chain. */
struct SkuChain {
    bool ok = false;
    std::string error;
    /** Base layer first, requested layer last. */
    std::vector<SkuLayer> layers;
    /** Archives in load order; later entries shadow earlier ones. */
    std::vector<std::string> bigs;
    /** set-exe of the outermost layer. */
    std::string exe;
};

/**
 * Walk `skudef_path` and every add-config it pulls in.
 *
 * Archives are appended parent-first, so the newest patch ends up last and wins
 * name collisions - which is also how a mod layer gets to override retail data.
 */
SkuChain load_sku_chain(const std::string& skudef_path);

}  // namespace ra3
