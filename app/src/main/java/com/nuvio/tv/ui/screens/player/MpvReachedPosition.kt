package com.nuvio.tv.ui.screens.player

import kotlin.math.abs

/** A seek this close to the end can finish before a playing position is read. */
private const val SEEK_TO_END_MS = 5_000L

/**
 * Where playback really got to in mpv. When a seek lands on a dead stream there is no frame to show,
 * and mpv with `keep-open` moves to the end of the file: it reports a position that never played.
 */
internal class MpvReachedPosition {
    private var playedMs = 0L
    private var seekTargetMs: Long? = null

    /** Whether this load has played at all. */
    var hasPlayed = false
        private set

    fun onLoad(startMs: Long) {
        playedMs = startMs
        seekTargetMs = null
        hasPlayed = false
    }

    fun onSeek(targetMs: Long) {
        seekTargetMs = targetMs
        // Before anything has played, a seek only moves the start.
        if (!hasPlayed) playedMs = targetMs
    }

    fun onPlaying(positionMs: Long) {
        // A position read just before the seek runs is still the old one: it does not reach the target.
        seekTargetMs = seekTargetMs?.takeIf { abs(positionMs - it) > abs(positionMs - playedMs) }
        playedMs = positionMs
        hasPlayed = true
    }

    /** The position at the end mpv reports: [reportedMs], or where playback got to when it ended early. */
    fun atEnd(reportedMs: Long, durationMs: Long): Long {
        val target = seekTargetMs
        val reachedMs = when {
            target == null -> playedMs
            target >= durationMs - SEEK_TO_END_MS -> target
            else -> minOf(target, playedMs)
        }
        val endedEarly = hasReachedPlaybackEnd(reportedMs, durationMs) && !hasReachedPlaybackEnd(reachedMs, durationMs)
        return if (endedEarly) reachedMs else reportedMs
    }
}

/** The position mpv is at. At the end of the file it is checked against what really played. */
internal fun PlayerRuntimeController.mpvPlaybackPositionMs(view: NuvioMpvSurfaceView): Long {
    val positionMs = view.currentPositionMs().coerceAtLeast(0L)
    if (!view.isCoreIdleNow()) {
        if (view.isPositionFromRequestedMedia()) mpvReachedPosition.onPlaying(positionMs)
        return positionMs
    }
    val durationMs = view.durationMs()
    val atEnd = view.isEofReached() || positionMs >= durationMs - PlayerNextEpisodeRules.NEAR_END_MS
    return if (atEnd) mpvReachedPosition.atEnd(positionMs, durationMs) else positionMs
}
