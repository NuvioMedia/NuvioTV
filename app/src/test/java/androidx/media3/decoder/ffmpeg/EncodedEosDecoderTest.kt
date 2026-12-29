package androidx.media3.decoder.ffmpeg

import androidx.media3.common.C
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EncodedEosDecoderTest {
    private val delegate = mockk<FfmpegAudioDecoder>(relaxUnitFun = true) {
        every { isCompressedOutput } returns true
        every { pendingEncodedPacketsSnapshot } returns 0
        every { sampleRate } returns 48_000
    }
    private val decoder = EncodedEosDecoder(delegate)

    private fun packet(timeUs: Long, skips: Int = 2, flags: Int = 0): SimpleDecoderOutputBuffer {
        val output = SimpleDecoderOutputBuffer { }.apply {
            this.timeUs = timeUs
            skippedOutputBufferCount = skips
            setFlags(flags)
        }
        every { delegate.dequeueOutputBuffer() } returns output
        return checkNotNull(decoder.dequeueOutputBuffer())
    }

    @Test
    fun dtsFramesBufferedForOneDolbyPacketDoNotResetTheSink() {
        val startUs = 1_319_104_000L
        packet(startUs)
        for (index in 1..100) {
            val timeUs = startUs + index * 32_000L
            val output = packet(timeUs)
            assertEquals(timeUs, output.timeUs)
            assertEquals(0, output.skippedOutputBufferCount)
        }
    }

    @Test
    fun acceptsBothRoundedDurationsAt44100AndFullFramesAt32000() {
        every { delegate.sampleRate } returns 44_100
        packet(0)
        assertEquals(0, packet(34_830).skippedOutputBufferCount)
        assertEquals(0, packet(69_659).skippedOutputBufferCount)
        decoder.flush()
        every { delegate.sampleRate } returns 32_000
        packet(0)
        assertEquals(0, packet(48_000).skippedOutputBufferCount)
    }

    @Test
    fun keepsDiscontinuitiesAtGapsSeeksAndUnknownTimestamps() {
        packet(0)
        assertEquals(2, packet(282_000).skippedOutputBufferCount)
        assertEquals(2, packet(10_000).skippedOutputBufferCount)
        decoder.flush()
        assertEquals(2, packet(42_000).skippedOutputBufferCount)
        assertEquals(2, packet(C.TIME_UNSET).skippedOutputBufferCount)
        assertEquals(2, packet(74_000).skippedOutputBufferCount)
        val first = packet(106_000, flags = C.BUFFER_FLAG_FIRST_SAMPLE)
        assertTrue(first.isFirstSample)
    }

    @Test
    fun terminalDrainDoesNotDiscardTheLastQueuedBurst() {
        packet(0)
        val end = packet(0, flags = C.BUFFER_FLAG_END_OF_STREAM)
        assertTrue(end.isEndOfStream)
        assertEquals(0, end.skippedOutputBufferCount)
    }
}
