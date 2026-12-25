@file:androidx.annotation.OptIn(UnstableApi::class)

package com.nuvio.tv.ui.screens.player

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.source.SampleStream
import org.junit.Assert.assertEquals
import org.junit.Test

class AudioDelayMediaSourceTest {

    @Test
    fun readData_shiftsVideoTimestampsOppositeAudioDelay_andPreservesEosAndUnset() {
        var delayUs = 250_000L
        var nextTimeUs = 1_000_000L
        var nextEos = false
        var lastSkippedUs = -1L

        val child = object : SampleStream {
            override fun isReady(): Boolean = true
            override fun maybeThrowError() = Unit
            override fun readData(
                formatHolder: FormatHolder,
                buffer: DecoderInputBuffer,
                readFlags: Int
            ): Int {
                buffer.clear()
                buffer.timeUs = nextTimeUs
                if (nextEos) buffer.setFlags(C.BUFFER_FLAG_END_OF_STREAM)
                return C.RESULT_BUFFER_READ
            }

            override fun skipData(positionUs: Long): Int {
                lastSkippedUs = positionUs
                return 1
            }
        }

        val stream = AudioDelaySampleStream(child) { delayUs }
        val formatHolder = FormatHolder()
        val buffer = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DISABLED)

        // Positive audio delay -> video shifts earlier.
        assertEquals(C.RESULT_BUFFER_READ, stream.readData(formatHolder, buffer, 0))
        assertEquals(750_000L, buffer.timeUs)

        // Negative audio delay -> video shifts later.
        delayUs = -400_000L
        nextTimeUs = 1_000_000L
        assertEquals(C.RESULT_BUFFER_READ, stream.readData(formatHolder, buffer, 0))
        assertEquals(1_400_000L, buffer.timeUs)

        // TIME_UNSET is never corrupted.
        delayUs = 500_000L
        nextTimeUs = C.TIME_UNSET
        assertEquals(C.RESULT_BUFFER_READ, stream.readData(formatHolder, buffer, 0))
        assertEquals(C.TIME_UNSET, buffer.timeUs)

        // End-of-stream buffer timestamp is left untouched.
        nextTimeUs = 0L
        nextEos = true
        assertEquals(C.RESULT_BUFFER_READ, stream.readData(formatHolder, buffer, 0))
        assertEquals(0L, buffer.timeUs)

        // skipData shifts in the inverse direction and clamps at 0.
        stream.skipData(1_000_000L)
        assertEquals(1_500_000L, lastSkippedUs)

        delayUs = -2_000_000L
        stream.skipData(1_000_000L)
        assertEquals(0L, lastSkippedUs)
    }
}
