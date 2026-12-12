package com.nuvio.tv.data.local

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.preferencesOf
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.nuvio.tv.profileManagerMock
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

@OptIn(ExperimentalCoroutinesApi::class)
class WatchedSeriesStateHolderLivenessTest {
    private val activeProfileIds = MutableStateFlow(1)
    private val ready = MutableStateFlow(true)
    private val stores = ConcurrentHashMap<Int, DataStore<Preferences>>()
    private val deletedProfiles: MutableSet<Int> = ConcurrentHashMap.newKeySet()
    private val factory = watchedSeriesFactory(stores) { it in deletedProfiles }
    private val profileManager = profileManagerMock(activeProfileIds, ready)

    private fun TestScope.newHolder() = WatchedSeriesStateHolder(factory, profileManager, StandardTestDispatcher(testScheduler))
    // Foreground scope so advanceUntilIdle runs waiters after holder resumes them.
    private fun TestScope.waiters() = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))

    private suspend fun persist(profileId: Int, ids: Set<String>, deadlines: Map<String, Long> = emptyMap()) {
        factory.get(profileId, WATCHED_SERIES_FEATURE).edit {
            it[WATCHED_SERIES_IDS_KEY] = ids
            it[WATCHED_SERIES_RESET_KEY] = 1
            if (deadlines.isNotEmpty()) it[WATCHED_SERIES_REVALIDATE_KEY] = Gson().toJson(deadlines)
        }
    }

    private suspend fun storedIds(profileId: Int): Set<String>? = factory.get(profileId, WATCHED_SERIES_FEATURE).data.first()[WATCHED_SERIES_IDS_KEY]

    private suspend fun storedDeadlines(profileId: Int): Map<String, Long> {
        val json = factory.get(profileId, WATCHED_SERIES_FEATURE).data.first()[WATCHED_SERIES_REVALIDATE_KEY] ?: return emptyMap()
        return Gson().fromJson(json, object : TypeToken<Map<String, Long>>() {}.type)
    }

    private fun TestScope.assertAwaitLoadedCompletes(holder: WatchedSeriesStateHolder, profileId: Int) {
        val loaded = waiters().launch { holder.awaitLoaded(profileId) }
        advanceUntilIdle()
        assertTrue("awaitLoaded($profileId) never returned", loaded.isCompleted)
    }

    @Test
    fun `right after a switch readers get none of the previous profile's ids or deadlines`() = runTest {
        persist(1, setOf("tt_p1"), mapOf("tt_p1" to Long.MAX_VALUE))
        persist(2, setOf("tt_p2"))
        val holder = newHolder()
        advanceUntilIdle()
        assertEquals(setOf("tt_p1"), holder.fullyWatchedSeriesIds.value)
        assertTrue(holder.isSeriesValidationFresh("tt_p1"))

        activeProfileIds.value = 2

        assertEquals(emptySet<String>(), holder.fullyWatchedSeriesIds.value)
        assertFalse(holder.hasBeenValidated("tt_p1"))
        assertFalse(holder.isSeriesValidationFresh("tt_p1"))
        assertEquals(setOf("tt_p1"), holder.filterStaleIds(setOf("tt_p1")))
    }

    @Test
    fun `a write that changes only deadlines emits nothing to id collectors`() = runTest {
        persist(1, setOf("tt_a"))
        val holder = newHolder()
        advanceUntilIdle()
        val seen = mutableListOf<Set<String>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { holder.fullyWatchedSeriesIds.collect { seen += it } }

        holder.updateWithValidation(setOf("tt_a"), setOf("tt_a"), profileId = 1)
        advanceUntilIdle()

        assertTrue(holder.hasBeenValidated("tt_a"))
        assertEquals(listOf(setOf("tt_a")), seen)
    }

    @Test
    fun `an optimistic badge write and its rollback are stored in the order they were made`() = runTest {
        val store = HookedPreferencesStore(savedWatchedPrefs(setOf("tt_a")), holdFirstUpdate = true).also { stores[1] = it }
        val holder = newHolder()
        advanceUntilIdle()
        assertEquals(setOf("tt_a"), holder.fullyWatchedSeriesIds.value)

        assertEquals(1, holder.update(setOf("tt_a", "tt_x"), profileId = 1))
        assertEquals(1, holder.update(setOf("tt_a"), profileId = 1))
        runCurrent()
        store.releaseFirstUpdate()
        advanceUntilIdle()

        assertEquals(setOf("tt_a"), store.value[WATCHED_SERIES_IDS_KEY])
        assertEquals(setOf("tt_a"), holder.fullyWatchedSeriesIds.value)
    }

    @Test
    fun `a store cancelled under a write does not stop the writes and loads after it`() = runTest {
        persist(1, setOf("tt_p1"))
        val p3Store = HookedPreferencesStore(savedWatchedPrefs(emptySet()), holdFirstUpdate = true).also { stores[3] = it }
        activeProfileIds.value = 3
        val holder = newHolder()
        advanceUntilIdle()
        assertEquals(3, holder.update(setOf("tt_p3"), profileId = 3))
        runCurrent()
        assertTrue(p3Store.updates > 0)

        deletedProfiles += 3
        p3Store.cancelScope()
        activeProfileIds.value = 1
        assertAwaitLoadedCompletes(holder, 1)
        assertEquals(setOf("tt_p1"), holder.fullyWatchedSeriesIds.value)
        assertEquals(1, holder.update(setOf("tt_p1", "tt_new"), profileId = 1))
        advanceUntilIdle()
        assertEquals(setOf("tt_p1", "tt_new"), storedIds(1))
    }

    @Test
    fun `a store cancelled under the load does not stop the holder from loading or following switches`() = runTest {
        persist(2, setOf("tt_p2"))
        stores[1] = HookedPreferencesStore(savedWatchedPrefs(setOf("tt_p1")), CancellationException("store scope cancelled"))
        val holder = newHolder()

        assertAwaitLoadedCompletes(holder, 1)
        assertEquals(setOf("tt_p1"), holder.fullyWatchedSeriesIds.value)

        activeProfileIds.value = 2
        advanceUntilIdle()
        assertEquals(setOf("tt_p2"), holder.fullyWatchedSeriesIds.value)
    }

    @Test
    fun `a failed load is retried until it lands, and awaitLoaded returns then`() = runTest {
        stores[1] = HookedPreferencesStore(savedWatchedPrefs(setOf("tt_p1")), IOException("fail 1"), IOException("fail 2"))
        val holder = newHolder()
        val loaded = waiters().launch { holder.awaitLoaded(1) }

        runCurrent()
        assertFalse(loaded.isCompleted)
        assertEquals(emptySet<String>(), holder.fullyWatchedSeriesIds.value)

        advanceUntilIdle()
        assertTrue("awaitLoaded(1) never returned", loaded.isCompleted)
        assertEquals(setOf("tt_p1"), holder.fullyWatchedSeriesIds.value)
    }

    @Test
    fun `Home clearing and reloading while the holder's load reads ends with the profile loaded once`() = runTest {
        persist(1, setOf("tt_p1"))
        val p2Store = HookedPreferencesStore(savedWatchedPrefs(setOf("tt_p2")), holdFirstRead = true).also { stores[2] = it }
        val holder = newHolder()
        advanceUntilIdle()
        activeProfileIds.value = 2
        runCurrent()
        assertEquals(1, p2Store.reads)

        holder.clearInMemory()
        val tornDownHome = launch { holder.loadFromDisk(profileId = 2) }
        val home = launch { holder.loadFromDisk(profileId = 2) }
        runCurrent()
        tornDownHome.cancel()
        p2Store.releaseFirstRead()
        runCurrent()

        assertTrue(home.isCompleted)
        assertEquals(setOf("tt_p2"), holder.fullyWatchedSeriesIds.value)
        assertEquals(1, p2Store.reads)
    }

    @Test
    fun `an active profile that was deleted loads as empty without opening its store`() = runTest {
        activeProfileIds.value = 3
        deletedProfiles += 3
        val holder = newHolder()

        assertAwaitLoadedCompletes(holder, 3)
        assertEquals(emptySet<String>(), holder.fullyWatchedSeriesIds.value)
        assertEquals(3, holder.update(setOf("tt_x"), profileId = 3))
        advanceUntilIdle()
        verify(exactly = 0) { factory.get(3, any()) }
    }

    @Test
    fun `a deadline stored while the load reads a pre-reset store is kept by the reset`() = runTest {
        val legacy = preferencesOf(WATCHED_SERIES_IDS_KEY to setOf("tt_a"), WATCHED_SERIES_REVALIDATE_KEY to Gson().toJson(mapOf("tt_a" to Long.MAX_VALUE)))
        val p1Store = HookedPreferencesStore(legacy, holdFirstRead = true).also { stores[1] = it }
        val holder = newHolder()
        runCurrent()
        assertEquals(1, p1Store.reads)

        holder.updateWithValidation(setOf("tt_a", "tt_y"), setOf("tt_y"), profileId = 1)
        runCurrent()
        p1Store.releaseFirstRead()
        advanceUntilIdle()

        assertEquals(setOf("tt_a", "tt_y"), holder.fullyWatchedSeriesIds.value)
        assertTrue(holder.hasBeenValidated("tt_y"))
        assertFalse(holder.hasBeenValidated("tt_a"))
        assertEquals(setOf("tt_y"), storedDeadlines(1).keys)
        assertEquals(setOf("tt_a", "tt_y"), storedIds(1))
    }

    @Test
    fun `awaitLoaded returns once the profile it waits for is no longer active`() = runTest {
        ready.value = false
        val holder = newHolder()
        val loaded = waiters().launch { holder.awaitLoaded(1) }
        runCurrent()
        assertFalse(loaded.isCompleted)

        activeProfileIds.value = 2
        runCurrent()

        assertTrue(loaded.isCompleted)
        verify(exactly = 0) { factory.get(1, any()) }
        assertEquals(null, holder.update(setOf("tt_x"), profileId = 1))
    }

    @Test
    fun `a switch away and back that the holder never saw, with a clear between, still reloads the profile`() = runTest {
        persist(1, setOf("tt_p1"))
        val holder = newHolder()
        advanceUntilIdle()
        assertEquals(setOf("tt_p1"), holder.fullyWatchedSeriesIds.value)

        activeProfileIds.value = 2
        holder.clearInMemory()
        activeProfileIds.value = 1
        assertAwaitLoadedCompletes(holder, 1)
        assertEquals(setOf("tt_p1"), holder.fullyWatchedSeriesIds.value)
    }

    @Test
    fun `a switch away and back during the load that the holder never saw still loads the profile`() = runTest {
        val testScope = this
        stores[1] = HookedPreferencesStore(savedWatchedPrefs(setOf("tt_p1"))) {
            testScope.launch { activeProfileIds.value = 1 }
            activeProfileIds.value = 2
        }
        val holder = newHolder()
        assertAwaitLoadedCompletes(holder, 1)
        assertEquals(setOf("tt_p1"), holder.fullyWatchedSeriesIds.value)
    }

    @Test
    fun `clearing some deadlines before the load drops only those persisted deadlines`() = runTest {
        persist(1, setOf("tt_a", "tt_b"), mapOf("tt_a" to Long.MAX_VALUE, "tt_b" to Long.MAX_VALUE))
        ready.value = false
        val holder = newHolder()

        holder.clearValidationStateFor(setOf("tt_a"), profileId = 1)
        ready.value = true
        advanceUntilIdle()

        assertFalse(holder.hasBeenValidated("tt_a"))
        assertTrue(holder.isSeriesValidationFresh("tt_b"))
        assertEquals(setOf("tt_b"), storedDeadlines(1).keys)
        assertEquals(setOf("tt_a", "tt_b"), holder.fullyWatchedSeriesIds.value)
    }

    @Test
    fun `a rapid switch away and back ends on the first profile's ids`() = runTest {
        persist(1, setOf("tt_p1"))
        val p2Store = HookedPreferencesStore(savedWatchedPrefs(setOf("tt_p2")), holdFirstRead = true).also { stores[2] = it }
        val holder = newHolder()
        advanceUntilIdle()

        activeProfileIds.value = 2
        runCurrent()
        assertEquals(1, p2Store.reads)
        activeProfileIds.value = 1
        advanceUntilIdle()
        assertEquals(setOf("tt_p1"), holder.fullyWatchedSeriesIds.value)

        p2Store.releaseFirstRead()
        advanceUntilIdle()
        assertEquals(setOf("tt_p1"), holder.fullyWatchedSeriesIds.value)
        assertEquals(1, holder.update(setOf("tt_p1", "tt_new"), profileId = 1))
        advanceUntilIdle()
        assertEquals(setOf("tt_p1", "tt_new"), storedIds(1))
        assertEquals(setOf("tt_p2"), storedIds(2))
    }

    @Test
    fun `before the load a write can add ids and remove its own, but not remove a persisted id`() = runTest {
        persist(1, setOf("tt_a", "tt_b"))
        ready.value = false
        val holder = newHolder()

        holder.update(setOf("tt_x"), profileId = 1)
        holder.update(emptySet(), profileId = 1)
        holder.update(setOf("tt_y"), profileId = 1)
        holder.update(setOf("tt_y", "tt_b"), profileId = 1)
        ready.value = true
        advanceUntilIdle()

        assertEquals(setOf("tt_a", "tt_b", "tt_y"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a", "tt_b", "tt_y"), storedIds(1))
    }

    @Test
    fun `clearing the stored ids before the load leaves only the ids written since`() = runTest {
        persist(1, setOf("tt_a", "tt_b"))
        ready.value = false
        val holder = newHolder()

        holder.clearStoredIds(1)
        holder.update(setOf("tt_x"), profileId = 1)
        ready.value = true
        advanceUntilIdle()

        assertEquals(setOf("tt_x"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_x"), storedIds(1))
    }

    @Test
    fun `a disk-only clear invalidates the profile's in-flight read even across a conflated switch`() = runTest {
        val store = HookedPreferencesStore(savedWatchedPrefs(setOf("tt_old")), holdFirstRead = true).also { stores[1] = it }
        val holder = newHolder()
        runCurrent()
        assertEquals(1, store.reads)

        // Memory is unclaimed. The clear sees profile 2, but the follower never sees the switch.
        activeProfileIds.value = 2
        holder.clearStoredIds(1)
        activeProfileIds.value = 1
        runCurrent()
        assertEquals(emptySet<String>(), store.value[WATCHED_SERIES_IDS_KEY])
        store.releaseFirstRead()
        assertAwaitLoadedCompletes(holder, 1)

        assertEquals(emptySet<String>(), holder.fullyWatchedSeriesIds.value)
        assertEquals(2, store.reads)
        assertEquals(emptySet<String>(), store.value[WATCHED_SERIES_IDS_KEY])
    }

    @Test
    fun `a disk-only clear for another profile leaves the active read alone`() = runTest {
        val store = HookedPreferencesStore(savedWatchedPrefs(setOf("tt_a")), holdFirstRead = true).also { stores[1] = it }
        val holder = newHolder()
        runCurrent()
        assertEquals(1, store.reads)

        holder.clearStoredIds(2)
        store.releaseFirstRead()
        assertAwaitLoadedCompletes(holder, 1)

        assertEquals(1, store.reads)
        assertEquals(setOf("tt_a"), holder.fullyWatchedSeriesIds.value)
    }

    @Test
    fun `clearing a profile's stored ids reaches its store when it is no longer active`() = runTest {
        persist(1, setOf("tt_a"))
        persist(2, setOf("tt_p2"))
        val holder = newHolder()
        advanceUntilIdle()
        activeProfileIds.value = 2
        advanceUntilIdle()
        assertEquals(null, holder.update(emptySet(), profileId = 1))

        holder.clearStoredIds(profileId = 1)
        advanceUntilIdle()

        assertEquals(emptySet<String>(), storedIds(1))
        assertEquals(setOf("tt_p2"), holder.fullyWatchedSeriesIds.value)
    }

    @Test
    fun `a badge write for a profile deleted before it is stored does not recreate its store`() = runTest {
        ready.value = false
        activeProfileIds.value = 3
        val holder = newHolder()
        assertEquals(3, holder.update(setOf("tt_x"), profileId = 3))

        deletedProfiles += 3
        activeProfileIds.value = 1
        advanceUntilIdle()
        verify(exactly = 0) { factory.get(3, any()) }

        deletedProfiles -= 3
        activeProfileIds.value = 3
        val reused = newHolder()
        assertEquals(3, reused.update(setOf("tt_y"), profileId = 3))
        advanceUntilIdle()
        assertEquals(setOf("tt_y"), storedIds(3))
    }

    @Test
    fun `a collector of the ids never gets the previous profile's ids after a switch`() = runTest {
        persist(1, setOf("tt_p1"))
        persist(2, setOf("tt_p2"))
        val holder = newHolder()
        val seen = mutableListOf<Set<String>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { holder.fullyWatchedSeriesIds.collect { seen += it } }
        advanceUntilIdle()
        assertEquals(listOf(emptySet(), setOf("tt_p1")), seen)

        activeProfileIds.value = 2
        advanceUntilIdle()
        assertEquals(listOf(emptySet(), setOf("tt_p1"), emptySet(), setOf("tt_p2")), seen)
    }

    @Test
    fun `clearing every deadline before the load drops the persisted deadlines`() = runTest {
        persist(1, setOf("tt_a"), mapOf("tt_a" to Long.MAX_VALUE, "tt_b" to Long.MAX_VALUE))
        ready.value = false
        val holder = newHolder()

        holder.clearValidationState(profileId = 1)
        holder.updateWithValidation(setOf("tt_c"), setOf("tt_c"), profileId = 1)
        ready.value = true
        advanceUntilIdle()

        assertEquals(setOf("tt_a", "tt_c"), holder.fullyWatchedSeriesIds.value)
        assertFalse(holder.hasBeenValidated("tt_a"))
        assertFalse(holder.hasBeenValidated("tt_b"))
        assertTrue(holder.hasBeenValidated("tt_c"))
        assertEquals(setOf("tt_c"), storedDeadlines(1).keys)
    }
}
