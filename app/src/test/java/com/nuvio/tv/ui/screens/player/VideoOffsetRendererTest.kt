@file:androidx.annotation.OptIn(UnstableApi::class)

package com.nuvio.tv.ui.screens.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class VideoOffsetRendererTest {

    @Test
    fun renderAndDurationToProgress_shiftPositionByAudioDelay_andPreserveElapsedAndUnset() {
        val delegate = RecordingVideoRenderer()
        var delayUs = 0L
        val renderer = VideoOffsetRenderer(delegate) { delayUs }

        // 0 ms -> exact pass-through.
        renderer.render(positionUs = 10_000_000L, elapsedRealtimeUs = 500_000L)
        assertEquals(10_000_000L, delegate.lastRenderPositionUs)
        assertEquals(500_000L, delegate.lastRenderElapsedUs)

        // +300 ms audio delay -> video clock advances +300 ms (video plays 300 ms earlier).
        delayUs = 300_000L
        renderer.render(positionUs = 10_000_000L, elapsedRealtimeUs = 516_000L)
        assertEquals(10_300_000L, delegate.lastRenderPositionUs)
        assertEquals(516_000L, delegate.lastRenderElapsedUs)
        assertEquals(10_300_000L, renderer.getDurationToProgressUs(10_000_000L, 516_000L))
        assertEquals(10_300_000L, delegate.lastProgressPositionUs)
        assertEquals(516_000L, delegate.lastProgressElapsedUs)

        // -100 ms audio delay -> video clock pulls back 100 ms (video holds 100 ms while audio continues).
        delayUs = -100_000L
        renderer.render(positionUs = 10_000_000L, elapsedRealtimeUs = 532_000L)
        assertEquals(9_900_000L, delegate.lastRenderPositionUs)
        assertEquals(532_000L, delegate.lastRenderElapsedUs)
        assertEquals(9_900_000L, renderer.getDurationToProgressUs(10_000_000L, 532_000L))

        // Negative delay exceeding positionUs clamps cleanly at 0.
        delayUs = -2_000_000L
        renderer.render(positionUs = 500_000L, elapsedRealtimeUs = 548_000L)
        assertEquals(0L, delegate.lastRenderPositionUs)

        // TIME_UNSET is never corrupted.
        delayUs = 300_000L
        assertEquals(C.TIME_UNSET, VideoOffsetRenderer.adjustVideoPositionUs(C.TIME_UNSET, delayUs))
        renderer.render(positionUs = C.TIME_UNSET, elapsedRealtimeUs = 564_000L)
        assertEquals(C.TIME_UNSET, delegate.lastRenderPositionUs)
    }

    @Test
    fun liveDelayAdjustments_applyOnVeryNextRenderTick_withoutResetOrDisable() {
        val delegate = RecordingVideoRenderer()
        var delayUs = 0L
        val renderer = VideoOffsetRenderer(delegate) { delayUs }

        val audioClockUs = 60_000_000L
        val framePtsUs = 60_000_000L

        // Initial synced frame: earlyUs == 0.
        renderer.render(audioClockUs, 1_000_000L)
        assertEquals(0L, framePtsUs - delegate.lastRenderPositionUs)

        // User steps Audio Delay to +300 ms mid-playback: next tick sees earlyUs = -300 ms
        // (MediaCodecVideoRenderer drops frames up to +300 ms without flushing audio).
        delayUs = 300_000L
        renderer.render(audioClockUs, 1_010_000L)
        assertEquals(-300_000L, framePtsUs - delegate.lastRenderPositionUs)

        // User steps Audio Delay to -100 ms mid-playback: next tick sees earlyUs = +100 ms
        // (VideoFrameReleaseControl holds current frame for 100 ms with zero audio dropout).
        delayUs = -100_000L
        renderer.render(audioClockUs, 1_020_000L)
        assertEquals(100_000L, framePtsUs - delegate.lastRenderPositionUs)

        // Zero resets, disables, or enables occurred during live adjustments.
        assertEquals(0, delegate.resetPositionCount)
        assertEquals(0, delegate.disableCount)
    }

    @Test
    fun resetPositionAndMessages_delegateUnshiftedToWrappedRenderer() {
        val delegate = RecordingVideoRenderer()
        val renderer = VideoOffsetRenderer(delegate) { 450_000L }

        val surfaceToken = Any()
        renderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surfaceToken)
        assertEquals(Renderer.MSG_SET_VIDEO_OUTPUT, delegate.lastMessageType)
        assertSame(surfaceToken, delegate.lastMessagePayload)

        renderer.resetPosition(12_000_000L)
        assertEquals(1, delegate.resetPositionCount)
        assertEquals(12_000_000L, delegate.recordedResetPositionUs)
        assertEquals(C.TRACK_TYPE_VIDEO, renderer.trackType)
    }

    private class RecordingVideoRenderer : BaseRenderer(C.TRACK_TYPE_VIDEO) {
        var lastRenderPositionUs: Long = Long.MIN_VALUE
        var lastRenderElapsedUs: Long = Long.MIN_VALUE
        var lastProgressPositionUs: Long = Long.MIN_VALUE
        var lastProgressElapsedUs: Long = Long.MIN_VALUE
        var recordedResetPositionUs: Long = Long.MIN_VALUE
        var resetPositionCount: Int = 0
        var disableCount: Int = 0
        var lastMessageType: Int = Int.MIN_VALUE
        var lastMessagePayload: Any? = null

        override fun getName(): String = "RecordingVideoRenderer"

        override fun supportsFormat(format: Format): Int =
            RendererCapabilities.create(C.FORMAT_HANDLED)

        override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
            lastRenderPositionUs = positionUs
            lastRenderElapsedUs = elapsedRealtimeUs
        }

        override fun getDurationToProgressUs(positionUs: Long, elapsedRealtimeUs: Long): Long {
            lastProgressPositionUs = positionUs
            lastProgressElapsedUs = elapsedRealtimeUs
            return positionUs
        }

        override fun onPositionReset(positionUs: Long, joining: Boolean) {
            resetPositionCount++
            recordedResetPositionUs = positionUs
        }

        override fun onDisabled() {
            disableCount++
        }

        override fun handleMessage(messageType: Int, message: Any?) {
            lastMessageType = messageType
            lastMessagePayload = message
        }

        override fun isReady(): Boolean = true

        override fun isEnded(): Boolean = false
    }
}
