package com.nuvio.tv.core.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.ParserException
import com.nuvio.tv.data.local.Hdr10PlusToDv81Mode

/** Result of the per-track Dolby Vision decoder pre-check done before promotion. */
data class Hdr10PlusDv81PreCheckResult(
    val supported: Boolean,
    val decoderName: String? = null,
    val decoderMimeType: String? = null,
    val decoderCodecMimeType: String? = null,
    /** Why the pre-check failed (failed capability test, empty list, query error, display). */
    val reason: String? = null,
)

/**
 * Checks, with the same DV-only rules the renderer applies, whether a promoted Profile 8.1
 * format can be decoded (non-tunneled, non-secure) and the display still supports Dolby Vision.
 */
fun interface Hdr10PlusDv81DecoderPreCheck {
    fun check(probeFormat: Format): Hdr10PlusDv81PreCheckResult
}

/**
 * Immutable per-playback configuration of the HDR10+ to Dolby Vision Profile 8.1 conversion.
 * Present only when the conversion is armed for the playback; carried by the Matroska
 * transformer so it survives the libass extractor swap. All mutable conversion state lives in
 * the extractor instance.
 */
data class Hdr10PlusToDv81Config(
    val mode: Hdr10PlusToDv81Mode,
    val statsGeneration: Long,
    val decoderPreCheck: Hdr10PlusDv81DecoderPreCheck,
)

/**
 * `Format.customData` of a promoted HDR10+ track. [verifiedFrameRate] is only used to rebuild a
 * probe format for decoder capability checks; it is never published as `Format.frameRate` so the
 * app's frame-rate matching and the codec's operating rate are unchanged.
 */
data class Hdr10PlusPromotedFormatMarker(
    val statsGeneration: Long,
    val trackNumber: Int,
    val verifiedFrameRate: Float,
) {
    /** The probe format used by every capability check of a promoted format. */
    fun probeFormat(format: Format): Format =
        if (verifiedFrameRate > 0f) format.buildUpon().setFrameRate(verifiedFrameRate).build() else format
}

/**
 * A late contradiction in a promoted HDR10+ to Dolby Vision 8.1 track. As a malformed media
 * [ParserException] it fails the load immediately (no network retries) and the player's
 * circuit breaker sends the stream back to its original HEVC form.
 */
class Hdr10PlusConversionException @JvmOverloads constructor(
    message: String,
    cause: Throwable? = null,
    val statsGeneration: Long = UNKNOWN_GENERATION,
    val trackNumber: Int = -1,
) : ParserException(message, cause, /* contentIsMalformed= */ true, C.DATA_TYPE_MEDIA) {
    companion object {
        const val UNKNOWN_GENERATION = Long.MIN_VALUE
    }
}
