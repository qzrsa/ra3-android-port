#include "w3dhierarchy.hpp"

#include <cmath>
#include <cstring>
#include <fstream>

namespace ra3 {
namespace {

constexpr size_t BONE_SIZE = 100;

uint32_t rd32(const uint8_t* p) {
    return static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8) |
           (static_cast<uint32_t>(p[2]) << 16) | (static_cast<uint32_t>(p[3]) << 24);
}

float rdf32(const uint8_t* p) {
    const uint32_t bits = rd32(p);
    float value = 0.0f;
    std::memcpy(&value, &bits, sizeof(value));
    return value;
}

void identity(float m[16]) {
    std::memset(m, 0, sizeof(float) * 16);
    m[0] = m[5] = m[10] = m[15] = 1.0f;
}

/** out = a * b, row major. */
void multiply(const float a[16], const float b[16], float out[16]) {
    float tmp[16];
    for (int r = 0; r < 4; ++r) {
        for (int c = 0; c < 4; ++c) {
            float sum = 0.0f;
            for (int k = 0; k < 4; ++k) sum += a[r * 4 + k] * b[k * 4 + c];
            tmp[r * 4 + c] = sum;
        }
    }
    std::memcpy(out, tmp, sizeof(tmp));
}

/**
 * Local transform of one bone: translate(pivot) * rotate(quat).
 *
 * The stored 4x4 is read but not composed: it is a uniform 1.25 on 23 of the
 * 28 airfield bones and 1.0 on the four corner arms, which is an exporter
 * artefact rather than a real bone scale. Feeding it into the chain scales the
 * child pivots by 1.25^depth (up to 2.4x) and the parts no longer meet.
 * docs/W3D_HIERARCHY.md section 6 has the measurements.
 */
/** translate(pivot) * rotate(quat), both given explicitly. */
void local_matrix(const float pivot[3], const float quat[4], float out[16]) {
    const float x = quat[0], y = quat[1], z = quat[2], w = quat[3];
    float rot[16];
    identity(rot);
    rot[0] = 1 - 2 * (y * y + z * z);
    rot[1] = 2 * (x * y - z * w);
    rot[2] = 2 * (x * z + y * w);
    rot[4] = 2 * (x * y + z * w);
    rot[5] = 1 - 2 * (x * x + z * z);
    rot[6] = 2 * (y * z - x * w);
    rot[8] = 2 * (x * z - y * w);
    rot[9] = 2 * (y * z + x * w);
    rot[10] = 1 - 2 * (x * x + y * y);

    identity(out);
    for (int r = 0; r < 3; ++r) {
        out[r * 4 + 0] = rot[r * 4 + 0];
        out[r * 4 + 1] = rot[r * 4 + 1];
        out[r * 4 + 2] = rot[r * 4 + 2];
    }
    out[3] = pivot[0];
    out[7] = pivot[1];
    out[11] = pivot[2];
}

/** out = a * b for unit quaternions stored as (x, y, z, w). */
void quat_multiply(const float a[4], const float b[4], float out[4]) {
    const float ax = a[0], ay = a[1], az = a[2], aw = a[3];
    const float bx = b[0], by = b[1], bz = b[2], bw = b[3];
    out[0] = aw * bx + ax * bw + ay * bz - az * by;
    out[1] = aw * by - ax * bz + ay * bw + az * bx;
    out[2] = aw * bz + ax * by - ay * bx + az * bw;
    out[3] = aw * bw - ax * bx - ay * by - az * bz;
}

void local_matrix(const W3dBone& bone, float out[16]) {
    local_matrix(bone.pivot, bone.quat, out);
}

/** 4x4 inverse specialised to the affine matrices used here. */
bool invert(const float m[16], float out[16]) {
    const float a00 = m[0], a01 = m[1], a02 = m[2];
    const float a10 = m[4], a11 = m[5], a12 = m[6];
    const float a20 = m[8], a21 = m[9], a22 = m[10];
    const float det = a00 * (a11 * a22 - a12 * a21) - a01 * (a10 * a22 - a12 * a20) +
                      a02 * (a10 * a21 - a11 * a20);
    if (std::fabs(det) < 1e-12f) return false;
    const float inv_det = 1.0f / det;
    float r[9];
    r[0] = (a11 * a22 - a12 * a21) * inv_det;
    r[1] = (a02 * a21 - a01 * a22) * inv_det;
    r[2] = (a01 * a12 - a02 * a11) * inv_det;
    r[3] = (a12 * a20 - a10 * a22) * inv_det;
    r[4] = (a00 * a22 - a02 * a20) * inv_det;
    r[5] = (a02 * a10 - a00 * a12) * inv_det;
    r[6] = (a10 * a21 - a11 * a20) * inv_det;
    r[7] = (a01 * a20 - a00 * a21) * inv_det;
    r[8] = (a00 * a11 - a01 * a10) * inv_det;

    const float tx = m[3], ty = m[7], tz = m[11];
    identity(out);
    for (int row = 0; row < 3; ++row) {
        for (int col = 0; col < 3; ++col) out[row * 4 + col] = r[row * 3 + col];
    }
    out[3] = -(r[0] * tx + r[1] * ty + r[2] * tz);
    out[7] = -(r[3] * tx + r[4] * ty + r[5] * tz);
    out[11] = -(r[6] * tx + r[7] * ty + r[8] * tz);
    return true;
}

}  // namespace

