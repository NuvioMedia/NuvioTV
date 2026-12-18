package com.nuvio.tv.ui.screens.player

import android.media.MediaCodecInfo.CodecProfileLevel
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import com.nuvio.tv.core.player.Hdr10PlusDv81PreCheckResult
import com.nuvio.tv.core.player.Hdr10PlusPromotedFormatMarker

/**
 * DV-only decoder selection for HDR10+ tracks promoted to Dolby Vision Profile 8.1.
 *
 * A promoted track carries ST 2094-40-free HEVC plus UNSPEC 62 RPUs, so it must never reach a
 * plain HEVC decoder. Every capability check (pre-check, `supportsFormat`, `getDecoderInfos`,
 * `canReuseCodec`) uses the same predicate on a probe format rebuilt with the marker's verified
 * frame rate, over an ephemeral selector built per call on [MediaCodecSelector.DEFAULT] (never the
 * injected selector, never installed globally) that returns nothing for any other MIME type.
 */
@OptIn(UnstableApi::class)
internal object Hdr10PlusDv81DecoderSelection {

    /** `CodecProfileLevel.DolbyVisionProfileDvheSt` (Profile 8). */
    const val DOLBY_VISION_PROFILE_DVHE_ST = 0x100

    fun markerOf(format: Format?): Hdr10PlusPromotedFormatMarker? =
        format?.customData as? Hdr10PlusPromotedFormatMarker

    fun isPromoted(format: Format?): Boolean = markerOf(format) != null

    fun advertisesDvheSt(info: MediaCodecInfo): Boolean {
        val profileLevels: Array<CodecProfileLevel> =
            runCatching { info.capabilities?.profileLevels }.getOrNull() ?: return false
        return profileLevels.any { it.profile == DOLBY_VISION_PROFILE_DVHE_ST }
    }

    /**
     * A decoder can play a promoted track when it is a Dolby Vision decoder (OEM codec MIME aliases
     * such as `video/dv_hevc` included) advertising Profile 8 and supporting the probe format
     * (profile/level, size and verified frame rate).
     */
    fun isPromotableDvDecoder(info: MediaCodecInfo, probeFormat: Format): Boolean =
        info.mimeType == MimeTypes.VIDEO_DOLBY_VISION &&
            advertisesDvheSt(info) &&
            runCatching { info.isFormatSupported(probeFormat) }.getOrDefault(false)

    /** The ephemeral DV-only selector for one capability check. */
    fun dvOnlySelector(
        probeFormat: Format,
        base: MediaCodecSelector = MediaCodecSelector.DEFAULT,
        isPromotable: (MediaCodecInfo, Format) -> Boolean = ::isPromotableDvDecoder,
    ): MediaCodecSelector = MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
        if (mimeType != MimeTypes.VIDEO_DOLBY_VISION) {
            emptyList()
        } else {
            base.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
                .filter { isPromotable(it, probeFormat) }
        }
    }

    /**
     * Codec reuse rule: never reuse across the promoted / not promoted boundary (either way), and
     * between two promoted formats only on a promotable Dolby Vision decoder. Returns `false` to
     * refuse reuse, `null` to let Media3 decide.
     */
    fun reuseAllowed(
        codecInfo: MediaCodecInfo,
        oldFormat: Format,
        newFormat: Format,
        isPromotable: (MediaCodecInfo, Format) -> Boolean = ::isPromotableDvDecoder,
    ): Boolean? {
        val oldPromoted = isPromoted(oldFormat)
        val newMarker = markerOf(newFormat)
        if (oldPromoted != (newMarker != null)) return false
        if (newMarker == null) return null
        val probe = newMarker.probeFormat(newFormat)
        if (codecInfo.mimeType != MimeTypes.VIDEO_DOLBY_VISION || !isPromotable(codecInfo, probe)) return false
        return null
    }

    fun refusedReuse(codecInfo: MediaCodecInfo, oldFormat: Format, newFormat: Format): DecoderReuseEvaluation =
        DecoderReuseEvaluation(
            codecInfo.name,
            oldFormat,
            newFormat,
            DecoderReuseEvaluation.REUSE_RESULT_NO,
            DecoderReuseEvaluation.DISCARD_REASON_APP_OVERRIDE,
        )

    /**
     * Pre-check before promotion: the display must still support Dolby Vision and at least one
     * non-secure, non-tunneled promotable DV decoder must exist for [probeFormat].
     */
    fun preCheck(
        probeFormat: Format,
        displaySupportsDv: () -> Boolean,
        base: MediaCodecSelector = MediaCodecSelector.DEFAULT,
        isPromotable: (MediaCodecInfo, Format) -> Boolean = ::isPromotableDvDecoder,
    ): Hdr10PlusDv81PreCheckResult {
        if (!displaySupportsDv()) {
            return Hdr10PlusDv81PreCheckResult(supported = false, reason = "display no longer reports Dolby Vision")
        }
        val candidates = try {
            base.getDecoderInfos(MimeTypes.VIDEO_DOLBY_VISION, false, false)
        } catch (e: MediaCodecUtil.DecoderQueryException) {
            return Hdr10PlusDv81PreCheckResult(supported = false, reason = "decoder query failed: ${e.message}")
        }
        val promotable = candidates.firstOrNull { isPromotable(it, probeFormat) }
        if (promotable != null) {
            return Hdr10PlusDv81PreCheckResult(
                supported = true,
                decoderName = promotable.name,
                decoderMimeType = promotable.mimeType,
                decoderCodecMimeType = promotable.codecMimeType,
            )
        }
        val first = candidates.firstOrNull()
            ?: return Hdr10PlusDv81PreCheckResult(supported = false, reason = "no Dolby Vision decoder")
        return Hdr10PlusDv81PreCheckResult(
            supported = false,
            decoderName = first.name,
            decoderMimeType = first.mimeType,
            decoderCodecMimeType = first.codecMimeType,
            reason = describeFailure(first, probeFormat),
        )
    }

    /** Which capability test made [info] fail for [probeFormat] (diagnostics only). */
    fun describeFailure(info: MediaCodecInfo, probeFormat: Format): String {
        if (info.mimeType != MimeTypes.VIDEO_DOLBY_VISION) return "not a Dolby Vision decoder (${info.mimeType})"
        if (!advertisesDvheSt(info)) return "no DvheSt (Profile 8) profile"
        val sizeAndRate = runCatching {
            info.isVideoSizeAndRateSupportedV21(
                probeFormat.width,
                probeFormat.height,
                probeFormat.frameRate.toDouble()
            )
        }.getOrDefault(false)
        return if (!sizeAndRate) {
            "size/frame rate (PerformancePoint / achievableFrameRates) " +
                "${probeFormat.width}x${probeFormat.height}@${probeFormat.frameRate}"
        } else {
            "profile/level ${probeFormat.codecs}"
        }
    }

    /**
     * Whether any non-tunneled Dolby Vision decoder advertises Profile 8, including decoders that
     * Media3 maps from OEM codec MIME aliases (`video/dv_hevc`, `video/hevcdv`). Independent of
     * the DV7 policy's own probe, which is left untouched.
     */
    fun queryDvheStDecoderSupport(): Boolean = runCatching {
        MediaCodecUtil.getDecoderInfos(MimeTypes.VIDEO_DOLBY_VISION, false, false).any(::advertisesDvheSt)
    }.getOrDefault(false)
}
