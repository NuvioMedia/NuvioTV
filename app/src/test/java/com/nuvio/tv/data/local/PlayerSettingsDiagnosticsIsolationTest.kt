package com.nuvio.tv.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.nuvio.tv.core.player.LastPlaybackDiagnostics
import com.nuvio.tv.core.profile.ProfileManager
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

class PlayerSettingsDiagnosticsIsolationTest {

    @get:Rule val folder = TemporaryFolder()

    private val diagnosticsKey = stringPreferencesKey("last_playback_diagnostics_json")
    private val lastMigrationKey = booleanPreferencesKey("migration_vod_cache_back_buffer_zeroed_done")

    @Test
    fun `setLastPlaybackDiagnostics persists to separate playback_diagnostics store and emits via flow`() = runBlocking {
        val harness = createHarness()
        harness.awaitInitialMigration(1)
        harness.resetUpdateCounts()

        assertEquals(LastPlaybackDiagnostics.EMPTY, harness.dataStore.lastPlaybackDiagnostics.first())

        val firstSnapshot = LastPlaybackDiagnostics(
            timestampMs = 1_700_000_000_000L,
            host = "stream.example.com",
            streamUrl = "https://stream.example.com/movie.mkv",
            videoBitrate = 12_500_000,
            durationMs = 7_200_000L,
            hdrCapsKnown = true,
            displayDv = true,
            displayHdr10 = true,
            dv7ModeRequested = "AUTO",
            dv7ModeEffective = "DV81_LIBDOVI",
            firstFrameMs = 420L,
            videoResolution = "3840x2160",
            videoCodec = "Dolby Vision",
            videoHdrType = "Dolby Vision",
            rebufferCount = 1,
            rebufferTotalMs = 350L,
            result = "Played"
        )

        harness.dataStore.setLastPlaybackDiagnostics(firstSnapshot)

        assertEquals(firstSnapshot, harness.dataStore.lastPlaybackDiagnostics.first())
        assertEquals(1, harness.diagnosticsStore(1).updateCount)
        assertEquals(0, harness.playerSettingsStore(1).updateCount)
        assertNotNull(harness.diagnosticsStore(1).value[diagnosticsKey])
        assertNull(harness.playerSettingsStore(1).value[diagnosticsKey])

        val secondSnapshot = firstSnapshot.copy(
            timestampMs = 1_700_000_010_000L,
            rebufferCount = 3,
            rebufferTotalMs = 1_200L,
            result = "Error: timeout"
        )
        harness.dataStore.setLastPlaybackDiagnostics(secondSnapshot)

        assertEquals(secondSnapshot, harness.dataStore.lastPlaybackDiagnostics.first())
        assertEquals(2, harness.diagnosticsStore(1).updateCount)
        assertEquals(0, harness.playerSettingsStore(1).updateCount)
    }

