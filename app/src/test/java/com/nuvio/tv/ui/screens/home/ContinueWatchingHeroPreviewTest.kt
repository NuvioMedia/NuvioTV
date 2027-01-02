package com.nuvio.tv.ui.screens.home

import com.nuvio.tv.domain.model.MDBListRatings
import com.nuvio.tv.testWatchProgress
import io.mockk.every
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.util.Locale

/** The hero of a Continue Watching movie shows what the catalog hero shows for the same title. */
class ContinueWatchingHeroPreviewTest {
    private val defaultLocale = Locale.getDefault()
    private val context = mockk<android.content.Context>(relaxed = true) {
        every { getString(any()) } returns "label"
        every { getString(any(), *anyVararg()) } returns "label"
    }

    @Before
    fun setUp() = Locale.setDefault(Locale.US)

    @After
    fun tearDown() = Locale.setDefault(defaultLocale)

    private fun hero(item: ContinueWatchingItem, showFullReleaseDate: Boolean = true) = buildContinueWatchingItem(
        item = item,
        useLandscapePosters = true,
        showImdbRatings = true,
        showFullReleaseDate = showFullReleaseDate,
        airsDateTemplate = "%s",
        upcomingLabel = "Upcoming",
        context = context
    ).heroPreview

    private val movie = ContinueWatchingItem.InProgress(
        progress = testWatchProgress("tt1"),
        releaseInfo = "2026",
        mdbListRatings = MDBListRatings(tomatoes = 87.0, audience = 98.0),
        runtime = "128",
        released = "2026-11-07",
        ageRating = "PG-13"
    )

    @Test
    fun `movie shows ratings, runtime, full release date and age rating`() {
        val hero = hero(movie)

        assertEquals(movie.mdbListRatings, hero.mdbListRatings)
        assertEquals("2h 8m", hero.runtimeText)
        assertEquals("7 November 2026", hero.yearText)
        assertEquals("PG-13", hero.ageRatingText)
    }

    @Test
    fun `movie shows only the year when full release dates are off`() {
        assertEquals("2026", hero(movie, showFullReleaseDate = false).yearText)
    }

    @Test
    fun `movie without details keeps the year`() {
        val hero = hero(ContinueWatchingItem.InProgress(progress = testWatchProgress("tt1"), releaseInfo = "2026"))

        assertEquals("2026", hero.yearText)
        assertNull(hero.runtimeText)
        assertNull(hero.ageRatingText)
    }

    @Test
    fun `series keeps its year range`() {
        val series = ContinueWatchingItem.InProgress(
            progress = testWatchProgress("tt2", contentType = "series", season = 1, episode = 5),
            releaseInfo = "2015-2022"
        )

        assertEquals("2015-2022", hero(series).yearText)
    }
}
