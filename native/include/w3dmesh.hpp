#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace ra3 {

// One decoded vertex, already normalised out of whatever the declaration asks
// for (floats stay floats, 4u8n colour gets expanded to 0..1).
struct W3dVertex {
    float px = 0, py = 0, pz = 0;
    float nx = 0, ny = 1, nz = 0;
    float u = 0, v = 0;
};

// One vertex's skin binding, straight from the i0 / w0 streams. Weights are
// already normalised to 0..1. Every vertex seen so far binds to a single bone
// at weight 255 (rigid), but the four slots are kept so animated parts can be
// handled later without re-reading the payload.
struct W3dSkin {
    uint8_t bone[4] = {0, 0, 0, 0};
    float weight[4] = {0, 0, 0, 0};
    bool any() const { return weight[0] > 0 || weight[1] > 0 || weight[2] > 0 || weight[3] > 0; }
};

struct W3dMesh {
    bool ok = false;
    std::string error;

    // Container header (see docs/W3D_MESH_FORMAT.md).
    uint32_t mesh_count = 0;
    uint32_t triangle_count = 0;
    uint32_t header_size = 0;
    uint32_t vertex_count = 0;
    uint32_t stride = 0;
    float bbox_min[3] = {0, 0, 0};
    float bbox_max[3] = {0, 0, 0};
    float radius = 0;

    std::string declaration;          // "p0:00:3f32 p1:0C:3f32 ..."
    std::string shader;               // "BuildingsSoviet.fx"
    std::vector<std::string> params;  // "DiffuseTexture" ...

    std::vector<W3dVertex> vertices;
    std::vector<W3dSkin> skins;  // empty when the mesh is not skinned
    std::vector<uint32_t> indices;

    // Per-mesh bone table, located through the vertex section header (count at
    // +0x14, offset at +0x18). A vertex's i0 is an index into THIS table, not
    // into the skeleton: the airfield maps 0..23 onto bone 0 and bones 5..27,
    // deliberately skipping its four yawed corner towers, and the Soviet anti
    // vehicle infantry maps 0..20 onto bone 0, 1 and 3..21 so bone 2 is skipped
    // entirely. Empty when the record has no table.
    std::vector<uint16_t> bone_remap;

    // Bounding box measured from the actual vertex data, which can differ from
    // the header box because the header covers the whole skinned skeleton.
    float data_min[3] = {0, 0, 0};
    float data_max[3] = {0, 0, 0};
};

// Parses a W3DMesh record payload as stored in static.bin. The layout was
// reverse engineered; every offset is validated so a truncated or unrelated
// blob fails cleanly instead of reading out of bounds.
W3dMesh parse_w3d_mesh(const std::vector<uint8_t>& payload);

// Writes a Wavefront OBJ (+ companion MTL naming the same texture) so the mesh
// can be inspected in any external viewer.
bool write_obj(const W3dMesh& mesh, const std::string& path, const std::string& mtl_name);

}  // namespace ra3
