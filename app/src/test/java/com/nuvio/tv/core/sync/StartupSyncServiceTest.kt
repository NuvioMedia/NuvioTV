package com.nuvio.tv.core.sync

import com.nuvio.tv.data.local.PluginSyncProfile
import com.nuvio.tv.data.local.AddonUpdate
import com.nuvio.tv.data.local.AddonSnapshot
import com.nuvio.tv.data.local.StartupSyncState
import com.nuvio.tv.domain.model.AccountSession
import com.nuvio.tv.domain.model.AuthState
import com.nuvio.tv.domain.model.LibrarySourceMode
import com.nuvio.tv.domain.model.UserProfile
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StartupSyncServiceTest {
    private val auth = MutableStateFlow<AuthState>(AuthState.FullAccount("user", "user@example.com"))
    private val activeId = MutableStateFlow(2)
    private val ready = MutableStateFlow(true)
    private val profilePulls = mutableListOf<Int>()
    private val settings = mutableListOf<Pair<String, Int>>()
    private val plugins = mutableListOf<Int?>()
    private val completed = mutableListOf<Int>()
    private val credentials = mutableListOf<Int>()
    private val appliedAddons = mutableListOf<List<String>>()
    private val dispatcher = StandardTestDispatcher()

    @Test
    fun `remote deletion of the active profile restores primary settings and plugins without a selection`() = runTest(dispatcher) {
        withService(onProfiles = { activeId.value = 1 }) {
            advanceUntilIdle()
            assertEquals(listOf(2, 1), profilePulls)
            assertEquals(listOf("user" to 1), settings)
            assertEquals(listOf(1), plugins)
            assertEquals(listOf(1), completed)
        }
    }

    @Test
    fun `a delayed fallback can skip straight to another locally selected profile`() = runTest(dispatcher) {
        withService(removedSecondary = true) {
            runCurrent()
            assertTrue(settings.isEmpty())
            activeId.value = 1
            activeId.value = 4
            advanceUntilIdle()
            assertEquals(listOf(2, 4), profilePulls)
            assertEquals(listOf("user" to 4), settings)
            assertEquals(listOf(4), completed)
        }
    }

    @Test
    fun `a fallback arriving after the timeout still syncs without a selection`() = runTest(dispatcher) {
        withService(removedSecondary = true) {
            advanceUntilIdle()
            assertTrue(testScheduler.currentTime >= 2_000L)
            assertTrue(settings.isEmpty())
            assertTrue(completed.isEmpty())
            activeId.value = 1
            advanceUntilIdle()
            assertEquals(listOf("user" to 1), settings)
            assertEquals(listOf(1), completed)
        }
    }

    @Test
    fun `a refresh returning to the same session retries a pull interrupted by loading`() = runTest(dispatcher) {
        val release = CompletableDeferred<Unit>()
        withService(onAddons = { release.await() }) {
            runCurrent()
            auth.value = AuthState.Loading
            runCurrent()
            release.complete(Unit)
            runCurrent()
            assertTrue(completed.isEmpty())
            auth.value = AuthState.FullAccount("user", "user@example.com")
            advanceUntilIdle()
            assertEquals(listOf(2, 2), profilePulls)
            assertEquals(listOf(2), completed)
        }
    }

    @Test
    fun `a new account signing in during a pull gets its own startup sync`() = runTest(dispatcher) {
        val release = CompletableDeferred<Unit>()
        withService(onProfiles = { release.await() }) {
            runCurrent()
            assertEquals(listOf(2), profilePulls)
            auth.value = AuthState.FullAccount("next", "next@example.com")
            runCurrent()
            release.complete(Unit)
            advanceUntilIdle()
            assertEquals(listOf("next" to 2), settings)
            assertEquals(listOf(2), plugins)
        }
    }

    @Test
    fun `cold start waits for the persisted profile before syncing`() = runTest(dispatcher) {
        activeId.value = 1
        ready.value = false
        withService {
            runCurrent()
            assertTrue(profilePulls.isEmpty())
            activeId.value = 2
            ready.value = true
            advanceUntilIdle()
            assertEquals(listOf("user" to 2), settings)
            assertEquals(listOf(2), plugins)
        }
    }

    @Test
    fun `an explicit request can retry a failed settings pull immediately`() = runTest(dispatcher) {
        withService(settingsResult = {
            if (settings.size == 1) Result.failure(java.io.IOException("offline")) else Result.success(false)
        }) { service ->
            advanceUntilIdle()
            assertTrue(completed.isEmpty())
            assertEquals(listOf(2), plugins)
            service.requestSyncNow()
            advanceUntilIdle()
            assertEquals(listOf("user" to 2, "user" to 2), settings)
            assertEquals(listOf(2), completed)
        }
    }

    @Test
    fun `a queued selection retries settings when the first request fails`() = runTest(dispatcher) {
        val release = CompletableDeferred<Unit>()
        withService(onSettings = { release.await() }, settingsResult = {
            if (settings.size == 1) Result.failure(java.io.IOException("offline")) else Result.success(true)
        }) { service ->
            runCurrent()
            service.requestSyncNow()
            release.complete(Unit)
            advanceUntilIdle()
            assertEquals(listOf("user" to 2, "user" to 2), settings)
            assertEquals(listOf(2), completed)
        }
    }

    @Test
    fun `a locally superseded addon list keeps plugins available without marking a full sync`() = runTest(dispatcher) {
        withService(addonApplied = false) {
            advanceUntilIdle()
            assertTrue(completed.isEmpty())
            assertEquals(listOf(2), plugins)
        }
    }

    @Test
    fun `sign out cancels a delayed fallback before the old profile flow catches up`() = runTest(dispatcher) {
        withService(removedSecondary = true) {
            advanceUntilIdle()
            auth.value = AuthState.SignedOut
            runCurrent()
            activeId.value = 1
            advanceUntilIdle()
            assertEquals(listOf(2), profilePulls)
            assertTrue(settings.isEmpty())
        }
    }

    @Test
    fun `a selection during addon download discards the old list and syncs the selected profile once`() = runTest(dispatcher) {
        val release = CompletableDeferred<Unit>()
        withService(onAddons = { release.await() }) { service ->
            runCurrent()
            activeId.value = 1
            service.requestSyncNow()
            runCurrent()
            release.complete(Unit)
            advanceUntilIdle()
            assertEquals(listOf(2, 1), profilePulls)
            assertEquals(listOf(listOf("https://example.org/1")), appliedAddons)
            assertEquals(listOf(1), completed)
            assertEquals(listOf(1), plugins)
        }
    }

    @Test
    fun `returning to a profile after its addon result was discarded still runs a fresh pull`() = runTest(dispatcher) {
        val addons = CompletableDeferred<Unit>()
        val collections = CompletableDeferred<Unit>()
        withService(onAddons = { addons.await() }, onCollections = { collections.await() }) { service ->
            runCurrent()
            activeId.value = 1
            service.requestSyncNow()
            addons.complete(Unit)
            runCurrent()
            assertTrue(appliedAddons.isEmpty())
            activeId.value = 2
            service.requestSyncNow()
            collections.complete(Unit)
            advanceUntilIdle()
            assertEquals(listOf(listOf("https://example.org/2")), appliedAddons)
            assertEquals(listOf(2), completed)
            assertEquals(listOf(2), plugins)
        }
    }

    @Test
    fun `switching during settings skips remaining work and does not mark the old profile synced`() = runTest(dispatcher) {
        withService(onSettings = { activeId.value = 1 }) {
            advanceUntilIdle()
            assertEquals(listOf("user" to 2, "user" to 1), settings)
            assertEquals(listOf(1), credentials)
            assertEquals(listOf(1), completed)
            assertEquals(listOf(1), plugins)
        }
    }

    private fun withService(
        removedSecondary: Boolean = false,
        addonApplied: Boolean = true,
        onProfiles: suspend () -> Unit = {},
        onSettings: suspend () -> Unit = {},
        settingsResult: () -> Result<Boolean> = { Result.success(true) },
        onAddons: suspend () -> Unit = {},
        onCollections: suspend () -> Unit = {},
        test: (StartupSyncService) -> Unit
    ) {
        val primary = UserProfile(1, "Primary", "#123456")
        val secondary = UserProfile(2, "Secondary", "#345678")
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val service = StartupSyncService(
                scope = scope,
                authManager = mockk {
                    every { authState } returns this@StartupSyncServiceTest.auth
                    every { isAuthenticated } answers { this@StartupSyncServiceTest.auth.value is AuthState.FullAccount }
                },
                profileManager = mockk {
                    every { activeProfileId } returns activeId
                    every { activeProfileReady } returns ready
                    every { activeProfile } answers { if (activeId.value == 1) primary else secondary.copy(id = activeId.value) }
                    coEvery { currentPersistedActiveProfileId() } answers {
                        if (removedSecondary && activeId.value == 2) 1 else activeId.value
                    }
                },
                profileSyncService = mockk {
                    coEvery { pullFromRemote() } coAnswers {
                        profilePulls += activeId.value
                        onProfiles()
                        Result.success(if (removedSecondary || activeId.value == 1) listOf(primary) else listOf(primary, secondary))
                    }
                },
                profileSettingsSyncService = mockk {
                    coEvery { pullStartupSettings(any(), any()) } coAnswers {
                        settings += firstArg<AccountSession>().userId to secondArg<Int>()
                        onSettings()
                        settingsResult()
                    }
                },
                pluginSyncService = mockk {
                    coEvery { getRemoteRepoUrls() } coAnswers {
                        plugins += PluginSyncProfile.current()
                        Result.success(emptyList())
                    }
                },
                startupSyncPreferences = mockk(relaxUnitFun = true) {
                    coEvery { getState(any()) } returns StartupSyncState(null, 0L, false)
                    coEvery { markFullPull(any(), any(), any()) } answers { completed += firstArg<Int>() }
                },
                providerCredentialSyncService = mockk {
                    coEvery { syncFromRemote(any()) } answers {
                        credentials += firstArg<Int>()
                        Result.success(false)
                    }
                },
                addonSyncService = mockk {
                    coEvery { getRemoteAddons(any()) } coAnswers {
                        val id = firstArg<Int>()
                        val account = requireNotNull(auth.value.session)
                        onAddons()
                        val local = AddonSnapshot(emptyList(), emptyMap(), emptyMap())
                        Result.success(RemoteAddons(account, id, id, local, listOf("https://example.org/$id"), emptyMap(), emptyMap()))
                    }
                },
                collectionSyncService = mockk {
                    coEvery { pullFromRemote(any()) } coAnswers {
                        onCollections()
                        Result.success(false)
                    }
                },
                homeCatalogSettingsSyncService = mockk { coEvery { pullFromRemote(any()) } returns Result.success(false) },
                watchProgressSyncService = mockk { coEvery { shouldUseSupabaseWatchProgressSync(any()) } returns false },
                libraryRepository = mockk(relaxUnitFun = true) { every { sourceMode } returns flowOf(LibrarySourceMode.TRAKT) },
                librarySyncService = mockk(),
                watchedItemsSyncService = mockk(),
                pluginManager = mockk(relaxed = true),
                addonRepository = mockk(relaxUnitFun = true) {
                    coEvery { reconcileWithRemoteAddonUrls(any()) } answers {
                        if (addonApplied) appliedAddons += firstArg<RemoteAddons>().urls
                        AddonUpdate(applied = addonApplied)
                    }
                },
                watchProgressRepository = mockk(relaxUnitFun = true),
                watchProgressPreferences = mockk(),
                cwEnrichmentCache = mockk()
            )
            test(service)
        } finally {
            scope.cancel()
        }
    }
}
