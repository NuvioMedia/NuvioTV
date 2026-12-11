package com.nuvio.tv.data.trakt

import org.junit.Assert.assertEquals
import org.junit.Test

class TraktStatsTest {
    @Test
    fun `stats count watched items and play time from the snapshot`() {
        val movie = shawshank.copy(media = shawshank.media.copy(runtimeMinutes = 142), plays = 2)
        val unwatched = shawshank.copy(media = shawshank.media.copy(ids = TraktSyncIds(trakt = 1)), plays = 0)
        val show = truthBeTold.copy(media = truthBeTold.media.copy(runtimeMinutes = 50))
        val empty = traktShow("tt1", 1, 2, "Empty", episodes = listOf(watchedEpisode(1, 1, "2026-01-01T00:00:00Z", plays = 0)))
        val snapshot = TraktSyncSnapshot(
            schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION,
            isInitialized = true,
            watchedMovies = listOf(movie, unwatched),
            watchedShows = listOf(show, empty)
        )

        val stats = snapshot.toStats()

        val episodes = truthBeTold.episodes.size
        assertEquals(1, stats.moviesWatched)
        assertEquals(1, stats.showsWatched)
        assertEquals(episodes, stats.episodesWatched)
        assertEquals(((142 * 2) + 50 * truthBeTold.episodes.sumOf { it.plays }) / 60, stats.totalWatchedHours)
    }
}