W3dHierarchy parse_w3d_hierarchy(const std::vector<uint8_t>& payload) {
    W3dHierarchy out;
    if (payload.size() < 12) {
        out.error = "hierarchy too short";
        return out;
    }
    out.version = rd32(payload.data());
    const uint32_t count = rd32(payload.data() + 4);
    const uint32_t header = rd32(payload.data() + 8);
    if (header < 12 || header > payload.size()) {
        out.error = "bad hierarchy header size";
        return out;
    }
    if (count == 0 || count > 4096) {
        out.error = "implausible bone count";
        return out;
    }
    if (header + static_cast<size_t>(count) * BONE_SIZE != payload.size()) {
        out.error = "bone table does not fill the payload";
        return out;
    }

    out.bones.resize(count);
    for (uint32_t i = 0; i < count; ++i) {
        const uint8_t* p = payload.data() + header + static_cast<size_t>(i) * BONE_SIZE;
        W3dBone& bone = out.bones[i];
        bone.id = rd32(p);
        bone.parent = static_cast<int32_t>(rd32(p + 4));
        if (bone.parent >= static_cast<int32_t>(count)) {
            out.error = "bone parent out of range";
            return out;
        }
        // Only the root may have no parent, and it must be the first bone, so a
        // single forward pass can compose every world transform.
        if (bone.parent < 0 && i != 0) {
            out.error = "non-root bone without a parent";
            return out;
        }
        for (int k = 0; k < 3; ++k) bone.pivot[k] = rdf32(p + 8 + k * 4);
        for (int k = 0; k < 4; ++k) bone.quat[k] = rdf32(p + 20 + k * 4);
        for (int k = 0; k < 16; ++k) bone.matrix[k] = rdf32(p + 36 + k * 4);
    }

    out.rest_world.assign(static_cast<size_t>(count) * 16, 0.0f);
    for (uint32_t i = 0; i < count; ++i) {
        float local[16];
        local_matrix(out.bones[i], local);
        float* world = &out.rest_world[static_cast<size_t>(i) * 16];
        if (out.bones[i].parent < 0) {
            std::memcpy(world, local, sizeof(local));
        } else {
            multiply(&out.rest_world[static_cast<size_t>(out.bones[i].parent) * 16], local,
                     world);
        }
    }
    out.ok = true;
    return out;
}

void inverse_bind_matrix(const W3dHierarchy& hierarchy, size_t bone, float out[16]) {
    identity(out);
    if (!hierarchy.ok || bone >= hierarchy.bones.size()) return;
    const float* world = hierarchy.world(bone);
    if (!world) return;
    if (!invert(world, out)) identity(out);
}

size_t bake_pose(const W3dHierarchy& hierarchy, W3dMesh& mesh,
                 const std::vector<float>& world) {
    if (!hierarchy.ok || mesh.skins.size() != mesh.vertices.size()) return 0;
    if (world.empty() || world.size() % 16 != 0) return 0;
    const size_t bone_count = world.size() / 16;
    size_t moved = 0;
    for (size_t i = 0; i < mesh.vertices.size(); ++i) {
        const W3dSkin& skin = mesh.skins[i];
        if (!skin.any()) continue;
        W3dVertex& v = mesh.vertices[i];
        const float p[3] = {v.px, v.py, v.pz};
        float op[3] = {0, 0, 0};
        float on[3] = {0, 0, 0};
        float total = 0.0f;
        bool any_bone = false;
        for (int k = 0; k < 4; ++k) {
            if (skin.weight[k] <= 0.0f) continue;
            // i0 indexes the mesh's own bone table, which only matches the
            // skeleton order when that table happens to be an identity.
            size_t bone = skin.bone[k];
            if (bone < mesh.bone_remap.size()) bone = mesh.bone_remap[bone];
            if (bone >= bone_count) continue;  // a bad index must not read past the table
            const float* m = world.data() + bone * 16;
            any_bone = true;
            const float w = skin.weight[k];
            for (int r = 0; r < 3; ++r) {
                op[r] += (m[r * 4 + 0] * p[0] + m[r * 4 + 1] * p[1] + m[r * 4 + 2] * p[2] + m[r * 4 + 3]) * w;
                on[r] += (m[r * 4 + 0] * v.nx + m[r * 4 + 1] * v.ny + m[r * 4 + 2] * v.nz) * w;
            }
            total += w;
        }
        if (!any_bone || total <= 1e-6f) continue;
        v.px = op[0] / total;
        v.py = op[1] / total;
        v.pz = op[2] / total;
        v.nx = on[0] / total;
        v.ny = on[1] / total;
        v.nz = on[2] / total;
        const float len = std::sqrt(v.nx * v.nx + v.ny * v.ny + v.nz * v.nz);
        if (len > 1e-6f) {
            v.nx /= len;
            v.ny /= len;
            v.nz /= len;
        }
        ++moved;
    }
    if (moved > 0) {
        // Refresh the measured box so callers see model-space numbers.
        for (int a = 0; a < 3; ++a) {
            mesh.data_min[a] = 1e30f;
            mesh.data_max[a] = -1e30f;
        }
        for (const auto& v : mesh.vertices) {
            const float p[3] = {v.px, v.py, v.pz};
            for (int a = 0; a < 3; ++a) {
                if (p[a] < mesh.data_min[a]) mesh.data_min[a] = p[a];
                if (p[a] > mesh.data_max[a]) mesh.data_max[a] = p[a];
            }
        }
    }
    return moved;
}

