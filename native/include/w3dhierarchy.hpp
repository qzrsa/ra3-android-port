#pragma once

#include <cstdint>
#include <string>
#include <vector>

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
     * `parent_world * translate(pivot) * rotate(quat) * scale(matrix)`.
     * This is also the bind pose, so its inverse is the vertex-skinning matrix.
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

}  // namespace ra3
