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
        override suspend fun load(profileId: Int): String? = payloads[profileId]
        override suspend fun save(profileId: Int, payload: String) {
            payloads[profileId] = payload
        }
        override suspend fun remove(profileId: Int) {
            payloads.remove(profileId)
        }
    }

    private class FakeRemote : TraktSyncRemote {
        var fail = false
        var activitiesCalls = 0
        override suspend fun fetchActivities(): TraktSyncActivities {
            activitiesCalls += 1
            if (fail) throw IOException("offline")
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

    private fun repository(authenticated: Boolean = true): TraktSyncRepository {
        val profiles = mockk<ProfileManager> { every { activeProfileId } returns profileId }
        val auth = mockk<TraktAuthService> {
            coEvery { getCurrentAuthState() } returns if (authenticated) {
                TraktAuthState(accessToken = "token", refreshToken = "refresh")
            } else {
                TraktAuthState()
            }
        }
        return TraktSyncRepository(TraktSyncEngine(remote), storage, auth, profiles)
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

        repository.ensureLoaded()

        assertTrue(repository.state.value.hasLoaded)
        assertEquals(setOf(1 to 1, 1 to 2, 1 to 3), repository.projection.value.watchedShowEpisodes["tt7821582"])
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
        remote.fail = true
        val repository = repository()

        repository.refresh(TrackingRefreshIntent.USER_INITIATED)

        assertEquals("offline", repository.state.value.errorMessage)
        assertEquals(listOf(truthBeTold), repository.state.value.snapshot.watchedShows)
        assertTrue(repository.projection.value.watchedShowEpisodes.isNotEmpty())
    }

    @Test
    fun `automatic refreshes back off after a failure`() = runBlocking {
        remote.fail = true
        val repository = repository()
        repository.refresh(TrackingRefreshIntent.USER_INITIATED)
        val callsAfterFailure = remote.activitiesCalls

        repository.refresh(TrackingRefreshIntent.AUTOMATIC)
        assertEquals(callsAfterFailure, remote.activitiesCalls)

        repository.refresh(TrackingRefreshIntent.USER_INITIATED)
        assertEquals(callsAfterFailure + 1, remote.activitiesCalls)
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
