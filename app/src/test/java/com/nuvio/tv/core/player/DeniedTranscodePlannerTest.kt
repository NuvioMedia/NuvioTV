package com.nuvio.tv.core.player

import androidx.media3.common.MimeTypes
import com.nuvio.tv.core.player.AudioPassthroughPolicy.Group
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeniedTranscodePlannerTest {

    private fun plan(
        policy: AudioPassthroughPolicy,
        transcodeDeniedToAc3: Boolean = true,
        forcePassthroughActive: Boolean = false
    ): Set<String> = DeniedTranscodePlanner.effectiveTranscodeMimes(
        policy = policy,
        transcodeDeniedToAc3 = transcodeDeniedToAc3,
        forcePassthroughActive = forcePassthroughActive
    )

    @Test
    fun optOut_yieldsEmptySet_evenWithDeniedFormats() {
        val policy = AudioPassthroughPolicy(allowDts = false, allowDtsHd = false)
        assertTrue(plan(policy, transcodeDeniedToAc3 = false).isEmpty())
    }

    @Test
    fun allowAllPolicy_yieldsEmptySet_evenWhenOptedIn() {
        assertTrue(plan(AudioPassthroughPolicy.ALLOW_ALL).isEmpty())
    }

    @Test
    fun deniedDts_yieldsExactlyDtsMime() {
        val policy = AudioPassthroughPolicy(allowDts = false)
        assertEquals(setOf(MimeTypes.AUDIO_DTS), plan(policy))
    }

    @Test
    fun deniedEac3_yieldsBothEac3Mimes() {
        val policy = AudioPassthroughPolicy(allowEac3 = false)
        assertEquals(setOf(MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC), plan(policy))
    }

    @Test
    fun multipleDeniedGroups_accumulate() {
        val policy = AudioPassthroughPolicy(allowTrueHd = false, allowDtsHd = false)
        assertEquals(setOf(MimeTypes.AUDIO_TRUEHD, MimeTypes.AUDIO_DTS_HD), plan(policy))
    }

    @Test
    fun learnedRejection_countsAsDenied() {
        val policy = AudioPassthroughPolicy(learnedDeniedGroups = setOf(Group.DTS_HD))
        assertEquals(setOf(MimeTypes.AUDIO_DTS_HD), plan(policy))
    }

    @Test
    fun ac3SwitchedOff_yieldsEmptySet() {
        val policy = AudioPassthroughPolicy(allowAc3 = false, allowDts = false)
        assertTrue(plan(policy).isEmpty())
    }

    @Test
    fun learnedAc3Rejection_yieldsEmptySet() {
        val policy = AudioPassthroughPolicy(
            allowDts = false,
            learnedDeniedGroups = setOf(Group.AC3)
        )
        assertTrue(plan(policy).isEmpty())
    }

    @Test
    fun forceModeActive_yieldsEmptySet() {
        val policy = AudioPassthroughPolicy(allowDts = false)
        assertTrue(plan(policy, forcePassthroughActive = true).isEmpty())
    }

    @Test
    fun noSoftwareDecoders_yieldsEmptySet() {
        val policy = AudioPassthroughPolicy(allowDts = false, softwareDecodersAvailable = false)
        assertTrue(plan(policy).isEmpty())
    }

    @Test
    fun ac3_neverAppearsInTheSet_evenWithEverythingDenied() {
        val policy = AudioPassthroughPolicy(
            allowEac3 = false,
            allowTrueHd = false,
            allowDts = false,
            allowDtsHd = false
        )
        val result = plan(policy)
        assertTrue(MimeTypes.AUDIO_AC3 !in result)
        assertEquals(
            setOf(
                MimeTypes.AUDIO_E_AC3,
                MimeTypes.AUDIO_E_AC3_JOC,
                MimeTypes.AUDIO_TRUEHD,
                MimeTypes.AUDIO_DTS,
                MimeTypes.AUDIO_DTS_HD
            ),
            result
        )
    }

    @Test
    fun eac3Target_plansTrueHdDtsAndDtsHd_andExcludesEac3Mimes() {
        val policy = AudioPassthroughPolicy(
            allowEac3 = true,
            allowTrueHd = false,
            allowDts = false,
            allowDtsHd = false
        )
        val result = DeniedTranscodePlanner.effectiveTranscodeMimes(
            policy = policy,
            transcodeDeniedToAc3 = true,
            forcePassthroughActive = false,
            outputMimeType = MimeTypes.AUDIO_E_AC3
        )
        assertEquals(
            setOf(MimeTypes.AUDIO_TRUEHD, MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD),
            result
        )
    }

    @Test
    fun eac3Target_yieldsEmptySet_whenEac3PassthroughIsDenied() {
        val policy = AudioPassthroughPolicy(allowEac3 = false, allowTrueHd = false)
        val result = DeniedTranscodePlanner.effectiveTranscodeMimes(
            policy = policy,
            transcodeDeniedToAc3 = true,
            forcePassthroughActive = false,
            outputMimeType = MimeTypes.AUDIO_E_AC3
        )
        assertTrue(result.isEmpty())
    }

    @Test
    fun eac3Target_includesAacFlacAndOpus_whenMultichannelPcmCodecsAreBlocked() {
        val policy = AudioPassthroughPolicy(
            allowAacMultichannel = false,
            allowFlacMultichannel = false,
            allowOpusMultichannel = false
        )
        val result = DeniedTranscodePlanner.effectiveTranscodeMimes(
            policy = policy,
            transcodeDeniedToAc3 = true,
            forcePassthroughActive = false,
            outputMimeType = MimeTypes.AUDIO_E_AC3
        )
        assertEquals(
            setOf(MimeTypes.AUDIO_AAC, MimeTypes.AUDIO_FLAC, MimeTypes.AUDIO_OPUS),
            result
        )
        for (mime in listOf(MimeTypes.AUDIO_AAC, MimeTypes.AUDIO_FLAC, MimeTypes.AUDIO_OPUS)) {
            assertTrue(policy.deniesFormat(mime, 6))
            assertTrue(policy.deniesFormat(mime, 8))
            assertFalse(policy.deniesFormat(mime, 2))
            assertFalse(policy.deniesFormat(mime, 1))
        }
    }

    @Test
    fun eac3Target_excludesAac_whenEac3PassthroughIsDenied() {
        val policy = AudioPassthroughPolicy(allowEac3 = false, allowAacMultichannel = false)
        val result = DeniedTranscodePlanner.effectiveTranscodeMimes(
            policy = policy,
            transcodeDeniedToAc3 = true,
            forcePassthroughActive = false,
            outputMimeType = MimeTypes.AUDIO_E_AC3
        )
        assertTrue(result.isEmpty())
    }
}
