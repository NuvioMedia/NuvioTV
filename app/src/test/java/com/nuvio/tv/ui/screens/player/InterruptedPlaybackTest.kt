package com.nuvio.tv.ui.screens.player

import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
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

/** mpv reports EOF at the real end, when the stream dies mid-way and when a seek finds no data. */
@OptIn(ExperimentalCoroutinesApi::class)
class InterruptedPlaybackTest {
    private val state = MutableStateFlow(PlayerUiState())
    private val repository = mockk<WatchProgressRepository>(relaxed = true)
    private val coordinator = mockk<TrackingScrobbleCoordinator>(relaxed = true)
    private val view = mockk<NuvioMpvSurfaceView>(relaxed = true)
    private var positionMs = 0L
    private var eofReached = false
    private var seeking = false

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
        advanceTimeBy(500)
        eofReached = true
        advanceTimeBy(5_000)

        val stop = slot<TrackingScrobbleEvent>()
        coVerify(exactly = 1) { coordinator.scrobble(TrackingScrobbleAction.STOP, capture(stop)) }
        assertEquals(100.0, stop.captured.progressPercent, 0.0)
        coVerify(exactly = 1) { repository.markAsCompleted(any(), any<Int>(), any()) }
        assertTrue(state.value.playbackEnded)
    }

    @Test
    fun `a seek onto a dead stream does not finish the playback`() = runTest {
        val controller = playingMpvController()
        positionMs = DURATION_MS * 20 / 100
        controller.startProgressUpdates()
        advanceTimeBy(600)

        seekPastTheData(controller, DURATION_MS / 2)
        advanceTimeBy(5_000)

        val stop = slot<TrackingScrobbleEvent>()
        coVerify(exactly = 1) { coordinator.scrobble(TrackingScrobbleAction.STOP, capture(stop)) }
        assertEquals(20.0, stop.captured.progressPercent, 0.01)
        val saved = slot<WatchProgress>()
        coVerify(exactly = 1) { repository.saveProgress(capture(saved), any<Int>(), any()) }
        assertEquals(DURATION_MS * 20 / 100, saved.captured.position)
        assertFalse(state.value.playbackEnded)

        // Leaving the player reads the position again.
        controller.flushPlaybackSnapshotForSwitchOrExit()
        advanceTimeBy(100)
        coVerify(exactly = 1) { coordinator.scrobble(TrackingScrobbleAction.STOP, any()) }
        coVerify(exactly = 0) { repository.markAsCompleted(any(), any<Int>(), any()) }
    }

    @Test
    fun `a seek to the last moments still completes the playback`() = runTest {
        val controller = playingMpvController()
        positionMs = DURATION_MS * 20 / 100
        controller.startProgressUpdates()
        advanceTimeBy(600)

        seekPastTheData(controller, DURATION_MS - 300L)
        advanceTimeBy(5_000)

        val stop = slot<TrackingScrobbleEvent>()
        coVerify(exactly = 1) { coordinator.scrobble(TrackingScrobbleAction.STOP, capture(stop)) }
        assertEquals(100.0, stop.captured.progressPercent, 0.0)
        assertTrue(state.value.playbackEnded)
    }

    @Test
    fun `a resume that never plays does not finish the playback`() = runTest {
        val controller = playingMpvController()
        controller.reachedPosition.onLoad(DURATION_MS * 85 / 100)
        seeking = true
        positionMs = DURATION_MS * 85 / 100
        controller.startProgressUpdates()
        advanceTimeBy(600)
        positionMs = DURATION_MS
        seeking = false
        eofReached = true
        advanceTimeBy(5_000)

        coVerify(exactly = 0) { coordinator.scrobble(TrackingScrobbleAction.STOP, any()) }
        coVerify(exactly = 0) { repository.markAsCompleted(any(), any<Int>(), any()) }
        assertFalse(state.value.playbackEnded)
    }

    @Test
    fun `a seek target is saved only once it shows`() = runTest {
        val controller = playingMpvController()
        positionMs = DURATION_MS * 20 / 100
        controller.startProgressUpdates()
        advanceTimeBy(600)

        seekWithoutData(controller, DURATION_MS * 95 / 100)
        controller.scheduleProgressSyncAfterSeek()
        advanceTimeBy(5_000)
        coVerify(exactly = 0) { repository.markAsCompleted(any(), any<Int>(), any()) }
        coVerify(exactly = 0) { repository.saveProgress(any(), any<Int>(), any()) }

        // The data arrives.
        seeking = false
        advanceTimeBy(1_000)
        val completed = slot<WatchProgress>()
        coVerify(exactly = 1) { repository.markAsCompleted(capture(completed), any<Int>(), any()) }
        assertEquals(positionMs, completed.captured.position)
    }

    @Test
    fun `leaving during a seek keeps the position that played`() = runTest {
        val controller = playingMpvController()
        positionMs = DURATION_MS * 20 / 100
        controller.startProgressUpdates()
        advanceTimeBy(600)
        seekWithoutData(controller, DURATION_MS * 95 / 100)
        advanceTimeBy(600)

        controller.flushPlaybackSnapshotForSwitchOrExit()
        advanceTimeBy(100)

        assertLeftAt(20)
    }

    @Test
    fun `leaving ExoPlayer during a seek keeps the position that played`() = runTest {
        val controller = playingMpvController()
        val player = mockk<ExoPlayer>(relaxed = true)
        every { controller.currentInternalPlayerEngine } returns InternalPlayerEngine.EXOPLAYER
        every { controller._exoPlayer } returns player
        every { player.duration } returns DURATION_MS
        every { player.currentPosition } returns DURATION_MS * 20 / 100
        every { player.playbackState } returns Player.STATE_READY
        controller.currentPlaybackPositionMs()

        controller.seekPlaybackTo(DURATION_MS * 95 / 100)
        every { player.currentPosition } returns DURATION_MS * 95 / 100
        every { player.playbackState } returns Player.STATE_BUFFERING
        controller.flushPlaybackSnapshotForSwitchOrExit()
        advanceTimeBy(100)

        assertLeftAt(20)
    }

    private fun assertLeftAt(percent: Int) {
        val stop = slot<TrackingScrobbleEvent>()
        coVerify(exactly = 1) { coordinator.scrobble(TrackingScrobbleAction.STOP, capture(stop)) }
        assertEquals(percent.toDouble(), stop.captured.progressPercent, 0.01)
        coVerify(exactly = 0) { repository.markAsCompleted(any(), any<Int>(), any()) }
        val saved = slot<WatchProgress>()
        coVerify(exactly = 1) { repository.saveProgress(capture(saved), any<Int>(), any()) }
        assertEquals(DURATION_MS * percent / 100, saved.captured.position)
    }

    /** Until data arrives, mpv reports the target of the seek. */
    private fun seekWithoutData(controller: PlayerRuntimeController, targetMs: Long) {
        controller.seekPlaybackTo(targetMs)
        positionMs = targetMs
        seeking = true
    }

    /** With no frame to show at the target, mpv with keep-open moves to the end of the file. */
    private fun seekPastTheData(controller: PlayerRuntimeController, targetMs: Long) {
        controller.seekPlaybackTo(targetMs)
        positionMs = DURATION_MS
        eofReached = true
    }

    private fun TestScope.playingMpvController(): PlayerRuntimeController {
        every { view.currentPositionMs() } answers { positionMs }
        every { view.durationMs() } returns DURATION_MS
        every { view.isEofReached() } answers { eofReached }
        // At EOF mpv pauses itself and reports an idle core.
        every { view.isPlayingNow() } answers { !eofReached }
        every { view.isCoreIdleNow() } answers { eofReached || seeking }
        every { view.isSeekingNow() } answers { seeking }
        every { view.isPositionFromRequestedMedia() } returns true
        coEvery { repository.normalizeParentContentId(any(), any(), any()) } answers { firstArg() }

        // The mock keeps no state of its own, so the fields the end of a playback goes through are real.
        val controller = mockk<PlayerRuntimeController>(relaxed = true)
        val reachedPosition = ReachedPosition()
        every { controller.reachedPosition } returns reachedPosition
        every { controller.seekProgressSyncDebounceMs } returns 700L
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
