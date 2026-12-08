#include "big_archive.hpp"
#include "refpack.hpp"
#include "tga.hpp"
#include "map_file.hpp"
#include "csf.hpp"
#include "w3dmesh.hpp"
#include "w3dhierarchy.hpp"
#include "w3dskin.hpp"
#include "dds.hpp"

#include <algorithm>
#include <cctype>
#include <cstring>
#include <fstream>
#include <map>
#include <mutex>

#include <jni.h>
#include <android/log.h>

#include <sstream>
#include <string>
#include <vector>

namespace {

std::string to_string(JNIEnv* env, jstring value);

std::string g_terrain_key;
ra3::TerrainData g_terrain;

const ra3::TerrainData* load_terrain(JNIEnv* env, jstring map_big, jstring map_name,
                                     jstring terrain_big) {
    const std::string big_path = to_string(env, map_big);
    const std::string entry_name = to_string(env, map_name);
    const std::string tex_path = terrain_big ? to_string(env, terrain_big) : std::string();
    const std::string key = big_path + "|" + entry_name + "|" + tex_path;
    if (!g_terrain.ok || key != g_terrain_key) {
        ra3::BigArchive big(big_path);
        const ra3::BigEntry* entry = big.find(entry_name);
        if (!entry) return nullptr;
        // The map's own archive is also a texture source: a custom map ships its
        // ground textures under Additional/Arts/Terrain inside this same .big,
        // and they have to win over the retail sheet of the same name. Passing
        // the path rather than the open archive because parse_terrain owns the
        // handle it reads from.
        std::vector<std::string> extra;
        if (!big_path.empty()) extra.push_back(big_path);
        g_terrain = ra3::parse_terrain(big.read(*entry), tex_path, extra);
        g_terrain_key = key;
    }
    return g_terrain.ok ? &g_terrain : nullptr;
}

std::string to_string(JNIEnv* env, jstring value) {
    const char* chars = env->GetStringUTFChars(value, nullptr);
    std::string out = chars ? chars : "";
    if (chars) env->ReleaseStringUTFChars(value, chars);
    return out;
}

jstring from_string(JNIEnv* env, const std::string& value) {
    return env->NewStringUTF(value.c_str());
}

std::string hex32(uint32_t value) {
    static const char* digits = "0123456789abcdef";
    std::string out(8, '0');
    for (int i = 7; i >= 0; --i) {
        out[i] = digits[value & 0xfu];
        value >>= 4;
    }
    return out;
}

}  // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeInfo(JNIEnv* env, jclass, jstring path) {
    try {
        ra3::BigArchive big(to_string(env, path));
        std::ostringstream oss;
        oss << "native OK magic=" << big.magic()
            << " entries=" << big.entries().size()
            << " index=" << big.index_size();
        if (!big.entries().empty()) {
            const auto& first = big.entries().at(0);
            oss << " first=" << first.name
                << " crc32=" << hex32(ra3::crc32(big.read(first)));
        }
        return from_string(env, oss.str());
    } catch (const std::exception& exc) {
        return from_string(env, std::string("native ERROR: ") + exc.what());
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeSelftest(JNIEnv* env, jclass,
                                                  jstring path, jstring name,
                                                  jstring expected) {
    try {
        ra3::BigArchive big(to_string(env, path));
        const ra3::BigEntry* entry = big.find(to_string(env, name));
        if (!entry) return from_string(env, "native ERROR: entry not found");
        const auto data = big.read(*entry);
        const uint32_t actual = ra3::crc32(data);
        const std::string want = to_string(env, expected);
        return from_string(env, std::string("native crc32=") + hex32(actual) +
                                    " size=" + std::to_string(data.size()) +
                                    (actual == std::stoul(want, nullptr, 16)
                                         ? " MATCH" : " MISMATCH"));
    } catch (const std::exception& exc) {
        return from_string(env, std::string("native ERROR: ") + exc.what());
    }
}

namespace {

/** Read one BIG texture entry and report its decoded dimensions. */
bool texture_dimensions(const std::string& path, const std::string& name,
                        uint32_t& width, uint32_t& height) {
    ra3::BigArchive big(path);
    const ra3::BigEntry* entry = big.find(name);
    if (!entry) return false;
    const auto probe = ra3::probe_texture(big.read(*entry));
    if (!probe.ok) return false;
    width = probe.width;
    height = probe.height;
    return true;
}

}  // namespace

extern "C" JNIEXPORT jintArray JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeTextureSize(JNIEnv* env, jclass,
                                                      jstring path, jstring name) {
    try {
        uint32_t width = 0, height = 0;
        if (!texture_dimensions(to_string(env, path), to_string(env, name), width, height)) {
            return nullptr;
        }
        jintArray result = env->NewIntArray(2);
        jint values[2] = {static_cast<jint>(width), static_cast<jint>(height)};
        env->SetIntArrayRegion(result, 0, 2, values);
        return result;
    } catch (const std::exception&) {
        return nullptr;
    }
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeTexturePixels(JNIEnv* env, jclass,
                                                        jstring path, jstring name) {
    try {
        ra3::BigArchive big(to_string(env, path));
        const ra3::BigEntry* entry = big.find(to_string(env, name));
        if (!entry) return nullptr;
        std::vector<uint8_t> tga;
        const auto packed = big.read(*entry);
        if (ra3::is_refpack(packed)) {
            tga = ra3::refpack_decompress(packed).data;
        } else if (packed.size() >= 18 && packed[0] == 0 && packed[1] == 0 &&
                   (packed[2] == 2 || packed[2] == 10)) {
            tga = packed;
        } else {
            return nullptr;
        }
        const auto image = ra3::decode_tga(tga);
        if (!image.valid) return nullptr;
        jbyteArray result = env->NewByteArray(static_cast<jsize>(image.pixels.size()));
        env->SetByteArrayRegion(result, 0, static_cast<jsize>(image.pixels.size()),
                                reinterpret_cast<const jbyte*>(image.pixels.data()));
        return result;
    } catch (const std::exception&) {
        return nullptr;
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeMapInfo(JNIEnv* env, jclass,
                                                  jstring path, jstring name) {
    try {
        ra3::BigArchive big(to_string(env, path));
        const ra3::BigEntry* entry = big.find(to_string(env, name));
        if (!entry) return from_string(env, "native map ERROR: entry not found");
        const auto info = ra3::parse_map(big.read(*entry));
        if (!info.ok) {
            return from_string(env, std::string("native map ERROR: ") + info.error);
        }
        std::string outer = info.outer_magic;
        while (!outer.empty() && outer.back() == '\0') outer.pop_back();
        std::ostringstream oss;
        oss << "native map " << outer << "/" << info.inner_magic
            << " packed=" << info.packed_size
            << " outer=" << info.outer_size
            << " inner=" << info.inner_size
            << " assets=" << info.header_a
            << " chunks=" << info.header_b;
        if (!info.field_names.empty()) {
            oss << " first=" << info.field_names.front();
        }
        return from_string(env, oss.str());
    } catch (const std::exception& exc) {
        return from_string(env, std::string("native map ERROR: ") + exc.what());
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeTexture(JNIEnv* env, jclass,
                                                  jstring path, jstring name,
                                                  jstring expectedCrcHex) {
    try {
        ra3::BigArchive big(to_string(env, path));
        const ra3::BigEntry* entry = big.find(to_string(env, name));
        if (!entry) return from_string(env, "native texture ERROR: entry not found");
        const auto probe = ra3::probe_texture(big.read(*entry));
        if (!probe.ok) {
            return from_string(env, std::string("native texture ERROR: ") + probe.error);
        }
        const std::string want = to_string(env, expectedCrcHex);
        const bool match = !want.empty() &&
                           probe.rgba_crc32 == std::stoul(want, nullptr, 16);
        std::ostringstream oss;
        oss << "native texture " << probe.width << "x" << probe.height
            << " packed=" << probe.packed_size
            << " decoded=" << probe.decoded_size
            << " rgba_crc32=" << hex32(probe.rgba_crc32)
            << (match ? " MATCH" : (want.empty() ? "" : " MISMATCH"));
        return from_string(env, oss.str());
    } catch (const std::exception& exc) {
        return from_string(env, std::string("native texture ERROR: ") + exc.what());
    }
}

extern "C" JNIEXPORT jintArray JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeTerrainSize(JNIEnv* env, jclass,
                                                      jstring mapBig, jstring mapName,
                                                      jstring terrainBig) {
    try {
        const auto* terrain = load_terrain(env, mapBig, mapName, terrainBig);
        if (!terrain) return nullptr;
        jint values[2] = {static_cast<jint>(terrain->width),
                          static_cast<jint>(terrain->height)};
        jintArray result = env->NewIntArray(2);
        env->SetIntArrayRegion(result, 0, 2, values);
        return result;
    } catch (const std::exception&) {
        return nullptr;
    }
}

extern "C" JNIEXPORT jshortArray JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeTerrainHeights(JNIEnv* env, jclass,
                                                         jstring mapBig, jstring mapName,
                                                         jstring terrainBig) {
    try {
        const auto* terrain = load_terrain(env, mapBig, mapName, terrainBig);
        if (!terrain) return nullptr;
        const jsize count = static_cast<jsize>(terrain->elevations.size());
        jshortArray result = env->NewShortArray(count);
        std::vector<jshort> values(count);
        for (jsize i = 0; i < count; ++i) {
            values[i] = static_cast<jshort>(terrain->elevations[i]);
        }
        env->SetShortArrayRegion(result, 0, count, values.data());
        return result;
    } catch (const std::exception&) {
        return nullptr;
    }
}

extern "C" JNIEXPORT jshortArray JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeTerrainTiles(
        JNIEnv* env, jclass, jstring mapBig, jstring mapName, jstring terrainBig) {
    try {
        const auto* terrain = load_terrain(env, mapBig, mapName, terrainBig);
        if (!terrain) return nullptr;
        const jsize count = static_cast<jsize>(terrain->tiles.size());
        jshortArray result = env->NewShortArray(count);
        std::vector<jshort> values(count);
        for (jsize i = 0; i < count; ++i) {
            values[i] = static_cast<jshort>(terrain->tiles[i]);
        }
        env->SetShortArrayRegion(result, 0, count, values.data());
        return result;
    } catch (const std::exception&) {
        return nullptr;
    }
}

extern "C" JNIEXPORT jshortArray JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeTerrainBlendTiles(
        JNIEnv* env, jclass, jstring mapBig, jstring mapName, jstring terrainBig) {
    try {
        const auto* terrain = load_terrain(env, mapBig, mapName, terrainBig);
        if (!terrain || terrain->blend_tile.empty()) return nullptr;
        const jsize count = static_cast<jsize>(terrain->blend_tile.size());
        jshortArray result = env->NewShortArray(count);
        std::vector<jshort> values(count);
        for (jsize i = 0; i < count; ++i) {
            values[i] = static_cast<jshort>(terrain->blend_tile[i]);
        }
        env->SetShortArrayRegion(result, 0, count, values.data());
        return result;
    } catch (const std::exception&) {
        return nullptr;
    }
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeTerrainBlendDirs(
        JNIEnv* env, jclass, jstring mapBig, jstring mapName, jstring terrainBig) {
    try {
        const auto* terrain = load_terrain(env, mapBig, mapName, terrainBig);
        if (!terrain || terrain->blend_dir.empty()) return nullptr;
        const jsize count = static_cast<jsize>(terrain->blend_dir.size());
        jbyteArray result = env->NewByteArray(count);
        env->SetByteArrayRegion(result, 0, count,
                reinterpret_cast<const jbyte*>(terrain->blend_dir.data()));
        return result;
    } catch (const std::exception&) {
        return nullptr;
    }
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeTerrainBlendWeights(
        JNIEnv* env, jclass, jstring mapBig, jstring mapName, jstring terrainBig) {
    try {
        const auto* terrain = load_terrain(env, mapBig, mapName, terrainBig);
        if (!terrain || terrain->blend_weight.empty()) return nullptr;
        const jsize count = static_cast<jsize>(terrain->blend_weight.size());
        jbyteArray result = env->NewByteArray(count);
        std::vector<jbyte> values(count);
        for (jsize i = 0; i < count; ++i) {
            values[i] = static_cast<jbyte>(terrain->blend_weight[i]);
        }
        env->SetByteArrayRegion(result, 0, count, values.data());
        return result;
    } catch (const std::exception&) {
        return nullptr;
    }
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeTerrainPixels(JNIEnv* env, jclass,
                                                        jstring mapBig, jstring mapName,
                                                        jstring terrainBig) {
    try {
        const auto* terrain = load_terrain(env, mapBig, mapName, terrainBig);
        if (!terrain) return nullptr;
        const jsize count = static_cast<jsize>(terrain->rgba.size());
        jbyteArray result = env->NewByteArray(count);
        env->SetByteArrayRegion(result, 0, count,
                                reinterpret_cast<const jbyte*>(terrain->rgba.data()));
        return result;
    } catch (const std::exception&) {
        return nullptr;
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeTerrainInfo(JNIEnv* env, jclass,
                                                      jstring mapBig, jstring mapName,
                                                      jstring terrainBig) {
    try {
        const auto* terrain = load_terrain(env, mapBig, mapName, terrainBig);
        if (!terrain) return from_string(env, "native terrain ERROR: parse failed");
        std::ostringstream oss;
        oss << "native terrain " << terrain->width << "x" << terrain->height
            << " chunks=" << terrain->chunk_count
            << " textures=" << terrain->texture_names.size()
            << " elev=" << terrain->min_elevation << ".." << terrain->max_elevation
            << " rgba_crc32=" << hex32(ra3::crc32(terrain->rgba))
            << " atlas=" << terrain->atlas_width << "x" << terrain->atlas_height
            << " atlas_crc32=" << hex32(ra3::crc32(terrain->atlas));
        if (!terrain->texture_note.empty()) oss << " | " << terrain->texture_note;
        if (!terrain->blend_note.empty()) oss << " | " << terrain->blend_note;
        return from_string(env, oss.str());
    } catch (const std::exception& exc) {
        return from_string(env, std::string("native terrain ERROR: ") + exc.what());
    }
}

extern "C" JNIEXPORT jintArray JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeTerrainAtlasSize(
        JNIEnv* env, jclass, jstring mapBig, jstring mapName, jstring terrainBig) {
    try {
        const auto* terrain = load_terrain(env, mapBig, mapName, terrainBig);
        if (!terrain || terrain->atlas.empty()) return nullptr;
        jint values[2] = {static_cast<jint>(terrain->atlas_width),
                          static_cast<jint>(terrain->atlas_height)};
        jintArray result = env->NewIntArray(2);
        env->SetIntArrayRegion(result, 0, 2, values);
        return result;
    } catch (const std::exception&) {
        return nullptr;
    }
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeTerrainAtlas(
        JNIEnv* env, jclass, jstring mapBig, jstring mapName, jstring terrainBig) {
    try {
        const auto* terrain = load_terrain(env, mapBig, mapName, terrainBig);
        if (!terrain || terrain->atlas.empty()) return nullptr;
        const jsize count = static_cast<jsize>(terrain->atlas.size());
        jbyteArray result = env->NewByteArray(count);
        env->SetByteArrayRegion(result, 0, count,
                                reinterpret_cast<const jbyte*>(terrain->atlas.data()));
        return result;
    } catch (const std::exception&) {
        return nullptr;
    }
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeTerrainTextureNames(
        JNIEnv* env, jclass, jstring mapBig, jstring mapName, jstring terrainBig) {
    try {
        const auto* terrain = load_terrain(env, mapBig, mapName, terrainBig);
        if (!terrain || terrain->texture_names.empty()) return nullptr;
        const jsize count = static_cast<jsize>(terrain->texture_names.size());
        jclass string_class = env->FindClass("java/lang/String");
        jobjectArray result = env->NewObjectArray(count, string_class, nullptr);
        for (jsize i = 0; i < count; ++i) {
            env->SetObjectArrayElement(result, i,
                from_string(env, terrain->texture_names[static_cast<size_t>(i)]));
        }
        return result;
    } catch (const std::exception&) {
        return nullptr;
    }
}

// Trigger area geometry, one packed float[]:
//   [0] = area count, then per area: pointCount, flag, unk, x,y pairs.
// Points are SAGE world units (10 per heightmap cell); Java converts.
extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeTriggerAreas(
        JNIEnv* env, jclass, jstring mapBig, jstring mapName, jstring terrainBig) {
    try {
        const auto* terrain = load_terrain(env, mapBig, mapName, terrainBig);
        if (!terrain || terrain->trigger_areas.empty()) return nullptr;
        size_t total = 1;
        for (const auto& a : terrain->trigger_areas) {
            total += 3 + a.pts.size();
        }
        std::vector<jfloat> values(total);
        size_t o = 0;
        values[o++] = static_cast<jfloat>(terrain->trigger_areas.size());
        for (const auto& a : terrain->trigger_areas) {
            values[o++] = static_cast<jfloat>(a.pts.size() / 2);
            values[o++] = static_cast<jfloat>(a.flag);
            values[o++] = static_cast<jfloat>(a.unk);
            for (const float f : a.pts) values[o++] = f;
        }
        jfloatArray result = env->NewFloatArray(static_cast<jsize>(total));
        env->SetFloatArrayRegion(result, 0, static_cast<jsize>(total),
                                 values.data());
        return result;
    } catch (const std::exception&) {
        return nullptr;
    }
}

// Trigger area editor captions, aligned with nativeTriggerAreas' float[].
extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeTriggerAreaNames(
        JNIEnv* env, jclass, jstring mapBig, jstring mapName, jstring terrainBig) {
    try {
        const auto* terrain = load_terrain(env, mapBig, mapName, terrainBig);
        if (!terrain || terrain->trigger_areas.empty()) return nullptr;
        jclass string_class = env->FindClass("java/lang/String");
        jobjectArray result = env->NewObjectArray(
                static_cast<jsize>(terrain->trigger_areas.size()),
                string_class, nullptr);
        jsize i = 0;
        for (const auto& a : terrain->trigger_areas) {
            env->SetObjectArrayElement(result, i++,
                from_string(env, a.name));
        }
        return result;
    } catch (const std::exception&) {
        return nullptr;
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeMissionObjectives(
        JNIEnv* env, jclass, jstring mapBig, jstring mapName, jstring terrainBig) {
    try {
        const auto* terrain = load_terrain(env, mapBig, mapName, terrainBig);
        if (!terrain || terrain->mission_objectives.empty()) return nullptr;
        // One line per objective: name <US> title key <US> desc key <US>
        // isBonus <US> type. <US> (\x01) cannot appear in any of the ASCII
        // fields, so Java can split safely.
        std::ostringstream out;
        for (const auto& o : terrain->mission_objectives) {
            out << o.name << '\1' << o.title_key << '\1' << o.desc_key
                << '\1' << o.is_bonus << '\1' << o.type << '\n';
        }
        return from_string(env, out.str());
    } catch (const std::exception&) {
        return nullptr;
    }
}

// The map's script trees, one tab-separated line per node (see script_lines).
// Terrain is not needed, so this reads the .map entry straight out of the .big
// and leaves the cached terrain alone.
extern "C" JNIEXPORT jstring JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeScripts(JNIEnv* env, jclass,
                                                  jstring mapBig, jstring mapName) {
    try {
        ra3::BigArchive big(to_string(env, mapBig));
        const ra3::BigEntry* entry = big.find(to_string(env, mapName));
        if (!entry) return nullptr;
        const auto players = ra3::parse_scripts(big.read(*entry));
        if (players.empty()) return nullptr;
        return from_string(env, ra3::script_lines(players));
    } catch (const std::exception&) {
        return nullptr;
    }
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeCsfStrings(
        JNIEnv* env, jclass, jstring csfBig, jstring entryName) {
    try {
        const std::string big_path = to_string(env, csfBig);
        const std::string entry_name = to_string(env, entryName);
        if (big_path.empty() || entry_name.empty()) return nullptr;
        ra3::BigArchive big(big_path);
        const ra3::BigEntry* entry = big.find(entry_name);
        if (!entry) return nullptr;
        const auto data = big.read(*entry);
        const auto entries = ra3::parse_csf(data);
        if (entries.empty()) return nullptr;
        jclass string_class = env->FindClass("java/lang/String");
        jobjectArray result = env->NewObjectArray(
                static_cast<jsize>(entries.size()), string_class, nullptr);
        jsize i = 0;
        for (const auto& e : entries) {
            std::string line = e.label;
            line.push_back('\1');
            line += e.text;
            env->SetObjectArrayElement(result, i++, from_string(env, line));
        }
        return result;
    } catch (const std::exception&) {
        return nullptr;
    }
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeTerrainTileUV(
        JNIEnv* env, jclass, jstring mapBig, jstring mapName, jstring terrainBig) {
    try {
        const auto* terrain = load_terrain(env, mapBig, mapName, terrainBig);
        if (!terrain || terrain->tile_u.empty()) return nullptr;
        const jsize count = static_cast<jsize>(terrain->tile_u.size());
        jfloatArray result = env->NewFloatArray(count * 2);
        std::vector<jfloat> values(count * 2);
        for (jsize i = 0; i < count; ++i) {
            values[i * 2] = terrain->tile_u[i];
            values[i * 2 + 1] = terrain->tile_v[i];
        }
        env->SetFloatArrayRegion(result, 0, count * 2, values.data());
        return result;
    } catch (const std::exception&) {
        return nullptr;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeTerrainRelease(JNIEnv*, jclass) {
    g_terrain = ra3::TerrainData();
    g_terrain_key.clear();
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeWaterAreas(
        JNIEnv* env, jclass, jstring path, jstring name) {
    // Each area is packed into one Object[]: [Float height, Integer pointCount,
    // Float x0, Float z0, ..., String type]. Floats and Integers rather than a
    // float[] so the type name can ride along in the same array.
    try {
        ra3::BigArchive big(to_string(env, path));
        const ra3::BigEntry* entry = big.find(to_string(env, name));
        if (!entry) return nullptr;
        const auto env_data = ra3::parse_environment(big.read(*entry));
        if (env_data.water_areas.empty()) return nullptr;

        jclass obj_class = env->FindClass("java/lang/Object");
        jclass float_class = env->FindClass("java/lang/Float");
        jclass int_class = env->FindClass("java/lang/Integer");
        jclass string_class = env->FindClass("java/lang/String");
        // The Java side declares Object[][], so the outer array's element class
        // has to be Object[] and not Object - a cast from Object[] to Object[][]
        // fails at runtime even though the contents are identical.
        jclass row_class = env->FindClass("[Ljava/lang/Object;");
        if (!obj_class || !row_class || !float_class || !int_class || !string_class)
            return nullptr;
        const jmethodID float_init =
            env->GetStaticMethodID(float_class, "valueOf", "(F)Ljava/lang/Float;");
        const jmethodID int_init =
            env->GetStaticMethodID(int_class, "valueOf", "(I)Ljava/lang/Integer;");
        if (!float_init || !int_init) return nullptr;

        jobjectArray result = env->NewObjectArray(
            static_cast<jsize>(env_data.water_areas.size()), row_class, nullptr);
        if (!result) return nullptr;

        for (size_t i = 0; i < env_data.water_areas.size(); ++i) {
            const auto& area = env_data.water_areas[i];
            const size_t count = area.points.size() / 2;
            jobjectArray one = env->NewObjectArray(
                static_cast<jsize>(2 + area.points.size() + 1), obj_class, nullptr);
            if (!one) continue;
            env->SetObjectArrayElement(one, 0,
                env->CallStaticObjectMethod(float_class, float_init, area.height));
            env->SetObjectArrayElement(one, 1,
                env->CallStaticObjectMethod(int_class, int_init,
                                            static_cast<jint>(count)));
            for (size_t p = 0; p < area.points.size(); ++p) {
                env->SetObjectArrayElement(one, static_cast<jsize>(2 + p),
                    env->CallStaticObjectMethod(float_class, float_init,
                                                area.points[p]));
            }
            jstring type = env->NewStringUTF(area.type.c_str());
            env->SetObjectArrayElement(one, static_cast<jsize>(2 + area.points.size()),
                                       type);
            env->DeleteLocalRef(type);
            env->SetObjectArrayElement(result, static_cast<jsize>(i), one);
            env->DeleteLocalRef(one);
        }
        return result;
    } catch (const std::exception&) {
        return nullptr;
    }
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeTerrainEnvironment(
        JNIEnv* env, jclass, jstring path, jstring name) {
    // [ambient rgb, diffuse rgb, direction xyz, water flag, water height,
    //  fog flag, fog far, water-areal flag]
    constexpr jsize kCount = 14;
    try {
        ra3::BigArchive big(to_string(env, path));
        const ra3::BigEntry* entry = big.find(to_string(env, name));
        if (!entry) return nullptr;
        const auto env_data = ra3::parse_environment(big.read(*entry));
        float values[kCount] = {
            env_data.ambient[0], env_data.ambient[1], env_data.ambient[2],
            env_data.diffuse[0], env_data.diffuse[1], env_data.diffuse[2],
            env_data.direction[0], env_data.direction[1], env_data.direction[2],
            env_data.water_enabled ? 1.0f : 0.0f, env_data.water_height,
            env_data.fog_enabled ? 1.0f : 0.0f, env_data.fog_far,
            env_data.water_areal ? 1.0f : 0.0f};
        jfloatArray result = env->NewFloatArray(kCount);
        if (!result) return nullptr;
        env->SetFloatArrayRegion(result, 0, kCount, values);
        return result;
    } catch (const std::exception&) {
        return nullptr;
    }
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeMapObjects(
        JNIEnv* env, jclass, jstring path, jstring name) {
    try {
        ra3::BigArchive big(to_string(env, path));
        const ra3::BigEntry* entry = big.find(to_string(env, name));
        if (!entry) return nullptr;
        const auto objects = ra3::parse_objects(big.read(*entry));
        jclass string_class = env->FindClass("java/lang/String");
        jobjectArray result = env->NewObjectArray(
            static_cast<jsize>(objects.size()), string_class, nullptr);
        for (size_t i = 0; i < objects.size(); ++i) {
            const auto& object = objects[i];
            std::ostringstream oss;
            oss << object.name << '|' << object.x << '|' << object.y << '|'
                << object.z << '|' << object.angle;
            env->SetObjectArrayElement(result, static_cast<jsize>(i),
                                       from_string(env, oss.str()));
        }
        return result;
    } catch (const std::exception&) {
        return nullptr;
    }
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeMapWaypoints(
        JNIEnv* env, jclass, jstring path, jstring name) {
    try {
        ra3::BigArchive big(to_string(env, path));
        const ra3::BigEntry* entry = big.find(to_string(env, name));
        if (!entry) return nullptr;
        const auto waypoints = ra3::parse_waypoints(big.read(*entry));
        jclass string_class = env->FindClass("java/lang/String");
        jobjectArray result = env->NewObjectArray(
            static_cast<jsize>(waypoints.size()), string_class, nullptr);
        for (size_t i = 0; i < waypoints.size(); ++i) {
            const auto& wp = waypoints[i];
            if (wp.name.empty()) continue;
            std::ostringstream oss;
            oss << wp.name << '|' << wp.x << '|' << wp.y << '|' << wp.angle;
            env->SetObjectArrayElement(result, static_cast<jsize>(i),
                                       from_string(env, oss.str()));
        }
        return result;
    } catch (const std::exception&) {
        return nullptr;
    }
}

namespace {

std::vector<uint8_t> read_file(const std::string& path) {
    std::ifstream in(path, std::ios::binary);
    if (!in) return {};
    return std::vector<uint8_t>((std::istreambuf_iterator<char>(in)),
                                std::istreambuf_iterator<char>());
}

}  // namespace

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeMeshLoad(
        JNIEnv* env, jclass, jstring mesh_path, jstring dds_path) {
    jclass object_class = env->FindClass("java/lang/Object");
    jclass float_class = env->FindClass("[F");
    jclass int_class = env->FindClass("[I");
    jclass byte_class = env->FindClass("[B");
    jobjectArray result = env->NewObjectArray(4, object_class, nullptr);
    if (!result) return nullptr;

    const std::string mesh_file = to_string(env, mesh_path);
    const std::vector<uint8_t> payload = read_file(mesh_file);
    const ra3::W3dMesh mesh = ra3::parse_w3d_mesh(payload);

    if (!mesh.ok) {
        // Signal the failure with a null vertex array; summary() carries detail.
        jfloatArray empty = env->NewFloatArray(0);
        env->SetObjectArrayElement(result, 0, empty);
        jintArray none = env->NewIntArray(0);
        env->SetObjectArrayElement(result, 1, none);
        jintArray tex = env->NewIntArray(2);
        const jint zero[2] = {0, 0};
        env->SetIntArrayRegion(tex, 0, 2, zero);
        env->SetObjectArrayElement(result, 2, tex);
        jbyteArray blank = env->NewByteArray(0);
        env->SetObjectArrayElement(result, 3, blank);
        return result;
    }

    const jsize vertex_count = static_cast<jsize>(mesh.vertices.size());
    jfloatArray verts = env->NewFloatArray(vertex_count * 8);
    {
        std::vector<float> packed(static_cast<size_t>(vertex_count) * 8);
        for (jsize i = 0; i < vertex_count; ++i) {
            const auto& v = mesh.vertices[i];
            float* o = &packed[static_cast<size_t>(i) * 8];
            o[0] = v.px; o[1] = v.py; o[2] = v.pz;
            o[3] = v.nx; o[4] = v.ny; o[5] = v.nz;
            o[6] = v.u;  o[7] = v.v;
        }
        env->SetFloatArrayRegion(verts, 0, static_cast<jsize>(packed.size()), packed.data());
    }
    env->SetObjectArrayElement(result, 0, verts);

    const jsize index_count = static_cast<jsize>(mesh.indices.size());
    jintArray indices = env->NewIntArray(index_count);
    {
        std::vector<jint> packed(mesh.indices.begin(), mesh.indices.end());
        env->SetIntArrayRegion(indices, 0, index_count, packed.data());
    }
    env->SetObjectArrayElement(result, 1, indices);

    jint tex_size[2] = {0, 0};
    std::vector<uint8_t> rgba;
    if (dds_path != nullptr) {
        const std::string tex_file = to_string(env, dds_path);
        if (!tex_file.empty()) {
            const std::vector<uint8_t> tex_payload = read_file(tex_file);
            const ra3::DdsImage image = ra3::decode_dds(tex_payload);
            if (image.ok) {
                tex_size[0] = static_cast<jint>(image.width);
                tex_size[1] = static_cast<jint>(image.height);
                rgba = image.rgba;
            }
        }
    }
    jintArray tex = env->NewIntArray(2);
    env->SetIntArrayRegion(tex, 0, 2, tex_size);
    env->SetObjectArrayElement(result, 2, tex);

    jbyteArray pixels = env->NewByteArray(static_cast<jsize>(rgba.size()));
    if (!rgba.empty()) {
        env->SetByteArrayRegion(pixels, 0, static_cast<jsize>(rgba.size()),
                                reinterpret_cast<const jbyte*>(rgba.data()));
    }
    env->SetObjectArrayElement(result, 3, pixels);

    (void)float_class;
    (void)int_class;
    (void)byte_class;
    return result;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeMeshSummary(JNIEnv* env, jclass, jstring mesh_path) {
    const std::vector<uint8_t> payload = read_file(to_string(env, mesh_path));
    const ra3::W3dMesh mesh = ra3::parse_w3d_mesh(payload);
    std::ostringstream oss;
    if (!mesh.ok) {
        oss << "mesh error: " << mesh.error;
        return from_string(env, oss.str());
    }
    oss << "tri=" << mesh.triangle_count << " vert=" << mesh.vertex_count
        << " stride=" << mesh.stride << " shader=" << mesh.shader
        << " decl=[" << mesh.declaration << "] bbox=("
        << mesh.data_min[0] << ',' << mesh.data_min[1] << ',' << mesh.data_min[2] << ")..("
        << mesh.data_max[0] << ',' << mesh.data_max[1] << ',' << mesh.data_max[2] << ")";
    return from_string(env, oss.str());
}

namespace {

// The pack is written by native_probe's modelpack command: a table of object
// types followed by every mesh, texture, skeleton and animation blob back to
// back. RA3MPK02 has no animation slot, RA3MPK03 appends one per entry.
//
// Blobs are addressed by offset, not by pointer: the file stays resident in
// PackData so the offsets remain valid for the whole session, and every entry
// can be decoded later without re-reading the pack.
struct PackClip {
    std::string name;
    uint32_t off = 0;
    uint32_t size = 0;
};

struct PackEntry {
    std::string type;
    uint32_t mesh_off = 0, mesh_size = 0;   // first part; scenery adds more
    uint32_t tex_off = 0, tex_size = 0;
    uint32_t hier_off = 0, hier_size = 0;
    // RA3MPK06 lists every container part. Units leave this at one entry, a
    // building carries its CIV skin (fill/night skins are stripped by the
    // packer), and YU_ShuttleBus01 has 33.
    std::vector<uint32_t> part_off;
    std::vector<uint32_t> part_size;
    std::vector<PackClip> clips;
};

struct PackData {
    std::vector<uint8_t> data;
    std::vector<PackEntry> entries;
};

const PackData* load_pack(const std::string& path) {
    static std::map<std::string, PackData*> cache;
    // V107: skin jobs run on several Java threads. A first touch of a pack used
    // to race on this map; the pool is warm by play time, so the lock is only
    // ever taken on the miss path and costs nothing per frame.
    static std::mutex cache_mutex;
    std::lock_guard<std::mutex> lock(cache_mutex);
    auto it = cache.find(path);
    if (it != cache.end()) return it->second;

    PackData* pack = new PackData();
    pack->data = read_file(path);
    const std::vector<uint8_t>& d = pack->data;
    const bool v6 = d.size() >= 12 && std::memcmp(d.data(), "RA3MPK06", 8) == 0;
    const bool v5 = v6 || (d.size() >= 12 && std::memcmp(d.data(), "RA3MPK05", 8) == 0);
    const bool v4 = v5 || (d.size() >= 12 && std::memcmp(d.data(), "RA3MPK04", 8) == 0);
    const bool newer = v4 || (d.size() >= 12 && std::memcmp(d.data(), "RA3MPK03", 8) == 0);
    const bool older = d.size() >= 12 && std::memcmp(d.data(), "RA3MPK02", 8) == 0;
    if (!newer && !older) {
        delete pack;
        cache[path] = nullptr;
        return nullptr;
    }
    const size_t field_bytes = newer ? 16 : 12;
    uint32_t count = 0;
    std::memcpy(&count, d.data() + 8, 4);
    pack->entries.resize(count);
    size_t pos = 12;
    bool good = true;
    for (uint32_t i = 0; i < count && good; ++i) {
        if (pos + 2 > d.size()) { good = false; break; }
        uint16_t name_len = 0;
        std::memcpy(&name_len, d.data() + pos, 2);
        pos += 2;
        if (pos + name_len + field_bytes > d.size()) { good = false; break; }
        pack->entries[i].type.assign(reinterpret_cast<const char*>(d.data() + pos), name_len);
        pos += name_len;
        PackEntry& entry = pack->entries[i];
        uint32_t anim_size = 0;
        if (v6) {
            if (pos + 2 > d.size()) { good = false; break; }
            uint16_t part_count = 0;
            std::memcpy(&part_count, d.data() + pos, 2);
            pos += 2;
            if (part_count == 0 || pos + 4u * part_count + 8 > d.size()) { good = false; break; }
            entry.part_size.resize(part_count);
            for (uint16_t p = 0; p < part_count; ++p) {
                std::memcpy(&entry.part_size[p], d.data() + pos + 4u * p, 4);
            }
            pos += 4u * part_count;
            std::memcpy(&entry.tex_size, d.data() + pos, 4);
            std::memcpy(&entry.hier_size, d.data() + pos + 4, 4);
            pos += 8;
            entry.mesh_size = entry.part_size[0];
        } else {
            std::memcpy(&entry.mesh_size, d.data() + pos, 4);
            std::memcpy(&entry.tex_size, d.data() + pos + 4, 4);
            std::memcpy(&entry.hier_size, d.data() + pos + 8, 4);
            entry.part_size.assign(1, entry.mesh_size);
        }
        if (v5) {
            // v5 has no single anim slot: the clip table follows the sizes.
            if (!v6) pos += 12;
            if (pos + 2 > d.size()) { good = false; break; }
            uint16_t clip_count = 0;
            std::memcpy(&clip_count, d.data() + pos, 2);
            pos += 2;
            for (uint16_t c = 0; c < clip_count && good; ++c) {
                if (pos + 6 > d.size()) { good = false; break; }
                PackClip clip;
                uint16_t name_len = 0;
                std::memcpy(&clip.size, d.data() + pos, 4);
                std::memcpy(&name_len, d.data() + pos + 4, 2);
                pos += 6;
                if (pos + name_len > d.size()) { good = false; break; }
                clip.name.assign(reinterpret_cast<const char*>(d.data() + pos), name_len);
                pos += name_len;
                entry.clips.push_back(std::move(clip));
            }
        } else if (v4) {
            std::memcpy(&anim_size, d.data() + pos + 12, 4);
            pos += field_bytes;
            if (pos + 2 > d.size()) { good = false; break; }
            uint16_t clip_len = 0;
            std::memcpy(&clip_len, d.data() + pos, 2);
            pos += 2;
            if (pos + clip_len > d.size()) { good = false; break; }
            PackClip clip;
            clip.name.assign(reinterpret_cast<const char*>(d.data() + pos), clip_len);
            clip.size = anim_size;
            pos += clip_len;
            entry.clips.push_back(std::move(clip));
        } else {
            if (newer) {
                std::memcpy(&anim_size, d.data() + pos + 12, 4);
                pos += field_bytes;
            } else {
                pos += field_bytes;
            }
            if (anim_size > 0) {
                PackClip clip;  // RA3MPK03 keeps the blob but not the name
                clip.size = anim_size;
                entry.clips.push_back(std::move(clip));
            }
        }
    }
    for (uint32_t i = 0; i < count && good; ++i) {
        PackEntry& e = pack->entries[i];
        size_t mesh_total = 0;
        for (uint32_t size : e.part_size) mesh_total += size;
        size_t need = mesh_total + e.tex_size + e.hier_size;
        for (const PackClip& c : e.clips) need += c.size;
        if (pos + need > d.size()) { good = false; break; }
        e.part_off.resize(e.part_size.size());
        e.mesh_off = static_cast<uint32_t>(pos);
        for (size_t p = 0; p < e.part_size.size(); ++p) {
            e.part_off[p] = static_cast<uint32_t>(pos);
            pos += e.part_size[p];
        }
        e.tex_off = static_cast<uint32_t>(pos);
        pos += e.tex_size;
        e.hier_off = static_cast<uint32_t>(pos);
        pos += e.hier_size;
        for (PackClip& c : e.clips) {
            c.off = static_cast<uint32_t>(pos);
            pos += c.size;
        }
    }
    if (!good) {
        delete pack;
        cache[path] = nullptr;
        return nullptr;
    }
    cache[path] = pack;
    return pack;
}

std::vector<uint8_t> blob(const PackData& pack, uint32_t off, uint32_t size) {
    if (size == 0 || off >= pack.data.size()) return {};
    const size_t end = std::min(pack.data.size(), static_cast<size_t>(off) + size);
    return std::vector<uint8_t>(pack.data.begin() + off, pack.data.begin() + end);
}

// RA3 splits a building or prop into a W3DContainer plus one W3DMesh per part
// (`ST_BUILDING01.NEWSKIN_CIV01`, `YU_SHUTTLEBUS01.BUS_BODY`, ...). The parts
// are authored in the container's own space - the bus body spans x -12..7 and
// its doors sit at x 0 - so they can be concatenated with a vertex offset and
// no per-part matrix. Everything downstream then sees one mesh, which keeps the
// single-mesh path untouched for units.
ra3::W3dMesh parse_entry_mesh(const PackData& pack, const PackEntry& entry,
                              const ra3::W3dHierarchy* hierarchy,
                              bool bake_rest = true) {
    ra3::W3dMesh merged;
    const size_t parts = entry.part_off.empty() ? 1 : entry.part_off.size();
    bool first_part = true;
    for (size_t p = 0; p < parts; ++p) {
        const uint32_t off = entry.part_off.empty() ? entry.mesh_off : entry.part_off[p];
        const uint32_t size = entry.part_off.empty() ? entry.mesh_size : entry.part_size[p];
        ra3::W3dMesh part = ra3::parse_w3d_mesh(blob(pack, off, size));
        if (!part.ok) continue;
        // Every part carries its own bone table (`i0` indexes that table, not
        // the skeleton), and the parts of a container disagree: the cage body
        // maps 37 slots onto bones 0 and 10..45, its walls map 8 onto 1..8.
        // The merged mesh can only keep one table, so fold each part's table
        // into the index right here and drop it - otherwise the first table
        // gets applied to vertices that meant a different bone.
        if (!part.bone_remap.empty()) {
            for (auto& skin : part.skins) {
                for (int k = 0; k < 4; ++k) {
                    if (skin.weight[k] <= 0.0f) continue;
                    const size_t bone = skin.bone[k];
                    if (bone < part.bone_remap.size()) {
                        skin.bone[k] = static_cast<uint8_t>(part.bone_remap[bone] & 0xff);
                    }
                }
            }
            part.bone_remap.clear();
        }
        if (bake_rest && hierarchy != nullptr && !part.skins.empty()) {
            ra3::bake_rest_pose(*hierarchy, part);
        }
        if (first_part) {
            merged.ok = true;
            merged.mesh_count = 0;
            merged.header_size = part.header_size;
            merged.stride = part.stride;
            merged.declaration = part.declaration;
            merged.shader = part.shader;
            merged.params = part.params;
            for (int i = 0; i < 3; ++i) {
                merged.bbox_min[i] = part.bbox_min[i];
                merged.bbox_max[i] = part.bbox_max[i];
            }
            merged.radius = part.radius;
            merged.data_min[0] = 1e30f; merged.data_min[1] = 1e30f; merged.data_min[2] = 1e30f;
            merged.data_max[0] = -1e30f; merged.data_max[1] = -1e30f; merged.data_max[2] = -1e30f;
            first_part = false;
        } else {
            for (int i = 0; i < 3; ++i) {
                merged.bbox_min[i] = std::min(merged.bbox_min[i], part.bbox_min[i]);
                merged.bbox_max[i] = std::max(merged.bbox_max[i], part.bbox_max[i]);
            }
        }
        const uint32_t base_vertex = static_cast<uint32_t>(merged.vertices.size());
        merged.vertices.insert(merged.vertices.end(), part.vertices.begin(), part.vertices.end());
        // Keep the skin array aligned with the vertex array. A container does
        // not have to start with a bound part: the barracks scaffold's first
        // record is the crane boom (556 vertices, no bones) and the walls come
        // second, so appending their skins at the front shifted every weight by
        // 556 vertices.
        merged.skins.resize(base_vertex);
        if (!part.skins.empty()) {
            merged.skins.insert(merged.skins.end(), part.skins.begin(), part.skins.end());
        } else {
            merged.skins.resize(merged.vertices.size());
        }
        for (uint32_t index : part.indices) merged.indices.push_back(index + base_vertex);
        merged.triangle_count += part.triangle_count;
        for (size_t i = 0; i < part.vertices.size(); ++i) {
            const auto& v = part.vertices[i];
            const float pos[3] = {v.px, v.py, v.pz};
            for (int k = 0; k < 3; ++k) {
                if (pos[k] < merged.data_min[k]) merged.data_min[k] = pos[k];
                if (pos[k] > merged.data_max[k]) merged.data_max[k] = pos[k];
            }
        }
    }
    merged.vertex_count = static_cast<uint32_t>(merged.vertices.size());
    if (merged.vertices.empty()) merged.ok = false;
    return merged;
}

// Parsing a building costs a few hundred milliseconds; posing one frame does
// not. Models are kept around so the render loop only pays for the skinning.
struct CachedModel {
    ra3::W3dSkinnedModel model;
    std::vector<float> scratch;
};

std::map<std::string, CachedModel*> g_models;  // heap held: addresses must stay stable
static std::mutex g_models_mutex;

CachedModel* cached_model(const std::string& path, int index) {
    if (index < 0) return nullptr;
    const std::string key = path + '#' + std::to_string(index);
    // Same reason as load_pack: concurrent skin workers must never insert into
    // the same std::map. Once every model is warm this is one uncontended lock.
    std::lock_guard<std::mutex> lock(g_models_mutex);
    auto it = g_models.find(key);
    if (it != g_models.end()) return it->second;

    const PackData* pack = load_pack(path);
    if (pack == nullptr || static_cast<size_t>(index) >= pack->entries.size()) {
        g_models[key] = nullptr;
        return nullptr;
    }
    const PackEntry& entry = pack->entries[index];
    if (entry.clips.empty()) {
        // Scenery carries no clip and may be a 30-part container; building a
        // skinned model for it would parse hundreds of kilobytes per prop for
        // nothing. Units always have at least one clip.
        g_models[key] = nullptr;
        return nullptr;
    }
    CachedModel* slot = new CachedModel();
    std::vector<std::vector<uint8_t>> clip_payloads;
    std::vector<std::string> clip_names;
    for (const PackClip& c : entry.clips) {
        clip_payloads.push_back(blob(*pack, c.off, c.size));
        clip_names.push_back(c.name);
    }
    if (!ra3::build_skinned_model(parse_entry_mesh(*pack, entry, nullptr, false),
                                  blob(*pack, entry.hier_off, entry.hier_size),
                                  clip_payloads, clip_names, slot->model)) {
        __android_log_print(ANDROID_LOG_WARN, "ra3port", "skin model %d failed: %s", index,
                            slot->model.error.c_str());
        delete slot;
        g_models[key] = nullptr;
        return nullptr;
    }
    std::string clip_list;
    for (const auto& c : slot->model.clips) {
        if (!clip_list.empty()) clip_list += ',';
        clip_list += c.name;
        clip_list += '(';
        clip_list += std::to_string(c.frames);
        clip_list += ')';
    }
    __android_log_print(ANDROID_LOG_INFO, "ra3port",
                        "skin model %d %s verts=%d bones=%d remap=%d baseline=%.4f clips=[%s]",
                        index, entry.type.c_str(),
                        static_cast<int>(slot->model.vertex_count()),
                        static_cast<int>(slot->model.bone_count()),
                        static_cast<int>(slot->model.mesh.bone_remap.size()),
                        slot->model.baseline, clip_list.c_str());
    g_models[key] = slot;
    return slot;
}

}  // namespace

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeModelPackInfo(JNIEnv* env, jclass, jstring path) {
    const PackData* pack = load_pack(to_string(env, path));
    if (pack == nullptr) return nullptr;
    jclass string_class = env->FindClass("java/lang/String");
    jobjectArray result = env->NewObjectArray(static_cast<jsize>(pack->entries.size()),
                                             string_class, nullptr);
    for (size_t i = 0; i < pack->entries.size(); ++i) {
        env->SetObjectArrayElement(result, static_cast<jsize>(i),
                                   from_string(env, pack->entries[i].type));
    }
    return result;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeModelPackHasAnim(JNIEnv* env, jclass, jstring path,
                                                           jint index) {
    const PackData* pack = load_pack(to_string(env, path));
    if (pack == nullptr || index < 0 || static_cast<size_t>(index) >= pack->entries.size()) {
        return JNI_FALSE;
    }
    return pack->entries[index].clips.empty() ? JNI_FALSE : JNI_TRUE;
}

/**
 * Builds every model that carries a clip. Run this off the GL thread: the first
 * decode of a building takes long enough to drop frames.
 */
extern "C" JNIEXPORT jint JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeModelPackPrepare(JNIEnv* env, jclass, jstring path) {
    const std::string p = to_string(env, path);
    const PackData* pack = load_pack(p);
    if (pack == nullptr) return 0;
    int prepared = 0;
    for (size_t i = 0; i < pack->entries.size(); ++i) {
        if (pack->entries[i].clips.empty()) continue;
        if (cached_model(p, static_cast<int>(i)) != nullptr) ++prepared;
    }
    return prepared;
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeModelPackMesh(JNIEnv* env, jclass, jstring path,
                                                        jint index) {
    jclass object_class = env->FindClass("java/lang/Object");
    jobjectArray result = env->NewObjectArray(4, object_class, nullptr);
    if (!result) return nullptr;
    const PackData* pack = load_pack(to_string(env, path));
    if (pack == nullptr || index < 0 || static_cast<size_t>(index) >= pack->entries.size()) {
        return result;
    }
    const PackEntry& entry = pack->entries[index];
    // Skinned parts arrive in their bone's local frame. Baking the rest pose
    // here is what makes the airfield's wall modules meet instead of piling up
    // on the origin; the animation pass redoes this per frame from the same
    // bind pose. Static container parts are already in model space, so the
    // hierarchy only matters for the skinned ones - and merges them afterwards.
    ra3::W3dHierarchy hierarchy;
    bool have_hierarchy = false;
    if (entry.hier_size > 0) {
        hierarchy = ra3::parse_w3d_hierarchy(blob(*pack, entry.hier_off, entry.hier_size));
        have_hierarchy = hierarchy.ok;
    }
    ra3::W3dMesh mesh = parse_entry_mesh(*pack, entry, have_hierarchy ? &hierarchy : nullptr);
    if (!mesh.ok) return result;
    const size_t baked = have_hierarchy ? mesh.skins.size() : 0;

    const jsize vertex_count = static_cast<jsize>(mesh.vertices.size());
    std::vector<float> packed(static_cast<size_t>(vertex_count) * 8);
    // W3DMesh vertices are centred on the asset origin rather than resting on the
    // ground, so several buildings carry a large negative Y extent. Find the
    // lowest point first and lift every vertex by it, otherwise placements sink.
    float baseline = 0.0f;
    bool first = true;
    for (jsize i = 0; i < vertex_count; ++i) {
        const float y = mesh.vertices[i].pz;
        if (first || y < baseline) { baseline = y; first = false; }
    }
    for (jsize i = 0; i < vertex_count; ++i) {
        const auto& v = mesh.vertices[i];
        float* o = &packed[static_cast<size_t>(i) * 8];
        // W3DMesh is Z-up; the terrain scene is Y-up with map Y along -Z.
        o[0] = v.px; o[1] = v.pz - baseline; o[2] = -v.py;
        o[3] = v.nx; o[4] = v.nz; o[5] = -v.ny;
        o[6] = v.u;  o[7] = v.v;
    }
    __android_log_print(ANDROID_LOG_INFO, "ra3port",
                        "pack mesh %d baked=%d baseline=%.3f verts=%d bbox=%.1fx%.1fx%.1f",
                        static_cast<int>(index), static_cast<int>(baked), baseline,
                        static_cast<int>(vertex_count),
                        mesh.data_max[0] - mesh.data_min[0],
                        mesh.data_max[1] - mesh.data_min[1],
                        mesh.data_max[2] - mesh.data_min[2]);
    jfloatArray verts = env->NewFloatArray(static_cast<jsize>(packed.size()));
    env->SetFloatArrayRegion(verts, 0, static_cast<jsize>(packed.size()), packed.data());
    env->SetObjectArrayElement(result, 0, verts);

    std::vector<jshort> short_idx(mesh.indices.begin(), mesh.indices.end());
    jshortArray indices = env->NewShortArray(static_cast<jsize>(short_idx.size()));
    env->SetShortArrayRegion(indices, 0, static_cast<jsize>(short_idx.size()), short_idx.data());
    env->SetObjectArrayElement(result, 1, indices);

    jint tex_size[2] = {0, 0};
    std::vector<uint8_t> rgba;
    if (entry.tex_size > 0) {
        const ra3::DdsImage image = ra3::decode_dds(blob(*pack, entry.tex_off, entry.tex_size));
        if (image.ok) {
            tex_size[0] = static_cast<jint>(image.width);
            tex_size[1] = static_cast<jint>(image.height);
            rgba = image.rgba;
        }
    }
    if (rgba.empty()) {
        // WorldBuilder props often have no diffuse record of their own; they
        // inherit one from a shared asset that the map does not name. Binding
        // a flat 1x1 sheet keeps the shader path unchanged and stops an
        // untextured tree or street segment from glaring pure white.
        uint8_t base[3] = {128, 126, 120};
        std::string n = entry.type;
        for (char& c : n) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
        auto has = [&](const char* word) { return n.find(word) != std::string::npos; };
        if (has("tree") || has("bush") || has("plant") || has("grass") || has("shrub")) {
            base[0] = 74; base[1] = 104; base[2] = 58;
        } else if (has("statue") || has("monument")) {
            base[0] = 150; base[1] = 145; base[2] = 130;
        } else if (has("rock") || has("wall") || has("street") || has("sidewalk")) {
            base[0] = 118; base[1] = 116; base[2] = 108;
        } else if (has("auto") || has("cart") || has("light") || has("mailbox")) {
            base[0] = 108; base[1] = 104; base[2] = 96;
        }
        // A single texel draws like poured plastic - every panel line gone, one
        // flat tone from every angle. A small tiled grain keeps the cut-out
        // readable as concrete (or foliage) without inventing detail that is
        // not in the data. UVs across a RA3 mesh run 0..1 per face group, so a
        // 64-square sheet reads as fine noise rather than obvious repetition.
        constexpr int kGrain = 64;
        tex_size[0] = tex_size[1] = kGrain;
        rgba.assign(static_cast<size_t>(kGrain) * kGrain * 4, 255);
        uint32_t seed = 2166136261u;
        for (char c : entry.type) {
            seed = (seed ^ static_cast<unsigned char>(c)) * 16777619u;
        }
        for (int y = 0; y < kGrain; ++y) {
            for (int x = 0; x < kGrain; ++x) {
                seed = seed * 1664525u + 1013904223u;
                // +/-7% brightness, plus a slow vertical shade so large faces
                // still show which way is up.
                const int jitter = static_cast<int>((seed >> 16) & 15) - 7;
                const int shade = (kGrain / 2 - y) * 30 / kGrain;
                for (int c = 0; c < 3; ++c) {
                    const int v = static_cast<int>(base[c]) + jitter + shade / 3;
                    rgba[static_cast<size_t>(y * kGrain + x) * 4 + c] =
                            static_cast<uint8_t>(v < 0 ? 0 : (v > 255 ? 255 : v));
                }
            }
        }
    }
    jintArray size = env->NewIntArray(2);
    env->SetIntArrayRegion(size, 0, 2, tex_size);
    env->SetObjectArrayElement(result, 2, size);

    jbyteArray pixels = env->NewByteArray(static_cast<jsize>(rgba.size()));
    if (!rgba.empty()) {
        env->SetByteArrayRegion(pixels, 0, static_cast<jsize>(rgba.size()),
                                reinterpret_cast<const jbyte*>(rgba.data()));
    }
    env->SetObjectArrayElement(result, 3, pixels);
    return result;
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeModelPackClips(JNIEnv* env, jclass, jstring path,
                                                         jint index) {
    CachedModel* cached = cached_model(to_string(env, path), index);
    if (cached == nullptr || cached->model.clips.empty()) return nullptr;
    jclass string_class = env->FindClass("java/lang/String");
    jobjectArray result = env->NewObjectArray(
            static_cast<jsize>(cached->model.clips.size()), string_class, nullptr);
    for (size_t i = 0; i < cached->model.clips.size(); ++i) {
        env->SetObjectArrayElement(result, static_cast<jsize>(i),
                                   from_string(env, cached->model.clips[i].name));
    }
    return result;
}

/** {frames, fps, loop} for one clip, or null when the index is out of range. */
extern "C" JNIEXPORT jintArray JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeModelPackClipInfo(JNIEnv* env, jclass, jstring path,
                                                            jint index, jint clip) {
    CachedModel* cached = cached_model(to_string(env, path), index);
    if (cached == nullptr || clip < 0 || static_cast<size_t>(clip) >= cached->model.clips.size()) {
        return nullptr;
    }
    const ra3::W3dClip& c = cached->model.clips[clip];
    jint info[3] = {static_cast<jint>(c.frames), static_cast<jint>(c.fps + 0.5f),
                    c.loop ? 1 : 0};
    jintArray result = env->NewIntArray(3);
    env->SetIntArrayRegion(result, 0, 3, info);
    return result;
}

/** Debug switch for the translation-track experiment (see w3dskin.hpp). */
extern "C" JNIEXPORT void JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeTranslationMode(JNIEnv*, jclass, jint mode) {
    ra3::set_translation_mode(mode);
}

/**
 * Poses one frame straight into a direct buffer: 8 floats per vertex, Y-up.
 *
 * `clip` below zero, or `frame` below zero, asks for the bind pose. The buffer
 * must be at least `vertex_count * 8 * 4` bytes, i.e. the size
 * nativeModelPackMesh() returned for the same entry.
 */
extern "C" JNIEXPORT jint JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeModelPackSkin(JNIEnv* env, jclass, jstring path,
                                                        jint index, jint clip, jint frame,
                                                        jobject dst) {
    CachedModel* cached = cached_model(to_string(env, path), index);
    if (cached == nullptr) return -1;
    // V107: one scratch buffer per worker thread. CachedModel::scratch was
    // shared by every caller, so four threads skinning four units would write
    // the same vector and each draw the last one's pose. thread_local keeps the
    // hot path allocation-free after the first frame on each worker.
    static thread_local std::vector<float> scratch;
    const bool posed =
            clip >= 0 && frame >= 0
                    ? ra3::skin_frame(cached->model, static_cast<size_t>(clip),
                                      static_cast<uint32_t>(frame), scratch)
                    : ra3::skin_rest(cached->model, scratch);
    if (!posed) return -1;
    void* raw = env->GetDirectBufferAddress(dst);
    const jlong capacity = env->GetDirectBufferCapacity(dst);
    const size_t bytes = scratch.size() * sizeof(float);
    if (raw == nullptr || capacity < 0 || static_cast<size_t>(capacity) < bytes) return -1;
    std::memcpy(raw, scratch.data(), bytes);
    return static_cast<jint>(cached->model.vertex_count());
}
