package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.data.local.NightMode
import com.nuvio.tv.data.local.PerFileAudioSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PerFileAudioPanelSettingsTest {

    private val snapshotA = PerFileAudioSettings(
        audioDelayFileAdjustMs = 250,
        audioDelayStreamAdjustMs = -100,
        audioAmplificationDb = 4,
        centerMixLevelDb = 6,
        nightMode = NightMode.STRONG,
        persistAcrossSessions = true
    )

    @Test
    fun `snapshot for a file wins over every global default`() {
        val resolved = resolvePerFileAudioSettings(
            snapshot = snapshotA,
            globalNightMode = NightMode.LIGHT,
            globalAudioAmplificationDb = 1,
            globalCenterMixLevelDb = 2,
            globalPersistAudioAmplification = true
        )

        assertEquals(snapshotA, resolved)
    }

    @Test
    fun `file without snapshot uses global defaults and keep-across-sessions off`() {
        val resolved = resolvePerFileAudioSettings(
            snapshot = null,
            globalNightMode = NightMode.MEDIUM,
            globalAudioAmplificationDb = 3,
            globalCenterMixLevelDb = 5,
            globalPersistAudioAmplification = true
        )

        assertEquals(
            PerFileAudioSettings(
                audioDelayFileAdjustMs = 0,
                audioDelayStreamAdjustMs = 0,
                audioAmplificationDb = 3,
                centerMixLevelDb = 5,
                nightMode = NightMode.MEDIUM,
                persistAcrossSessions = false
            ),
            resolved
        )
    }

    @Test
    fun `amplification and center mix defaults stay at zero when global persist is off`() {
        val resolved = resolvePerFileAudioSettings(
            snapshot = null,
            globalNightMode = NightMode.LIGHT,
            globalAudioAmplificationDb = 8,
            globalCenterMixLevelDb = 9,
            globalPersistAudioAmplification = false
        )

        assertEquals(0, resolved.audioAmplificationDb)
        assertEquals(0, resolved.centerMixLevelDb)
        assertEquals(NightMode.LIGHT, resolved.nightMode)
        assertFalse(resolved.persistAcrossSessions)
    }

    @Test
    fun `settings saved for one file do not leak into another file`() {
        // File A has a snapshot; file B has none, so B resolves from defaults only.
        val resolvedB = resolvePerFileAudioSettings(
            snapshot = null,
            globalNightMode = NightMode.OFF,
            globalAudioAmplificationDb = 0,
            globalCenterMixLevelDb = 0,
            globalPersistAudioAmplification = false
        )

        assertEquals(0, resolvedB.audioDelayFileAdjustMs)
        assertEquals(0, resolvedB.audioDelayStreamAdjustMs)
        assertEquals(0, resolvedB.audioAmplificationDb)
        assertEquals(0, resolvedB.centerMixLevelDb)
        assertEquals(NightMode.OFF, resolvedB.nightMode)
        assertFalse(resolvedB.persistAcrossSessions)
    }

    @Test
    fun `only a snapshot with keep-across-sessions on writes global defaults`() {
        assertTrue(snapshotA.shouldWriteGlobalDefaults())
        assertFalse(snapshotA.copy(persistAcrossSessions = false).shouldWriteGlobalDefaults())
    }

    @Test
    fun `key prefers the video id so episodes stay separate`() {
        assertEquals(
            "tt123:1:2",
            audioPanelSettingsKey(
                videoId = "tt123:1:2",
                contentId = "tt123",
                season = 1,
                episode = 2
            )
        )
        assertEquals(
            "tt123:1:3",
            audioPanelSettingsKey(
                videoId = "tt123:1:3",
                contentId = "tt123",
                season = 1,
                episode = 3
            )
        )
    }

    @Test
    fun `key falls back to content and episode when there is no video id`() {
        assertEquals(
            "tt123:2:4",
            audioPanelSettingsKey(videoId = null, contentId = "tt123", season = 2, episode = 4)
        )
        assertEquals(
            "tt456",
            audioPanelSettingsKey(videoId = "  ", contentId = "tt456", season = null, episode = null)
        )
    }

    @Test
    fun `no stable id means session-only settings`() {
        assertNull(audioPanelSettingsKey(videoId = null, contentId = null, season = null, episode = null))
        assertNull(audioPanelSettingsKey(videoId = "", contentId = " ", season = 1, episode = 1))
    }
}
