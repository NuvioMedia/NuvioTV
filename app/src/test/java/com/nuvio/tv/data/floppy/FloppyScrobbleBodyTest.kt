package com.nuvio.tv.data.floppy

import com.nuvio.tv.core.tracking.TrackingEpisode
import com.nuvio.tv.core.tracking.TrackingExternalIds
import com.nuvio.tv.core.tracking.TrackingHistoryItem
import com.nuvio.tv.core.tracking.TrackingMediaKind
import com.nuvio.tv.core.tracking.TrackingMediaReference
import com.nuvio.tv.core.tracking.TrackingScrobbleAction
import com.nuvio.tv.core.tracking.TrackingScrobbleEvent
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import com.nuvio.tv.core.tracking.TrackingSeekScrobblePolicy
import com.nuvio.tv.domain.model.WatchProgress
import kotlinx.serialization.json.double
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FloppyScrobbleBodyTest {
    @Test
    fun `the default threshold agrees with the app's own watched mark`() {
        assertEquals(
            WatchProgress.COMPLETED_THRESHOLD * 100.0,
            FLOPPY_DEFAULT_WATCHED_THRESHOLD_PERCENT.toDouble(),
            0.001
        )
    }

    @Test
    fun `a stop below the supplied threshold stays in progress`() {
        val body = floppyScrobbleBody(
            TrackingScrobbleAction.STOP,
            TrackingScrobbleEvent(movie(), 92.0),
            completionThresholdPercent = 95.0
        )!!

        assertFalse(body["completed"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun `a stop at the supplied threshold completes`() {
        val body = floppyScrobbleBody(
            TrackingScrobbleAction.STOP,
            TrackingScrobbleEvent(movie(), 95.0),
            completionThresholdPercent = 95.0
        )!!

        assertTrue(body["completed"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun `a stop at or above the default threshold is completed`() {
        val body = body(TrackingScrobbleAction.STOP, movie(), 90.0)!!

        assertEquals("stop", body.text("action"))
        assertEquals("movie", body.text("media_type"))
        assertTrue(body["completed"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun `a stop between eighty and ninety percent stays in progress`() {
        val body = body(TrackingScrobbleAction.STOP, movie(), 85.0)!!

        assertFalse(body["completed"]!!.jsonPrimitive.boolean)
        assertEquals(85.0, body["progress_percent"]!!.jsonPrimitive.double, 0.001)
    }

    @Test
    fun `every action carries the percent and a known position and duration`() {
        for (action in TrackingScrobbleAction.entries) {
            val event = TrackingScrobbleEvent(movie(), 42.5, positionSeconds = 2550L, durationSeconds = 6000L)
            val body = floppyScrobbleBody(action, event)!!

            assertEquals(42.5, body["progress_percent"]!!.jsonPrimitive.double, 0.001)
            assertEquals(2550L, body["position_seconds"]!!.jsonPrimitive.long)
            assertEquals(6000L, body["duration_seconds"]!!.jsonPrimitive.long)
        }
    }

    @Test
    fun `a percent alone sends no invented position`() {
        val body = body(TrackingScrobbleAction.PAUSE, movie(), 42.5)!!

        assertNull(body["position_seconds"])
        assertNull(body["duration_seconds"])
        assertNull(floppyScrobbleBody(TrackingScrobbleAction.PAUSE, TrackingScrobbleEvent(movie(), 10.0, 5L, null))!!["position_seconds"])
    }

    @Test
    fun `a stop under one percent is sent as a pause so it makes no entry or watch`() {
        for (percent in listOf(0.0, 0.99)) {
            val body = body(TrackingScrobbleAction.STOP, movie(), percent)!!
            assertEquals("pause", body.text("action"))
            assertNull(body["completed"])
            assertNull(body["client_event_id"])
        }
        assertEquals("stop", body(TrackingScrobbleAction.STOP, movie(), 1.0)!!.text("action"))
    }

    @Test
    fun `only a stop carries a client event id`() {
        val ids = { completed: Boolean -> "id-$completed" }
        val stop = floppyScrobbleBody(TrackingScrobbleAction.STOP, TrackingScrobbleEvent(movie(), 95.0), ids)!!
        val start = floppyScrobbleBody(TrackingScrobbleAction.START, TrackingScrobbleEvent(movie(), 1.0), ids)!!

        assertEquals("id-true", stop.text("client_event_id"))
        assertNull(start["client_event_id"])
    }

    @Test
    fun `stop ids repeat for a retry within a session and differ between sessions and seeks`() {
        var next = 0
        val ids = FloppyEventIds { "s${++next}" }
        val media = movie()

        ids.opened(media)
        val seekStop = ids.forStop(media, completed = false)
        ids.opened(media) // the restart after a seek
        val finalStop = ids.forStop(media, completed = true)
        val rewatchStop = ids.forStop(media, completed = true) // no start: still a new session

        assertEquals(3, setOf(seekStop, finalStop, rewatchStop).size)
    }

    @Test
    fun `stops in one session are numbered and a completed stop closes it`() {
        val ids = FloppyEventIds { "fixed" }
        val media = movie()

        ids.opened(media)
        assertEquals("nuvio-stop-fixed-1", ids.forStop(media, completed = false))
        assertEquals("nuvio-stop-fixed-2", ids.forStop(media, completed = true))
        assertEquals("nuvio-stop-fixed-1", ids.forStop(media, completed = false))
    }

    @Test
    fun `sessions are kept apart per episode`() {
        var next = 0
        val ids = FloppyEventIds { "s${++next}" }
        val one = show(TrackingEpisode(season = 1, number = 1))
        val two = show(TrackingEpisode(season = 1, number = 2))

        ids.opened(one)
        ids.opened(two)

        assertTrue(ids.forStop(one, false) != ids.forStop(two, false))
    }

    @Test
    fun `episodes marked in one batch get distinct event ids`() {
        val at = 1_762_150_000_000L
        val ids = (1..3).map {
            floppyManualMarkBody(TrackingHistoryItem(show(TrackingEpisode(season = 1, number = it)), at), "op")!!
                .text("client_event_id")
        }

        assertEquals(3, ids.toSet().size)
    }

    @Test
    fun `an unwatch carries an id that differs per episode and per request`() {
        val e1 = show(TrackingEpisode(season = 1, number = 1))
        val e2 = show(TrackingEpisode(season = 1, number = 2))
        val ids = setOf(
            floppyUnwatchBody(e1, "op1")!!.text("client_event_id"),
            floppyUnwatchBody(e2, "op1")!!.text("client_event_id"),
            floppyUnwatchBody(e1, "op2")!!.text("client_event_id")
        )

        assertEquals(3, ids.size)
        assertEquals(floppyUnwatchBody(e1, "op1"), floppyUnwatchBody(e1, "op1"))
    }

    @Test
    fun `floppy alone asks for a stop and restart at a seek`() {
        assertEquals(
            TrackingSeekScrobblePolicy.STOP_AND_RESTART,
            FloppyTrackingScrobbler(
                auth = io.mockk.mockk(relaxed = true),
                api = io.mockk.mockk(relaxed = true),
                settingsDataStore = io.mockk.mockk(relaxed = true)
            ).seekScrobblePolicy
        )
    }

    @Test
    fun `start and pause at the very beginning are still sent`() {
        assertEquals("start", body(TrackingScrobbleAction.START, movie(), 0.0)!!.text("action"))
        assertEquals("pause", body(TrackingScrobbleAction.PAUSE, movie(), 0.2)!!.text("action"))
    }

    @Test
    fun `start and pause never claim completion`() {
        for (action in listOf(TrackingScrobbleAction.START, TrackingScrobbleAction.PAUSE)) {
            val body = body(action, movie(), 95.0)!!

            assertEquals(action.wireValue, body.text("action"))
            assertNull(body["completed"])
        }
    }

    @Test
    fun `ids are sent as strings and only when valid`() {
        val body = body(
            TrackingScrobbleAction.START,
            movie(TrackingExternalIds(imdb = "tt0133093", tmdb = 603L, tvdb = "169")),
            0.0
        )!!

        val ids = body["ids"]!!.jsonObject
        assertEquals(JsonPrimitive("tt0133093"), ids["imdb"])
        assertEquals(JsonPrimitive("603"), ids["tmdb"])
        assertEquals(JsonPrimitive("169"), ids["tvdb"])
    }

    @Test
    fun `an episode carries its show title episode title and coordinates`() {
        val body = body(
            TrackingScrobbleAction.STOP,
            show(TrackingEpisode(season = 2, number = 5, title = "Pilot")),
            92.0
        )!!

        assertEquals("episode", body.text("media_type"))
        assertEquals("Severance", body.text("series_title"))
        assertEquals("Pilot", body.text("title"))
        assertEquals(2, body["season_number"]!!.jsonPrimitive.int)
        assertEquals(5, body["episode_number"]!!.jsonPrimitive.int)
    }

    @Test
    fun `a specials season zero is a real season`() {
        val body = body(TrackingScrobbleAction.START, show(TrackingEpisode(season = 0, number = 1)), 0.0)

        assertEquals(0, body!!["season_number"]!!.jsonPrimitive.int)
    }

    @Test
    fun `anime episodes may add the anidb id`() {
        val media = show(
            TrackingEpisode(season = 1, number = 3),
            kind = TrackingMediaKind.ANIME,
            ids = TrackingExternalIds(tmdb = 37854L, anidb = 69L)
        )

        val ids = body(TrackingScrobbleAction.START, media, 0.0)!!["ids"]!!.jsonObject

        assertEquals(JsonPrimitive("69"), ids["anidb"])
        assertEquals(JsonPrimitive("37854"), ids["tmdb"])
    }

    @Test
    fun `events Floppy could only guess at are skipped`() {
        val noIds = movie(TrackingExternalIds(mal = 1L, kitsu = 2L))
        val badImdb = movie(TrackingExternalIds(imdb = "nm0000206"))
        val showWithoutEpisode = show(episode = null)
        val tvdbOrdered = show(TrackingEpisode(season = 1, number = 1, usesTvdbSeasonMapping = true))
        val noSeason = show(TrackingEpisode(season = null, number = 1))
        val episodeZero = show(TrackingEpisode(season = 1, number = 0))

        for (media in listOf(noIds, badImdb, showWithoutEpisode, tvdbOrdered, noSeason, episodeZero)) {
            assertNull(body(TrackingScrobbleAction.STOP, media, 90.0))
        }
        assertNull(body(TrackingScrobbleAction.STOP, movie(), Double.NaN))
    }

    @Test
    fun `a manual mark is a completed stop with the time it was marked`() {
        val body = floppyManualMarkBody(
            TrackingHistoryItem(movie(), watchedAtEpochMs = 1_762_150_000_000L),
            "op-1"
        )!!

        assertEquals("stop", body.text("action"))
        assertTrue(body["completed"]!!.jsonPrimitive.boolean)
        assertTrue(body["manual"]!!.jsonPrimitive.boolean)
        assertEquals(JsonPrimitive("2025-11-03T06:06:40Z"), body["played_at"])
        assertTrue(body.text("client_event_id").startsWith("nuvio-mark-"))
    }

    @Test
    fun `unwatch uses the same identity as a mark`() {
        val body = floppyUnwatchBody(movie(), "op-1")!!

        assertEquals("unwatch", body.text("action"))
        assertEquals("movie", body.text("media_type"))
        assertEquals(JsonPrimitive("603"), body["ids"]!!.jsonObject["tmdb"])
        assertNull(floppyUnwatchBody(show(episode = null), "op-1"))
        assertTrue(body.text("client_event_id").endsWith("op-1"))
    }

    @Test
    fun `a movie unwatch names the viewing with the played_at of its mark`() {
        val at = 1_762_150_000_000L
        val mark = floppyManualMarkBody(TrackingHistoryItem(movie(), at), "op")!!
        val unwatch = floppyUnwatchBody(movie(), "op", at)!!

        assertEquals(mark["played_at"], unwatch["played_at"])
        assertNull(floppyUnwatchBody(movie(), "op")!!["played_at"])
    }

    @Test
    fun `every episode of a season batch gets its own event id that repeats on retry`() {
        val at = 1_762_150_000_000L
        fun id(number: Int, op: String = "op") = floppyManualMarkBody(
            TrackingHistoryItem(show(TrackingEpisode(season = 1, number = number)), at), op
        )!!.text("client_event_id")

        assertEquals(3, (1..3).map { id(it) }.toSet().size)
        assertEquals(id(2), id(2, "other-op"))
        val season2 = floppyManualMarkBody(
            TrackingHistoryItem(show(TrackingEpisode(season = 2, number = 1)), at), "op"
        )!!.text("client_event_id")
        assertNotEquals(id(1), season2)
    }

    @Test
    fun `an unwatch has a per-episode event id and a fresh one for a new operation`() {
        fun id(number: Int, op: String) =
            floppyUnwatchBody(show(TrackingEpisode(season = 1, number = number)), op)!!.text("client_event_id")

        assertNotEquals(id(1, "a"), id(2, "a"))
        assertEquals(id(1, "a"), id(1, "a"))
        assertNotEquals(id(1, "a"), id(1, "b"))
    }

    private fun body(action: TrackingScrobbleAction, media: TrackingMediaReference, percent: Double): JsonObject? =
        floppyScrobbleBody(action, TrackingScrobbleEvent(media, percent))

    private fun JsonObject.text(key: String) = this[key]!!.jsonPrimitive.content

    private fun movie(ids: TrackingExternalIds = TrackingExternalIds(tmdb = 603L)) = TrackingMediaReference(
        kind = TrackingMediaKind.MOVIE,
        title = "The Matrix",
        ids = ids
    )

    private fun show(
        episode: TrackingEpisode?,
        kind: TrackingMediaKind = TrackingMediaKind.SHOW,
        ids: TrackingExternalIds = TrackingExternalIds(imdb = "tt11280740")
    ) = TrackingMediaReference(kind = kind, title = "Severance", ids = ids, episode = episode)
}
