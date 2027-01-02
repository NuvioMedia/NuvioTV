package com.nuvio.tv.core.calendar

import com.nuvio.tv.data.local.CalendarSnapshot
import com.nuvio.tv.data.remote.api.TmdbMovieReleaseDateCountry
import com.nuvio.tv.data.remote.api.TmdbMovieReleaseDateItem
import com.nuvio.tv.domain.model.EpisodeSchedule
import com.nuvio.tv.domain.model.EpisodeScheduleResult
import com.nuvio.tv.domain.model.LibraryEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.util.Locale

class CalendarMoviesTest {

    @Test
    fun `only unwatched recent movies from followed lists are candidates`() {
        val candidates = calendarMovieCandidates(
            library = listOf(
                libraryEntry("tt-new", releaseInfo = "2026"),
                libraryEntry("tt-unknown-year"),
                libraryEntry("tt-last-year", releaseInfo = "2025"),
                libraryEntry("tt-old", releaseInfo = "2019"),
                libraryEntry("tt-watched"),
                libraryEntry("tt-in-progress"),
                libraryEntry("tt-dropped", listKeys = setOf("local:all", "local:status:dropped")),
                libraryEntry("tt-dynamic-list", listKeys = setOf("mdblist:dynamic:1")),
                libraryEntry("tt-series", type = "series"),
                libraryEntry("srv1:connection:item")
            ),
            watchedIds = setOf("tt-watched"),
            progressIds = setOf("tt-in-progress"),
            currentYear = 2026
        )

        assertEquals(listOf("tt-new", "tt-unknown-year", "tt-last-year"), candidates.map { it.contentId })
        assertTrue(candidates.all { it.isMovie })
    }

    @Test
    fun `the newest library additions win when there are more movies than the limit`() {
        val candidates = calendarMovieCandidates(
            library = listOf(
                libraryEntry("tt-first", listedAt = 10),
                libraryEntry("tt-third", listedAt = 30),
                libraryEntry("tt-second", listedAt = 20)
            ),
            watchedIds = emptySet(),
            progressIds = emptySet(),
            currentYear = 2026,
            limit = 2
        )

        assertEquals(listOf("tt-third", "tt-second"), candidates.map { it.contentId })
    }

    @Test
    fun `the digital release of the preferred region wins over earlier ones elsewhere`() {
        val date = pickDigitalReleaseDate(
            countries = listOf(
                country("FR", digital("2027-01-05T00:00:00.000Z")),
                country("HR", theatrical("2026-11-20T00:00:00.000Z"), digital("2027-02-10T00:00:00.000Z")),
                country("US", digital("2027-01-20T00:00:00.000Z"))
            ),
            preferredRegions = listOf("HR", "US")
        )

        assertEquals(LocalDate.of(2027, 2, 10), date)
    }

    @Test
    fun `a region with only a theatrical release falls back to the next preferred region`() {
        val date = pickDigitalReleaseDate(
            countries = listOf(
                country("HR", theatrical("2026-11-20T00:00:00.000Z")),
                country("US", digital("2027-01-20T00:00:00.000Z"), digital("2027-01-14T00:00:00.000Z"))
            ),
            preferredRegions = listOf("HR", "US")
        )

        assertEquals(LocalDate.of(2027, 1, 14), date)
    }

    @Test
    fun `without a preferred region the earliest digital release anywhere is used`() {
        val date = pickDigitalReleaseDate(
            countries = listOf(
                country("DE", digital("2027-03-01T00:00:00.000Z")),
                country("JP", digital("2027-02-01T00:00:00.000Z"))
            ),
            preferredRegions = listOf("HR", "US")
        )

        assertEquals(LocalDate.of(2027, 2, 1), date)
    }

    @Test
    fun `a movie with no digital release has no date`() {
        val date = pickDigitalReleaseDate(
            countries = listOf(country("US", theatrical("2026-12-18T00:00:00.000Z"))),
            preferredRegions = listOf("US")
        )

        assertNull(date)
    }

    @Test
    fun `regions come from the device locale with the US as fallback`() {
        assertEquals(listOf("HR", "US"), calendarMovieRegions(Locale.forLanguageTag("hr-HR")))
        assertEquals(listOf("US"), calendarMovieRegions(Locale.forLanguageTag("en-US")))
        assertEquals(listOf("US"), calendarMovieRegions(Locale.forLanguageTag("en")))
    }

    @Test
    fun `movie results are stored but not queued for sync`() {
        val now = Instant.parse("2026-12-20T12:00:00Z").toEpochMilli()
        val movie = CalendarTarget("tt-movie", "movie", "Movie", null, null, null)
        val series = CalendarTarget("tt-series", "series", "Series", null, null, null)
        val schedule = EpisodeScheduleResult.Found(
            EpisodeSchedule(
                name = null,
                poster = null,
                background = null,
                logo = null,
                episodes = listOf(digitalReleaseEntry("tt-movie", LocalDate.of(2027, 1, 14)))
            )
        )

        val snapshot = CalendarSnapshot().withResults(
            listOf(movie to schedule, series to EpisodeScheduleResult.Missing),
            now
        )

        assertEquals(setOf("tt-series"), snapshot.pending)
        val stored = snapshot.series.single { it.contentId == "tt-movie" }
        assertEquals("Movie", stored.name)
        assertEquals("2027-01-14", stored.episodes.single().released)
    }

    private fun country(region: String, vararg dates: TmdbMovieReleaseDateItem) =
        TmdbMovieReleaseDateCountry(iso31661 = region, releaseDates = dates.toList())

    private fun digital(date: String) = TmdbMovieReleaseDateItem(releaseDate = date, type = TMDB_RELEASE_TYPE_DIGITAL)

    private fun theatrical(date: String) = TmdbMovieReleaseDateItem(releaseDate = date, type = 3)

    private fun libraryEntry(
        id: String,
        type: String = "movie",
        releaseInfo: String? = null,
        listKeys: Set<String> = emptySet(),
        listedAt: Long = 0L
    ) = LibraryEntry(
        id = id,
        type = type,
        name = id,
        poster = null,
        background = null,
        logo = null,
        description = null,
        releaseInfo = releaseInfo,
        imdbRating = null,
        genres = emptyList(),
        addonBaseUrl = null,
        listKeys = listKeys,
        listedAt = listedAt
    )
}