size_t bake_rest_pose(const W3dHierarchy& hierarchy, W3dMesh& mesh) {
    return bake_pose(hierarchy, mesh, hierarchy.rest_world);
}

bool animated_world(const W3dHierarchy& hierarchy,
                    const std::vector<std::array<float, 4>>& delta,
                    std::vector<float>& out) {
    if (!hierarchy.ok || hierarchy.bones.empty()) return false;
    const size_t count = hierarchy.bones.size();
    out.assign(count * 16, 0.0f);
    std::vector<char> done(count, 0);

    // Bones are not guaranteed to be stored parents-first, so resolve in
    // passes: a bone can be composed as soon as its parent is.
    for (size_t pass = 0; pass < count; ++pass) {
        bool progress = false;
        for (size_t i = 0; i < count; ++i) {
            if (done[i]) continue;
            const int parent = hierarchy.bones[i].parent;
            const bool has_parent = parent >= 0 && static_cast<size_t>(parent) < count;
            if (has_parent && !done[static_cast<size_t>(parent)]) continue;

            float quat[4] = {hierarchy.bones[i].quat[0], hierarchy.bones[i].quat[1],
                             hierarchy.bones[i].quat[2], hierarchy.bones[i].quat[3]};
            if (i < delta.size()) {
                const auto& d = delta[i];
                if (d[0] != 0.0f || d[1] != 0.0f || d[2] != 0.0f || d[3] != 1.0f) {
                    float composed[4];
                    quat_multiply(quat, d.data(), composed);
                    std::memcpy(quat, composed, sizeof(quat));
                }
            }

            float local[16];
            local_matrix(hierarchy.bones[i].pivot, quat, local);
            if (has_parent) {
                multiply(&out[static_cast<size_t>(parent) * 16], local,
                         &out[i * 16]);
            } else {
                std::memcpy(&out[i * 16], local, sizeof(local));
            }
            done[i] = 1;
            progress = true;
        }
        if (!progress) break;
    }

    // A malformed parent chain must not zero the model out: fall back to rest.
    if (hierarchy.rest_world.size() >= count * 16) {
        for (size_t i = 0; i < count; ++i) {
            if (!done[i]) std::memcpy(&out[i * 16], &hierarchy.rest_world[i * 16], sizeof(float) * 16);
        }
    }
    return true;
}

bool write_hierarchy_obj(const W3dHierarchy& hierarchy, const std::string& path) {
    if (!hierarchy.ok) return false;
    std::ofstream out(path);
    if (!out) return false;
    out << "# W3DHierarchy skeleton, one line segment per bone\n";
    for (size_t i = 0; i < hierarchy.bones.size(); ++i) {
        const W3dBone& bone = hierarchy.bones[i];
        const float* w = hierarchy.world(i);
        std::vector<float> parent_pos(3, 0.0f);
        std::vector<float> self_pos{w[3], w[7], w[11]};
        if (bone.parent >= 0) {
            const float* pw = hierarchy.world(static_cast<size_t>(bone.parent));
            parent_pos = {pw[3], pw[7], pw[11]};
        }
        out << "v " << parent_pos[0] << ' ' << parent_pos[1] << ' ' << parent_pos[2] << '\n';
        out << "v " << self_pos[0] << ' ' << self_pos[1] << ' ' << self_pos[2] << '\n';
        const size_t base = i * 2 + 1;
        out << "l " << base << ' ' << (base + 1) << '\n';
    }
    return true;
}

}  // namespace ra3
