package com.nuvio.tv.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReachedPositionTest {
    private val reached = ReachedPosition().apply { onLoad(0L) }

    @Test
    fun `a playback that reaches the end keeps the reported position`() {
        reached.onReached(599_600L)

        assertEquals(DURATION_MS, reached.atEnd(DURATION_MS, DURATION_MS))
    }

    @Test
    fun `a forward seek that finds no data ends where it last played`() {
        reached.onReached(120_000L)
        reached.onSeek(300_000L)

        assertEquals(120_000L, reached.atEnd(DURATION_MS, DURATION_MS))
    }

    @Test
    fun `a backward seek that finds no data ends at its target`() {
        reached.onReached(540_000L)
        reached.onSeek(120_000L)

        assertEquals(120_000L, reached.atEnd(DURATION_MS, DURATION_MS))
    }

    @Test
    fun `a position read just before the seek does not count as reaching it`() {
        reached.onReached(540_000L)
        reached.onSeek(120_000L)
        reached.onReached(540_100L)

        assertEquals(120_000L, reached.atEnd(DURATION_MS, DURATION_MS))
    }

    @Test
    fun `a seek that played is over`() {
        reached.onReached(120_000L)
        reached.onSeek(580_000L)
        // The keyframe before the target.
        reached.onReached(576_000L)
        reached.onReached(599_800L)

        assertEquals(DURATION_MS, reached.atEnd(DURATION_MS, DURATION_MS))
    }

    @Test
    fun `a seek target is not kept before it shows`() {
        reached.onReached(120_000L)
        reached.onSeek(570_000L)
        assertEquals(120_000L, reached.beforeArrivalMs)

        reached.onReached(570_100L)
        assertEquals(570_100L, reached.beforeArrivalMs)

        reached.onSeek(60_000L)
        assertEquals(60_000L, reached.beforeArrivalMs)
    }

    @Test
    fun `an early end that mpv reports where it happened is kept`() {
        reached.onReached(209_500L)

        assertEquals(209_920L, reached.atEnd(209_920L, DURATION_MS))
    }

    @Test
    fun `a load that never played stays at its start`() {
        reached.onLoad(300_000L)
        assertEquals(300_000L, reached.atEnd(DURATION_MS, DURATION_MS))

        reached.onLoad(0L)
        reached.onSeek(200_000L)
        assertEquals(200_000L, reached.atEnd(DURATION_MS, DURATION_MS))
        assertFalse(reached.hasRendered)

        reached.onReached(200_100L)
        assertTrue(reached.hasRendered)
    }

    private companion object {
        const val DURATION_MS = 600_000L
    }
}
