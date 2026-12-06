package com.nuvio.tv.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameRateEstimationTest {

    /** Presentation times of [count] frames at [fps], rounded to the millisecond like MKV. */
    private fun mkvTimes(fps: Double, count: Int, startUs: Long = 1_000_000L): List<Long> =
        (0 until count).map { startUs + Math.round(it * 1000.0 / fps) * 1000L }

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
}
