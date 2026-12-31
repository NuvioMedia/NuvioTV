package com.nuvio.tv.core.player

import com.nuvio.tv.BuildConfig
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class DolbyVisionHdr10PlusNativeTest {
    @Test
    fun stripsOnlyHdr10PlusFromMixedPrefixAndStandaloneSuffixSei() {
        assumeTrue(BuildConfig.DOVI_NATIVE_ENABLED)
        assertTrue(DoviBridge.isAvailable())

        val prefix = byteArrayOf(0, 0, 0, 1, 0x4E, 1)
        val suffix = byteArrayOf(0, 0, 0, 1, 0x50, 1)
        val cll = byteArrayOf(0x90.toByte(), 4, 3, 0xE8.toByte(), 1, 0x90.toByte())
        val hdr10Plus = byteArrayOf(4, 7, 0xB5.toByte(), 0, 0x3C, 0, 1, 4, 1)
        val end = 0x80.toByte()
        val idr = byteArrayOf(0, 0, 0, 1, 0x26, 1, 0x42)
        val rpu = byteArrayOf(0, 0, 0, 1, 0x7C, 1, 0x19, 8)
        val sample = prefix + cll + hdr10Plus + end + idr + suffix + hdr10Plus + end + rpu
        val expected = prefix + cll + end + idr + rpu
        val output = ByteArray(sample.size)

        val written = DoviBridge.processVideoSampleNonAllocating(
            sample = sample,
            sampleLen = sample.size,
            outBuffer = output,
            nalFormat = 0,
            nalLengthFieldLength = 4,
            convertDovi = false,
            doviMode = 1,
            doviProfile = 8,
            stripDoviRpu = false,
            stripHdr10Plus = true
        )
        assertEquals(expected.size, written)
        assertArrayEquals(expected, output.copyOf(written))
    }
}
