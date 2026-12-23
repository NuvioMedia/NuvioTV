package com.nuvio.tv.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HeroCarouselTest {

    @Test
    fun `resolveHeroActiveIndex clamps out-of-bounds index when list shrinks`() {
        assertEquals(0, resolveHeroActiveIndex(activeIndex = 1, itemCount = 1))
        assertEquals(2, resolveHeroActiveIndex(activeIndex = 5, itemCount = 3))
        assertEquals(0, resolveHeroActiveIndex(activeIndex = -1, itemCount = 3))
    }

    @Test
    fun `resolveHeroActiveIndex preserves valid index unchanged`() {
        assertEquals(0, resolveHeroActiveIndex(activeIndex = 0, itemCount = 3))
        assertEquals(1, resolveHeroActiveIndex(activeIndex = 1, itemCount = 3))
        assertEquals(2, resolveHeroActiveIndex(activeIndex = 2, itemCount = 3))
    }

    @Test
    fun `resolveHeroActiveIndex returns -1 for empty list`() {
        assertEquals(-1, resolveHeroActiveIndex(activeIndex = 0, itemCount = 0))
        assertEquals(-1, resolveHeroActiveIndex(activeIndex = 1, itemCount = 0))
    }

    @Test
    fun `resolveHeroNextIndex navigates within bounds and stops at edges`() {
        assertEquals(1, resolveHeroNextIndex(activeIndex = 0, itemCount = 3, delta = 1))
        assertEquals(2, resolveHeroNextIndex(activeIndex = 1, itemCount = 3, delta = 1))
        assertNull(resolveHeroNextIndex(activeIndex = 2, itemCount = 3, delta = 1))

        assertEquals(1, resolveHeroNextIndex(activeIndex = 2, itemCount = 3, delta = -1))
        assertEquals(0, resolveHeroNextIndex(activeIndex = 1, itemCount = 3, delta = -1))
        assertNull(resolveHeroNextIndex(activeIndex = 0, itemCount = 3, delta = -1))
    }

    @Test
    fun `resolveHeroNextIndex handles shrunk single-item list safely`() {
        assertNull(resolveHeroNextIndex(activeIndex = 1, itemCount = 1, delta = 1))
        assertNull(resolveHeroNextIndex(activeIndex = 1, itemCount = 1, delta = -1))
        assertNull(resolveHeroNextIndex(activeIndex = 0, itemCount = 0, delta = 1))
    }
}
