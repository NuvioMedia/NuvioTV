package com.nuvio.tv.data.floppy

import com.nuvio.tv.core.tracking.TrackingCapability
import com.nuvio.tv.core.tracking.TrackingExternalIds
import com.nuvio.tv.core.tracking.TrackingHistoryItem
import com.nuvio.tv.core.tracking.TrackingMediaKind
import com.nuvio.tv.core.tracking.TrackingMediaReference
import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.core.tracking.TrackingProviderRegistry
import com.nuvio.tv.core.tracking.TrackingScrobbleAction
import com.nuvio.tv.core.tracking.TrackingScrobbleEvent
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FloppyTrackingProviderTest {
    @Test
    fun `the provider advertises playback, watched and progress reads, and watched writes`() {
        val harness = Harness()

        assertEquals(TrackingProviderId.FLOPPY, harness.provider.descriptor.id)
        assertEquals(
            setOf(
                TrackingCapability.AUTHENTICATION,
                TrackingCapability.SCROBBLE,
                TrackingCapability.WATCHED_READ,
                TrackingCapability.PROGRESS_READ,
                TrackingCapability.WATCHED_WRITE
            ),
            harness.provider.descriptor.capabilities
        )
    }

    @Test
    fun `an unconnected profile sends nothing`() = runTest {
        val harness = Harness()

        harness.provider.scrobbler.scrobble(TrackingScrobbleAction.START, event())

        assertFalse(harness.provider.isAuthenticated.value)
        assertTrue(harness.core.engine.requests.isEmpty())
    }

    @Test
    fun `connecting makes the registry dispatch playback to Floppy`() = runTest {
        val harness = Harness()
        val registry = TrackingProviderRegistry(listOf(harness.provider))
        assertTrue(registry.connectedScrobblers().isEmpty())

        harness.core.signIn()
        waitUntil { harness.provider.isAuthenticated.value }
        val scrobblers = registry.connectedScrobblers()
        assertEquals(listOf(TrackingProviderId.FLOPPY), scrobblers.map { it.providerId })
        scrobblers.single().scrobble(TrackingScrobbleAction.STOP, event(percent = 91.0))

        val sent = harness.core.engine.requests.single()
        assertEquals("/api/v1/scrobble/", sent.path)
        val text = sent.json.orEmpty()
        assertTrue(text, text.contains(""""completed":true"""))
        assertTrue(text, text.contains(""""tmdb":"603""""))
    }

    @Test
    fun `a refused scrobble throws so the coordinator can log it`() = runTest {
        val harness = Harness()
        harness.core.signIn()
        harness.core.engine.onceFirst(FloppyHttpMethod.POST, "/api/v1/scrobble/", 500)

        val error = runCatching { harness.provider.scrobbler.scrobble(TrackingScrobbleAction.START, event()) }.exceptionOrNull()

        assertEquals(500, (error as FloppyApiException).status)
    }

    @Test
    fun `an event Floppy cannot match is not sent`() = runTest {
        val harness = Harness()
        harness.core.signIn()
        val unmatched = TrackingScrobbleEvent(
            TrackingMediaReference(TrackingMediaKind.MOVIE, ids = TrackingExternalIds(mal = 5L)),
            50.0
        )

        harness.provider.scrobbler.scrobble(TrackingScrobbleAction.START, unmatched)

        assertTrue(harness.core.engine.requests.isEmpty())
    }

    @Test
    fun `marks for another profile are not sent`() = runTest {
        val harness = Harness()
        harness.core.signIn()

        val result = harness.history.removeFromHistory(2, listOf(event().media))

        assertEquals(0, result.attemptedCount)
        assertTrue(harness.core.engine.requests.isEmpty())
    }

    @Test
    fun `manual marks and unmarks use the scrobble endpoint`() = runTest {
        val harness = Harness()
        harness.core.signIn()

        val mark = harness.history.addToHistory(
            1,
            listOf(TrackingHistoryItem(event().media, watchedAtEpochMs = 1_762_150_000_000L))
        )
        assertEquals(1, mark.attemptedCount)
        val markRequest = harness.core.engine.requests.last()
        assertEquals("/api/v1/scrobble/", markRequest.path)
        assertTrue(markRequest.json.orEmpty().contains(""""manual":true"""))

        val unmark = harness.history.removeFromHistory(1, listOf(event().media))
        assertEquals(1, unmark.attemptedCount)
        val unmarkRequest = harness.core.engine.requests.last()
        assertEquals("/api/v1/scrobble/", unmarkRequest.path)
        assertTrue(unmarkRequest.json.orEmpty().contains(""""action":"unwatch""""))
    }

    private fun scrobbles(h: Harness) =
        h.core.engine.requests.filter { it.path == "/api/v1/scrobble/" }.map { it.json.orEmpty() }

    @Test
    fun `a season batch continues past a refused episode and reports it after`() = runTest {
        val harness = Harness()
        harness.core.signIn()
        harness.core.engine.onceFirst(FloppyHttpMethod.POST, "/api/v1/scrobble/", 200)
        harness.core.engine.onceFirst(FloppyHttpMethod.POST, "/api/v1/scrobble/", 409)
        val items = (1..3).map { n ->
            TrackingHistoryItem(
                TrackingMediaReference(
                    TrackingMediaKind.SHOW, title = "Severance",
                    ids = TrackingExternalIds(imdb = "tt11280740"),
                    episode = com.nuvio.tv.core.tracking.TrackingEpisode(season = 1, number = n)
                ),
                watchedAtEpochMs = 1_762_150_000_000L
            )
        }

        val error = runCatching { harness.history.addToHistory(1, items) }.exceptionOrNull()

        assertTrue(error is FloppyBatchException)
        val sent = scrobbles(harness)
        assertEquals(3, sent.size)
        val ids = sent.map { Regex(""""client_event_id":"([^"]+)"""").find(it)!!.groupValues[1] }
        assertEquals(3, ids.toSet().size)
    }

    @Test
    fun `a server error is retried once with the same event id`() = runTest {
        val harness = Harness()
        harness.core.signIn()
        harness.core.engine.onceFirst(FloppyHttpMethod.POST, "/api/v1/scrobble/", 503)

        harness.history.removeFromHistory(1, listOf(event().media))

        val sent = scrobbles(harness)
        assertEquals(2, sent.size)
        assertEquals(sent[0], sent[1])
    }

    @Test
    fun `an unwatch of a series without an episode sends nothing`() = runTest {
        val harness = Harness()
        harness.core.signIn()
        val series = TrackingMediaReference(TrackingMediaKind.SHOW, ids = TrackingExternalIds(tmdb = 603L))

        val result = harness.history.removeFromHistory(1, listOf(series))

        assertEquals(0, result.attemptedCount)
        assertTrue(scrobbles(harness).isEmpty())
    }

    @Test
    fun `a movie unmark sends the played_at of the mark and tolerates retracted false`() = runTest {
        val harness = Harness()
        harness.core.signIn()
        harness.core.engine.onceFirst(FloppyHttpMethod.POST, "/api/v1/scrobble/", 200, """{"detail":"accepted","retracted":false}""")
        val at = 1_762_150_000_000L

        val result = harness.history.removeWatchedFromHistory(1, listOf(TrackingHistoryItem(event().media, at)))

        assertEquals(1, result.attemptedCount)
        assertTrue(scrobbles(harness).single().contains(""""played_at":"2025-11-03T06:06:40Z""""))
    }

    @Test
    fun `the writer is connected exactly while the account is`() = runTest {
        val harness = Harness()
        assertFalse(harness.history.isConnected.first())
        harness.core.signIn()
        assertTrue(harness.history.isConnected.first())
    }

    private fun event(percent: Double = 0.0) = TrackingScrobbleEvent(
        TrackingMediaReference(TrackingMediaKind.MOVIE, title = "The Matrix", ids = TrackingExternalIds(tmdb = 603L)),
        percent
    )

    private fun waitUntil(condition: () -> Boolean) = runBlocking {
        val deadline = System.currentTimeMillis() + 2_000
        while (!condition() && System.currentTimeMillis() < deadline) kotlinx.coroutines.delay(10)
    }

    private class Harness {
        val core = FloppyTestHarness()
        val provider = FloppyTrackingProvider(core.store, FloppyTrackingScrobbler(core.store, core.api))
        val history = FloppyTrackingHistoryWriter(core.store, core.api)
    }
}
