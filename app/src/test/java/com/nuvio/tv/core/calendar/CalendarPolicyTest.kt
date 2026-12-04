package com.nuvio.tv.core.calendar

import com.nuvio.tv.domain.model.CalendarEpisode
import com.nuvio.tv.domain.model.CalendarSeries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class CalendarPolicyTest {

    private val now = Instant.parse("2026-11-30T12:00:00Z").toEpochMilli()
    private val hour = 3_600_000L
    private val day = 24 * hour

    @Test
    fun `trim keeps the recent window sorted and drops older episodes`() {
        val episodes = listOf(
            episode(3, "2026-12-10T02:00:00Z"),
            episode(1, "2026-09-01T02:00:00Z"),
            episode(2, "2026-11-20T02:00:00Z"),
            episode(4, "not a date")
        )

        val trimmed = trimCalendarEpisodes(episodes, now)

        assertEquals(listOf(2, 3), trimmed.map { it.episode })
    }

    @Test
    fun `trim removes duplicate season and episode numbers`() {
        val trimmed = trimCalendarEpisodes(
            listOf(
                episode(1, "2026-12-02T02:00:00Z", videoId = "late"),
                episode(1, "2026-12-01T02:00:00Z", videoId = "early")
            ),
            now
        )

        assertEquals(listOf("early"), trimmed.map { it.videoId })
    }

    @Test
    fun `trim caps the episode count`() {
        val many = (1..200).map { episode(it, Instant.ofEpochMilli(now + it * hour).toString()) }

        val trimmed = trimCalendarEpisodes(many, now)

        assertEquals(CALENDAR_MAX_EPISODES, trimmed.size)
        assertEquals(1, trimmed.first().episode)
    }

    @Test
    fun `trim keeps episodes from the start of last month`() {
        val trimmed = trimCalendarEpisodes(listOf(episode(1, "2026-10-01T02:00:00Z")), now)

        assertEquals(listOf(1), trimmed.map { it.episode })
    }

    @Test
    fun `trim judges the window edge by the exact instant`() {
        val trimmed = trimCalendarEpisodes(
            listOf(
                episode(1, "2026-09-28T23:00:00Z"),
                episode(2, "2026-09-29T03:00:00-10:00"),
                episode(3, "2026-09-27")
            ),
            now
        )

        assertEquals(listOf(2), trimmed.map { it.episode })
    }

    @Test
    fun `trim splits the cap between aired and upcoming episodes`() {
        val trimmed = trimCalendarEpisodes(aired(80) + upcoming(80, from = 81), now)

        assertEquals((51..110).toList(), trimmed.map { it.episode })
    }

    @Test
    fun `trim gives unused room to the busier side`() {
        val mostlyUpcoming = trimCalendarEpisodes(aired(5) + upcoming(100, from = 6), now)
        val mostlyAired = trimCalendarEpisodes(aired(100) + upcoming(2, from = 101), now)

        assertEquals((1..60).toList(), mostlyUpcoming.map { it.episode })
        assertEquals((43..102).toList(), mostlyAired.map { it.episode })
    }

    @Test
    fun `date only releases are kept`() {
        assertEquals(1, trimCalendarEpisodes(listOf(episode(1, "2026-12-03")), now).size)
    }

    @Test
    fun `next refresh is shortly after the next episode airs`() {
        val airsAt = now + 2 * day
        val next = nextCalendarRefreshAt(listOf(episode(1, Instant.ofEpochMilli(airsAt).toString())), now)

        assertEquals(airsAt + CALENDAR_AFTER_AIR_MS, next)
    }

    @Test
    fun `a far upcoming episode is rechecked within a week`() {
        val next = nextCalendarRefreshAt(listOf(episode(1, "2027-03-01T02:00:00Z")), now)

        assertEquals(now + CALENDAR_MAX_WAIT_MS, next)
    }

    @Test
    fun `a show that just aired with nothing announced is rechecked soon`() {
        val next = nextCalendarRefreshAt(listOf(episode(1, Instant.ofEpochMilli(now - 3 * day).toString())), now)

        assertEquals(now + CALENDAR_AIRING_RECHECK_MS, next)
    }

    @Test
    fun `a show that aired weeks ago is rechecked weekly`() {
        val next = nextCalendarRefreshAt(listOf(episode(1, Instant.ofEpochMilli(now - 30 * day).toString())), now)

        assertEquals(now + CALENDAR_MAX_WAIT_MS, next)
    }

    @Test
    fun `a show with no recent episodes waits longest`() {
        assertEquals(now + CALENDAR_IDLE_RECHECK_MS, nextCalendarRefreshAt(emptyList(), now))
    }

    @Test
    fun `retries back off and cap at a day`() {
        assertEquals(now + 30 * 60_000L, calendarRetryAt(1, now))
        assertEquals(now + 60 * 60_000L, calendarRetryAt(2, now))
        assertEquals(now + 4 * hour, calendarRetryAt(4, now))
        assertEquals(now + day, calendarRetryAt(20, now))
    }

    @Test
    fun `due rules respect refresh time and retry time`() {
        val fresh = series(nextRefreshAt = now + hour)
        val expired = series(nextRefreshAt = now - 1)

        assertTrue(isCalendarDue(null, null, now))
        assertFalse(isCalendarDue(fresh, null, now))
        assertTrue(isCalendarDue(expired, null, now))
        assertFalse(isCalendarDue(expired, now + hour, now))
        assertTrue(isCalendarDue(expired, now - 1, now))
        assertFalse(isCalendarDue(null, now + hour, now))
    }

    @Test
    fun `rows are stale after sixty days without a fetch`() {
        assertTrue(isCalendarStale(series(fetchedAt = now - CALENDAR_STALE_MS - 1), now))
        assertFalse(isCalendarStale(series(fetchedAt = now - day), now))
    }

    private fun episode(number: Int, released: String, videoId: String = "tt1:1:$number") =
        CalendarEpisode(videoId = videoId, season = 1, episode = number, released = released)

    private fun aired(count: Int) = (0 until count).map { index ->
        episode(index + 1, Instant.ofEpochMilli(now - (count - index) * hour).toString())
    }

    private fun upcoming(count: Int, from: Int) = (0 until count).map { index ->
        episode(from + index, Instant.ofEpochMilli(now + (index + 1) * hour).toString())
    }

    private fun series(nextRefreshAt: Long = now, fetchedAt: Long = now) = CalendarSeries(
        contentId = "tt1",
        contentType = "series",
        name = "Show",
        fetchedAt = fetchedAt,
        nextRefreshAt = nextRefreshAt
    )
}
