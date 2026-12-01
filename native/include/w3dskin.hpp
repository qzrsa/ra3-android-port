#pragma once

#include <array>
#include <cstdint>
#include <string>
#include <vector>

#include "w3danim.hpp"
#include "w3dhierarchy.hpp"
#include "w3dmesh.hpp"

namespace ra3 {

/**
 * A mesh, its skeleton and one animation, prepared for per-frame playback.
 *
 * The three records are parsed once; every animated quaternion channel is
 * decoded once into `tracks[bone]` (frames * 4 floats). Posing a frame is then
 * pure arithmetic: compose the bone worlds, skin the bind vertices, convert to
 * the Y-up scene layout the renderer uses.
 *
 * `mesh.vertices` is never modified - `bind` holds the untouched bone-space
 * positions, so any frame can be produced in any order.
 */
struct W3dSkinnedModel {
    bool ok = false;
    std::string error;

    W3dMesh mesh;
    W3dHierarchy hierarchy;
    W3dAnimation animation;

    /** Bone-space vertex positions, taken before any skinning. */
    std::vector<W3dVertex> bind;

    /** Decoded quaternions per bone: frames * 4 floats, empty when not animated. */
    std::vector<std::vector<float>> tracks;

    /** Vertical offset applied so the model rests on the scene floor. */
    float baseline = 0.0f;

    /** Scratch space reused by skin_frame, keeps pose calls allocation free. */
    mutable std::vector<float> world;

    bool animated() const { return animation.frames > 1 && !tracks.empty(); }
    uint32_t frames() const { return animation.frames ? animation.frames : 1; }
    float fps() const { return animation.fps > 0.0f ? animation.fps : 24.0f; }
    size_t bone_count() const { return hierarchy.bones.size(); }
    size_t vertex_count() const { return bind.size(); }
};

/**
 * Parses the three payloads and prepares the bind pose plus decoded tracks.
 *
 * `hier_payload` and `anim_payload` may be empty: a rigid mesh still loads, it
 * simply never animates. A mesh without skin data keeps its vertices as-is.
 */
bool build_skinned_model(const std::vector<uint8_t>& mesh_payload,
                         const std::vector<uint8_t>& hier_payload,
                         const std::vector<uint8_t>& anim_payload,
                         W3dSkinnedModel& out);

/** Applies `frame` (clamped to the track length) and writes 8 floats per vertex. */
bool skin_frame(const W3dSkinnedModel& model, uint32_t frame, std::vector<float>& out);

/** Writes the untouched bind pose in the same layout, for reference frames. */
bool skin_rest(const W3dSkinnedModel& model, std::vector<float>& out);

/** Lowest Z of the bind pose, measured after the rest pose is composed. */
float bind_baseline(const W3dSkinnedModel& model);

}  // namespace ra3
