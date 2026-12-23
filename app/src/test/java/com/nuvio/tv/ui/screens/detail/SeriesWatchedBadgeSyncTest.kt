package com.nuvio.tv.ui.screens.detail

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import com.nuvio.tv.TestPreferencesStore
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.HookedPreferencesStore
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.data.local.WATCHED_SERIES_FEATURE
import com.nuvio.tv.data.local.WATCHED_SERIES_IDS_KEY
import com.nuvio.tv.data.local.WATCHED_SERIES_REVALIDATE_KEY
import com.nuvio.tv.data.local.WatchProgressSource
import com.nuvio.tv.data.local.WatchedSeriesStateHolder
import com.nuvio.tv.data.local.savedWatchedPrefs
import com.nuvio.tv.data.local.testWatchProgressRepository
import com.nuvio.tv.data.local.traktProgressProviderMock
import com.nuvio.tv.data.local.watchedSeriesFactory
import com.nuvio.tv.data.repository.WatchProgressRepositoryImpl
import com.nuvio.tv.data.simkl.SimklAuthState
import com.nuvio.tv.data.simkl.SimklAuthStorage
import com.nuvio.tv.data.simkl.SimklSnapshotProjection
import com.nuvio.tv.data.simkl.SimklSyncRepository
import com.nuvio.tv.data.simkl.SimklSyncSnapshot
import com.nuvio.tv.data.simkl.SimklSyncState
import com.nuvio.tv.data.simkl.SimklTrackingProgressProvider
import com.nuvio.tv.domain.repository.WatchProgressRepository
import com.nuvio.tv.profileManagerMock
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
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

@OptIn(ExperimentalCoroutinesApi::class)
class SeriesWatchedBadgeSyncTest {
    private val activeProfileIds = MutableStateFlow(1)
    private val ready = MutableStateFlow(true)
    private val stores = ConcurrentHashMap<Int, DataStore<Preferences>>()
    private val factory = watchedSeriesFactory(stores)
    private val profileManager = profileManagerMock(activeProfileIds, ready)

    private val remoteProgressLoaded = MutableStateFlow(true)
    private val progress = mockk<WatchProgressRepository> {
        every { observeRemoteProgressLoaded(any<Int>()) } answers {
            val pid = firstArg<Int>()
            combine(remoteProgressLoaded, activeProfileIds) { loaded, active -> loaded && active == pid }
        }
    }

    private val activeProfileSource = MutableStateFlow(WatchProgressSource.NUVIO_SYNC)
    private val storedSources = ConcurrentHashMap<Int, MutableStateFlow<WatchProgressSource>>()
    private val settings = mockk<TraktSettingsDataStore>(relaxed = true) {
        every { watchProgressSource } returns activeProfileSource
        every { observeWatchProgressSource(any()) } answers {
            storedSources.computeIfAbsent(firstArg<Int>()) { MutableStateFlow(WatchProgressSource.NUVIO_SYNC) }
        }
    }
    private val simklSync = MutableStateFlow(SimklSyncState())
    private val simkl = SimklTrackingProgressProvider(
        mockk<SimklSyncRepository>(relaxed = true) {
            every { state } returns simklSync
            every { projection } returns MutableStateFlow(SimklSnapshotProjection.Empty)
        },
        mockk(relaxed = true),
        mockk<SimklAuthStorage>(relaxed = true) { every { state } returns MutableStateFlow(SimklAuthState(isAuthenticated = true)) },
        mockk<LayoutPreferenceDataStore>(relaxed = true) { every { nextUpFromFurthestEpisode } returns MutableStateFlow(false) },
        settings
    )
    private val traktLoaded = MutableStateFlow(false)
    private val trakt = traktProgressProviderMock(traktLoaded)

    private fun source(profileId: Int, source: WatchProgressSource) {
        storedSources.computeIfAbsent(profileId) { MutableStateFlow(source) }.value = source
    }

    private fun TestScope.newHolder(pm: ProfileManager = profileManager) =
        WatchedSeriesStateHolder(factory, pm, StandardTestDispatcher(testScheduler))

