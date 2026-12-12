package com.nuvio.tv.data.local

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.domain.model.HomeLayout
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutPreferenceDataStoreSearchLayoutTest {

    @Test
    fun `search layout defaults to follow home and matches home layout`() = runTest {
        val harness = createHarness()

        assertTrue(harness.dataStore.searchLayoutFollowHome.first())
        assertEquals(HomeLayout.MODERN, harness.dataStore.searchLayout.first())

        harness.dataStore.setLayout(HomeLayout.GRID)
        assertEquals(HomeLayout.GRID, harness.dataStore.searchLayout.first())
    }

    @Test
    fun `disabling follow home snapshots current home layout and isolates search changes`() = runTest {
        val harness = createHarness()
        harness.dataStore.setLayout(HomeLayout.GRID)
        harness.dataStore.setModernHeroFullScreenBackdropEnabled(true)
        harness.dataStore.setClassicFocusGradientEnabled(true)

        harness.dataStore.setSearchLayoutFollowHome(false)
        assertFalse(harness.dataStore.searchLayoutFollowHome.first())
        assertEquals(HomeLayout.GRID, harness.dataStore.searchLayout.first())
        assertTrue(harness.dataStore.searchModernHeroFullScreenBackdropEnabled.first())
        assertTrue(harness.dataStore.searchClassicFocusGradientEnabled.first())

        harness.dataStore.setLayout(HomeLayout.CLASSIC)
        harness.dataStore.setModernHeroFullScreenBackdropEnabled(false)
        harness.dataStore.setClassicFocusGradientEnabled(false)
        assertEquals(HomeLayout.GRID, harness.dataStore.searchLayout.first())
        assertTrue(harness.dataStore.searchModernHeroFullScreenBackdropEnabled.first())
        assertTrue(harness.dataStore.searchClassicFocusGradientEnabled.first())

        harness.dataStore.setSearchLayout(HomeLayout.MODERN)
        harness.dataStore.setSearchModernHeroFullScreenBackdropEnabled(false)
        harness.dataStore.setSearchClassicFocusGradientEnabled(false)
        assertEquals(HomeLayout.CLASSIC, harness.dataStore.selectedLayout.first())
        assertEquals(HomeLayout.MODERN, harness.dataStore.searchLayout.first())
        assertFalse(harness.dataStore.searchModernHeroFullScreenBackdropEnabled.first())
        assertFalse(harness.dataStore.searchClassicFocusGradientEnabled.first())

        harness.dataStore.setSearchLayoutFollowHome(true)
        assertTrue(harness.dataStore.searchLayoutFollowHome.first())
        harness.dataStore.setSearchLayoutFollowHome(false)
        assertEquals(HomeLayout.MODERN, harness.dataStore.searchLayout.first())
    }

    @Test
    fun `search layout preferences are isolated per profile`() = runTest {
        val harness = createHarness()
        harness.dataStore.setSearchLayoutFollowHome(false)
        harness.dataStore.setSearchLayout(HomeLayout.CLASSIC)

        harness.activeProfileId.value = 2
        assertTrue(harness.dataStore.searchLayoutFollowHome.first())
        assertEquals(HomeLayout.MODERN, harness.dataStore.searchLayout.first())

        harness.activeProfileId.value = 1
        assertFalse(harness.dataStore.searchLayoutFollowHome.first())
        assertEquals(HomeLayout.CLASSIC, harness.dataStore.searchLayout.first())
    }

    @Test
    fun `discover layout follows home by default snapshots when disabled and isolates per profile`() = runTest {
        val harness = createHarness()

        assertTrue(harness.dataStore.discoverLayoutFollowHome.first())
        assertEquals(HomeLayout.MODERN, harness.dataStore.discoverLayout.first())

        harness.dataStore.setLayout(HomeLayout.CLASSIC)
        harness.dataStore.setModernHeroFullScreenBackdropEnabled(true)
        harness.dataStore.setClassicFocusGradientEnabled(true)
        assertEquals(HomeLayout.CLASSIC, harness.dataStore.discoverLayout.first())

        harness.dataStore.setDiscoverLayoutFollowHome(false)
        assertFalse(harness.dataStore.discoverLayoutFollowHome.first())
        assertEquals(HomeLayout.CLASSIC, harness.dataStore.discoverLayout.first())
        assertTrue(harness.dataStore.discoverModernHeroFullScreenBackdropEnabled.first())
        assertTrue(harness.dataStore.discoverClassicFocusGradientEnabled.first())

        harness.dataStore.setLayout(HomeLayout.GRID)
        harness.dataStore.setDiscoverLayout(HomeLayout.MODERN)
        harness.dataStore.setDiscoverModernHeroFullScreenBackdropEnabled(false)
        harness.dataStore.setDiscoverClassicFocusGradientEnabled(false)
        assertEquals(HomeLayout.GRID, harness.dataStore.selectedLayout.first())
        assertEquals(HomeLayout.MODERN, harness.dataStore.discoverLayout.first())
        assertFalse(harness.dataStore.discoverModernHeroFullScreenBackdropEnabled.first())
        assertFalse(harness.dataStore.discoverClassicFocusGradientEnabled.first())

        harness.activeProfileId.value = 2
        assertTrue(harness.dataStore.discoverLayoutFollowHome.first())
        assertEquals(HomeLayout.MODERN, harness.dataStore.discoverLayout.first())

        harness.activeProfileId.value = 1
        assertFalse(harness.dataStore.discoverLayoutFollowHome.first())
        assertEquals(HomeLayout.MODERN, harness.dataStore.discoverLayout.first())
    }

    private fun createHarness(): Harness {
        val stores = mutableMapOf<Int, InMemoryPreferencesDataStore>()
        val factory = mockk<ProfileDataStoreFactory> {
            every { get(any(), any()) } answers {
                val profileId = firstArg<Int>()
                stores.getOrPut(profileId) { InMemoryPreferencesDataStore() }
            }
        }
        val activeProfileId = MutableStateFlow(1)
        val profileManager = mockk<ProfileManager> {
            every { this@mockk.activeProfileId } returns activeProfileId
        }
        return Harness(
            dataStore = LayoutPreferenceDataStore(factory, profileManager),
            activeProfileId = activeProfileId
        )
    }

    private data class Harness(
        val dataStore: LayoutPreferenceDataStore,
        val activeProfileId: MutableStateFlow<Int>
    )

    private class InMemoryPreferencesDataStore : DataStore<Preferences> {
        private val mutex = Mutex()
        private val state = MutableStateFlow(emptyPreferences())

        override val data: Flow<Preferences> = state

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            mutex.withLock {
                transform(state.value).also { state.value = it }
            }
    }
}
