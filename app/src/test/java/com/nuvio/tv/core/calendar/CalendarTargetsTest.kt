package com.nuvio.tv.core.calendar

import com.nuvio.tv.domain.model.LibraryEntry
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.model.WatchedItem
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
    fun `finished episodes count as recently watched`() {
        val targets = calendarTargets(
            library = listOf(libraryEntry("tt-library", listedAt = 50)),
            progress = listOf(progress("tt-paused", lastWatched = now - 3 * day)),
            nowMs = now,
            watched = listOf(
                watchedItem("tt-finished", watchedAt = now - day),
                watchedItem("tt-long-ago", watchedAt = now - 200 * day),
                watchedItem("tt-movie", watchedAt = now - day, type = "movie")
            )
        )

        assertEquals(listOf("tt-finished", "tt-paused", "tt-library"), targets.map { it.contentId })
    }

    @Test
    fun `simkl library statuses order the library and leave out paused and dropped series`() {
        val targets = calendarTargets(
            library = listOf(
                libraryEntry("tt-completed", listedAt = 60, status = "simkl:status:completed"),
                libraryEntry("tt-plan", listedAt = 50, status = "simkl:status:plantowatch"),
                libraryEntry("tt-hold", listedAt = 40, status = "simkl:status:hold"),
                libraryEntry("tt-dropped", listedAt = 30, status = "simkl:status:dropped"),
                libraryEntry("tt-watching", listedAt = 10, status = "simkl:status:watching"),
                libraryEntry("tt-plain", listedAt = 20)
            ),
            progress = listOf(progress("tt-dropped", lastWatched = now - day)),
            nowMs = now
        )

        assertEquals(listOf("tt-watching", "tt-plain", "tt-plan", "tt-completed"), targets.map { it.contentId })
    }

    @Test
    fun `nuvio library paused and dropped series are left out`() {
        val targets = calendarTargets(
            library = listOf(
                libraryEntry("tt-hold", listedAt = 40, status = "local:status:hold"),
                libraryEntry("tt-dropped", listedAt = 30, status = "local:status:dropped"),
                libraryEntry("tt-watching", listedAt = 20, status = "local:status:watching"),
                libraryEntry("tt-plan", listedAt = 10, status = "local:status:plantowatch")
            ),
            progress = listOf(progress("tt-dropped", lastWatched = now - day)),
            nowMs = now
        )

        assertEquals(listOf("tt-watching", "tt-plan"), targets.map { it.contentId })
    }

    @Test
    fun `completed simkl series come after the watch history`() {
        val targets = calendarTargets(
            library = listOf(
                libraryEntry("tt-completed", listedAt = 30, status = "simkl:status:completed"),
                libraryEntry("tt-watching", listedAt = 10, status = "simkl:status:watching")
            ),
            progress = emptyList(),
            nowMs = now,
            seeds = listOf(progress("tt-history", lastWatched = now - 200 * day))
        )

        assertEquals(listOf("tt-watching", "tt-history", "tt-completed"), targets.map { it.contentId })
    }

    @Test
    fun `read only mdblist lists do not make a series followed`() {
        val targets = calendarTargets(
            library = listOf(
                libraryEntry("tt-dynamic", listedAt = 50, status = "mdblist:dynamic:1"),
                libraryEntry("tt-external", listedAt = 40, status = "mdblist:external:2"),
                libraryEntry("tt-liked", listedAt = 30, status = "mdblist:liked:3"),
                libraryEntry("tt-watchlist", listedAt = 20, status = "mdblist:watchlist"),
                libraryEntry("tt-own-list", listedAt = 10, status = "mdblist:list:4")
            ),
            progress = emptyList(),
            nowMs = now
        )

        assertEquals(listOf("tt-watchlist", "tt-own-list"), targets.map { it.contentId })
    }

    @Test
    fun `personal lists only count as followed while they are included`() {
        fun followed(vararg keys: String) = libraryEntry("tt-show").copy(listKeys = keys.toSet()).let { entry ->
            entry.isFollowedList() to entry.isFollowedList(includePersonalLists = false)
        }

        assertEquals(true to false, followed("personal:12"))
        assertEquals(true to false, followed("mdblist:list:4"))
        assertEquals(true to false, followed("mdblist:list:4", "mdblist:dynamic:1"))
        assertEquals(true to true, followed("personal:12", "watchlist"))
        assertEquals(true to true, followed("mdblist:list:4", "mdblist:watchlist"))
        assertEquals(true to true, followed("simkl:status:watching"))
        assertEquals(true to true, followed("local:all", "local:status:watching"))
        assertEquals(true to true, followed())
        assertEquals(false to false, followed("mdblist:liked:3"))
    }

    @Test
    fun `older watch history fills the remaining places after the library`() {
        val targets = calendarTargets(
            library = listOf(libraryEntry("tt-library", listedAt = 10)),
            progress = emptyList(),
            nowMs = now,
            isDropped = { it == "tt-dropped" },
            seeds = listOf(
                progress("tt-old", lastWatched = now - 300 * day),
                progress("tt-between-seasons", lastWatched = now - 120 * day),
                progress("tt-dropped", lastWatched = now - 100 * day),
                progress("tt-library", lastWatched = now - 200 * day)
            )
        )

        assertEquals(listOf("tt-library", "tt-between-seasons", "tt-old"), targets.map { it.contentId })
    }

    @Test
    fun `series past the limit stay followed while a new episode is announced`() {
        val targets = calendarTargets(
            library = listOf(libraryEntry("tt-library", listedAt = 10)),
            progress = emptyList(),
            nowMs = now,
            seeds = listOf(
                progress("tt-recent-history", lastWatched = now - 100 * day),
                progress("tt-returning", lastWatched = now - 200 * day),
                progress("tt-ended", lastWatched = now - 300 * day)
            ),
            siblings = mapOf("tt-returning" to setOf("tmdb:5")),
            upcomingIds = setOf("tmdb:5"),
            limit = 2
        )

        assertEquals(listOf("tt-library", "tt-recent-history", "tt-returning"), targets.map { it.contentId })
    }

    @Test
    fun `a series under another id is followed once`() {
        val targets = calendarTargets(
            library = listOf(libraryEntry("tt-show", listedAt = 10)),
            progress = listOf(progress("kitsu:7", lastWatched = now - day)),
            nowMs = now,
            seeds = listOf(progress("tmdb:9", lastWatched = now - 200 * day)),
            siblings = mapOf(
                "kitsu:7" to setOf("tt-show", "tmdb:9"),
                "tt-show" to setOf("kitsu:7", "tmdb:9"),
                "tmdb:9" to setOf("tt-show", "kitsu:7")
            )
        )

        assertEquals(listOf("kitsu:7"), targets.map { it.contentId })
    }

    @Test
    fun `seasons sharing an ambiguous id stay separate targets`() {
        val targets = calendarTargets(
            library = listOf(libraryEntry("tmdb:1", listedAt = 20), libraryEntry("tmdb:2", listedAt = 10)),
            progress = emptyList(),
            nowMs = now,
            siblings = mapOf(
                "tt-anthology" to setOf("__ambiguous__"),
                "tmdb:1" to setOf("tt-anthology", "trakt:1"),
                "tmdb:2" to setOf("tt-anthology", "trakt:2")
            )
        )

        assertEquals(listOf("tmdb:1", "tmdb:2"), targets.map { it.contentId })
    }

    @Test
    fun `valid sibling ids skip the ambiguous marker and ambiguous siblings`() {
        val siblings = mapOf(
            "tt-anthology" to setOf("__ambiguous__"),
            "tmdb:1" to setOf("tt-anthology", "trakt:1")
        )

        assertEquals(setOf("tt-anthology"), siblings.validSiblingIds("tt-anthology"))
        assertEquals(setOf("tmdb:1", "trakt:1"), siblings.validSiblingIds("tmdb:1"))
        assertEquals(setOf("tt-other"), siblings.validSiblingIds("tt-other"))
    }

    @Test
    fun `the series id is read from known video id namespaces`() {
        assertEquals("tt7441658", videoSeriesId("tt7441658:1:2"))
        assertEquals("kitsu:13209", videoSeriesId("kitsu:13209:42"))
        assertEquals("mal:63292", videoSeriesId("mal:63292:1"))
        assertEquals(null, videoSeriesId("tt7441658"))
        assertEquals(null, videoSeriesId("custom:abc:1"))
        assertEquals(null, videoSeriesId("kitsu::1"))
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

    private fun watchedItem(id: String, watchedAt: Long, type: String = "series") = WatchedItem(
        contentId = id,
        contentType = type,
        title = id,
        season = 1,
        episode = 1,
        watchedAt = watchedAt
    )

    private fun libraryEntry(
        id: String,
        type: String = "series",
        listedAt: Long = 0L,
        status: String? = null
    ) = LibraryEntry(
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
        listKeys = setOfNotNull(status),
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