    private fun TestScope.screenScope() = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
    private suspend fun storedIds(profileId: Int): Set<String>? = factory.get(profileId, WATCHED_SERIES_FEATURE).data.first()[WATCHED_SERIES_IDS_KEY]
    private suspend fun storedDeadlines(profileId: Int): String? = factory.get(profileId, WATCHED_SERIES_FEATURE).data.first()[WATCHED_SERIES_REVALIDATE_KEY]
    private fun badge(id: String, allWatched: Boolean, profileId: Int) = SeriesWatchedBadge(setOf(id), allWatched, episodesProfileId = profileId)

    @Test
    fun `a newer sync cancels the one still waiting, so an older result never lands`() = runTest {
        val store = HookedPreferencesStore(savedWatchedPrefs(setOf("tt_a")), holdFirstRead = true).also { stores[1] = it }
        val holder = newHolder()
        val sync = SeriesWatchedBadgeSync(screenScope(), profileManager, holder, progress)
        var olderEvaluations = 0

        sync.sync { olderEvaluations++; badge("tt_x", allWatched = true, profileId = 1) }
        runCurrent()
        sync.sync { badge("tt_x", allWatched = false, profileId = 1) }
        store.releaseFirstRead()
        advanceUntilIdle()

        assertEquals(0, olderEvaluations)
        assertEquals(setOf("tt_a"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a"), storedIds(1))
    }

    @Test
    fun `a profile switch ends the provider readiness wait`() = runTest {
        stores[1] = TestPreferencesStore(savedWatchedPrefs(setOf("tt_a")))
        val holder = newHolder()
        val screen = screenScope()
        val sync = SeriesWatchedBadgeSync(screen, profileManager, holder, progress)
        remoteProgressLoaded.value = false
        var evaluations = 0

        sync.sync { evaluations++; badge("tt_x", allWatched = false, profileId = 1) }
        runCurrent()
        assertTrue(screen.coroutineContext.job.children.any { it.isActive })

        activeProfileIds.value = 2
        runCurrent()

        assertEquals(0, evaluations)
        assertTrue(screen.coroutineContext.job.children.none { it.isActive })
        screen.cancel()
    }

    @Test
    fun `a switch cancels a silent provider after the interim badge`() = runTest {
        every { progress.observeRemoteProgressLoaded(1) } returns kotlinx.coroutines.flow.MutableSharedFlow<Boolean>()
        val holder = newHolder()
        val screen = screenScope()
        val sync = SeriesWatchedBadgeSync(screen, profileManager, holder, progress)
        sync.sync { badge("tt_x", allWatched = true, profileId = 1) }
        advanceTimeBy(SeriesWatchedBadgeSync.COMPLETE_EPISODES_WAIT_MS)
        runCurrent()
        assertEquals(setOf("tt_x"), holder.fullyWatchedSeriesIds.value)
        assertTrue(screen.coroutineContext.job.children.any { it.isActive })

        activeProfileIds.value = 2
        runCurrent()
        assertTrue(screen.coroutineContext.job.children.none { it.isActive })
        screen.cancel()
    }

    @Test
    fun `a sync requested before readiness writes to the resolved profile`() = runTest {
        ready.value = false
        stores[3] = TestPreferencesStore(savedWatchedPrefs(setOf("tt_a")))
        val holder = newHolder()
        val sync = SeriesWatchedBadgeSync(screenScope(), profileManager, holder, progress)

        sync.sync { badge("tt_x", allWatched = true, profileId = 3) }
        runCurrent()
        activeProfileIds.value = 3
        ready.value = true
        advanceUntilIdle()

        assertEquals(setOf("tt_a", "tt_x"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a", "tt_x"), storedIds(3))
        assertTrue(stores[1] == null || storedIds(1) == null)
    }

    @Test
    fun `a badge computed from the default profile's episodes is not written to the resolved profile`() = runTest {
        ready.value = false
        stores[3] = TestPreferencesStore(savedWatchedPrefs(setOf("tt_a", "tt_x")))
        val holder = newHolder()
        val sync = SeriesWatchedBadgeSync(screenScope(), profileManager, holder, progress)

        sync.sync { badge("tt_x", allWatched = false, profileId = 1) }
        runCurrent()
        activeProfileIds.value = 3
        ready.value = true
        advanceUntilIdle()

        assertEquals(setOf("tt_a", "tt_x"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a", "tt_x"), storedIds(3))

        sync.sync { badge("tt_x", allWatched = false, profileId = 3) }
        advanceUntilIdle()

        assertEquals(setOf("tt_a"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a"), storedIds(3))
    }

    @Test
    fun `a write for another series that lands between the sync's read and its write is kept`() = runTest {
        stores[1] = TestPreferencesStore(savedWatchedPrefs(setOf("tt_a")))
        val hookedActive = ReadHookStateFlow(MutableStateFlow(1))
        val hookedPm = profileManagerMock(hookedActive, ready)
        val holder = newHolder(hookedPm)
        val sync = SeriesWatchedBadgeSync(screenScope(), hookedPm, holder, progress)
        advanceUntilIdle()

        sync.sync {
            hookedActive.onNextRead = { holder.updateIds(1) { it + "tt_home" } }
            badge("tt_x", allWatched = true, profileId = 1)
        }
        advanceUntilIdle()

        assertEquals(setOf("tt_a", "tt_home", "tt_x"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a", "tt_home", "tt_x"), storedIds(1))
    }

    @Test
    fun `the first remote load wakes the pending sync and evaluates the latest episodes once`() = runTest {
        val ids = setOf("tt_a", "tt_x")
        stores[1] = TestPreferencesStore(savedWatchedPrefs(ids))
        val holder = newHolder()
        val sync = SeriesWatchedBadgeSync(screenScope(), profileManager, holder, progress)
        var evaluations = 0
        var allWatched = false
        remoteProgressLoaded.value = false

        sync.sync {
            evaluations++
            badge("tt_x", allWatched, profileId = 1)
        }
        runCurrent()
        advanceTimeBy(SeriesWatchedBadgeSync.COMPLETE_EPISODES_WAIT_MS - 1)
        assertEquals(0, evaluations)
        assertEquals(ids, storedIds(1))

        allWatched = true
        remoteProgressLoaded.value = true
        runCurrent()
        assertEquals(1, evaluations)
        assertEquals(ids, holder.fullyWatchedSeriesIds.value)
        assertEquals(ids, storedIds(1))
    }

    @Test
    fun `a timeout re-add drops the permanent deadline of a badge Home removed`() = runTest {
        stores[1] = TestPreferencesStore(savedWatchedPrefs(setOf("tt_x")))
        val holder = newHolder()
        runCurrent()
        holder.updateWithValidation(emptySet(), setOf("tt_x"), mapOf("tt_x" to Long.MAX_VALUE), profileId = 1)
        assertTrue(holder.isSeriesValidationFresh("tt_x"))
        remoteProgressLoaded.value = false
        val screen = screenScope()
        val sync = SeriesWatchedBadgeSync(screen, profileManager, holder, progress)

        sync.sync { badge("tt_x", allWatched = true, profileId = 1) }
        advanceTimeBy(SeriesWatchedBadgeSync.COMPLETE_EPISODES_WAIT_MS)
        runCurrent()

        assertEquals(setOf("tt_x"), holder.fullyWatchedSeriesIds.value)
        assertFalse(holder.hasBeenValidated("tt_x"))
        assertFalse(storedDeadlines(1).orEmpty().contains("tt_x"))
        screen.cancel()
    }

    @Test
    fun `a timeout add before the holder loads drops only that series' saved deadline`() = runTest {
        val saved = savedWatchedPrefs(setOf("tt_a"), mapOf("tt_a" to Long.MAX_VALUE, "tt_x" to Long.MAX_VALUE))
        val store = HookedPreferencesStore(saved, holdFirstRead = true).also { stores[1] = it }
        val holder = newHolder()
        remoteProgressLoaded.value = false
        val screen = screenScope()
        val sync = SeriesWatchedBadgeSync(screen, profileManager, holder, progress)

        sync.sync { badge("tt_x", allWatched = true, profileId = 1) }
        advanceTimeBy(SeriesWatchedBadgeSync.COMPLETE_EPISODES_WAIT_MS)
        runCurrent()
        assertEquals(setOf("tt_x"), holder.fullyWatchedSeriesIds.value)
        store.releaseFirstRead()
        runCurrent()

        assertEquals(setOf("tt_a", "tt_x"), holder.fullyWatchedSeriesIds.value)
        assertFalse(holder.hasBeenValidated("tt_x"))
        assertTrue(holder.isSeriesValidationFresh("tt_a"))
        assertFalse(storedDeadlines(1).orEmpty().contains("tt_x"))
        screen.cancel()
    }

    @Test
    fun `a switch away and back ending the wait for saved ids does not count as a load`() = runTest {
        val store = HookedPreferencesStore(savedWatchedPrefs(setOf("tt_x")), holdFirstRead = true).also { stores[1] = it }
        val active = ReadHookStateFlow(activeProfileIds)
        // Drive the load explicitly so the follower cannot consume the read hook or cancel the read.
        val holder = newHolder(profileManagerMock(active, ready = MutableStateFlow(false)))
        val sync = SeriesWatchedBadgeSync(screenScope(), profileManagerMock(active), holder, progress)
        var evaluations = 0
        launch { holder.loadFromDisk(1) }
        sync.sync { evaluations++; badge("tt_x", allWatched = false, profileId = 1) }
        runCurrent()
        assertEquals(1, store.reads)

        // awaitLoaded sees 2 in the flow, then the very next synchronous profile check sees 1 again.
        active.onNextRead = { activeProfileIds.value = 1 }
        activeProfileIds.value = 2
        runCurrent()
        assertEquals(1, activeProfileIds.value)
        assertEquals(0, evaluations)

        store.releaseFirstRead()
        runCurrent()
        assertEquals(1, evaluations)
        assertEquals(emptySet<String>(), holder.fullyWatchedSeriesIds.value)
        assertEquals(emptySet<String>(), storedIds(1))
        assertTrue(holder.isSeriesValidationFresh("tt_x"))
    }

    @Test
    fun `a late holder load re-evaluates the screen after the interim add`() = runTest {
        val store = HookedPreferencesStore(savedWatchedPrefs(setOf("tt_a")), holdFirstRead = true).also { stores[1] = it }
        val holder = newHolder()
        val sync = SeriesWatchedBadgeSync(screenScope(), profileManager, holder, progress)
        var allWatched = true
        sync.sync { badge("tt_x", allWatched, profileId = 1) }
        advanceTimeBy(SeriesWatchedBadgeSync.COMPLETE_EPISODES_WAIT_MS)
        runCurrent()
        assertEquals(setOf("tt_x"), holder.fullyWatchedSeriesIds.value)
        assertFalse(holder.hasBeenValidated("tt_x"))

        allWatched = false
        store.releaseFirstRead()
        runCurrent()
        assertEquals(setOf("tt_a"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a"), storedIds(1))
        assertTrue(holder.isSeriesValidationFresh("tt_x"))
    }

    @Test
    fun `before the provider's first load a sync neither removes a badge nor gives a fresh deadline`() = runTest {
        source(1, WatchProgressSource.SIMKL)
        activeProfileSource.value = WatchProgressSource.SIMKL
        simklSync.value = SimklSyncState(isLoading = true, hasLoaded = true)
        stores[1] = TestPreferencesStore(savedWatchedPrefs(setOf("tt_a", "tt_x")))
        val (repository, holder, screen, sync) = detailsSync()

        sync.sync { badge("tt_x", allWatched = false, profileId = 1) }
        advanceUntilIdle()
        assertEquals(setOf("tt_a", "tt_x"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a", "tt_x"), storedIds(1))
        assertFalse(holder.hasBeenValidated("tt_x"))

        sync.sync { badge("tt_y", allWatched = true, profileId = 1) }
        advanceTimeBy(SeriesWatchedBadgeSync.COMPLETE_EPISODES_WAIT_MS - 1)
        assertEquals(setOf("tt_a", "tt_x"), holder.fullyWatchedSeriesIds.value)
        advanceUntilIdle()
        assertEquals(setOf("tt_a", "tt_x", "tt_y"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a", "tt_x", "tt_y"), storedIds(1))
        assertFalse(holder.hasBeenValidated("tt_y"))
        assertEquals(null, storedDeadlines(1))
        assertTrue("the sync must keep waiting", screen.coroutineContext.job.children.any { it.isActive })

        simklSync.value = SimklSyncState(hasLoaded = true, errorMessage = "offline")
        assertFalse(repository.observeRemoteProgressLoaded(1).first())

        simklSync.value = SimklSyncState(
            snapshot = SimklSyncSnapshot(isInitialized = true, lastCheckedAtEpochMs = 1L),
            hasLoaded = true
        )
        runCurrent()
        assertTrue(screen.coroutineContext.job.children.none { it.isActive })
        assertEquals(setOf("tt_a", "tt_x", "tt_y"), holder.fullyWatchedSeriesIds.value)
        sync.sync { badge("tt_x", allWatched = false, profileId = 1) }
        advanceUntilIdle()
        assertEquals(setOf("tt_a", "tt_y"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a", "tt_y"), storedIds(1))
        assertTrue(holder.isSeriesValidationFresh("tt_x"))
        screen.cancel()
    }

    @Test
    fun `a profile waits past the timeout for its own provider and removes the badge without another sync`() = runTest {
        activeProfileIds.value = 3
        source(1, WatchProgressSource.NUVIO_SYNC)
        source(3, WatchProgressSource.TRAKT)
        activeProfileSource.value = WatchProgressSource.NUVIO_SYNC
        stores[3] = TestPreferencesStore(savedWatchedPrefs(setOf("tt_a", "tt_x")))
        val (repository, holder, screen, sync) = detailsSync()
        assertTrue(repository.progressProviderResolved.value)
        assertTrue(repository.observeRemoteProgressLoaded().first())

        sync.sync { badge("tt_x", allWatched = false, profileId = 3) }
        advanceUntilIdle()
        assertEquals(setOf("tt_a", "tt_x"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a", "tt_x"), storedIds(3))
        assertFalse(holder.hasBeenValidated("tt_x"))

        activeProfileSource.value = WatchProgressSource.TRAKT
        runCurrent()
        assertEquals(setOf("tt_a", "tt_x"), holder.fullyWatchedSeriesIds.value)
        traktLoaded.value = true
        runCurrent()
        assertEquals(setOf("tt_a"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a"), storedIds(3))
        assertTrue(holder.isSeriesValidationFresh("tt_x"))
        screen.cancel()
    }

    @Test
    fun `a local non-default profile gets the removal at once`() = runTest {
        activeProfileIds.value = 3
        source(3, WatchProgressSource.NUVIO_SYNC)
        stores[3] = TestPreferencesStore(savedWatchedPrefs(setOf("tt_a", "tt_x")))
        val (_, holder, screen, sync) = detailsSync()

        sync.sync { badge("tt_x", allWatched = false, profileId = 3) }
        advanceTimeBy(1_000)
        runCurrent()

        assertEquals(setOf("tt_a"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a"), storedIds(3))
        assertTrue(holder.isSeriesValidationFresh("tt_x"))
        screen.cancel()
    }

    private data class DetailsSync(
        val repository: WatchProgressRepositoryImpl,
        val holder: WatchedSeriesStateHolder,
        val screen: CoroutineScope,
        val sync: SeriesWatchedBadgeSync
    )

    private fun TestScope.detailsSync(): DetailsSync {
        val repo = testWatchProgressRepository(settings, profileManager, setOf(simkl, trakt), StandardTestDispatcher(testScheduler))
        val holder = newHolder()
        val screen = screenScope()
        return DetailsSync(repo, holder, screen, SeriesWatchedBadgeSync(screen, profileManager, holder, repo)).also { advanceUntilIdle() }
    }

    private class ReadHookStateFlow(private val backing: MutableStateFlow<Int>) : StateFlow<Int> by backing {
        var onNextRead: (() -> Unit)? = null
        override val value: Int
            get() {
                val hook = onNextRead; onNextRead = null; hook?.invoke()
                return backing.value
            }
    }
}
