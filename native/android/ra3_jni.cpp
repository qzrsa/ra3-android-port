#include "big_archive.hpp"
#include "refpack.hpp"
#include "tga.hpp"
#include "map_file.hpp"

#include <jni.h>

#include <sstream>
#include <string>

namespace {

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
            << " size=" << info.header_a << "x" << info.header_b
            << " chunks=" << info.field_names.size();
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
