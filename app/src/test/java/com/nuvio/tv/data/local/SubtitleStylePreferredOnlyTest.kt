package com.nuvio.tv.data.local

import com.nuvio.tv.ui.screens.player.PlayerSubtitleUtils
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleStylePreferredOnlyTest {

    @Test
    fun `preferred only does not filter without a preferred language`() {
        val style = SubtitleStyleSettings(
            preferredLanguage = "none",
            secondaryPreferredLanguage = null,
            showOnlyPreferredLanguages = true
        )

        assertFalse(style.hasPreferredSubtitleLanguage)
        assertFalse(style.filtersToPreferredLanguages)
    }

    @Test
    fun `a secondary language alone is enough to filter`() {
        val style = SubtitleStyleSettings(
            preferredLanguage = "none",
            secondaryPreferredLanguage = "fr",
            showOnlyPreferredLanguages = true
        )

        assertTrue(style.filtersToPreferredLanguages)
    }

    @Test
    fun `a preferred language filters while the option is on`() {
        assertTrue(SubtitleStyleSettings(preferredLanguage = "en", showOnlyPreferredLanguages = true).filtersToPreferredLanguages)
        assertFalse(SubtitleStyleSettings(preferredLanguage = "en", showOnlyPreferredLanguages = false).filtersToPreferredLanguages)
    }

    @Test
    fun `untagged and undetermined subtitles read as unknown`() {
        assertTrue(PlayerSubtitleUtils.isUnknownLanguage(null))
        assertTrue(PlayerSubtitleUtils.isUnknownLanguage(""))
        assertTrue(PlayerSubtitleUtils.isUnknownLanguage("und"))
        assertTrue(PlayerSubtitleUtils.isUnknownLanguage("Unknown"))
        assertFalse(PlayerSubtitleUtils.isUnknownLanguage("en"))
    }
}
