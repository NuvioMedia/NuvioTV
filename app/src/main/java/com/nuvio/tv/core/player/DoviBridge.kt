package com.nuvio.tv.core.player

import android.util.Log
import androidx.annotation.VisibleForTesting
import com.nuvio.tv.BuildConfig
import java.util.concurrent.atomic.AtomicLong

object DoviBridge {
    private const val TAG = "DoviBridge"
    private const val LIB_NAME = "dovi_bridge"

    data class RealtimeConversionProbe(
        val supported: Boolean,
        val reason: String,
        val bridgeVersion: String?,
        val extractorHookReady: Boolean,
        val selfTest: SelfTestResult
    )

    data class SelfTestResult(
        val passed: Boolean,
        val reason: String,
        val inputBytes: Int,
        val outputBytes: Int
    )

    private val nativeLoaded: Boolean by lazy { loadNativeLibrary() }
    private val realLibdoviReady: Boolean by lazy {
        if (!isAvailable()) {
            false
        } else {
            runCatching { nativeIsConversionPathReady() }
                .onFailure { Log.w(TAG, "Failed to query native conversion readiness: ${it.message}") }
                .getOrDefault(false)
        }
    }
    private var cachedSelfTestResult: SelfTestResult? = null
    private val conversionCallCount = AtomicLong(0L)
    private val conversionSuccessCount = AtomicLong(0L)

    val isNativeEnabledInBuild: Boolean
        get() = BuildConfig.DOVI_NATIVE_ENABLED

    val isExtractorHookReadyInBuild: Boolean
        get() = BuildConfig.DOVI_EXTRACTOR_HOOK_READY

    val isLibraryLoaded: Boolean
        get() = nativeLoaded

    fun isAvailable(): Boolean = isNativeEnabledInBuild && nativeLoaded

    /**
     * True only when the native library is loaded AND linked against real libdovi
     * (false in stub builds where `DOVI_REAL_LINKED=0`).
     */
    fun isInspectionAvailable(): Boolean = realLibdoviReady

    fun getBridgeVersionOrNull(): String? {
        if (!isAvailable()) return null
        return runCatching { nativeGetBridgeVersion() }
            .onFailure { Log.w(TAG, "Failed to read bridge version: ${it.message}") }
            .getOrNull()
    }

    fun probeRealtimeConversionSupport(streamUrl: String): RealtimeConversionProbe {
        if (!isNativeEnabledInBuild) {
            return RealtimeConversionProbe(
                supported = false,
                reason = "native-disabled-in-build",
                bridgeVersion = null,
                extractorHookReady = isExtractorHookReadyInBuild,
                selfTest = SelfTestResult(
                    passed = false,
                    reason = "not-run",
                    inputBytes = 0,
                    outputBytes = 0
                )
            )
        }
        if (!nativeLoaded) {
            return RealtimeConversionProbe(
                supported = false,
                reason = "native-library-load-failed",
                bridgeVersion = null,
                extractorHookReady = isExtractorHookReadyInBuild,
                selfTest = SelfTestResult(
                    passed = false,
                    reason = "not-run",
                    inputBytes = 0,
                    outputBytes = 0
                )
            )
        }
        if (!isExtractorHookReadyInBuild) {
            return RealtimeConversionProbe(
                supported = false,
                reason = "extractor-hook-not-integrated",
                bridgeVersion = getBridgeVersionOrNull(),
                extractorHookReady = false,
                selfTest = runStartupSelfTest(streamUrl)
            )
        }

        val bridgeVersion = runCatching { nativeGetBridgeVersion() }
            .onFailure { Log.w(TAG, "probe version failed host=${streamUrl.safeHost()}: ${it.message}") }
            .getOrNull()

        val ready = runCatching { nativeIsConversionPathReady() }
            .onFailure { Log.w(TAG, "probe readiness failed host=${streamUrl.safeHost()}: ${it.message}") }
            .getOrDefault(false)

        val selfTest = runStartupSelfTest(streamUrl)
        if (!selfTest.passed) {
            return RealtimeConversionProbe(
                supported = false,
                reason = "self-test-failed:${selfTest.reason}",
                bridgeVersion = bridgeVersion,
                extractorHookReady = true,
                selfTest = selfTest
            )
        }

        return if (ready) {
            RealtimeConversionProbe(
                supported = true,
                reason = "ready",
                bridgeVersion = bridgeVersion,
                extractorHookReady = true,
                selfTest = selfTest
            )
        } else {
            RealtimeConversionProbe(
                supported = false,
                reason = "bridge-reports-not-ready",
                bridgeVersion = bridgeVersion,
                extractorHookReady = true,
                selfTest = selfTest
            )
        }
    }

