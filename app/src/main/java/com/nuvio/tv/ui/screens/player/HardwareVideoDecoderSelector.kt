package com.nuvio.tv.ui.screens.player

import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.FormatHolder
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
 *
 * It also fills in the frame rate of streams whose container does not declare one (some MKV files
 * have no default duration). Without it the codec is configured with no frame rate and MediaTek TV
 * SoCs then assume 60 fps, which makes 24p content judder. The rate is measured from the first
 * sample timestamps; the codec is then configured again with it through [onFrameRateMeasured],
 * which is expected to seek to the current position.
 */
internal class HardwareFirstVideoRenderer(
    builder: MediaCodecVideoRenderer.Builder,
    private val isInBackgroundProvider: () -> Boolean = { false },
    private val onFrameRateMeasured: () -> Unit = {},
) : MediaCodecVideoRenderer(builder) {
    private val sampleTimesUs = ArrayList<Long>()
    /** MIME type and size of the stream being measured; null while the format declares a rate. */
    private var rateLessStreamKey: String? = null
    private var measuredFrameRate = Format.NO_VALUE.toFloat()
    private var measureAttempts = 0
    private var gaveUp = false
    /** Measured rate the current codec was configured with, or [Format.NO_VALUE]. */
    private var codecMeasuredFrameRate = Format.NO_VALUE.toFloat()
    private var configuringMeasuredFrameRate = Format.NO_VALUE.toFloat()
    private var reconfigurePending = false
    private var reconfigureRequestedAtMs = 0L
    private var reconfigureRequests = 0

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

    override fun onInputFormatChanged(formatHolder: FormatHolder): DecoderReuseEvaluation? {
        val format = formatHolder.format
        if (format != null) {
            // Measure again only when the stream itself changes (declared rate, MIME type or size),
            // so a rate measured or given up on is kept across period and variant boundaries.
            val key = if (format.frameRate > 0f) null else "${format.sampleMimeType} ${format.width}x${format.height}"
            if (key != rateLessStreamKey) {
                rateLessStreamKey = key
                resetFrameRateMeasurement()
            }
        }
        return super.onInputFormatChanged(formatHolder)
    }

    override fun getMediaFormat(
        format: Format,
        codecMimeType: String,
        codecMaxValues: CodecMaxValues,
        codecOperatingRate: Float,
        deviceNeedsNoPostProcessWorkaround: Boolean,
        tunnelingAudioSessionId: Int,
    ): MediaFormat {
        val mediaFormat = super.getMediaFormat(
            format, codecMimeType, codecMaxValues, codecOperatingRate,
            deviceNeedsNoPostProcessWorkaround, tunnelingAudioSessionId
        )
        configuringMeasuredFrameRate = Format.NO_VALUE.toFloat()
        if (!(format.frameRate > 0f) && measuredFrameRate > 0f) {
            mediaFormat.setFloat(MediaFormat.KEY_FRAME_RATE, measuredFrameRate)
            configuringMeasuredFrameRate = measuredFrameRate
            Log.i(FRAME_RATE_TAG, "Codec configured with measured frame rate $measuredFrameRate fps")
        }
        return mediaFormat
    }

    override fun onQueueInputBuffer(buffer: DecoderInputBuffer) {
        super.onQueueInputBuffer(buffer)
        if (buffer.isEndOfStream || rateLessStreamKey == null || gaveUp) return
        if (!needsFrameRateFallback(codecInfo?.name)) return
        if (measuredFrameRate > 0f) {
            maybeRequestCodecReconfiguration()
            return
        }
        sampleTimesUs.add(buffer.timeUs)
        if (sampleTimesUs.size < FRAME_RATE_SAMPLE_COUNT) return
        val spanUs = sampleTimesUs.max() - sampleTimesUs.min()
        if (spanUs < FRAME_RATE_MIN_SPAN_US && sampleTimesUs.size < FRAME_RATE_MAX_SAMPLE_COUNT) return
        val rate = estimateFrameRate(sampleTimesUs)
        sampleTimesUs.clear()
        if (rate == null) {
            measureAttempts++
            Log.i(FRAME_RATE_TAG, "Could not measure a frame rate (attempt $measureAttempts)")
            if (measureAttempts >= FRAME_RATE_MAX_ATTEMPTS) gaveUp = true // leave the stream alone
            return
        }
        measuredFrameRate = rate
        Log.i(FRAME_RATE_TAG, "Stream has no frame rate; measured $rate fps from sample timestamps")
        maybeRequestCodecReconfiguration()
    }

    /**
     * Asks for a seek so the codec is released and created again with [measuredFrameRate]
     * (see [shouldReleaseCodecInsteadOfFlushing]). Asked again if no reset happened, since the
     * seek can be dropped or refused (live or unseekable items).
     */
    private fun maybeRequestCodecReconfiguration() {
        if (codecMeasuredFrameRate == measuredFrameRate) {
            reconfigurePending = false
            return
        }
        val nowMs = SystemClock.elapsedRealtime()
        if (reconfigurePending && nowMs - reconfigureRequestedAtMs < FRAME_RATE_RECONFIGURE_RETRY_MS) return
        if (reconfigureRequests >= FRAME_RATE_RECONFIGURE_MAX_REQUESTS) return
        reconfigurePending = true
        reconfigureRequests++
        reconfigureRequestedAtMs = nowMs
        onFrameRateMeasured()
    }

    /**
     * While a reconfiguration is pending, the next position reset releases the codec instead of
     * flushing it. It is created again by the normal initialization path in the next render call
     * (with [measuredFrameRate] from [getMediaFormat]), so a release requested by the parent for
     * the same reset cannot initialize it twice.
     */
    override fun onPositionReset(positionUs: Long, joining: Boolean) {
        // Keep the sample window contiguous: samples from before a seek would make the span
        // look long enough while the regular intervals cover only part of it.
        sampleTimesUs.clear()
        if (reconfigurePending && codec != null) {
            Log.i(FRAME_RATE_TAG, "Releasing the video codec to configure it with $measuredFrameRate fps")
            releaseCodec()
        }
        super.onPositionReset(positionUs, joining)
    }

    override fun releaseCodec() {
        super.releaseCodec()
        codecMeasuredFrameRate = Format.NO_VALUE.toFloat()
    }

    override fun onDisabled() {
        // The next source may be a different stream with the same MIME type and size (a source
        // switch reuses the renderer without resetting it), so it is measured again. The rate
        // the kept codec was configured with is not cleared: a re-measured rate equal to it
        // needs no reconfiguration seek (e.g. the clips of a multi-clip playlist).
        resetFrameRateMeasurement()
        super.onDisabled()
    }

    private fun resetFrameRateMeasurement() {
        sampleTimesUs.clear()
        measureAttempts = 0
        gaveUp = false
        measuredFrameRate = Format.NO_VALUE.toFloat()
        reconfigurePending = false
        reconfigureRequests = 0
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
        codecMeasuredFrameRate = configuringMeasuredFrameRate
        if (measuredFrameRate > 0f && codecMeasuredFrameRate == measuredFrameRate) reconfigurePending = false
        startupGate.onCodecInitialized()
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

internal const val FRAME_RATE_TAG = "NuvioFrameRate"

/**
 * Decoders known to assume 60 fps when the codec is configured without a frame rate (measured on
 * a MediaTek MT9689 / Android TV 14 projector, `c2.mtk.*`). Other decoders are left untouched.
 */
internal fun needsFrameRateFallback(decoderName: String?): Boolean =
    decoderName?.startsWith(MTK_CODEC2_DECODER_PREFIX, ignoreCase = true) == true
private const val FRAME_RATE_SAMPLE_COUNT = 96
private const val FRAME_RATE_MAX_SAMPLE_COUNT = 400
/** Long enough for millisecond-rounded timestamps to tell 59.94 from 60 (and 29.97 from 30). */
private const val FRAME_RATE_MIN_SPAN_US = 4_000_000L
private const val FRAME_RATE_RECONFIGURE_RETRY_MS = 2_000L
private const val FRAME_RATE_RECONFIGURE_MAX_REQUESTS = 3
private const val FRAME_RATE_MAX_ATTEMPTS = 3
private val STANDARD_FRAME_RATES = floatArrayOf(
    24000f / 1001f, 24f, 25f, 30000f / 1001f, 30f, 50f, 60000f / 1001f, 60f
)

/**
 * Frame rate from sample timestamps (decode order, so they are sorted first), snapped to the
 * nearest standard rate. Gaps left by frames not yet queued (B-frame reordering at the window end)
 * are ignored. Containers such as MKV round timestamps to the millisecond, so the rate comes from
 * the mean of the regular frame intervals rather than from a single interval. Null when the
 * spacing is not regular enough to trust.
 */
internal fun estimateFrameRate(timesUs: List<Long>): Float? {
    val sorted = timesUs.distinct().sorted()
    if (sorted.size < 16) return null
    val deltas = sorted.zipWithNext { a, b -> b - a }.filter { it > 0 }
    if (deltas.size < 15) return null
    val median = deltas.sorted()[deltas.size / 2].toFloat()
    val regular = deltas.filter { it > median * 0.5f && it < median * 1.5f }
    if (regular.size < deltas.size * 3 / 4) return null
    val fps = 1_000_000f * regular.size / regular.sum().toFloat()
    val byDistance = STANDARD_FRAME_RATES.sortedBy { kotlin.math.abs(fps - it) }
    val nearest = byDistance[0]
    if (kotlin.math.abs(fps - nearest) / nearest >= 0.01f) return null
    // Not clearly closer to one rate than to its neighbour (59.94 vs 60): measure again.
    val gap = kotlin.math.abs(byDistance[1] - nearest)
    if (gap < nearest * 0.01f && kotlin.math.abs(fps - nearest) > gap * 0.35f) return null
    return nearest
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
