package com.nuvio.tv.ui.screens.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Tune
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchEngineTest {

    private fun entry(
        key: String,
        title: String,
        visibleSubtitle: String = "",
        hiddenDescription: String = "",
        technicalAliases: String = "",
        categoryLabel: String = "Settings",
        sectionLabel: String = "",
        isQuickSuggestion: Boolean = false
    ): SettingsSearchEntry = SettingsSearchEntry(
        key = key,
        title = title,
        visibleSubtitle = visibleSubtitle,
        hiddenDescription = hiddenDescription,
        technicalAliases = technicalAliases,
        categoryLabel = categoryLabel,
        sectionLabel = sectionLabel,
        icon = Icons.Default.Tune,
        target = SettingsSearchTarget.CategoryItem(
            category = SettingsCategory.PLAYBACK,
            targetKey = key
        ),
        isQuickSuggestion = isQuickSuggestion
    )

    @Test
    fun `normalizeForSearch folds accents and collapses separators while preserving decimals`() {
        assertEquals("configuracao avancada", normalizeForSearch("Configuração Avançada"))
        assertEquals("audio 5.1 7.1 e ac 3", normalizeForSearch("Áudio 5.1 / 7.1 (E-AC-3)"))
        assertEquals("dv7 para dv8.1 a 23.976 fps", normalizeForSearch("DV7 para DV8.1 a 23.976 fps."))
        assertEquals("auto frame rate", normalizeForSearch("Auto-Frame-Rate"))
        assertEquals("", normalizeForSearch("   ---   "))
    }

    @Test
    fun `compactForSearch removes spaces and punctuation`() {
        assertEquals("autosync", compactForSearch(normalizeForSearch("Auto-Sync")))
        assertEquals("51ch", compactForSearch(normalizeForSearch("5.1ch")))
        assertEquals("", compactForSearch(""))
    }

    @Test
    fun `searchSettings returns empty list for blank or punctuation only queries`() {
        val entries = listOf(entry(key = "a", title = "Frame Rate"))
        assertTrue(searchSettings("", entries).isEmpty())
        assertTrue(searchSettings("   ", entries).isEmpty())
        assertTrue(searchSettings("...---", entries).isEmpty())
    }

    @Test
    fun `searchSettings requires all query terms across entry fields`() {
        val bluetoothSync = entry(
            key = "remember_delay",
            title = "Remember Audio Delay per Device",
            visibleSubtitle = "Save audio offset separately for each output",
            hiddenDescription = "Compensates lip sync lag on Bluetooth headphones or soundbars",
            technicalAliases = "bluetooth lip sync audio offset ms",
            categoryLabel = "Playback",
            sectionLabel = "Audio"
        )
        val unrelated = entry(
            key = "night_mode",
            title = "Night Mode",
            visibleSubtitle = "Reduce loud sound effects",
            categoryLabel = "Playback",
            sectionLabel = "Audio"
        )
        val entries = listOf(unrelated, bluetoothSync)

        val matched = searchSettings("bluetooth audio", entries)
        assertEquals(listOf("remember_delay"), matched.map { it.key })

        assertTrue(searchSettings("bluetooth video", entries).isEmpty())
    }

    @Test
    fun `searchSettings matches decimals and hyphenated terms via compact fallback`() {
        val surround = entry(
            key = "channels",
            title = "Audio Channels",
            technicalAliases = "5.1 7.1 E-AC-3 surround speakers"
        )
        val autoSync = entry(
            key = "autosync",
            title = "Auto-Sync Subtitles"
        )
        val dv7 = entry(
            key = "dv7",
            title = "Dolby Vision Profile 7",
            technicalAliases = "dv7 dv8.1 libdovi"
        )
        val entries = listOf(surround, autoSync, dv7)

        assertEquals(listOf("channels"), searchSettings("5.1", entries).map { it.key })
        assertEquals(listOf("channels"), searchSettings("eac3", entries).map { it.key })
        assertEquals(listOf("autosync"), searchSettings("autosync", entries).map { it.key })
        assertEquals(listOf("dv7"), searchSettings("8.1", entries).map { it.key })
    }

    @Test
    fun `searchSettings ranks title matches above breadcrumb subtitle and hidden descriptions`() {
        val hiddenMatch = entry(
            key = "hidden",
            title = "Video Mode",
            hiddenDescription = "Adjusts color theme contrast for displays"
        )
        val subtitleMatch = entry(
            key = "subtitle",
            title = "Palette Style",
            visibleSubtitle = "Select your color theme accent"
        )
        val breadcrumbMatch = entry(
            key = "breadcrumb",
            title = "Night Backdrop",
            categoryLabel = "Appearance",
            sectionLabel = "Color Theme"
        )
        val titleContainsMatch = entry(
            key = "title_contains",
            title = "Custom Color Theme Accent"
        )
        val titlePrefixMatch = entry(
            key = "title_prefix",
            title = "Color Theme Picker"
        )
        val titleExactMatch = entry(
            key = "title_exact",
            title = "Color Theme"
        )

        val entries = listOf(
            hiddenMatch,
            subtitleMatch,
            breadcrumbMatch,
            titleContainsMatch,
            titlePrefixMatch,
            titleExactMatch
        )

        val orderedKeys = searchSettings("color theme", entries).map { it.key }
        assertEquals(
            listOf(
                "title_exact",
                "title_prefix",
                "title_contains",
                "breadcrumb",
                "subtitle",
                "hidden"
            ),
            orderedKeys
        )
    }

    @Test
    fun `searchSettings preserves catalog order on ties`() {
        val first = entry(key = "first", title = "Buffer Size", visibleSubtitle = "Same priority")
        val second = entry(key = "second", title = "Buffer Mode", visibleSubtitle = "Same priority")
        val ordered = searchSettings("buffer", listOf(first, second))
        assertEquals(listOf("first", "second"), ordered.map { it.key })
    }

    @Test
    fun `quickSuggestionEntries returns only marked entries in original order`() {
        val q1 = entry(key = "q1", title = "One", isQuickSuggestion = true)
        val normal = entry(key = "n", title = "Two", isQuickSuggestion = false)
        val q2 = entry(key = "q2", title = "Three", isQuickSuggestion = true)

        val result = quickSuggestionEntries(listOf(q1, normal, q2))
        assertEquals(listOf("q1", "q2"), result.map { it.key })
        assertTrue(result.all { it.isQuickSuggestion })
        assertFalse(result.any { it.key == "n" })
    }

    @Test
    fun `recentSettingsEntries preserves recency order and filters hidden keys`() {
        val alpha = entry(key = "alpha", title = "Alpha")
        val beta = entry(key = "beta", title = "Beta")
        val gamma = entry(key = "gamma", title = "Gamma")

        val resolved = recentSettingsEntries(
            recentKeys = listOf("gamma", "hidden_key", "alpha"),
            entries = listOf(alpha, beta, gamma)
        )
        assertEquals(listOf("gamma", "alpha"), resolved.map { it.key })

        assertTrue(recentSettingsEntries(emptyList(), listOf(alpha)).isEmpty())
        assertTrue(recentSettingsEntries(listOf("alpha"), emptyList()).isEmpty())
    }
}
