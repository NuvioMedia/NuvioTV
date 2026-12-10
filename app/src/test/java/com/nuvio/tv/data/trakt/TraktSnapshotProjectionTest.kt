package com.nuvio.tv.data.trakt

import com.nuvio.tv.domain.model.WatchProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TraktSnapshotProjectionTest {

    @Test
    fun `a playback change projects the same as a full rebuild`() {
        val before = TraktSyncSnapshot(
            schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION,
            isInitialized = true,
            watchedMovies = listOf(shawshank),
            watchedShows = listOf(truthBeTold, sugar),
            playback = listOf(episodePlayback(1, sugar, 1, 8, 30f, "2026-12-08T20:00:00Z"))
        )
        val after = before.copy(
            playback = listOf(
                episodePlayback(1, sugar, 1, 8, 95f, "2026-12-09T20:00:00Z"),
                episodePlayback(2, truthBeTold, 1, 4, 20f, "2026-12-09T21:00:00Z"),
                moviePlayback(3, shawshank, 50f, "2026-12-09T22:00:00Z")
            )
        )

        val updated = TraktSnapshotProjection.create(before).withUpdatedPlayback(after)
        val rebuilt = TraktSnapshotProjection.create(after)

        assertEquals(rebuilt.progress, updated.progress)
        assertEquals(rebuilt.episodeProgress("tt7821582"), updated.episodeProgress("tt7821582"))
        assertEquals(rebuilt.episodeProgress("tt16418808"), updated.episodeProgress("tt16418808"))
        assertEquals(rebuilt.nextUp(true), updated.nextUp(true))
    }

    @Test
    fun `watched episodes are published under every show id`() {
        val projection = TraktSnapshotProjection.create(TraktSyncSnapshot(schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION, isInitialized = true, watchedShows = listOf(truthBeTold)))

        val expected = setOf(1 to 1, 1 to 2, 1 to 3)
        assertEquals(expected, projection.watchedShowEpisodes["tt7821582"])
        assertEquals(expected, projection.watchedShowEpisodes["tmdb:80054"])
        assertEquals(expected, projection.watchedShowEpisodes["trakt:152693"])
        assertEquals(setOf("tmdb:80054", "trakt:152693"), projection.showIdSiblings["tt7821582"])
        assertEquals("truth-be-told-2019", projection.traktPathId("tmdb:80054"))
    }

    @Test
    fun `episodes watched before a reset no longer count`() {
        val rewatch = traktShow(
            imdb = "tt0903747",
            tmdb = 1396,
            trakt = 1388,
            title = "Breaking Bad",
            resetAt = "2026-01-01T00:00:00Z",
            episodes = listOf(
                watchedEpisode(1, 1, "2020-03-01T20:00:00Z"),
                watchedEpisode(1, 2, "2020-03-02T20:00:00Z"),
                watchedEpisode(1, 1, "2026-02-01T20:00:00Z").copy(number = 3)
            )
        )
        val projection = TraktSnapshotProjection.create(TraktSyncSnapshot(schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION, isInitialized = true, watchedShows = listOf(rewatch)))

        assertEquals(setOf(1 to 3), projection.watchedShowEpisodes["tt0903747"])
        assertEquals(setOf(1 to 3), projection.episodeProgress("tt0903747").keys)
        assertEquals(3, projection.nextUp(preferFurthestEpisode = false).single().episode)
    }

    @Test
    fun `a show reset with nothing watched since has no seed`() {
        val reset = traktShow(
            imdb = "tt0903747",
            tmdb = 1396,
            trakt = 1388,
            title = "Breaking Bad",
            resetAt = "2026-01-01T00:00:00Z",
            episodes = listOf(
                watchedEpisode(1, 1, "2020-03-01T20:00:00Z")
            )
        )
        val projection = TraktSnapshotProjection.create(TraktSyncSnapshot(schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION, isInitialized = true, watchedShows = listOf(reset)))

        assertTrue(projection.nextUp(preferFurthestEpisode = true).isEmpty())
        assertTrue(projection.progress.isEmpty())
        assertNull(projection.watchedShowEpisodes["tt0903747"])
    }

    @Test
    fun `next up follows the latest or the furthest episode`() {
        val show = traktShow(
            imdb = "tt1",
            tmdb = 1,
            trakt = 1,
            title = "Show",
            resetAt = null,
            episodes = listOf(
                watchedEpisode(2, 4, "2026-01-01T00:00:00Z"),
                watchedEpisode(1, 2, "2026-03-01T00:00:00Z")
            )
        )
        val projection = TraktSnapshotProjection.create(TraktSyncSnapshot(schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION, isInitialized = true, watchedShows = listOf(show)))

        val recent = projection.nextUp(preferFurthestEpisode = false).single()
        val furthest = projection.nextUp(preferFurthestEpisode = true).single()
        assertEquals(1 to 2, recent.season to recent.episode)
        assertEquals(2 to 4, furthest.season to furthest.episode)
        assertEquals(WatchProgress.SOURCE_TRAKT_SHOW_PROGRESS, recent.source)
        assertEquals(1, recent.traktShowId)
    }

    @Test
    fun `specials do not seed next up`() {
        val show = traktShow(
            imdb = "tt1",
            tmdb = 1,
            trakt = 1,
            title = "Show",
            resetAt = null,
            episodes = listOf(
                watchedEpisode(0, 1, "2026-03-01T00:00:00Z"),
                watchedEpisode(1, 1, "2026-01-01T00:00:00Z")
            )
        )
        val projection = TraktSnapshotProjection.create(TraktSyncSnapshot(schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION, isInitialized = true, watchedShows = listOf(show)))

        assertEquals(1, projection.nextUp(preferFurthestEpisode = false).single().season)
    }

    @Test
    fun `an id shared by two shows is ambiguous and seeds by tmdb`() {
        val firstSeason = traktShow("tt2356777", 46648, 46263, "True Detective", episodes = listOf(watchedEpisode(1, 8, "2026-01-01T00:00:00Z")))
        val anthology = traktShow("tt2356777", 99999, 99999, "True Detective Night Country", episodes = listOf(watchedEpisode(1, 2, "2026-02-01T00:00:00Z")))
        val projection = TraktSnapshotProjection.create(
            TraktSyncSnapshot(schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION, isInitialized = true, watchedShows = listOf(firstSeason, anthology))
        )

        assertEquals(setOf(AMBIGUOUS_SIBLING), projection.showIdSiblings["tt2356777"])
        assertNull(projection.watchedShowEpisodes["tt2356777"])
        assertEquals(setOf(1 to 8), projection.watchedShowEpisodes["tmdb:46648"])
        assertEquals(setOf(1 to 2), projection.watchedShowEpisodes["tmdb:99999"])
        assertEquals(setOf(1 to 2), projection.episodeProgress("tmdb:99999").keys)
        assertTrue(projection.episodeProgress("tt2356777").isEmpty())
        assertEquals(
            setOf("tmdb:46648", "tmdb:99999"),
            projection.nextUp(preferFurthestEpisode = false).map { it.contentId }.toSet()
        )
    }

    @Test
    fun `continue watching keeps one history row per show and the paused playback`() {
        val snapshot = TraktSyncSnapshot(
            schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION,
            isInitialized = true,
            watchedShows = listOf(truthBeTold, sugar),
            playback = listOf(episodePlayback(1782072247, sugar, 2, 1, 18.05f, "2026-06-21T18:33:04Z"))
        )
        val projection = TraktSnapshotProjection.create(snapshot)

        val playback = projection.progress.first()
        assertEquals(WatchProgress.SOURCE_TRAKT_PLAYBACK, playback.source)
        assertEquals("tt16418808", playback.contentId)
        assertEquals(2 to 1, playback.season to playback.episode)
        assertEquals(18.05f, playback.progressPercent)
        assertEquals(1782072247L, playback.traktPlaybackId)
        assertEquals("Episode 1", playback.episodeTitle)
        val history = projection.progress.filter { it.source == WatchProgress.SOURCE_TRAKT_HISTORY }
        assertEquals(listOf("tt16418808", "tt7821582"), history.map { it.contentId })
        assertEquals(1 to 8, history.first().season to history.first().episode)
    }

    @Test
    fun `a playback of an episode already watched is hidden once it is complete`() {
        val snapshot = TraktSyncSnapshot(
            schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION,
            isInitialized = true,
            watchedShows = listOf(sugar),
            playback = listOf(
                episodePlayback(1, sugar, 1, 7, 95f, "2026-06-12T20:00:00Z"),
                episodePlayback(2, sugar, 1, 8, 40f, "2026-06-12T21:00:00Z")
            )
        )
        val projection = TraktSnapshotProjection.create(snapshot)

        val playbackIds = projection.progress.mapNotNull { it.traktPlaybackId }
        assertEquals(listOf(2L), playbackIds)
    }

    @Test
    fun `a paused episode shows as resume over its history row`() {
        val snapshot = TraktSyncSnapshot(
            schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION,
            isInitialized = true,
            watchedShows = listOf(sugar),
            playback = listOf(episodePlayback(5, sugar, 1, 8, 30f, "2026-06-12T21:00:00Z"))
        )
        val projection = TraktSnapshotProjection.create(snapshot)

        val row = projection.progress.single()
        assertEquals(WatchProgress.SOURCE_TRAKT_PLAYBACK, row.source)
        assertEquals(1 to 8, row.season to row.episode)
        assertEquals(30f, projection.episodeProgress("tt16418808")[1 to 8]?.progressPercent)
        assertEquals(100f, projection.episodeProgress("tt16418808")[1 to 7]?.progressPercent)
    }

    @Test
    fun `episode progress resolves by any show id`() {
        val snapshot = TraktSyncSnapshot(
            schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION,
            isInitialized = true,
            watchedShows = listOf(sugar),
            playback = listOf(episodePlayback(5, sugar, 2, 1, 30f, "2026-06-12T21:00:00Z"))
        )
        val projection = TraktSnapshotProjection.create(snapshot)

        val byTmdb = projection.episodeProgress("tmdb:203744")
        assertEquals(setOf(1 to 7, 1 to 8, 2 to 1), byTmdb.keys)
        assertEquals(byTmdb.keys, projection.episodeProgress("tt16418808").keys)
        assertTrue(projection.episodeProgress("tt0000001").isEmpty())
    }

    @Test
    fun `dropped shows leave continue watching and next up`() {
        val snapshot = TraktSyncSnapshot(
            schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION,
            isInitialized = true,
            watchedShows = listOf(truthBeTold, sugar),
            playback = listOf(episodePlayback(5, sugar, 2, 1, 30f, "2026-06-12T21:00:00Z")),
            droppedShows = listOf(TraktSyncMedia(TraktSyncIds(trakt = 196180, imdb = "tt16418808", tmdb = 203744)))
        )
        val projection = TraktSnapshotProjection.create(snapshot)

        assertTrue(projection.isHidden("tt16418808"))
        assertTrue(projection.isHidden("tmdb:203744"))
        assertFalse(projection.isHidden("tt7821582"))
        assertEquals(listOf("tt7821582"), projection.progress.map { it.contentId })
        assertEquals(listOf("tt7821582"), projection.nextUp(false).map { it.contentId })
        assertEquals(setOf(1 to 7, 1 to 8), projection.watchedShowEpisodes["tt16418808"])
    }

    @Test
    fun `watched movies match by any id and paused movies stay in progress`() {
        val other = traktMovie("tt0068646", 238, 223, "The Godfather", "2026-01-01T00:00:00Z")
        val snapshot = TraktSyncSnapshot(
            schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION,
            isInitialized = true,
            watchedMovies = listOf(shawshank),
            playback = listOf(moviePlayback(9, other, 40f, "2026-06-01T00:00:00Z"))
        )
        val projection = TraktSnapshotProjection.create(snapshot)

        assertTrue(projection.isMovieWatched("tt0111161", null))
        assertTrue(projection.isMovieWatched("tmdb:278", null))
        assertTrue(projection.isMovieWatched("custom", "trakt:234"))
        assertFalse(projection.isMovieWatched("tt0068646", null))
        val movie = projection.progress.single()
        assertEquals("movie", movie.contentType)
        assertEquals(223, movie.traktMovieId)
        assertTrue(movie.isInProgress())
    }

    @Test
    fun `a movie with no plays is not watched`() {
        val snapshot = TraktSyncSnapshot(schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION, isInitialized = true, watchedMovies = listOf(shawshank.copy(plays = 0)))

        assertFalse(TraktSnapshotProjection.create(snapshot).isMovieWatched("tt0111161", null))
    }
}
