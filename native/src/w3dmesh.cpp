#include "w3dmesh.hpp"

#include <cmath>
#include <cstdio>
#include <cstring>

namespace ra3 {
namespace {

uint32_t rd32(const uint8_t* p) {
    return static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8) |
           (static_cast<uint32_t>(p[2]) << 16) | (static_cast<uint32_t>(p[3]) << 24);
}

float rdf32(const uint8_t* p) {
    const uint32_t bits = rd32(p);
    float value = 0;
    std::memcpy(&value, &bits, 4);
    return value;
}

struct DeclSlot {
    bool present = false;
    uint32_t offset = 0;
    uint32_t count = 0;
    char kind = 'f';      // 'f' float32, 'u' u8, 's' s16 ...
    bool normalized = false;
};

// "p0:00:3f32" -> name "p0", byte offset 0x00, 3 floats. The trailing token is
// <count><type>, where type is f32 / u8 / u8n (normalised) / u16 ...
bool parse_token(const std::string& token, std::string& name, DeclSlot& slot) {
    const size_t c1 = token.find(':');
    if (c1 == std::string::npos) return false;
    const size_t c2 = token.find(':', c1 + 1);
    if (c2 == std::string::npos) return false;
    name = token.substr(0, c1);
    slot.offset = static_cast<uint32_t>(std::strtoul(token.substr(c1 + 1, c2 - c1 - 1).c_str(), nullptr, 16));
    const std::string type = token.substr(c2 + 1);
    if (type.empty()) return false;
    size_t pos = 0;
    slot.count = 0;
    while (pos < type.size() && type[pos] >= '0' && type[pos] <= '9') {
        slot.count = slot.count * 10 + static_cast<uint32_t>(type[pos] - '0');
        ++pos;
    }
    if (slot.count == 0 || pos >= type.size()) return false;
    slot.kind = type[pos];
    slot.normalized = type.find('n', pos) != std::string::npos;
    slot.present = true;
    return true;
}

// Reads one component out of a vertex and converts it to float.
float read_component(const uint8_t* base, const DeclSlot& slot, uint32_t component) {
    const uint8_t* p = base + slot.offset;
    switch (slot.kind) {
        case 'f':
            return rdf32(p + component * 4);
        case 'u': {
            const uint8_t raw = p[component];
            return slot.normalized ? static_cast<float>(raw) / 255.0f : static_cast<float>(raw);
        }
        case 's': {
            const uint16_t raw = static_cast<uint16_t>(p[component * 2] | (p[component * 2 + 1] << 8));
            return slot.normalized ? static_cast<float>(raw) / 65535.0f : static_cast<float>(raw);
        }
        default:
            return 0.0f;
    }
}

}  // namespace

