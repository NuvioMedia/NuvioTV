package com.nuvio.tv.data.local

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.nuvio.tv.profileManagerMock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

@OptIn(ExperimentalCoroutinesApi::class)
class WatchedSeriesStateHolderProfileTest {
    private val dispatcher = StandardTestDispatcher()
    private val stores = ConcurrentHashMap<Int, DataStore<Preferences>>()
    private val factory = watchedSeriesFactory(stores)
    private val activeProfileFlow = MutableStateFlow(1)
    // Keep the follower waiting so each test drives its own loads.
    private val profileManager = profileManagerMock(activeProfileFlow, ready = MutableStateFlow(false))
    private val holder = WatchedSeriesStateHolder(factory, profileManager, dispatcher)

    @Test
    fun `loading another profile replaces the previous profile's series`() = runTest(dispatcher) {
        factory.get(1, "watched_series_cache").edit { it[stringSetPreferencesKey("fully_watched_ids")] = setOf("tt0000001") }

        holder.loadFromDisk(profileId = 1)
        assertEquals(setOf("tt0000001"), holder.fullyWatchedSeriesIds.value)

        activeProfileFlow.value = 2
        holder.loadFromDisk(profileId = 2)
        assertEquals(emptySet<String>(), holder.fullyWatchedSeriesIds.value)

        activeProfileFlow.value = 1
        holder.loadFromDisk(profileId = 1)
        assertEquals(setOf("tt0000001"), holder.fullyWatchedSeriesIds.value)
    }

    @Test
    fun `loadFromDisk is idempotent and preserves in-memory updates`() = runTest(dispatcher) {
        val store = HookedPreferencesStore(preferencesOf(WATCHED_SERIES_IDS_KEY to setOf("tt0000001")))
        stores[1] = store

        holder.updateWithValidation(
            ids = setOf("tt0000002"),
            validatedIds = setOf("tt0000002"),
            profileId = 1
        )
        holder.loadFromDisk(profileId = 1)
        holder.loadFromDisk(profileId = 1)

        assertSame(dispatcher, store.updateDispatcher)
        // The write made before the load is applied on top of the persisted ids, not instead of them.
        assertEquals(setOf("tt0000001", "tt0000002"), holder.fullyWatchedSeriesIds.value)
        org.junit.Assert.assertTrue(holder.hasBeenValidated("tt0000002"))
    }

    @Test
    fun `a late validated write after a switch changes neither profile's stored ids`() = runTest(dispatcher) {
        val key = stringSetPreferencesKey("fully_watched_ids")
        val first = factory.get(1, "watched_series_cache")
        val second = factory.get(2, "watched_series_cache")
        first.edit { it[key] = setOf("tt_p1") }
        second.edit { it[key] = setOf("tt_p2") }
        holder.loadFromDisk(1)

        activeProfileFlow.value = 2
        holder.clearInMemory()
        holder.updateWithValidation(setOf("tt_p1", "tt_p1_new"), setOf("tt_p1_new"), profileId = 1)
        assertEquals(emptySet<String>(), holder.fullyWatchedSeriesIds.value)

        holder.loadFromDisk(2)
        assertEquals(setOf("tt_p2"), holder.fullyWatchedSeriesIds.value)
        assertFalse(holder.hasBeenValidated("tt_p1_new"))
        assertEquals(setOf("tt_p2"), second.data.first()[key])
        assertEquals(setOf("tt_p1"), first.data.first()[key])
    }

    @Test
    fun `a write for the new profile is dropped while memory still holds the previous profile's ids`() = runTest(dispatcher) {
        val idsKey = stringSetPreferencesKey("fully_watched_ids")
        factory.get(1, "watched_series_cache").edit { it[idsKey] = setOf("tt_p1") }
        factory.get(2, "watched_series_cache").edit { it[idsKey] = setOf("tt_p2") }
        holder.loadFromDisk(profileId = 1)

        activeProfileFlow.value = 2
        assertNull(holder.update(holder.fullyWatchedSeriesIds.value + "tt_new"))
        holder.updateWithValidation(holder.fullyWatchedSeriesIds.value + "tt_new", setOf("tt_new"))
        // Profile 1's ids are still in memory but hidden: readers never get another profile's ids.
        assertEquals(emptySet<String>(), holder.fullyWatchedSeriesIds.value)

        holder.loadFromDisk(profileId = 2)
        assertEquals(setOf("tt_p2"), holder.fullyWatchedSeriesIds.value)
        assertFalse(holder.hasBeenValidated("tt_new"))
        assertEquals(setOf("tt_p2"), factory.get(2, "watched_series_cache").data.first()[idsKey])
    }

    @Test
    fun `a load still reading when its profile stops being active publishes nothing`() = runTest(dispatcher) {
        val store = HookedPreferencesStore(savedWatchedPrefs(setOf("tt_stale_1")), holdFirstRead = true)
        stores[1] = store
        val loadJob = launch { holder.loadFromDisk(profileId = 1) }
        runCurrent()
        assertEquals(1, store.reads)
        assertFalse(loadJob.isCompleted)

        activeProfileFlow.value = 2
        holder.clearInMemory()
        store.releaseFirstRead()
        loadJob.join()

        assertEquals(emptySet<String>(), holder.fullyWatchedSeriesIds.value)
        activeProfileFlow.value = 1
        store.updateData { savedWatchedPrefs(setOf("tt_fresh_1")) }
        holder.loadFromDisk(profileId = 1)
        assertEquals(setOf("tt_fresh_1"), holder.fullyWatchedSeriesIds.value)
        assertEquals(2, store.reads)
    }
}
