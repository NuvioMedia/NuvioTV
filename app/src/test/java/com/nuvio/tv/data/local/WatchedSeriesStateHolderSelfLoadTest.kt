package com.nuvio.tv.data.local

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.google.gson.Gson
import com.nuvio.tv.TestPreferencesStore
import com.nuvio.tv.core.profile.ProfileManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

/**
 * The holder loads the active profile itself (on a test dispatcher here, so every step runs only when
 * the test advances it), hides another profile's ids, merges writes made before the load and stores
 * its writes in order.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WatchedSeriesStateHolderSelfLoadTest {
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

    private suspend fun persist(profileId: Int, ids: Set<String>, deadlines: Map<String, Long> = emptyMap()) {
        factory.get(profileId, feature).edit { prefs ->
            prefs[idsKey] = ids
            prefs[resetKey] = 1
            if (deadlines.isNotEmpty()) prefs[revalidateKey] = Gson().toJson(deadlines)
        }
    }

    private suspend fun storedIds(profileId: Int): Set<String>? = factory.get(profileId, feature).data.first()[idsKey]

    @Test
    fun `right after a switch readers get none of the previous profile's ids or deadlines`() = runTest {
        persist(1, setOf("tt_p1"), mapOf("tt_p1" to Long.MAX_VALUE))
        persist(2, setOf("tt_p2"))
        val holder = newHolder()
        advanceUntilIdle()
        assertEquals(setOf("tt_p1"), holder.fullyWatchedSeriesIds.value)
        assertTrue(holder.isSeriesValidationFresh("tt_p1"))

        // The switch lands; nothing has run since, not even the holder's own reaction to it.
        activeProfileIds.value = 2

        assertEquals(emptySet<String>(), holder.fullyWatchedSeriesIds.value)
        assertFalse(holder.hasBeenValidated("tt_p1"))
        assertFalse(holder.isSeriesValidationFresh("tt_p1"))
        assertEquals(setOf("tt_p1"), holder.filterStaleIds(setOf("tt_p1")))
    }

    @Test
    fun `the holder loads the active profile by itself on start and after a switch`() = runTest {
        persist(1, setOf("tt_p1"))
        persist(2, setOf("tt_p2"))
        val holder = newHolder()

        advanceUntilIdle()
        assertEquals(setOf("tt_p1"), holder.fullyWatchedSeriesIds.value)

        activeProfileIds.value = 2
        advanceUntilIdle()
        assertEquals(setOf("tt_p2"), holder.fullyWatchedSeriesIds.value)

        // Home's explicit load for the profile the holder already loaded changes nothing.
        holder.clearInMemory()
        holder.loadFromDisk(profileId = 2)
        assertEquals(setOf("tt_p2"), holder.fullyWatchedSeriesIds.value)
    }

    @Test
    fun `a badge write made before the profile's ids are loaded is applied on top of them`() = runTest {
        persist(1, setOf("tt_a", "tt_b"))
        // The process was restored straight into Details: nothing has loaded the profile's ids yet.
        val holder = newHolder()

        // Details re-evaluates its series from the ids it can see, which are none yet.
        holder.updateWithValidation(holder.fullyWatchedSeriesIds.value + "tt_c", setOf("tt_c"), profileId = 1)
        advanceUntilIdle()

        assertEquals(setOf("tt_a", "tt_b", "tt_c"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a", "tt_b", "tt_c"), storedIds(1))
        assertTrue(holder.hasBeenValidated("tt_c"))

        // Home loads later; the explicit load keeps the merged ids.
        holder.loadFromDisk(profileId = 1)
        assertEquals(setOf("tt_a", "tt_b", "tt_c"), holder.fullyWatchedSeriesIds.value)
    }

    @Test
    fun `awaitLoaded returns once the profile's saved ids are in, so a removal applies to them`() = runTest {
        persist(1, setOf("tt_a", "tt_b"))
        val holder = newHolder()
        var seen: Set<String>? = null
        val waiter = launch {
            holder.awaitLoaded(profileId = 1)
            seen = holder.fullyWatchedSeriesIds.value
        }

        advanceUntilIdle()
        waiter.join()
        assertEquals(setOf("tt_a", "tt_b"), seen)

        holder.updateWithValidation(seen!! - "tt_a", setOf("tt_a"), profileId = 1)
        advanceUntilIdle()
        assertEquals(setOf("tt_b"), storedIds(1))
    }

    @Test
    fun `an optimistic badge write and its rollback are stored in the order they were made`() = runTest {
        val store = FirstUpdateHeldStore(preferencesOf(idsKey to setOf("tt_a"), resetKey to 1))
        stores[1] = store
        val holder = newHolder()
        advanceUntilIdle()
        assertEquals(setOf("tt_a"), holder.fullyWatchedSeriesIds.value)

        // Poster options: the optimistic write, then its rollback once the remote call failed.
        assertEquals(1, holder.update(setOf("tt_a", "tt_x"), profileId = 1))
        assertEquals(1, holder.update(setOf("tt_a"), profileId = 1))
        runCurrent()
        // The optimistic write is held inside the store until now.
        store.releaseFirstUpdate()
        advanceUntilIdle()

        assertEquals(setOf("tt_a"), store.data.first()[idsKey])
        assertEquals(setOf("tt_a"), holder.fullyWatchedSeriesIds.value)
    }

    @Test
    fun `a badge write for a profile deleted before it is stored does not recreate its store`() = runTest {
        ready.value = false
        activeProfileIds.value = 3
        val holder = newHolder()
        assertEquals(3, holder.update(setOf("tt_x"), profileId = 3))

        // Profile 3 is deleted before the queued write runs.
        deletedProfiles += 3
        activeProfileIds.value = 1
        advanceUntilIdle()
        verify(exactly = 0) { factory.get(3, any()) }

        // A new profile reuses id 3: its writes are stored.
        deletedProfiles -= 3
        activeProfileIds.value = 3
        val reused = newHolder()
        assertEquals(3, reused.update(setOf("tt_y"), profileId = 3))
        advanceUntilIdle()
        assertEquals(setOf("tt_y"), storedIds(3))
    }

    @Test
    fun `clearing a profile's stored ids reaches its store when it is no longer active`() = runTest {
        persist(1, setOf("tt_a"))
        persist(2, setOf("tt_p2"))
        val holder = newHolder()
        advanceUntilIdle()
        activeProfileIds.value = 2
        advanceUntilIdle()
        assertNull(holder.update(emptySet(), profileId = 1))

        holder.clearStoredIds(profileId = 1)
        advanceUntilIdle()

        assertEquals(emptySet<String>(), storedIds(1))
        assertEquals(setOf("tt_p2"), holder.fullyWatchedSeriesIds.value)
    }

    /** In-memory store whose first update waits for [releaseFirstUpdate]; later updates do not wait. */
    private class FirstUpdateHeldStore(initial: Preferences) : DataStore<Preferences> {
        private val state = MutableStateFlow(initial)
        private val firstUpdate = CompletableDeferred<Unit>()
        private var updates = 0

        override val data: Flow<Preferences> = state

        fun releaseFirstUpdate() {
            firstUpdate.complete(Unit)
        }

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            if (updates++ == 0) firstUpdate.await()
            return transform(state.value).also { state.value = it }
        }
    }
}
