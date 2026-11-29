package com.nuvio.tv.ui.screens.player

import android.media.MediaCodecList
import android.os.Build
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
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
 * Startup gate for [HardwareFirstVideoRenderer].
 *
 * Keeps initial video codec creation off Media3's placeholder and detached surfaces until a real
 * output surface is attached, and suppresses Media3's `getCodec() == null` readiness shortcut
 * until a codec has been initialized, or retained across a re-enable, since the last renderer
 * reset. Once a codec exists, Media3's own `VideoFrameReleaseControl` gates readiness on
 * first-frame release (and resets across seeks, surface changes, and stream changes), while later
 * surface loss keeps upstream Media3 behavior (parking a live codec on its placeholder/detached
 * surface, or staying ready if Media3 releases the codec on workaround devices) so backgrounding
 * a paused player does not enter `STATE_BUFFERING`. `VIDEO_EFFECT` (`VideoSink`) is unaffected.
 */
internal class HardwareVideoStartupGate {
    var hasInitializedCodec: Boolean = false
        private set

    fun onEnabled(hasCodec: Boolean) {
        hasInitializedCodec = hasCodec
    }

    fun onCodecInitialized() {
        hasInitializedCodec = true
    }

    fun onReset() {
        hasInitializedCodec = false
    }

    fun shouldAllowOffDisplaySurface(
        hasCodec: Boolean,
        superAllowed: Boolean,
    ): Boolean = hasCodec && superAllowed

    fun isReady(
        superReady: Boolean,
        tunneling: Boolean,
        hasCodec: Boolean,
    ): Boolean = superReady && (tunneling || hasCodec || hasInitializedCodec)
}

/**
 * The platform video renderer with [hardwareFirstVideoDecoders] applied to its decoder list
 * and [HardwareVideoStartupGate] keeping initial non-tunneled codec creation on the real surface.
 */
internal class HardwareFirstVideoRenderer(builder: MediaCodecVideoRenderer.Builder) : MediaCodecVideoRenderer(builder) {
    private val startupGate = HardwareVideoStartupGate()

    override fun getDecoderInfos(
        mediaCodecSelector: MediaCodecSelector,
        format: Format,
        requiresSecureDecoder: Boolean,
    ): List<MediaCodecInfo> =
        hardwareFirstVideoDecoders(format, super.getDecoderInfos(mediaCodecSelector, format, requiresSecureDecoder))

    override fun onEnabled(joining: Boolean, mayRenderStartOfStream: Boolean) {
        super.onEnabled(joining, mayRenderStartOfStream)
        // Check after super.onEnabled(), which may release a retained codec when tunneling changes
        // (onPositionReset may also release a retained codec later, leaving hasInitializedCodec true).
        startupGate.onEnabled(hasCodec = codec != null)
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

    override fun onReset() {
        try {
            super.onReset()
        } finally {
            startupGate.onReset()
        }
    }

    /**
     * Create the initial video codec on the real output surface only. Once a codec exists, Media3
     * may park it on its placeholder surface across a surface loss as it does by default.
     *
     * Observed on a MediaTek MT5896 TV: a codec configured on Media3's `PlaceholderSurface` and
     * moved to the `SurfaceView` later stays off the TV's hardware video pipeline (no HDR picture
     * mode and ~80 ms A/V offset shift).
     */
    override fun shouldUsePlaceholderSurface(codecInfo: MediaCodecInfo): Boolean =
        startupGate.shouldAllowOffDisplaySurface(
            hasCodec = codec != null,
            superAllowed = super.shouldUsePlaceholderSurface(codecInfo),
        )

    /** Same initial-surface rule for API 35+ detached-surface codecs. */
    override fun shouldUseDetachedSurface(codecInfo: MediaCodecInfo): Boolean =
        startupGate.shouldAllowOffDisplaySurface(
            hasCodec = codec != null,
            superAllowed = super.shouldUseDetachedSurface(codecInfo),
        )

    override fun isReady(): Boolean =
        startupGate.isReady(
            superReady = super.isReady(),
            tunneling = configuration.tunneling,
            hasCodec = codec != null,
        )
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
