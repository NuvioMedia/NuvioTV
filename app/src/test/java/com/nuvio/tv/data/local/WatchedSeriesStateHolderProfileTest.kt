package com.nuvio.tv.data.local

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.nuvio.tv.TestPreferencesStore
import com.nuvio.tv.core.profile.ProfileManager
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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
        }
        val profileManager = mockk<ProfileManager> {
            every { activeProfileId } returns activeProfileFlow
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

        assertEquals(setOf("tt0000002"), holder.fullyWatchedSeriesIds.value)
        org.junit.Assert.assertTrue(holder.hasBeenValidated("tt0000002"))
    }

    @Test
    fun `a write computed for profile 1 after the switch to profile 2 reaches neither profile 2's memory nor its load`() = runTest {
        val idsKey = stringSetPreferencesKey("fully_watched_ids")
        factory.get(1, "watched_series_cache").edit { it[idsKey] = setOf("tt_p1") }
        factory.get(2, "watched_series_cache").edit { it[idsKey] = setOf("tt_p2") }
        holder.loadFromDisk(profileId = 1)

        // Home's switch handler: profile 2 becomes active and the in-memory state is cleared.
        activeProfileFlow.value = 2
        holder.clearInMemory()
        // Profile 1's pipeline outlived the switch and publishes badges built from profile 1's ids.
        holder.updateWithValidation(
            ids = setOf("tt_p1", "tt_p1_new"),
            validatedIds = setOf("tt_p1_new"),
            profileId = 1
        )
        assertEquals(emptySet<String>(), holder.fullyWatchedSeriesIds.value)

        holder.loadFromDisk(profileId = 2)

        assertEquals(setOf("tt_p2"), holder.fullyWatchedSeriesIds.value)
        assertFalse(holder.hasBeenValidated("tt_p1_new"))
        assertEquals(setOf("tt_p2"), factory.get(2, "watched_series_cache").data.first()[idsKey])
        assertEquals(setOf("tt_p1"), factory.get(1, "watched_series_cache").data.first()[idsKey])
    }

    @Test
    fun `a write for the new profile is dropped while memory still holds the previous profile's ids`() = runTest {
        val idsKey = stringSetPreferencesKey("fully_watched_ids")
        factory.get(1, "watched_series_cache").edit { it[idsKey] = setOf("tt_p1") }
        factory.get(2, "watched_series_cache").edit { it[idsKey] = setOf("tt_p2") }
        holder.loadFromDisk(profileId = 1)

        // Profile 2 is active, but Home has not cleared profile 1's ids yet. A writer that takes the
        // active profile adds to the ids it reads, so it would put profile 1's ids into profile 2.
        activeProfileFlow.value = 2
        assertNull(holder.update(holder.fullyWatchedSeriesIds.value + "tt_new"))
        holder.updateWithValidation(holder.fullyWatchedSeriesIds.value + "tt_new", setOf("tt_new"))
        assertEquals(setOf("tt_p1"), holder.fullyWatchedSeriesIds.value)

        holder.loadFromDisk(profileId = 2)

        assertEquals(setOf("tt_p2"), holder.fullyWatchedSeriesIds.value)
        assertFalse(holder.hasBeenValidated("tt_new"))
        assertEquals(setOf("tt_p2"), factory.get(2, "watched_series_cache").data.first()[idsKey])
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun `clearInMemory during suspended loadFromDisk prevents stale profile ids from publishing`() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<androidx.datastore.preferences.core.Preferences>()
        val gatedStore = mockk<androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>>(relaxed = true) {
            every { data } returns kotlinx.coroutines.flow.flow { emit(gate.await()) }
        }
        val gatedFactory = mockk<ProfileDataStoreFactory> {
            every { get(1, "watched_series_cache") } returns gatedStore
        }
        val profileManager = mockk<ProfileManager> {
            every { activeProfileId } returns activeProfileFlow
        }
        val gatedHolder = WatchedSeriesStateHolder(gatedFactory, profileManager)

        val loadJob = launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
            gatedHolder.loadFromDisk(profileId = 1)
        }
        // Invalidate in-memory state while loadFromDisk(1) is suspended waiting on DataStore.
        gatedHolder.clearInMemory()

        gate.complete(
            androidx.datastore.preferences.core.preferencesOf(
                stringSetPreferencesKey("fully_watched_ids") to setOf("tt_stale_1"),
                androidx.datastore.preferences.core.intPreferencesKey("validation_reset_version") to 1
            )
        )
        loadJob.join()

        assertEquals(
            "Stale load invalidated by clearInMemory must not publish old profile ids",
            emptySet<String>(),
            gatedHolder.fullyWatchedSeriesIds.value
        )

        // loadedForProfileId must not have been set to 1, so a subsequent loadFromDisk(1) still loads.
        val freshStore = mockk<androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>>(relaxed = true) {
            every { data } returns kotlinx.coroutines.flow.flowOf(
                androidx.datastore.preferences.core.preferencesOf(
                    stringSetPreferencesKey("fully_watched_ids") to setOf("tt_fresh_1"),
                    androidx.datastore.preferences.core.intPreferencesKey("validation_reset_version") to 1
                )
            )
        }
        every { gatedFactory.get(1, "watched_series_cache") } returns freshStore
        gatedHolder.loadFromDisk(profileId = 1)
        assertEquals(setOf("tt_fresh_1"), gatedHolder.fullyWatchedSeriesIds.value)
    }
}
