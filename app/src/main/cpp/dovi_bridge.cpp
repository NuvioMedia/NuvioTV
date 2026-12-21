#include <jni.h>
#include <android/log.h>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <string>
#include <vector>

#define LOG_TAG "DoviBridgeNative"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

#ifndef DOVI_REAL_LINKED
#define DOVI_REAL_LINKED 0
#endif

#if DOVI_REAL_LINKED
#include <libdovi/rpu_parser.h>

static inline bool dovi_has_error(const DoviRpuOpaque* rpu, std::string* out_error) {
    if (rpu == nullptr) {
        if (out_error != nullptr) {
            *out_error = "null-rpu";
        }
        return true;
    }

    const char* error = dovi_rpu_get_error(rpu);
    if (error == nullptr || error[0] == '\0') {
        return false;
    }

    if (out_error != nullptr) {
        *out_error = error;
    }
    return true;
}

static inline bool dovi_is_unspec62_header(const uint8_t* data, size_t len) {
    return len >= 2U && (((data[0] >> 1) & 0x3F) == 62);
}

static inline DoviRpuOpaque* dovi_parse_nal_bytes(
    const uint8_t* data,
    size_t len,
    std::string* out_error
) {
    if (data == nullptr || len == 0U) {
        if (out_error != nullptr) {
            *out_error = "empty-input";
        }
        return nullptr;
    }

    const bool has_unspec62_header = dovi_is_unspec62_header(data, len);
    std::string parse_error;
    std::string* err_ptr = (out_error != nullptr) ? &parse_error : nullptr;

    if (!has_unspec62_header) {
        DoviRpuOpaque* parsed = dovi_parse_rpu(data, len);
        if (parsed != nullptr && !dovi_has_error(parsed, err_ptr)) {
            return parsed;
        }
        if (parsed != nullptr) {
            dovi_rpu_free(parsed);
        }

        parsed = dovi_parse_unspec62_nalu(data, len);
        if (parsed != nullptr && !dovi_has_error(parsed, err_ptr)) {
            return parsed;
        }
        if (parsed != nullptr) {
            dovi_rpu_free(parsed);
        }
    } else {
        // If an UNSPEC 62 NAL carries a non-zero nuh_layer_id (common on dual-layer DV7),
        // normalize a temporary copy's 2-byte HEVC NAL header to layer 0 so libdovi's
        // unspec62 parser accepts it without mutating the caller's buffer.
        const uint8_t* parse_ptr = data;
        thread_local std::vector<uint8_t> normalized_input;
        if ((data[0] & 0x01U) != 0U || (data[1] & 0xF8U) != 0U) {
            normalized_input.assign(data, data + len);
            normalized_input[0] &= 0xFE;
            normalized_input[1] &= 0x07;
            parse_ptr = normalized_input.data();
        }

        DoviRpuOpaque* parsed = dovi_parse_unspec62_nalu(parse_ptr, len);
        if (parsed != nullptr && !dovi_has_error(parsed, err_ptr)) {
            return parsed;
        }
        if (parsed != nullptr) {
            dovi_rpu_free(parsed);
        }

        parsed = dovi_parse_rpu(data, len);
        if (parsed != nullptr && !dovi_has_error(parsed, err_ptr)) {
            return parsed;
        }
        if (parsed != nullptr) {
            dovi_rpu_free(parsed);
        }
    }

    if (out_error != nullptr) {
        *out_error = parse_error.empty() ? "failed-parse-rpu" : parse_error;
    }
    return nullptr;
}

static inline bool dovi_has_nonzero_l5(const DoviRpuOpaque* rpu) {
    const DoviVdrDmData* dm = dovi_rpu_get_vdr_dm_data(rpu);
    if (dm == nullptr) {
        return false;
    }
    const DoviExtMetadataBlockLevel5* l5 = dm->dm_data.level5;
    const bool nonzero = (l5 != nullptr) && (
        l5->active_area_left_offset != 0U ||
        l5->active_area_right_offset != 0U ||
        l5->active_area_top_offset != 0U ||
        l5->active_area_bottom_offset != 0U
    );
    dovi_rpu_free_vdr_dm_data(dm);
    return nonzero;
}

// Zero non-zero Dolby Vision Level 5 (active area / letterbox) offsets.
// When L5 offsets extend past the actual matte or remain non-zero on cropped streams,
// TV Dolby Vision pipelines exclude the top/bottom edge of the active picture from
// dynamic tone mapping, producing a translucent darker horizontal band at the border.
static inline bool dovi_zero_l5_if_needed(DoviRpuOpaque* rpu) {
    if (!dovi_has_nonzero_l5(rpu)) {
        return false;
    }
    return dovi_rpu_set_active_area_offsets(rpu, 0U, 0U, 0U, 0U) == 0;
}

static inline DoviRpuOpaque* dovi_parse_any_rpu(const std::vector<uint8_t>& payload, std::string* out_error) {
    return dovi_parse_nal_bytes(payload.data(), payload.size(), out_error);
}

static inline jint dovi_inspect_rpu_bytes(const uint8_t* data, size_t len) {
    DoviRpuOpaque* rpu = dovi_parse_nal_bytes(data, len, nullptr);
    if (rpu == nullptr) {
        return -1;
    }

    int guessedProfile = 0;
    int elTypeCode = 0; // 0 = none, 1 = MEL, 2 = FEL
    const DoviRpuDataHeader* header = dovi_rpu_get_header(rpu);
    if (header != nullptr) {
        guessedProfile = static_cast<int>(header->guessed_profile);
        if (header->el_type != nullptr) {
            if (std::strcmp(header->el_type, "MEL") == 0) {
                elTypeCode = 1;
            } else if (std::strcmp(header->el_type, "FEL") == 0) {
                elTypeCode = 2;
            }
        }
        dovi_rpu_free_header(header);
    }

    int cmVersionCode = 0; // 0 = unknown, 1 = CMv2.9, 2 = CMv4.0
    const DoviVdrDmData* dm = dovi_rpu_get_vdr_dm_data(rpu);
    if (dm != nullptr) {
        const bool isCmv40 = (dm->dm_data.level254 != nullptr) ||
            (dm->dm_data.level3 != nullptr) ||
            (dm->dm_data.level8.len > 0U) ||
            (dm->dm_data.level9 != nullptr) ||
            (dm->dm_data.level10.len > 0U) ||
            (dm->dm_data.level11 != nullptr);
        cmVersionCode = isCmv40 ? 2 : 1;
        dovi_rpu_free_vdr_dm_data(dm);
    }

    dovi_rpu_free(rpu);

    if (guessedProfile <= 0) {
        return -1;
    }

    return static_cast<jint>(
        (guessedProfile & 0xFF) |
        ((elTypeCode & 0x0F) << 8) |
        ((cmVersionCode & 0x0F) << 12)
    );
}

