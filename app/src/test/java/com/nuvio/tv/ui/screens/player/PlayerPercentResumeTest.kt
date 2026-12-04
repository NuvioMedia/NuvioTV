package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.domain.model.WatchProgress
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerPercentResumeTest {
    private val runtimeMs = 175 * 60_000L

    private fun row(
        providerId: String?,
        position: Long = 0L,
        duration: Long = runtimeMs,
        percent: Float? = 50f
    ) = WatchProgress(
        contentId = "tt0000001",
        contentType = "movie",
        name = "Movie",
        poster = null,
        backdrop = null,
        logo = null,
        videoId = "tt0000001",
        season = null,
        episode = null,
        episodeTitle = null,
        position = position,
        duration = duration,
        lastWatched = 1_000L,
        progressPercent = percent,
        trackingProviderId = providerId
    )

    @Test
    fun `an MDBList row waits for the stream's duration`() {
        assertTrue(row("mdblist").isPercentOnlyResume())
    }

    @Test
    fun `Simkl movie and episode rows wait for the stream's duration`() {
        assertTrue(row("simkl").isPercentOnlyResume())
        assertTrue(row("simkl", duration = 0L).isPercentOnlyResume())
    }

    @Test
    fun `a Trakt row keeps its path`() {
        assertFalse(row("trakt").isPercentOnlyResume())
    }

    @Test
    fun `a row with a position of its own keeps it`() {
        assertFalse(row("mdblist", position = 60_000L).isPercentOnlyResume())
        assertFalse(row(null, position = 60_000L, percent = null).isPercentOnlyResume())
    }

    @Test
    fun `a row without a percentage has nothing to place`() {
        assertFalse(row("mdblist", percent = null).isPercentOnlyResume())
        assertFalse(row("mdblist", percent = 0f).isPercentOnlyResume())
    }
}
