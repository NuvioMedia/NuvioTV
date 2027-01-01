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

    @Test
    fun playbackExpandedSectionsPersistOnDevice() = runTest {
        assertTrue(preferences.playbackExpandedSections.first().isEmpty())

        preferences.togglePlaybackExpandedSection("PLAYER")
        assertEquals(setOf("PLAYER"), preferences.playbackExpandedSections.first())

        preferences.togglePlaybackExpandedSection("STREAM_SELECTION")
        assertEquals(setOf("PLAYER", "STREAM_SELECTION"), preferences.playbackExpandedSections.first())

        preferences.togglePlaybackExpandedSection("PLAYER")
        assertEquals(setOf("STREAM_SELECTION"), preferences.playbackExpandedSections.first())
    }
}
