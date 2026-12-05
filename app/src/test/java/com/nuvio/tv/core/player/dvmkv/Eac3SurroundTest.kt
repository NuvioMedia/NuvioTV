package com.nuvio.tv.core.player.dvmkv

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Eac3SurroundTest {

    private val baseEac3 = Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_E_AC3)
        .setChannelCount(6)
        .setSampleRate(48_000)
        .build()

    @Test
    fun detectsDependentJocAndSevenOneWithAc3Core() {
        // Real 7.1 Atmos track headers with AC-3 core (2560 bytes) + dependent E-AC-3 JOC (2560 bytes).
        val baseHeader = hex("0b778a522430e1fc10ec92500003f05955e1861861ff")
        val depHeader = hex("0b7744ff3a87e091a0020808800d00000012220cc30c30ff")
        val packet = ByteArray(2560 * 2)
        baseHeader.copyInto(packet, 0)
        depHeader.copyInto(packet, 2560)

        val refined = Eac3Surround.refineFormat(baseEac3, packet, 0, packet.size)
        assertEquals(MimeTypes.AUDIO_E_AC3_JOC, refined.sampleMimeType)
        assertEquals(8, refined.channelCount)
        assertTrue(Eac3Surround.hasFiveOneBase(refined))
    }

    @Test
    fun plainFiveOneWithoutJocOrDependent_remainsUnchanged() {
        val baseHeader = hex("0b778a522430e1fc10ec92500003f05955e1861861ff")
        val packet = ByteArray(2560)
        baseHeader.copyInto(packet, 0)

        val refined = Eac3Surround.refineFormat(baseEac3, packet, 0, packet.size)
        assertEquals(MimeTypes.AUDIO_E_AC3, refined.sampleMimeType)
        assertEquals(6, refined.channelCount)
        assertFalse(Eac3Surround.hasFiveOneBase(refined))
    }

    @Test
    fun hasFiveOneBase_returnsFalseWithoutMetadataOrWrongChannels() {
        assertFalse(Eac3Surround.hasFiveOneBase(null))
        assertFalse(Eac3Surround.hasFiveOneBase(baseEac3))
        assertFalse(Eac3Surround.hasFiveOneBase(baseEac3.buildUpon().setChannelCount(8).build()))
    }

    private fun hex(value: String): ByteArray =
        ByteArray(value.length / 2) { i -> value.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
}
