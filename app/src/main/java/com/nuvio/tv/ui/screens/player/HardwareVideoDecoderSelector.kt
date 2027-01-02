package com.nuvio.tv.ui.screens.player

import android.media.MediaCodecList
import android.os.Build
import android.util.Log
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer

private val HARDWARE_FIRST_VIDEO_TYPES = setOf(
    MimeTypes.VIDEO_H264,
    MimeTypes.VIDEO_H265,
    MimeTypes.VIDEO_VP9,
    MimeTypes.VIDEO_AV1,
    MimeTypes.VIDEO_DOLBY_VISION,
)

private val SOFTWARE_DECODER_PREFIXES = listOf("omx.google.", "c2.android.", "c2.google.", "omx.ffmpeg.")
private const val MTK_CODEC2_DECODER_PREFIX = "c2.mtk."
private const val MTK_FALLBACK_OPERATING_RATE_BASE_FPS = 30f

/**
 * Android's software decoders are left out only when a hardware decoder supports this exact format
 * (profile, level, size), so a stream beyond the hardware still plays in software.
 */
internal fun <T> hardwareFirstVideoDecoders(
    mimeType: String?,
    decoders: List<T>,
    isSoftware: (T) -> Boolean,
    supportsFormat: (T) -> Boolean,
): List<T> {
    if (mimeType !in HARDWARE_FIRST_VIDEO_TYPES) return decoders
    val hardware = decoders.filterNot(isSoftware)
    return if (hardware.any(supportsFormat)) hardware else decoders
}

internal fun hardwareFirstVideoDecoders(format: Format, decoders: List<MediaCodecInfo>): List<MediaCodecInfo> =
    hardwareFirstVideoDecoders(format.sampleMimeType, decoders, ::isSoftwareDecoder) {
        runCatching { it.isFormatSupported(format) }.getOrDefault(false)
    }

/**
 * MediaTek Codec2 TV video decoders (`c2.mtk.*`) can stay off the hardware display/PQ pipeline if
 * initially configured on an off-display surface (placeholder or API 35+ detached surface) and
 * moved to the real `SurfaceView` later. Other decoders keep upstream Media3 surface behavior.
 */
internal fun requiresRealSurfaceForInitialCodec(codecName: String): Boolean =
    codecName.startsWith(MTK_CODEC2_DECODER_PREFIX, ignoreCase = true)

/**
 * MediaTek Codec2 TV video decoders (`c2.mtk.*`) stay in their 1.0x frame-rate-control mode
 * when `KEY_OPERATING_RATE` is never sent (e.g. MKVs where `Format.frameRate == NO_VALUE`, or
 * 23.976 fps streams at 1.25x where `29.97 <= 30f`). Returning `30f * speed` for unset/sub-30f
 * rates lets Media3 clamp `<= 30f` to unset before any boost, send `KEY_OPERATING_RATE` above
 * `1.0x`, and update in place without reinitializing the codec on return to `1.0x`.
 */
internal fun resolveMtkCodecOperatingRate(
    targetPlaybackSpeed: Float,
    superOperatingRate: Float,
): Float {
    if (!targetPlaybackSpeed.isFinite() || targetPlaybackSpeed <= 0f) return superOperatingRate
    val missingRate = superOperatingRate <= 0f
    val belowThresholdAbove1x =
        targetPlaybackSpeed > 1f && superOperatingRate <= MTK_FALLBACK_OPERATING_RATE_BASE_FPS
    return if (missingRate || belowThresholdAbove1x) {
        MTK_FALLBACK_OPERATING_RATE_BASE_FPS * targetPlaybackSpeed
    } else {
        superOperatingRate
    }
}

/**
 * Startup gate for [HardwareFirstVideoRenderer], applied only to decoders matching
 * [requiresRealSurfaceForInitialCodec] (`c2.mtk.*`).
 *
 * Keeps new non-tunneled `c2.mtk.*` codec creation off Media3's placeholder and detached surfaces
 * until a real output surface is attached, and suppresses Media3's `getCodec() == null` readiness
 * shortcut only while [isAwaitingRealSurface] is true before a codec has been initialized since
 * the last renderer reset (or transition from tunneled to non-tunneled playback). Non-`c2.mtk.*`
 * decoders never engage this gate and pass straight through to upstream Media3.
 *
 * Once a codec exists, Media3's own `VideoFrameReleaseControl` gates readiness on first-frame
 * release (and resets across seeks, surface changes, and stream changes); parking an existing live
 * codec on its placeholder/detached surface across surface loss keeps upstream Media3 behavior,
 * and if Media3 releases the codec mid-session (e.g. flush-release on disable or background
 * reclamation), [hasInitializedCodec] stays true across re-enable (and [isAwaitingRealSurface]
 * stays false) so a paused player does not enter `STATE_BUFFERING`.
 *
 * If the gate blocks in the foreground without a surface for [surfaceWaitTimeoutMs], it drops for
 * this renderer until [onReset] (falling back to upstream Media3 placeholder/readiness behavior)
 * so a missing surface cannot leave playback stuck in `STATE_BUFFERING`. The timer pauses and
 * resets while backgrounded so leaving the app during startup does not initialize a codec on a
 * placeholder surface. `VIDEO_EFFECT` (`VideoSink`) is unaffected.
 */
