package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.data.local.AudioOutputChannels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SurroundDownmixPolicyTest {

    @Test
    fun autoTwoChannelRoute_withDownmixOffAndAutoTarget_doesNotForceFfmpegDownmix() {
        val (enabled, channels) = resolveSurroundDownmix(
            effectiveDownmixEnabled = false,
            effectiveAudioOutputChannels = AudioOutputChannels.CHANNELS_5_1,
            manualChannelTargetChannels = null,
            inferredChannelTarget = 2
        )
        assertFalse(enabled)
        assertEquals(AudioOutputChannels.CHANNELS_5_1, channels)
    }

    @Test
    fun autoSixChannelRoute_stillFoldsSevenOneToFiveOne() {
        val (enabled, channels) = resolveSurroundDownmix(
            effectiveDownmixEnabled = false,
            effectiveAudioOutputChannels = AudioOutputChannels.CHANNELS_2_0,
            manualChannelTargetChannels = null,
            inferredChannelTarget = 6
        )
        assertTrue(enabled)
        assertEquals(AudioOutputChannels.CHANNELS_5_1, channels)
    }

    @Test
    fun explicitManualTwoChannelTarget_enablesStereoDownmixEvenWhenGlobalDownmixIsOff() {
        val (enabled, channels) = resolveSurroundDownmix(
            effectiveDownmixEnabled = false,
            effectiveAudioOutputChannels = AudioOutputChannels.CHANNELS_5_1,
            manualChannelTargetChannels = 2,
            inferredChannelTarget = 2
        )
        assertTrue(enabled)
        assertEquals(AudioOutputChannels.CHANNELS_2_0, channels)
    }

    @Test
    fun explicitGlobalDownmix_capsToInferredChannelTargetWhenSmaller() {
        val (enabled, channels) = resolveSurroundDownmix(
            effectiveDownmixEnabled = true,
            effectiveAudioOutputChannels = AudioOutputChannels.CHANNELS_5_1,
            manualChannelTargetChannels = null,
            inferredChannelTarget = 2
        )
        assertTrue(enabled)
        assertEquals(AudioOutputChannels.CHANNELS_2_0, channels)
    }

    @Test
    fun explicitGlobalDownmix_preservesUserLayoutWhenWithinInferredChannelTarget() {
        val (enabled, channels) = resolveSurroundDownmix(
            effectiveDownmixEnabled = true,
            effectiveAudioOutputChannels = AudioOutputChannels.CHANNELS_2_0,
            manualChannelTargetChannels = null,
            inferredChannelTarget = 6
        )
        assertTrue(enabled)
        assertEquals(AudioOutputChannels.CHANNELS_2_0, channels)
    }
}
