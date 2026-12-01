#include "w3dskin.hpp"

#include <cmath>
#include <cstring>

namespace ra3 {
namespace {

/** Same Y-up conversion the JNI mesh path uses, so both agree on orientation. */
inline void pack_vertex(const W3dVertex& v, float baseline, float* out) {
    out[0] = v.px;
    out[1] = v.pz - baseline;
    out[2] = -v.py;
    out[3] = v.nx;
    out[4] = v.nz;
    out[5] = -v.ny;
    out[6] = v.u;
    out[7] = v.v;
}

/**
 * Skins `bind` with the given bone worlds and packs the result.
 *
 * Mirrors `bake_pose` in w3dhierarchy.cpp, but writes into a separate buffer so
 * the bind pose stays intact and frames can be produced out of order.
 */
void skin_into(const W3dSkinnedModel& model, const std::vector<float>& world,
               float baseline, std::vector<float>& out) {
    const size_t count = model.bind.size();
    out.resize(count * 8);
    const float* w = world.empty() ? nullptr : world.data();
    const size_t bone_count = world.size() / 16;
    const bool skinned = w != nullptr && model.mesh.skins.size() == count;

    for (size_t i = 0; i < count; ++i) {
        const W3dVertex& src = model.bind[i];
        float* dst = &out[i * 8];
        if (!skinned) {
            pack_vertex(src, baseline, dst);
            continue;
        }
        const W3dSkin& skin = model.mesh.skins[i];
        if (!skin.any()) {
            pack_vertex(src, baseline, dst);
            continue;
        }
        const float p[3] = {src.px, src.py, src.pz};
        float op[3] = {0, 0, 0};
        float on[3] = {0, 0, 0};
        float total = 0.0f;
        for (int k = 0; k < 4; ++k) {
            if (skin.weight[k] <= 0.0f) continue;
            // i0 indexes the mesh's own table, which is not the skeleton order.
            size_t bone = skin.bone[k];
            if (bone < model.mesh.bone_remap.size()) bone = model.mesh.bone_remap[bone];
            if (bone >= bone_count) continue;
            const float* m = w + bone * 16;
            const float wgt = skin.weight[k];
            for (int r = 0; r < 3; ++r) {
                op[r] += (m[r * 4 + 0] * p[0] + m[r * 4 + 1] * p[1] + m[r * 4 + 2] * p[2] +
                          m[r * 4 + 3]) * wgt;
                on[r] += (m[r * 4 + 0] * src.nx + m[r * 4 + 1] * src.ny +
                          m[r * 4 + 2] * src.nz) * wgt;
            }
            total += wgt;
        }
        if (total <= 1e-6f) {
            pack_vertex(src, baseline, dst);
            continue;
        }
        W3dVertex posed;
        posed.px = op[0] / total;
        posed.py = op[1] / total;
        posed.pz = op[2] / total;
        posed.nx = on[0] / total;
        posed.ny = on[1] / total;
        posed.nz = on[2] / total;
        const float len = std::sqrt(posed.nx * posed.nx + posed.ny * posed.ny +
                                    posed.nz * posed.nz);
        if (len > 1e-6f) {
            posed.nx /= len;
            posed.ny /= len;
            posed.nz /= len;
        }
        posed.u = src.u;
        posed.v = src.v;
        pack_vertex(posed, baseline, dst);
    }
}

}  // namespace

float bind_baseline(const W3dSkinnedModel& model) {
    if (model.bind.empty()) return 0.0f;
    // Measure the rest pose, not the raw bind vertices: the parts only land in
    // their real places once the skeleton has been applied.
    std::vector<float> scratch;
    static const std::vector<float> kNone;
    const std::vector<float>& rest = model.hierarchy.ok ? model.hierarchy.rest_world : kNone;
    skin_into(model, rest, 0.0f, scratch);
    float lowest = 0.0f;
    bool first = true;
    for (size_t i = 0; i < model.bind.size(); ++i) {
        const float y = scratch[i * 8 + 1];  // Y-up height
        if (first || y < lowest) {
            lowest = y;
            first = false;
        }
    }
    return first ? 0.0f : lowest;
}

bool build_skinned_model(const std::vector<uint8_t>& mesh_payload,
                         const std::vector<uint8_t>& hier_payload,
                         const std::vector<uint8_t>& anim_payload,
                         W3dSkinnedModel& out) {
    out = W3dSkinnedModel{};
    out.mesh = parse_w3d_mesh(mesh_payload);
    if (!out.mesh.ok) {
        out.error = out.mesh.error.empty() ? "mesh parse failed" : out.mesh.error;
        return false;
    }
    if (!hier_payload.empty()) out.hierarchy = parse_w3d_hierarchy(hier_payload);
    if (!anim_payload.empty()) out.animation = parse_animation(anim_payload);

    out.bind = out.mesh.vertices;

    const size_t bones = out.hierarchy.bones.size();
    out.tracks.assign(bones, {});
    for (const auto& channel : out.animation.channels) {
        if (channel.pivot >= bones) continue;         // channel names a bone we do not have
        if (!out.tracks[channel.pivot].empty()) continue;
        out.tracks[channel.pivot] = decode_channel(channel);
    }

    out.baseline = bind_baseline(out);
    out.ok = true;
    return true;
}

bool skin_rest(const W3dSkinnedModel& model, std::vector<float>& out) {
    if (!model.ok) return false;
    const std::vector<float> empty;
    const std::vector<float>& rest = model.hierarchy.ok ? model.hierarchy.rest_world : empty;
    skin_into(model, rest, model.baseline, out);
    return true;
}

bool skin_frame(const W3dSkinnedModel& model, uint32_t frame, std::vector<float>& out) {
    if (!model.ok) return false;
    if (!model.animated()) return skin_rest(model, out);

    const size_t bones = model.hierarchy.bones.size();
    std::vector<std::array<float, 4>> delta(bones, std::array<float, 4>{0.0f, 0.0f, 0.0f, 1.0f});
    for (size_t b = 0; b < bones; ++b) {
        const std::vector<float>& track = model.tracks[b];
        if (track.size() < 8) continue;
        size_t index = frame;
        const size_t frames = track.size() / 4;
        if (index >= frames) index = frames - 1;
        const float* q = &track[index * 4];
        delta[b] = {q[0], q[1], q[2], q[3]};
    }
    if (!animated_world(model.hierarchy, delta, model.world)) return skin_rest(model, out);
    skin_into(model, model.world, model.baseline, out);
    return true;
}

}  // namespace ra3
