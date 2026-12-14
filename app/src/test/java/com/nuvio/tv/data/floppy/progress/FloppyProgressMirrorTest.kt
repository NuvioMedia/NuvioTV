package com.nuvio.tv.data.floppy.progress

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FloppyProgressMirrorTest {
    private val movie = mapOf("imdb" to "tt0133093", "tmdb" to "603")
    private val show = mapOf("imdb" to "tt0944947", "tmdb" to "1399")

    private fun progress(
        ids: Map<String, String> = movie, type: String = "movie", season: Int? = null, episode: Int? = null,
        position: Long = 600, duration: Long = 7200, completed: Boolean = false, sequence: Long? = 1, kind: String? = null
    ) = FloppySyncRow(
        itemId = 7, sequence = sequence, kind = kind, mediaType = type, seasonNumber = season, episodeNumber = episode,
        positionSeconds = position, durationSeconds = duration, completed = completed, ids = ids
    )

    private fun watched(
        ids: Map<String, String> = movie, type: String = "movie", season: Int? = null, episode: Int? = null,
        watched: Boolean = true, sequence: Long? = 1, revision: Long? = 1, at: String? = "2026-11-01T10:00:00Z"
    ) = FloppySyncRow(
        itemId = 7, sequence = sequence, revision = revision, mediaType = type, seasonNumber = season,
        episodeNumber = episode, watched = watched, watchedAt = at, ids = ids
    )

    @Test
    fun `a movie resume position uses absolute seconds`() {
        val item = FloppyProgressProjection(FloppyMirror().applyProgress(progress(), 1_000)).progress.single()

        assertEquals("tt0133093", item.contentId)
        assertEquals("movie", item.contentType)
        assertEquals(600_000L, item.position)
        assertEquals(7_200_000L, item.duration)
        assertEquals(1_000L, item.lastWatched)
    }

    @Test
    fun `an open resume row is never completed by a local percentage bar`() {
        val item = FloppyProgressProjection(
            FloppyMirror().applyProgress(progress(position = 7_000), 1_000)
        ).progress.single()

        assertFalse(item.isCompleted())
        assertTrue(item.isInProgress())
    }

    @Test
    fun `episodes of one show stay distinct and use their coordinates`() {
        val mirror = FloppyMirror()
            .applyProgress(progress(show, "episode", 1, 2), 1)
            .applyProgress(progress(show, "episode", 1, 3, position = 60), 2)
        val projection = FloppyProgressProjection(mirror)

        assertEquals(2, projection.progress.size)
        assertEquals("tt0944947:1:3", projection.progress.first().videoId)
        assertEquals(setOf(1 to 2, 1 to 3), projection.episodeProgress("tt0944947").keys)
        assertEquals(setOf(1 to 2, 1 to 3), projection.episodeProgress("tmdb:1399").keys)
    }

    @Test
    fun `an episode without coordinates and a title without verified ids are skipped`() {
        val mirror = FloppyMirror()
            .applyProgress(progress(show, "episode", null, null), 1)
            .applyProgress(progress(show, "episode", 1, 0), 1)
            .applyProgress(progress(mapOf("tvdb" to "81189"), "movie"), 1)
            .applyProgress(progress(mapOf("imdb" to "not-an-id"), "movie"), 1)
            .applyWatched(watched(show, "episode", null, null))

        assertTrue(mirror.progress.isEmpty())
        assertTrue(mirror.watched.isEmpty())
    }

    @Test
    fun `a completed row is not a resume position and a delete clears it`() {
        val completed = FloppyMirror().applyProgress(progress(completed = true, position = 7100), 1)
        assertTrue(FloppyProgressProjection(completed).progress.isEmpty())

        val cleared = FloppyMirror().applyProgress(progress(), 1).applyProgress(progress(kind = "delete", sequence = 2), 2)
        assertTrue(cleared.progress.isEmpty())
    }

    @Test
    fun `a delete does not make the item unwatched and unwatched does not clear a position`() {
        val mirror = FloppyMirror()
            .applyWatched(watched())
            .applyProgress(progress(), 1)
            .applyProgress(progress(kind = "delete", sequence = 2), 2)
        assertEquals(setOf("tt0133093", "tmdb:603"), FloppyProgressProjection(mirror).watchedMovieIds)

        val unwatched = FloppyMirror().applyProgress(progress(), 1).applyWatched(watched()).applyWatched(
            watched(watched = false, sequence = 3, revision = 2)
        )
        assertTrue(unwatched.watched.isEmpty())
        assertEquals(1, FloppyProgressProjection(unwatched).progress.size)
    }

    @Test
    fun `a stale row never overwrites newer state and a replay is idempotent`() {
        val newer = FloppyMirror().applyProgress(progress(position = 900, sequence = 10), 5)
        val afterStale = newer.applyProgress(progress(position = 100, sequence = 4), 6)
        assertEquals(900, afterStale.progress.values.single().positionSeconds)

        val replay = newer.applyProgress(progress(position = 900, sequence = 10), 99)
        assertEquals(newer, replay)

        val w = FloppyMirror().applyWatched(watched(revision = 5, sequence = 10))
        assertEquals(w, w.applyWatched(watched(watched = false, revision = 4, sequence = 11)))
    }

    @Test
    fun `watched episodes feed next up seeds and watched lookups`() {
        val mirror = FloppyMirror()
            .applyWatched(watched(show, "episode", 1, 1))
            .applyWatched(watched(show, "episode", 1, 2, at = "2026-11-02T10:00:00Z"))
        val projection = FloppyProgressProjection(mirror)

        assertTrue(projection.isWatched("tt0944947", 1, 2))
        assertTrue(projection.isWatched("tmdb:1399", 1, 1))
        assertFalse(projection.isWatched("tt0944947", 1, 3))
        val seed = projection.nextUp(preferFurthest = false).single()
        assertEquals(2, seed.episode)
        assertEquals(setOf("tt0944947", "tmdb:1399"), projection.showIdSiblings["tt0944947"])
    }

    @Test
    fun `a title known only by tmdb maps to the tmdb content id`() {
        val item = FloppyProgressProjection(
            FloppyMirror().applyProgress(progress(mapOf("tmdb" to "603")), 1)
        ).progress.single()
        assertEquals("tmdb:603", item.contentId)
        assertNull(item.poster)
    }
}
