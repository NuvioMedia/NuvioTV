package com.nuvio.tv.ui.screens.player

import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlin.math.abs

/** A seek this close to the end can finish before a position is read there. */
private const val SEEK_TO_END_MS = 5_000L

/**
 * Where playback really got to. After a seek the players report its target before anything shows
 * there. When that seek finds no data, mpv with `keep-open` even moves to the end of the file.
 */
internal class ReachedPosition {
    private var reachedMs = 0L
    private var seekTargetMs: Long? = null

    /** Whether this load has shown anything at all. */
    var hasRendered = false
        private set

    /** What to keep while a seek is on its way: never ahead of what played. */
    val beforeArrivalMs: Long
        get() = seekTargetMs?.let { minOf(it, reachedMs) } ?: reachedMs

    fun onLoad(startMs: Long) {
        reachedMs = startMs
        seekTargetMs = null
        hasRendered = false
    }

    fun onSeek(targetMs: Long) {
        seekTargetMs = targetMs
        // Before anything has shown, a seek only moves the start.
        if (!hasRendered) reachedMs = targetMs
    }

    fun onReached(positionMs: Long) {
        // A position read just before the seek runs is still the old one: it does not reach the target.
        seekTargetMs = seekTargetMs?.takeIf { abs(positionMs - it) > abs(positionMs - reachedMs) }
        reachedMs = positionMs
        hasRendered = true
    }

    /** The position at the end mpv reports: [reportedMs], or where playback got to when it ended early. */
    fun atEnd(reportedMs: Long, durationMs: Long): Long {
        val endMs = seekTargetMs?.takeIf { it >= durationMs - SEEK_TO_END_MS } ?: beforeArrivalMs
        val endedEarly = hasReachedPlaybackEnd(reportedMs, durationMs) && !hasReachedPlaybackEnd(endMs, durationMs)
        return if (endedEarly) endMs else reportedMs
    }
}

/**
 * The position to save or to report as watched. [currentPlaybackPositionMs] is where the player is,
 * a seek's target included; here that target counts only once it shows.
 */
internal fun PlayerRuntimeController.reachedPlaybackPositionMs(): Long? =
    if (isUsingMpvEngine()) {
        mpvView?.let { mpvPlaybackPositionMs(it, reachedOnly = true) }
    } else {
        _exoPlayer?.let { exoPlaybackPositionMs(it, reachedOnly = true) }
    }

internal fun PlayerRuntimeController.mpvPlaybackPositionMs(
    view: NuvioMpvSurfaceView,
    reachedOnly: Boolean = false
): Long {
    // Read in this order: a seek that finds no data goes from seeking straight to EOF.
    val positionMs = view.currentPositionMs().coerceAtLeast(0L)
    val seeking = view.isSeekingNow()
    val eofReached = view.isEofReached()
    if (!seeking && !eofReached && view.isPositionFromRequestedMedia()) {
        reachedPosition.onReached(positionMs)
        return positionMs
    }
    if (reachedOnly && !eofReached) return reachedPosition.beforeArrivalMs
    val durationMs = view.durationMs()
    val atEnd = eofReached || positionMs >= durationMs - PlayerNextEpisodeRules.NEAR_END_MS
    return if (atEnd) reachedPosition.atEnd(positionMs, durationMs) else positionMs
}

internal fun PlayerRuntimeController.exoPlaybackPositionMs(player: ExoPlayer, reachedOnly: Boolean = false): Long {
    val positionMs = player.currentPosition
    if (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_ENDED) {
        reachedPosition.onReached(positionMs)
        return positionMs
    }
    return if (reachedOnly) reachedPosition.beforeArrivalMs else positionMs
}

/** Whether the player is still looking for the target of a seek, or for more data. */
internal fun PlayerRuntimeController.isSeekOnItsWay(): Boolean =
    if (isUsingMpvEngine()) {
        mpvView?.isSeekingNow() == true
    } else {
        _exoPlayer?.playbackState == Player.STATE_BUFFERING
    }
