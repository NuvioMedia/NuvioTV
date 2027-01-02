package com.nuvio.tv.core.player.dvmkv

import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import com.nuvio.tv.core.player.AudioPassthroughPolicy
import com.nuvio.tv.ui.screens.player.PlaybackSpeedAwareAudioSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class Eac3PassthroughTest {

    private class FakeSixChannelEac3Sink : AudioSink {
        var configuredFormat: Format? = null

        override fun setListener(listener: AudioSink.Listener) = Unit
        override fun supportsFormat(format: Format): Boolean =
            getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED

        override fun getFormatSupport(format: Format): Int {
            val isEac3 = format.sampleMimeType == MimeTypes.AUDIO_E_AC3 ||
                format.sampleMimeType == MimeTypes.AUDIO_E_AC3_JOC
            return if (isEac3 && format.channelCount == 6) {
                AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
            } else {
                AudioSink.SINK_FORMAT_UNSUPPORTED
            }
        }

        override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
            AudioOffloadSupport.DEFAULT_UNSUPPORTED

        override fun getCurrentPositionUs(sourceEnded: Boolean): Long = 0L
        override fun getAudioTrackBufferSizeUs(): Long = 0L
        override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
            configuredFormat = inputFormat
        }
        override fun play() = Unit
        override fun handleDiscontinuity() = Unit
        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int) = true
        override fun playToEndOfStream() = Unit
        override fun isEnded(): Boolean = false
        override fun hasPendingData(): Boolean = false
        override fun setPlaybackParameters(playbackParameters: PlaybackParameters) = Unit
        override fun getPlaybackParameters(): PlaybackParameters = PlaybackParameters.DEFAULT
        override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) = Unit
        override fun getSkipSilenceEnabled(): Boolean = false
        override fun setAudioAttributes(audioAttributes: AudioAttributes) = Unit
        override fun getAudioAttributes(): AudioAttributes? = null
        override fun setAudioSessionId(audioSessionId: Int) = Unit
        override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) = Unit
        override fun enableTunnelingV21() = Unit
        override fun disableTunneling() = Unit
        override fun setVolume(volume: Float) = Unit
        override fun pause() = Unit
        override fun flush() = Unit
        override fun reset() = Unit
    }

    @Test
    fun verifiedFiveOneBaseSevenOneEac3_usesSixChannelTransportWhenEightRefused() {
        val baseHeader = hex("0b778a522430e1fc10ec92500003f05955e1861861ff")
        val depHeader = hex("0b7744ff3a87e091a0020808800d00000012220cc30c30ff")
        val packet = ByteArray(2560 * 2)
        baseHeader.copyInto(packet, 0)
        depHeader.copyInto(packet, 2560)
        val initial = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_E_AC3)
            .setChannelCount(6)
            .setSampleRate(48_000)
            .build()
        val refined = Eac3Surround.refineFormat(initial, packet, 0, packet.size)
        assertTrue(Eac3Surround.hasFiveOneBase(refined))

        val delegate = FakeSixChannelEac3Sink()
        val sink = PlaybackSpeedAwareAudioSink(
            sink = delegate,
            passthroughPolicy = AudioPassthroughPolicy.ALLOW_ALL
        )
        assertTrue(sink.supportsFormat(refined))
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, sink.getFormatSupport(refined))
        sink.configure(refined, 0, null)
        assertEquals(6, delegate.configuredFormat?.channelCount)
        assertEquals(MimeTypes.AUDIO_E_AC3_JOC, delegate.configuredFormat?.sampleMimeType)
    }

    @Test
    fun unverifiedSevenOneEac3_doesNotUseSixChannelTransportFallback() {
        val unverified = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_E_AC3)
            .setChannelCount(8)
            .setSampleRate(48_000)
            .build()
        val delegate = FakeSixChannelEac3Sink()
        val sink = PlaybackSpeedAwareAudioSink(
            sink = delegate,
            passthroughPolicy = AudioPassthroughPolicy.ALLOW_ALL
        )
        assertFalse(sink.supportsFormat(unverified))
        assertEquals(AudioSink.SINK_FORMAT_UNSUPPORTED, sink.getFormatSupport(unverified))
    }

    private fun hex(value: String): ByteArray =
        ByteArray(value.length / 2) { i -> value.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
}
