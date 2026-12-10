package com.nuvio.tv.core.tracking

import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.ContinueWatchingEnrichmentCache
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.data.local.WatchProgressSource
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Test

class TrackingSourceControllerCwSnapshotTest {
    @Test
    fun `selecting a progress source clears the CW snapshots of the selecting profile even if it switches mid-clear`() = runTest {
        val activeProfile = MutableStateFlow(1)
        var storedSource = WatchProgressSource.TRAKT
        val settings = mockk<TraktSettingsDataStore>(relaxed = true)
        coEvery { settings.getWatchProgressSource(1) } answers { storedSource }
        coEvery { settings.setWatchProgressSource(any(), 1) } answers { storedSource = firstArg() }
        val cwCache = mockk<ContinueWatchingEnrichmentCache>(relaxed = true)
        // The user switches to profile 2 while profile 1's in-progress snapshot is being cleared.
        coEvery { cwCache.saveInProgressSnapshot(any(), any(), any()) } coAnswers {
            activeProfile.value = 2
            Unit
        }
        val controller = TrackingSourceController(
            settings, TrackingProgressProviderRegistry(emptySet()), TrackingLibraryProviderRegistry(emptySet()),
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            mockk(relaxed = true), cwCache, mockk<ProfileManager> { every { activeProfileId } returns activeProfile }
        )

        controller.selectWatchProgressSource(WatchProgressSource.NUVIO_SYNC)

        coVerify(exactly = 1) { cwCache.saveInProgressSnapshot(emptyList(), true, 1) }
        coVerify(exactly = 1) { cwCache.saveNextUpSnapshot(emptyList(), true, 1) }
        coVerify(exactly = 0) { cwCache.saveInProgressSnapshot(any(), any(), neq(1)) }
        coVerify(exactly = 0) { cwCache.saveNextUpSnapshot(any(), any(), neq(1)) }
    }
}
