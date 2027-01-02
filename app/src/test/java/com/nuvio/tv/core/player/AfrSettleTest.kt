package com.nuvio.tv.core.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AfrSettleTest {

    @Test
    fun `waits two seconds even when the link already reads up`() {
        assertFalse(AfrSettle.settled(0L, 1))
        assertFalse(AfrSettle.settled(1_900L, 1))
        assertTrue(AfrSettle.settled(2_000L, 1))
    }

    @Test
    fun `after two seconds waits for the hdmi audio link`() {
        assertFalse(AfrSettle.settled(2_100L, 0))
        assertFalse(AfrSettle.settled(4_900L, 0))
        assertTrue(AfrSettle.settled(2_100L, 1))
    }

    @Test
    fun `a box with no link report waits the minimum`() {
        assertFalse(AfrSettle.settled(1_500L, null))
        assertTrue(AfrSettle.settled(2_000L, null))
    }

    @Test
    fun `never waits past five seconds`() {
        assertTrue(AfrSettle.settled(5_000L, 0))
        assertTrue(AfrSettle.settled(9_000L, 0))
    }
}