    @Test
    fun `setLastPlaybackDiagnostics does not trigger playerSettings or sibling player flows`() = runBlocking {
        val harness = createHarness()
        harness.awaitInitialMigration(1)
        // Avoid Resources.getSystem() lookup on JVM unit tests when preferred subtitle language is unset
        harness.dataStore.setSubtitlePreferredLanguage("en")
        harness.resetUpdateCounts()

        val playerSettingsEmissions = CopyOnWriteArrayList<PlayerSettings>()
        val useLibassEmissions = CopyOnWriteArrayList<Boolean>()
        val initialSettingsReady = CompletableDeferred<Unit>()
        val initialLibassReady = CompletableDeferred<Unit>()
        val sentinelSettingsReady = CompletableDeferred<Unit>()
        val subtitleSizeLibassReady = CompletableDeferred<Unit>()
        val sentinelLibassReady = CompletableDeferred<Unit>()

        val settingsJob = launch(Dispatchers.IO) {
            harness.dataStore.playerSettings.collect { settings ->
                playerSettingsEmissions.add(settings)
                if (playerSettingsEmissions.size == 1) initialSettingsReady.complete(Unit)
                if (settings.subtitleStyle.size == 135) sentinelSettingsReady.complete(Unit)
            }
        }
        val libassJob = launch(Dispatchers.IO) {
            harness.dataStore.useLibass.collect { enabled ->
                useLibassEmissions.add(enabled)
                if (useLibassEmissions.size == 1) initialLibassReady.complete(Unit)
                if (useLibassEmissions.size == 2) subtitleSizeLibassReady.complete(Unit)
                if (!enabled) sentinelLibassReady.complete(Unit)
            }
        }

        try {
            withTimeout(5_000) {
                initialSettingsReady.await()
                initialLibassReady.await()
            }
            harness.resetUpdateCounts()

            // Simulate the full playback lifecycle diagnostics writes (init, first frame, end)
            harness.dataStore.setLastPlaybackDiagnostics(
                LastPlaybackDiagnostics(timestampMs = 1L, host = "a.example", result = "Pending")
            )
            harness.dataStore.setLastPlaybackDiagnostics(
                LastPlaybackDiagnostics(timestampMs = 2L, host = "a.example", firstFrameMs = 300L, result = "Played")
            )
            harness.dataStore.setLastPlaybackDiagnostics(
                LastPlaybackDiagnostics(timestampMs = 3L, host = "a.example", rebufferCount = 2, result = "Played")
            )

            assertEquals(3L, harness.dataStore.lastPlaybackDiagnostics.first().timestampMs)
            assertEquals(3, harness.diagnosticsStore(1).updateCount)
            assertEquals(0, harness.playerSettingsStore(1).updateCount)

            // Perform one real player_settings write as a deterministic synchronization barrier
            harness.dataStore.setSubtitleSize(135)
            withTimeout(5_000) {
                sentinelSettingsReady.await()
                subtitleSizeLibassReady.await()
            }

            // Exactly 2 emissions: initial + sentinel subtitle size update (0 from diagnostics writes)
            assertEquals(2, playerSettingsEmissions.size)
            assertEquals(100, playerSettingsEmissions[0].subtitleStyle.size)
            assertEquals(135, playerSettingsEmissions[1].subtitleStyle.size)

            // Now flip useLibass and verify only initial + subtitleSize + useLibass (no diagnostics writes)
            harness.dataStore.setUseLibass(false)
            withTimeout(5_000) { sentinelLibassReady.await() }
            assertEquals(listOf(true, true, false), useLibassEmissions)
        } finally {
            settingsJob.cancel()
            libassJob.cancel()
        }
    }

    @Test
    fun `updating player settings does not trigger lastPlaybackDiagnostics emissions`() = runBlocking {
        val harness = createHarness()
        harness.awaitInitialMigration(1)
        harness.resetUpdateCounts()

        val diagnosticsEmissions = CopyOnWriteArrayList<LastPlaybackDiagnostics>()
        val initialReady = CompletableDeferred<Unit>()
        val sentinelReady = CompletableDeferred<Unit>()

        val diagnosticsJob = launch(Dispatchers.IO) {
            harness.dataStore.lastPlaybackDiagnostics.collect { diag ->
                diagnosticsEmissions.add(diag)
                if (diagnosticsEmissions.size == 1) initialReady.complete(Unit)
                if (diag.host == "sentinel.example") sentinelReady.complete(Unit)
            }
        }

        try {
            withTimeout(5_000) { initialReady.await() }

            harness.dataStore.setSubtitleSize(120)
            harness.dataStore.setUseLibass(false)
            harness.dataStore.setAutoSwitchInternalPlayerOnError(true)

            assertEquals(3, harness.playerSettingsStore(1).updateCount)
            assertEquals(0, harness.diagnosticsStore(1).updateCount)

            val sentinel = LastPlaybackDiagnostics(timestampMs = 42L, host = "sentinel.example", result = "Played")
            harness.dataStore.setLastPlaybackDiagnostics(sentinel)
            withTimeout(5_000) { sentinelReady.await() }

            assertEquals(listOf(LastPlaybackDiagnostics.EMPTY, sentinel), diagnosticsEmissions)
        } finally {
            diagnosticsJob.cancel()
        }
    }

    @Test
    fun `lastPlaybackDiagnostics is isolated per profile`() = runBlocking {
        val harness = createHarness()
        harness.awaitInitialMigration(1)

        val profile1Diag = LastPlaybackDiagnostics(timestampMs = 100L, host = "profile1.example", result = "Played")
        val profile2Diag = LastPlaybackDiagnostics(timestampMs = 200L, host = "profile2.example", result = "Error: 403")

        harness.dataStore.setLastPlaybackDiagnostics(profile1Diag)
        assertEquals(profile1Diag, harness.dataStore.lastPlaybackDiagnostics.first())

        harness.activeProfileId.value = 2
        harness.awaitInitialMigration(2)
        assertEquals(LastPlaybackDiagnostics.EMPTY, harness.dataStore.lastPlaybackDiagnostics.first())

        harness.dataStore.setLastPlaybackDiagnostics(profile2Diag)
        assertEquals(profile2Diag, harness.dataStore.lastPlaybackDiagnostics.first())
        assertNull(harness.playerSettingsStore(2).value[diagnosticsKey])

        harness.activeProfileId.value = 1
        assertEquals(profile1Diag, harness.dataStore.lastPlaybackDiagnostics.first())

        harness.activeProfileId.value = 2
        assertEquals(profile2Diag, harness.dataStore.lastPlaybackDiagnostics.first())
    }

