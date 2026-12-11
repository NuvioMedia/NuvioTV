package com.nuvio.tv.core.tracking

import com.nuvio.tv.TestPreferencesStore
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.ContinueWatchingEnrichmentCache
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.data.local.WatchProgressSource
import com.nuvio.tv.data.local.WatchedItemsPreferences
import com.nuvio.tv.data.local.WatchedSeriesStateHolder
import com.nuvio.tv.profileManagerMock
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class TrackingSourceControllerCwSnapshotTest {

    @Test
    fun `a switch right after the source is stored or between the two clears still clears that profile's CW snapshots`() = runTest {
        for (switchMidClear in listOf(false, true)) {
            val activeProfile = MutableStateFlow(1)
            var storedSource = WatchProgressSource.TRAKT
            val settings = mockk<TraktSettingsDataStore>(relaxed = true) {
                coEvery { getWatchProgressSource(1) } answers { storedSource }
                coEvery { setWatchProgressSource(any(), 1) } answers {
                    storedSource = firstArg()
                    if (!switchMidClear) activeProfile.value = 2
                }
            }
            val cwCache = mockk<ContinueWatchingEnrichmentCache>(relaxed = true)
            if (switchMidClear) {
                coEvery { cwCache.saveInProgressSnapshot(any(), any(), any()) } coAnswers { activeProfile.value = 2 }
            }

            controller(activeProfile, settings, cwCache = cwCache).selectWatchProgressSource(WatchProgressSource.NUVIO_SYNC)

            org.junit.Assert.assertEquals(WatchProgressSource.NUVIO_SYNC, storedSource)
            coVerify(exactly = 1) { cwCache.saveInProgressSnapshot(emptyList(), true, 1) }
            coVerify(exactly = 1) { cwCache.saveNextUpSnapshot(emptyList(), true, 1) }
            coVerify(exactly = 0) { cwCache.saveInProgressSnapshot(any(), any(), neq(1)) }
            coVerify(exactly = 0) { cwCache.saveNextUpSnapshot(any(), any(), neq(1)) }
        }
    }

    @Test
    fun `selecting a provider does not refresh it once another profile is active`() = runTest {
        val activeProfile = MutableStateFlow(1)
        val settings = mockk<TraktSettingsDataStore>(relaxed = true) { coEvery { getWatchProgressSource(1) } returns WatchProgressSource.NUVIO_SYNC }
        val provider = mockk<TrackingProgressProvider>(relaxed = true) { every { providerId } returns TrackingProviderId.TRAKT }
        val watchedItems = mockk<WatchedItemsPreferences>(relaxed = true) {
            coEvery { clearAllKeepingPendingProviderMarks(1) } answers { activeProfile.value = 2 }
        }

        controller(activeProfile, settings, setOf(provider), watchedItems).selectWatchProgressSource(WatchProgressSource.TRAKT)

        coVerify(exactly = 1) { watchedItems.clearAllKeepingPendingProviderMarks(1) }
        coVerify(exactly = 0) { provider.refresh(any()) }
    }

    private fun controller(
        activeProfile: MutableStateFlow<Int>,
        settings: TraktSettingsDataStore,
        providers: Set<TrackingProgressProvider> = emptySet(),
        watchedItems: WatchedItemsPreferences = mockk(relaxed = true),
        holder: WatchedSeriesStateHolder = mockk(relaxed = true),
        cwCache: ContinueWatchingEnrichmentCache = mockk(relaxed = true)
    ) = TrackingSourceController(
        settings, TrackingProgressProviderRegistry(providers), TrackingLibraryProviderRegistry(emptySet()),
        mockk(relaxed = true), watchedItems, mockk(relaxed = true), mockk(relaxed = true),
        holder, cwCache, profileManagerMock(activeProfile)
    )

    @Test
    fun `a switch while the CW snapshots are cleared still clears the selecting profile's stored badge ids`() = runTest {
        val activeProfile = MutableStateFlow(1)
        val settings = mockk<TraktSettingsDataStore>(relaxed = true)
        coEvery { settings.getWatchProgressSource(1) } returns WatchProgressSource.NUVIO_SYNC
        val provider = mockk<TrackingProgressProvider>(relaxed = true)
        every { provider.providerId } returns TrackingProviderId.TRAKT
        // The switch to profile 2 lands while profile 1's Next Up snapshot is cleared, before the
        // controller checks the active profile.
        val cwCache = mockk<ContinueWatchingEnrichmentCache>(relaxed = true)
        coEvery { cwCache.saveNextUpSnapshot(any(), any(), 1) } coAnswers {
            activeProfile.value = 2
            Unit
        }
        val holder = mockk<WatchedSeriesStateHolder>(relaxed = true)
        val watchedItems = mockk<WatchedItemsPreferences>(relaxed = true)
        val controller = TrackingSourceController(
            settings, TrackingProgressProviderRegistry(setOf(provider)), TrackingLibraryProviderRegistry(emptySet()),
            mockk(relaxed = true), watchedItems, mockk(relaxed = true), mockk(relaxed = true),
            holder, cwCache, mockk<ProfileManager> { every { activeProfileId } returns activeProfile }
        )

        controller.selectWatchProgressSource(WatchProgressSource.TRAKT)

        // Profile 1's badge ids were built from the source it just left.
        io.mockk.verify(exactly = 1) { holder.clearStoredIds(1) }
        io.mockk.verify(exactly = 0) { holder.clearStoredIds(neq(1)) }
        // The provider clears and the refresh still run only while profile 1 is active.
        coVerify(exactly = 0) { watchedItems.clearAllKeepingPendingProviderMarks(any()) }
        coVerify(exactly = 0) { provider.refresh(any()) }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `selecting a provider clears the selecting profile's stored badge ids even after a switch`() = runTest {
        val activeProfile = MutableStateFlow(1)
        val idsKey = stringSetPreferencesKey("fully_watched_ids")
        val profile1Store = TestPreferencesStore(
            preferencesOf(idsKey to setOf("tt_watched"), intPreferencesKey("validation_reset_version") to 1)
        )
        val factory = mockk<ProfileDataStoreFactory> {
            every { get(1, "watched_series_cache") } returns profile1Store
            every { get(2, "watched_series_cache") } returns TestPreferencesStore()
            every { isProfileDeleted(any()) } returns false
        }
        val profileManager = mockk<ProfileManager> {
            every { activeProfileId } returns activeProfile
            every { activeProfileReady } returns MutableStateFlow(true)
        }
        val holder = WatchedSeriesStateHolder(factory, profileManager, StandardTestDispatcher(testScheduler))
        advanceUntilIdle()
        assertEquals(setOf("tt_watched"), holder.fullyWatchedSeriesIds.value)
        val settings = mockk<TraktSettingsDataStore>(relaxed = true)
        coEvery { settings.getWatchProgressSource(1) } returns WatchProgressSource.NUVIO_SYNC
        val provider = mockk<TrackingProgressProvider>(relaxed = true)
        every { provider.providerId } returns TrackingProviderId.TRAKT
        every { provider.clearsLocalProgressOnSelection } returns false
        // The switch to profile 2 lands while profile 1's watched items are cleared.
        val watchedItems = mockk<WatchedItemsPreferences>(relaxed = true)
        coEvery { watchedItems.clearAllKeepingPendingProviderMarks(1) } answers { activeProfile.value = 2 }
        val controller = TrackingSourceController(
            settings, TrackingProgressProviderRegistry(setOf(provider)), TrackingLibraryProviderRegistry(emptySet()),
            mockk(relaxed = true), watchedItems, mockk(relaxed = true), mockk(relaxed = true),
            holder, mockk(relaxed = true), profileManager
        )

        controller.selectWatchProgressSource(WatchProgressSource.TRAKT)
        advanceUntilIdle()

        // Profile 1's badges were built from the source it just left; they must not come back on its Home.
        assertEquals(emptySet<String>(), profile1Store.value[idsKey])
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `badge ids Home stores during the provider's clears are cleared too`() = runTest {
        val activeProfile = MutableStateFlow(1)
        val idsKey = stringSetPreferencesKey("fully_watched_ids")
        val profile1Store = TestPreferencesStore(
            preferencesOf(idsKey to setOf("tt_watched"), intPreferencesKey("validation_reset_version") to 1)
        )
        val factory = mockk<ProfileDataStoreFactory> {
            every { get(1, "watched_series_cache") } returns profile1Store
            every { isProfileDeleted(any()) } returns false
        }
        val profileManager = mockk<ProfileManager> {
            every { activeProfileId } returns activeProfile
            every { activeProfileReady } returns MutableStateFlow(true)
        }
        val holder = WatchedSeriesStateHolder(factory, profileManager, StandardTestDispatcher(testScheduler))
        advanceUntilIdle()
        assertEquals(setOf("tt_watched"), holder.fullyWatchedSeriesIds.value)
        val settings = mockk<TraktSettingsDataStore>(relaxed = true)
        coEvery { settings.getWatchProgressSource(1) } returns WatchProgressSource.NUVIO_SYNC
        val provider = mockk<TrackingProgressProvider>(relaxed = true)
        every { provider.providerId } returns TrackingProviderId.TRAKT
        every { provider.clearsLocalProgressOnSelection } returns false
        // Home's pipeline, still on the previous source's progress, stores its badge ids again while profile 1's
        // watched items are cleared.
        val watchedItems = mockk<WatchedItemsPreferences>(relaxed = true)
        coEvery { watchedItems.clearAllKeepingPendingProviderMarks(1) } answers {
            holder.updateWithValidation(setOf("tt_watched"), setOf("tt_watched"), profileId = 1)
        }
        val controller = TrackingSourceController(
            settings, TrackingProgressProviderRegistry(setOf(provider)), TrackingLibraryProviderRegistry(emptySet()),
            mockk(relaxed = true), watchedItems, mockk(relaxed = true), mockk(relaxed = true),
            holder, mockk(relaxed = true), profileManager
        )

        controller.selectWatchProgressSource(WatchProgressSource.TRAKT)
        advanceUntilIdle()

        assertEquals(emptySet<String>(), holder.fullyWatchedSeriesIds.value)
        assertEquals(emptySet<String>(), profile1Store.value[idsKey])
        coVerify(exactly = 1) { provider.refresh(any()) }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `badge ids Home stores during the provider's clears are cleared even when the profile switches right after`() =
        runTest {
            val activeProfile = MutableStateFlow(1)
            val idsKey = stringSetPreferencesKey("fully_watched_ids")
            val profile1Store = TestPreferencesStore(
                preferencesOf(idsKey to setOf("tt_watched"), intPreferencesKey("validation_reset_version") to 1)
            )
            val factory = mockk<ProfileDataStoreFactory> {
                every { get(1, "watched_series_cache") } returns profile1Store
                every { get(2, "watched_series_cache") } returns TestPreferencesStore()
                every { isProfileDeleted(any()) } returns false
            }
            val profileManager = mockk<ProfileManager> {
                every { activeProfileId } returns activeProfile
                every { activeProfileReady } returns MutableStateFlow(true)
            }
            val holder = WatchedSeriesStateHolder(factory, profileManager, StandardTestDispatcher(testScheduler))
            advanceUntilIdle()
            val settings = mockk<TraktSettingsDataStore>(relaxed = true)
            coEvery { settings.getWatchProgressSource(1) } returns WatchProgressSource.NUVIO_SYNC
            val provider = mockk<TrackingProgressProvider>(relaxed = true)
            every { provider.providerId } returns TrackingProviderId.TRAKT
            every { provider.clearsLocalProgressOnSelection } returns false
            // While profile 1's watched items are cleared, Home's pipeline, still on the previous source's progress,
            // stores its badge ids again; then the user switches to profile 2, in that order.
            val watchedItems = mockk<WatchedItemsPreferences>(relaxed = true)
            coEvery { watchedItems.clearAllKeepingPendingProviderMarks(1) } answers {
                holder.updateWithValidation(setOf("tt_watched"), setOf("tt_watched"), profileId = 1)
                activeProfile.value = 2
            }
            val controller = TrackingSourceController(
                settings, TrackingProgressProviderRegistry(setOf(provider)), TrackingLibraryProviderRegistry(emptySet()),
                mockk(relaxed = true), watchedItems, mockk(relaxed = true), mockk(relaxed = true),
                holder, mockk(relaxed = true), profileManager
            )

            controller.selectWatchProgressSource(WatchProgressSource.TRAKT)
            advanceUntilIdle()

            // Profile 1's badges were built from the source it just left; they must not come back on its Home.
            assertEquals(emptySet<String>(), profile1Store.value[idsKey])
            // The provider refreshes the active profile, now profile 2: it is not refreshed for profile 1.
            coVerify(exactly = 0) { provider.refresh(any()) }
        }
}
