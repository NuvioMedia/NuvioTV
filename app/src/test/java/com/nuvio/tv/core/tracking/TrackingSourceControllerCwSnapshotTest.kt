package com.nuvio.tv.core.tracking

import com.nuvio.tv.TestPreferencesStore
import com.nuvio.tv.data.local.ContinueWatchingEnrichmentCache
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.data.local.WATCHED_SERIES_IDS_KEY
import com.nuvio.tv.data.local.WatchProgressSource
import com.nuvio.tv.data.local.WatchedItemsPreferences
import com.nuvio.tv.data.local.WatchedSeriesStateHolder
import com.nuvio.tv.data.local.savedWatchedPrefs
import com.nuvio.tv.data.local.watchedSeriesFactory
import com.nuvio.tv.profileManagerMock
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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
        val settings = mockk<TraktSettingsDataStore>(relaxed = true) { coEvery { getWatchProgressSource(1) } returns WatchProgressSource.NUVIO_SYNC }
        val provider = mockk<TrackingProgressProvider>(relaxed = true) { every { providerId } returns TrackingProviderId.TRAKT }
        val cwCache = mockk<ContinueWatchingEnrichmentCache>(relaxed = true) {
            coEvery { saveNextUpSnapshot(any(), any(), 1) } coAnswers { activeProfile.value = 2; Unit }
        }
        val holder = mockk<WatchedSeriesStateHolder>(relaxed = true)
        val watchedItems = mockk<WatchedItemsPreferences>(relaxed = true)

        controller(activeProfile, settings, setOf(provider), watchedItems, holder, cwCache)
            .selectWatchProgressSource(WatchProgressSource.TRAKT)

        verify(exactly = 1) { holder.clearStoredIds(1) }
        verify(exactly = 0) { holder.clearStoredIds(neq(1)) }
        coVerify(exactly = 0) { watchedItems.clearAllKeepingPendingProviderMarks(any()) }
        coVerify(exactly = 0) { provider.refresh(any()) }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `badge ids Home stores during the provider's clears are cleared too`() = runTest {
        val (store, holder, provider, ctrl) = traktSelection(MutableStateFlow(1)) {
            it.updateWithValidation(setOf("tt_watched"), setOf("tt_watched"), profileId = 1)
        }

        ctrl.selectWatchProgressSource(WatchProgressSource.TRAKT)
        advanceUntilIdle()

        assertEquals(emptySet<String>(), holder.fullyWatchedSeriesIds.value)
        assertEquals(emptySet<String>(), store.value[WATCHED_SERIES_IDS_KEY])
        coVerify(exactly = 1) { provider.refresh(any()) }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `badge ids Home stores during the provider's clears are cleared even when the profile switches right after`() = runTest {
        val activeProfile = MutableStateFlow(1)
        val (store, _, provider, ctrl) = traktSelection(activeProfile) {
            it.updateWithValidation(setOf("tt_watched"), setOf("tt_watched"), profileId = 1)
            activeProfile.value = 2
        }

        ctrl.selectWatchProgressSource(WatchProgressSource.TRAKT)
        advanceUntilIdle()

        assertEquals(emptySet<String>(), store.value[WATCHED_SERIES_IDS_KEY])
        coVerify(exactly = 0) { provider.refresh(any()) }
    }

    private data class TraktSelection(
        val store: TestPreferencesStore,
        val holder: WatchedSeriesStateHolder,
        val provider: TrackingProgressProvider,
        val controller: TrackingSourceController
    )

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun TestScope.traktSelection(
        activeProfile: MutableStateFlow<Int>,
        onClear: (WatchedSeriesStateHolder) -> Unit
    ): TraktSelection {
        val profile1Store = TestPreferencesStore(savedWatchedPrefs(setOf("tt_watched")))
        val holder = WatchedSeriesStateHolder(
            watchedSeriesFactory(mutableMapOf(1 to profile1Store)),
            profileManagerMock(activeProfile),
            StandardTestDispatcher(testScheduler)
        )
        advanceUntilIdle()
        assertEquals(setOf("tt_watched"), holder.fullyWatchedSeriesIds.value)
        val settings = mockk<TraktSettingsDataStore>(relaxed = true) { coEvery { getWatchProgressSource(1) } returns WatchProgressSource.NUVIO_SYNC }
        val provider = mockk<TrackingProgressProvider>(relaxed = true) {
            every { providerId } returns TrackingProviderId.TRAKT
            every { clearsLocalProgressOnSelection } returns false
        }
        val watchedItems = mockk<WatchedItemsPreferences>(relaxed = true) {
            coEvery { clearAllKeepingPendingProviderMarks(1) } answers { onClear(holder) }
        }
        return TraktSelection(profile1Store, holder, provider, controller(activeProfile, settings, setOf(provider), watchedItems, holder))
    }
}