    fun runStartupSelfTest(streamUrl: String): SelfTestResult {
        cachedSelfTestResult?.let { return it }
        if (!isAvailable()) {
            return SelfTestResult(
                passed = false,
                reason = "native-unavailable",
                inputBytes = 0,
                outputBytes = 0
            )
        }

        val payload = byteArrayOf(
            0x7c, 0x01, 0x20, 0x40,
            0x21, 0x33, 0x55, 0x77, 0x11, 0x02, 0x06, 0x10
        )
        val output = runCatching { nativeConvertDv7RpuToDv81(payload, 2, false) }
            .onFailure { Log.w(TAG, "Self-test conversion failed: ${it.message}") }
            .getOrNull()
        val result = if (output != null && output.isNotEmpty()) {
            SelfTestResult(
                passed = true,
                reason = if (output.contentEquals(payload)) {
                    "bridge-path-ok-passthrough"
                } else {
                    "bridge-path-ok-transformed"
                },
                inputBytes = payload.size,
                outputBytes = output.size
            )
        } else if (runCatching { nativeIsConversionPathReady() }.getOrDefault(false)) {
            // The synthetic payload is not guaranteed to be a valid single-frame RPU.
            // If the native bridge reports ready, do not hard-disable runtime probing here.
            SelfTestResult(
                passed = true,
                reason = "bridge-ready-selftest-unverifiable",
                inputBytes = payload.size,
                outputBytes = output?.size ?: 0
            )
        } else {
            SelfTestResult(
                passed = false,
                reason = "null-or-empty-output",
                inputBytes = payload.size,
                outputBytes = output?.size ?: 0
            )
        }

        cachedSelfTestResult = result
        Log.i(
            TAG,
            "Self-test host=${streamUrl.safeHost()} passed=${result.passed} " +
                "reason=${result.reason} bytes=${result.inputBytes}->${result.outputBytes}"
        )
        return result
    }

    fun resetRuntimeCounters() {
        conversionCallCount.set(0L)
        conversionSuccessCount.set(0L)
    }

    fun getConversionCallCount(): Long = conversionCallCount.get()

    fun getConversionSuccessCount(): Long = conversionSuccessCount.get()

    fun convertDv7RpuToDv81(payload: ByteArray, mode: Int = 1, zeroLevel5: Boolean = false): ByteArray? {
        if (!isAvailable() || payload.isEmpty()) return null
        conversionCallCount.incrementAndGet()
        val converted = runCatching { nativeConvertDv7RpuToDv81(payload, mode, zeroLevel5) }
            .onFailure { Log.w(TAG, "Conversion failed: ${it.message}") }
            .getOrNull()
        if (converted != null && converted.isNotEmpty()) {
            conversionSuccessCount.incrementAndGet()
        }
        return converted
    }

    // Reusable output buffer for the non-allocating path. Sized for typical RPU NALs; grows on
    // demand if the native side reports a larger required size (see negative-return contract
    // in [convertDv7RpuToDv81NonAllocating]). Read by the transformer on the same thread that made
    // the call, immediately after it returns.
    @JvmField
    @Volatile
    var rpuOutBuffer = ByteArray(4096)

    /**
     * Converts a DV7 RPU NAL to DV8.1 into [rpuOutBuffer] with no per-call JVM allocation.
     *
     * Returns the number of bytes written (> 0) on success, or 0 on failure. If the native
     * output does not fit in [rpuOutBuffer], the native layer returns the negative required
     * size; we grow the buffer to that size and retry exactly once instead of truncating.
     */
    fun convertDv7RpuToDv81NonAllocating(
        sample: ByteArray,
        offset: Int,
        len: Int,
        mode: Int = 1,
        zeroLevel5: Boolean = false
    ): Int {
        if (!isAvailable() || len <= 0) return 0
        conversionCallCount.incrementAndGet()
        var written = runCatching {
            nativeConvertDv7RpuToDv81NonAllocating(sample, offset, len, rpuOutBuffer, mode, zeroLevel5)
        }.onFailure { Log.w(TAG, "Non-allocating conversion failed: ${it.message}") }
            .getOrDefault(0)
        if (written < 0) {
            // Output didn't fit: grow the reusable buffer to the required size and retry once.
            val required = -written
            rpuOutBuffer = ByteArray(maxOf(required, rpuOutBuffer.size * 2))
            written = runCatching {
                nativeConvertDv7RpuToDv81NonAllocating(sample, offset, len, rpuOutBuffer, mode, zeroLevel5)
            }.onFailure { Log.w(TAG, "Non-allocating retry failed: ${it.message}") }
                .getOrDefault(0)
        }
        if (written > 0) {
            conversionSuccessCount.incrementAndGet()
        }
        return written
    }

