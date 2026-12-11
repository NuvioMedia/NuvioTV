package com.nuvio.tv.data.local

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.nuvio.tv.TestPreferencesStore
import com.nuvio.tv.core.profile.ProfileManager
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

class WatchedSeriesStateHolderProfileTest {

    private lateinit var factory: ProfileDataStoreFactory
    private lateinit var holder: WatchedSeriesStateHolder
    private val activeProfileFlow = MutableStateFlow(1)

    @Before
    fun setUp() {
        // In-memory stores: the holder writes from its own IO scope without being awaited, so a write
        // to a real file could outlive the test and fail the next runTest with an uncaught exception.
        val stores = ConcurrentHashMap<Pair<Int, String>, TestPreferencesStore>()
        factory = mockk<ProfileDataStoreFactory> {
            every { get(any(), any()) } answers {
                stores.computeIfAbsent(firstArg<Int>() to secondArg<String>()) { TestPreferencesStore() }
            }
            every { isProfileDeleted(any()) } returns false
        }
        // Not ready: the holder does not load by itself, so these tests drive every load explicitly.
        val profileManager = mockk<ProfileManager> {
            every { activeProfileId } returns activeProfileFlow
            every { activeProfileReady } returns MutableStateFlow(false)
        }
        holder = WatchedSeriesStateHolder(factory, profileManager)
    }

    @Test
    fun `loading another profile replaces the previous profile's series`() = runTest {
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
    fun `loadFromDisk is idempotent and preserves in-memory updates`() = runTest {
        factory.get(1, "watched_series_cache").edit {
            it[stringSetPreferencesKey("fully_watched_ids")] = setOf("tt0000001")
        }

        holder.updateWithValidation(
            ids = setOf("tt0000002"),
            validatedIds = setOf("tt0000002"),
            profileId = 1
        )
        holder.loadFromDisk(profileId = 1)
        holder.loadFromDisk(profileId = 1)

        // The write made before the load is applied on top of the persisted ids, not instead of them.
        assertEquals(setOf("tt0000001", "tt0000002"), holder.fullyWatchedSeriesIds.value)
        org.junit.Assert.assertTrue(holder.hasBeenValidated("tt0000002"))
    }

    @Test
    fun `a late validated write after a switch changes neither profile's stored ids`() = runTest {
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
    fun `a write for the new profile is dropped while memory still holds the previous profile's ids`() = runTest {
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

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a load still reading when its profile stops being active publishes nothing`() = runTest {
        val gate = CompletableDeferred<Preferences>()
        val gatedFactory = mockk<ProfileDataStoreFactory> {
            every { get(1, "watched_series_cache") } returns storeReading(flow { emit(gate.await()) })
            every { isProfileDeleted(any()) } returns false
        }
        val gatedHolder = WatchedSeriesStateHolder(gatedFactory, mockk {
            every { activeProfileId } returns activeProfileFlow
            every { activeProfileReady } returns MutableStateFlow(false)
        })

        val loadJob = launch(UnconfinedTestDispatcher(testScheduler)) { gatedHolder.loadFromDisk(profileId = 1) }
        activeProfileFlow.value = 2
        gatedHolder.clearInMemory()
        gate.complete(saved("tt_stale_1"))
        loadJob.join()

        assertEquals(emptySet<String>(), gatedHolder.fullyWatchedSeriesIds.value)
        activeProfileFlow.value = 1
        every { gatedFactory.get(1, "watched_series_cache") } returns storeReading(flowOf(saved("tt_fresh_1")))
        gatedHolder.loadFromDisk(profileId = 1)
        assertEquals(setOf("tt_fresh_1"), gatedHolder.fullyWatchedSeriesIds.value)
    }

    private fun saved(vararg ids: String) =
        preferencesOf(stringSetPreferencesKey("fully_watched_ids") to ids.toSet(), intPreferencesKey("validation_reset_version") to 1)

    private fun storeReading(data: Flow<Preferences>): DataStore<Preferences> = mockk(relaxed = true) { every { this@mockk.data } returns data }
}
