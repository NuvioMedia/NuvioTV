package com.nuvio.tv.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MpvReachedPositionTest {
    private val reached = MpvReachedPosition().apply { onLoad(0L) }

    @Test
    fun `a playback that reaches the end keeps the reported position`() {
        reached.onPlaying(599_600L)

        assertEquals(DURATION_MS, reached.atEnd(DURATION_MS, DURATION_MS))
    }

    @Test
    fun `a forward seek that finds no data ends where it last played`() {
        reached.onPlaying(120_000L)
        reached.onSeek(300_000L)

        assertEquals(120_000L, reached.atEnd(DURATION_MS, DURATION_MS))
    }

    @Test
    fun `a backward seek that finds no data ends at its target`() {
        reached.onPlaying(540_000L)
        reached.onSeek(120_000L)

        assertEquals(120_000L, reached.atEnd(DURATION_MS, DURATION_MS))
    }

    @Test
    fun `a position read just before the seek does not count as reaching it`() {
        reached.onPlaying(540_000L)
        reached.onSeek(120_000L)
        reached.onPlaying(540_100L)

        assertEquals(120_000L, reached.atEnd(DURATION_MS, DURATION_MS))
    }

    @Test
    fun `a seek that played is over`() {
        reached.onPlaying(120_000L)
        reached.onSeek(580_000L)
        // The keyframe before the target.
        reached.onPlaying(576_000L)
        reached.onPlaying(599_800L)

        assertEquals(DURATION_MS, reached.atEnd(DURATION_MS, DURATION_MS))
    }

    @Test
    fun `an early end that mpv reports where it happened is kept`() {
        reached.onPlaying(209_500L)

        assertEquals(209_920L, reached.atEnd(209_920L, DURATION_MS))
    }

    @Test
    fun `a load that never played stays at its start`() {
        reached.onLoad(300_000L)
        assertEquals(300_000L, reached.atEnd(DURATION_MS, DURATION_MS))

        reached.onLoad(0L)
        reached.onSeek(200_000L)
        assertEquals(200_000L, reached.atEnd(DURATION_MS, DURATION_MS))
        assertFalse(reached.hasPlayed)

        reached.onPlaying(200_100L)
        assertTrue(reached.hasPlayed)
    }

    private companion object {
        const val DURATION_MS = 600_000L
    }
}
