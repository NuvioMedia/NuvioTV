package com.nuvio.tv.ui.components

import androidx.compose.runtime.withFrameNanos

private const val STEADY_FRAME_NANOS = 34_000_000L
private const val STEADY_FRAMES_NEEDED = 2
private const val MAX_STEADY_WAIT_NANOS = 600_000_000L

/**
 * Waits until frames are arriving at a steady pace again, for at most [MAX_STEADY_WAIT_NANOS].
 *
 * An animation started while a screen is still being rebuilt (leaving the fullscreen trailer brings the
 * details page back) runs its clock through those slow first frames, so on slower devices it shows its
 * last part only and looks like a jump. Starting it after this lets the whole movement be seen.
 */
internal suspend fun awaitSteadyFrames() {
    val start = withFrameNanos { it }
    var previous = start
    var steady = 0
    while (steady < STEADY_FRAMES_NEEDED) {
        val now = withFrameNanos { it }
        steady = if (now - previous <= STEADY_FRAME_NANOS) steady + 1 else 0
        previous = now
        if (now - start >= MAX_STEADY_WAIT_NANOS) return
    }
}
