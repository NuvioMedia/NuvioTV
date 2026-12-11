package com.nuvio.tv.ui.screens.detail

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.nuvio.tv.TestPreferencesStore
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import com.nuvio.tv.data.local.WatchedSeriesStateHolder
import com.nuvio.tv.domain.repository.WatchProgressRepository
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

/**
 * Details' series badge sync: one at a time, for the resolved profile, from the episodes as they are once its
 * provider's first load is in and its ids are loaded. [SeriesWatchedBadgeSyncCompletenessTest] covers the
 * sync with the real repository and provider states.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SeriesWatchedBadgeSyncTest {
    private val feature = "watched_series_cache"
    private val idsKey = stringSetPreferencesKey("fully_watched_ids")
    private val activeProfileIds = MutableStateFlow(1)
    private val ready = MutableStateFlow(true)
    private val stores = ConcurrentHashMap<Int, DataStore<Preferences>>()
    private val factory = mockk<ProfileDataStoreFactory> {
        every { get(any(), feature) } answers { stores.computeIfAbsent(firstArg<Int>()) { TestPreferencesStore() } }
        every { isProfileDeleted(any()) } returns false
    }
    private val profileManager = mockk<ProfileManager> {
        every { activeProfileId } returns activeProfileIds
        every { activeProfileReady } returns ready
    }

    /** Whether the active profile's own progress provider has finished its first remote load. */
    private val remoteProgressLoaded = MutableStateFlow(true)
    private val progress = mockk<WatchProgressRepository> {
        every { observeRemoteProgressLoaded(any<Int>()) } answers {
            val profileId = firstArg<Int>()
            combine(remoteProgressLoaded, activeProfileIds) { loaded, active -> loaded && active == profileId }
        }
    }

    private fun saved(vararg ids: String): Preferences =
        preferencesOf(idsKey to ids.toSet(), intPreferencesKey("validation_reset_version") to 1)

    private fun TestScope.newHolder() =
        WatchedSeriesStateHolder(factory, profileManager, StandardTestDispatcher(testScheduler))

    /** Details' scope. Unlike `backgroundScope`, its work counts as foreground for `advanceUntilIdle`. */
    private fun TestScope.screenScope() = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))

    private suspend fun storedIds(profileId: Int): Set<String>? = factory.get(profileId, feature).data.first()[idsKey]

    @Test
    fun `a newer sync cancels the one still waiting, so an older result never lands`() = runTest {
        val store = HeldFirstReadStore(saved("tt_a"))
        stores[1] = store
        val holder = newHolder()
        val sync = SeriesWatchedBadgeSync(screenScope(), profileManager, holder, progress)
        var olderEvaluations = 0

        // The episodes change twice while the profile's ids load: the first sync is superseded.
        sync.sync {
            olderEvaluations++
            SeriesWatchedBadge(setOf("tt_x"), allWatched = true, episodesProfileId = 1)
        }
        runCurrent()
        sync.sync { SeriesWatchedBadge(setOf("tt_x"), allWatched = false, episodesProfileId = 1) }
        store.releaseFirstRead()
        advanceUntilIdle()

        assertEquals(0, olderEvaluations)
        assertEquals(setOf("tt_a"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a"), storedIds(1))
    }

    @Test
    fun `the badge is evaluated once the profile's ids are loaded, not when the sync was asked for`() = runTest {
        val store = HeldFirstReadStore(saved("tt_a", "tt_x"))
        stores[1] = store
        val holder = newHolder()
        val sync = SeriesWatchedBadgeSync(screenScope(), profileManager, holder, progress)
        var allWatched = true

        sync.sync { SeriesWatchedBadge(setOf("tt_x"), allWatched, episodesProfileId = 1) }
        runCurrent()
        // An episode is unmarked while the ids load; no newer sync is asked for yet.
        allWatched = false
        store.releaseFirstRead()
        advanceUntilIdle()

        assertEquals(setOf("tt_a"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a"), storedIds(1))
    }

    @Test
    fun `a sync asked for before the active profile is resolved writes to the resolved profile`() = runTest {
        // Cold start: the persisted active profile is 3, but until it is resolved the active profile is 1.
        ready.value = false
        stores[3] = TestPreferencesStore(saved("tt_a"))
        val holder = newHolder()
        val sync = SeriesWatchedBadgeSync(screenScope(), profileManager, holder, progress)

        sync.sync { SeriesWatchedBadge(setOf("tt_x"), allWatched = true, episodesProfileId = 3) }
        runCurrent()
        activeProfileIds.value = 3
        ready.value = true
        advanceUntilIdle()

        assertEquals(setOf("tt_a", "tt_x"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a", "tt_x"), storedIds(3))
        assertTrue("profile 1 was written to", stores[1] == null || storedIds(1) == null)
    }

    @Test
    fun `a badge computed from the default profile's episodes is not written to the resolved profile`() = runTest {
        // Details restored after process death on profile 3, where the series is fully watched and badged. The
        // active profile is still the default 1, and the episodes on screen are still 1's: none watched.
        ready.value = false
        stores[3] = TestPreferencesStore(saved("tt_a", "tt_x"))
        val holder = newHolder()
        val sync = SeriesWatchedBadgeSync(screenScope(), profileManager, holder, progress)

        sync.sync { SeriesWatchedBadge(setOf("tt_x"), allWatched = false, episodesProfileId = 1) }
        runCurrent()
        activeProfileIds.value = 3
        ready.value = true
        advanceUntilIdle()

        assertEquals(setOf("tt_a", "tt_x"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a", "tt_x"), storedIds(3))

        // Profile 3's episodes arrive, one of them now unwatched: that sync is written.
        sync.sync { SeriesWatchedBadge(setOf("tt_x"), allWatched = false, episodesProfileId = 3) }
        advanceUntilIdle()

        assertEquals(setOf("tt_a"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a"), storedIds(3))
    }

    @Test
    fun `a write for another series that lands between the sync's read and its write is kept`() = runTest {
        stores[1] = TestPreferencesStore(saved("tt_a"))
        val hookedActiveProfile = ReadHookStateFlow(MutableStateFlow(1))
        val hookedProfileManager = mockk<ProfileManager> {
            every { activeProfileId } returns hookedActiveProfile
            every { activeProfileReady } returns ready
        }
        val holder = WatchedSeriesStateHolder(factory, hookedProfileManager, StandardTestDispatcher(testScheduler))
        val sync = SeriesWatchedBadgeSync(screenScope(), hookedProfileManager, holder, progress)
        advanceUntilIdle()

        sync.sync {
            // Home's pipeline badges another series while the sync updates the ids: here, at the sync's next
            // read of the active profile, which reading the ids and writing them both make.
            hookedActiveProfile.onNextRead = { holder.updateIds(1) { ids -> ids + "tt_home" } }
            SeriesWatchedBadge(setOf("tt_x"), allWatched = true, episodesProfileId = 1)
        }
        advanceUntilIdle()

        assertEquals(setOf("tt_a", "tt_home", "tt_x"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a", "tt_home", "tt_x"), storedIds(1))
    }

    @Test
    fun `the badge waits for the profile's progress provider to finish its first remote load`() = runTest {
        // Details restored after process death for a Trakt user: the series is fully watched and badged, but
        // until Trakt's history is in, the episodes on screen are only the local ones, not all of them watched.
        stores[1] = TestPreferencesStore(saved("tt_a", "tt_x"))
        val holder = newHolder()
        val sync = SeriesWatchedBadgeSync(screenScope(), profileManager, holder, progress)
        var evaluations = 0
        var allWatched = false

        remoteProgressLoaded.value = false
        sync.sync {
            evaluations++
            SeriesWatchedBadge(setOf("tt_x"), allWatched, episodesProfileId = 1)
        }
        runCurrent()
        advanceTimeBy(SeriesWatchedBadgeSync.COMPLETE_EPISODES_WAIT_MS - 1)
        assertEquals("evaluated before the provider's remote progress loaded", 0, evaluations)
        assertEquals(setOf("tt_a", "tt_x"), storedIds(1))

        // Trakt's history is in: every episode is watched.
        allWatched = true
        remoteProgressLoaded.value = true
        runCurrent()

        assertEquals(1, evaluations)
        assertEquals(setOf("tt_a", "tt_x"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a", "tt_x"), storedIds(1))
    }

    /** The active profile, running [onNextRead] once at the next read of its value, before returning it. */
    private class ReadHookStateFlow(private val backing: MutableStateFlow<Int>) : StateFlow<Int> by backing {
        var onNextRead: (() -> Unit)? = null

        override val value: Int
            get() {
                val hook = onNextRead
                onNextRead = null
                hook?.invoke()
                return backing.value
            }
    }

    /** In-memory store whose first read returns what it held when it started, once [releaseFirstRead] runs. */
    private class HeldFirstReadStore(initial: Preferences) : DataStore<Preferences> {
        private val state = MutableStateFlow(initial)
        private val release = CompletableDeferred<Unit>()
        private var reads = 0

        fun releaseFirstRead() {
            release.complete(Unit)
        }

        override val data: Flow<Preferences> = flow {
            val first = reads++ == 0
            val snapshot = state.value
            if (first) release.await()
            emit(snapshot)
        }

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            transform(state.value).also { state.value = it }
    }
}
