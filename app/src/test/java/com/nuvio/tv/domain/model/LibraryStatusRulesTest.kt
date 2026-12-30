package com.nuvio.tv.domain.model

import com.nuvio.tv.core.tracking.TrackingListStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryStatusRulesTest {
    @Test
    fun finishedMovieBecomesCompletedAtTheWatchTime() {
        val changes = LibraryStatusRules.changes(
            items = listOf(item("m", "movie", TrackingListStatus.PLAN_TO_WATCH, 10L)),
            progress = emptyList(),
            watched = listOf(watched("m", at = 50L)),
            fullyWatchedSeriesIds = emptySet()
        )

        assertEquals(listOf(LibraryStatusChange("m", "movie", TrackingListStatus.COMPLETED, 50L)), changes)
    }

    @Test
    fun movieThatIsOnlyPlayingStaysPut() {
        val changes = LibraryStatusRules.changes(
            items = listOf(item("m", "movie", TrackingListStatus.PLAN_TO_WATCH, 10L)),
            progress = listOf(progress("m", at = 50L, percent = 40f)),
            watched = emptyList(),
            fullyWatchedSeriesIds = emptySet()
        )

        assertEquals(emptyList<LibraryStatusChange>(), changes)
    }

    @Test
    fun rewatchInProgressDoesNotRecompleteAMovie() {
        val changes = LibraryStatusRules.changes(
            items = listOf(item("m", "movie", TrackingListStatus.DROPPED, 10L)),
            progress = listOf(progress("m", at = 80L, percent = 30f)),
            watched = listOf(watched("m", at = 50L)),
            fullyWatchedSeriesIds = emptySet()
        )

        assertEquals(emptyList<LibraryStatusChange>(), changes)
    }

    @Test
    fun playingASeriesMovesItToWatchingFromAnyOtherStatus() {
        val statuses = listOf(
            TrackingListStatus.PLAN_TO_WATCH,
            TrackingListStatus.ON_HOLD,
            TrackingListStatus.DROPPED,
            TrackingListStatus.COMPLETED
        )
        statuses.forEach { status ->
            val changes = LibraryStatusRules.changes(
                items = listOf(item("s", "series", status, 10L)),
                progress = listOf(progress("s", at = 60L, percent = 20f, season = 2, episode = 1)),
                watched = emptyList(),
                fullyWatchedSeriesIds = emptySet()
            )

            assertEquals(listOf(LibraryStatusChange("s", "series", TrackingListStatus.WATCHING, 60L)), changes)
        }
    }

    @Test
    fun fullyWatchedSeriesBecomesCompleted() {
        val changes = LibraryStatusRules.changes(
            items = listOf(item("s", "anime", TrackingListStatus.WATCHING, 10L)),
            progress = emptyList(),
            watched = listOf(watched("s", at = 70L, season = 1, episode = 12)),
            fullyWatchedSeriesIds = setOf("s")
        )

        assertEquals(listOf(LibraryStatusChange("s", "anime", TrackingListStatus.COMPLETED, 70L)), changes)
    }

    @Test
    fun statusPickedAfterTheLastWatchIsKept() {
        val changes = LibraryStatusRules.changes(
            items = listOf(
                item("s", "series", TrackingListStatus.ON_HOLD, 90L),
                item("m", "movie", TrackingListStatus.PLAN_TO_WATCH, 90L)
            ),
            progress = listOf(progress("s", at = 60L, percent = 20f, season = 1, episode = 3)),
            watched = listOf(watched("m", at = 50L)),
            fullyWatchedSeriesIds = emptySet()
        )

        assertEquals(emptyList<LibraryStatusChange>(), changes)
    }

    @Test
    fun automaticWatchingIsUpgradedOnceTheSeriesIsKnownToBeDone() {
        val automatic = item("s", "series", TrackingListStatus.WATCHING, 70L)
        val manual = item("t", "series", TrackingListStatus.WATCHING, 71L)

        val changes = LibraryStatusRules.changes(
            items = listOf(automatic, manual),
            progress = emptyList(),
            watched = listOf(watched("s", at = 70L, season = 1, episode = 8), watched("t", at = 70L, season = 1, episode = 8)),
            fullyWatchedSeriesIds = setOf("s", "t")
        )

        assertEquals(listOf(LibraryStatusChange("s", "series", TrackingListStatus.COMPLETED, 71L)), changes)
    }

    @Test
    fun itemsWithoutHistoryOrOfOtherTypesAreIgnored() {
        val changes = LibraryStatusRules.changes(
            items = listOf(
                item("quiet", "series", TrackingListStatus.PLAN_TO_WATCH, 0L),
                item("channel", "youtube", TrackingListStatus.PLAN_TO_WATCH, 0L)
            ),
            progress = listOf(progress("channel", at = 60L, percent = 20f)),
            watched = listOf(watched("channel", at = 60L)),
            fullyWatchedSeriesIds = emptySet()
        )

        assertEquals(emptyList<LibraryStatusChange>(), changes)
    }

    @Test
    fun itemsWithoutAStoredStatusAreTreatedAsPlanToWatch() {
        val changes = LibraryStatusRules.changes(
            items = listOf(item("m", "movie", null, 0L), item("n", "movie", null, 0L)),
            progress = emptyList(),
            watched = listOf(watched("m", at = 5L)),
            fullyWatchedSeriesIds = emptySet()
        )

        assertEquals(listOf(LibraryStatusChange("m", "movie", TrackingListStatus.COMPLETED, 5L)), changes)
    }

    @Test
    fun newItemWithoutHistoryStartsAsPlanToWatch() {
        val status = LibraryStatusRules.initialStatus(
            item = item("m", "movie", null, 0L),
            progress = emptyList(),
            watched = emptyList(),
            fullyWatchedSeriesIds = emptySet()
        )

        assertEquals(TrackingListStatus.PLAN_TO_WATCH, status)
    }

    @Test
    fun newItemTakesItsStatusFromWatchHistory() {
        val progress = listOf(
            progress("started", at = 40L, percent = 50f, season = 1, episode = 2),
            progress("playing", at = 30L, percent = 40f)
        )
        val watched = listOf(
            watched("seen", at = 30L),
            watched("finished", at = 20L, season = 1, episode = 1)
        )
        fun initial(id: String, type: String) = LibraryStatusRules.initialStatus(
            item = item(id, type, null, 0L),
            progress = progress,
            watched = watched,
            fullyWatchedSeriesIds = setOf("finished")
        )

        assertEquals(TrackingListStatus.COMPLETED, initial("seen", "movie"))
        assertEquals(TrackingListStatus.PLAN_TO_WATCH, initial("playing", "movie"))
        assertEquals(TrackingListStatus.WATCHING, initial("started", "series"))
        assertEquals(TrackingListStatus.COMPLETED, initial("finished", "series"))
    }

    @Test
    fun initialStatusIgnoresTheCurrentStatus() {
        val status = LibraryStatusRules.initialStatus(
            item = item("s", "series", TrackingListStatus.WATCHING, 999L),
            progress = listOf(progress("s", at = 40L, percent = 50f, season = 1, episode = 1)),
            watched = emptyList(),
            fullyWatchedSeriesIds = emptySet()
        )

        assertEquals(TrackingListStatus.WATCHING, status)
    }

    private fun item(id: String, type: String, status: TrackingListStatus?, statusUpdatedAt: Long) = SavedLibraryItem(
        id = id,
        type = type,
        name = id,
        poster = null,
        posterShape = PosterShape.POSTER,
        background = null,
        description = null,
        releaseInfo = null,
        imdbRating = null,
        genres = emptyList(),
        addonBaseUrl = null,
        status = status,
        statusUpdatedAt = statusUpdatedAt
    )

    private fun watched(id: String, at: Long, season: Int? = null, episode: Int? = null) = WatchedItem(
        contentId = id,
        contentType = if (season == null) "movie" else "series",
        title = id,
        season = season,
        episode = episode,
        watchedAt = at
    )

    private fun progress(id: String, at: Long, percent: Float, season: Int? = null, episode: Int? = null) = WatchProgress(
        contentId = id,
        contentType = if (season == null) "movie" else "series",
        name = id,
        poster = null,
        backdrop = null,
        logo = null,
        videoId = id,
        season = season,
        episode = episode,
        episodeTitle = null,
        position = (percent * 10).toLong(),
        duration = 1_000L,
        lastWatched = at
    )
}
