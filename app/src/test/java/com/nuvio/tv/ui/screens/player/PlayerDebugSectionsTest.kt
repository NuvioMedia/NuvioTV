package com.nuvio.tv.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerDebugSectionsTest {
    @Test
    fun `adjacent sections stay separate groups and loose rows stand alone`() {
        val stats = listOf(
            DebugStat("type", "Usenet"),
            DebugStat("cpu", "10%"),
            DebugStat("audio", "TrueHD", section = AUDIO_SECTION),
            DebugStat("tunneled", "active", section = AUDIO_SECTION),
            DebugStat("provider", "A", section = USENET_SECTION),
            DebugStat("articles", "100%", section = USENET_SECTION),
            DebugStat("dropped", "0")
        )

        val groups = debugStatGroups(stats).map { group -> group.map { it.label } }

        assertEquals(
            listOf(
                listOf("type"), listOf("cpu"),
                listOf("audio", "tunneled"),
                listOf("provider", "articles"),
                listOf("dropped")
            ),
            groups
        )
    }

    @Test
    fun `tunneled row wording follows the playback state`() {
        assertEquals(
            DebugStat("tunneled", "active", DebugStatSeverity.NORMAL, AUDIO_SECTION),
            debugTunnelStat(DebugTunnelState(DebugTunnelStatus.ACTIVE))
        )
        assertEquals("not active, HBR setting off", debugTunnelStat(DebugTunnelState(DebugTunnelStatus.HBR_SETTING_OFF)).value)
        assertEquals("not tunneled, fallback IEC active", debugTunnelStat(DebugTunnelState(DebugTunnelStatus.FALLBACK_IEC)).value)
        assertEquals("not active, usb audio", debugTunnelStat(DebugTunnelState(DebugTunnelStatus.NOT_ACTIVE, "usb audio")).value)
        val stalling = debugTunnelStat(DebugTunnelState(DebugTunnelStatus.AUDIO_STALLING))
        assertEquals("audio stalling, try tunneled/HBR off", stalling.value)
        assertEquals(DebugStatSeverity.ALERT, stalling.severity)
        assertEquals(DebugStatSeverity.WARNING, debugTunnelStat(DebugTunnelState(DebugTunnelStatus.HBR_SETTING_OFF)).severity)
    }
}
