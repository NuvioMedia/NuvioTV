package com.nuvio.tv.ui.screens.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PostPlayResetRulesTest {

    private val nextInfo = NextEpisodeInfo(
        videoId = "v1",
        season = 1,
        episode = 2,
        title = "Ep",
        thumbnail = null,
        overview = null,
        released = null,
        hasAired = true,
        unairedMessage = null,
    )

    @Test
    fun `ended playback does not reset while next episode autoplay search is active`() {
        val state = PlayerUiState(
            postPlayMode = PostPlayMode.AutoPlay(
                nextEpisode = nextInfo,
                searching = true,
            )
        )

        assertFalse(
            shouldResetPostPlayStateAfterPlaybackEnded(
                state = state,
                hasInFlightNextEpisodeAutoPlay = true
            )
        )
    }

    @Test
    fun `ended playback does not reset during next episode autoplay countdown`() {
        val state = PlayerUiState(
            postPlayMode = PostPlayMode.AutoPlay(
                nextEpisode = nextInfo,
                countdownSec = 2,
            )
        )

        assertFalse(
            shouldResetPostPlayStateAfterPlaybackEnded(
                state = state,
                hasInFlightNextEpisodeAutoPlay = true
            )
        )
    }

    @Test
    fun `a card waiting for playback end still allows autoplay at natural end`() {
        val state = PlayerUiState(
            nextEpisode = nextInfo,
            postPlayMode = PostPlayMode.AutoPlay(nextInfo, waitForPlaybackEnd = true)
        )

        assertTrue(shouldAutoPlayAtNaturalEnd(state, autoPlayEnabled = true, hasNextEpisodeVideo = true))
        assertFalse(shouldAutoPlayAtNaturalEnd(state, autoPlayEnabled = false, hasNextEpisodeVideo = true))
    }

    @Test
    fun `a search started from a waiting card is not started again at natural end`() {
        val state = PlayerUiState(
            nextEpisode = nextInfo,
            postPlayMode = PostPlayMode.AutoPlay(nextInfo, searching = true, waitForPlaybackEnd = true)
        )

        assertFalse(shouldAutoPlayAtNaturalEnd(state, autoPlayEnabled = true, hasNextEpisodeVideo = true))
    }

    @Test
    fun `ended playback resets when no post play flow is active`() {
        assertTrue(
            shouldResetPostPlayStateAfterPlaybackEnded(
                state = PlayerUiState(),
                hasInFlightNextEpisodeAutoPlay = false
            )
        )
    }

    @Test
    fun `ended playback does not reset while still watching prompt is active`() {
        assertFalse(
            shouldResetPostPlayStateAfterPlaybackEnded(
                state = PlayerUiState(
                    postPlayMode = PostPlayMode.StillWatching(nextEpisode = nextInfo)
                ),
                hasInFlightNextEpisodeAutoPlay = false
            )
        )
    }
}
