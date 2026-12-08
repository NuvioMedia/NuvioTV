package com.nuvio.tv.ui.screens.player

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlaybackException
import com.nuvio.tv.core.player.Hdr10PlusConversionException
import com.nuvio.tv.core.player.Hdr10PlusPromotedFormatMarker
import com.nuvio.tv.data.local.Dv7HandlingMode
import com.nuvio.tv.data.local.Hdr10PlusToDv81Mode

/** Whether HDR10+ to Dolby Vision 8.1 is armed for one playback, and why (diagnostics). */
internal data class Hdr10PlusDv81Arming(val armed: Boolean, val reason: String)

/** Playback-level policy of the HDR10+ to Dolby Vision Profile 8.1 conversion. */
internal object Hdr10PlusDv81Playback {

    const val STREAM_INFO_LABEL = "HDR10+ → Profile 8.1 (L1 · HistogramPlus) · CMv2.9"
    const val HDR_TYPE_LABEL = "Dolby Vision (HDR10+ → 8.1)"

    /**
     * Arming rule. Off, a stream already sent back to HEVC, Always Strip DV or a device that cannot
     * output DV 8.1 (`hdrCapsKnown && displayDv && codecSupportsDvheSt`) never arm. AUTO only arms
     * on API 29+ for Dolby Vision displays without HDR10+; ON arms whenever DV 8.1 can be output.
     */
    fun evaluateArming(
        mode: Hdr10PlusToDv81Mode,
        disarmedForUrl: Boolean,
        effectiveDv7Mode: Dv7HandlingMode,
        hdrCapsKnown: Boolean,
        displayDv: Boolean,
        displayHdr10Plus: Boolean,
        codecSupportsDvheSt: Boolean,
        apiLevel: Int,
    ): Hdr10PlusDv81Arming {
        if (mode == Hdr10PlusToDv81Mode.OFF) return Hdr10PlusDv81Arming(false, "off")
        if (disarmedForUrl) return Hdr10PlusDv81Arming(false, "disarmed for this stream")
        if (effectiveDv7Mode == Dv7HandlingMode.STRIP_DV) return Hdr10PlusDv81Arming(false, "always strip DV")
        val canDecodeDv81Output = hdrCapsKnown && displayDv && codecSupportsDvheSt
        if (!canDecodeDv81Output) {
            return Hdr10PlusDv81Arming(
                false,
                "cannot output DV 8.1 (hdrCapsKnown=$hdrCapsKnown displayDv=$displayDv dvheSt=$codecSupportsDvheSt)"
            )
        }
        return when (mode) {
            Hdr10PlusToDv81Mode.AUTO -> when {
                apiLevel < Build.VERSION_CODES.Q -> Hdr10PlusDv81Arming(false, "auto needs Android 10+")
                displayHdr10Plus -> Hdr10PlusDv81Arming(false, "auto: display supports HDR10+")
                else -> Hdr10PlusDv81Arming(true, "auto: Dolby Vision display without HDR10+")
            }
            Hdr10PlusToDv81Mode.ON -> Hdr10PlusDv81Arming(true, "always")
            Hdr10PlusToDv81Mode.OFF -> Hdr10PlusDv81Arming(false, "off")
        }
    }

    /**
     * Attributes a playback error to the HDR10+ conversion of the active session, or returns
     * `null`. A [Hdr10PlusConversionException] in the cause chain counts only for [activeGeneration];
     * otherwise decoder init / query / decoding failures (4001-4003) count when the failing
     * renderer format carries the promotion marker of [activeGeneration], even without codec info.
     * Resource reclaim (4006), runtime checks (1004) and plain I/O errors (2000) never count without
     * the conversion exception, nor do malformed-container or unspecified errors (3001, 1000).
     */
    @OptIn(UnstableApi::class)
    fun attribute(error: PlaybackException, activeGeneration: Long): String? {
        val conversion = causeChain(error).filterIsInstance<Hdr10PlusConversionException>().firstOrNull()
        if (conversion != null) {
            return if (conversion.statsGeneration == activeGeneration) {
                "conversion error ${error.errorCode}: ${conversion.message}"
            } else {
                null
            }
        }
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED -> {
                val format: Format? = (error as? ExoPlaybackException)?.rendererFormat
                val marker = format?.customData as? Hdr10PlusPromotedFormatMarker
                if (marker != null && marker.statsGeneration == activeGeneration) {
                    "decoder error ${error.errorCode} on promoted track ${marker.trackNumber}"
                } else {
                    null
                }
            }
            else -> null
        }
    }

    /** Position to rebuild at: the playback position, else the pending seek, else the start. */
    fun effectivePositionMs(currentPositionMs: Long, pendingSeekPositionMs: Long?): Long =
        currentPositionMs.takeIf { it > 0L } ?: pendingSeekPositionMs ?: 0L

    private fun causeChain(error: Throwable): List<Throwable> {
        val chain = ArrayList<Throwable>()
        var current: Throwable? = error
        while (current != null && chain.size < 16 && chain.none { it === current }) {
            chain += current
            current = current.cause
        }
        return chain
    }

    /** Stream info label while a promoted track is decoded by a Dolby Vision decoder. */
    fun streamInfoLabel(promoted: Boolean, activeVideoMimeType: String?): String? =
        if (promoted && activeVideoMimeType == MimeTypes.VIDEO_DOLBY_VISION) STREAM_INFO_LABEL else null

    /** Whether the display currently reports Dolby Vision (re-checked before each promotion). */
    fun displaySupportsDolbyVision(context: Context): Boolean = runCatching {
        val displayManager = context.getSystemService(DisplayManager::class.java)
        @Suppress("DEPRECATION")
        displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.hdrCapabilities?.supportedHdrTypes
            ?.contains(Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION) == true
    }.getOrDefault(false)
}
