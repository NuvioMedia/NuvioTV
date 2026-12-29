package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.data.local.StreamAutoPlayMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerBackPressTest {

    @Test
    fun `binge group reuse skip next then back does not open next episode streams`() {
        val autoPlay = playerBackTreatsSkipAsAutoPlay(
            streamAutoPlayMode = StreamAutoPlayMode.MANUAL,
            preferBingeGroupForNextEpisode = true
        )

        assertTrue(autoPlay)
        assertFalse(
            playerBackOpensCurrentEpisodeStreams(
                episodeChangedInPlace = true,
                autoPlayEnabled = autoPlay
            )
        )
    }

    @Test
    fun `strict manual skip next still opens current episode streams`() {
        val autoPlay = playerBackTreatsSkipAsAutoPlay(
            streamAutoPlayMode = StreamAutoPlayMode.MANUAL,
            preferBingeGroupForNextEpisode = false
        )

        assertFalse(autoPlay)
        assertTrue(
            playerBackOpensCurrentEpisodeStreams(
                episodeChangedInPlace = true,
                autoPlayEnabled = autoPlay
            )
        )
    }

    @Test
    fun `first stream skip next does not open the stream screen`() {
        val autoPlay = playerBackTreatsSkipAsAutoPlay(
            streamAutoPlayMode = StreamAutoPlayMode.FIRST_STREAM,
            preferBingeGroupForNextEpisode = false
        )

        assertTrue(autoPlay)
        assertFalse(
            playerBackOpensCurrentEpisodeStreams(
                episodeChangedInPlace = true,
                autoPlayEnabled = autoPlay
            )
        )
    }

    @Test
    fun `same episode back does not open a different episode stream screen`() {
        val autoPlay = playerBackTreatsSkipAsAutoPlay(
            streamAutoPlayMode = StreamAutoPlayMode.MANUAL,
            preferBingeGroupForNextEpisode = false
        )

        assertFalse(
            playerBackOpensCurrentEpisodeStreams(
                episodeChangedInPlace = false,
                autoPlayEnabled = autoPlay
            )
        )
    }

    @Test
    fun `next episode played in place counts as an episode change`() {
        assertTrue(
            playerEpisodeChangedInPlace(initialSeason = 5, initialEpisode = 1, currentSeason = 5, currentEpisode = 3)
        )
        assertTrue(
            playerEpisodeChangedInPlace(initialSeason = 4, initialEpisode = 12, currentSeason = 5, currentEpisode = 1)
        )
    }

    @Test
    fun `episode the player opened with is not an episode change`() {
        assertFalse(
            playerEpisodeChangedInPlace(initialSeason = 5, initialEpisode = 1, currentSeason = 5, currentEpisode = 1)
        )
        assertFalse(
            playerEpisodeChangedInPlace(initialSeason = null, initialEpisode = null, currentSeason = null, currentEpisode = null)
        )
    }

    @Test
    fun `error after the episode changed in place opens the streams of that episode`() {
        assertTrue(
            playerErrorBackOpensCurrentEpisodeStreams(
                currentVideoId = "tt0472954:5:3",
                episodeChangedInPlace = playerEpisodeChangedInPlace(
                    initialSeason = 5,
                    initialEpisode = 1,
                    currentSeason = 5,
                    currentEpisode = 3
                )
            )
        )
    }

    @Test
    fun `error on the episode the player opened with returns to its stream screen`() {
        assertFalse(
            playerErrorBackOpensCurrentEpisodeStreams(
                currentVideoId = "tt0472954:5:1",
                episodeChangedInPlace = playerEpisodeChangedInPlace(
                    initialSeason = 5,
                    initialEpisode = 1,
                    currentSeason = 5,
                    currentEpisode = 1
                )
            )
        )
    }

    @Test
    fun `error without the id of the playing episode keeps the earlier behavior`() {
        assertFalse(playerErrorBackOpensCurrentEpisodeStreams(currentVideoId = null, episodeChangedInPlace = true))
        assertFalse(playerErrorBackOpensCurrentEpisodeStreams(currentVideoId = "", episodeChangedInPlace = true))
    }
}
