package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.ui.screens.player.autosync.AutoSyncState
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncVia
import org.junit.Assert.assertEquals
import org.junit.Test

class SubtitleSyncActionsTest {
    private fun panel(audio: Boolean = true, override: AutoSyncOverride? = null) =
        SubtitleSyncPanelState(subtitleUrl = "https://subs/a.srt", audioSyncAvailable = audio, override = override)

    @Test
    fun `embedded sync offers audio and turning off`() {
        assertEquals(
            listOf(SubtitleSyncAction.FORCE_AUDIO, SubtitleSyncAction.DISABLE),
            subtitleSyncActions(panel(), AutoSyncState.SYNCED, AutoSyncVia.EMBEDDED, embeddedSynced = true),
        )
        assertEquals(
            listOf(SubtitleSyncAction.FORCE_AUDIO, SubtitleSyncAction.DISABLE),
            subtitleSyncActions(panel(), AutoSyncState.NOT_NEEDED, AutoSyncVia.EMBEDDED, embeddedSynced = true),
        )
    }

    @Test
    fun `audio is not offered when the audio sync is unavailable`() {
        assertEquals(
            listOf(SubtitleSyncAction.DISABLE),
            subtitleSyncActions(panel(audio = false), AutoSyncState.SYNCED, AutoSyncVia.EMBEDDED, embeddedSynced = true),
        )
    }

    @Test
    fun `audio is not offered before the embedded result or after the audio already synced`() {
        assertEquals(
            listOf(SubtitleSyncAction.DISABLE),
            subtitleSyncActions(panel(), AutoSyncState.IN_PROGRESS, AutoSyncVia.EMBEDDED, embeddedSynced = false),
        )
        assertEquals(
            listOf(SubtitleSyncAction.DISABLE),
            subtitleSyncActions(panel(), AutoSyncState.SYNCED, AutoSyncVia.AUDIO, embeddedSynced = false),
        )
    }

    @Test
    fun `forced audio returns to embedded only when the embedded sync worked`() {
        val forced = panel(override = AutoSyncOverride.AUDIO)
        assertEquals(
            listOf(SubtitleSyncAction.USE_EMBEDDED, SubtitleSyncAction.DISABLE),
            subtitleSyncActions(forced, AutoSyncState.SYNCED, AutoSyncVia.AUDIO, embeddedSynced = true),
        )
        assertEquals(
            listOf(SubtitleSyncAction.DISABLE),
            subtitleSyncActions(forced, AutoSyncState.SYNCED, AutoSyncVia.AUDIO, embeddedSynced = false),
        )
    }

    @Test
    fun `turned off subtitle only offers turning it back on`() {
        assertEquals(
            listOf(SubtitleSyncAction.ENABLE),
            subtitleSyncActions(
                panel(override = AutoSyncOverride.DISABLED),
                AutoSyncState.DISABLED,
                AutoSyncVia.EMBEDDED,
                embeddedSynced = true,
            ),
        )
    }
}
