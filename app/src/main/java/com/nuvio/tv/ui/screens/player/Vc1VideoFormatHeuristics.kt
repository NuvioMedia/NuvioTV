package com.nuvio.tv.ui.screens.player

import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer
import com.nuvio.tv.core.util.findCause
import java.util.Locale

/** VC-1 / WMV detection shared by software decode, playback error handling, and first-frame recovery. */
internal object Vc1VideoFormatHeuristics {

    fun isLikelyVc1(
        sampleMimeType: String? = null,
        codecs: String? = null,
        label: String? = null,
        streamName: String? = null,
    ): Boolean {
        if (isVc1OrWmvMime(sampleMimeType) ||
            sampleMimeType?.contains("wvc1", ignoreCase = true) == true ||
            sampleMimeType?.contains("wmv", ignoreCase = true) == true
        ) {
            return true
        }

        val haystack = listOfNotNull(sampleMimeType, codecs, label, streamName)
            .joinToString(" ")
            .lowercase(Locale.ROOT)

        if (haystack.isEmpty()) return false

        return haystack.contains("wvc1") ||
            haystack.contains("vc-1") ||
            haystack.contains("wmv3") ||
            haystack.contains("wmv1") ||
            haystack.contains("wmv2") ||
            Regex("(?<![a-z0-9])vc1(?![a-z0-9])").containsMatchIn(haystack)
    }

    /** VC-1 advanced profile under either of its two MIME names, without the WMV 7/8/9 types. */
    fun isVc1Mime(sampleMimeType: String?): Boolean =
        sampleMimeType.equals(MimeTypes.VIDEO_VC1, ignoreCase = true) ||
            sampleMimeType.equals("video/vc1", ignoreCase = true)

    fun isVc1OrWmvMime(sampleMimeType: String?): Boolean {
        if (sampleMimeType.isNullOrEmpty()) return false
        val mime = sampleMimeType.lowercase(Locale.ROOT)
        return mime == MimeTypes.VIDEO_VC1 ||
            mime == "video/wvc1" ||
            mime == "video/vc1" ||
            mime == "video/x-ms-wmv" ||
            mime == "video/wmv" ||
            mime == "video/x-ms-wmv3" ||
            mime == "video/x-ms-wmv1" ||
            mime == "video/x-ms-wmv2"
    }

    fun isLikelyVc1Stream(vararg hints: String?): Boolean {
        val combined = hints.filterNotNull().joinToString(" ")
        if (combined.isBlank()) return false
        return isLikelyVc1(streamName = combined)
    }

    /**
     * Determines whether a [PlaybackException] represents a failure to decode or initialize
     * a VC-1 video stream on ExoPlayer.
     */
    fun isVc1PlaybackFailure(
        error: PlaybackException,
        currentVideoTrackIsLikelyVc1: Boolean,
        currentStreamName: String? = null
    ): Boolean {
        // 1. If we already know the stream's video track is VC-1
        if (currentVideoTrackIsLikelyVc1) {
            val rendererFormat = (error as? ExoPlaybackException)?.rendererFormat
            val failingMime = rendererFormat?.sampleMimeType
            // Only attribute failure to VC-1 if it's not strictly an audio renderer failure
            val isStrictlyAudio = failingMime != null && MimeTypes.isAudio(failingMime)
            if (!isStrictlyAudio) {
                return true
            }
        }

        // 2. Direct format from ExoPlaybackException
        val rendererFormat = (error as? ExoPlaybackException)?.rendererFormat
        if (rendererFormat != null && isLikelyVc1(
                sampleMimeType = rendererFormat.sampleMimeType,
                codecs = rendererFormat.codecs,
                label = rendererFormat.label
            )
        ) {
            return true
        }

        // 3. MediaCodec DecoderInitializationException
        val decoderInit = error.findCause<MediaCodecRenderer.DecoderInitializationException>()
        if (decoderInit != null) {
            if (isLikelyVc1(sampleMimeType = decoderInit.mimeType)) return true
        }

        // 4. Exception message contains VC-1 indicators
        val errorText = buildString {
            append(error.message.orEmpty())
            append(" ")
            append(error.cause?.message.orEmpty())
        }
        if (isLikelyVc1(codecs = errorText)) {
            return true
        }

        // 5. If stream title indicates VC-1 and error is not purely network/IO
        if (isLikelyVc1(streamName = currentStreamName)) {
            val rendererFormat = (error as? ExoPlaybackException)?.rendererFormat
            val failingMime = rendererFormat?.sampleMimeType
            val isStrictlyAudio = failingMime != null && MimeTypes.isAudio(failingMime)
            val isPureIo = error.errorCode in 2000..2008
            if (!isStrictlyAudio && !isPureIo) {
                return true
            }
        }

        return false
    }
}
