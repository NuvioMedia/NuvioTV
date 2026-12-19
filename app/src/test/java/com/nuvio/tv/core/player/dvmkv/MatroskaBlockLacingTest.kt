package com.nuvio.tv.core.player.dvmkv

import org.junit.Assert.assertEquals
import org.junit.Test

class MatroskaBlockLacingTest {

    @Test
    fun noLacing_returnsOriginalOffset() {
        val data = byteArrayOf(0x0b, 0x77, 0x01, 0x02)
        assertEquals(0, MatroskaBlockLacing.sampleDataOffset(data, 0, data.size, 0))
    }

    @Test
    fun fixedLacing_skipsFrameCountByte() {
        val data = byteArrayOf(0x03, 0x0b, 0x77)
        assertEquals(1, MatroskaBlockLacing.sampleDataOffset(data, 0, data.size, 2))
    }

    @Test
    fun xiphLacing_skipsFrameCountAndMultiByteSizes() {
        // 3 frames (count-1 = 2): frame0 = 255 + 10, frame1 = 42, frame2 implicit -> offset 4
        val data = byteArrayOf(0x02, 0xff.toByte(), 0x0a, 0x2a, 0x0b, 0x77)
        assertEquals(4, MatroskaBlockLacing.sampleDataOffset(data, 0, data.size, 1))
    }

    @Test
    fun ebmlLacing_skipsFrameCountFirstSizeAndDeltas() {
        // 3 frames (count-1 = 2): first size 1-byte vint (0x84), delta 2-byte vint (0x40, 0x01) -> offset 4
        val data = byteArrayOf(0x02, 0x84.toByte(), 0x40, 0x01, 0x0b, 0x77)
        assertEquals(4, MatroskaBlockLacing.sampleDataOffset(data, 0, data.size, 3))
    }

    @Test
    fun truncatedLacingHeaders_returnNegativeOne() {
        val truncatedXiph = byteArrayOf(0x02, 0xff.toByte())
        val truncatedEbml = byteArrayOf(0x02, 0x40)
        assertEquals(-1, MatroskaBlockLacing.sampleDataOffset(truncatedXiph, 0, truncatedXiph.size, 1))
        assertEquals(-1, MatroskaBlockLacing.sampleDataOffset(truncatedEbml, 0, truncatedEbml.size, 3))
    }
}
