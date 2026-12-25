package com.nuvio.tv.ui.screens.player

import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.nuvio.tv.core.hue.HuePlaybackCoordinator
import com.nuvio.tv.core.hue.huePlaybackKey
import com.nuvio.tv.core.party.PartyRepository
import com.nuvio.tv.core.party.PartyUiState
import com.nuvio.tv.data.local.InternalPlayerEngine
import com.nuvio.tv.data.repository.AddonEventDispatcher
import com.nuvio.tv.data.repository.AddonPlayerAction
import com.nuvio.tv.data.repository.AddonPlayerEventTarget
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerPlayPauseTest {
    @Test
    fun `play pause clears ExoPlayer play intent while rebuffering`() {
        val controller = controllerWithExoPlayer(playWhenReady = true)

        controller.onEvent(PlayerEvent.OnPlayPause, showPlaybackControls = false)

        assertFalse(requireNotNull(controller._exoPlayer).playWhenReady)
        verify { controller.userPausedManually = true }
    }

    @Test
    fun `play pause restores ExoPlayer play intent when paused while buffering`() {
        val controller = controllerWithExoPlayer(playWhenReady = false)

        controller.onEvent(PlayerEvent.OnPlayPause, showPlaybackControls = false)

        assertTrue(requireNotNull(controller._exoPlayer).playWhenReady)
    }

    @Test
    fun `dedicated play preserves active ExoPlayer play intent during a rebuffer`() {
        val controller = controllerWithExoPlayer(playWhenReady = true)

        controller.onEvent(PlayerEvent.OnSetPlaybackPaused(paused = false), showPlaybackControls = false)

        assertTrue(requireNotNull(controller._exoPlayer).playWhenReady)
        verify(exactly = 0) { controller.userPausedManually = true }
    }

    @Test
    fun `dedicated pause clears ExoPlayer play intent during a rebuffer`() {
        val controller = controllerWithExoPlayer(playWhenReady = true)

        controller.onEvent(PlayerEvent.OnSetPlaybackPaused(paused = true), showPlaybackControls = false)

        assertFalse(requireNotNull(controller._exoPlayer).playWhenReady)
        verify { controller.userPausedManually = true }
    }

    @Test
    fun `manual pause during a rebuffer notifies the active addon`() {
        verifyExplicitPauseNotification(Player.STATE_BUFFERING, hasRenderedFirstFrame = true, expectedCount = 1)
    }

    @Test
    fun `manual pause before the first frame does not notify the active addon`() {
        verifyExplicitPauseNotification(Player.STATE_BUFFERING, hasRenderedFirstFrame = false, expectedCount = 0)
    }

    @Test
    fun `manual pause before the first frame clears the pending Hue start`() {
        val controller = controllerWithExoPlayer(playWhenReady = true, playbackState = Player.STATE_BUFFERING)
        val target = AddonPlayerEventTarget("movie", "fixture")
        val dispatcher = mockk<AddonEventDispatcher>(relaxed = true)
        val hueCoordinator = mockk<HuePlaybackCoordinator>(relaxed = true)
        every { controller.hasRenderedFirstFrame } returns false
        every { controller.contentType } returns target.type
        every { controller.currentVideoId } returns target.videoId
        every { controller.activeAddonPlayerEventTarget } returns target
        every { controller.addonEventDispatcher } returns dispatcher
        every { controller.huePlaybackCoordinator } returns hueCoordinator
        every { controller._playbackTimeline } returns MutableStateFlow(PlaybackTimelineState(isLive = false))
        every { controller.lastKnownDuration } returns 0L

        controller.onEvent(PlayerEvent.OnPlayPause, showPlaybackControls = false)

        verify(exactly = 1) {
            hueCoordinator.onPlayerPause(huePlaybackKey(target.type, target.videoId), any())
        }
        verify(exactly = 0) { dispatcher.player(target, AddonPlayerAction.PAUSE, any(), any()) }
    }

    @Test
    fun `manual pause while playing leaves addon notification to the player listener`() {
        verifyExplicitPauseNotification(Player.STATE_READY, hasRenderedFirstFrame = true, expectedCount = 0)
    }

    private fun verifyExplicitPauseNotification(
        playbackState: Int,
        hasRenderedFirstFrame: Boolean,
        expectedCount: Int,
    ) {
        val controller = controllerWithExoPlayer(playWhenReady = true, playbackState = playbackState)
        val target = AddonPlayerEventTarget("tv", "fixture")
        val dispatcher = mockk<AddonEventDispatcher>(relaxed = true)
        every { controller.hasRenderedFirstFrame } returns hasRenderedFirstFrame
        every { controller.contentType } returns target.type
        every { controller.currentVideoId } returns target.videoId
        every { controller.activeAddonPlayerEventTarget } returns target
        every { controller.addonEventDispatcher } returns dispatcher
        every { controller._playbackTimeline } returns MutableStateFlow(PlaybackTimelineState(isLive = true))

        controller.onEvent(PlayerEvent.OnPlayPause, showPlaybackControls = false)

        verify(exactly = expectedCount) { dispatcher.player(target, AddonPlayerAction.PAUSE, any(), any()) }
    }

    private fun controllerWithExoPlayer(
        playWhenReady: Boolean,
        playbackState: Int = Player.STATE_BUFFERING,
    ): PlayerRuntimeController {
        var playIntent = playWhenReady
        val player = mockk<ExoPlayer>(relaxed = true)
        every { player.playbackState } returns playbackState
        every { player.isPlaying } answers { playbackState == Player.STATE_READY && playIntent }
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

        return controller
    }
}
