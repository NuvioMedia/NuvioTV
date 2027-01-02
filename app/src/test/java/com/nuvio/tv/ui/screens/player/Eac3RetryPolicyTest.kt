package com.nuvio.tv.ui.screens.player

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.ExoPlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Eac3RetryPolicyTest {

    @Test
    fun recordOpenFailure_retriesOnceForEightChannelsPerStreamAndRoute() {
        val policy = Eac3RetryPolicy()
        assertFalse(policy.shouldLimitToFiveOne("https://a", "route1"))
        assertTrue(policy.recordOpenFailure(8, "https://a", "route1"))
        assertTrue(policy.shouldLimitToFiveOne("https://a", "route1"))
        assertFalse(policy.recordOpenFailure(8, "https://a", "route1"))
        assertFalse(policy.shouldLimitToFiveOne("https://a", "route2"))
        assertFalse(policy.shouldLimitToFiveOne("https://b", "route1"))
    }

    @Test
    fun recordOpenFailure_disablesEac3ForRouteWhenFiveOneOpenFails() {
        val policy = Eac3RetryPolicy()
        assertFalse(policy.isEac3OpenFailedForRoute("route1"))
        assertFalse(policy.recordOpenFailure(6, "https://a", "route1"))
        assertTrue(policy.isEac3OpenFailedForRoute("route1"))
        assertFalse(policy.isEac3OpenFailedForRoute("route2"))
    }

    @Test
    fun failedTranscodedEac3Output_matchesOnlyFfmpegRendererEac3InitFailures() {
        val eac3Format = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_E_AC3)
            .setChannelCount(8)
            .build()
        val ac3Format = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AC3)
            .setChannelCount(6)
            .build()
        val matching = ExoPlaybackException.createForRenderer(
            RuntimeException("init failed"),
            "FfmpegAudioRenderer",
            1,
            eac3Format,
            4,
            false,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED
        )
        val wrongRenderer = ExoPlaybackException.createForRenderer(
            RuntimeException("init failed"),
            "MediaCodecAudioRenderer",
            1,
            eac3Format,
            4,
            false,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED
        )
        val wrongMime = ExoPlaybackException.createForRenderer(
            RuntimeException("init failed"),
            "FfmpegAudioRenderer",
            1,
            ac3Format,
            4,
            false,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED
        )

        assertEquals(eac3Format, failedTranscodedEac3Output(matching, "FfmpegAudioRenderer"))
        assertNull(failedTranscodedEac3Output(wrongRenderer, "FfmpegAudioRenderer"))
        assertNull(failedTranscodedEac3Output(wrongMime, "FfmpegAudioRenderer"))
    }
}
