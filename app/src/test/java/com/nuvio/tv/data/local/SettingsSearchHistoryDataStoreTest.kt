package com.nuvio.tv.data.local

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.nuvio.tv.core.profile.ProfileManager
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SettingsSearchHistoryDataStoreTest {

    private lateinit var tempDir: File
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var activeProfileId: MutableStateFlow<Int>
    private lateinit var dataStore: SettingsSearchHistoryDataStore

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("settings_search_history_test").toFile()
        dataStoreScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        activeProfileId = MutableStateFlow(1)

        val stores = mutableMapOf<Pair<Int, String>, DataStore<Preferences>>()
        val factory = mockk<ProfileDataStoreFactory> {
            every { get(any(), any()) } answers {
                val profileId = firstArg<Int>()
                val featureName = secondArg<String>()
                stores.getOrPut(profileId to featureName) {
                    PreferenceDataStoreFactory.create(
                        scope = dataStoreScope,
                        produceFile = { File(tempDir, "${featureName}_p$profileId.preferences_pb") }
                    )
                }
            }
        }
        val profileManager = mockk<ProfileManager> {
            every { activeProfileId } returns this@SettingsSearchHistoryDataStoreTest.activeProfileId
        }
        dataStore = SettingsSearchHistoryDataStore(
            factory = factory,
            profileManager = profileManager
        )
    }

    @After
    fun tearDown() {
        dataStoreScope.cancel()
        tempDir.deleteRecursively()
    }

    @Test
    fun `recordOpenedEntry prepends newest key and deduplicates exact repeats`() = runTest {
        dataStore.recordOpenedEntry("appearance_theme")
        dataStore.recordOpenedEntry("playback_video_afr")
        dataStore.recordOpenedEntry("appearance_theme")

        assertEquals(
            listOf("appearance_theme", "playback_video_afr"),
            dataStore.recentEntryKeys.first()
        )
    }

    @Test
    fun `recordOpenedEntry does not prefix collapse similar setting keys`() = runTest {
        dataStore.recordOpenedEntry("playback_video_dv7")
        dataStore.recordOpenedEntry("playback_video_dv7_preserve")

        assertEquals(
            listOf("playback_video_dv7_preserve", "playback_video_dv7"),
            dataStore.recentEntryKeys.first()
        )
    }

    @Test
    fun `recordOpenedEntry enforces maxItems limit`() = runTest {
        dataStore.recordOpenedEntry("k1", maxItems = 3)
        dataStore.recordOpenedEntry("k2", maxItems = 3)
        dataStore.recordOpenedEntry("k3", maxItems = 3)
        dataStore.recordOpenedEntry("k4", maxItems = 3)

        assertEquals(listOf("k4", "k3", "k2"), dataStore.recentEntryKeys.first())
    }

    @Test
    fun `clearRecentEntries empties history`() = runTest {
        dataStore.recordOpenedEntry("appearance_theme")
        dataStore.recordOpenedEntry("playback_video_afr")
        dataStore.clearRecentEntries()

        assertTrue(dataStore.recentEntryKeys.first().isEmpty())
    }

    @Test
    fun `recent entries are isolated per active profile`() = runTest {
        activeProfileId.value = 1
        dataStore.recordOpenedEntry("appearance_theme")

        activeProfileId.value = 2
        assertTrue(dataStore.recentEntryKeys.first().isEmpty())
        dataStore.recordOpenedEntry("playback_sub_libass")
        assertEquals(listOf("playback_sub_libass"), dataStore.recentEntryKeys.first())

        activeProfileId.value = 1
        assertEquals(listOf("appearance_theme"), dataStore.recentEntryKeys.first())
    }
}