internal class HardwareVideoStartupGate(
    private val surfaceWaitTimeoutMs: Long = DEFAULT_SURFACE_WAIT_TIMEOUT_MS,
    private val onSurfaceWaitTimeout: (waitedMs: Long) -> Unit = {},
) {
    companion object {
        const val DEFAULT_SURFACE_WAIT_TIMEOUT_MS = 2_000L
        private const val UNSET_MS = Long.MIN_VALUE
    }

    var hasInitializedCodec: Boolean = false
        private set

    var isAwaitingRealSurface: Boolean = false
        private set

    var timedOutWaitingForSurface: Boolean = false
        private set

    private var wasTunneled: Boolean = false
    private var foregroundWaitStartedAtMs: Long = UNSET_MS

    fun onEnabled(hasCodec: Boolean, tunneling: Boolean) {
        foregroundWaitStartedAtMs = UNSET_MS
        isAwaitingRealSurface = false
        if (hasCodec) {
            hasInitializedCodec = true
        } else if (wasTunneled && !tunneling) {
            // MediaCodecVideoRenderer.onEnabled() releases a retained tunneled codec when switching
            // to non-tunneled playback; re-arm the gate for the new non-tunneled codec.
            hasInitializedCodec = false
            timedOutWaitingForSurface = false
        }
        wasTunneled = tunneling
    }

    fun onCodecInitialized() {
        hasInitializedCodec = true
        isAwaitingRealSurface = false
        foregroundWaitStartedAtMs = UNSET_MS
    }

    fun onReset() {
        hasInitializedCodec = false
        isAwaitingRealSurface = false
        wasTunneled = false
        foregroundWaitStartedAtMs = UNSET_MS
        timedOutWaitingForSurface = false
    }

    fun shouldAllowOffDisplaySurface(
        hasCodec: Boolean,
        superAllowed: Boolean,
        tunneling: Boolean = false,
        nowMs: Long = 0L,
        isInBackground: Boolean = false,
    ): Boolean {
        if (!superAllowed) return false
        if (hasCodec || tunneling || timedOutWaitingForSurface) return true
        val timedOut = checkForegroundWaitTimeout(nowMs = nowMs, isInBackground = isInBackground)
        if (!timedOut && !hasInitializedCodec) {
            isAwaitingRealSurface = true
        }
        return timedOut
    }

    fun isReady(
        superReady: Boolean,
        tunneling: Boolean,
        hasCodec: Boolean,
        nowMs: Long = 0L,
        isInBackground: Boolean = false,
    ): Boolean {
        if (!superReady) return false
        if (!isAwaitingRealSurface || tunneling || hasCodec || hasInitializedCodec || timedOutWaitingForSurface) {
            return true
        }
        return checkForegroundWaitTimeout(nowMs = nowMs, isInBackground = isInBackground)
    }

    private fun checkForegroundWaitTimeout(nowMs: Long, isInBackground: Boolean): Boolean {
        if (isInBackground) {
            foregroundWaitStartedAtMs = UNSET_MS
            return false
        }
        if (foregroundWaitStartedAtMs == UNSET_MS) {
            foregroundWaitStartedAtMs = nowMs
            return false
        }
        val waitedMs = nowMs - foregroundWaitStartedAtMs
        if (waitedMs >= surfaceWaitTimeoutMs) {
            timedOutWaitingForSurface = true
            isAwaitingRealSurface = false
            onSurfaceWaitTimeout(waitedMs)
            return true
        }
        return false
    }
}

/**
 * The platform video renderer with [hardwareFirstVideoDecoders] applied to its decoder list
 * and [HardwareVideoStartupGate] keeping new non-tunneled `c2.mtk.*` codec creation on the real
 * surface.
 */
