package com.nuvio.tv.data.local

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.nuvio.tv.TestPreferencesStore
import com.nuvio.tv.core.profile.ProfileManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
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

/**
 * The holder keeps loading and storing through stores that fail or are cancelled under it, retries a
 * load that did not land, and never lets a clear or a switch strand the active profile unloaded. Every
 * step runs on a test dispatcher, so retry delays are virtual time.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WatchedSeriesStateHolderLivenessTest {
    private val feature = "watched_series_cache"
    private val idsKey = stringSetPreferencesKey("fully_watched_ids")
    private val revalidateKey = stringPreferencesKey("revalidate_after")
    private val resetKey = intPreferencesKey("validation_reset_version")
    private val activeProfileIds = MutableStateFlow(1)
    private val ready = MutableStateFlow(true)
    private val stores = ConcurrentHashMap<Int, DataStore<Preferences>>()
    private val deletedProfiles: MutableSet<Int> = ConcurrentHashMap.newKeySet()
    private val factory = mockk<ProfileDataStoreFactory> {
        every { get(any(), feature) } answers { stores.computeIfAbsent(firstArg<Int>()) { TestPreferencesStore() } }
        every { isProfileDeleted(any()) } answers { firstArg<Int>() in deletedProfiles }
    }
    private val profileManager = mockk<ProfileManager> {
        every { activeProfileId } returns activeProfileIds
        every { activeProfileReady } returns ready
    }

    private fun TestScope.newHolder() =
        WatchedSeriesStateHolder(factory, profileManager, StandardTestDispatcher(testScheduler))

    /**
     * A scope for coroutines that wait on the holder. Unlike `backgroundScope`, its work counts as
     * foreground for `advanceUntilIdle`, which otherwise stops before a resumed waiter has run.
     */
    private fun TestScope.waiters() = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))

    private fun saved(ids: Set<String>, deadlines: Map<String, Long> = emptyMap()): Preferences =
        preferencesOf(idsKey to ids, resetKey to 1).toMutablePreferences().apply {
            if (deadlines.isNotEmpty()) this[revalidateKey] = Gson().toJson(deadlines)
        }

    private suspend fun persist(profileId: Int, ids: Set<String>, deadlines: Map<String, Long> = emptyMap()) {
        factory.get(profileId, feature).edit { prefs ->
            prefs[idsKey] = ids
            prefs[resetKey] = 1
            if (deadlines.isNotEmpty()) prefs[revalidateKey] = Gson().toJson(deadlines)
        }
    }

    private suspend fun storedIds(profileId: Int): Set<String>? = factory.get(profileId, feature).data.first()[idsKey]

    private suspend fun storedDeadlines(profileId: Int): Map<String, Long> {
        val json = factory.get(profileId, feature).data.first()[revalidateKey] ?: return emptyMap()
        return Gson().fromJson(json, object : TypeToken<Map<String, Long>>() {}.type)
    }

    @Test
    fun `a store cancelled under a write does not stop the writes and loads after it`() = runTest {
        persist(1, setOf("tt_p1"))
        val profile3Store = ScopeCancelledUnderWriteStore(saved(emptySet()))
        stores[3] = profile3Store
        activeProfileIds.value = 3
        val holder = newHolder()
        advanceUntilIdle()
        assertEquals(3, holder.update(setOf("tt_p3"), profileId = 3))
        runCurrent()
        assertTrue("the write is in flight inside profile 3's store", profile3Store.writeStarted)

        // Profile 3 is deleted: the factory cancels its store's scope under the write, while the holder lives.
        deletedProfiles += 3
        profile3Store.cancelScope()
        activeProfileIds.value = 1
        val loaded = waiters().launch { holder.awaitLoaded(1) }
        advanceUntilIdle()

        assertTrue("awaitLoaded(1) never returned", loaded.isCompleted)
        assertEquals(setOf("tt_p1"), holder.fullyWatchedSeriesIds.value)
        assertEquals(1, holder.update(setOf("tt_p1", "tt_new"), profileId = 1))
        advanceUntilIdle()
        assertEquals(setOf("tt_p1", "tt_new"), storedIds(1))
    }

    @Test
    fun `a store cancelled under the load does not stop the holder from loading or following switches`() = runTest {
        persist(2, setOf("tt_p2"))
        stores[1] = ReadFailsStore(saved(setOf("tt_p1")), CancellationException("store scope cancelled"))
        val holder = newHolder()
        val loaded = waiters().launch { holder.awaitLoaded(1) }

        advanceUntilIdle()
        assertTrue("awaitLoaded(1) never returned", loaded.isCompleted)
        assertEquals(setOf("tt_p1"), holder.fullyWatchedSeriesIds.value)

        activeProfileIds.value = 2
        advanceUntilIdle()
        assertEquals(setOf("tt_p2"), holder.fullyWatchedSeriesIds.value)
    }

    @Test
    fun `a failed load is retried until it lands, and awaitLoaded returns then`() = runTest {
        stores[1] = ReadFailsStore(saved(setOf("tt_p1")), IOException("read failed"), IOException("read failed again"))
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
    fun `Home clearing the memory during the switch does not discard the new profile's load`() = runTest {
        persist(1, setOf("tt_p1"))
        val profile2Store = HeldFirstReadStore(saved(setOf("tt_p2")))
        stores[2] = profile2Store
        val holder = newHolder()
        advanceUntilIdle()

        activeProfileIds.value = 2
        runCurrent()
        assertTrue("profile 2's load is reading", profile2Store.firstReadStarted)
        // The outgoing Home's switch handler. Its scope is being torn down, so its own reload never runs.
        holder.clearInMemory()
        profile2Store.releaseFirstRead()
        // No retry delay passes: the holder's own load lands.
        runCurrent()

        assertEquals(setOf("tt_p2"), holder.fullyWatchedSeriesIds.value)
    }

    @Test
    fun `Home clearing and reloading while the holder's load reads ends with the profile loaded once`() = runTest {
        persist(1, setOf("tt_p1"))
        val profile2Store = HeldFirstReadStore(saved(setOf("tt_p2")))
        stores[2] = profile2Store
        val holder = newHolder()
        advanceUntilIdle()
        activeProfileIds.value = 2
        runCurrent()
        assertTrue(profile2Store.firstReadStarted)

        // Home's switch handler clears and reloads; one Home is torn down mid-reload, another reloads too.
        holder.clearInMemory()
        val tornDownHome = launch { holder.loadFromDisk(profileId = 2) }
        val home = launch { holder.loadFromDisk(profileId = 2) }
        runCurrent()
        tornDownHome.cancel()
        profile2Store.releaseFirstRead()
        runCurrent()

        assertTrue(home.isCompleted)
        assertEquals(setOf("tt_p2"), holder.fullyWatchedSeriesIds.value)
        assertEquals(1, profile2Store.reads)
    }

    @Test
    fun `an active profile that was deleted loads as empty without opening its store`() = runTest {
        activeProfileIds.value = 3
        deletedProfiles += 3
        val holder = newHolder()
        val loaded = waiters().launch { holder.awaitLoaded(3) }

        advanceUntilIdle()

        assertTrue(loaded.isCompleted)
        assertEquals(emptySet<String>(), holder.fullyWatchedSeriesIds.value)
        // A badge write is kept in memory and not stored.
        assertEquals(3, holder.update(setOf("tt_x"), profileId = 3))
        advanceUntilIdle()
        verify(exactly = 0) { factory.get(3, any()) }
    }

    @Test
    fun `a deadline stored while the load reads a pre-reset store is kept by the reset`() = runTest {
        // A store written before the validation reset version: its deadlines are dropped on load.
        val legacy = preferencesOf(idsKey to setOf("tt_a"), revalidateKey to Gson().toJson(mapOf("tt_a" to Long.MAX_VALUE)))
        val profile1Store = HeldFirstReadStore(legacy)
        stores[1] = profile1Store
        val holder = newHolder()
        runCurrent()
        assertTrue(profile1Store.firstReadStarted)

        // A badge write lands while the load reads; its delta is stored before the load goes on.
        holder.updateWithValidation(setOf("tt_a", "tt_y"), setOf("tt_y"), profileId = 1)
        runCurrent()
        profile1Store.releaseFirstRead()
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
        // Captured before the active profile was resolved: the default profile 1.
        val loaded = waiters().launch { holder.awaitLoaded(1) }
        runCurrent()
        assertFalse(loaded.isCompleted)

        activeProfileIds.value = 2
        runCurrent()

        assertTrue(loaded.isCompleted)
        // It loaded nothing for profile 1, and a write for it is dropped.
        verify(exactly = 0) { factory.get(1, any()) }
        assertEquals(null, holder.update(setOf("tt_x"), profileId = 1))
    }

    @Test
    fun `a rapid switch away and back ends on the first profile's ids`() = runTest {
        persist(1, setOf("tt_p1"))
        val profile2Store = HeldFirstReadStore(saved(setOf("tt_p2")))
        stores[2] = profile2Store
        val holder = newHolder()
        advanceUntilIdle()

        activeProfileIds.value = 2
        runCurrent()
        assertTrue(profile2Store.firstReadStarted)
        activeProfileIds.value = 1
        advanceUntilIdle()
        assertEquals(setOf("tt_p1"), holder.fullyWatchedSeriesIds.value)

        // Profile 2's read finishing late changes nothing.
        profile2Store.releaseFirstRead()
        advanceUntilIdle()
        assertEquals(setOf("tt_p1"), holder.fullyWatchedSeriesIds.value)
        assertEquals(1, holder.update(setOf("tt_p1", "tt_new"), profileId = 1))
        advanceUntilIdle()
        assertEquals(setOf("tt_p1", "tt_new"), storedIds(1))
        assertEquals(setOf("tt_p2"), storedIds(2))
    }

    @Test
    fun `a switch away and back that the holder never saw, with a clear between, still reloads the profile`() = runTest {
        persist(1, setOf("tt_p1"))
        val holder = newHolder()
        advanceUntilIdle()
        assertEquals(setOf("tt_p1"), holder.fullyWatchedSeriesIds.value)

        // Profile 2 is active only until Home's switch handler has cleared the memory; the holder does
        // not run in between, so the active-profile flow it follows never shows it profile 2.
        activeProfileIds.value = 2
        holder.clearInMemory()
        activeProfileIds.value = 1
        val loaded = waiters().launch { holder.awaitLoaded(1) }
        advanceUntilIdle()

        assertTrue("awaitLoaded(1) never returned", loaded.isCompleted)
        assertEquals(setOf("tt_p1"), holder.fullyWatchedSeriesIds.value)
    }

    @Test
    fun `a switch away and back during the load that the holder never saw still loads the profile`() = runTest {
        val testScope = this
        stores[1] = FirstReadHookStore(saved(setOf("tt_p1"))) {
            // Profile 2 is active only while the holder's first read of profile 1 runs: the switch back is queued
            // ahead of the holder's active-profile collector, which then finds profile 1 again and emits nothing.
            // The load finds profile 2 active and does not land.
            testScope.launch { activeProfileIds.value = 1 }
            activeProfileIds.value = 2
        }
        val holder = newHolder()
        val loaded = waiters().launch { holder.awaitLoaded(1) }
        advanceUntilIdle()

        assertTrue("awaitLoaded(1) never returned", loaded.isCompleted)
        assertEquals(setOf("tt_p1"), holder.fullyWatchedSeriesIds.value)
    }

    @Test
    fun `a collector of the ids never gets the previous profile's ids after a switch`() = runTest {
        persist(1, setOf("tt_p1"))
        persist(2, setOf("tt_p2"))
        val holder = newHolder()
        val seen = mutableListOf<Set<String>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            holder.fullyWatchedSeriesIds.collect { seen += it }
        }
        advanceUntilIdle()
        assertEquals(listOf(emptySet(), setOf("tt_p1")), seen)

        activeProfileIds.value = 2
        advanceUntilIdle()

        assertEquals(listOf(emptySet(), setOf("tt_p1"), emptySet(), setOf("tt_p2")), seen)
    }

    @Test
    fun `a write that changes only deadlines emits nothing to id collectors`() = runTest {
        persist(1, setOf("tt_a"))
        val holder = newHolder()
        advanceUntilIdle()
        val seen = mutableListOf<Set<String>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            holder.fullyWatchedSeriesIds.collect { seen += it }
        }

        holder.updateWithValidation(setOf("tt_a"), setOf("tt_a"), profileId = 1)
        advanceUntilIdle()

        assertTrue(holder.hasBeenValidated("tt_a"))
        assertEquals(listOf(setOf("tt_a")), seen)
    }

    @Test
    fun `before the load a write can add ids and remove its own, but not remove a persisted id`() = runTest {
        persist(1, setOf("tt_a", "tt_b"))
        ready.value = false
        val holder = newHolder()

        holder.update(setOf("tt_x"), profileId = 1)
        holder.update(emptySet(), profileId = 1)
        holder.update(setOf("tt_y"), profileId = 1)
        // The persisted ids are not in memory yet: this set leaves tt_a out, but cannot remove it.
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

    /** In-memory store whose update waits until [cancelScope], then fails as one whose scope was cancelled. */
    private class ScopeCancelledUnderWriteStore(initial: Preferences) : DataStore<Preferences> {
        private val state = MutableStateFlow(initial)
        private val scope = CompletableDeferred<Unit>()
        var writeStarted = false
            private set

        override val data: Flow<Preferences> = state

        fun cancelScope() {
            scope.cancel(CancellationException("DataStore scope cancelled"))
        }

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            writeStarted = true
            scope.await()
            return transform(state.value).also { state.value = it }
        }
    }

    /** In-memory store that runs [onFirstRead] at the start of its first read. */
    private class FirstReadHookStore(initial: Preferences, private val onFirstRead: () -> Unit) : DataStore<Preferences> {
        private val state = MutableStateFlow(initial)
        private var reads = 0

        override val data: Flow<Preferences> = flow {
            if (reads++ == 0) onFirstRead()
            emit(state.value)
        }

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            transform(state.value).also { state.value = it }
    }

    /** In-memory store whose first reads throw [failures], one each, before it reads normally. */
    private class ReadFailsStore(initial: Preferences, vararg readFailures: Throwable) : DataStore<Preferences> {
        private val state = MutableStateFlow(initial)
        private val failures = ArrayDeque(readFailures.toList())

        override val data: Flow<Preferences> = flow {
            failures.removeFirstOrNull()?.let { throw it }
            emit(state.value)
        }

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            transform(state.value).also { state.value = it }
    }

    /** In-memory store whose first read returns what it held when it started, once [releaseFirstRead] runs. */
    private class HeldFirstReadStore(initial: Preferences) : DataStore<Preferences> {
        private val state = MutableStateFlow(initial)
        private val release = CompletableDeferred<Unit>()
        var reads = 0
            private set
        var firstReadStarted = false
            private set

        fun releaseFirstRead() {
            release.complete(Unit)
        }

        override val data: Flow<Preferences> = flow {
            val first = reads++ == 0
            val snapshot = state.value
            if (first) {
                firstReadStarted = true
                release.await()
            }
            emit(snapshot)
        }

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            transform(state.value).also { state.value = it }
    }
}
