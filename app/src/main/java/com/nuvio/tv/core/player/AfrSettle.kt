package com.nuvio.tv.core.player

import android.annotation.SuppressLint
import android.content.Context
import android.content.IntentFilter
import android.media.AudioManager
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.delay

/**
 * How long playback waits after a display mode switch before it starts: at least two seconds, then until Android
 * reports the HDMI audio link up again, three seconds more at most. A box drops HDMI audio while the TV re-syncs;
 * starting before it is back loses the first moment and can open audio on a dead link. A box that never reports
 * the link just waits the minimum.
 */
object AfrSettle {
    private const val TAG = "AfrSettle"
    const val MIN_SETTLE_MS = 2_000L
    const val MAX_SETTLE_MS = 5_000L
    private const val POLL_MS = 100L

    /** [hdmiPlugState]: 1 up, 0 down, null when the box gives no report. */
    internal fun settled(sinceRequestMs: Long, hdmiPlugState: Int?): Boolean = when {
        sinceRequestMs >= MAX_SETTLE_MS -> true
        sinceRequestMs < MIN_SETTLE_MS -> false
        else -> hdmiPlugState != 0
    }

    /** Suspends until the TV is taken to have settled after a switch requested at [requestedAtElapsed]. */
    suspend fun awaitSettled(context: Context, requestedAtElapsed: Long): Long {
        while (true) {
            val since = SystemClock.elapsedRealtime() - requestedAtElapsed
            if (since >= MIN_SETTLE_MS) {
                val state = hdmiPlugState(context)
                if (settled(since, state)) {
                    Log.d(TAG, "settled after ${since}ms (hdmiAudio=${state ?: "no report"})")
                    return since
                }
                delay(POLL_MS)
            } else {
                delay(MIN_SETTLE_MS - since)
            }
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun hdmiPlugState(context: Context): Int? = runCatching {
        context.registerReceiver(null, IntentFilter(AudioManager.ACTION_HDMI_AUDIO_PLUG))
            ?.getIntExtra(AudioManager.EXTRA_AUDIO_PLUG_STATE, -1)
            ?.takeIf { it == 0 || it == 1 }
    }.getOrNull()
}
