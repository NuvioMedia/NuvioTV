package com.nuvio.tv.ui.screens.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class HueTransitionSnapTest {

    @Test
    fun `transition drafts snap to the nearest half second and stay in range`() {
        assertEquals(0, snapHueTransitionMs(0))
        assertEquals(0, snapHueTransitionMs(100))
        assertEquals(500, snapHueTransitionMs(260))
        assertEquals(2_500, snapHueTransitionMs(2_500))
        assertEquals(3_000, snapHueTransitionMs(2_760))
        assertEquals(60_000, snapHueTransitionMs(60_000))
        assertEquals(60_000, snapHueTransitionMs(120_000))
        assertEquals(0, snapHueTransitionMs(-1_000))
    }

    @Test
    fun `sunset offset snaps to five minutes and clamps to the supported range`() {
        assertEquals(0, snapHueSunsetOffsetMinutes(0))
        assertEquals(0, snapHueSunsetOffsetMinutes(2))
        assertEquals(5, snapHueSunsetOffsetMinutes(3))
        assertEquals(-5, snapHueSunsetOffsetMinutes(-3))
        assertEquals(-30, snapHueSunsetOffsetMinutes(-32))
        assertEquals(-35, snapHueSunsetOffsetMinutes(-33))
        assertEquals(120, snapHueSunsetOffsetMinutes(180))
        assertEquals(-120, snapHueSunsetOffsetMinutes(-180))
    }
}
