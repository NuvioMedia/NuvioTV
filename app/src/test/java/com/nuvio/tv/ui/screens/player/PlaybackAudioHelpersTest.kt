package com.nuvio.tv.ui.screens.player

import androidx.media3.common.C
import com.nuvio.tv.data.local.AudioOutputChannels
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackAudioHelpersTest {

    @Test
    fun `surround target maps to the matching output channel layout`() {
        assertEquals(
            AudioOutputChannels.CHANNELS_2_0,
            surroundTargetToOutputChannels(2, AudioOutputChannels.CHANNELS_7_1)
        )
        assertEquals(
            AudioOutputChannels.CHANNELS_2_1,
            surroundTargetToOutputChannels(3, AudioOutputChannels.CHANNELS_7_1)
        )
        assertEquals(
            AudioOutputChannels.CHANNELS_3_1,
            surroundTargetToOutputChannels(4, AudioOutputChannels.CHANNELS_7_1)
        )
        assertEquals(
            AudioOutputChannels.CHANNELS_5_1,
            surroundTargetToOutputChannels(6, AudioOutputChannels.CHANNELS_7_1)
        )
        assertEquals(
            AudioOutputChannels.CHANNELS_7_1,
            surroundTargetToOutputChannels(8, AudioOutputChannels.CHANNELS_2_0)
        )
    }

    @Test
    fun `surround target keeps the fallback for unknown channel counts`() {
        assertEquals(
            AudioOutputChannels.CHANNELS_5_1,
            surroundTargetToOutputChannels(5, AudioOutputChannels.CHANNELS_5_1)
        )
        assertEquals(
            AudioOutputChannels.CHANNELS_2_0,
            surroundTargetToOutputChannels(0, AudioOutputChannels.CHANNELS_2_0)
        )
        assertEquals(
            AudioOutputChannels.CHANNELS_7_1,
            surroundTargetToOutputChannels(-1, AudioOutputChannels.CHANNELS_7_1)
        )
    }

    @Test
    fun `passthrough buffer caps match the packed frame sizes`() {
        assertEquals(2 * 61_440, passthroughBufferCapBytes(C.ENCODING_DOLBY_TRUEHD))
        assertEquals(4 * 30_720, passthroughBufferCapBytes(C.ENCODING_DTS_HD))
        assertEquals(4 * 30_720, passthroughBufferCapBytes(C.ENCODING_DTS_UHD_P2))
        assertEquals(16 * 2_012, passthroughBufferCapBytes(C.ENCODING_DTS))
        assertEquals(2 * 10_752, passthroughBufferCapBytes(C.ENCODING_E_AC3))
        assertEquals(2 * 10_752, passthroughBufferCapBytes(C.ENCODING_E_AC3_JOC))
        assertEquals(1_536 * 8, passthroughBufferCapBytes(C.ENCODING_AC3))
        assertEquals(16_384, passthroughBufferCapBytes(C.ENCODING_AC4))
        assertEquals(16_384, passthroughBufferCapBytes(C.ENCODING_PCM_16BIT))
        assertEquals(16_384, passthroughBufferCapBytes(C.ENCODING_INVALID))
    }
}
