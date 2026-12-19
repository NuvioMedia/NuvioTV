package com.nuvio.tv.core.player

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes

data class AudioPassthroughPolicy(
    val allowAc3: Boolean = true,
    val allowEac3: Boolean = true,
    val allowTrueHd: Boolean = true,
    val allowDts: Boolean = true,
    val allowDtsHd: Boolean = true,
    val allowAacMultichannel: Boolean = true,
    val allowFlacMultichannel: Boolean = true,
    val allowOpusMultichannel: Boolean = true,
    val softwareDecodersAvailable: Boolean = true,
    val learnedDeniedGroups: Set<Group> = emptySet()
) {

    enum class Group { AC3, EAC3, TRUEHD, DTS, DTS_HD }

    fun deniesPassthrough(mimeType: String?): Boolean {
        if (!softwareDecodersAvailable) return false
        val group = groupOf(mimeType) ?: return false
        if (group in learnedDeniedGroups) return true
        return when (group) {
            Group.AC3 -> !allowAc3
            Group.EAC3 -> !allowEac3
            Group.TRUEHD -> !allowTrueHd
            Group.DTS -> !allowDts
            Group.DTS_HD -> !allowDtsHd
        }
    }

    fun deniesAacMultichannel(): Boolean =
        softwareDecodersAvailable && !allowAacMultichannel

    fun deniesFlacMultichannel(): Boolean =
        softwareDecodersAvailable && !allowFlacMultichannel

    fun deniesOpusMultichannel(): Boolean =
        softwareDecodersAvailable && !allowOpusMultichannel

    fun deniesAnyMultichannelPcmCodec(): Boolean =
        deniesAacMultichannel() || deniesFlacMultichannel() || deniesOpusMultichannel()

    fun deniesFormat(mimeType: String?, channelCount: Int): Boolean {
        val multichannel = channelCount > 2 || channelCount == Format.NO_VALUE
        return when (mimeType) {
            MimeTypes.AUDIO_AAC -> deniesAacMultichannel() && multichannel
            MimeTypes.AUDIO_FLAC -> deniesFlacMultichannel() && multichannel
            MimeTypes.AUDIO_OPUS -> deniesOpusMultichannel() && multichannel
            else -> deniesPassthrough(mimeType)
        }
    }

    fun allowsEverything(): Boolean =
        !softwareDecodersAvailable ||
            (allowAc3 && allowEac3 && allowTrueHd && allowDts && allowDtsHd &&
                allowAacMultichannel && allowFlacMultichannel && allowOpusMultichannel &&
                learnedDeniedGroups.isEmpty())

    companion object {
        val ALLOW_ALL = AudioPassthroughPolicy()

        fun groupOf(mimeType: String?): Group? = when (mimeType) {
            MimeTypes.AUDIO_AC3 -> Group.AC3
            MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> Group.EAC3
            MimeTypes.AUDIO_TRUEHD -> Group.TRUEHD
            MimeTypes.AUDIO_DTS -> Group.DTS
            MimeTypes.AUDIO_DTS_HD -> Group.DTS_HD
            else -> null
        }
    }
}
