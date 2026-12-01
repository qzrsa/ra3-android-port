#pragma once

#include <array>
#include <cstdint>
#include <string>
#include <vector>

#include "w3dmesh.hpp"

namespace ra3 {

/**
 * One bone of a `W3DHierarchy` record.
 *
 * `pivot` + `quat` + `matrix` are the bone's local rest transform: translation,
 * rotation and scale relative to its parent. The matrix's fourth row is always
 * zero, so only its upper 3x4 part carries the scale/rotation - translation is
 * kept in `pivot` instead of the matrix's last column.
 */
struct W3dBone {
    uint32_t id = 0;
    int32_t parent = -1;  // -1 for the root
    float pivot[3] = {0, 0, 0};
    float quat[4] = {0, 0, 0, 1};
    float matrix[16] = {0};  // row major, last row zero
};

/**
 * A parsed `W3DHierarchy` payload: the skeleton that mesh `i0`/`w0` streams index
 * into, and the source of the bind pose needed for skinning.
 */
struct W3dHierarchy {
    bool ok = false;
    std::string error;
    uint32_t version = 0;
    std::vector<W3dBone> bones;
    /**
     * Rest pose in model space, composed down the tree as
     * `parent_world * translate(pivot) * rotate(quat)`.
     *
     * The bone's stored 4x4 carries a uniform 1.25 on most bones. Composing it
     * as a real scale multiplies every child's pivot offset (1.25^depth, up to
     * 2.4x on the deepest branch) and throws parts away from each other, so it
     * is deliberately dropped - see docs/W3D_HIERARCHY.md section 6.
     */
    std::vector<float> rest_world;  // bones.size() * 16

    const float* world(size_t bone) const {
        return rest_world.empty() ? nullptr : &rest_world[bone * 16];
    }
};

/** Parses a W3DHierarchy record. Every offset is bounds checked. */
W3dHierarchy parse_w3d_hierarchy(const std::vector<uint8_t>& payload);

/** Column-major 4x4 inverse of the bone's rest transform, for GL to consume. */
void inverse_bind_matrix(const W3dHierarchy& hierarchy, size_t bone, float out[16]);

/** Writes one OBJ file with a line segment per bone, for visual inspection. */
bool write_hierarchy_obj(const W3dHierarchy& hierarchy, const std::string& path);

/**
 * Bakes the rest pose into a skinned mesh.
 *
 * Every vertex arrives in its bone's local frame (the parts are rigid: i0/w0
 * always name a single bone at weight 1), so moving the model into model space
 * is a weighted sum of bone transforms. The mesh is rewritten in place and the
 * skin bindings are left untouched, ready for a later animation pass.
 *
 * Returns the number of vertices moved, 0 when the mesh carries no skin data or
 * the hierarchy is unusable.
 */
size_t bake_rest_pose(const W3dHierarchy& hierarchy, W3dMesh& mesh);

/**
 * Compose world matrices for one animated frame.
 *
 * `delta` holds one unit quaternion (x, y, z, w) per bone, applied in bone
 * space on top of the rest rotation, i.e. the local transform becomes
 * `translate(pivot) * rotate(rest * delta)`. Bones missing from `delta` keep
 * their rest rotation. `out` receives `bones.size() * 16` floats, row major.
 *
 * Returns false when the hierarchy is unusable.
 */
bool animated_world(const W3dHierarchy& hierarchy,
                    const std::vector<std::array<float, 4>>& delta,
                    std::vector<float>& out);

/** How a translation channel's offset is inserted into the local transform. */
enum class TranslationMode {
    Ignore,        ///< keep the bind pivot (current behaviour)
    AddToPivot,    ///< pivot + offset, rotation composed in bone space
    ReplacePivot,  ///< offset replaces the bind pivot
    ParentSpace,   ///< T(offset) * R(delta) * T(pivot) * R(rest) (V22 guess)
    /**
     * OpenSAGE verbatim: each bone instance is `AnimatedOffset * Bind`, with
     * AnimatedOffset = R(delta) * T(offset) and Bind = R(rest) * T(pivot) in row
     * vector convention. Transposed into our column-vector GL layout the local
     * transform is `T(pivot) * R(rest) * T(offset) * R(delta)`: the offset sits
     * *between* the two rotations, in the bone's own rest frame.
     */
    OpenSage,
};

/**
 * As `animated_world`, but with one (x,y,z) offset per bone.
 *
 * `mode` selects where the offset enters the chain; the probe uses it to
 * establish the semantics before the runtime commits to one of them.
 */
bool animated_world_ex(const W3dHierarchy& hierarchy,
                       const std::vector<std::array<float, 4>>& delta,
                       const std::vector<std::array<float, 3>>& offset,
                       TranslationMode mode,
                       std::vector<float>& out);

/**
 * Skins a mesh with caller-supplied world matrices (`16` floats per bone).
 *
 * This is the animation counterpart of `bake_rest_pose`; pass the output of
 * `animated_world` to move the model into an animated pose. Returns the number
 * of vertices moved.
 */
size_t bake_pose(const W3dHierarchy& hierarchy, W3dMesh& mesh,
                 const std::vector<float>& world);

}  // namespace ra3
