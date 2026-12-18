package com.nuvio.tv.data.local

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DeviceLocalPlayerPreferencesTest {

    private lateinit var tempDir: File
    private lateinit var context: Context
    private lateinit var preferences: DeviceLocalPlayerPreferences

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("device_local_player_prefs_test").toFile()
        context = mockk<Context>(relaxed = true) {
            every { applicationContext } returns this
            every { filesDir } returns tempDir
        }
        preferences = DeviceLocalPlayerPreferences(context)
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun defaultValuesAreFalse() = runTest {
        assertFalse(preferences.playerStatsHudButtonEnabled.first())
        assertFalse(preferences.playerStatsHudActive.first())
        assertFalse(preferences.transparentLetterbox.first())
        assertFalse(preferences.zeroDoviLevel5.first())
        assertEquals(Dv7FelFallbackMode.OFF, preferences.dv7FelFallbackMode.first())
    }

    @Test
    fun transparentLetterboxPersistsOnDevice() = runTest {
        preferences.setTransparentLetterbox(true)
        assertTrue(preferences.transparentLetterbox.first())

        preferences.setTransparentLetterbox(false)
        assertFalse(preferences.transparentLetterbox.first())
    }

    @Test
    fun zeroDoviLevel5PersistsOnDevice() = runTest {
        preferences.setZeroDoviLevel5(true)
        assertTrue(preferences.zeroDoviLevel5.first())

        preferences.setZeroDoviLevel5(false)
        assertFalse(preferences.zeroDoviLevel5.first())
    }

    @Test
    fun dv7FelFallbackModePersistsOnDevice() = runTest {
        preferences.setDv7FelFallbackMode(Dv7FelFallbackMode.HDR10_PLUS_ONLY)
        assertEquals(Dv7FelFallbackMode.HDR10_PLUS_ONLY, preferences.dv7FelFallbackMode.first())

        preferences.setDv7FelFallbackMode(Dv7FelFallbackMode.ALL_FEL)
        assertEquals(Dv7FelFallbackMode.ALL_FEL, preferences.dv7FelFallbackMode.first())

        preferences.setDv7FelFallbackMode(Dv7FelFallbackMode.OFF)
        assertEquals(Dv7FelFallbackMode.OFF, preferences.dv7FelFallbackMode.first())
    }

    @Test
    fun unknownPersistedDv7FelFallbackModeFallsBackToOff() = runTest {
        val storeField = DeviceLocalPlayerPreferences::class.java.getDeclaredField("store")
        storeField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val store = storeField.get(preferences) as androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>
        store.updateData { prefs ->
            prefs.toMutablePreferences().apply {
                this[androidx.datastore.preferences.core.stringPreferencesKey("dv7_fel_fallback_mode")] = "FUTURE_UNKNOWN_MODE"
            }
        }
        assertEquals(Dv7FelFallbackMode.OFF, preferences.dv7FelFallbackMode.first())
    }

    @Test
    fun hdr10PlusToDv81ModeDefaultsToOffAndPersistsOnDevice() = runTest {
        assertEquals(Hdr10PlusToDv81Mode.OFF, preferences.hdr10PlusToDv81Mode.first())

        preferences.setHdr10PlusToDv81Mode(Hdr10PlusToDv81Mode.AUTO)
        assertEquals(Hdr10PlusToDv81Mode.AUTO, preferences.hdr10PlusToDv81Mode.first())

        preferences.setHdr10PlusToDv81Mode(Hdr10PlusToDv81Mode.ON)
        assertEquals(Hdr10PlusToDv81Mode.ON, preferences.hdr10PlusToDv81Mode.first())

        preferences.setHdr10PlusToDv81Mode(Hdr10PlusToDv81Mode.OFF)
        assertEquals(Hdr10PlusToDv81Mode.OFF, preferences.hdr10PlusToDv81Mode.first())
    }

    @Test
    fun unknownPersistedHdr10PlusToDv81ModeFallsBackToOff() = runTest {
        val storeField = DeviceLocalPlayerPreferences::class.java.getDeclaredField("store")
        storeField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val store = storeField.get(preferences) as androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>
        store.updateData { prefs ->
            prefs.toMutablePreferences().apply {
                this[androidx.datastore.preferences.core.stringPreferencesKey("hdr10_plus_to_dv81_mode")] = "FUTURE_MODE"
            }
        }
        assertEquals(Hdr10PlusToDv81Mode.OFF, preferences.hdr10PlusToDv81Mode.first())
    }

    @Test
    fun enablingButtonDoesNotAutoEnableHud() = runTest {
        preferences.setPlayerStatsHudButtonEnabled(true)

        assertTrue(preferences.playerStatsHudButtonEnabled.first())
        assertFalse(preferences.playerStatsHudActive.first())
    }

    @Test
    fun togglingHudActivePersists() = runTest {
        preferences.setPlayerStatsHudButtonEnabled(true)
        preferences.setPlayerStatsHudActive(true)

        assertTrue(preferences.playerStatsHudButtonEnabled.first())
        assertTrue(preferences.playerStatsHudActive.first())

        preferences.setPlayerStatsHudActive(false)
        assertTrue(preferences.playerStatsHudButtonEnabled.first())
        assertFalse(preferences.playerStatsHudActive.first())
    }

    @Test
    fun disablingButtonDisablesHudActiveState() = runTest {
        preferences.setPlayerStatsHudButtonEnabled(true)
        preferences.setPlayerStatsHudActive(true)

        assertTrue(preferences.playerStatsHudButtonEnabled.first())
        assertTrue(preferences.playerStatsHudActive.first())

        // Disabling advanced setting option will disable HUD regardless of previous state
        preferences.setPlayerStatsHudButtonEnabled(false)

        assertFalse(preferences.playerStatsHudButtonEnabled.first())
        assertFalse(preferences.playerStatsHudActive.first())
    }

    @Test
    fun reEnablingButtonKeepsHudDisabled() = runTest {
        preferences.setPlayerStatsHudButtonEnabled(true)
        preferences.setPlayerStatsHudActive(true)
        preferences.setPlayerStatsHudButtonEnabled(false)

        // Re-enabling advanced setting should ONLY enable the button, HUD should remain disabled
        preferences.setPlayerStatsHudButtonEnabled(true)

        assertTrue(preferences.playerStatsHudButtonEnabled.first())
        assertFalse(preferences.playerStatsHudActive.first())
    }
}
