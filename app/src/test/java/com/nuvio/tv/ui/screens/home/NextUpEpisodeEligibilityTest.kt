package com.nuvio.tv.ui.screens.home

import com.nuvio.tv.domain.model.WatchProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

class NextUpEpisodeEligibilityTest {

    private val brussels = ZoneId.of("Europe/Brussels")
    private val before = Clock.fixed(Instant.parse("2026-12-20T23:30:00Z"), brussels) // 00:30 local
    private val airtime = Clock.fixed(Instant.parse("2026-12-21T01:00:00Z"), brussels) // 02:00 local
    private val seed = WatchProgress(
        "tt1", "series", "Show", null, null, null, "tt1:1:1", 1, 1, null, 100, 100, 1
    )
    private val watched = CwVideoSummary("tt1:1:1", null, "2026-12-14", null, 1, 1, null)

    private fun metadata(next: CwVideoSummary) = CwMetaSummary(
        "tt1", "Show", null, null, null, null, emptyList(), null, null, null, null,
        listOf(watched, next)
    )

    private fun nextUp(
        next: CwVideoSummary,
        clock: Clock = before,
        showUnaired: Boolean = false
    ) = resolveNextUpVideoFromMeta(seed, metadata(next), showUnaired, clock)

    @Test
    fun `same season episode waits for its exact airtime when unaired episodes are hidden`() {
        val next = watched.copy(id = "tt1:1:2", episode = 2, released = "2026-12-21T01:00:00Z")

        assertNull(nextUp(next))
        assertEquals(next, nextUp(next, airtime))
        assertEquals(next, nextUp(next, showUnaired = true))
    }

    @Test
    fun `season premiere airing after midnight respects the offset and the unaired setting`() {
        val premiere = watched.copy(id = "tt1:2:1", season = 2, released = "2026-12-20T20:00:00-05:00")

        assertNull(nextUp(premiere))
        assertEquals(premiere, nextUp(premiere, airtime))
        assertEquals(premiere, nextUp(premiere, showUnaired = true))
    }

    @Test
    fun `local airtime uses the viewer zone while a plain date keeps its calendar day`() {
        val next = watched.copy(id = "tt1:1:2", episode = 2, released = "2026-12-21T02:00:00")
        val dated = next.copy(released = "2026-12-21")

        assertNull(nextUp(next))
        assertEquals(next, nextUp(next, airtime))
        assertEquals(dated, nextUp(dated))
    }

    @Test
    fun `upcoming premieres still use a seven day local calendar window`() {
        val premiere = watched.copy(id = "tt1:2:1", season = 2, released = "2026-12-28T22:59:00Z")

        assertEquals(premiere, nextUp(premiere, showUnaired = true))
        assertNull(nextUp(premiere.copy(released = "2026-12-28T23:00:00Z"), showUnaired = true))
    }

    @Test
    fun `hidden premieres are rechecked at airtime even when the addon marks them unavailable`() {
        val premiere = watched.copy(id = "tt1:2:1", season = 2, released = "2026-12-21T01:00:00Z", available = false)
        val evening = Instant.parse("2026-12-20T21:00:00Z")

        assertEquals(airtime.millis(), metadata(premiere).earliestRevalidationMs(evening, showUnairedNextUp = false))
        assertEquals(premiere, nextUp(premiere, airtime))
    }

    @Test
    fun `missing dates still respect the season and availability flag`() {
        val undated = watched.copy(id = "tt1:1:2", episode = 2, released = null)

        assertNull(nextUp(undated))
        assertEquals(undated, nextUp(undated, showUnaired = true))
        assertNull(nextUp(undated.copy(available = false), showUnaired = true))
        assertNull(nextUp(undated.copy(season = 2), showUnaired = true))
    }

    @Test
    fun `a past date is aired`() {
        assertFalse(isNextUpEpisodeUnaired("2026-12-20", before))
    }

    @Test
    fun `an episode airing today is aired`() {
        assertFalse(isNextUpEpisodeUnaired("2026-12-21", before))
    }

    @Test
    fun `a future date is unaired`() {
        assertTrue(isNextUpEpisodeUnaired("2026-12-22", before))
    }

    @Test
    fun `a missing date is unaired rather than aired`() {
        assertTrue(isNextUpEpisodeUnaired(null, before))
    }
}
