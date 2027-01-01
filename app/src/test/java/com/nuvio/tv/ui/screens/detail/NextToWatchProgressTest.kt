package com.nuvio.tv.ui.screens.detail

import com.nuvio.tv.domain.model.WatchProgress
import org.junit.Assert.assertEquals
import org.junit.Test

class NextToWatchProgressTest {

    @Test
    fun `resume half watched earlier season wins over completed later season mark`() {
        val s4Completed = progress(
            videoId = "s4e1",
            season = 4,
            episode = 1,
            position = 1000L,
            duration = 1000L,
            lastWatched = 1_000L,
            progressPercent = 100f
        )
        val s1Half = progress(
            videoId = "s1e2",
            season = 1,
            episode = 2,
            position = 500L,
            duration = 1000L,
            lastWatched = 2_000L,
            progressPercent = 50f
        )

        val anchored = resolveNextToWatchLatestProgress(
            latestProgress = s4Completed,
            progressEntries = listOf(s4Completed, s1Half),
            isResumable = { !it.isCompleted() && it.progressPercentage >= 0.02f }
        )

        assertEquals(s1Half, anchored)
    }

    @Test
    fun `furthest completed stays when there is no resumable progress`() {
        val s4Completed = progress(
            videoId = "s4e1",
            season = 4,
            episode = 1,
            position = 1000L,
            duration = 1000L,
            lastWatched = 1_000L,
            progressPercent = 100f
        )

        val anchored = resolveNextToWatchLatestProgress(
            latestProgress = s4Completed,
            progressEntries = listOf(s4Completed),
            isResumable = { !it.isCompleted() && it.progressPercentage >= 0.02f }
        )

        assertEquals(s4Completed, anchored)
    }

    @Test
    fun `newer completed episode wins over older resumable episode`() {
        val e3Half = progress("e3", 1, 3, 500L, 1000L, lastWatched = 1_000L, progressPercent = 50f)
        val e5Completed = progress("e5", 1, 5, 1000L, 1000L, lastWatched = 2_000L, progressPercent = 100f)

        val anchored = resolveNextToWatchLatestProgress(
            latestProgress = e5Completed,
            progressEntries = listOf(e3Half, e5Completed),
            isResumable = resumable
        )

        assertEquals(e5Completed, anchored)
    }

    @Test
    fun `resumable episode watched after the latest completion still wins`() {
        val e5Completed = progress("e5", 1, 5, 1000L, 1000L, lastWatched = 1_000L, progressPercent = 100f)
        val e3Half = progress("e3", 1, 3, 500L, 1000L, lastWatched = 2_000L, progressPercent = 50f)

        val anchored = resolveNextToWatchLatestProgress(
            latestProgress = e5Completed,
            progressEntries = listOf(e3Half, e5Completed),
            isResumable = resumable
        )

        assertEquals(e3Half, anchored)
    }

    @Test
    fun `newest of several resumable episodes wins`() {
        val e2Half = progress("e2", 1, 2, 500L, 1000L, lastWatched = 1_000L, progressPercent = 50f)
        val e4Half = progress("e4", 1, 4, 500L, 1000L, lastWatched = 3_000L, progressPercent = 50f)
        val e3Completed = progress("e3", 1, 3, 1000L, 1000L, lastWatched = 2_000L, progressPercent = 100f)

        val anchored = resolveNextToWatchLatestProgress(
            latestProgress = e4Half,
            progressEntries = listOf(e2Half, e3Completed, e4Half),
            isResumable = resumable
        )

        assertEquals(e4Half, anchored)
    }

    @Test
    fun `furthest mode keeps a later resumable episode over a newer earlier completion`() {
        val e8Half = progress("e8", 1, 8, 500L, 1000L, lastWatched = 1_000L, progressPercent = 50f)
        val e5Completed = progress("e5", 1, 5, 1000L, 1000L, lastWatched = 2_000L, progressPercent = 100f)

        val anchored = resolveNextToWatchLatestProgress(
            latestProgress = e8Half,
            progressEntries = listOf(e5Completed, e8Half),
            isResumable = resumable,
            nextUpFromFurthestEpisode = true
        )

        assertEquals(e8Half, anchored)
    }

    @Test
    fun `furthest mode drops a resumable episode completed further after it`() {
        val e3Half = progress("e3", 1, 3, 500L, 1000L, lastWatched = 1_000L, progressPercent = 50f)
        val e6Completed = progress("e6", 1, 6, 1000L, 1000L, lastWatched = 2_000L, progressPercent = 100f)

        val anchored = resolveNextToWatchLatestProgress(
            latestProgress = e6Completed,
            progressEntries = listOf(e3Half, e6Completed),
            isResumable = resumable,
            nextUpFromFurthestEpisode = true
        )

        assertEquals(e6Completed, anchored)
    }

    private val resumable: (WatchProgress) -> Boolean = { !it.isCompleted() && it.progressPercentage >= 0.02f }

    private fun progress(
        videoId: String,
        season: Int,
        episode: Int,
        position: Long,
        duration: Long,
        lastWatched: Long,
        progressPercent: Float
    ) = WatchProgress(
        contentId = "tt123",
        contentType = "series",
        name = "Show",
        poster = null,
        backdrop = null,
        logo = null,
        videoId = videoId,
        season = season,
        episode = episode,
        episodeTitle = null,
        position = position,
        duration = duration,
        lastWatched = lastWatched,
        progressPercent = progressPercent
    )
}
