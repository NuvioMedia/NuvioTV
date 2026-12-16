package com.nuvio.tv.ui.screens.calendar

import com.nuvio.tv.domain.model.CalendarEpisode
import com.nuvio.tv.domain.model.CalendarSeries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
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
            from = today.minusDays(CALENDAR_PAST_DAYS),
            to = today.plusDays(CALENDAR_FUTURE_DAYS),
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
            from = today.minusDays(CALENDAR_PAST_DAYS),
            to = today.plusDays(CALENDAR_FUTURE_DAYS),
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
            from = today.minusDays(CALENDAR_PAST_DAYS),
            to = today.plusDays(CALENDAR_FUTURE_DAYS),
            formatAirDate = format
        )

        assertEquals(LocalDate.of(2026, 12, 3), days.single().date)
    }

    @Test
    fun `utc midnight releases keep their encoded date in pacific time`() {
        val days = buildCalendarDays(
            series = listOf(series("tt1", "Show", episode(1, "2026-12-05T00:00:00.000Z"))),
            nowMs = now,
            zone = ZoneId.of("America/Los_Angeles"),
            from = today.minusDays(CALENDAR_PAST_DAYS),
            to = today.plusDays(CALENDAR_FUTURE_DAYS),
            formatAirDate = format
        )

        val day = days.single()
        assertEquals(LocalDate.of(2026, 12, 5), day.date)
        assertFalse(day.items.single().info.hasAired)
        assertEquals("2026-12-05", day.items.single().info.airDateLabel)
    }

    @Test
    fun `genuine cross midnight timestamps still follow the viewer zone`() {
        val days = buildCalendarDays(
            series = listOf(series("tt1", "Show", episode(1, "2026-12-05T03:00:00Z"))),
            nowMs = now,
            zone = ZoneId.of("America/Los_Angeles"),
            from = today.minusDays(CALENDAR_PAST_DAYS),
            to = today.plusDays(CALENDAR_FUTURE_DAYS),
            formatAirDate = format
        )

        assertEquals(LocalDate.of(2026, 12, 4), days.single().date)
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
            from = today.minusDays(CALENDAR_PAST_DAYS),
            to = today.plusDays(CALENDAR_FUTURE_DAYS),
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
            from = today.minusDays(CALENDAR_PAST_DAYS),
            to = today.plusDays(CALENDAR_FUTURE_DAYS),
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
            from = today.minusDays(CALENDAR_PAST_DAYS),
            to = today.plusDays(CALENDAR_FUTURE_DAYS),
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
    fun `the first episode of a series is a premiere and of a later season a new season`() {
        val days = buildCalendarDays(
            series = listOf(
                series("tt1", "Show", episode(1, "2026-12-01T12:00:00Z"), episode(2, "2026-12-08T12:00:00Z")),
                series(
                    "tt2",
                    "Returning",
                    CalendarEpisode(videoId = "tt2:3:1", season = 3, episode = 1, released = "2026-11-29T12:00:00Z"),
                    CalendarEpisode(videoId = "tt2:4:1", season = 4, episode = 1, released = "2026-12-20T12:00:00Z")
                )
            ),
            nowMs = now,
            zone = utc,
            from = today.minusDays(CALENDAR_PAST_DAYS),
            to = today.plusDays(CALENDAR_FUTURE_DAYS),
            formatAirDate = format
        )
        val byVideo = days.flatMap { it.items }.associateBy { it.info.videoId }

        assertTrue(byVideo.getValue("tt1:1:1").info.isPremiere)
        assertFalse(byVideo.getValue("tt1:1:2").info.isPremiere)
        assertFalse(byVideo.getValue("tt1:1:2").info.isNewSeasonRelease)
        val airedSeason = byVideo.getValue("tt2:3:1").info
        assertTrue(airedSeason.isNewSeasonRelease && airedSeason.isReleaseAlert && !airedSeason.isPremiere)
        val upcomingSeason = byVideo.getValue("tt2:4:1").info
        assertTrue(upcomingSeason.isNewSeasonRelease && !upcomingSeason.isReleaseAlert)
    }

    @Test
    fun `month grid starts on the locale's first weekday and always has six weeks`() {
        val mondayFirst = buildMonthGrid(YearMonth.of(2026, 12), DayOfWeek.MONDAY, today, emptyMap())
        val sundayFirst = buildMonthGrid(YearMonth.of(2026, 12), DayOfWeek.SUNDAY, today, emptyMap())

        assertEquals(CALENDAR_GRID_CELLS, mondayFirst.size)
        assertEquals(LocalDate.of(2026, 11, 30), mondayFirst.first().date)
        assertEquals(LocalDate.of(2027, 1, 10), mondayFirst.last().date)
        assertEquals(LocalDate.of(2026, 11, 29), sundayFirst.first().date)
        assertFalse(mondayFirst.first().inMonth)
        assertTrue(mondayFirst.first().isToday)
        assertEquals(31, mondayFirst.count { it.inMonth })
    }

    @Test
    fun `month grid cells show up to three shows and count the rest`() {
        val date = LocalDate.of(2026, 12, 2)
        val day = buildCalendarDays(
            series = listOf(
                series("tt-a", "A", episode(1, "2026-12-02"), episode(2, "2026-12-02")),
                series("tt-b", "B", episode(1, "2026-12-02")),
                series("tt-c", "C", episode(1, "2026-12-02")),
                series("tt-d", "D", episode(1, "2026-12-02")),
                series("tt-e", "E", episode(1, "2026-12-02"))
            ).map { it.copy(poster = "${it.contentId}.jpg") },
            nowMs = now,
            zone = utc,
            from = today,
            to = today.plusDays(30),
            formatAirDate = format
        ).associateBy { it.date }

        val cell = buildMonthGrid(YearMonth.of(2026, 12), DayOfWeek.MONDAY, today, day).single { it.date == date }

        assertEquals(6, cell.day?.items?.size)
        assertEquals(listOf("tt-a.jpg", "tt-b.jpg", "tt-c.jpg"), cell.artwork)
        assertEquals(2, cell.overflow)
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

    @Test
    fun `the same episode from sibling entries is shown once`() {
        val days = buildCalendarDays(
            series = listOf(
                series("mal:2", "Show", episode(5, "2026-12-01T18:00:00Z")),
                series("mal:1", "Show", episode(5, "2026-12-01T18:00:00Z")),
                series("mal:3", "Other", episode(5, "2026-12-01T18:00:00Z"))
            ),
            nowMs = now,
            zone = utc,
            from = today,
            to = today.plusDays(CALENDAR_FUTURE_DAYS),
            formatAirDate = format
        )

        assertEquals(listOf("mal:3", "mal:2"), days.single().items.map { it.info.contentId })
    }

    @Test
    fun `watched episodes are found through sibling ids`() {
        val days = buildCalendarDays(
            series = listOf(
                series("tt1", "Show", episode(1, "2026-11-25T18:00:00Z"), episode(2, "2026-11-26T18:00:00Z")),
                series("kitsu:9", "Anime", episode(3, "2026-11-27T18:00:00Z"))
            ),
            nowMs = now,
            zone = utc,
            from = today.minusDays(CALENDAR_PAST_DAYS),
            to = today,
            formatAirDate = format
        )

        val watched = calendarWatchedKeys(
            days,
            watchedEpisodes = mapOf("tt1" to setOf(1 to 1), "tt9" to setOf(1 to 3)),
            siblings = mapOf("kitsu:9" to setOf("tt9"))
        )

        assertEquals(setOf("tt1|tt1:1:1", "kitsu:9|tt1:1:3"), watched)
        assertTrue(calendarWatchedKeys(days, emptyMap(), emptyMap()).isEmpty())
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
