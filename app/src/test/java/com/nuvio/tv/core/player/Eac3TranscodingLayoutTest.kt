package com.nuvio.tv.core.player

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.function.Predicate

class Eac3TranscodingLayoutTest {

    @Test
    fun canEncodeEac3_identifiesNativeFiveOneAndSevenOne() {
        assertFalse(FfmpegAudioRenderer.canEncodeEac3(1))
        assertFalse(FfmpegAudioRenderer.canEncodeEac3(2))
        assertTrue(FfmpegAudioRenderer.canEncodeEac3(6))
        assertTrue(FfmpegAudioRenderer.canEncodeEac3(8))
    }

    @Test
    fun eac3OutputChannels_respectsForceFiveOneAndNeverUpmixes() {
        assertEquals(8, FfmpegAudioRenderer.eac3OutputChannels(8, false))
        assertEquals(6, FfmpegAudioRenderer.eac3OutputChannels(8, true))
        assertEquals(6, FfmpegAudioRenderer.eac3OutputChannels(6, false))
        assertEquals(6, FfmpegAudioRenderer.eac3OutputChannels(6, true))
        assertEquals(6, FfmpegAudioRenderer.eac3OutputChannels(5, false))
        assertEquals(6, FfmpegAudioRenderer.eac3OutputChannels(7, false))
    }

    @Test
    fun selectEac3Output_keepsSevenOneWhenSinkSupportsEightChannels() {
        val selected = selectEac3(8, false) { it.sampleMimeType == MimeTypes.AUDIO_E_AC3 && it.channelCount <= 8 }
        assertEquals(MimeTypes.AUDIO_E_AC3, selected?.sampleMimeType)
        assertEquals(8, selected?.channelCount)
        assertEquals(48_000, selected?.sampleRate)
    }

    @Test
    fun selectEac3Output_fallsBackToFiveOneWhenSinkRejectsEightChannels() {
        val selected = selectEac3(8, false) { it.sampleMimeType == MimeTypes.AUDIO_E_AC3 && it.channelCount == 6 }
        assertEquals(MimeTypes.AUDIO_E_AC3, selected?.sampleMimeType)
        assertEquals(6, selected?.channelCount)
    }

    @Test
    fun selectEac3Output_mapsFiveZeroAndSixOneToFiveOneInsteadOfDroppingToPcm() {
        val fiveZero = selectEac3(5, false) { it.sampleMimeType == MimeTypes.AUDIO_E_AC3 && it.channelCount == 6 }
        val sixOne = selectEac3(7, false) { it.sampleMimeType == MimeTypes.AUDIO_E_AC3 && it.channelCount == 6 }
        assertEquals(6, fiveZero?.channelCount)
        assertEquals(6, sixOne?.channelCount)
    }

    @Test
    fun selectEac3Output_refusesMonoAndStereo() {
        assertNull(selectEac3(1, false) { true })
        assertNull(selectEac3(2, false) { true })
    }

    @Test
    fun selectEac3Output_returnsNullWhenSinkRefusesAllEac3() {
        assertNull(selectEac3(8, false) { false })
        assertNull(selectEac3(6, false) { false })
    }

    private fun selectEac3(
        inputChannels: Int,
        forceFiveOne: Boolean,
        supports: (Format) -> Boolean
    ): Format? {
        val method = FfmpegAudioRenderer::class.java.getDeclaredMethod(
            "selectEac3Output",
            Int::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Predicate::class.java
        )
        method.isAccessible = true
        return method.invoke(null, inputChannels, forceFiveOne, Predicate<Format> { supports(it) }) as? Format
    }
}
