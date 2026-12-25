package com.nuvio.tv.core.tracking

import android.os.SystemClock
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.core.sync.AddonSyncService
import com.nuvio.tv.core.sync.CollectionSyncService
import com.nuvio.tv.core.sync.HomeCatalogSettingsSyncService
import com.nuvio.tv.core.sync.ProfileSettingsSyncService
import com.nuvio.tv.core.sync.ProfileSyncService
import com.nuvio.tv.core.sync.ProviderCredentialSyncService
import com.nuvio.tv.core.sync.StartupSyncService
import com.nuvio.tv.core.sync.WatchProgressRemoteSyncResult
import com.nuvio.tv.core.sync.WatchProgressSyncService
import com.nuvio.tv.core.sync.WatchedItemsRemoteSyncResult
import com.nuvio.tv.core.sync.WatchedItemsSyncService
import com.nuvio.tv.data.local.StartupSyncPreferences
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.data.local.WatchProgressSource
import com.nuvio.tv.data.repository.LibraryRepositoryImpl
import com.nuvio.tv.domain.model.AuthState
import com.nuvio.tv.domain.model.LibrarySourceMode
import com.nuvio.tv.inMemoryStoreFactory
import com.nuvio.tv.profileManagerMock
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

class TrackingSourceNuvioSyncPullTest {

    private val clock = AtomicLong(1_000_000L)

    @Volatile
    private var source = WatchProgressSource.TRAKT

    private val auth = mockk<AuthManager>(relaxed = true) {
        every { authState } returns MutableStateFlow(AuthState.FullAccount("user", "user@example.com"))
        every { isAuthenticated } returns false
    }
    private val profileSettingsSync = mockk<ProfileSettingsSyncService>(relaxed = true) {
        // The cloud copy keeps naming Trakt until the new source is pushed.
        coEvery { pullCurrentProfileFromRemote() } coAnswers {
            source = WatchProgressSource.TRAKT
            Result.success(true)
        }
    }
    private val watchProgressSync = mockk<WatchProgressSyncService>(relaxed = true) {
        coEvery { shouldUseSupabaseWatchProgressSync(any()) } answers { source == WatchProgressSource.NUVIO_SYNC }
        coEvery { syncSnapshotFromRemote(any()) } returns
            Result.success(WatchProgressRemoteSyncResult(1, 0, usedSnapshot = true, preservedLocalItems = false))
    }
    private val watchedItemsSync = mockk<WatchedItemsSyncService>(relaxed = true) {
        coEvery { syncSnapshotFromRemote(any()) } returns
            Result.success(WatchedItemsRemoteSyncResult(1, 0, usedSnapshot = true, preservedLocalItems = false))
    }

    @Before
    fun setUp() {
        mockkStatic(SystemClock::class)
        every { SystemClock.elapsedRealtime() } answers { clock.get() }
    }

    @After
    fun tearDown() {
        unmockkStatic(SystemClock::class)
    }

    @Test
    fun `choosing Nuvio Sync is not undone by the cloud settings that still name Trakt`() =
        assertNuvioSyncLoads(sinceFullPullMs = 60_000L)

    @Test
    fun `choosing Nuvio Sync right after a full pull still loads its progress`() =
        assertNuvioSyncLoads(sinceFullPullMs = 5_000L)

    private fun assertNuvioSyncLoads(sinceFullPullMs: Long) = runBlocking<Unit> {
        val controller = controller(startupSync())
        // The startup pull reads this last, once its own time is recorded.
        verify(timeout = 5_000) { auth.isAuthenticated }
        coVerify(exactly = 0) { watchProgressSync.syncSnapshotFromRemote(any()) }
        clock.addAndGet(sinceFullPullMs)

        controller.selectWatchProgressSource(WatchProgressSource.NUVIO_SYNC)

        coVerify(timeout = 5_000, exactly = 1) { watchProgressSync.syncSnapshotFromRemote(1) }
        coVerify(exactly = 1) { profileSettingsSync.pullCurrentProfileFromRemote() }
        assertEquals(WatchProgressSource.NUVIO_SYNC, source)
    }

    private fun controller(startupSync: StartupSyncService): TrackingSourceController {
        val settings = mockk<TraktSettingsDataStore>(relaxed = true) {
            coEvery { getWatchProgressSource(1) } answers { source }
            coEvery { setWatchProgressSource(any(), 1) } answers { source = firstArg() }
        }
        return TrackingSourceController(
            settings, TrackingProgressProviderRegistry(emptySet()), TrackingLibraryProviderRegistry(emptySet()),
            startupSync, mockk(relaxed = true), mockk(relaxed = true), watchedItemsSync,
            mockk(relaxed = true), mockk(relaxed = true), profileManagerMock()
        )
    }

    private fun startupSync() = StartupSyncService(
        authManager = auth,
        pluginSyncService = mockk(relaxed = true),
        addonSyncService = mockk<AddonSyncService>(relaxed = true) {
            coEvery { getRemoteAddonUrls() } returns Result.success(emptyList())
        },
        collectionSyncService = mockk<CollectionSyncService>(relaxed = true) {
            coEvery { pullFromRemote() } returns Result.success(false)
        },
        homeCatalogSettingsSyncService = mockk<HomeCatalogSettingsSyncService>(relaxed = true) {
            coEvery { pullFromRemote() } returns Result.success(false)
        },
        watchProgressSyncService = watchProgressSync,
        librarySyncService = mockk(relaxed = true),
        watchedItemsSyncService = watchedItemsSync,
        profileSettingsSyncService = profileSettingsSync,
        providerCredentialSyncService = mockk<ProviderCredentialSyncService>(relaxed = true) {
            coEvery { syncFromRemote(any()) } returns Result.success(false)
        },
        profileSyncService = mockk<ProfileSyncService>(relaxed = true) {
            coEvery { pullFromRemote(any()) } returns Result.success(emptyList())
        },
        pluginManager = mockk(relaxed = true),
        addonRepository = mockk(relaxed = true),
        watchProgressRepository = mockk(relaxed = true),
        libraryRepository = mockk<LibraryRepositoryImpl>(relaxed = true) {
            every { sourceMode } returns flowOf(LibrarySourceMode.TRAKT)
        },
        watchProgressPreferences = mockk(relaxed = true),
        profileManager = profileManagerMock(),
        startupSyncPreferences = StartupSyncPreferences(inMemoryStoreFactory()),
        cwEnrichmentCache = mockk(relaxed = true)
    )
}
