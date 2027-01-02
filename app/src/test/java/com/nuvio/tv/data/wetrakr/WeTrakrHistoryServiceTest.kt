package com.nuvio.tv.data.wetrakr

import com.nuvio.tv.core.tracking.TrackingEpisode
import com.nuvio.tv.core.tracking.TrackingExternalIds
import com.nuvio.tv.core.tracking.TrackingHistoryItem
import com.nuvio.tv.core.tracking.TrackingMediaKind
import com.nuvio.tv.core.tracking.TrackingMediaReference
import com.nuvio.tv.core.tracking.TrackingMutationResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WeTrakrHistoryServiceTest {
    private class MemoryStorage : WeTrakrSyncStorage {
        override suspend fun load(profileId: Int): String? = null
        override suspend fun save(profileId: Int, payload: String, checkScope: () -> Unit) = checkScope()
        override suspend fun remove(profileId: Int, checkScope: () -> Unit) = Unit
    }

    private fun show(episode: Int?) = TrackingHistoryItem(
        media = TrackingMediaReference(
            kind = TrackingMediaKind.SHOW,
            ids = TrackingExternalIds(imdb = "tt0903747"),
            episode = episode?.let { TrackingEpisode(season = 1, number = it) }
        ),
        watchedAtEpochMs = 1_790_000_000_000L
    )

    private fun TestScope.setup(harness: WeTrakrTestHarness): Pair<WeTrakrSyncRepository, WeTrakrHistoryService> {
        val dispatcher = StandardTestDispatcher(testScheduler)
        harness.connected()
        harness.store.saveUser(WeTrakrUser(42, "you"), harness.store.scope())
        val remote = WeTrakrTestRemote(
            activities = WeTrakrActivities(mapOf("all" to "2026-01-01T00:00:00.000Z")),
            watched = mutableMapOf(
                WeTrakrItemType.EPISODE to listOf(
                    WeTrakrWatchedRecord(
                        WeTrakrItemType.EPISODE, WeTrakrMedia(WeTrakrIds(imdb = "tt0903747")), "2026-01-01T00:00:00Z", 1, 1
                    )
                )
            )
        )
        val sync = WeTrakrSyncRepository(
            MemoryStorage(), harness.store, harness.api, MutableStateFlow(1), TestScope(dispatcher),
            now = { harness.now }, dispatcher = dispatcher, remote = { remote }
        )
        return sync to WeTrakrHistoryService(harness.api, sync)
    }

    @Test
    fun `marking a show sends only the episodes WeTrakr is missing`() = runTest {
        val harness = WeTrakrTestHarness()
        val (sync, service) = setup(harness)
        harness.reply()

        val result = service.add(sync.currentScope(), listOf(show(1), show(2), show(3)))

        val body = Json.parseToJsonElement(harness.engine.requests.single().body!!).jsonObject
        val season = body["shows"]!!.jsonArray.single().jsonObject["seasons"]!!.jsonArray.single().jsonObject
        assertEquals(listOf(2, 3), season["episodes"]!!.jsonArray.map { it.jsonObject["number"]!!.jsonPrimitive.int })
        assertEquals(TrackingMutationResult(3, 0), result)
    }

    @Test
    fun `a single watched episode can still be marked again`() = runTest {
        val harness = WeTrakrTestHarness()
        val (sync, service) = setup(harness)
        harness.reply()

        service.add(sync.currentScope(), listOf(show(1)))

        assertEquals(1, harness.engine.requests.size)
    }

    @Test
    fun `a show without an episode is never marked watched`() = runTest {
        val harness = WeTrakrTestHarness()
        val (sync, service) = setup(harness)

        service.add(sync.currentScope(), listOf(show(null)))

        assertTrue(harness.engine.requests.isEmpty())
    }
}
