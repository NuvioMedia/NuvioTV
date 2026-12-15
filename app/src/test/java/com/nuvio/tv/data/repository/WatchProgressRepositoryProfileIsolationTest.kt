package com.nuvio.tv.data.repository

import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.data.local.testWatchProgressRepository
import com.nuvio.tv.data.local.traktProgressProviderMock
import com.nuvio.tv.inMemoryStoreFactory
import com.nuvio.tv.profileManagerMock
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.sync.WatchProgressSyncService
import com.nuvio.tv.core.sync.WatchStateMutationStore
import com.nuvio.tv.core.sync.WatchedItemsSyncService
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.core.tracking.TrackingHistoryWriterRegistry
import com.nuvio.tv.core.tracking.TrackingProgressProvider
import com.nuvio.tv.core.tracking.TrackingProgressProviderRegistry
import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.data.local.WatchProgressPreferences
import com.nuvio.tv.data.local.WatchProgressSource
import com.nuvio.tv.data.local.WatchedItemsPreferences
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.repository.MetaRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class WatchProgressRepositoryProfileIsolationTest {
    @Test
    fun `explicit save writes and queues only its playback profile`() = runTest {
        val harness = harness(activeProfileId = 2)
        val progress = progress("item", position = 2_000L, duration = 10_000L)

        harness.repository.saveProgress(progress, profileId = 1, syncRemote = true)

        coVerify(exactly = 1) {
            harness.mutationStore.queueProgressUpserts(mapOf("item" to progress), 1)
        }
        coVerify(exactly = 1) {
            harness.progressPreferences.saveProgress(progress, profileId = 1)
        }
        coVerify(exactly = 0) {
            harness.progressPreferences.saveProgress(progress, profileId = 2)
        }
    }

    @Test
    fun `completion queues progress and watched mutations for one profile`() = runTest {
        val harness = harness(activeProfileId = 2)
        val progress = progress("item", position = 2_000L, duration = 10_000L)

        harness.repository.markAsCompleted(
            progress = progress,
            profileId = 1,
            broadcastTrackingHistory = false
        )

        coVerify(exactly = 1) {
            harness.mutationStore.queueProgressUpserts(
                match { entries ->
                    entries.keys == setOf("item") &&
                        entries.getValue("item").position == 10_000L &&
                        entries.getValue("item").duration == 10_000L
                },
                1
            )
        }
        coVerify(exactly = 1) {
            harness.mutationStore.queueWatchedUpserts(
                match { items -> items.single().contentId == "item" },
                1
            )
        }
        coVerify(exactly = 1) {
            harness.watchedPreferences.markAsWatched(
                match { it.contentId == "item" },
                profileId = 1
            )
        }
    }

    @Test
    fun `profile switch during delete key lookup cannot redirect local deletion`() = runTest {
        val harness = harness(activeProfileId = 1)
        val progress = progress("item", position = 2_000L, duration = 10_000L)
        coEvery { harness.progressPreferences.getAllRawEntries(1) } coAnswers {
            harness.activeProfile.value = 2
            mapOf("item" to progress)
        }

        harness.repository.removeProgress("item")

        coVerify(exactly = 1) {
            harness.mutationStore.queueProgressDeletes(listOf("item"), 1)
        }
        coVerify(exactly = 1) {
            harness.progressPreferences.removeProgress("item", null, null, 1)
        }
        coVerify(exactly = 0) {
            harness.progressPreferences.removeProgress("item", null, null, 2)
        }
    }

    @Test
    fun `optimistic watched toggle only applies to the profile that made it`() = runTest {
        val harness = harness(activeProfileId = 1)
        every { harness.progressPreferences.allProgress } returns flowOf(emptyList())
        every { harness.watchedPreferences.allItems } returns flowOf(emptyList())

        harness.repository.applyOptimisticWatchedMovie(setOf("tt0000001"), add = true)
        assertEquals(setOf("tt0000001"), harness.repository.observeWatchedMovieIds().first())

        harness.activeProfile.value = 2
        assertEquals(emptySet<String>(), harness.repository.observeWatchedMovieIds().first())

        harness.activeProfile.value = 1
        assertEquals(setOf("tt0000001"), harness.repository.observeWatchedMovieIds().first())
    }

    @Test
    fun `reverting an optimistic toggle after a profile switch clears it`() = runTest {
        val harness = harness(activeProfileId = 1)
        every { harness.progressPreferences.allProgress } returns flowOf(emptyList())
        every { harness.watchedPreferences.allItems } returns flowOf(emptyList())

        harness.repository.applyOptimisticWatchedMovie(setOf("tt0000001"), add = true)
        harness.activeProfile.value = 2
        harness.repository.revertOptimisticWatchedMovie(setOf("tt0000001"), add = true)

        harness.activeProfile.value = 1
        assertEquals(emptySet<String>(), harness.repository.observeWatchedMovieIds().first())
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun `progressProviderResolved only turns true after active provider id and state are published`() = runTest {
        val syncDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
        val activeProfile = MutableStateFlow(1)
        val profileManager = mockk<ProfileManager>()
        every { profileManager.activeProfileId } returns activeProfile

        val provider = mockk<com.nuvio.tv.core.tracking.TrackingProgressProvider>(relaxed = true) {
            every { providerId } returns com.nuvio.tv.core.tracking.TrackingProviderId.TRAKT
            every { isAuthenticated } returns MutableStateFlow(true)
            every { remoteProgressLoaded } returns MutableStateFlow(false)
            every { reportedWatchedMovieIds } returns MutableStateFlow(emptySet())
        }
        val traktSettings = mockk<TraktSettingsDataStore>(relaxed = true)
        every { traktSettings.watchProgressSource } returns MutableStateFlow(WatchProgressSource.TRAKT)

        val repository = WatchProgressRepositoryImpl(
            watchProgressPreferences = mockk(relaxed = true),
            traktSettingsDataStore = traktSettings,
            layoutPreferenceDataStore = mockk(relaxed = true),
            watchProgressSyncService = mockk(relaxed = true),
            watchedItemsPreferences = mockk(relaxed = true),
            watchedItemsSyncService = mockk(relaxed = true),
            authManager = mockk(relaxed = true),
            metaRepository = mockk(relaxed = true),
            tmdbService = mockk(relaxed = true),
            profileManager = profileManager,
            trackingProgressProviders = TrackingProgressProviderRegistry(setOf(provider)),
            trackingHistoryWriters = TrackingHistoryWriterRegistry(emptySet()),
            mutationStore = mockk(relaxed = true),
            serverWatched = mockk(relaxed = true),
            addonEventDispatcher = mockk(relaxed = true),
            syncDispatcher = syncDispatcher
        )

        var observedHasProviderOnResolve: Boolean? = null
        var observedRemoteLoadedOnResolve: Boolean? = null
        // Observe synchronously on the exact write that flips progressProviderResolved to true.
        val observerJob = backgroundScope.launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
            repository.progressProviderResolved.collect { resolved ->
                if (resolved) {
                    observedHasProviderOnResolve = repository.hasActiveTrackingProgressProvider()
                    observedRemoteLoadedOnResolve = repository.observeRemoteProgressLoaded().first()
                }
            }
        }

        org.junit.Assert.assertFalse(repository.progressProviderResolved.value)
        testScheduler.runCurrent()

        org.junit.Assert.assertTrue(repository.progressProviderResolved.value)
        assertEquals(
            "activeProgressProviderId must already be set at the exact instant progressProviderResolved flips true",
            true,
            observedHasProviderOnResolve
        )
        assertEquals(
            "activeProgressProviderState must already reflect provider at the exact instant progressProviderResolved flips true",
            false,
            observedRemoteLoadedOnResolve
        )
        observerJob.cancel()
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun `a local profile with the default source does not wait through the disconnect debounce again`() = runTest {
        val source = MutableStateFlow(WatchProgressSource.fromStorage(null))
        val settings = mockk<TraktSettingsDataStore>(relaxed = true) {
            every { watchProgressSource } returns source
            every { observeWatchProgressSource(1) } returns source
        }
        val trakt = traktProgressProviderMock(MutableStateFlow(false))
        every { trakt.isAuthenticated } returns MutableStateFlow(false)
        val repository = testWatchProgressRepository(
            settings, profileManagerMock(), setOf(trakt), kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
        )
        testScheduler.runCurrent()
        assertEquals(false, repository.progressProviderResolved.value)
        testScheduler.advanceTimeBy(100L)
        testScheduler.runCurrent()
        assertEquals(true, repository.progressProviderResolved.value)

        var loaded: Boolean? = null
        backgroundScope.launch { loaded = repository.observeRemoteProgressLoaded(1).first() }
        testScheduler.runCurrent()
        assertEquals(true, loaded)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun `a switch from local to Simkl waits for its connection and first remote load`() = runTest {
        val activeProfile = MutableStateFlow(1)
        val activeSource = MutableStateFlow(WatchProgressSource.NUVIO_SYNC)
        val settings = mockk<TraktSettingsDataStore> {
            every { watchProgressSource } returns activeSource
            every { observeWatchProgressSource(1) } returns flowOf(WatchProgressSource.NUVIO_SYNC)
            every { observeWatchProgressSource(3) } returns flowOf(WatchProgressSource.SIMKL)
        }
        val connected = MutableStateFlow(false)
        val simklLoaded = MutableStateFlow(false)
        val simkl = mockk<TrackingProgressProvider> {
            every { providerId } returns TrackingProviderId.SIMKL
            every { isAuthenticated } returns connected
            every { remoteProgressLoaded } returns simklLoaded
            every { reportedWatchedMovieIds } returns MutableStateFlow(emptySet())
        }
        val repository = testWatchProgressRepository(
            settings, profileManagerMock(activeProfile), setOf(simkl), kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
        )
        testScheduler.runCurrent()
        assertEquals(true, repository.observeRemoteProgressLoaded(1).first())

        activeProfile.value = 3
        activeSource.value = WatchProgressSource.SIMKL
        val observed = mutableListOf<Boolean>()
        backgroundScope.launch { repository.observeRemoteProgressLoaded(3).collect { observed += it } }
        testScheduler.advanceTimeBy(50L)
        testScheduler.runCurrent()
        assertEquals(listOf(false), observed)

        connected.value = true
        testScheduler.runCurrent()
        assertEquals(listOf(false), observed)
        simklLoaded.value = true
        testScheduler.runCurrent()
        assertEquals(listOf(false, true), observed)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun `remote progress for a profile counts as loaded only on that profile's own provider`() = runTest {
        val activeProfile = MutableStateFlow(1)
        val traktLoaded = MutableStateFlow(false)
        val activeSource = MutableStateFlow(WatchProgressSource.NUVIO_SYNC)
        val traktSettings = mockk<TraktSettingsDataStore>(relaxed = true) {
            every { watchProgressSource } returns activeSource
            every { observeWatchProgressSource(1) } returns MutableStateFlow(WatchProgressSource.NUVIO_SYNC)
            every { observeWatchProgressSource(3) } returns MutableStateFlow(WatchProgressSource.TRAKT)
        }
        val repository = testWatchProgressRepository(
            traktSettings, profileManagerMock(activeProfile), setOf(traktProgressProviderMock(traktLoaded)),
            kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
        )
        val profile1 = mutableListOf<Boolean>()
        val profile3 = mutableListOf<Boolean>()
        val unconfined = kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)
        backgroundScope.launch(unconfined) { repository.observeRemoteProgressLoaded(1).collect { profile1 += it } }
        backgroundScope.launch(unconfined) { repository.observeRemoteProgressLoaded(3).collect { profile3 += it } }
        testScheduler.advanceUntilIdle()
        assertEquals(true, profile1.last())
        assertEquals(false, profile3.last())

        activeProfile.value = 3
        testScheduler.advanceUntilIdle()
        assertEquals(false, profile1.last())
        assertEquals(false, profile3.last())
        assertEquals(true, repository.observeRemoteProgressLoaded().first())

        activeSource.value = WatchProgressSource.TRAKT
        testScheduler.advanceUntilIdle()
        assertEquals(false, profile3.last())

        traktLoaded.value = true
        testScheduler.advanceUntilIdle()
        assertEquals(true, profile3.last())
        assertEquals(false, profile1.last())
    }

    @Test
    fun `explicit profile saveProgressBatch writes only that profile while another is active`() = runTest {
        val harness = harness(activeProfileId = 2)
        val partial = progress("partial", position = 2_000L, duration = 10_000L)
        val completed = progress("completed", position = 9_500L, duration = 10_000L)

        harness.repository.saveProgressBatch(listOf(partial, completed), syncRemote = false, profileId = 1)

        coVerify(exactly = 1) { harness.progressPreferences.saveProgressBatch(listOf(partial, completed), 1) }
        coVerify(exactly = 1) { harness.watchedPreferences.markAsWatchedBatch(match { it.single().contentId == "completed" }, 1) }
        coVerify(exactly = 0) { harness.progressPreferences.saveProgressBatch(any(), neq(1)) }
        coVerify(exactly = 0) { harness.watchedPreferences.markAsWatchedBatch(any(), neq(1)) }
    }

    @Test
    fun `explicit profile saveProgressBatch lands in that profile's real stores while another is active`() = runTest {
        val harness = harness(activeProfileId = 2, realStores = true)

        harness.repository.saveProgressBatch(
            listOf(progress("partial", position = 2_000L, duration = 10_000L), progress("completed", position = 9_500L, duration = 10_000L)),
            syncRemote = false, profileId = 1
        )

        assertEquals(setOf("partial", "completed"), harness.progressPreferences.getAllRawEntries(profileId = 1).values.mapTo(mutableSetOf()) { it.contentId })
        assertEquals(emptyMap<String, WatchProgress>(), harness.progressPreferences.getAllRawEntries(profileId = 2))
        assertEquals(listOf("completed"), harness.watchedPreferences.observeAllItems(1).first().map { it.contentId })
        assertEquals(emptyList<String>(), harness.watchedPreferences.observeAllItems(2).first().map { it.contentId })
    }

    private fun harness(activeProfileId: Int, realStores: Boolean = false): Harness {
        val activeProfile = MutableStateFlow(activeProfileId)
        val profileManager = mockk<ProfileManager>()
        every { profileManager.activeProfileId } returns activeProfile

        val factory = if (realStores) inMemoryStoreFactory() else null
        val progressPreferences = if (factory != null) WatchProgressPreferences(factory, profileManager) else {
            mockk<WatchProgressPreferences>(relaxed = true).also { coEvery { it.getAllRawEntries(any()) } returns emptyMap() }
        }
        val watchedPreferences = if (factory != null) WatchedItemsPreferences(factory, profileManager) else mockk<WatchedItemsPreferences>(relaxed = true)
        val mutationStore = mockk<WatchStateMutationStore>(relaxed = true)
        val authManager = mockk<AuthManager>(relaxed = true)
        every { authManager.isAuthenticated } returns false
        val traktSettings = mockk<TraktSettingsDataStore>(relaxed = true)
        every { traktSettings.watchProgressSource } returns MutableStateFlow(WatchProgressSource.NUVIO_SYNC)

        val repository = WatchProgressRepositoryImpl(
            watchProgressPreferences = progressPreferences,
            traktSettingsDataStore = traktSettings,
            layoutPreferenceDataStore = mockk<LayoutPreferenceDataStore>(relaxed = true),
            watchProgressSyncService = mockk<WatchProgressSyncService>(relaxed = true),
            watchedItemsPreferences = watchedPreferences,
            watchedItemsSyncService = mockk<WatchedItemsSyncService>(relaxed = true),
            authManager = authManager,
            metaRepository = mockk<MetaRepository>(relaxed = true),
            tmdbService = mockk<TmdbService>(relaxed = true),
            profileManager = profileManager,
            trackingProgressProviders = TrackingProgressProviderRegistry(emptySet()),
            trackingHistoryWriters = TrackingHistoryWriterRegistry(emptySet()),
            mutationStore = mutationStore,
            serverWatched = mockk(relaxed = true),
            addonEventDispatcher = mockk(relaxed = true)
        )
        return Harness(
            repository = repository,
            activeProfile = activeProfile,
            progressPreferences = progressPreferences,
            watchedPreferences = watchedPreferences,
            mutationStore = mutationStore
        )
    }

    private fun progress(contentId: String, position: Long, duration: Long) = WatchProgress(
        contentId = contentId,
        contentType = "movie",
        name = contentId,
        poster = null,
        backdrop = null,
        logo = null,
        videoId = contentId,
        season = null,
        episode = null,
        episodeTitle = null,
        position = position,
        duration = duration,
        lastWatched = 100L
    )

    private data class Harness(
        val repository: WatchProgressRepositoryImpl,
        val activeProfile: MutableStateFlow<Int>,
        val progressPreferences: WatchProgressPreferences,
        val watchedPreferences: WatchedItemsPreferences,
        val mutationStore: WatchStateMutationStore
    )
}
