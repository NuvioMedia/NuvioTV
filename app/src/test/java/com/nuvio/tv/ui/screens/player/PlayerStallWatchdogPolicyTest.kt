package com.nuvio.tv.ui.screens.player

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerStallWatchdogPolicyTest {

    @Test
    fun `resets timer while backgrounded even past stall threshold`() {
        val decision = PlayerStallWatchdogPolicy.evaluate(
            PlayerStallWatchdogPolicy.Input(
                bufferedPositionMs = 45_000L,
                playheadMs = 5_000L,
                durationMs = 120_000L,
                stalledForMs = 30_000L,
                isInBackground = true,
            ),
        )
        assertEquals(PlayerStallWatchdogPolicy.Decision.ResetTimer, decision)
    }

    @Test
    fun `keeps waiting below stall threshold in foreground`() {
        val decision = PlayerStallWatchdogPolicy.evaluate(
            PlayerStallWatchdogPolicy.Input(
                bufferedPositionMs = 45_000L,
                playheadMs = 5_000L,
                durationMs = 120_000L,
                stalledForMs = PlayerRuntimeController.STALL_WATCHDOG_THRESHOLD_MS - 1L,
                isInBackground = false,
            ),
        )
        assertEquals(PlayerStallWatchdogPolicy.Decision.KeepWaiting, decision)
    }

    @Test
    fun `seeks past buffered edge when stalled in foreground`() {
        val decision = PlayerStallWatchdogPolicy.evaluate(
            PlayerStallWatchdogPolicy.Input(
                bufferedPositionMs = 45_000L,
                playheadMs = 5_000L,
                durationMs = 120_000L,
                stalledForMs = PlayerRuntimeController.STALL_WATCHDOG_THRESHOLD_MS,
                isInBackground = false,
            ),
        )
        assertEquals(
            PlayerStallWatchdogPolicy.Decision.SeekPastBufferedEdge(45_250L),
            decision,
        )
    }

    @Test
    fun `clamps seek target to duration minus one and skips invalid durations or non-ahead buffers`() {
        assertEquals(
            PlayerStallWatchdogPolicy.Decision.SeekPastBufferedEdge(119_999L),
            PlayerStallWatchdogPolicy.evaluate(
                PlayerStallWatchdogPolicy.Input(
                    bufferedPositionMs = 119_900L,
                    playheadMs = 5_000L,
                    durationMs = 120_000L,
                    stalledForMs = 20_000L,
                    isInBackground = false,
                ),
            ),
        )
        assertEquals(
            PlayerStallWatchdogPolicy.Decision.SkipUnknownDuration,
            PlayerStallWatchdogPolicy.evaluate(
                PlayerStallWatchdogPolicy.Input(
                    bufferedPositionMs = 45_000L,
                    playheadMs = 5_000L,
                    durationMs = C.TIME_UNSET,
                    stalledForMs = 20_000L,
                    isInBackground = false,
                ),
            ),
        )
        assertEquals(
            PlayerStallWatchdogPolicy.Decision.SkipBufferedNotAhead,
            PlayerStallWatchdogPolicy.evaluate(
                PlayerStallWatchdogPolicy.Input(
                    bufferedPositionMs = 5_000L,
                    playheadMs = 5_000L,
                    durationMs = 120_000L,
                    stalledForMs = 20_000L,
                    isInBackground = false,
                ),
            ),
        )
    }

    private fun fullBufferStall(
        playheadMs: Long = 255_630L,
        isInitialLoad: Boolean = false,
        lastRebuildPositionMs: Long? = null,
        isInBackground: Boolean = false,
        stalledForMs: Long = PlayerRuntimeController.STALL_WATCHDOG_THRESHOLD_MS,
    ) = PlayerStallWatchdogPolicy.evaluate(
        PlayerStallWatchdogPolicy.Input(
            bufferedPositionMs = playheadMs + 26_110L,
            playheadMs = playheadMs,
            durationMs = 6_509_408L,
            stalledForMs = stalledForMs,
            isInBackground = isInBackground,
            isLoading = false,
            isInitialLoad = isInitialLoad,
            lastRebuildPositionMs = lastRebuildPositionMs,
        ),
    )

    @Test
    fun `rebuilds in place instead of skipping ahead when the buffer is full`() {
        assertEquals(PlayerStallWatchdogPolicy.Decision.RebuildPlayer(255_630L), fullBufferStall())
        assertEquals(
            PlayerStallWatchdogPolicy.Decision.RebuildPlayer(255_630L),
            fullBufferStall(isInitialLoad = true),
        )
    }

    @Test
    fun `full buffer waits for the threshold and for the foreground`() {
        assertEquals(PlayerStallWatchdogPolicy.Decision.KeepWaiting, fullBufferStall(stalledForMs = 14_999L))
        assertEquals(PlayerStallWatchdogPolicy.Decision.ResetTimer, fullBufferStall(isInBackground = true))
    }

    @Test
    fun `rebuilds once per position`() {
        assertEquals(
            PlayerStallWatchdogPolicy.Decision.SkipAlreadyRebuilt,
            fullBufferStall(lastRebuildPositionMs = 254_000L),
        )
        assertEquals(
            PlayerStallWatchdogPolicy.Decision.RebuildPlayer(255_630L),
            fullBufferStall(lastRebuildPositionMs = 60_000L),
        )
    }

    @Test
    fun `a slow initial load keeps waiting and never skips ahead`() {
        listOf(C.TIME_UNSET to 0L, 120_000L to 0L, 120_000L to 45_000L).forEach { (durationMs, bufferedMs) ->
            assertEquals(
                PlayerStallWatchdogPolicy.Decision.KeepWaiting,
                PlayerStallWatchdogPolicy.evaluate(
                    PlayerStallWatchdogPolicy.Input(
                        bufferedPositionMs = bufferedMs,
                        playheadMs = 0L,
                        durationMs = durationMs,
                        stalledForMs = 60_000L,
                        isInitialLoad = true,
                    ),
                ),
            )
        }
    }
}
