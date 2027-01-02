package com.nuvio.tv.core.calendar

import com.nuvio.tv.domain.model.CalendarEpisode
import com.nuvio.tv.domain.model.CalendarSeries
import com.nuvio.tv.domain.model.LibraryEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class CalendarPremieresTest {

    private val now = Instant.parse("2026-12-02T12:00:00Z").toEpochMilli()
    private val day = 24 * 3_600_000L

    @Test
    fun `only never watched recent series from the library are candidates`() {
        val candidates = calendarPremiereCandidates(
            library = listOf(
                libraryEntry("tt-new"),
                libraryEntry("tt-announced", releaseInfo = "2027"),
                libraryEntry("tt-last-year", releaseInfo = "2025-"),
                libraryEntry("tt-old", releaseInfo = "2019-2023"),
                libraryEntry("tt-in-progress"),
                libraryEntry("tt-watched-sibling"),
                libraryEntry("tt-dropped"),
                libraryEntry("tt-simkl-dropped", listKeys = setOf("simkl:status:dropped")),
                libraryEntry("tt-nuvio-dropped", listKeys = setOf("local:all", "local:status:dropped")),
                libraryEntry("tt-dynamic-list", listKeys = setOf("mdblist:dynamic:1")),
                libraryEntry("tt-movie", type = "movie"),
                libraryEntry("srv1:connection:item")
            ),
            progressContentIds = setOf("tt-in-progress"),
            progressSeriesIds = emptySet(),
            watchedEpisodes = mapOf("tmdb:7" to setOf(1 to 1)),
            siblings = mapOf("tt-watched-sibling" to setOf("tmdb:7")),
            isDropped = { it == "tt-dropped" },
            currentYear = 2026
        )

        assertEquals(listOf("tt-new", "tt-announced", "tt-last-year"), candidates.map { it.contentId })
    }

    @Test
    fun `the newest library additions win when there are more candidates than the limit`() {
        val candidates = calendarPremiereCandidates(
            library = listOf(
                libraryEntry("tt-first", listedAt = 10),
                libraryEntry("tt-third", listedAt = 30),
                libraryEntry("tt-second", listedAt = 20)
            ),
            progressContentIds = emptySet(),
            progressSeriesIds = emptySet(),
            watchedEpisodes = emptyMap(),
            siblings = emptyMap(),
            isDropped = { false },
            currentYear = 2026,
            limit = 2
        )

        assertEquals(listOf("tt-third", "tt-second"), candidates.map { it.contentId })
    }

    @Test
    fun `a series watched under a video id of another namespace is not a candidate`() {
        val candidates = calendarPremiereCandidates(
            library = listOf(libraryEntry("kitsu:13209"), libraryEntry("kitsu:500")),
            progressContentIds = setOf("tt7441658"),
            progressSeriesIds = setOf("tt7441658", "kitsu:13209"),
            watchedEpisodes = emptyMap(),
            siblings = emptyMap(),
            isDropped = { false },
            currentYear = 2026
        )

        assertEquals(listOf("kitsu:500"), candidates.map { it.contentId })
    }

    @Test
    fun `progress under an ambiguous id does not hide other seasons`() {
        val candidates = calendarPremiereCandidates(
            library = listOf(libraryEntry("tmdb:2")),
            progressContentIds = setOf("tt-anthology"),
            progressSeriesIds = emptySet(),
            watchedEpisodes = emptyMap(),
            siblings = mapOf(
                "tt-anthology" to setOf("__ambiguous__"),
                "tmdb:2" to setOf("tt-anthology", "trakt:2")
            ),
            isDropped = { false },
            currentYear = 2026
        )

        assertEquals(listOf("tmdb:2"), candidates.map { it.contentId })
    }

    @Test
    fun `release start year is read from the first year in the release info`() {
        assertEquals(2019, releaseStartYear("2019-2023"))
        assertEquals(2026, releaseStartYear("2026"))
        assertNull(releaseStartYear(null))
        assertNull(releaseStartYear("TBA"))
    }

    @Test
    fun `a series is checked until its premiere is older than the window`() {
        assertTrue(needsPremiereCheck(null, now))
        assertTrue(needsPremiereCheck(series(emptyList()), now))
        assertTrue(needsPremiereCheck(series(listOf(episode(1, 1, "2026-12-09"))), now))
        assertTrue(needsPremiereCheck(series(listOf(episode(1, 1, "2026-11-28"))), now))
        assertFalse(needsPremiereCheck(series(listOf(episode(1, 1, "2026-11-20"))), now))
        assertFalse(needsPremiereCheck(series(listOf(episode(1, 8, "2026-11-30"))), now))
    }

    private fun libraryEntry(
        id: String,
        type: String = "series",
        releaseInfo: String? = null,
        listedAt: Long = 0L,
        listKeys: Set<String> = emptySet()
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

    private fun series(episodes: List<CalendarEpisode>) = CalendarSeries(
        contentId = "tt-show",
        contentType = "series",
        name = "Show",
        episodes = episodes,
        fetchedAt = now - day,
        nextRefreshAt = now + day
    )

    private fun episode(season: Int, number: Int, released: String) = CalendarEpisode(
        videoId = "tt-show:$season:$number",
        season = season,
        episode = number,
        title = null,
        released = released
    )
}
