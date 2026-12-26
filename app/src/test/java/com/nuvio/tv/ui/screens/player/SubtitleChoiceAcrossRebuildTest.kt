package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.data.local.InternalPlayerEngine
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubtitleChoiceAcrossRebuildTest {

    private var persisted: PlayerRuntimeController.TrackPreference? = null

    private val signs = TrackInfo(
        index = 0,
        name = "Signs & Songs",
        language = "en",
        trackId = "4",
        isForced = true,
        isSelected = true
    )
    private val dialogue = TrackInfo(index = 1, name = "Dialogue", language = "en", trackId = "5")
    private val japanese = TrackInfo(index = 1, name = "Japanese", language = "ja", trackId = "3")

    private fun controller(state: PlayerUiState): PlayerRuntimeController {
        val controller = mockk<PlayerRuntimeController>(relaxed = true)
        every { controller._uiState } returns MutableStateFlow(state)
        every { controller._exoPlayer } returns null
        every { controller.exoPlayerView } returns null
        every { controller.exoSubtitleViewRef } returns null
        every { controller.currentInternalPlayerEngine } returns InternalPlayerEngine.EXOPLAYER
        every { controller.pendingEngineSwitchTrackPreference } returns null
        every { controller.persistedTrackPreference } answers { persisted }
        every { controller.persistedTrackPreference = any() } answers { persisted = firstArg() }
        return controller
    }

    @Test
    fun `addon subtitles arriving before the rebuilt player's tracks keep the chosen subtitle`() {
        val controller = controller(PlayerUiState(subtitleTracks = listOf(signs, dialogue), selectedSubtitleTrackIndex = 1))
        val choice = PlayerRuntimeController.RememberedSubtitleSelection.Internal(
            track = PlayerRuntimeController.RememberedTrackSelection(language = "en", name = "Dialogue")
        )
        persisted = PlayerRuntimeController.TrackPreference(subtitle = choice)

        controller.resetAddonSubtitleStateForNewStream()
        controller.applyPersistedTrackPreference(
            audioTracks = controller._uiState.value.audioTracks,
            subtitleTracks = controller._uiState.value.subtitleTracks
        )
        assertEquals(choice, persisted?.subtitle)

        controller.applyPersistedTrackPreference(audioTracks = emptyList(), subtitleTracks = listOf(signs, dialogue))
        assertEquals(1, controller._uiState.value.selectedSubtitleTrackIndex)
        assertNull(persisted)
    }

    @Test
    fun `a rebuild keeps the chosen subtitle while the audio choice is still being applied`() {
        val controller = controller(
            PlayerUiState(
                audioTracks = listOf(japanese),
                subtitleTracks = listOf(signs, dialogue),
                selectedSubtitleTrackIndex = 1
            )
        )
        val audio = PlayerRuntimeController.RememberedTrackSelection(language = "ja", name = "Japanese")
        persisted = PlayerRuntimeController.TrackPreference(audio = audio)

        controller.releasePlayer(flushPlaybackState = false)

        assertEquals(audio, persisted?.audio)
        assertEquals(
            "Dialogue",
            (persisted?.subtitle as? PlayerRuntimeController.RememberedSubtitleSelection.Internal)?.track?.name
        )
    }

    @Test
    fun `a rebuild keeps the audio track chosen earlier`() {
        val english = TrackInfo(index = 0, name = "English", language = "en", trackId = "2", isSelected = true)
        val audio = PlayerRuntimeController.RememberedTrackSelection(language = "ja", name = "Japanese")
        val controller = controller(
            PlayerUiState(subtitleTracks = listOf(signs, dialogue), selectedSubtitleTrackIndex = 1)
        )
        every { controller.rememberedTrackPreference } returns PlayerRuntimeController.TrackPreference(audio = audio)

        controller.releasePlayer(flushPlaybackState = false)
        controller.applyPersistedTrackPreference(
            audioTracks = listOf(english, japanese),
            subtitleTracks = listOf(signs, dialogue)
        )

        assertEquals(1, controller._uiState.value.selectedAudioTrackIndex)
        assertEquals(1, controller._uiState.value.selectedSubtitleTrackIndex)
    }
}
