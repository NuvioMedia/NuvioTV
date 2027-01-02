package com.nuvio.tv.core.player

/**
 * Marks the stream route built inside [run] as incognito. Main thread only, and [play] must navigate
 * before it returns, so the mark can never leak into a later, normal playback.
 */
object IncognitoLaunch {
    private var armed = false

    fun run(play: () -> Unit) {
        armed = true
        try {
            play()
        } finally {
            armed = false
        }
    }

    fun consume(): Boolean = armed.also { armed = false }
}
