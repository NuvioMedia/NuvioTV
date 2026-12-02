package com.nuvio.tv.core.calendar

import com.nuvio.tv.domain.model.LibraryEntry
import com.nuvio.tv.domain.model.WatchProgress
import org.junit.Assert.assertEquals
import org.junit.Test

class CalendarTargetsTest {

    private val now = 1_800_000_000_000L
    private val day = 24 * 3_600_000L

    @Test
    fun `recently watched series come first then library series by recency`() {
        val targets = calendarTargets(
            library = listOf(
                libraryEntry("tt-old", listedAt = 10),
                libraryEntry("tt-new", listedAt = 20),
                libraryEntry("tt-watched", listedAt = 30)
            ),
            progress = listOf(
                progress("tt-watched", lastWatched = now - day),
                progress("tt-progress-only", lastWatched = now - 2 * day)
            ),
            nowMs = now
        )

        assertEquals(listOf("tt-watched", "tt-progress-only", "tt-new", "tt-old"), targets.map { it.contentId })
    }

    @Test
    fun `dropped series are left out from both progress and library`() {
        val targets = calendarTargets(
            library = listOf(
                libraryEntry("tt-kept", listedAt = 10),
                libraryEntry("tt-dropped-library", listedAt = 20)
            ),
            progress = listOf(
                progress("tt-dropped-progress", lastWatched = now - day),
                progress("tt-watching", lastWatched = now - 2 * day)
            ),
            nowMs = now,
            isDropped = { it == "tt-dropped-library" || it == "tt-dropped-progress" }
        )

        assertEquals(listOf("tt-watching", "tt-kept"), targets.map { it.contentId })
    }

    @Test
    fun `movies, media server items, blanks and old progress are ignored`() {
        val targets = calendarTargets(
            library = listOf(
                libraryEntry("tt-movie", type = "movie"),
                libraryEntry("srv1:connection:item"),
                libraryEntry(" "),
                libraryEntry("tt-tv", type = "TV")
            ),
            progress = listOf(
                progress("tt-stale", lastWatched = now - CALENDAR_RECENT_PROGRESS_MS - 1),
                progress("tt-film", lastWatched = now, type = "movie")
            ),
            nowMs = now
        )

        assertEquals(listOf("tt-tv"), targets.map { it.contentId })
    }

    @Test
    fun `episodes of one series collapse into one target`() {
        val targets = calendarTargets(
            library = emptyList(),
            progress = listOf(
                progress("tt1", lastWatched = now - 3 * day, episode = 1),
                progress("tt1", lastWatched = now - day, episode = 2)
            ),
            nowMs = now
        )

        assertEquals(1, targets.size)
    }

    @Test
    fun `targets are capped`() {
        val library = (1..300).map { libraryEntry("tt$it", listedAt = it.toLong()) }

        val targets = calendarTargets(library, emptyList(), now, limit = 5)

        assertEquals(listOf("tt300", "tt299", "tt298", "tt297", "tt296"), targets.map { it.contentId })
    }

    private fun libraryEntry(id: String, type: String = "series", listedAt: Long = 0L) = LibraryEntry(
        id = id,
        type = type,
        name = id,
        poster = null,
        background = null,
        logo = null,
        description = null,
        releaseInfo = null,
        imdbRating = null,
        genres = emptyList(),
        addonBaseUrl = null,
        listedAt = listedAt
    )

    private fun progress(id: String, lastWatched: Long, type: String = "series", episode: Int = 1) = WatchProgress(
        contentId = id,
        contentType = type,
        name = id,
        poster = null,
        backdrop = null,
        logo = null,
        videoId = "$id:1:$episode",
        season = 1,
        episode = episode,
        episodeTitle = null,
        position = 0L,
        duration = 0L,
        lastWatched = lastWatched
    )
}
