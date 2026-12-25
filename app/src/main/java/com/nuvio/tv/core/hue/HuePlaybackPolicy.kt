package com.nuvio.tv.core.hue

internal enum class HuePlaybackPhase {
    IDLE,
    PENDING_START,
    PLAYING,
    PAUSED
}

internal enum class HuePlaybackEffect {
    STARTED,
    PAUSED,
    RESUMED,
    STOPPED
}

internal data class HuePlaybackPolicyState(
    val phase: HuePlaybackPhase = HuePlaybackPhase.IDLE,
    val activeKey: String? = null
)

/**
 * Turns player start/pause/stop notifications into four lighting transitions.
 *
 * A start that arrives before the first frame is held as [HuePlaybackPhase.PENDING_START] so a
 * failed or slow stream does not change the room lights. A pause while still pending clears the
 * pending start without recalling a pause scene; the next start is then a fresh first play.
 */
internal class HuePlaybackPolicy {
    var state: HuePlaybackPolicyState = HuePlaybackPolicyState()
        private set

    fun onStart(key: String, firstFrameReady: Boolean): HuePlaybackEffect? {
        if (state.activeKey == key) {
            return when (state.phase) {
                HuePlaybackPhase.PLAYING -> null
                HuePlaybackPhase.PAUSED -> {
                    state = state.copy(phase = HuePlaybackPhase.PLAYING)
                    HuePlaybackEffect.RESUMED
                }
                HuePlaybackPhase.PENDING_START -> {
                    if (!firstFrameReady) return null
                    state = state.copy(phase = HuePlaybackPhase.PLAYING)
                    HuePlaybackEffect.STARTED
                }
                HuePlaybackPhase.IDLE -> startFresh(key, firstFrameReady)
            }
        }
        return startFresh(key, firstFrameReady)
    }

    fun onFirstFrame(key: String? = null): HuePlaybackEffect? {
        if (state.phase != HuePlaybackPhase.PENDING_START) return null
        if (key != null && state.activeKey != key) return null
        state = state.copy(phase = HuePlaybackPhase.PLAYING)
        return HuePlaybackEffect.STARTED
    }

    fun onPause(key: String? = null): HuePlaybackEffect? {
        if (key != null && state.activeKey != key) return null
        return when (state.phase) {
            HuePlaybackPhase.IDLE, HuePlaybackPhase.PAUSED -> null
            HuePlaybackPhase.PENDING_START -> {
                state = HuePlaybackPolicyState()
                null
            }
            HuePlaybackPhase.PLAYING -> {
                state = state.copy(phase = HuePlaybackPhase.PAUSED)
                HuePlaybackEffect.PAUSED
            }
        }
    }

    fun onStop(key: String? = null): HuePlaybackEffect? {
        if (key != null && state.activeKey != key) return null
        val previousPhase = state.phase
        state = HuePlaybackPolicyState()
        return if (previousPhase == HuePlaybackPhase.PLAYING || previousPhase == HuePlaybackPhase.PAUSED) {
            HuePlaybackEffect.STOPPED
        } else {
            null
        }
    }

    fun reset() {
        state = HuePlaybackPolicyState()
    }

    private fun startFresh(key: String, firstFrameReady: Boolean): HuePlaybackEffect? {
        state = if (firstFrameReady) {
            HuePlaybackPolicyState(phase = HuePlaybackPhase.PLAYING, activeKey = key)
        } else {
            HuePlaybackPolicyState(phase = HuePlaybackPhase.PENDING_START, activeKey = key)
        }
        return if (firstFrameReady) HuePlaybackEffect.STARTED else null
    }
}

internal fun huePlaybackKey(type: String, videoId: String): String = "$type\u0000$videoId"

/**
 * The first-frame notification is a once-per-stream latch. It must not be gated on the same
 * tick's buffering/playing flags: MPV can mark the first frame rendered while still paused for
 * cache, and it may resume later without emitting another start. Skipping this notification would
 * strand the pending start, losing the Start scene and turning the first later resume into a Start.
 */
internal fun shouldNotifyHueFirstFrame(firstFrameJustReady: Boolean, isInBackground: Boolean): Boolean =
    firstFrameJustReady && !isInBackground
