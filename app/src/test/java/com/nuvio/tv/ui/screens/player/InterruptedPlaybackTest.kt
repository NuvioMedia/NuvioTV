package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.core.tracking.TrackingMediaReference
import com.nuvio.tv.core.tracking.TrackingScrobbleAction
import com.nuvio.tv.core.tracking.TrackingScrobbleCoordinator
import com.nuvio.tv.core.tracking.TrackingScrobbleEvent
import com.nuvio.tv.data.local.InternalPlayerEngine
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.repository.WatchProgressRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** mpv reports EOF at the real end, and also when the stream dies mid-way. */
@OptIn(ExperimentalCoroutinesApi::class)
class InterruptedPlaybackTest {
    private val state = MutableStateFlow(PlayerUiState())
    private val repository = mockk<WatchProgressRepository>(relaxed = true)
    private val coordinator = mockk<TrackingScrobbleCoordinator>(relaxed = true)
    private var positionMs = 0L
    private var eofReached = false

    @Test
    fun `an EOF mid-way stops at the real position`() = runTest {
        val controller = playingMpvController()

        positionMs = DURATION_MS * 35 / 100
        controller.startProgressUpdates()
        advanceTimeBy(600)
        eofReached = true
        advanceTimeBy(5_000)

        val stop = slot<TrackingScrobbleEvent>()
        coVerify(exactly = 1) { coordinator.scrobble(TrackingScrobbleAction.STOP, capture(stop)) }
        assertEquals(35.0, stop.captured.progressPercent, 0.01)
        val saved = slot<WatchProgress>()
        coVerify(exactly = 1) { repository.saveProgress(capture(saved), any<Int>(), any()) }
        assertEquals(positionMs, saved.captured.position)
        coVerify(exactly = 0) { repository.markAsCompleted(any(), any<Int>(), any()) }
        assertFalse(state.value.playbackEnded)
        assertFalse(state.value.isBuffering)
    }

    @Test
    fun `an EOF at the end completes the playback`() = runTest {
        val controller = playingMpvController()

        positionMs = DURATION_MS * 35 / 100
        controller.startProgressUpdates()
        advanceTimeBy(600)
        positionMs = DURATION_MS - 1_000L
        eofReached = true
        advanceTimeBy(5_000)

        val stop = slot<TrackingScrobbleEvent>()
        coVerify(exactly = 1) { coordinator.scrobble(TrackingScrobbleAction.STOP, capture(stop)) }
        assertEquals(100.0, stop.captured.progressPercent, 0.0)
        coVerify(exactly = 1) { repository.markAsCompleted(any(), any<Int>(), any()) }
        assertTrue(state.value.playbackEnded)
    }

    private fun TestScope.playingMpvController(): PlayerRuntimeController {
        val view = mockk<NuvioMpvSurfaceView>(relaxed = true)
        every { view.currentPositionMs() } answers { positionMs }
        every { view.durationMs() } returns DURATION_MS
        every { view.isEofReached() } answers { eofReached }
        // At EOF mpv pauses itself and reports an idle core.
        every { view.isPlayingNow() } answers { !eofReached }
        every { view.isCoreIdleNow() } answers { eofReached }
        every { view.isPositionFromRequestedMedia() } returns true
        coEvery { repository.normalizeParentContentId(any(), any(), any()) } answers { firstArg() }

        // The mock keeps no state of its own, so the fields the end of a playback goes through are real.
        val controller = mockk<PlayerRuntimeController>(relaxed = true)
        every { controller.mpvEofSeenClear } answers { callOriginal() }
        every { controller.mpvEofSeenClear = any() } answers { callOriginal() }
        every { controller.hasRequestedScrobbleStartForCurrentItem } answers { callOriginal() }
        every { controller.hasRequestedScrobbleStartForCurrentItem = any() } answers { callOriginal() }
        every { controller.hasSentCompletionScrobbleForCurrentItem } answers { callOriginal() }
        every { controller.hasSentCompletionScrobbleForCurrentItem = any() } answers { callOriginal() }
        every { controller.hasMarkedCurrentEpisodeCompleted } answers { callOriginal() }
        every { controller.hasMarkedCurrentEpisodeCompleted = any() } answers { callOriginal() }

        every { controller.scope } returns backgroundScope
        every { controller._uiState } returns state
        every { controller._playbackTimeline } returns MutableStateFlow(PlaybackTimelineState())
        every { controller.currentInternalPlayerEngine } returns InternalPlayerEngine.MVP_PLAYER
        every { controller.mpvView } returns view
        every { controller.mpvDurationGrowth } returns LivePlaybackUiPolicy.DurationGrowth()
        every { controller.pendingPreviewSeekPosition } returns null
        every { controller.discFeatureTitle } returns null
        every { controller.pendingResumeProgress } returns null
        every { controller.streamFallbackSession } returns null
        every { controller.nextEpisodeAutoPlayJob } returns null
        every { controller.nextEpisodeVideo } returns null
        every { controller.activeAddonPlayerEventTarget } returns null
        every { controller.hasRenderedFirstFrame } returns true
        every { controller.lastKnownDuration } returns DURATION_MS
        every { controller.contentId } returns "tt0000001"
        every { controller.contentType } returns "movie"
        every { controller.currentVideoId } returns "tt0000001"
        every { controller.skipIntervals } returns emptyList()
        every { controller.currentScrobbleItem } returns mockk<TrackingMediaReference>(relaxed = true)
        every { controller.hasOpenedScrobbleSessionForCurrentItem } returns true
        every { controller.watchProgressRepository } returns repository
        every { controller.trackingScrobbleCoordinator } returns coordinator
        controller.hasRequestedScrobbleStartForCurrentItem = true
        return controller
    }

    private companion object {
        const val DURATION_MS = 1_200_000L
    }
}
