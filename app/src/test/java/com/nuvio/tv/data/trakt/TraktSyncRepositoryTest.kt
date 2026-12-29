package com.nuvio.tv.data.trakt

import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import com.nuvio.tv.data.local.TraktAuthState
import com.nuvio.tv.data.repository.TraktAuthService
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TraktSyncRepositoryTest {

    private class FakeStorage : TraktSyncStorage {
        val payloads = mutableMapOf<Int, String>()
        val playback = mutableMapOf<Int, String>()
        var saves = 0
        var playbackSaves = 0
        override suspend fun load(profileId: Int): String? = payloads[profileId]
        override suspend fun save(profileId: Int, payload: String) {
            saves += 1
            payloads[profileId] = payload
            playback.remove(profileId)
        }
        override suspend fun remove(profileId: Int) {
            payloads.remove(profileId)
            playback.remove(profileId)
        }
        override suspend fun loadPlayback(profileId: Int): String? = playback[profileId]
        override suspend fun savePlayback(profileId: Int, payload: String) {
            playbackSaves += 1
            playback[profileId] = payload
        }
    }

    private class FakeRemote : TraktSyncRemote {
        var failure: IOException? = null
        var activitiesCalls = 0
        override suspend fun fetchActivities(): TraktSyncActivities {
            activitiesCalls += 1
            failure?.let { throw it }
            return TraktSyncActivities(all = "2026-12-09T09:00:00.000Z")
        }
        override suspend fun fetchWatchedMovies() = listOf(shawshank)
        override suspend fun fetchWatchedShows() = listOf(sugar)
        override suspend fun fetchPlayback() = emptyList<TraktSyncPlayback>()
        override suspend fun fetchDroppedShows() = emptyList<TraktSyncMedia>()
        override suspend fun fetchRatings() = emptyList<TraktSyncRating>()
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false; explicitNulls = false }
    private val profileId = MutableStateFlow(1)
    private val storage = FakeStorage()
    private val remote = FakeRemote()
    private var elapsedMs = 1_000_000L
    private var userSlug: String? = null

    private fun repository(authenticated: Boolean = true): TraktSyncRepository {
        val profiles = mockk<ProfileManager> { every { activeProfileId } returns profileId }
        val auth = mockk<TraktAuthService> {
            coEvery { getCurrentAuthState() } answers {
                if (authenticated) TraktAuthState(accessToken = "token", refreshToken = "refresh", userSlug = userSlug)
                else TraktAuthState()
            }
        }
        return TraktSyncRepository(TraktSyncEngine(remote), storage, auth, profiles) { elapsedMs }
    }

    private suspend fun waitUntil(condition: () -> Boolean) {
        withTimeout(2_000L) { while (!condition()) delay(10L) }
    }

    @Test
    fun `a stored snapshot is served before any request`() = runBlocking {
        storage.payloads[1] = json.encodeToString(
            TraktSyncSnapshot(schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION, isInitialized = true, watchedShows = listOf(truthBeTold), lastCheckedAtEpochMs = System.currentTimeMillis())
        )
        val repository = repository()

        List(8) {
            launch {
                repository.ensureLoaded()
                assertTrue(repository.state.value.hasLoaded)
                assertEquals(setOf(1 to 1, 1 to 2, 1 to 3), repository.projection.value.watchedShowEpisodes["tt7821582"])
            }
        }.joinAll()

        repository.refresh(TrackingRefreshIntent.AUTOMATIC)
        assertEquals(0, remote.activitiesCalls)
    }

    @Test
    fun `a sync is stored for the profile and survives a restart`() = runBlocking {
        val repository = repository()

        repository.refresh(TrackingRefreshIntent.INVALIDATED)

        assertTrue(repository.state.value.snapshot.isInitialized)
        val restored = repository()
        restored.ensureLoaded()
        assertEquals(setOf(1 to 7, 1 to 8), restored.projection.value.watchedShowEpisodes["tt16418808"])
        assertTrue(restored.projection.value.isMovieWatched("tt0111161", null))
    }

    @Test
    fun `a failed sync keeps the stored snapshot and reports the error`() = runBlocking {
        storage.payloads[1] = json.encodeToString(TraktSyncSnapshot(schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION, isInitialized = true, watchedShows = listOf(truthBeTold)))
        remote.failure = IOException("offline")
        val repository = repository()

        repository.refresh(TrackingRefreshIntent.USER_INITIATED)

        assertEquals("offline", repository.state.value.errorMessage)
        assertEquals(listOf(truthBeTold), repository.state.value.snapshot.watchedShows)
        assertTrue(repository.projection.value.watchedShowEpisodes.isNotEmpty())
    }

    @Test
    fun `automatic refreshes back off after a failure`() = runBlocking {
        remote.failure = IOException("offline")
        val repository = repository()
        repository.refresh(TrackingRefreshIntent.USER_INITIATED)
        val callsAfterFailure = remote.activitiesCalls

        repository.refresh(TrackingRefreshIntent.AUTOMATIC)
        assertEquals(callsAfterFailure, remote.activitiesCalls)

        repository.refresh(TrackingRefreshIntent.USER_INITIATED)
        assertEquals(callsAfterFailure + 1, remote.activitiesCalls)
    }

    @Test
    fun `rate limited activities keep cached progress and block every refresh until expiry`() = runBlocking {
        val repository = repository()
        repository.refresh(TrackingRefreshIntent.INVALIDATED)
        val snapshot = repository.state.value.snapshot
        remote.failure = TraktActivityRateLimit(420, 900_000L)
        repository.refresh(TrackingRefreshIntent.USER_INITIATED)

        remote.failure = null
        elapsedMs += 899_999L
        for (intent in TrackingRefreshIntent.entries) repository.refresh(intent)
        assertEquals(2, remote.activitiesCalls)
        assertEquals(snapshot, repository.state.value.snapshot)

        elapsedMs++
        repository.refresh(TrackingRefreshIntent.INVALIDATED)
        assertEquals(3, remote.activitiesCalls)
        assertNull(repository.state.value.errorMessage)
    }

    @Test
    fun `a rate limit follows the Trakt account across profiles`() = runBlocking {
        val repository = repository()
        remote.failure = TraktActivityRateLimit(429, 120_000L)
        repository.refresh(TrackingRefreshIntent.INVALIDATED)
        assertEquals(1, remote.activitiesCalls)

        remote.failure = null
        userSlug = "alice"
        repository.refresh(TrackingRefreshIntent.INVALIDATED)
        assertEquals(1, remote.activitiesCalls)

        profileId.value = 2
        waitUntil { repository.state.value.hasLoaded && repository.state.value.errorMessage == null }
        repository.refresh(TrackingRefreshIntent.AUTOMATIC)
        assertEquals(1, remote.activitiesCalls)

        userSlug = "bob"
        repository.refresh(TrackingRefreshIntent.AUTOMATIC)
        assertEquals(2, remote.activitiesCalls)
    }

    @Test
    fun `nothing is requested while signed out`() = runBlocking {
        val repository = repository(authenticated = false)

        repository.refresh(TrackingRefreshIntent.USER_INITIATED)

        assertEquals(0, remote.activitiesCalls)
        assertFalse(repository.state.value.snapshot.isInitialized)
    }

    @Test
    fun `a committed receipt is projected and stored`() = runBlocking {
        val repository = repository()
        repository.refresh(TrackingRefreshIntent.INVALIDATED)

        repository.commit(
            TraktMutationReceipt.HistoryAdded(
                shows = listOf(TraktReceiptShow(sugar.media, listOf(2 to 1))),
                watchedAtMs = ms("2026-12-09T10:00:00Z")
            )
        )

        assertEquals(setOf(1 to 7, 1 to 8, 2 to 1), repository.projection.value.watchedShowEpisodes["tt16418808"])
        val stored = json.decodeFromString<TraktSyncSnapshot>(storage.payloads.getValue(1))
        assertEquals(3, stored.watchedShows.single().episodes.size)
    }

    @Test
    fun `a sync without changes writes nothing`() = runBlocking {
        val repository = repository()
        repository.refresh(TrackingRefreshIntent.INVALIDATED)
        val saves = storage.saves

        repository.refresh(TrackingRefreshIntent.USER_INITIATED)

        assertEquals(saves, storage.saves)
        assertEquals(0, storage.playbackSaves)
    }

    @Test
    fun `a pause stores only the playback and survives a restart`() = runBlocking {
        val repository = repository()
        repository.refresh(TrackingRefreshIntent.INVALIDATED)
        val saves = storage.saves
        val paused = episodePlayback(7, sugar, 1, 8, 40f, "2026-12-09T10:00:00Z")

        repository.commit(TraktMutationReceipt.PlaybackPaused(paused))

        assertEquals(saves, storage.saves)
        assertEquals(1, storage.playbackSaves)
        assertEquals(listOf(40f), repository.projection.value.episodeProgress("tt16418808").values.filter { !it.isCompleted() }.map { it.progressPercent })
        assertEquals(setOf(1 to 7, 1 to 8), repository.projection.value.watchedShowEpisodes["tt16418808"])
        val restored = repository()
        restored.ensureLoaded()
        assertEquals(listOf(paused), restored.state.value.snapshot.playback)
    }

    @Test
    fun `playback stored for an older snapshot is ignored`() = runBlocking {
        val repository = repository()
        repository.refresh(TrackingRefreshIntent.INVALIDATED)
        repository.commit(TraktMutationReceipt.PlaybackPaused(episodePlayback(7, sugar, 1, 8, 40f, "2026-12-09T10:00:00Z")))
        val stalePlayback = storage.playback.getValue(1)
        repository.commit(
            TraktMutationReceipt.HistoryAdded(
                shows = listOf(TraktReceiptShow(sugar.media, listOf(2 to 1))),
                watchedAtMs = ms("2026-12-09T11:00:00Z")
            )
        )
        storage.playback[1] = stalePlayback.replace("\"progress\":40.0", "\"progress\":75.0")
        assertTrue("\"progress\":75.0" in storage.playback.getValue(1))

        val restored = repository()
        restored.ensureLoaded()

        assertEquals(listOf(40f), restored.state.value.snapshot.playback.map { it.progress })
        assertEquals(3, restored.state.value.snapshot.watchedShows.single().episodes.size)
    }

    @Test
    fun `profiles keep separate snapshots`() = runBlocking {
        storage.payloads[2] = json.encodeToString(TraktSyncSnapshot(schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION, isInitialized = true, watchedShows = listOf(truthBeTold)))
        val repository = repository()
        repository.refresh(TrackingRefreshIntent.INVALIDATED)

        profileId.value = 2
        waitUntil { repository.state.value.snapshot.watchedShows == listOf(truthBeTold) }

        assertNull(repository.projection.value.watchedShowEpisodes["tt16418808"])
        assertEquals(setOf(1 to 1, 1 to 2, 1 to 3), repository.projection.value.watchedShowEpisodes["tt7821582"])
    }

    @Test
    fun `signing out clears the profile snapshot`() = runBlocking {
        val repository = repository()
        repository.refresh(TrackingRefreshIntent.INVALIDATED)

        repository.clearCurrentProfile()

        assertNull(storage.payloads[1])
        assertFalse(repository.state.value.snapshot.isInitialized)
        assertTrue(repository.projection.value.watchedShowEpisodes.isEmpty())
    }
}
