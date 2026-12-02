package com.nuvio.tv.ui.screens.player

import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.nuvio.tv.core.party.PartyRepository
import com.nuvio.tv.core.party.PartyUiState
import com.nuvio.tv.data.local.InternalPlayerEngine
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerPlayPauseTest {
    @Test
    fun `play pause clears ExoPlayer play intent while rebuffering`() {
        assertFalse(toggleWhileBuffering(playWhenReady = true))
    }

    @Test
    fun `play pause restores ExoPlayer play intent when paused while buffering`() {
        assertTrue(toggleWhileBuffering(playWhenReady = false))
    }

    private fun toggleWhileBuffering(playWhenReady: Boolean): Boolean {
        var playIntent = playWhenReady
        val player = mockk<ExoPlayer>(relaxed = true)
        every { player.playbackState } returns Player.STATE_BUFFERING
        every { player.isPlaying } returns false
        every { player.playWhenReady } answers { playIntent }
        every { player.pause() } answers { playIntent = false }
        every { player.play() } answers { playIntent = true }

        val party = mockk<PartyRepository>()
        every { party.state } returns MutableStateFlow(PartyUiState())
        every { party.playback } returns MutableStateFlow(null)
        val controller = mockk<PlayerRuntimeController>(relaxed = true)
        every { controller.currentInternalPlayerEngine } returns InternalPlayerEngine.EXOPLAYER
        every { controller._exoPlayer } returns player
        every { controller._uiState } returns MutableStateFlow(PlayerUiState())
        every { controller.party } returns party

        controller.onEvent(PlayerEvent.OnPlayPause, showPlaybackControls = false)

        return playIntent
    }
}