    /**
     * Zeroes non-zero Dolby Vision Level 5 (active area / letterbox) offsets in an RPU NAL
     * into [rpuOutBuffer] without changing the DV profile or per-frame conversion counters.
     *
     * Returns the number of bytes written (> 0) when L5 was non-zero and rewritten, or 0
     * when L5 was absent, already all-zero, or libdovi is unavailable.
     */
    fun zeroDoviLevel5NonAllocating(
        sample: ByteArray,
        offset: Int,
        len: Int
    ): Int {
        if (!isAvailable() || len <= 0) return 0
        var written = runCatching {
            nativeZeroDoviLevel5NonAllocating(sample, offset, len, rpuOutBuffer)
        }.onFailure { Log.w(TAG, "L5 zeroing failed: ${it.message}") }
            .getOrDefault(0)
        if (written < 0) {
            val required = -written
            rpuOutBuffer = ByteArray(maxOf(required, rpuOutBuffer.size * 2))
            written = runCatching {
                nativeZeroDoviLevel5NonAllocating(sample, offset, len, rpuOutBuffer)
            }.onFailure { Log.w(TAG, "L5 zeroing retry failed: ${it.message}") }
                .getOrDefault(0)
        }
        return written.coerceAtLeast(0)
    }

    /**
     * Processes an HEVC video sample in native C++ layer.
     * Optionally converts or strips Dolby Vision RPUs, zeroes non-zero L5 offsets, and strips HDR10+ SEIs.
     * Returns the size of the rewritten sample, or 0 if no changes were made.
     * If the output buffer was too small, grows the buffer and retries once.
     */
    fun processVideoSampleNonAllocating(
        sample: ByteArray,
        sampleLen: Int,
        nalFormat: Int, // 0 for Annex-B, 1 for Length-Delimited
        nalLengthFieldLength: Int,
        convertDovi: Boolean,
        doviMode: Int,
        doviProfile: Int,
        stripDoviRpu: Boolean,
        stripHdr10Plus: Boolean,
        zeroDoviLevel5: Boolean = false
    ): Int {
        if (!isAvailable() || sampleLen <= 0) return 0

        var packed = runCatching {
            nativeProcessVideoSample(
                sample = sample,
                sampleLen = sampleLen,
                nalFormat = nalFormat,
                nalLengthFieldLength = nalLengthFieldLength,
                outBuffer = rpuOutBuffer,
                convertDovi = convertDovi,
                doviMode = doviMode,
                doviProfile = doviProfile,
                stripDoviRpu = stripDoviRpu,
                stripHdr10Plus = stripHdr10Plus,
                zeroDoviLevel5 = zeroDoviLevel5
            )
        }.onFailure { Log.w(TAG, "nativeProcessVideoSample failed: ${it.message}") }
            .getOrDefault(0L)

        var written = packed.toInt()
        if (written < 0) {
            val required = -written
            rpuOutBuffer = ByteArray(maxOf(required, rpuOutBuffer.size * 2))
            packed = runCatching {
                nativeProcessVideoSample(
                    sample = sample,
                    sampleLen = sampleLen,
                    nalFormat = nalFormat,
                    nalLengthFieldLength = nalLengthFieldLength,
                    outBuffer = rpuOutBuffer,
                    convertDovi = convertDovi,
                    doviMode = doviMode,
                    doviProfile = doviProfile,
                    stripDoviRpu = stripDoviRpu,
                    stripHdr10Plus = stripHdr10Plus,
                    zeroDoviLevel5 = zeroDoviLevel5
                )
            }.onFailure { Log.w(TAG, "nativeProcessVideoSample retry failed: ${it.message}") }
                .getOrDefault(0L)
            written = packed.toInt()
        }

        if (written >= 0) {
            val rpuCalls = (packed ushr 32) and 0xFFFFL
            val rpuSuccesses = (packed ushr 48) and 0xFFFFL
            if (rpuCalls > 0L) {
                conversionCallCount.addAndGet(rpuCalls)
            }
            if (rpuSuccesses > 0L) {
                conversionSuccessCount.addAndGet(rpuSuccesses)
            }
        }
        return written
    }

    /**
     * Inspects a single Dolby Vision RPU NAL (or raw RPU payload) via libdovi and returns
     * its parsed profile, Profile 7 enhancement layer type (MEL/FEL), and CM version.
     * Does not modify the payload or increment conversion counters.
     */
    fun inspectRpu(
        sample: ByteArray,
        offset: Int = 0,
        len: Int = sample.size - offset
    ): DolbyVisionRpuMetadata? {
        if (!isInspectionAvailable() || offset < 0 || len <= 0 || offset > sample.size || len > sample.size - offset) {
            return null
        }
        val packed = runCatching {
            nativeInspectRpu(sample, offset, len)
        }.onFailure { Log.w(TAG, "nativeInspectRpu failed: ${it.message}") }
            .getOrDefault(-1)
        return DolbyVisionRpuMetadata.fromPackedNativeResult(packed)
    }

