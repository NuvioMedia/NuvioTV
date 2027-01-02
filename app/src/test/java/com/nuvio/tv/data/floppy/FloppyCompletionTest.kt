package com.nuvio.tv.data.floppy

import org.junit.Assert.assertEquals
import org.junit.Test

class FloppyCompletionTest {
    @Test
    fun `the user threshold is kept inside Floppy's accepted range`() {
        assertEquals(50, coerceFloppyWatchedThresholdPercent(20))
        assertEquals(50, coerceFloppyWatchedThresholdPercent(50))
        assertEquals(92, coerceFloppyWatchedThresholdPercent(92))
        assertEquals(100, coerceFloppyWatchedThresholdPercent(100))
        assertEquals(100, coerceFloppyWatchedThresholdPercent(140))
        assertEquals(50, FloppyWatchedThresholdRange.first)
        assertEquals(100, FloppyWatchedThresholdRange.last)
    }

    @Test
    fun `without a credits marker the user threshold decides`() {
        assertEquals(90.0, floppyCompletionThresholdPercent(90, null), 0.0)
        assertEquals(95.0, floppyCompletionThresholdPercent(95, null), 0.0)
        assertEquals(100.0, floppyCompletionThresholdPercent(100, null), 0.0)
    }

    @Test
    fun `a credits marker wins when it is usable`() {
        // The marker is floored to the whole number sent to Floppy and used locally.
        assertEquals(92.0, floppyCompletionThresholdPercent(95, 92.4), 0.0)
        assertEquals(88.0, floppyCompletionThresholdPercent(80, 88.0), 0.0)
        // A marker below Floppy's 50 floor is not usable, so the user threshold stays.
        assertEquals(95.0, floppyCompletionThresholdPercent(95, 45.0), 0.0)
        assertEquals(95.0, floppyCompletionThresholdPercent(95, Double.NaN), 0.0)
    }

    @Test
    fun `the query carries the whole-number threshold Floppy reads`() {
        assertEquals(mapOf("min_progress" to "95"), floppyScrobbleQuery(95.0))
        assertEquals(95, floppyMinProgressPercent(95.7))
        assertEquals(50, floppyMinProgressPercent(20.0))
        assertEquals(100, floppyMinProgressPercent(140.0))
        assertEquals(90, floppyMinProgressPercent(Double.NaN))
    }
}
