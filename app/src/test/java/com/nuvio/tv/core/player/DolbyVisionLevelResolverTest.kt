package com.nuvio.tv.core.player

import com.nuvio.tv.core.player.DolbyVisionLevelResolver.Cadence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DolbyVisionLevelResolverTest {

    @Test
    fun `inclusive boundaries pick the exact level`() {
        // 1920x1080 at 24 fps = 49 766 400 px/s, exactly the level 03 limit.
        assertEquals(3, DolbyVisionLevelResolver.resolveLevel(1920, 1080, 41_666_667L))
        // 3840x2160 at 24 fps = 199 065 600 px/s, exactly the level 06 limit.
        assertEquals(6, DolbyVisionLevelResolver.resolveLevel(3840, 2160, 41_666_667L))
        // 4K60 with a 16 666 666 ns duration snaps to 60/1 = 497 664 000 px/s: level 09.
        assertEquals(9, DolbyVisionLevelResolver.resolveLevel(3840, 2160, 16_666_666L))
        // 4K120 = 995 328 000 px/s: level 10.
        assertEquals(10, DolbyVisionLevelResolver.resolveLevel(3840, 2160, 8_333_333L))
        // 4K 23.976.
        assertEquals(6, DolbyVisionLevelResolver.resolveLevel(3840, 2160, 41_708_333L))
        // 4K 59.94.
        assertEquals(9, DolbyVisionLevelResolver.resolveLevel(3840, 2160, 16_683_333L))
    }

    @Test
    fun `DCI 4096 width selects level 11`() {
        assertEquals(11, DolbyVisionLevelResolver.resolveLevel(4096, 2160, 41_666_667L))
    }

    @Test
    fun `cadence snapping picks the smallest relative error within 0_05 percent`() {
        assertEquals(Cadence(60, 1), DolbyVisionLevelResolver.snapCadence(16_666_666L))
        assertEquals(Cadence(24_000, 1_001), DolbyVisionLevelResolver.snapCadence(41_708_333L))
        // Both 24/1 and 24000/1001 are within tolerance here; each side of the tie point wins.
        assertEquals(Cadence(24, 1), DolbyVisionLevelResolver.snapCadence(41_687_480L))
        assertEquals(Cadence(24_000, 1_001), DolbyVisionLevelResolver.snapCadence(41_687_499L))
        // 20 fps is not canonical.
        assertNull(DolbyVisionLevelResolver.snapCadence(50_000_000L))
        assertNull(DolbyVisionLevelResolver.snapCadence(0L))
    }

    @Test
    fun `non canonical cadence uses the exact pixel rate rounded down`() {
        // 3840x2160 at 20 fps = 165 888 000 px/s: level 06.
        assertEquals(6, DolbyVisionLevelResolver.resolveLevel(3840, 2160, 50_000_000L))
    }

    @Test
    fun `invalid inputs and overflowing rates are rejected`() {
        assertEquals(-1, DolbyVisionLevelResolver.resolveLevel(7681, 4320, 41_666_667L))
        assertEquals(-1, DolbyVisionLevelResolver.resolveLevel(0, 2160, 41_666_667L))
        assertEquals(-1, DolbyVisionLevelResolver.resolveLevel(3840, 0, 41_666_667L))
        assertEquals(-1, DolbyVisionLevelResolver.resolveLevel(3840, 2160, 0L))
        assertEquals(-1, DolbyVisionLevelResolver.resolveLevel(3840, 2160, -5L))
        assertEquals(-1, DolbyVisionLevelResolver.resolveLevel(3840, 2160, Long.MAX_VALUE))
        // 8K at 240 fps exceeds level 13.
        assertEquals(-1, DolbyVisionLevelResolver.resolveLevel(7680, 4320, 4_166_667L))
        assertEquals(13, DolbyVisionLevelResolver.resolveLevel(7680, 4320, 8_333_333L))
        assertEquals(-1, DolbyVisionLevelResolver.resolveLevel(Int.MAX_VALUE, Int.MAX_VALUE, 1L))
    }

    @Test
    fun `codec string uses the Media3 builder`() {
        assertEquals("dvhe.08.09", DolbyVisionLevelResolver.codecsString(9))
        assertEquals("dvhe.08.13", DolbyVisionLevelResolver.codecsString(13))
    }

    @Test
    fun `verified frame rate is snapped when possible`() {
        assertEquals(60f, DolbyVisionLevelResolver.verifiedFrameRate(16_666_666L), 0f)
        assertEquals(23.976f, DolbyVisionLevelResolver.verifiedFrameRate(41_708_333L), 0.001f)
        assertEquals(20f, DolbyVisionLevelResolver.verifiedFrameRate(50_000_000L), 0.001f)
        assertEquals(-1f, DolbyVisionLevelResolver.verifiedFrameRate(0L), 0f)
    }
}