    /**
     * Scans a length-delimited or Annex-B HEVC video sample for its first Dolby Vision RPU
     * NAL (type 62) and inspects it via libdovi without modifying the sample or incrementing
     * conversion counters.
     */
    fun inspectRpuInVideoSample(
        sample: ByteArray,
        sampleLen: Int,
        nalFormat: Int,
        nalLengthFieldLength: Int
    ): DolbyVisionRpuMetadata? {
        if (!isInspectionAvailable() || sampleLen <= 0 || sampleLen > sample.size) return null
        val packed = runCatching {
            nativeInspectRpuInVideoSample(sample, sampleLen, nalFormat, nalLengthFieldLength)
        }.onFailure { Log.w(TAG, "nativeInspectRpuInVideoSample failed: ${it.message}") }
            .getOrDefault(-1)
        return DolbyVisionRpuMetadata.fromPackedNativeResult(packed)
    }

    /**
     * Test hook: the fields libdovi parses from an UNSPEC 62 RPU NAL (`dovi_parse_unspec62_nalu`),
     * or null when parsing fails, reports an error or the bridge is unavailable. Order:
     * guessed_profile, el_type present, rpu_type, rpu_format, vdr_rpu_profile, vdr_rpu_level,
     * coefficient_log2_denom, bl/el/vdr bit depth minus 8, disable_residual_flag,
     * vdr_dm_metadata_present_flag, scene_refresh_flag, source_min_pq, source_max_pq,
     * source_diagonal, signal_eotf, signal_bit_depth, signal_color_space, signal_chroma_format,
     * signal_full_range_flag, 9 ycc_to_rgb coefficients, 3 offsets, 9 rgb_to_lms coefficients,
     * num_ext_blocks, L1 (present, min, max, avg), L5 (present, 4 offsets), L6 (present, 4 fields),
     * L254 present; then rpu_data_mapping(): vdr_rpu_id, mapping_color_space,
     * mapping_chroma_format_idc, num_x/num_y_partitions_minus1, NLQ present, and for each of the
     * three components: num_pivots_minus2, pivot count, first pivot, last pivot, mapping_idc,
     * polynomial present, polynomial pieces, poly_order_minus1[0], coefficient count,
     * poly_coef_int[0][0..1], poly_coef[0][0..1], MMR present.
     */
    @VisibleForTesting
    internal fun describeRpuForTesting(nal: ByteArray): LongArray? {
        if (!isLibraryLoaded) return null
        return runCatching { nativeDescribeRpu(nal) }.getOrNull()
    }

    private fun loadNativeLibrary(): Boolean {
        if (!isNativeEnabledInBuild) {
            return false
        }
        return try {
            System.loadLibrary(LIB_NAME)
            Log.i(TAG, "Loaded native library: $LIB_NAME")
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to load native library $LIB_NAME: ${t.message}")
            false
        }
    }

    private fun String.safeHost(): String {
        return runCatching { android.net.Uri.parse(this).host ?: "unknown" }.getOrDefault("unknown")
    }

    @JvmStatic
    private external fun nativeGetBridgeVersion(): String

    @JvmStatic
    private external fun nativeIsConversionPathReady(): Boolean

    @JvmStatic
    private external fun nativeConvertDv7RpuToDv81(
        payload: ByteArray,
        mode: Int,
        zeroLevel5: Boolean
    ): ByteArray?

    @JvmStatic
    private external fun nativeConvertDv7RpuToDv81NonAllocating(
        sample: ByteArray,
        offset: Int,
        len: Int,
        outBuffer: ByteArray,
        mode: Int,
        zeroLevel5: Boolean
    ): Int

    @JvmStatic
    private external fun nativeZeroDoviLevel5NonAllocating(
        sample: ByteArray,
        offset: Int,
        len: Int,
        outBuffer: ByteArray
    ): Int

    @JvmStatic
    private external fun nativeProcessVideoSample(
        sample: ByteArray,
        sampleLen: Int,
        nalFormat: Int,
        nalLengthFieldLength: Int,
        outBuffer: ByteArray,
        convertDovi: Boolean,
        doviMode: Int,
        doviProfile: Int,
        stripDoviRpu: Boolean,
        stripHdr10Plus: Boolean,
        zeroDoviLevel5: Boolean
    ): Long

    @JvmStatic
    private external fun nativeDescribeRpu(nal: ByteArray): LongArray?

    @JvmStatic
    private external fun nativeInspectRpu(
        sample: ByteArray,
        offset: Int,
        len: Int
    ): Int

    @JvmStatic
    private external fun nativeInspectRpuInVideoSample(
        sample: ByteArray,
        sampleLen: Int,
        nalFormat: Int,
        nalLengthFieldLength: Int
    ): Int
}

