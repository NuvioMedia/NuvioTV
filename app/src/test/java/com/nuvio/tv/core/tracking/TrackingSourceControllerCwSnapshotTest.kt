package com.nuvio.tv.core.tracking

import com.nuvio.tv.data.local.ContinueWatchingEnrichmentCache
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.data.local.WatchProgressSource
import com.nuvio.tv.data.local.WatchedItemsPreferences
import com.nuvio.tv.data.local.WatchedSeriesStateHolder
import com.nuvio.tv.profileManagerMock
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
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
}
