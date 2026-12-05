package com.nuvio.tv.ui.screens.player

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlaybackException

internal class Eac3RetryPolicy {
    private var failedEightChannelStreamRoute: Pair<String, String?>? = null
    private val failedFiveOneRoutes: MutableSet<String?> = mutableSetOf()

    fun shouldLimitToFiveOne(streamUrl: String, routeKey: String?): Boolean =
        failedEightChannelStreamRoute == (streamUrl to routeKey)

    fun isEac3OpenFailedForRoute(routeKey: String?): Boolean =
        routeKey in failedFiveOneRoutes

    fun recordOpenFailure(channelCount: Int, streamUrl: String, routeKey: String?): Boolean =
        when (channelCount) {
            8 -> recordFiveOneRetry(streamUrl, routeKey)
            6 -> {
                failedFiveOneRoutes.add(routeKey)
                false
            }
            else -> false
        }

    fun recordFiveOneRetry(streamUrl: String, routeKey: String?): Boolean {
        if (shouldLimitToFiveOne(streamUrl, routeKey)) return false
        failedEightChannelStreamRoute = streamUrl to routeKey
        return true
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun failedTranscodedEac3Output(
    error: PlaybackException,
    ffmpegRendererName: String?
): Format? {
    if (error.errorCode != PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED) return null
    val rendererError = error as? ExoPlaybackException ?: return null
    if (ffmpegRendererName == null || rendererError.rendererName != ffmpegRendererName) return null
    // DecoderAudioRenderer attaches the sink's output format to AudioTrack init/config errors.
    // The FFmpeg renderer only outputs E-AC-3 when E-AC-3 transcoding is active.
    return rendererError.rendererFormat?.takeIf { it.sampleMimeType == MimeTypes.AUDIO_E_AC3 }
}
