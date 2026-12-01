#include "big_archive.hpp"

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
