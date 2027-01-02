package com.nuvio.tv.ui.screens.player

import android.app.Activity
import android.view.Display
import androidx.media3.common.Format
import com.nuvio.tv.core.player.FrameRateUtils
import com.nuvio.tv.core.player.FrameRateUtils.DisplayModeSpec
import com.nuvio.tv.core.player.FrameRateUtils.DisplayModeSwitchResult
import com.nuvio.tv.core.player.FrameRateUtils.FrameRateDetection
import com.nuvio.tv.data.local.FrameRateMatchingMode
import com.nuvio.tv.data.local.InternalPlayerEngine
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.ref.WeakReference

class TorrentAfrFallbackTest {
    private val missed = PlayerUiState(
        isTorrentStream = true,
        frameRateMatchingMode = FrameRateMatchingMode.START_STOP
    )
    private val state = MutableStateFlow(missed)
    private val video = Format.Builder().setSampleMimeType("video/hevc").setWidth(1920).setHeight(1080)
    private val film = video.setFrameRate(23.976f).build()
    private val activity = mockk<Activity>(relaxed = true)
    private val requested = mutableListOf<Float>()
    private var job: Job? = null
    private var pending: Format? = null
    private var background = false
    private var switchGate: CompletableDeferred<Unit>? = null
    private var host: WeakReference<Activity>? = WeakReference(activity)
    private val applied = DisplayModeSwitchResult(mockk<Display.Mode>(relaxed = true))
    private var result: DisplayModeSwitchResult? = applied

    private fun controller(testScope: CoroutineScope): PlayerRuntimeController {
        val controller = mockk<PlayerRuntimeController>(relaxed = true)
        val gate = AfrPreflightGate()
        every { activity.window.decorView.display.mode.refreshRate } returns 60f
        every { controller.scope } returns testScope
        every { controller._uiState } returns state
        every { controller.currentInternalPlayerEngine } returns InternalPlayerEngine.EXOPLAYER
        every { controller.isTorrentStream } returns true
        every { controller.isInBackground } answers { background }
        every { controller.isInBackground = any() } answers { background = firstArg() }
        every { controller.currentScrobbleItem } returns null
        every { controller.afrPreflightGate } returns gate
        every { controller.hostActivityRef } answers { host }
        every { controller.hostActivityRef = any() } answers { host = firstArg() }
        every { controller.trackRateSwitchJob } answers { job }
        every { controller.trackRateSwitchJob = any() } answers { job = firstArg() }
        every { controller.pendingTorrentAfrFormat } answers { pending }
        every { controller.pendingTorrentAfrFormat = any() } answers { pending = firstArg() }
        every { controller.currentPlayerSettingsForReport.resolutionMatchingEnabled } returns false
        mockkObject(FrameRateUtils)
        coEvery {
            FrameRateUtils.matchFrameRateAndWait(activity, capture(requested), 1920, 1080, false)
        } coAnswers {
            switchGate?.await()
            result
        }
        return controller
    }

    @After
    fun tearDown() = unmockkObject(FrameRateUtils)

    @Test
    fun `only enabled ExoPlayer torrents with no completed match can recover`() {
        assertTrue(missed.needsTorrentAfrFallback())
        assertTrue(missed.copy(frameRateMatchingMode = FrameRateMatchingMode.START).needsTorrentAfrFallback())
        assertFalse(missed.copy(frameRateMatchingMode = FrameRateMatchingMode.OFF).needsTorrentAfrFallback())
        assertFalse(missed.copy(isTorrentStream = false).needsTorrentAfrFallback())
        assertFalse(missed.copy(internalPlayerEngine = InternalPlayerEngine.MVP_PLAYER).needsTorrentAfrFallback())
        assertFalse(missed.copy(afrProbeRunning = true).needsTorrentAfrFallback())
        for (source in FrameRateSource.entries) {
            val detected = missed.copy(detectedFrameRateSource = source)
            assertTrue(detected.needsTorrentAfrFallback())
            assertFalse(detected.copy(afrModeMatched = true).needsTorrentAfrFallback())
        }
    }

    @Test
    fun `unknown fps leaves fallback open and simultaneous or repeated events request film mode once`() = runTest {
        val controller = controller(this)
        controller.recordVideoTrackFrameRate(video.setFrameRate(Format.NO_VALUE.toFloat()).build())
        assertTrue(state.value.needsTorrentAfrFallback())
        controller.recordVideoTrackFrameRate(video.setFrameRate(23.974f).build())
        controller.recordVideoTrackFrameRate(video.setFrameRate(23.978f).build())
        testScheduler.runCurrent()
        controller.recordVideoTrackFrameRate(film)
        testScheduler.runCurrent()
        assertEquals(FrameRateSource.TRACK, state.value.detectedFrameRateSource)
        assertFalse(state.value.needsTorrentAfrFallback())
        val active = DisplayModeSpec(1, 3840, 2160, 60f)
        val filmMode = DisplayModeSpec(2, 3840, 2160, 23.976f)
        val cinema = DisplayModeSpec(3, 3840, 2160, 24f)
        assertEquals(filmMode, FrameRateUtils.selectDisplayMode(
            listOf(active, cinema, filmMode), active, requested.single(), 1920, 1080, false
        ))
    }

