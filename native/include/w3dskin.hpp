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
 * One animation clip: a name plus the decoded quaternions for every bone it
 * drives.
 *
 * `tracks[bone]` holds `frames * 4` floats, empty when the clip leaves that
 * bone at its rest rotation. `loop` is the runtime's hint: construction
 * animations play once and hold, doors and idles repeat.
 */
struct W3dClip {
    std::string name;
    uint32_t frames = 0;
    float fps = 24.0f;
    bool loop = true;
    std::vector<std::vector<float>> tracks;  // per bone, frames * 4 quaternion
    /**
     * Translation channels, `3 * frames` floats per bone, zero when the bone
     * has no scalar track. Component order is X/Y/Z from block field +4.
     */
    std::vector<std::vector<float>> offsets;  // per bone
    /** Number of scalar channels seen while parsing (diagnostic). */
    uint32_t translations = 0;

    /** True when the clip name says this is a build-up animation. */
    bool is_build() const {
        return name.find("_BLD") != std::string::npos ||
               name.find("_BUILD") != std::string::npos;
    }
};

/**
 * A mesh, its skeleton and every clip that can drive it.
 *
 * The three records are parsed once; each clip's quaternion channels are
 * decoded once into `tracks[bone]`. Posing a frame is then pure arithmetic:
 * compose the bone worlds, skin the bind vertices, convert to the Y-up scene
 * layout the renderer uses.
 *
 * `mesh.vertices` is never modified - `bind` holds the untouched bone-space
 * positions, so any frame of any clip can be produced in any order.
 */
struct W3dSkinnedModel {
    bool ok = false;
    std::string error;

    W3dMesh mesh;
    W3dHierarchy hierarchy;
    std::vector<W3dClip> clips;

    /** Bone-space vertex positions, taken before any skinning. */
    std::vector<W3dVertex> bind;

    /** Vertical offset applied so the model rests on the scene floor. */
    float baseline = 0.0f;

    /** Scratch space reused by skin_frame, keeps pose calls allocation free. */
    mutable std::vector<float> world;

    bool animated() const { return !clips.empty(); }
    size_t bone_count() const { return hierarchy.bones.size(); }
    size_t vertex_count() const { return bind.size(); }

    /** Index of the first clip with that name, -1 when absent. */
    int clip_index(const std::string& name) const;
    /** First clip that is not a build-up animation, -1 when there is none. */
    int idle_clip() const;
};

/**
 * Parses the payloads and prepares the bind pose plus decoded tracks.
 *
 * `hier_payload` may be empty: a rigid mesh still loads, it simply never
 * animates. `clip_payloads` carries the raw `W3DAnimation` payloads; their
 * names are supplied separately because the pack stores them in its table.
 */
bool build_skinned_model(const std::vector<uint8_t>& mesh_payload,
                         const std::vector<uint8_t>& hier_payload,
                         const std::vector<std::vector<uint8_t>>& clip_payloads,
                         const std::vector<std::string>& clip_names,
                         W3dSkinnedModel& out);

/** Convenience wrapper for the single-clip case (old model packs). */
bool build_skinned_model(const std::vector<uint8_t>& mesh_payload,
                         const std::vector<uint8_t>& hier_payload,
                         const std::vector<uint8_t>& anim_payload,
                         W3dSkinnedModel& out);

/**
 * Same, but from a mesh that is already parsed and merged.
 *
 * A construction prop arrives as one record per material, and only the merged
 * mesh has every vertex of it; skinning the first record alone animates a
 * corner of the cage and leaves the rest behind.
 */
bool build_skinned_model(W3dMesh mesh,
                         const std::vector<uint8_t>& hier_payload,
                         const std::vector<std::vector<uint8_t>>& clip_payloads,
                         const std::vector<std::string>& clip_names,
                         W3dSkinnedModel& out);

/** Applies `frame` of `clip` (clamped) and writes 8 floats per vertex. */
bool skin_frame(const W3dSkinnedModel& model, size_t clip, uint32_t frame,
                std::vector<float>& out);

/** Writes the untouched bind pose in the same layout, for reference frames. */
bool skin_rest(const W3dSkinnedModel& model, std::vector<float>& out);

/** Lowest Y of the bind pose, measured after the rest pose is composed. */
float bind_baseline(const W3dSkinnedModel& model);

/**
 * Selects how translation channels enter the bone chain for `skin_frame`.
 * 0 = ignore, 1 = pivot + offset, 2 = replace pivot, 3 = OpenSAGE order.
 * A process-wide switch keeps the JNI surface small while the semantics are
 * still being checked on the device.
 */
void set_translation_mode(int mode);

}  // namespace ra3
