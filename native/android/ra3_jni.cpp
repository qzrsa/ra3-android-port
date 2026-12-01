#include "big_archive.hpp"
#include "refpack.hpp"
#include "tga.hpp"
#include "map_file.hpp"

#include <jni.h>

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
        g_terrain = ra3::parse_terrain(big.read(*entry), tex_path);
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

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_qzrsa_ra3port_NativeBridge_nativeTerrainEnvironment(
        JNIEnv* env, jclass, jstring path, jstring name) {
    // [ambient rgb, diffuse rgb, direction xyz, water flag, water height,
    //  fog flag, fog far]
    constexpr jsize kCount = 13;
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
            env_data.fog_enabled ? 1.0f : 0.0f, env_data.fog_far};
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