internal class HardwareFirstVideoRenderer(
    builder: MediaCodecVideoRenderer.Builder,
    private val isInBackgroundProvider: () -> Boolean = { false },
) : MediaCodecVideoRenderer(builder) {
    private val startupGate = HardwareVideoStartupGate(
        onSurfaceWaitTimeout = { waitedMs ->
            Log.w(
                PlayerRuntimeController.TAG,
                "VIDEO_STARTUP_GATE: no video surface after ${waitedMs}ms in foreground; " +
                    "falling back to default Media3 surface behavior",
            )
        },
    )

    override fun getDecoderInfos(
        mediaCodecSelector: MediaCodecSelector,
        format: Format,
        requiresSecureDecoder: Boolean,
    ): List<MediaCodecInfo> =
        hardwareFirstVideoDecoders(format, super.getDecoderInfos(mediaCodecSelector, format, requiresSecureDecoder))

    override fun getCodecOperatingRateV23(
        targetPlaybackSpeed: Float,
        format: Format,
        streamFormats: Array<Format>,
    ): Float {
        val rate = super.getCodecOperatingRateV23(targetPlaybackSpeed, format, streamFormats)
        if (codecInfo?.name?.startsWith(MTK_CODEC2_DECODER_PREFIX, ignoreCase = true) == true) {
            return resolveMtkCodecOperatingRate(targetPlaybackSpeed, rate)
        }
        return rate
    }

    override fun onEnabled(joining: Boolean, mayRenderStartOfStream: Boolean) {
        super.onEnabled(joining, mayRenderStartOfStream)
        // Check after super.onEnabled(), which releases a retained codec when tunneling changes.
        startupGate.onEnabled(hasCodec = codec != null, tunneling = configuration.tunneling)
    }

    override fun onCodecInitialized(
        name: String,
        codecConfiguration: MediaCodecAdapter.Configuration,
        initializedTimestampMs: Long,
        initializationDurationMs: Long,
    ) {
        super.onCodecInitialized(name, codecConfiguration, initializedTimestampMs, initializationDurationMs)
        startupGate.onCodecInitialized()
    }

    override fun shouldDiscardDecoderInputBuffer(buffer: DecoderInputBuffer): Boolean {
        if (super.shouldDiscardDecoderInputBuffer(buffer)) return true
        val dv = codec as? OmxDvPrimingAdapter ?: return false
        if (dv.shouldDiscard(buffer, codecInputFormat, lastResetPositionUs > streamOffsetUs, configuration.tunneling)) {
            buffer.clear()
            return true
        }
        return false
    }

    override fun onReset() {
        try {
            super.onReset()
        } finally {
            startupGate.onReset()
        }
    }

    /**
     * Create a new `c2.mtk.*` video codec on the real output surface only (unless the foreground
     * wait timeout elapses). Once a codec exists, Media3 may park that live codec on its
     * placeholder surface across a surface loss as it does by default. Non-`c2.mtk.*` decoders
     * keep upstream Media3 behavior untouched.
     *
     * Observed on a MediaTek MT5896 TV: a `c2.mtk.*` codec configured on Media3's
     * `PlaceholderSurface` and moved to the `SurfaceView` later stays off the TV's hardware video
     * pipeline (no HDR picture mode and ~80 ms A/V offset shift).
     */
    override fun shouldUsePlaceholderSurface(codecInfo: MediaCodecInfo): Boolean {
        if (!requiresRealSurfaceForInitialCodec(codecInfo.name)) {
            return super.shouldUsePlaceholderSurface(codecInfo)
        }
        return startupGate.shouldAllowOffDisplaySurface(
            hasCodec = codec != null,
            superAllowed = super.shouldUsePlaceholderSurface(codecInfo),
            tunneling = configuration.tunneling,
            nowMs = clock.elapsedRealtime(),
            isInBackground = isInBackgroundProvider(),
        )
    }

    /** Same `c2.mtk.*` real-surface rule for API 35+ detached-surface codecs. */
    override fun shouldUseDetachedSurface(codecInfo: MediaCodecInfo): Boolean {
        if (!requiresRealSurfaceForInitialCodec(codecInfo.name)) {
            return super.shouldUseDetachedSurface(codecInfo)
        }
        return startupGate.shouldAllowOffDisplaySurface(
            hasCodec = codec != null,
            superAllowed = super.shouldUseDetachedSurface(codecInfo),
            tunneling = configuration.tunneling,
            nowMs = clock.elapsedRealtime(),
            isInBackground = isInBackgroundProvider(),
        )
    }

    override fun isReady(): Boolean {
        if (!startupGate.isAwaitingRealSurface) {
            return super.isReady()
        }
        return startupGate.isReady(
            superReady = super.isReady(),
            tunneling = configuration.tunneling,
            hasCodec = codec != null,
            nowMs = clock.elapsedRealtime(),
            isInBackground = isInBackgroundProvider(),
        )
    }
}

internal fun isSoftwareDecoder(info: MediaCodecInfo): Boolean =
    info.softwareOnly || hasSoftwareDecoderName(info.name)

internal fun hasSoftwareDecoderName(name: String): Boolean {
    val lower = name.lowercase()
    return SOFTWARE_DECODER_PREFIXES.any { lower.startsWith(it) }
}

/** Extension decoders (libdav1d, libgav1, ffmpeg) are always software. */
internal fun isSoftwareVideoDecoderName(name: String, softwareOnlyNames: Set<String>): Boolean {
    val lower = name.lowercase()
    return lower in softwareOnlyNames ||
        hasSoftwareDecoderName(lower) ||
        lower.startsWith("lib") ||
        lower.startsWith("ffmpeg")
}

internal val softwareOnlyDecoderNames: Set<String> by lazy {
    if (Build.VERSION.SDK_INT < 29) return@lazy emptySet()
    runCatching {
        MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
            .filter { !it.isEncoder && it.isSoftwareOnly }
            .map { it.name.lowercase() }
            .toSet()
    }.getOrDefault(emptySet())
}
