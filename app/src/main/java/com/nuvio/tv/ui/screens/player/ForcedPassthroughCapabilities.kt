package com.nuvio.tv.ui.screens.player

import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioCapabilities
import com.nuvio.tv.core.player.AudioPassthroughPolicy

/**
 * Capabilities pinned when the user selects Force Passthrough. Media3 only attempts bitstream
 * output for encodings listed in [AudioCapabilities], and below API 29 it builds that list from
 * the HDMI plug broadcast, which some Android 7 TV boxes never populate (they report PCM only).
 *
 * When a Manual [AudioPassthroughPolicy] blocks specific codecs, those encodings are omitted so
 * per-codec Manual switches remain respected even under Force Passthrough.
 */
internal object ForcedPassthroughCapabilities {

    /** 7.1 covers the bitstream profiles below, which are object-based or 8-channel at most. */
    const val MAX_CHANNEL_COUNT = 8

    val encodings = intArrayOf(
        C.ENCODING_PCM_16BIT,
        C.ENCODING_AC3,
        C.ENCODING_E_AC3,
        C.ENCODING_E_AC3_JOC,
        C.ENCODING_DTS,
        C.ENCODING_DTS_HD,
        C.ENCODING_DOLBY_TRUEHD
    )

    fun encodingsFor(policy: AudioPassthroughPolicy = AudioPassthroughPolicy.ALLOW_ALL): IntArray {
        val list = ArrayList<Int>(encodings.size)
        list.add(C.ENCODING_PCM_16BIT)
        if (!policy.deniesPassthrough(MimeTypes.AUDIO_AC3)) {
            list.add(C.ENCODING_AC3)
        }
        if (!policy.deniesPassthrough(MimeTypes.AUDIO_E_AC3)) {
            list.add(C.ENCODING_E_AC3)
            list.add(C.ENCODING_E_AC3_JOC)
        }
        if (!policy.deniesPassthrough(MimeTypes.AUDIO_DTS)) {
            list.add(C.ENCODING_DTS)
        }
        if (!policy.deniesPassthrough(MimeTypes.AUDIO_DTS_HD)) {
            list.add(C.ENCODING_DTS_HD)
        }
        if (!policy.deniesPassthrough(MimeTypes.AUDIO_TRUEHD)) {
            list.add(C.ENCODING_DOLBY_TRUEHD)
        }
        return list.toIntArray()
    }

    @Suppress("DEPRECATION") // Only public constructor that takes a plain encoding list.
    fun build(policy: AudioPassthroughPolicy = AudioPassthroughPolicy.ALLOW_ALL): AudioCapabilities =
        AudioCapabilities(encodingsFor(policy), MAX_CHANNEL_COUNT)
}