    @Test
    fun `ProfileDataStoreFactory stores playback_diagnostics in dedicated profile files and clears on clearProfile`() = runBlocking {
        val tempDir = folder.root
        val factory = ProfileDataStoreFactory(testContext())
        try {
            val p1Diag = LastPlaybackDiagnostics(timestampMs = 10L, host = "p1.example", result = "Played")
            val p2Diag = LastPlaybackDiagnostics(timestampMs = 20L, host = "p2.example", result = "Played")

            factory.get(1, PlayerSettingsDataStore.DIAGNOSTICS_FEATURE).edit {
                it[diagnosticsKey] = p1Diag.toJson()
            }
            factory.get(2, PlayerSettingsDataStore.DIAGNOSTICS_FEATURE).edit {
                it[diagnosticsKey] = p2Diag.toJson()
            }

            val p1File = File(tempDir, "datastore/${PlayerSettingsDataStore.DIAGNOSTICS_FEATURE}.preferences_pb")
            val p2File = File(tempDir, "datastore/${PlayerSettingsDataStore.DIAGNOSTICS_FEATURE}_p2.preferences_pb")
            assertTrue("Expected profile 1 diagnostics file to exist", p1File.exists())
            assertTrue("Expected profile 2 diagnostics file to exist", p2File.exists())

            factory.clearProfile(2)

            val p1Stored = factory.get(1, PlayerSettingsDataStore.DIAGNOSTICS_FEATURE).data.first()[diagnosticsKey]
            val p2Stored = factory.get(2, PlayerSettingsDataStore.DIAGNOSTICS_FEATURE).data.first()[diagnosticsKey]
            assertEquals(p1Diag, LastPlaybackDiagnostics.fromJson(p1Stored!!))
            assertNull(p2Stored)
        } finally {
            factory.clearProfileScopedData()
        }
    }

    private fun testContext() = mockk<Context>(relaxed = true) {
        every { applicationContext } returns this
        every { filesDir } returns folder.root
    }

    private fun createHarness(): Harness {
        val stores = ConcurrentHashMap<Pair<Int, String>, TestPreferencesDataStore>()
        val factory = mockk<ProfileDataStoreFactory>()
        every { factory.get(any(), any()) } answers {
            val profileId = firstArg<Int>()
            val feature = secondArg<String>()
            stores.computeIfAbsent(profileId to feature) { TestPreferencesDataStore() }
        }
        val activeProfileId = MutableStateFlow(1)
        val profileManager = mockk<ProfileManager>(relaxed = true) {
            every { this@mockk.activeProfileId } returns activeProfileId
        }
        val dataStore = PlayerSettingsDataStore(factory, profileManager, testContext())
        return Harness(dataStore, activeProfileId, stores)
    }

    private inner class Harness(
        val dataStore: PlayerSettingsDataStore,
        val activeProfileId: MutableStateFlow<Int>,
        private val stores: ConcurrentHashMap<Pair<Int, String>, TestPreferencesDataStore>
    ) {
        fun playerSettingsStore(profileId: Int): TestPreferencesDataStore =
            stores.computeIfAbsent(profileId to "player_settings") { TestPreferencesDataStore() }

        fun diagnosticsStore(profileId: Int): TestPreferencesDataStore =
            stores.computeIfAbsent(profileId to PlayerSettingsDataStore.DIAGNOSTICS_FEATURE) { TestPreferencesDataStore() }

        suspend fun awaitInitialMigration(profileId: Int) {
            withTimeout(5_000) {
                playerSettingsStore(profileId).data.first { prefs ->
                    prefs[lastMigrationKey] == true
                }
            }
        }

        fun resetUpdateCounts() {
            stores.values.forEach { it.resetUpdateCount() }
        }
    }

    private class TestPreferencesDataStore(
        initial: Preferences = emptyPreferences()
    ) : DataStore<Preferences> {
        private val mutex = Mutex()
        private val state = MutableStateFlow(initial)

        override val data: Flow<Preferences> = state

        var updateCount: Int = 0
            private set

        val value: Preferences
            get() = state.value

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            return mutex.withLock {
                transform(state.value).also { updated ->
                    updateCount += 1
                    state.value = updated
                }
            }
        }

        fun resetUpdateCount() {
            updateCount = 0
        }
    }
}
