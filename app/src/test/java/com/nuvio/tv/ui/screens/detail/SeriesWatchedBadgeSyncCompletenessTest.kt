package com.nuvio.tv.ui.screens.detail

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.nuvio.tv.TestPreferencesStore
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.tracking.TrackingHistoryWriterRegistry
import com.nuvio.tv.core.tracking.TrackingProgressProvider
import com.nuvio.tv.core.tracking.TrackingProgressProviderRegistry
import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.data.local.WatchProgressSource
import com.nuvio.tv.data.local.WatchedSeriesStateHolder
import com.nuvio.tv.data.repository.WatchProgressRepositoryImpl
import com.nuvio.tv.data.simkl.SimklAuthState
import com.nuvio.tv.data.simkl.SimklAuthStorage
import com.nuvio.tv.data.simkl.SimklSnapshotProjection
import com.nuvio.tv.data.simkl.SimklSyncRepository
import com.nuvio.tv.data.simkl.SimklSyncState
import com.nuvio.tv.data.simkl.SimklTrackingProgressProvider
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

/**
 * Details' series badge sync against the real progress repository, watched-series holder and Simkl provider:
 * it never waits forever, adds a badge whatever the provider's state, and removes one or gives a fresh
 * deadline only once the profile's own provider has finished its first load.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SeriesWatchedBadgeSyncCompletenessTest {
    private val feature = "watched_series_cache"
    private val idsKey = stringSetPreferencesKey("fully_watched_ids")
    private val revalidateKey = stringPreferencesKey("revalidate_after")
    private val activeProfileIds = MutableStateFlow(1)
    private val stores = ConcurrentHashMap<Int, DataStore<Preferences>>()
    private val factory = mockk<ProfileDataStoreFactory> {
        every { get(any(), feature) } answers { stores.computeIfAbsent(firstArg<Int>()) { TestPreferencesStore() } }
        every { isProfileDeleted(any()) } returns false
    }
    private val profileManager = mockk<ProfileManager> {
        every { activeProfileId } returns activeProfileIds
        every { activeProfileReady } returns MutableStateFlow(true)
    }

    /** The active profile's progress source as the settings store holds it: after a switch, the previous profile's until reloaded. */
    private val activeProfileSource = MutableStateFlow(WatchProgressSource.NUVIO_SYNC)
    /** Each profile's own stored progress source. */
    private val storedSources = ConcurrentHashMap<Int, MutableStateFlow<WatchProgressSource>>()
    private val settings = mockk<TraktSettingsDataStore>(relaxed = true) {
        every { watchProgressSource } returns activeProfileSource
        every { observeWatchProgressSource(any()) } answers {
            storedSources.computeIfAbsent(firstArg<Int>()) { MutableStateFlow(WatchProgressSource.NUVIO_SYNC) }
        }
    }

    private val simklSync = MutableStateFlow(SimklSyncState())
    private val simkl = SimklTrackingProgressProvider(
        syncRepository = mockk<SimklSyncRepository>(relaxed = true) {
            every { state } returns simklSync
            every { projection } returns MutableStateFlow(SimklSnapshotProjection.Empty)
        },
        apiClient = mockk(relaxed = true),
        authStorage = mockk<SimklAuthStorage>(relaxed = true) {
            every { state } returns MutableStateFlow(SimklAuthState(isAuthenticated = true))
        },
        layoutPreferences = mockk<LayoutPreferenceDataStore>(relaxed = true) {
            every { nextUpFromFurthestEpisode } returns MutableStateFlow(false)
        },
        settingsDataStore = settings
    )

    private val traktLoaded = MutableStateFlow(false)
    private val trakt = mockk<TrackingProgressProvider>(relaxed = true) {
        every { providerId } returns TrackingProviderId.TRAKT
        every { isAuthenticated } returns MutableStateFlow(true)
        every { remoteProgressLoaded } returns traktLoaded
        every { reportedWatchedMovieIds } returns MutableStateFlow(emptySet())
    }

    private fun source(profileId: Int, source: WatchProgressSource) {
        storedSources.computeIfAbsent(profileId) { MutableStateFlow(source) }.value = source
    }

    private fun saved(vararg ids: String): Preferences =
        preferencesOf(idsKey to ids.toSet(), intPreferencesKey("validation_reset_version") to 1)

    private fun TestScope.repository() = WatchProgressRepositoryImpl(
        watchProgressPreferences = mockk(relaxed = true),
        traktSettingsDataStore = settings,
        layoutPreferenceDataStore = mockk(relaxed = true),
        watchProgressSyncService = mockk(relaxed = true),
        watchedItemsPreferences = mockk(relaxed = true),
        watchedItemsSyncService = mockk(relaxed = true),
        authManager = mockk(relaxed = true),
        metaRepository = mockk(relaxed = true),
        tmdbService = mockk(relaxed = true),
        profileManager = profileManager,
        trackingProgressProviders = TrackingProgressProviderRegistry(setOf(simkl, trakt)),
        trackingHistoryWriters = TrackingHistoryWriterRegistry(emptySet()),
        mutationStore = mockk(relaxed = true),
        serverWatched = mockk(relaxed = true),
        addonEventDispatcher = mockk(relaxed = true),
        syncDispatcher = StandardTestDispatcher(testScheduler)
    )

    private fun TestScope.newHolder() =
        WatchedSeriesStateHolder(factory, profileManager, StandardTestDispatcher(testScheduler))

    /** Details' scope. Unlike `backgroundScope`, its work counts as foreground for `advanceUntilIdle`. */
    private fun TestScope.screenScope() = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))

    private suspend fun storedIds(profileId: Int): Set<String>? = factory.get(profileId, feature).data.first()[idsKey]

    private suspend fun storedDeadlines(profileId: Int): String? =
        factory.get(profileId, feature).data.first()[revalidateKey]

    private fun badge(id: String, allWatched: Boolean, profileId: Int) =
        SeriesWatchedBadge(setOf(id), allWatched, episodesProfileId = profileId)

    @Test
    fun `a mark while Simkl reports an error still badges the series and the sync ends`() = runTest {
        // Simkl is the source and connected, but its refresh failed (e.g. offline): its remote progress never
        // counts as loaded.
        source(1, WatchProgressSource.SIMKL)
        activeProfileSource.value = WatchProgressSource.SIMKL
        simklSync.value = SimklSyncState(hasLoaded = true, errorMessage = "offline")
        stores[1] = TestPreferencesStore(saved("tt_a"))
        val repository = repository()
        val holder = newHolder()
        val screen = screenScope()
        val sync = SeriesWatchedBadgeSync(screen, profileManager, holder, repository)
        advanceUntilIdle()
        assertFalse(repository.observeRemoteProgressLoaded(1).first())

        // Every episode is marked watched on Details.
        sync.sync { badge("tt_x", allWatched = true, profileId = 1) }
        advanceUntilIdle()

        assertEquals(setOf("tt_a", "tt_x"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a", "tt_x"), storedIds(1))
        assertTrue("the sync is still waiting", screen.coroutineContext.job.children.none { it.isActive })
        screen.cancel()
    }

    @Test
    fun `before the provider's first load a sync neither removes a badge nor gives a fresh deadline`() = runTest {
        // Simkl is the source and its first load is not in: Details shows the local episodes only.
        source(1, WatchProgressSource.SIMKL)
        activeProfileSource.value = WatchProgressSource.SIMKL
        simklSync.value = SimklSyncState(isLoading = true)
        stores[1] = TestPreferencesStore(saved("tt_a", "tt_x"))
        val repository = repository()
        val holder = newHolder()
        val screen = screenScope()
        val sync = SeriesWatchedBadgeSync(screen, profileManager, holder, repository)
        advanceUntilIdle()

        // Not every local episode of the badged tt_x is watched.
        sync.sync { badge("tt_x", allWatched = false, profileId = 1) }
        advanceUntilIdle()
        assertEquals(setOf("tt_a", "tt_x"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a", "tt_x"), storedIds(1))
        assertFalse(holder.hasBeenValidated("tt_x"))

        // Another series is marked fully watched: it is badged, without a deadline, so Home still re-checks it.
        sync.sync { badge("tt_y", allWatched = true, profileId = 1) }
        advanceUntilIdle()
        assertEquals(setOf("tt_a", "tt_x", "tt_y"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a", "tt_x", "tt_y"), storedIds(1))
        assertFalse(holder.hasBeenValidated("tt_y"))
        assertEquals(null, storedDeadlines(1))

        // Simkl's first load lands and tt_x is still not fully watched: now it is removed and re-validated.
        simklSync.value = SimklSyncState(hasLoaded = true)
        sync.sync { badge("tt_x", allWatched = false, profileId = 1) }
        advanceUntilIdle()
        assertEquals(setOf("tt_a", "tt_y"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a", "tt_y"), storedIds(1))
        assertTrue(holder.isSeriesValidationFresh("tt_x"))
        screen.cancel()
    }

    @Test
    fun `a profile whose own provider is not resolved yet gets no removal though profile 1's resolved to none`() =
        runTest {
            // Profile 3 is a Trakt user and active; profile 1 is local. The settings store still holds profile 1's
            // source, so the active provider resolved to none, from profile 1's settings.
            activeProfileIds.value = 3
            source(1, WatchProgressSource.NUVIO_SYNC)
            source(3, WatchProgressSource.TRAKT)
            activeProfileSource.value = WatchProgressSource.NUVIO_SYNC
            stores[3] = TestPreferencesStore(saved("tt_a", "tt_x"))
            val repository = repository()
            val holder = newHolder()
            val screen = screenScope()
            val sync = SeriesWatchedBadgeSync(screen, profileManager, holder, repository)
            advanceUntilIdle()
            // The profile-blind signals read as resolved and loaded, from profile 1's provider.
            assertTrue(repository.progressProviderResolved.value)
            assertTrue(repository.observeRemoteProgressLoaded().first())

            // Profile 3's episodes on screen are its local ones: not every episode of tt_x is watched.
            sync.sync { badge("tt_x", allWatched = false, profileId = 3) }
            advanceUntilIdle()
            assertEquals(setOf("tt_a", "tt_x"), holder.fullyWatchedSeriesIds.value)
            assertEquals(setOf("tt_a", "tt_x"), storedIds(3))
            assertFalse(holder.hasBeenValidated("tt_x"))

            // Profile 3's source is read, Trakt is its provider and Trakt's first load lands: the removal goes through.
            activeProfileSource.value = WatchProgressSource.TRAKT
            traktLoaded.value = true
            sync.sync { badge("tt_x", allWatched = false, profileId = 3) }
            advanceUntilIdle()
            assertEquals(setOf("tt_a"), holder.fullyWatchedSeriesIds.value)
            assertEquals(setOf("tt_a"), storedIds(3))
            screen.cancel()
        }

    @Test
    fun `a local non-default profile gets the removal at once`() = runTest {
        activeProfileIds.value = 3
        source(1, WatchProgressSource.NUVIO_SYNC)
        source(3, WatchProgressSource.NUVIO_SYNC)
        stores[3] = TestPreferencesStore(saved("tt_a", "tt_x"))
        val repository = repository()
        val holder = newHolder()
        val screen = screenScope()
        val sync = SeriesWatchedBadgeSync(screen, profileManager, holder, repository)
        advanceUntilIdle()

        sync.sync { badge("tt_x", allWatched = false, profileId = 3) }
        advanceTimeBy(1_000)
        runCurrent()

        assertEquals(setOf("tt_a"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a"), storedIds(3))
        assertTrue(holder.isSeriesValidationFresh("tt_x"))
        screen.cancel()
    }
}