static inline uint8_t map_conversion_mode(jint mode) {
    switch (mode) {
        case 0:
        case 1:
        case 2:
        case 3:
        case 4:
            return static_cast<uint8_t>(mode);
        case 5:
            return 4U;
        default:
            return 2U;
    }
}
#endif

extern "C" JNIEXPORT jstring JNICALL
Java_com_nuvio_tv_core_player_DoviBridge_nativeGetBridgeVersion(JNIEnv* env, jclass /* clazz */) {
#if DOVI_REAL_LINKED
    return env->NewStringUTF("dovi-bridge-libdovi-capi-0.2");
#else
    return env->NewStringUTF("dovi-bridge-stub-0.1");
#endif
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nuvio_tv_core_player_DoviBridge_nativeIsConversionPathReady(
    JNIEnv* /* env */,
    jclass /* clazz */
) {
#if DOVI_REAL_LINKED
    LOGI("native conversion path: libdovi linked (real mode)");
    return JNI_TRUE;
#else
    LOGI("native conversion path not linked (stub mode)");
    return JNI_FALSE;
#endif
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_nuvio_tv_core_player_DoviBridge_nativeConvertDv7RpuToDv81(
    JNIEnv* env,
    jclass /* clazz */,
    jbyteArray payload,
    jint mode,
    jboolean zeroLevel5
) {
#if DOVI_REAL_LINKED
    if (payload == nullptr) return nullptr;
    const jsize len = env->GetArrayLength(payload);
    if (len <= 0) return nullptr;

    std::vector<uint8_t> input(static_cast<size_t>(len));
    env->GetByteArrayRegion(payload, 0, len, reinterpret_cast<jbyte*>(input.data()));

    std::string parse_error;
    DoviRpuOpaque* rpu = dovi_parse_any_rpu(input, &parse_error);
    if (rpu == nullptr) {
        LOGW("libdovi parse failed: %s", parse_error.c_str());
        return nullptr;
    }

    const uint8_t conversion_mode = map_conversion_mode(mode);
    if (dovi_convert_rpu_with_mode(rpu, conversion_mode) < 0) {
        std::string convert_error;
        dovi_has_error(rpu, &convert_error);
        LOGW(
            "libdovi convert failed (mode=%u): %s",
            static_cast<unsigned int>(conversion_mode),
            convert_error.empty() ? "unknown" : convert_error.c_str()
        );
        dovi_rpu_free(rpu);
        return nullptr;
    }
    if (zeroLevel5) {
        dovi_zero_l5_if_needed(rpu);
    }

    const DoviData* out_data = dovi_write_unspec62_nalu(rpu);
    if (out_data == nullptr || out_data->data == nullptr || out_data->len == 0U) {
        std::string write_error;
        dovi_has_error(rpu, &write_error);
        LOGW("libdovi write failed: %s", write_error.empty() ? "unknown" : write_error.c_str());
        if (out_data != nullptr) {
            dovi_data_free(out_data);
        }
        dovi_rpu_free(rpu);
        return nullptr;
    }

    if (out_data->len > static_cast<size_t>(INT32_MAX)) {
        LOGW("libdovi output too large: %zu", out_data->len);
        dovi_data_free(out_data);
        dovi_rpu_free(rpu);
        return nullptr;
    }

    jbyteArray out = env->NewByteArray(static_cast<jsize>(out_data->len));
    if (out == nullptr) {
        dovi_data_free(out_data);
        dovi_rpu_free(rpu);
        return nullptr;
    }

    env->SetByteArrayRegion(
        out,
        0,
        static_cast<jsize>(out_data->len),
        reinterpret_cast<const jbyte*>(out_data->data)
    );
    dovi_data_free(out_data);
    dovi_rpu_free(rpu);
    // No per-frame log here: it runs once per frame and floods logcat.
    return out;
#else
    LOGI("nativeConvertDv7RpuToDv81 called in stub mode; returning null");
    return nullptr;
#endif
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nuvio_tv_core_player_DoviBridge_nativeConvertDv7RpuToDv81NonAllocating(
    JNIEnv* env,
    jclass /* clazz */,
    jbyteArray sample,
    jint offset,
    jint len,
    jbyteArray outBuffer,
    jint mode,
    jboolean zeroLevel5
) {
#if DOVI_REAL_LINKED
    if (sample == nullptr || outBuffer == nullptr || len <= 0 || offset < 0) return 0;

    // 1. RPU NALs are tiny (hundreds of bytes). Copy the bytes out of the JVM heap under a
    //    MINIMAL critical section, then run the (relatively expensive) libdovi parse OUTSIDE
    //    it. Holding GetPrimitiveArrayCritical across the parse suspends the GC for every
    //    thread and is the main source of per-frame micro-stutter. A thread_local buffer keeps
    //    this allocation-free in steady state.
    thread_local std::vector<uint8_t> input;
    input.resize(static_cast<size_t>(len));
    {
        void* dataPtr = env->GetPrimitiveArrayCritical(sample, nullptr);
        if (dataPtr == nullptr) return 0;
        const jsize sampleLen = env->GetArrayLength(sample);
        if (static_cast<jsize>(offset) + static_cast<jsize>(len) > sampleLen) {
            env->ReleasePrimitiveArrayCritical(sample, dataPtr, JNI_ABORT);
            return 0;
        }
        std::memcpy(
            input.data(),
            reinterpret_cast<const uint8_t*>(dataPtr) + offset,
            static_cast<size_t>(len)
        );
        env->ReleasePrimitiveArrayCritical(sample, dataPtr, JNI_ABORT);
    }

    // 2. Parse RPU (normalizes non-zero nuh_layer_id on a scratch copy if present)
    DoviRpuOpaque* rpu = dovi_parse_nal_bytes(input.data(), input.size(), nullptr);
    if (rpu == nullptr) return 0;

    // 3. Convert RPU and optionally clear non-zero L5 active area offsets
    const uint8_t conversion_mode = map_conversion_mode(mode);
    if (dovi_convert_rpu_with_mode(rpu, conversion_mode) < 0) {
        dovi_rpu_free(rpu);
        return 0;
    }
    if (zeroLevel5) {
        dovi_zero_l5_if_needed(rpu);
    }

    // 4. Write converted RPU
    const DoviData* out_data = dovi_write_unspec62_nalu(rpu);
    if (out_data == nullptr || out_data->data == nullptr || out_data->len == 0U) {
        if (out_data != nullptr) dovi_data_free(out_data);
        dovi_rpu_free(rpu);
        return 0;
    }

    const jsize maxOutLen = env->GetArrayLength(outBuffer);
    const jsize outLen = static_cast<jsize>(out_data->len);
    if (outLen > maxOutLen) {
        // Never silently truncate (a clipped RPU corrupts the frame). Signal the required
        // size with a negative return; Kotlin grows the reusable buffer and retries once.
        dovi_data_free(out_data);
        dovi_rpu_free(rpu);
        return -outLen;
    }

    // 5. Copy output to the Java reusable buffer FIRST, then normalize the 2-byte NAL header
    //    on the OUTPUT buffer. Never mutate libdovi-owned memory (that was undefined behaviour).
    env->SetByteArrayRegion(outBuffer, 0, outLen, reinterpret_cast<const jbyte*>(out_data->data));
    if (outLen >= 2) {
        jbyte hdr[2] = {
            static_cast<jbyte>(out_data->data[0] & 0xFE),
            static_cast<jbyte>(out_data->data[1] & 0x07)
        };
        env->SetByteArrayRegion(outBuffer, 0, 2, hdr);
    }

    dovi_data_free(out_data);
    dovi_rpu_free(rpu);

    return outLen; // bytes written
#else
    (void)env;
    (void)sample;
    (void)offset;
    (void)len;
    (void)outBuffer;
    (void)mode;
    (void)zeroLevel5;
    return 0;
#endif
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nuvio_tv_core_player_DoviBridge_nativeZeroDoviLevel5NonAllocating(
    JNIEnv* env,
    jclass /* clazz */,
    jbyteArray sample,
    jint offset,
    jint len,
    jbyteArray outBuffer
) {
#if DOVI_REAL_LINKED
    if (sample == nullptr || outBuffer == nullptr || len <= 0 || offset < 0) return 0;

    thread_local std::vector<uint8_t> input;
    input.resize(static_cast<size_t>(len));
    {
        void* dataPtr = env->GetPrimitiveArrayCritical(sample, nullptr);
        if (dataPtr == nullptr) return 0;
        const jsize sampleLen = env->GetArrayLength(sample);
        if (static_cast<jsize>(offset) + static_cast<jsize>(len) > sampleLen) {
            env->ReleasePrimitiveArrayCritical(sample, dataPtr, JNI_ABORT);
            return 0;
        }
        std::memcpy(
            input.data(),
            reinterpret_cast<const uint8_t*>(dataPtr) + offset,
            static_cast<size_t>(len)
        );
        env->ReleasePrimitiveArrayCritical(sample, dataPtr, JNI_ABORT);
    }

    const bool hasOriginalHeader = dovi_is_unspec62_header(input.data(), input.size());
    const uint8_t origHdr0 = hasOriginalHeader ? input[0] : 0U;
    const uint8_t origHdr1 = hasOriginalHeader ? input[1] : 0U;

    DoviRpuOpaque* rpu = dovi_parse_nal_bytes(input.data(), input.size(), nullptr);
    if (rpu == nullptr) return 0;

    // Leave RPUs with absent or already-zero L5 untouched.
    if (!dovi_zero_l5_if_needed(rpu)) {
        dovi_rpu_free(rpu);
        return 0;
    }

    const DoviData* out_data = dovi_write_unspec62_nalu(rpu);
    if (out_data == nullptr || out_data->data == nullptr || out_data->len == 0U) {
        if (out_data != nullptr) dovi_data_free(out_data);
        dovi_rpu_free(rpu);
        return 0;
    }

    const jsize maxOutLen = env->GetArrayLength(outBuffer);
    const jsize outLen = static_cast<jsize>(out_data->len);
    if (outLen > maxOutLen) {
        dovi_data_free(out_data);
        dovi_rpu_free(rpu);
        return -outLen;
    }

    env->SetByteArrayRegion(outBuffer, 0, outLen, reinterpret_cast<const jbyte*>(out_data->data));
    if (hasOriginalHeader && outLen >= 2) {
        jbyte hdr[2] = {
            static_cast<jbyte>(origHdr0),
            static_cast<jbyte>(origHdr1)
        };
        env->SetByteArrayRegion(outBuffer, 0, 2, hdr);
    }

    dovi_data_free(out_data);
    dovi_rpu_free(rpu);
    return outLen;
#else
    (void)env;
    (void)sample;
    (void)offset;
    (void)len;
    (void)outBuffer;
    return 0;
#endif
}

// ── Native optimized HEVC/DolbyVision/HDR10+ Sample Processing ──

static std::vector<uint8_t> unescape_rbsp(const uint8_t* data, size_t nalOffset, size_t nalSize) {
    std::vector<uint8_t> rbsp;
    if (nalSize < 3) {
        for (size_t i = 0; i < nalSize; ++i) rbsp.push_back(data[nalOffset + i]);
        return rbsp;
    }
    rbsp.reserve(nalSize);
    rbsp.push_back(data[nalOffset]);
    rbsp.push_back(data[nalOffset + 1]);
    size_t i = nalOffset + 2;
    size_t end = nalOffset + nalSize;
    while (i < end) {
        if (i + 2 < end && data[i] == 0x00 && data[i + 1] == 0x00 && data[i + 2] == 0x03) {
            rbsp.push_back(0x00);
            rbsp.push_back(0x00);
            i += 3;
        } else {
            rbsp.push_back(data[i]);
            i++;
        }
    }
    return rbsp;
}

static std::vector<uint8_t> escape_rbsp(const std::vector<uint8_t>& rbsp) {
    std::vector<uint8_t> escaped;
    if (rbsp.size() <= 2) return rbsp;
    escaped.reserve(rbsp.size() * 3 / 2);
    escaped.push_back(rbsp[0]);
    escaped.push_back(rbsp[1]);

    int consecutiveZeros = 0;
    if (rbsp[0] == 0) consecutiveZeros++;
    if (rbsp[1] == 0) {
        consecutiveZeros = (consecutiveZeros == 1) ? 2 : 1;
    } else {
        consecutiveZeros = 0;
    }

    for (size_t j = 2; j < rbsp.size(); ++j) {
        uint8_t b = rbsp[j];
        if (consecutiveZeros == 2 && b <= 3) {
            escaped.push_back(0x03);
            consecutiveZeros = 0;
        }
        escaped.push_back(b);
        if (b == 0) {
            consecutiveZeros++;
        } else {
            consecutiveZeros = 0;
        }
    }
    return escaped;
}

static bool matchesSignature(const std::vector<uint8_t>& rbspData, size_t payloadStart, const uint8_t* sig, size_t sigLen) {
    if (payloadStart + sigLen > rbspData.size()) return false;
    for (size_t i = 0; i < sigLen; ++i) {
        if (rbspData[payloadStart + i] != sig[i]) return false;
    }
    return true;
}

static bool filterSeiNal(const uint8_t* data, size_t nalOffset, size_t nalSize, std::vector<uint8_t>& filteredNal) {
    if (nalSize < 3) return false;

    std::vector<uint8_t> rbspData = unescape_rbsp(data, nalOffset, nalSize);
    size_t rbspEnd = rbspData.size();

    std::vector<uint8_t> outRbsp;
    outRbsp.push_back(rbspData[0]);
    outRbsp.push_back(rbspData[1]);

    size_t pos = 2;
    bool hasHdr10Plus = false;
    const uint8_t HDR10_PLUS_SIG[] = {0xB5, 0x00, 0x3C, 0x00, 0x01};
    const size_t HDR10_PLUS_SIG_LEN = 5;

    while (pos < rbspEnd) {
        if (rbspEnd - pos == 1 && rbspData[pos] == 0x80) break;

        size_t msgStart = pos;

        uint32_t payloadType = 0;
        while (pos < rbspEnd) {
            uint8_t b = rbspData[pos++];
            payloadType += b;
            if (b != 0xFF) break;
        }

        uint32_t payloadSize = 0;
        while (pos < rbspEnd) {
            uint8_t b = rbspData[pos++];
            payloadSize += b;
            if (b != 0xFF) break;
        }

        if (pos + payloadSize > rbspEnd) return false;
        size_t payloadStart = pos;
        pos += payloadSize;
        size_t msgEnd = pos;

        if (payloadType == 4 && 
            payloadSize >= HDR10_PLUS_SIG_LEN &&
            matchesSignature(rbspData, payloadStart, HDR10_PLUS_SIG, HDR10_PLUS_SIG_LEN)
        ) {
            hasHdr10Plus = true;
        } else {
            outRbsp.insert(outRbsp.end(), rbspData.begin() + msgStart, rbspData.begin() + msgEnd);
        }
    }

    if (!hasHdr10Plus) return false;
    if (outRbsp.size() <= 2) {
        filteredNal.clear();
        return true;
    }

    outRbsp.push_back(0x80);
    filteredNal = escape_rbsp(outRbsp);
    return true;
}

static int findStartCode(const uint8_t* data, int from, int limit) {
    int i = from;
    while (i + 2 < limit) {
        if (data[i] == 0 && data[i + 1] == 0) {
            if (data[i + 2] == 1) return i;
            if (i + 3 < limit && data[i + 2] == 0 && data[i + 3] == 1) return i;
        }
        i++;
    }
    return -1;
}

static int startCodeLength(const uint8_t* data, int offset, int limit) {
    if (offset + 3 < limit &&
        data[offset] == 0 &&
        data[offset + 1] == 0 &&
        data[offset + 2] == 0 &&
        data[offset + 3] == 1
    ) return 4;
    return 3;
}

static inline jlong packProcessResult(jint written, uint16_t rpuCalls, uint16_t rpuSuccesses) {
    const uint64_t w = static_cast<uint32_t>(written);
    const uint64_t c = static_cast<uint64_t>(rpuCalls) << 32;
    const uint64_t s = static_cast<uint64_t>(rpuSuccesses) << 48;
    return static_cast<jlong>(w | c | s);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_nuvio_tv_core_player_DoviBridge_nativeProcessVideoSample(
    JNIEnv* env,
    jclass /* clazz */,
    jbyteArray sample,
    jint sampleLen,
    jint nalFormat, // 0 for Annex-B, 1 for Length-Delimited
    jint nalLengthFieldLength,
    jbyteArray outBuffer,
    jboolean convertDovi,
    jint doviMode,
    jint doviProfile,
    jboolean stripDoviRpu,
    jboolean stripHdr10Plus,
    jboolean zeroDoviLevel5
) {
    if (sample == nullptr || outBuffer == nullptr || sampleLen <= 0) return 0LL;

    thread_local std::vector<uint8_t> sampleBuffer;
    thread_local std::vector<uint8_t> outputBuffer;

    sampleBuffer.resize(sampleLen);
    {
        void* samplePtr = env->GetPrimitiveArrayCritical(sample, nullptr);
        if (samplePtr == nullptr) return 0LL;
        std::memcpy(sampleBuffer.data(), samplePtr, sampleLen);
        env->ReleasePrimitiveArrayCritical(sample, samplePtr, JNI_ABORT);
    }

    bool changed = false;
    uint16_t rpuCalls = 0;
    uint16_t rpuSuccesses = 0;
    outputBuffer.clear();

    if (nalFormat == 1) { // Length-Delimited
        int pos = 0;
        while (pos + nalLengthFieldLength <= sampleLen) {
            int nalSize = 0;
            for (int i = 0; i < nalLengthFieldLength; ++i) {
                nalSize = (nalSize << 8) | (sampleBuffer[pos + i] & 0xFF);
            }
            int nalStart = pos + nalLengthFieldLength;
            if (nalSize <= 0 || nalStart + nalSize > sampleLen) {
                return 0LL; // abort processing, format malformed
            }

            uint8_t nalHeader = sampleBuffer[nalStart];
            int nalType = (nalHeader >> 1) & 0x3F;
            int layerId = 0;
            if (nalStart + 1 < sampleLen) {
                layerId = ((nalHeader & 0x01) << 5) | ((sampleBuffer[nalStart + 1] >> 3) & 0x1F);
            }

            bool shouldDrop = false;
            bool processed = false;
            std::vector<uint8_t> processedNal;

            if (convertDovi || stripDoviRpu || zeroDoviLevel5) {
                bool isRpu = (nalType == 62);
                // Type 63 = P7 EL on single-track remuxes (layer 0).
                // Only drop EL when converting to DV8.1 or stripping DV — never during L5-only sanitization.
                bool isEl = (convertDovi || stripDoviRpu) && ((layerId > 0) || (nalType == 63));
                if (isRpu) {
                    if (stripDoviRpu) {
                        shouldDrop = true;
                    } else if (convertDovi) {
                        if (rpuCalls < 0xFFFFU) ++rpuCalls;
#if DOVI_REAL_LINKED
                        DoviRpuOpaque* rpu = dovi_parse_nal_bytes(sampleBuffer.data() + nalStart, nalSize, nullptr);
                        if (rpu != nullptr) {
                            uint8_t conversion_mode = map_conversion_mode(doviMode);
                            if (dovi_convert_rpu_with_mode(rpu, conversion_mode) >= 0) {
                                if (zeroDoviLevel5) {
                                    dovi_zero_l5_if_needed(rpu);
                                }
                                const DoviData* out_data = dovi_write_unspec62_nalu(rpu);
                                if (out_data != nullptr && out_data->data != nullptr && out_data->len > 0U) {
                                    processed = true;
                                    if (rpuSuccesses < 0xFFFFU) ++rpuSuccesses;
                                    processedNal.resize(out_data->len);
                                    std::memcpy(processedNal.data(), out_data->data, out_data->len);
                                    if (processedNal.size() >= 2) {
                                        processedNal[0] &= 0xFE;
                                        processedNal[1] &= 0x07;
                                    }
                                    dovi_data_free(out_data);
                                }
                            }
                            dovi_rpu_free(rpu);
                        }
#endif
                        if (!processed) {
                            processed = true;
                            processedNal.resize(nalSize);
                            std::memcpy(processedNal.data(), sampleBuffer.data() + nalStart, nalSize);
                            if (processedNal.size() >= 2) {
                                processedNal[0] &= 0xFE;
                                processedNal[1] &= 0x07;
                            }
                        }
                    } else if (zeroDoviLevel5) {
#if DOVI_REAL_LINKED
                        DoviRpuOpaque* rpu = dovi_parse_nal_bytes(sampleBuffer.data() + nalStart, nalSize, nullptr);
                        if (rpu != nullptr) {
                            if (dovi_zero_l5_if_needed(rpu)) {
                                const DoviData* out_data = dovi_write_unspec62_nalu(rpu);
                                if (out_data != nullptr && out_data->data != nullptr && out_data->len > 0U) {
                                    processed = true;
                                    processedNal.resize(out_data->len);
                                    std::memcpy(processedNal.data(), out_data->data, out_data->len);
                                    if (nalSize >= 2 && processedNal.size() >= 2) {
                                        processedNal[0] = sampleBuffer[nalStart];
                                        processedNal[1] = sampleBuffer[nalStart + 1];
                                    }
                                    dovi_data_free(out_data);
                                }
                            }
                            dovi_rpu_free(rpu);
                        }
#endif
                    }
                } else if (isEl) {
                    shouldDrop = true;
                }
            }

            if (!shouldDrop && !processed && stripHdr10Plus) {
                if (nalType == 39 || nalType == 40) {
                    std::vector<uint8_t> filtered;
                    if (filterSeiNal(sampleBuffer.data(), nalStart, nalSize, filtered)) {
                        processed = true;
                        processedNal = std::move(filtered);
                        if (processedNal.empty()) {
                            shouldDrop = true;
                        }
                    }
                }
            }

            if (shouldDrop) {
                changed = true;
            } else if (processed) {
                changed = true;
                int outNalSize = processedNal.size();
                for (int i = nalLengthFieldLength - 1; i >= 0; --i) {
                    outputBuffer.push_back((outNalSize >> (i * 8)) & 0xFF);
                }
                outputBuffer.insert(outputBuffer.end(), processedNal.begin(), processedNal.end());
            } else {
                for (int i = nalLengthFieldLength - 1; i >= 0; --i) {
                    outputBuffer.push_back((nalSize >> (i * 8)) & 0xFF);
                }
                outputBuffer.insert(outputBuffer.end(), sampleBuffer.begin() + nalStart, sampleBuffer.begin() + nalStart + nalSize);
            }
            pos = nalStart + nalSize;
        }
    } else { // Annex-B
        int scan = 0;
        while (scan < sampleLen) {
            int startCode = findStartCode(sampleBuffer.data(), scan, sampleLen);
            if (startCode < 0) {
                outputBuffer.insert(outputBuffer.end(), sampleBuffer.begin() + scan, sampleBuffer.begin() + sampleLen);
                break;
            }
            int scLen = startCodeLength(sampleBuffer.data(), startCode, sampleLen);
            int nalBegin = startCode + scLen;
            int nextStartCode = findStartCode(sampleBuffer.data(), nalBegin + 2, sampleLen);
            int nalEnd = (nextStartCode < 0) ? sampleLen : nextStartCode;

            if (startCode > scan) {
                outputBuffer.insert(outputBuffer.end(), sampleBuffer.begin() + scan, sampleBuffer.begin() + startCode);
            }

            if (nalBegin < nalEnd) {
                int nalSize = nalEnd - nalBegin;
                uint8_t nalHeader = sampleBuffer[nalBegin];
                int nalType = (nalHeader >> 1) & 0x3F;
                int layerId = 0;
                if (nalBegin + 1 < nalEnd) {
                    layerId = ((nalHeader & 0x01) << 5) | ((sampleBuffer[nalBegin + 1] >> 3) & 0x1F);
                }

                bool shouldDrop = false;
                bool processed = false;
                std::vector<uint8_t> processedNal;

                if (convertDovi || stripDoviRpu || zeroDoviLevel5) {
                    bool isRpu = (nalType == 62);
                    // Type 63 = P7 EL on single-track remuxes (layer 0).
                    // Only drop EL when converting to DV8.1 or stripping DV — never during L5-only sanitization.
                    bool isEl = (convertDovi || stripDoviRpu) && ((layerId > 0) || (nalType == 63));
                    if (isRpu) {
                        if (stripDoviRpu) {
                            shouldDrop = true;
                        } else if (convertDovi) {
                            if (rpuCalls < 0xFFFFU) ++rpuCalls;
#if DOVI_REAL_LINKED
                            DoviRpuOpaque* rpu = dovi_parse_nal_bytes(sampleBuffer.data() + nalBegin, nalSize, nullptr);
                            if (rpu != nullptr) {
                                uint8_t conversion_mode = map_conversion_mode(doviMode);
                                if (dovi_convert_rpu_with_mode(rpu, conversion_mode) >= 0) {
                                    if (zeroDoviLevel5) {
                                        dovi_zero_l5_if_needed(rpu);
                                    }
                                    const DoviData* out_data = dovi_write_unspec62_nalu(rpu);
                                    if (out_data != nullptr && out_data->data != nullptr && out_data->len > 0U) {
                                        processed = true;
                                        if (rpuSuccesses < 0xFFFFU) ++rpuSuccesses;
                                        processedNal.resize(out_data->len);
                                        std::memcpy(processedNal.data(), out_data->data, out_data->len);
                                        if (processedNal.size() >= 2) {
                                            processedNal[0] &= 0xFE;
                                            processedNal[1] &= 0x07;
                                        }
                                        dovi_data_free(out_data);
                                    }
                                }
                                dovi_rpu_free(rpu);
                            }
#endif
                            if (!processed) {
                                processed = true;
                                processedNal.resize(nalSize);
                                std::memcpy(processedNal.data(), sampleBuffer.data() + nalBegin, nalSize);
                                if (processedNal.size() >= 2) {
                                    processedNal[0] &= 0xFE;
                                    processedNal[1] &= 0x07;
                                }
                            }
                        } else if (zeroDoviLevel5) {
#if DOVI_REAL_LINKED
                            DoviRpuOpaque* rpu = dovi_parse_nal_bytes(sampleBuffer.data() + nalBegin, nalSize, nullptr);
                            if (rpu != nullptr) {
                                if (dovi_zero_l5_if_needed(rpu)) {
                                    const DoviData* out_data = dovi_write_unspec62_nalu(rpu);
                                    if (out_data != nullptr && out_data->data != nullptr && out_data->len > 0U) {
                                        processed = true;
                                        processedNal.resize(out_data->len);
                                        std::memcpy(processedNal.data(), out_data->data, out_data->len);
                                        if (nalSize >= 2 && processedNal.size() >= 2) {
                                            processedNal[0] = sampleBuffer[nalBegin];
                                            processedNal[1] = sampleBuffer[nalBegin + 1];
                                        }
                                        dovi_data_free(out_data);
                                    }
                                }
                                dovi_rpu_free(rpu);
                            }
#endif
                        }
                    } else if (isEl) {
                        shouldDrop = true;
                    }
                }

                if (!shouldDrop && !processed && stripHdr10Plus) {
                    if (nalType == 39 || nalType == 40) {
                        std::vector<uint8_t> filtered;
                        if (filterSeiNal(sampleBuffer.data(), nalBegin, nalSize, filtered)) {
                            processed = true;
                            processedNal = std::move(filtered);
                            if (processedNal.empty()) {
                                shouldDrop = true;
                            }
                        }
                    }
                }

                if (shouldDrop) {
                    changed = true;
                } else if (processed) {
                    changed = true;
                    outputBuffer.insert(outputBuffer.end(), sampleBuffer.begin() + startCode, sampleBuffer.begin() + nalBegin);
                    outputBuffer.insert(outputBuffer.end(), processedNal.begin(), processedNal.end());
                } else {
                    outputBuffer.insert(outputBuffer.end(), sampleBuffer.begin() + startCode, sampleBuffer.begin() + nalEnd);
                }
            }
            scan = nalEnd;
        }
    }

    if (!changed) return packProcessResult(0, rpuCalls, rpuSuccesses);

    jsize maxOutLen = env->GetArrayLength(outBuffer);
    jsize outLen = static_cast<jsize>(outputBuffer.size());
    if (outLen > maxOutLen) {
        // Do not report counters here; the caller will grow the buffer and retry once.
        return packProcessResult(-outLen, 0, 0);
    }

    env->SetByteArrayRegion(outBuffer, 0, outLen, reinterpret_cast<const jbyte*>(outputBuffer.data()));
    return packProcessResult(outLen, rpuCalls, rpuSuccesses);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nuvio_tv_core_player_DoviBridge_nativeInspectRpu(
    JNIEnv* env,
    jclass /* clazz */,
    jbyteArray sample,
    jint offset,
    jint len
) {
#if DOVI_REAL_LINKED
    if (sample == nullptr || offset < 0 || len <= 0) return -1;
    const jsize sampleLen = env->GetArrayLength(sample);
    if (offset > sampleLen || len > sampleLen - offset) return -1;

    std::vector<uint8_t> input(static_cast<size_t>(len));
    env->GetByteArrayRegion(sample, offset, len, reinterpret_cast<jbyte*>(input.data()));
    return dovi_inspect_rpu_bytes(input.data(), input.size());
#else
    return -1;
#endif
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nuvio_tv_core_player_DoviBridge_nativeInspectRpuInVideoSample(
    JNIEnv* env,
    jclass /* clazz */,
    jbyteArray sample,
    jint sampleLen,
    jint nalFormat, // 0 for Annex-B, 1 for Length-Delimited
    jint nalLengthFieldLength
) {
#if DOVI_REAL_LINKED
    if (sample == nullptr || sampleLen <= 0) return -1;
    const jsize arrayLen = env->GetArrayLength(sample);
    if (sampleLen > arrayLen) return -1;

    std::vector<uint8_t> sampleBuffer(static_cast<size_t>(sampleLen));
    env->GetByteArrayRegion(sample, 0, sampleLen, reinterpret_cast<jbyte*>(sampleBuffer.data()));

    bool scanAnnexB = (nalFormat != 1);
    if (!scanAnnexB) {
        if (nalLengthFieldLength < 1 || nalLengthFieldLength > 4) {
            return -1;
        }
        int pos = 0;
        bool framingValid = true;
        while (pos + nalLengthFieldLength <= sampleLen) {
            int nalSize = 0;
            for (int i = 0; i < nalLengthFieldLength; ++i) {
                nalSize = (nalSize << 8) | (sampleBuffer[pos + i] & 0xFF);
            }
            int nalStart = pos + nalLengthFieldLength;
            if (nalSize <= 0 || nalSize > sampleLen - nalStart) {
                framingValid = false;
                break;
            }
            int nalType = (sampleBuffer[nalStart] >> 1) & 0x3F;
            if (nalType == 62) {
                jint inspected = dovi_inspect_rpu_bytes(sampleBuffer.data() + nalStart, static_cast<size_t>(nalSize));
                if (inspected >= 0) {
                    return inspected;
                }
            }
            pos = nalStart + nalSize;
        }
        if (framingValid && pos == sampleLen) {
            return -1;
        }
        // Only fall back to Annex-B if length-delimited framing did not cleanly parse
        // the sample (e.g. a caller passed Annex-B bytes with nalFormat == 1).
        scanAnnexB = true;
    }

    if (scanAnnexB) {
        int scan = 0;
        while (scan < sampleLen) {
            int startCode = findStartCode(sampleBuffer.data(), scan, sampleLen);
            if (startCode < 0) break;
            int scLen = startCodeLength(sampleBuffer.data(), startCode, sampleLen);
            int nalBegin = startCode + scLen;
            int nextStartCode = findStartCode(sampleBuffer.data(), nalBegin + 2, sampleLen);
            int nalEnd = (nextStartCode < 0) ? sampleLen : nextStartCode;
            if (nalBegin < nalEnd) {
                int nalSize = nalEnd - nalBegin;
                int nalType = (sampleBuffer[nalBegin] >> 1) & 0x3F;
                if (nalType == 62) {
                    jint inspected = dovi_inspect_rpu_bytes(sampleBuffer.data() + nalBegin, static_cast<size_t>(nalSize));
                    if (inspected >= 0) {
                        return inspected;
                    }
                }
            }
            scan = nalEnd;
        }
    }
    return -1;
#else
    return -1;
#endif
}


// Read-only field dump of an UNSPEC 62 RPU NAL parsed by dovi_parse_unspec62_nalu(), used to
// verify the app's Profile 8.1 RPU serializer against libdovi. Returns null when parsing fails
// or dovi_rpu_get_error() reports an error. Layout documented in DoviBridge.describeRpuForTesting.
extern "C" JNIEXPORT jlongArray JNICALL
Java_com_nuvio_tv_core_player_DoviBridge_nativeDescribeRpu(
    JNIEnv* env,
    jclass /* clazz */,
    jbyteArray nal
) {
#if DOVI_REAL_LINKED
    if (nal == nullptr) return nullptr;
    const jsize len = env->GetArrayLength(nal);
    if (len <= 2) return nullptr;
    std::vector<uint8_t> input(static_cast<size_t>(len));
    env->GetByteArrayRegion(nal, 0, len, reinterpret_cast<jbyte*>(input.data()));

    DoviRpuOpaque* rpu = dovi_parse_unspec62_nalu(input.data(), input.size());
    if (rpu == nullptr) return nullptr;
    if (dovi_rpu_get_error(rpu) != nullptr) {
        dovi_rpu_free(rpu);
        return nullptr;
    }
    const DoviRpuDataHeader* header = dovi_rpu_get_header(rpu);
    const DoviVdrDmData* dm = dovi_rpu_get_vdr_dm_data(rpu);
    const DoviRpuDataMapping* mapping = dovi_rpu_get_data_mapping(rpu);
    if (header == nullptr || dm == nullptr || mapping == nullptr) {
        if (header != nullptr) dovi_rpu_free_header(header);
        if (dm != nullptr) dovi_rpu_free_vdr_dm_data(dm);
        if (mapping != nullptr) dovi_rpu_free_data_mapping(mapping);
        dovi_rpu_free(rpu);
        return nullptr;
    }

    std::vector<jlong> out;
    out.reserve(64);
    out.push_back(header->guessed_profile);
    out.push_back(header->el_type != nullptr ? 1 : 0);
    out.push_back(header->rpu_type);
    out.push_back(header->rpu_format);
    out.push_back(header->vdr_rpu_profile);
    out.push_back(header->vdr_rpu_level);
    out.push_back(static_cast<jlong>(header->coefficient_log2_denom));
    out.push_back(static_cast<jlong>(header->bl_bit_depth_minus8));
    out.push_back(static_cast<jlong>(header->el_bit_depth_minus8));
    out.push_back(static_cast<jlong>(header->vdr_bit_depth_minus8));
    out.push_back(header->disable_residual_flag ? 1 : 0);
    out.push_back(header->vdr_dm_metadata_present_flag ? 1 : 0);
    out.push_back(static_cast<jlong>(dm->scene_refresh_flag));
    out.push_back(dm->source_min_pq);
    out.push_back(dm->source_max_pq);
    out.push_back(dm->source_diagonal);
    out.push_back(dm->signal_eotf);
    out.push_back(dm->signal_bit_depth);
    out.push_back(dm->signal_color_space);
    out.push_back(dm->signal_chroma_format);
    out.push_back(dm->signal_full_range_flag);
    out.push_back(dm->ycc_to_rgb_coef0);
    out.push_back(dm->ycc_to_rgb_coef1);
    out.push_back(dm->ycc_to_rgb_coef2);
    out.push_back(dm->ycc_to_rgb_coef3);
    out.push_back(dm->ycc_to_rgb_coef4);
    out.push_back(dm->ycc_to_rgb_coef5);
    out.push_back(dm->ycc_to_rgb_coef6);
    out.push_back(dm->ycc_to_rgb_coef7);
    out.push_back(dm->ycc_to_rgb_coef8);
    out.push_back(dm->ycc_to_rgb_offset0);
    out.push_back(dm->ycc_to_rgb_offset1);
    out.push_back(dm->ycc_to_rgb_offset2);
    out.push_back(dm->rgb_to_lms_coef0);
    out.push_back(dm->rgb_to_lms_coef1);
    out.push_back(dm->rgb_to_lms_coef2);
    out.push_back(dm->rgb_to_lms_coef3);
    out.push_back(dm->rgb_to_lms_coef4);
    out.push_back(dm->rgb_to_lms_coef5);
    out.push_back(dm->rgb_to_lms_coef6);
    out.push_back(dm->rgb_to_lms_coef7);
    out.push_back(dm->rgb_to_lms_coef8);
    out.push_back(static_cast<jlong>(dm->dm_data.num_ext_blocks));
    const DoviExtMetadataBlockLevel1* l1 = dm->dm_data.level1;
    out.push_back(l1 != nullptr ? 1 : 0);
    out.push_back(l1 != nullptr ? l1->min_pq : -1);
    out.push_back(l1 != nullptr ? l1->max_pq : -1);
    out.push_back(l1 != nullptr ? l1->avg_pq : -1);
    const DoviExtMetadataBlockLevel5* l5 = dm->dm_data.level5;
    out.push_back(l5 != nullptr ? 1 : 0);
    out.push_back(l5 != nullptr ? l5->active_area_left_offset : -1);
    out.push_back(l5 != nullptr ? l5->active_area_right_offset : -1);
    out.push_back(l5 != nullptr ? l5->active_area_top_offset : -1);
    out.push_back(l5 != nullptr ? l5->active_area_bottom_offset : -1);
    const DoviExtMetadataBlockLevel6* l6 = dm->dm_data.level6;
    out.push_back(l6 != nullptr ? 1 : 0);
    out.push_back(l6 != nullptr ? l6->max_display_mastering_luminance : -1);
    out.push_back(l6 != nullptr ? l6->min_display_mastering_luminance : -1);
    out.push_back(l6 != nullptr ? l6->max_content_light_level : -1);
    out.push_back(l6 != nullptr ? l6->max_frame_average_light_level : -1);
    out.push_back(dm->dm_data.level254 != nullptr ? 1 : 0);

    // rpu_data_mapping(): partition / colour fields, then 14 values per component curve.
    out.push_back(static_cast<jlong>(mapping->vdr_rpu_id));
    out.push_back(static_cast<jlong>(mapping->mapping_color_space));
    out.push_back(static_cast<jlong>(mapping->mapping_chroma_format_idc));
    out.push_back(static_cast<jlong>(mapping->num_x_partitions_minus1));
    out.push_back(static_cast<jlong>(mapping->num_y_partitions_minus1));
    out.push_back(mapping->nlq != nullptr ? 1 : 0);
    for (size_t cmp = 0; cmp < DoviNUM_COMPONENTS; ++cmp) {
        const DoviReshapingCurve& curve = mapping->curves[cmp];
        out.push_back(static_cast<jlong>(curve.num_pivots_minus2));
        out.push_back(static_cast<jlong>(curve.pivots.len));
        out.push_back(curve.pivots.len > 0U ? curve.pivots.data[0] : -1);
        out.push_back(curve.pivots.len > 0U ? curve.pivots.data[curve.pivots.len - 1U] : -1);
        out.push_back(curve.mapping_idc);
        const DoviPolynomialCurve* poly = curve.polynomial;
        out.push_back(poly != nullptr ? 1 : 0);
        out.push_back(poly != nullptr ? static_cast<jlong>(poly->poly_order_minus1.len) : -1);
        out.push_back(poly != nullptr && poly->poly_order_minus1.len > 0U
            ? static_cast<jlong>(poly->poly_order_minus1.data[0]) : -1);
        const DoviI64Data* coefInt =
            (poly != nullptr && poly->poly_coef_int.len > 0U) ? poly->poly_coef_int.list[0] : nullptr;
        const DoviU64Data* coef =
            (poly != nullptr && poly->poly_coef.len > 0U) ? poly->poly_coef.list[0] : nullptr;
        out.push_back(coefInt != nullptr ? static_cast<jlong>(coefInt->len) : -1);
        out.push_back(coefInt != nullptr && coefInt->len > 0U ? coefInt->data[0] : -1);
        out.push_back(coefInt != nullptr && coefInt->len > 1U ? coefInt->data[1] : -1);
        out.push_back(coef != nullptr && coef->len > 0U ? static_cast<jlong>(coef->data[0]) : -1);
        out.push_back(coef != nullptr && coef->len > 1U ? static_cast<jlong>(coef->data[1]) : -1);
        out.push_back(curve.mmr != nullptr ? 1 : 0);
    }

    dovi_rpu_free_header(header);
    dovi_rpu_free_vdr_dm_data(dm);
    dovi_rpu_free_data_mapping(mapping);
    dovi_rpu_free(rpu);

    jlongArray result = env->NewLongArray(static_cast<jsize>(out.size()));
    if (result == nullptr) return nullptr;
    env->SetLongArrayRegion(result, 0, static_cast<jsize>(out.size()), out.data());
    return result;
#else
    (void) env;
    (void) nal;
    return nullptr;
#endif
}
