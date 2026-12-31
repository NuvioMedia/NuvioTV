package com.nuvio.tv.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Test

class ForcedSubtitleNameTest {
    private fun isForced(label: String?, language: String? = "ita", flag: Boolean = false) =
        PlayerSubtitleUtils.isForcedTrack(label, language, trackId = "3", hasForcedFlag = flag)

    @Test
    fun `names that mean forced are recognised`() {
        listOf(
            "BTM FRC", "ITA_FRC", "Italiano (Forzati)", "Español Forzados", "Français forcé",
            "Forc", "Forced", "Songs & Signs"
        ).forEach { assertEquals(it, true, isForced(it)) }
    }

    @Test
    fun `ordinary names are not forced`() {
        listOf("BTM IT", "Africa", "Air Force", "Forces", "SDH", null)
            .forEach { assertEquals(it, false, isForced(it)) }
    }

    @Test
    fun `the container flag is enough and the frc language code is not`() {
        assertEquals(true, isForced("BTM IT", flag = true))
        assertEquals(false, isForced(label = null, language = "frc"))
    }
}
