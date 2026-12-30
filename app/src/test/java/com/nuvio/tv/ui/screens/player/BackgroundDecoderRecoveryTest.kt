package com.nuvio.tv.ui.screens.player

import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.ExoPlayer
import com.nuvio.tv.data.local.InternalPlayerEngine
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.verify
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundDecoderRecoveryTest {
    private val reclaimed = PlaybackException(
        "Decoder reclaimed", null, PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED
    )
    private val player = mockk<ExoPlayer>(relaxed = true)
    private val controller = mockk<PlayerRuntimeController>(relaxed = true)
    private var pending = false
    private var savedPositionMs = 0L

    init {
        every { controller._exoPlayer } returns player
        every { controller.isInBackground } returns true
        every { controller.pendingBackgroundCrashRecovery } answers { pending }
        every { controller.pendingBackgroundCrashRecovery = any() } answers { pending = firstArg() }
        every { controller.backgroundCrashSavedPositionMs } answers { savedPositionMs }
        every { controller.backgroundCrashSavedPositionMs = any() } answers { savedPositionMs = firstArg() }
        every { controller._uiState } returns MutableStateFlow(PlayerUiState())
        every { controller.currentStreamUrl } returns "https://example.org/movie.mkv"
        every { controller.currentScrobbleItem } returns null
        every { controller.contentType } returns null
        every { controller.currentInternalPlayerEngine } returns InternalPlayerEngine.EXOPLAYER
        every { controller.exoPlayerView } returns null
        every { controller.exoSubtitleViewRef } returns null
    }

    @Test
    fun `a reclaim before stop saves position and releases once without retrying`() = runTest {
        val retry = Job()
        every { controller.scope } returns backgroundScope
        every { controller.errorRetryJob } returns retry
        every { player.currentPosition } returns 42_000L

        assertTrue(controller.handleDecoderReclaim(player, reclaimed))
        assertTrue(pending)
        assertTrue(retry.isCancelled)
        every { player.currentPosition } returns 0L
        assertTrue(controller.handleDecoderReclaim(player, reclaimed))
        controller.deferBackgroundRecovery(player)
        controller.onAppBackground(fromPause = false)
        testScheduler.runCurrent()

        verify(exactly = 1) { controller.backgroundCrashSavedPositionMs = 42_000L }
        verify(exactly = 0) { controller.backgroundCrashSavedPositionMs = 0L }
        verify(exactly = 1) { player.release() }
    }

    @Test
    fun `early release on Home returns directly to the paused player at the saved position`() {
        every { controller.releaseDecoderOnBackground } returns true
        every { player.currentPosition } returns 76_000L
        mockkStatic(PlayerRuntimeController::reinitializeCurrentStream) {
            every { controller.reinitializeCurrentStream(any()) } returns Unit
            controller.onAppBackground(fromPause = true)
            controller.onAppBackground(fromPause = false)
            verify(exactly = 1) { player.release() }
            verify(exactly = 0) { controller.reinitializeCurrentStream(any()) }

            every { controller._exoPlayer } returns null
            controller.resumeForLifecycle()
            verify(exactly = 1) { controller.reinitializeCurrentStream(startPaused = true) }
            assertEquals(76_000L, controller._uiState.value.pendingSeekPosition)
            assertFalse(pending)
        }
    }

    @Test
    fun `resume restores the ordinary paused player once without waiting for a play command`() = runTest {
        every { controller.scope } returns backgroundScope
        every { player.currentPosition } returns 42_000L
        mockkStatic(PlayerRuntimeController::reinitializeCurrentStream) {
            every { controller.reinitializeCurrentStream(any()) } returns Unit
            assertTrue(controller.handleDecoderReclaim(player, reclaimed))
            testScheduler.runCurrent()
            controller.onAppBackground(fromPause = false)
            verify(exactly = 0) { controller.reinitializeCurrentStream(any()) }

            every { controller._exoPlayer } returns null
            controller.resumeForLifecycle()
            controller.resumeForLifecycle()
            verify(exactly = 1) { controller.reinitializeCurrentStream(startPaused = true) }
            verify(exactly = 0) { controller.reinitializeCurrentStream(startPaused = false) }
            assertEquals(42_000L, controller._uiState.value.pendingSeekPosition)
            assertFalse(pending)
            assertEquals(0L, savedPositionMs)
        }
    }

    @Test
    fun `a live stream returns paused without seeking to an obsolete position`() = runTest {
        every { controller.scope } returns backgroundScope
        controller._uiState.value = PlayerUiState(isLive = true)
        every { player.currentPosition } returns 42_000L
        assertTrue(controller.handleDecoderReclaim(player, reclaimed))
        testScheduler.runCurrent()
        mockkStatic(PlayerRuntimeController::reinitializeCurrentStream) {
            every { controller.reinitializeCurrentStream(any()) } returns Unit
            controller.resumeForLifecycle()
            verify(exactly = 1) { controller.reinitializeCurrentStream(startPaused = true) }
            assertNull(controller._uiState.value.pendingSeekPosition)
        }
    }

    @Test
    fun `foreground reclaim and unrelated errors keep normal error handling`() {
        val network = PlaybackException("Network", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        assertFalse(controller.handleDecoderReclaim(player, network))
        every { controller.isInBackground } returns false
        assertFalse(controller.handleDecoderReclaim(player, reclaimed))
        assertFalse(isRetryablePlaybackError(reclaimed))
        assertFalse(pending)
    }

    @Test
    fun `a stale or releasing player cannot schedule another recovery`() {
        assertTrue(controller.handleDecoderReclaim(mockk<ExoPlayer>(), reclaimed))
        every { controller.isReleasingPlayer } returns true
        assertTrue(controller.handleDecoderReclaim(player, reclaimed))

        assertFalse(pending)
        verify(exactly = 0) { controller.backgroundCrashSavedPositionMs = any() }
    }

    @Test
    fun `queued release cannot tear down a replacement player`() = runTest {
        every { controller.scope } returns backgroundScope
        val replacement = mockk<ExoPlayer>(relaxed = true)
        assertTrue(controller.handleDecoderReclaim(player, reclaimed))
        every { controller._exoPlayer } returns replacement
        testScheduler.runCurrent()

        verify(exactly = 0) { replacement.release() }
    }
}
