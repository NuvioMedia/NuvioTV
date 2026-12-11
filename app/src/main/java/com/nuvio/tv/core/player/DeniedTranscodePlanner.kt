package com.nuvio.tv.core.player

import androidx.media3.common.MimeTypes

object DeniedTranscodePlanner {

    private val candidateMimeTypes = listOf(
        MimeTypes.AUDIO_E_AC3,
        MimeTypes.AUDIO_E_AC3_JOC,
        MimeTypes.AUDIO_TRUEHD,
        MimeTypes.AUDIO_DTS,
        MimeTypes.AUDIO_DTS_HD
    )

    fun effectiveTranscodeMimes(
        policy: AudioPassthroughPolicy,
        transcodeDeniedToAc3: Boolean,
        forcePassthroughActive: Boolean = false,
        outputMimeType: String = MimeTypes.AUDIO_AC3
    ): Set<String> {
        if (!transcodeDeniedToAc3) return emptySet()
        if (forcePassthroughActive) return emptySet()
        if (!policy.softwareDecodersAvailable) return emptySet()
        if (outputMimeType != MimeTypes.AUDIO_AC3 && outputMimeType != MimeTypes.AUDIO_E_AC3) {
            return emptySet()
        }
        if (policy.deniesPassthrough(outputMimeType)) return emptySet()
        val denied = candidateMimeTypes.filter { mime ->
            mime != outputMimeType &&
                (outputMimeType == MimeTypes.AUDIO_AC3 || mime != MimeTypes.AUDIO_E_AC3_JOC) &&
                policy.deniesPassthrough(mime)
        }.toMutableSet()
        if (policy.deniesAacMultichannel()) {
            denied.add(MimeTypes.AUDIO_AAC)
        }
        if (policy.deniesFlacMultichannel()) {
            denied.add(MimeTypes.AUDIO_FLAC)
        }
        if (policy.deniesOpusMultichannel()) {
            denied.add(MimeTypes.AUDIO_OPUS)
        }
        return denied
    }
}
