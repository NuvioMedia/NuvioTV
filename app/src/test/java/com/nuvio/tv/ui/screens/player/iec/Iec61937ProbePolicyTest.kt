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

    private fun format(mime: String): Format {
        return Format.Builder().setSampleMimeType(mime).build()
    }
}
