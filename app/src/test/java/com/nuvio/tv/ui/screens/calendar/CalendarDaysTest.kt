package com.nuvio.tv.ui.screens.calendar

import com.nuvio.tv.domain.model.CalendarEpisode
import com.nuvio.tv.domain.model.CalendarSeries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class CalendarDaysTest {

    private val now = Instant.parse("2026-11-30T12:00:00Z").toEpochMilli()
    private val utc = ZoneId.of("UTC")
    private val today = LocalDate.of(2026, 11, 30)
    private val format: (LocalDate) -> String = { it.toString() }

    @Test
    fun `episodes are grouped by local day and sorted by air time`() {
        val days = buildCalendarDays(
            series = listOf(
                series("tt-b", "Bravo", episode(1, "2026-12-01T20:00:00Z"), episode(2, "2026-12-02T20:00:00Z")),
                series("tt-a", "Alpha", episode(5, "2026-12-01T18:00:00Z"))
            ),
            nowMs = now,
            zone = utc,
            today = today,
            formatAirDate = format
        )

        assertEquals(listOf(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 2)), days.map { it.date })
        assertEquals(listOf("Alpha", "Bravo"), days[0].items.map { it.info.name })
    }

    @Test
    fun `timestamps land on the viewer's local date`() {
        val tokyo = ZoneId.of("Asia/Tokyo")
        val days = buildCalendarDays(
            series = listOf(series("tt1", "Show", episode(1, "2026-12-01T20:00:00Z"))),
            nowMs = now,
            zone = tokyo,
            today = today,
            formatAirDate = format
        )

        assertEquals(LocalDate.of(2026, 12, 2), days.single().date)
    }

    @Test
    fun `date only releases keep their calendar date`() {
        val days = buildCalendarDays(
            series = listOf(series("tt1", "Show", episode(1, "2026-12-03"))),
            nowMs = now,
            zone = ZoneId.of("America/Los_Angeles"),
            today = today,
            formatAirDate = format
        )

        assertEquals(LocalDate.of(2026, 12, 3), days.single().date)
    }

    @Test
    fun `offset and zoneless timestamps keep the shared parser rules`() {
        val days = buildCalendarDays(
            series = listOf(
                series(
                    "tt1",
                    "Show",
                    episode(1, "2026-12-01T23:30:00-05:00"),
                    episode(2, "2026-12-05T20:00:00"),
                    episode(3, "Premieres 2026-12-08")
                )
            ),
            nowMs = now,
            zone = ZoneId.of("America/New_York"),
            today = today,
            formatAirDate = format
        )

        assertEquals(
            listOf(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 5), LocalDate.of(2026, 12, 8)),
            days.map { it.date }
        )
    }

    @Test
    fun `days outside the visible window are left out`() {
        val days = buildCalendarDays(
            series = listOf(
                series(
                    "tt1",
                    "Show",
                    episode(1, "2026-11-22T12:00:00Z"),
                    episode(2, "2026-11-23T12:00:00Z"),
                    episode(3, "2027-03-30T12:00:00Z"),
                    episode(4, "2027-03-31T12:00:00Z")
                )
            ),
            nowMs = now,
            zone = utc,
            today = today,
            formatAirDate = format
        )

        assertEquals(listOf(2, 3), days.flatMap { it.items }.map { it.info.episode })
    }

    @Test
    fun `aired episodes carry no air date label`() {
        val days = buildCalendarDays(
            series = listOf(series("tt1", "Show", episode(1, "2026-11-29T12:00:00Z"), episode(2, "2026-12-10T12:00:00Z"))),
            nowMs = now,
            zone = utc,
            today = today,
            formatAirDate = format
        )

        val aired = days[0].items.single().info
        val upcoming = days[1].items.single().info
        assertTrue(aired.hasAired)
        assertNull(aired.airDateLabel)
        assertFalse(upcoming.hasAired)
        assertEquals("2026-12-10", upcoming.airDateLabel)
        assertEquals("tt1:1:2", upcoming.videoId)
        assertEquals(Instant.parse("2026-12-10T12:00:00Z").toEpochMilli(), upcoming.releaseTimestamp)
    }

    @Test
    fun `focus goes to today or the next day with episodes`() {
        val days = listOf(
            CalendarDay(LocalDate.of(2026, 11, 28), emptyList()),
            CalendarDay(LocalDate.of(2026, 12, 2), emptyList())
        )

        assertEquals(1, calendarFocusDayIndex(days, today))
        assertEquals(1, calendarFocusDayIndex(days, LocalDate.of(2026, 12, 9)))
        assertEquals(0, calendarFocusDayIndex(emptyList(), today))
    }

    private fun episode(number: Int, released: String) =
        CalendarEpisode(videoId = "tt1:1:$number", season = 1, episode = number, released = released)

    private fun series(id: String, name: String, vararg episodes: CalendarEpisode) = CalendarSeries(
        contentId = id,
        contentType = "series",
        name = name,
        episodes = episodes.toList(),
        fetchedAt = now,
        nextRefreshAt = now
    )
}
