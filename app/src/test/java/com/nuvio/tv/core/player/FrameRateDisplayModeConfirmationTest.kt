package com.nuvio.tv.core.player

import android.view.Display
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameRateDisplayModeConfirmationTest {
    private fun mode(id: Int, hz: Float, width: Int = 3840) = mockk<Display.Mode> {
        every { modeId } returns id
        every { refreshRate } returns hz
        every { physicalWidth } returns width
        every { physicalHeight } returns width * 9 / 16
    }

    @Test
    fun `two samples of a nearby fractional or integer rate cannot confirm the requested mode`() = runTest {
        for (hz in listOf(24f, 30f, 48f, 60f, 120f)) {
            val fractional = mode(1, hz * 1000 / 1001)
            val integer = mode(2, hz)
            for ((old, target) in listOf(fractional to integer, integer to fractional)) {
                val samples = listOf(old, old, target, target).iterator()
                val result = checkNotNull(FrameRateUtils.awaitDisplayMode(target) { samples.next() })
                assertTrue(result.confirmed)
                assertEquals(target.modeId, result.appliedMode.modeId)
                assertFalse(samples.hasNext())
            }
        }
    }

    @Test
    fun `same rate at the old resolution interrupts consecutive target samples`() = runTest {
        val old = mode(1, 60f, width = 1920)
        val target = mode(2, 60f)
        val samples = listOf(target, old, target, target).iterator()
        val result = checkNotNull(FrameRateUtils.awaitDisplayMode(target) { samples.next() })
        assertTrue(result.confirmed)
        assertEquals(target.modeId, result.appliedMode.modeId)
        assertFalse(samples.hasNext())
    }

    @Test
    fun `losing the display before the first poll does not report the requested mode`() = runTest {
        assertNull(FrameRateUtils.awaitDisplayMode(mode(2, 24f)) { null })
    }

    @Test
    fun `losing the display before the target appears leaves the switch unconfirmed`() = runTest {
        val old = mode(1, 23.976f)
        val samples = listOf(old, old, null).iterator()
        val result = checkNotNull(FrameRateUtils.awaitDisplayMode(mode(2, 24f)) { samples.next() })
        assertFalse(result.confirmed)
        assertEquals(old.modeId, result.appliedMode.modeId)
    }
}
