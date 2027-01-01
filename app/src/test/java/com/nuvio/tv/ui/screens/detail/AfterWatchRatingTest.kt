package com.nuvio.tv.ui.screens.detail

import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.model.Video
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AfterWatchRatingTest {
    @Test
    fun `a finished movie offers the title`() {
        val target = meta(ContentType.MOVIE).afterWatchRatingTarget(AfterWatchRatingPrompt("tt1"))

        assertNull(target?.episode)
        assertNull(target?.media?.episode)
        assertEquals("tt1", target?.media?.ids?.imdb)
    }

    @Test
    fun `a finished episode offers that episode`() {
        val target = meta(ContentType.SERIES).afterWatchRatingTarget(AfterWatchRatingPrompt("tt1:1:1"))

        assertEquals("tt1:1:1", target?.episode?.id)
        assertEquals(1, target?.media?.episode?.season)
        assertEquals(1, target?.media?.episode?.number)
    }

    @Test
    fun `a series video that is not a listed episode offers nothing`() {
        assertNull(meta(ContentType.SERIES).afterWatchRatingTarget(AfterWatchRatingPrompt("tt1:3:1")))
        assertNull(meta(ContentType.SERIES).afterWatchRatingTarget(AfterWatchRatingPrompt(null)))
    }

    private fun meta(type: ContentType) = Meta(
        id = "tt1",
        type = type,
        name = "Title",
        poster = null,
        posterShape = PosterShape.POSTER,
        background = null,
        logo = null,
        description = null,
        releaseInfo = "2020",
        imdbRating = null,
        genres = emptyList(),
        runtime = null,
        director = emptyList(),
        cast = emptyList(),
        videos = if (type == ContentType.SERIES) listOf(episode(1, 1), episode(1, 2)) else emptyList(),
        country = null,
        awards = null,
        language = null,
        links = emptyList(),
        imdbId = "tt1"
    )

    private fun episode(season: Int, number: Int) = Video(
        id = "tt1:$season:$number",
        title = "Episode $number",
        released = null,
        thumbnail = null,
        season = season,
        episode = number,
        overview = null
    )
}
