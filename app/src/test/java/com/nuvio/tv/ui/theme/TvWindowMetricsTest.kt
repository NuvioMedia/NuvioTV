package com.nuvio.tv.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Test

class TvWindowMetricsTest {
    @Test
    fun switchingTo720pAndBackWithUnchangedDpiKeepsTheSameLayout() {
        for (width in listOf(1920, 1280, 1920)) {
            val height = width * 9 / 16
            val density = tvLayoutDensity(width, height, 2f)
            assertEquals(960f, width / density, 0.01f)
            assertEquals(540f, height / density, 0.01f)
        }
    }

    @Test
    fun preservesNormalTvDensitiesAndLargerLogicalWindows() {
        assertEquals(213f / 160, tvLayoutDensity(1280, 720, 213f / 160), 0f)
        assertEquals(2f, tvLayoutDensity(1920, 1080, 2f), 0f)
        assertEquals(4f, tvLayoutDensity(3840, 2160, 4f), 0f)
        assertEquals(1.5f, tvLayoutDensity(1920, 1080, 1.5f), 0f)
    }

    @Test
    fun fitsBothDimensionsOnNonWidescreenAndUltrawideWindows() {
        assertEquals(1f, tvLayoutDensity(960, 720, 2f), 0f)
        assertEquals(1f, tvLayoutDensity(1280, 540, 2f), 0f)
    }

    @Test
    fun ignoresUnmeasuredAndPortraitWindows() {
        assertEquals(2f, tvLayoutDensity(0, 0, 2f), 0f)
        assertEquals(2f, tvLayoutDensity(1280, 0, 2f), 0f)
        assertEquals(2f, tvLayoutDensity(720, 1280, 2f), 0f)
    }
}
