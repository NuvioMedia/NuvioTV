package com.nuvio.tv.ui.screens.player

import androidx.media3.common.Format
import com.nuvio.tv.ui.screens.player.iec.IecPassthroughAudioSink

internal const val AUDIO_SECTION = "audio"
internal const val USENET_SECTION = "usenet"

internal enum class DebugTunnelStatus {
    ACTIVE,
    HBR_SETTING_OFF,
    FALLBACK_IEC,
    FALLBACK,
    AUDIO_STALLING,
    NOT_ACTIVE
}

internal data class DebugTunnelState(
    val status: DebugTunnelStatus,
    val reason: String? = null
)

internal fun PlayerRuntimeController.debugTunnelState(audioFormat: Format?): DebugTunnelState? {
    if (!tunnelingSettingOn) return null
    val sink = playbackSpeedAwareAudioSink
    val hbrFormat = audioFormat != null && IecPassthroughAudioSink.isHbrPassthrough(audioFormat)
    val stalledBefore = audioFormat != null && sink != null &&
        PlayerTunnelAvSyncPolicy.deadAudioClasses.contains(sink.tunnelAudioClass(audioFormat))
    return when {
        tunnelingBlockedByUsbAudio -> DebugTunnelState(DebugTunnelStatus.NOT_ACTIVE, "usb audio")
        tunnelingDisabledStreamUrls.contains(currentStreamUrl) -> DebugTunnelState(
            if (sink?.isIecHbrActive() == true) DebugTunnelStatus.FALLBACK_IEC else DebugTunnelStatus.FALLBACK
        )
        isSafeAudioModeActiveForCurrentPlayback -> DebugTunnelState(DebugTunnelStatus.NOT_ACTIVE, "safe audio")
        !isTunnelingActiveForCurrentPlayback -> DebugTunnelState(DebugTunnelStatus.NOT_ACTIVE, "off for this video")
        hbrFormat && !tunnelLosslessSettingOn -> DebugTunnelState(DebugTunnelStatus.HBR_SETTING_OFF)
        audioFormat == null || sink == null -> DebugTunnelState(DebugTunnelStatus.ACTIVE)
        sink.demandsNonTunnelledVideo(audioFormat) -> DebugTunnelState(DebugTunnelStatus.NOT_ACTIVE, "iec")
        stalledBefore && hbrFormat -> DebugTunnelState(DebugTunnelStatus.AUDIO_STALLING)
        stalledBefore -> DebugTunnelState(DebugTunnelStatus.NOT_ACTIVE, "stalled before")
        else -> DebugTunnelState(DebugTunnelStatus.ACTIVE)
    }
}

internal fun debugTunnelStat(tunnel: DebugTunnelState): DebugStat {
    val value = when (tunnel.status) {
        DebugTunnelStatus.ACTIVE -> "active"
        DebugTunnelStatus.HBR_SETTING_OFF -> "not active, HBR setting off"
        DebugTunnelStatus.FALLBACK_IEC -> "not tunneled, fallback IEC active"
        DebugTunnelStatus.FALLBACK -> "not tunneled, fallback active"
        DebugTunnelStatus.AUDIO_STALLING -> "audio stalling, try tunneled/HBR off"
        DebugTunnelStatus.NOT_ACTIVE -> listOfNotNull("not active", tunnel.reason).joinToString(", ")
    }
    val severity = when (tunnel.status) {
        DebugTunnelStatus.ACTIVE -> DebugStatSeverity.NORMAL
        DebugTunnelStatus.AUDIO_STALLING -> DebugStatSeverity.ALERT
        else -> DebugStatSeverity.WARNING
    }
    return DebugStat("tunneled", value, severity, AUDIO_SECTION)
}
