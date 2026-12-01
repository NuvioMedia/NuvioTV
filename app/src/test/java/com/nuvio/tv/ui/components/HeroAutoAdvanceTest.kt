package com.nuvio.tv.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HeroAutoAdvanceTest {

    @Test
    fun `uses the configured interval in milliseconds`() {
        assertEquals(10_000L, heroAutoAdvanceDelayMs(enabled = true, intervalSeconds = 10, itemCount = 3))
        assertEquals(30_000L, heroAutoAdvanceDelayMs(enabled = true, intervalSeconds = 30, itemCount = 2))
    }

    @Test
    fun `does not advance when disabled or with a single item`() {
        assertNull(heroAutoAdvanceDelayMs(enabled = false, intervalSeconds = 10, itemCount = 3))
        assertNull(heroAutoAdvanceDelayMs(enabled = true, intervalSeconds = 10, itemCount = 1))
        assertNull(heroAutoAdvanceDelayMs(enabled = true, intervalSeconds = 10, itemCount = 0))
        assertNull(heroAutoAdvanceDelayMs(enabled = true, intervalSeconds = 0, itemCount = 3))
    }
}
