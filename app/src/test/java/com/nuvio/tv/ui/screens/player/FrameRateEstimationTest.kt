package com.nuvio.tv.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameRateEstimationTest {

    /** Presentation times of [count] frames at [fps] from frame [firstFrame], rounded to the millisecond like MKV. */
    private fun mkvTimes(fps: Double, count: Int, firstFrame: Int = 24): List<Long> =
        (firstFrame until firstFrame + count).map { Math.round(it * 1000.0 / fps) * 1000L }

    /** Every start phase of the millisecond rounding gives the exact rate, or no rate (never a neighbour). */
    private fun assertNeverNeighbour(fps: Double, expected: Float, count: Int) {
        var exact = 0
        for (firstFrame in 0 until 200) {
            val rate = estimateFrameRate(mkvTimes(fps, count, firstFrame))
            if (rate != null) {
                assertEquals("start frame $firstFrame", expected, rate, 0.0001f)
                exact++
            }
        }
        assertTrue("exact rate found for only $exact of 200 phases", exact >= 180)
    }

    /** Decode order of a simple IBBP GOP: each P frame is queued before the two B frames it follows. */
    private fun decodeOrder(times: List<Long>): List<Long> {
        val out = ArrayList<Long>()
        var i = 0
        while (i < times.size) {
            val p = minOf(i + 2, times.size - 1)
            out.add(times[p])
            for (j in i until p) out.add(times[j])
            i = p + 1
        }
        return out
    }

    @Test
    fun `23_976 fps with millisecond timestamps`() {
        assertEquals(24000f / 1001f, estimateFrameRate(mkvTimes(24000.0 / 1001.0, 96))!!, 0.0001f)
    }

    @Test
    fun `24 fps is not confused with 23_976`() {
        assertEquals(24f, estimateFrameRate(mkvTimes(24.0, 96))!!, 0.0001f)
    }

    @Test
    fun `25 fps in decode order`() {
        assertEquals(25f, estimateFrameRate(decodeOrder(mkvTimes(25.0, 96)))!!, 0.0001f)
    }

    @Test
    fun `too few samples gives no rate`() {
        assertNull(estimateFrameRate(mkvTimes(24.0, 10)))
    }

    @Test
    fun `irregular timestamps give no rate`() {
        val times = (0 until 96).map { 1_000_000L + it * 41_708L + (if (it % 2 == 0) 0L else 30_000L) }
        assertNull(estimateFrameRate(times))
    }

    @Test
    fun `fallback only for MediaTek codec2 decoders`() {
        assertTrue(needsFrameRateFallback("c2.mtk.dvhe.st.decoder"))
        assertTrue(needsFrameRateFallback("c2.mtk.hevc.decoder"))
        assertFalse(needsFrameRateFallback("c2.android.hevc.decoder"))
        assertFalse(needsFrameRateFallback("OMX.amlogic.hevc.decoder.awesome2"))
        assertFalse(needsFrameRateFallback(null))
    }

    @Test
    fun `59_94 is never taken for 60 over a 4 s window`() {
        assertNeverNeighbour(60000.0 / 1001.0, 60000f / 1001f, 240)
    }

    @Test
    fun `60 is never taken for 59_94 over a 4 s window`() {
        assertNeverNeighbour(60.0, 60f, 240)
    }

    @Test
    fun `29_97 is never taken for 30 over a 4 s window`() {
        assertNeverNeighbour(30000.0 / 1001.0, 30000f / 1001f, 120)
    }

    @Test
    fun `23_976 is never taken for 24 over a 4 s window`() {
        assertNeverNeighbour(24000.0 / 1001.0, 24000f / 1001f, 96)
    }

    @Test
    fun `gate ignores case like the other MediaTek gate`() {
        assertTrue(needsFrameRateFallback("C2.MTK.hevc.decoder"))
    }
}