W3dMesh parse_w3d_mesh(const std::vector<uint8_t>& payload) {
    W3dMesh mesh;
    const uint8_t* d = payload.data();
    const size_t n = payload.size();
    if (n < 128) {
        mesh.error = "payload too small";
        return mesh;
    }

    // --- container header -------------------------------------------------
    const uint32_t vertex_section = rd32(d + 0x04);
    mesh.mesh_count = rd32(d + 0x08);
    for (int i = 0; i < 3; ++i) mesh.bbox_min[i] = rdf32(d + 0x0C + i * 4);
    for (int i = 0; i < 3; ++i) mesh.bbox_max[i] = rdf32(d + 0x18 + i * 4);
    mesh.radius = rdf32(d + 0x24);
    mesh.triangle_count = rd32(d + 0x34);
    mesh.header_size = rd32(d + 0x38);
    const uint32_t material_offset = rd32(d + 0x40);
    const uint32_t material_params = rd32(d + 0x4C);
    const uint32_t material_param_table = rd32(d + 0x50);

    // Static (unskinned) parts report 0 here; skinned bodies report the number
    // of mesh chunks they were compiled into. Anything larger is a parse error.
    if (mesh.mesh_count > 64) {
        mesh.error = "unsupported mesh count";
        return mesh;
    }
    if (mesh.header_size < 0x40 || mesh.header_size > n) {
        mesh.error = "bad header size field";
        return mesh;
    }
    if (mesh.triangle_count == 0 || mesh.triangle_count > 400000) {
        mesh.error = "bad triangle count";
        return mesh;
    }

    // --- index buffer -----------------------------------------------------
    // Each triangle is preceded by a 24-byte collision plane record
    // ([u32 3][u32 index offset][float4 plane]) that points at its 3 indices,
    // so the index block starts right after the last plane record.
    const size_t plane_bytes = static_cast<size_t>(mesh.triangle_count) * 24;
    const size_t index_offset = mesh.header_size + plane_bytes;
    const size_t index_count = static_cast<size_t>(mesh.triangle_count) * 3;
    if (index_offset + index_count * 4 > n) {
        mesh.error = "index buffer out of range";
        return mesh;
    }
    mesh.indices.resize(index_count);
    const uint8_t* idx = d + index_offset;
    for (size_t i = 0; i < index_count; ++i) mesh.indices[i] = rd32(idx + i * 4);

    // --- vertex section header -------------------------------------------
    if (vertex_section + 28 > n) {
        mesh.error = "vertex section out of range";
        return mesh;
    }
    mesh.vertex_count = rd32(d + vertex_section);
    mesh.stride = rd32(d + vertex_section + 4);
    const uint32_t vertex_data = rd32(d + vertex_section + 8);
    const uint32_t decl_offset = rd32(d + vertex_section + 16);
    if (mesh.vertex_count == 0 || mesh.vertex_count > 4000000) {
        mesh.error = "bad vertex count";
        return mesh;
    }
    if (mesh.stride < 12 || mesh.stride > 256) {
        mesh.error = "bad vertex stride";
        return mesh;
    }
    if (static_cast<size_t>(vertex_data) + static_cast<size_t>(mesh.vertex_count) * mesh.stride > n) {
        mesh.error = "vertex buffer out of range";
        return mesh;
    }
    if (decl_offset < n) {
        const char* text = reinterpret_cast<const char*>(d + decl_offset);
        size_t len = 0;
        while (decl_offset + len < n && text[len] != '\0') ++len;
        mesh.declaration.assign(text, len);

        // --- per-mesh bone table -----------------------------------------
        // A u16 table maps every i0 value onto a skeleton bone. It is not an
        // identity: the allied airfield lists 24 entries (bone 0, then 5..27) so
        // its cross shaped apron lands on bone 8 instead of the yawed corner
        // tower it would otherwise hit. Applying i0 directly rotates that apron
        // 90 degrees about a corner and throws it out to x = -106.
        //
        // The vertex section header states where the table lives - entry count
        // at +0x14, byte offset at +0x18 - and that is the only form to trust.
        // Earlier builds guessed the table from the declaration tail instead
        // (declaration + NUL, rounded up to four bytes). Buildings survived that
        // guess because their declaration sits in the middle of the record, but
        // every character rig puts the declaration LAST: the guess ran off the
        // end of the payload, the table was dropped, and i0 fell through raw.
        // SovietAntiVehicleInfantry's table is 0, 1, 3, 4 .. 21 - it skips bone
        // 2, which sits nine units off to the side - so raw i0 bound the torso
        // to that bone and the soldier came out with one limb flung clear of the
        // body. See docs/W3D_MESH_FORMAT.md section 7b.
        const uint32_t table_count = rd32(d + vertex_section + 20);
        const uint32_t table_offset = rd32(d + vertex_section + 24);
        auto read_explicit = [&]() -> std::vector<uint16_t> {
            if (table_count == 0 || table_count > 1024) return {};
            // The table follows the declaration, which never precedes the
            // vertex data in the records seen so far; anything pointing back
            // into the vertices is a misparse.
            if (table_offset < mesh.header_size) return {};
            if (static_cast<size_t>(table_offset) + table_count * 2u > n) return {};
            std::vector<uint16_t> remap(table_count);
            for (uint32_t i = 0; i < table_count; ++i) {
                remap[i] = static_cast<uint16_t>(d[table_offset + i * 2] |
                                                 (d[table_offset + i * 2 + 1] << 8));
            }
            // Bone indices travel as a u8 stream, so nothing above 255 is real.
            for (uint16_t bone : remap) {
                if (bone > 255) return {};
            }
            return remap;
        };
        // Fallback for records whose header fields do not describe a table: the
        // old tail guess, kept so a partial parse still degrades gracefully.
        auto read_tail = [&](size_t table) -> std::vector<uint16_t> {
            if (table >= n || (n - table) < 2 || (n - table) > 1024) return {};
            const uint32_t count = static_cast<uint32_t>((n - table) / 2);
            std::vector<uint16_t> remap(count);
            for (uint32_t i = 0; i < count; ++i) {
                remap[i] = static_cast<uint16_t>(d[table + i * 2] | (d[table + i * 2 + 1] << 8));
            }
            while (remap.size() > 1 && remap.back() == 0) remap.pop_back();
            for (size_t i = 0; i < remap.size(); ++i) {
                if (remap[i] > 255) return {};
                if (i > 0 && remap[i] < remap[i - 1]) return {};
            }
            return remap;
        };
        std::vector<uint16_t> remap = read_explicit();
        if (remap.empty()) {
            const size_t raw = decl_offset + len + 1;
            const size_t aligned = (raw + 3) & ~static_cast<size_t>(3);
            remap = read_tail(aligned);
            if (remap.empty() && aligned != raw) remap = read_tail(raw);
        }
        if (!remap.empty()) mesh.bone_remap = std::move(remap);
    }

    // --- vertex declaration ----------------------------------------------
    DeclSlot pos, nrm, uv, bidx, bwgt;
    {
        std::string name;
        size_t begin = 0;
        while (begin < mesh.declaration.size()) {
            size_t end = mesh.declaration.find(' ', begin);
            if (end == std::string::npos) end = mesh.declaration.size();
            const std::string token = mesh.declaration.substr(begin, end - begin);
            DeclSlot slot;
            if (parse_token(token, name, slot)) {
                if (name == "p0") pos = slot;
                else if (name == "n0") nrm = slot;
                else if (name == "t0") uv = slot;
                else if (name == "i0") bidx = slot;
                else if (name == "w0") bwgt = slot;
            }
            begin = end + 1;
        }
    }
    if (!pos.present) {
        mesh.error = "declaration has no p0 stream";
        return mesh;
    }
    if (pos.offset + pos.count * 4 > mesh.stride ||
        (nrm.present && nrm.offset + nrm.count * 4 > mesh.stride) ||
        (uv.present && uv.offset + uv.count * 4 > mesh.stride) ||
        (bidx.present && bidx.offset + bidx.count > mesh.stride) ||
        (bwgt.present && bwgt.offset + bwgt.count > mesh.stride)) {
        mesh.error = "declaration exceeds stride";
        return mesh;
    }
    // Two bindings live in these payloads. A unit is smoothly skinned: i0 plus
    // a w0 weight stream, four bones per vertex. Most buildings, walls, miners
    // and vehicles are rigidly bound instead - i0 alone, one bone per vertex,
    // weight implicitly 1.0. Ignoring that second form leaves every part in its
    // bone's local space, which is why the Soviet crane drew as a flat pile:
    // its vertices sit in a 37-unit slab even though the header declares a
    // 53-unit tall body. Treating i0-only as "no skin" was the bug.
    const bool rigid = bidx.present && !bwgt.present && bidx.count == 4;
    const bool skinned = (bidx.present && bwgt.present && bidx.count == 4 && bwgt.count == 4)
                         || rigid;
    if (skinned) mesh.skins.resize(mesh.vertex_count);

    mesh.vertices.resize(mesh.vertex_count);
    for (uint32_t i = 0; i < mesh.vertex_count; ++i) {
        const uint8_t* v = d + vertex_data + static_cast<size_t>(i) * mesh.stride;
        W3dVertex out;
        out.px = read_component(v, pos, 0);
        out.py = read_component(v, pos, 1);
        out.pz = read_component(v, pos, 2);
        if (nrm.present) {
            out.nx = read_component(v, nrm, 0);
            out.ny = read_component(v, nrm, 1);
            out.nz = read_component(v, nrm, 2);
            const float len = std::sqrt(out.nx * out.nx + out.ny * out.ny + out.nz * out.nz);
            if (len > 1e-6f) {
                out.nx /= len;
                out.ny /= len;
                out.nz /= len;
            }
        }
        if (uv.present) {
            out.u = read_component(v, uv, 0);
            out.v = read_component(v, uv, 1);
        }
        mesh.vertices[i] = out;

        if (skinned) {
            W3dSkin skin;
            if (rigid) {
                // The whole vertex belongs to i0[0]; the other three slots are
                // padding in the record and carry noise.
                skin.bone[0] = v[bidx.offset];
                skin.weight[0] = 1.0f;
                for (int k = 1; k < 4; ++k) {
                    skin.bone[k] = 0;
                    skin.weight[k] = 0.0f;
                }
                mesh.skins[i] = skin;
                continue;
            }
            float total = 0.0f;
            for (int k = 0; k < 4; ++k) {
                skin.bone[k] = v[bidx.offset + k];
                // w0 is a normalised u8 stream: 255 -> 1.0.
                skin.weight[k] = bwgt.normalized ? static_cast<float>(v[bwgt.offset + k]) / 255.0f
                                                : static_cast<float>(v[bwgt.offset + k]);
                total += skin.weight[k];
            }
            // Some payloads store weights that do not add up to exactly one;
            // normalise so the baker never shrinks or grows a part.
            if (total > 1e-4f && (total < 0.999f || total > 1.001f)) {
                for (int k = 0; k < 4; ++k) skin.weight[k] /= total;
            }
            mesh.skins[i] = skin;
        }
    }

    // A table that cannot cover the i0 values it is supposed to index is not a
    // bone table (some records fill the tail with other data) - drop it rather
    // than index out of range while baking.
    if (skinned && !mesh.bone_remap.empty()) {
        uint32_t max_bone = 0;
        for (const W3dSkin& skin : mesh.skins) {
            for (int k = 0; k < 4; ++k) {
                if (skin.weight[k] > 0.0f && skin.bone[k] > max_bone) max_bone = skin.bone[k];
            }
        }
        if (max_bone >= mesh.bone_remap.size()) mesh.bone_remap.clear();
    }

    // Index validation: a wrong layout shows up immediately as out-of-range ids.
    for (uint32_t index : mesh.indices) {
        if (index >= mesh.vertex_count) {
            mesh.error = "index exceeds vertex count";
            return mesh;
        }
    }

    for (int i = 0; i < 3; ++i) {
        mesh.data_min[i] = 1e30f;
        mesh.data_max[i] = -1e30f;
    }
    for (const auto& v : mesh.vertices) {
        const float p[3] = {v.px, v.py, v.pz};
        for (int i = 0; i < 3; ++i) {
            if (p[i] < mesh.data_min[i]) mesh.data_min[i] = p[i];
            if (p[i] > mesh.data_max[i]) mesh.data_max[i] = p[i];
        }
    }

    // --- material block ---------------------------------------------------
    if (material_offset + 4 < n) {
        const char* text = reinterpret_cast<const char*>(d + material_offset);
        size_t len = 0;
        while (material_offset + len < n && text[len] != '\0' && len < 128) ++len;
        mesh.shader.assign(text, len);
    }
    if (material_params > 0 && material_params < 64 &&
        material_param_table + material_params * 4 <= n) {
        for (uint32_t i = 0; i < material_params; ++i) {
            const uint32_t rec = rd32(d + material_param_table + i * 4);
            if (rec + 16 > n) continue;
            const uint32_t text_len = rd32(d + rec + 4);
            const uint32_t text_off = rd32(d + rec + 8);
            if (text_off + text_len > n || text_len > 64) continue;
            mesh.params.emplace_back(reinterpret_cast<const char*>(d + text_off), text_len);
        }
    }

    mesh.ok = true;
    return mesh;
}

