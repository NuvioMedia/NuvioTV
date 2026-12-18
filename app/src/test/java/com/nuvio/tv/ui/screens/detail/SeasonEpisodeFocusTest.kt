package com.nuvio.tv.ui.screens.detail

import com.nuvio.tv.domain.model.NextToWatch
import com.nuvio.tv.domain.model.Video
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SeasonEpisodeFocusTest {
    private val season2 = listOf(
        episode("s2e1", 2, 1),
        episode("s2e2", 2, 2),
        episode("s2e3", 2, 3),
        episode("s2e4", 2, 4)
    )

    @Test
    fun `last focused episode wins over next to watch and default`() {
        assertEquals(
            "s2e2",
            resolve(
                lastFocusedEpisodeId = "s2e2",
                nextToWatch = nextToWatch(videoId = "s2e3", season = 2, episode = 3),
                defaultSeriesVideoId = "s2e4"
            )
        )
    }

    @Test
    fun `next to watch is used by video id when nothing was focused`() {
        assertEquals(
            "s2e3",
            resolve(nextToWatch = nextToWatch(videoId = "s2e3", season = 2, episode = 3))
        )
    }

    @Test
    fun `next to watch is matched by season and episode when it has no video id`() {
        assertEquals(
            "s2e4",
            resolve(nextToWatch = nextToWatch(videoId = null, season = 2, episode = 4))
        )
    }

    @Test
    fun `default series video is used without next to watch`() {
        assertEquals("s2e3", resolve(defaultSeriesVideoId = "s2e3"))
    }

    @Test
    fun `next to watch from another season falls back to the first episode`() {
        assertEquals(
            "s2e1",
            resolve(
                nextToWatch = nextToWatch(videoId = "s3e1", season = 3, episode = 1),
                defaultSeriesVideoId = "s2e3"
            )
        )
    }

    @Test
    fun `default series video from another season falls back to the first episode`() {
        assertEquals("s2e1", resolve(defaultSeriesVideoId = "s1e5"))
    }

    @Test
    fun `last focused episode that left the season falls back to the first episode`() {
        assertEquals(
            "s2e1",
            resolve(
                lastFocusedEpisodeId = "s1e5",
                nextToWatch = nextToWatch(videoId = "s2e3", season = 2, episode = 3)
            )
        )
    }

    @Test
    fun `episode restore ignores next to watch and default`() {
        assertEquals(
            "s2e1",
            resolve(
                nextToWatch = nextToWatch(videoId = "s2e3", season = 2, episode = 3),
                defaultSeriesVideoId = "s2e4",
                isRestoringEpisode = true
            )
        )
    }

    @Test
    fun `episode restore keeps the last focused episode`() {
        assertEquals(
            "s2e2",
            resolve(lastFocusedEpisodeId = "s2e2", isRestoringEpisode = true)
        )
    }

    @Test
    fun `first episode is used when nothing else is known`() {
        assertEquals("s2e1", resolve())
    }

    @Test
    fun `empty season has no focus target`() {
        assertNull(
            resolveSeasonEpisodeFocusId(
                episodesForSeason = emptyList(),
                lastFocusedEpisodeId = "s2e2",
                nextToWatch = nextToWatch(videoId = "s2e3", season = 2, episode = 3),
                defaultSeriesVideoId = "s2e4",
                isRestoringEpisode = false
            )
        )
    }

    private fun resolve(
        lastFocusedEpisodeId: String? = null,
        nextToWatch: NextToWatch? = null,
        defaultSeriesVideoId: String? = null,
        isRestoringEpisode: Boolean = false
    ): String? = resolveSeasonEpisodeFocusId(
        episodesForSeason = season2,
        lastFocusedEpisodeId = lastFocusedEpisodeId,
        nextToWatch = nextToWatch,
        defaultSeriesVideoId = defaultSeriesVideoId,
        isRestoringEpisode = isRestoringEpisode
    )

    private fun nextToWatch(videoId: String?, season: Int, episode: Int) = NextToWatch(
        watchProgress = null,
        isResume = false,
        nextVideoId = videoId,
        nextSeason = season,
        nextEpisode = episode,
        displayText = "Play S${season}E$episode"
    )

    private fun episode(id: String, season: Int, number: Int) = Video(
        id = id,
        title = "S$season E$number",
        released = "2020-01-01",
        thumbnail = null,
        season = season,
        episode = number,
        overview = null
    )
}