    @Test
    fun `a detached host recovers on attach even without another track event`() = runTest {
        val controller = controller(this)
        controller.attachHostActivity(null)
        controller.recordVideoTrackFrameRate(film)
        testScheduler.runCurrent()
        assertTrue(requested.isEmpty())
        assertTrue(state.value.needsTorrentAfrFallback())
        controller.attachHostActivity(activity)
        testScheduler.runCurrent()
        assertEquals(1, requested.size)
        assertTrue(state.value.afrModeMatched)
    }

    @Test
    fun `a timed out cached probe keeps fractional fps and dimensions despite rounded track data`() = runTest {
        val controller = controller(this)
        val probe = FrameRateDetection(23.976f, 24000f / 1001f, 1920, 1080)
        every { FrameRateUtils.getCachedFrameRate(any(), any(), any()) } returns probe
        result = applied.copy(confirmed = false)
        controller.runAfrPreflightIfEnabled("http://127.0.0.1/film", emptyMap(), FrameRateMatchingMode.START_STOP, false)
        assertTrue(state.value.needsTorrentAfrFallback())
        result = applied
        controller.recordVideoTrackFrameRate(video.setWidth(1280).setHeight(720).setFrameRate(24f).build())
        testScheduler.runCurrent()
        assertEquals(listOf(probe.snapped, probe.snapped), requested)
        assertEquals(FrameRateSource.PROBE, state.value.detectedFrameRateSource)
        assertEquals(probe.snapped, state.value.detectedFrameRate)
        assertTrue(state.value.afrModeMatched)
    }

    @Test
    fun `an unavailable display preserves 25i probe for a retry without track interlace metadata`() = runTest {
        val controller = controller(this)
        val probe = FrameRateDetection(25f, 25f, interlaced = true)
        state.value = missed.withProbeDetection(probe)
        result = null
        controller.recordVideoTrackFrameRate(video.setFrameRate(25f).build())
        testScheduler.runCurrent()
        assertTrue(state.value.needsTorrentAfrFallback())
        result = applied
        controller.recordVideoTrackFrameRate(video.setFrameRate(Format.NO_VALUE.toFloat()).build())
        testScheduler.runCurrent()
        assertEquals(listOf(50f, 50f), requested)
        assertEquals(25f, state.value.detectedFrameRate)
        assertTrue(state.value.afrModeMatched)
        assertNull(state.value.clearFrameRateDetection().afrProbeDetection)
    }

    @Test
    fun `pause cancels a queued switch and resume retries the pending format once`() = runTest {
        val controller = controller(this)
        controller.recordVideoTrackFrameRate(film)
        controller.pauseForLifecycle()
        testScheduler.runCurrent()
        assertTrue(requested.isEmpty())
        assertNull(job)
        assertEquals(film, pending)
        controller.resumeForLifecycle()
        testScheduler.runCurrent()
        assertEquals(1, requested.size)
        assertTrue(state.value.afrModeMatched)
        assertNull(pending)
    }

    @Test
    fun `pause while polling never consumes a pending match in the background`() = runTest {
        val controller = controller(this)
        switchGate = CompletableDeferred()
        controller.recordVideoTrackFrameRate(film)
        testScheduler.runCurrent()
        val first = checkNotNull(job)
        assertTrue(first.isActive)
        controller.pauseForLifecycle()
        switchGate!!.complete(Unit)
        controller.recordVideoTrackFrameRate(film)
        testScheduler.runCurrent()
        assertTrue(first.isCancelled)
        assertEquals(1, requested.size)
        assertFalse(state.value.afrModeMatched)
        assertEquals(film, pending)
        controller.resumeForLifecycle()
        testScheduler.runCurrent()
        assertEquals(2, requested.size)
        assertTrue(state.value.afrModeMatched)
        assertNull(pending)
    }

    @Test
    fun `same stream rebuild retries the match cancelled before the window update`() = runTest {
        val controller = controller(this)
        controller.recordVideoTrackFrameRate(film)
        controller.cancelAfrPreflight()
        testScheduler.runCurrent()
        assertTrue(requested.isEmpty())
        assertEquals(FrameRateSource.TRACK, state.value.detectedFrameRateSource)
        controller.recordVideoTrackFrameRate(film)
        testScheduler.runCurrent()
        assertEquals(1, requested.size)
        assertTrue(state.value.afrModeMatched)
    }

    @Test
    fun `null and timed out matches stay retryable until a confirmed result`() = runTest {
        val controller = controller(this)
        for (failure in listOf(null, applied.copy(confirmed = false))) {
            result = failure
            controller.recordVideoTrackFrameRate(film)
            testScheduler.runCurrent()
            assertTrue(state.value.needsTorrentAfrFallback())
        }
        result = applied
        controller.recordVideoTrackFrameRate(film)
        testScheduler.runCurrent()
        assertEquals(3, requested.size)
        assertTrue(state.value.afrModeMatched)
    }

    @Test
    fun `switching sources clears a pending track and resets a previous success`() = runTest {
        val controller = controller(this)
        controller.attachHostActivity(null)
        controller.recordVideoTrackFrameRate(film)
        controller.cancelAfrPreflight()
        state.value = state.value.clearFrameRateDetection()
        controller.attachHostActivity(activity)
        testScheduler.runCurrent()
        assertTrue(requested.isEmpty())
        controller.recordVideoTrackFrameRate(video.setFrameRate(25f).build())
        testScheduler.runCurrent()
        assertEquals(25f, requested.single(), 0f)
        assertTrue(state.value.clearFrameRateDetection().needsTorrentAfrFallback())
    }
}
