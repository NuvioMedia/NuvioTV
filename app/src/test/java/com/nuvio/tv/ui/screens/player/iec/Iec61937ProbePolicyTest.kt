package com.nuvio.tv.ui.screens.player.iec

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Iec61937ProbePolicyTest {

    @After
    fun tearDown() {
        LiveDirectAudioPlayback.resetForTest()
    }

    @Test
    fun attempt_opensWhenNothingIsLive() {
        assertEquals(
            IecProbeAttemptAction.OPEN,
            iecProbeAttemptAction(
                usable = false,
                passthroughLive = false,
                ignoreLivePassthrough = false
            )
        )
    }

    @Test
    fun attempt_defersWhenPassthroughIsLive() {
        assertEquals(
            IecProbeAttemptAction.DEFER,
            iecProbeAttemptAction(
                usable = false,
                passthroughLive = true,
                ignoreLivePassthrough = false
            )
        )
    }

    @Test
    fun attempt_manualResetOpensEvenWhenPassthroughIsLive() {
        assertEquals(
            IecProbeAttemptAction.OPEN,
            iecProbeAttemptAction(
                usable = false,
                passthroughLive = true,
                ignoreLivePassthrough = true
            )
        )
    }

    @Test
    fun attempt_stopsWhenAlreadyUsable() {
        assertEquals(
            IecProbeAttemptAction.STOP_USABLE,
            iecProbeAttemptAction(
                usable = true,
                passthroughLive = true,
                ignoreLivePassthrough = false
            )
        )
    }

    @Test
    fun directFormat_trueForEncodedPassthrough_falseForPcm() {
        assertTrue(LiveDirectAudioPlayback.isDirectPassthroughFormat(format(MimeTypes.AUDIO_TRUEHD)))
        assertTrue(LiveDirectAudioPlayback.isDirectPassthroughFormat(format(MimeTypes.AUDIO_DTS_HD)))
        assertTrue(LiveDirectAudioPlayback.isDirectPassthroughFormat(format(MimeTypes.AUDIO_AC3)))
        assertTrue(LiveDirectAudioPlayback.isDirectPassthroughFormat(format(MimeTypes.AUDIO_E_AC3)))
        assertFalse(LiveDirectAudioPlayback.isDirectPassthroughFormat(format(MimeTypes.AUDIO_RAW)))
        assertFalse(LiveDirectAudioPlayback.isDirectPassthroughFormat(format(MimeTypes.AUDIO_AAC)))
    }

    @Test
    fun clearingPassthroughLive_notifiesListener() {
        var cleared = 0
        LiveDirectAudioPlayback.setOnPassthroughLiveCleared { cleared++ }
        LiveDirectAudioPlayback.setPassthroughLive(true)
        assertEquals(0, cleared)
        LiveDirectAudioPlayback.setPassthroughLive(true)
        assertEquals(0, cleared)
        LiveDirectAudioPlayback.setPassthroughLive(false)
        assertEquals(1, cleared)
        LiveDirectAudioPlayback.setPassthroughLive(false)
        assertEquals(1, cleared)
    }

    @Test
    fun openFailureImpact_onlyInvalidatesGlobalProbeForProbedHbrProfiles() {
        assertEquals(IecOpenFailureImpact.INVALIDATE_192K, iecOpenFailureImpact(192_000, 8))
        assertEquals(IecOpenFailureImpact.INVALIDATE_176K, iecOpenFailureImpact(176_400, 8))
        // Plain DTS (44.1/48 kHz stereo) or 2-channel HRA failures must not kill 192 kHz HBR IEC.
        assertEquals(IecOpenFailureImpact.NONE, iecOpenFailureImpact(44_100, 2))
        assertEquals(IecOpenFailureImpact.NONE, iecOpenFailureImpact(48_000, 2))
        assertEquals(IecOpenFailureImpact.NONE, iecOpenFailureImpact(192_000, 2))
        assertEquals(IecOpenFailureImpact.NONE, iecOpenFailureImpact(176_400, 2))
    }

    @Test
    fun openFallback_retriesFullSizeBeforeSteppingDown() {
        val tried = mutableListOf<Int>()
        val sleeps = mutableListOf<Long>()
        var attempts = 0
        val result = openIecTrackWithFallback(
            minBufferBytes = 61_440,
            requestedBufferBytes = 3_072_000,
            frameSizeBytes = 16,
            sleep = { sleeps.add(it) }
        ) { size ->
            tried.add(size)
            attempts++
            if (attempts == 3) "track" else null
        }
        assertEquals("track" to 3_072_000, result)
        assertEquals(listOf(3_072_000, 3_072_000, 3_072_000), tried)
        assertEquals(listOf(FULL_SIZE_RETRY_MS, FULL_SIZE_RETRY_MS), sleeps)
    }

    @Test
    fun openFallback_stepsDownAlignedWhenHalCapsBufferSize() {
        val tried = mutableListOf<Int>()
        val halCapBytes = 1_000_000
        val result = openIecTrackWithFallback(
            minBufferBytes = 61_440,
            requestedBufferBytes = 2_822_400, // 176.4 kHz 8ch 1000 ms
            frameSizeBytes = 16,
            fullSizeAttempts = 4,
            sleep = {}
        ) { size ->
            tried.add(size)
            if (size <= halCapBytes) "track" else null
        }
        // Must land on 705_600 (~250 ms) instead of collapsing straight to min (61_440 = 20 ms).
        assertEquals("track" to 705_600, result)
        assertTrue("all stepped sizes must stay 16-byte frame aligned", tried.all { it % 16 == 0 })
        assertEquals(listOf(2_822_400, 2_822_400, 2_822_400, 2_822_400, 1_411_200, 705_600), tried)
    }

    @Test
    fun openFallback_fallsBackToMinWhenAllLargerSizesFail() {
        val tried = mutableListOf<Int>()
        val result = openIecTrackWithFallback(
            minBufferBytes = 61_440,
            requestedBufferBytes = 245_760,
            frameSizeBytes = 16,
            fullSizeAttempts = 2,
            sleep = {}
        ) { size ->
            tried.add(size)
            if (size == 61_440) "min" else null
        }
        assertEquals("min" to 61_440, result)
        assertEquals(listOf(245_760, 245_760, 122_880, 61_440), tried)
    }

    private fun format(mime: String): Format {
        return Format.Builder().setSampleMimeType(mime).build()
    }
}