bool write_obj(const W3dMesh& mesh, const std::string& path, const std::string& mtl_name) {
    FILE* f = std::fopen(path.c_str(), "wb");
    if (!f) return false;
    if (!mtl_name.empty()) {
        std::fprintf(f, "mtllib %s\n", mtl_name.c_str());
        std::fprintf(f, "usemtl ra3\n");
    }
    for (const auto& v : mesh.vertices) {
        std::fprintf(f, "v %.6f %.6f %.6f\n", v.px, v.py, v.pz);
    }
    for (const auto& v : mesh.vertices) {
        std::fprintf(f, "vn %.6f %.6f %.6f\n", v.nx, v.ny, v.nz);
    }
    for (const auto& v : mesh.vertices) {
        std::fprintf(f, "vt %.6f %.6f\n", v.u, 1.0f - v.v);
    }
    for (size_t i = 0; i + 2 < mesh.indices.size(); i += 3) {
        const uint32_t a = mesh.indices[i] + 1;
        const uint32_t b = mesh.indices[i + 1] + 1;
        const uint32_t c = mesh.indices[i + 2] + 1;
        std::fprintf(f, "f %u/%u/%u %u/%u/%u %u/%u/%u\n", a, a, a, b, b, b, c, c, c);
    }
    std::fclose(f);
    return true;
}

}  // namespace ra3
