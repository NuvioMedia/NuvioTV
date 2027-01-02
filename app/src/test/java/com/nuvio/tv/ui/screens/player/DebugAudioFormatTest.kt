package com.nuvio.tv.ui.screens.player

import android.media.AudioFormat
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioSink
import com.nuvio.tv.core.player.dvmkv.TrueHdAtmos
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DebugAudioFormatTest {

    @Test
    fun describeInput_identifiesTrueHdAtmosAndPlainTrueHd() {
        val atmos = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_TRUEHD)
            .setChannelCount(8)
            .setMetadata(Metadata(TrueHdAtmos.INSTANCE))
            .build()
        val plain = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_TRUEHD)
            .setChannelCount(8)
            .build()

        assertEquals("Dolby Atmos TrueHD (true-hd) 7.1", DebugAudioFormat.describeInput(atmos))
        assertEquals("Dolby TrueHD (true-hd) 7.1", DebugAudioFormat.describeInput(plain))
    }

    @Test
    fun describeOutput_formatsEac3FiveOneAndSevenOne() {
        val cfg71 = AudioSink.AudioTrackConfig(
            C.ENCODING_E_AC3,
            48_000,
            AudioFormat.CHANNEL_OUT_7POINT1_SURROUND,
            false,
            false,
            0
        )
        val cfg51 = AudioSink.AudioTrackConfig(
            C.ENCODING_E_AC3,
            48_000,
            AudioFormat.CHANNEL_OUT_5POINT1,
            false,
            false,
            0
        )
        assertEquals("DDP (E-AC-3) · 7.1 (8 channels) · 48 kHz", DebugAudioFormat.describeOutput(cfg71))
        assertEquals("DDP (E-AC-3) · 5.1 (6 channels) · 48 kHz", DebugAudioFormat.describeOutput(cfg51))
    }

    @Test
    fun exoAudioProfiles_detectsTrueHdAtmosAndEac3JocWithoutDuplicates() {
        val trueHdAtmos = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_TRUEHD)
            .setChannelCount(8)
            .setMetadata(Metadata(TrueHdAtmos.INSTANCE))
            .build()
        val eac3Joc = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_E_AC3_JOC)
            .setLabel("English Atmos")
            .setChannelCount(6)
            .build()

        assertEquals(listOf("Atmos"), exoAudioProfiles(trueHdAtmos))
        val jocProfiles = exoAudioProfiles(eac3Joc)
        assertTrue("Atmos" in jocProfiles)
        assertEquals(1, jocProfiles.count { it == "Atmos" })
    }
}
