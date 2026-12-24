package com.nuvio.tv.ui.screens.player

import androidx.media3.common.MimeTypes
import com.nuvio.tv.ui.screens.player.autosync.SubtitleLanguageMatching
import com.nuvio.tv.ui.util.languageCodeToName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class PlayerSubtitleUtilsMimeTest {

    @Test
    fun mimeTypeFromUrl_detectsCommonExtensions() {
        assertEquals(MimeTypes.APPLICATION_SUBRIP, PlayerSubtitleUtils.mimeTypeFromUrl("https://x/a.srt"))
        assertEquals(MimeTypes.TEXT_VTT, PlayerSubtitleUtils.mimeTypeFromUrl("https://x/a.vtt?token=1"))
        assertEquals(MimeTypes.TEXT_SSA, PlayerSubtitleUtils.mimeTypeFromUrl("https://x/a.ass"))
        assertEquals(MimeTypes.APPLICATION_TTML, PlayerSubtitleUtils.mimeTypeFromUrl("https://x/a.ttml"))
        // Extension-less addon download links default to SRT.
        assertEquals(
            MimeTypes.APPLICATION_SUBRIP,
            PlayerSubtitleUtils.mimeTypeFromUrl("https://opensubtitles.example/download/12345")
        )
    }

    @Test
    fun sniffSubtitleMimeType_detectsWebVttHeader() {
        val body = "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nHi"
        assertEquals(
            MimeTypes.TEXT_VTT,
            PlayerSubtitleUtils.sniffSubtitleMimeType(body, "https://x/download/1")
        )
    }

    @Test
    fun sniffSubtitleMimeType_detectsAssScriptInfo() {
        val body = """
            [Script Info]
            Title: test
            [V4+ Styles]
            Format: Name
            [Events]
            Dialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,Hello
        """.trimIndent()
        assertEquals(
            MimeTypes.TEXT_SSA,
            PlayerSubtitleUtils.sniffSubtitleMimeType(body, "https://x/download/1")
        )
    }

    @Test
    fun sniffSubtitleMimeType_detectsSrtTiming() {
        val body = """
            1
            00:00:01,000 --> 00:00:02,000
            Hello
        """.trimIndent()
        assertEquals(
            MimeTypes.APPLICATION_SUBRIP,
            PlayerSubtitleUtils.sniffSubtitleMimeType(body, "https://x/download/1")
        )
    }

    @Test
    fun sidecarMimeCandidates_putsSniffedFirstAndDedupes() {
        val body = "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nHi"
        val candidates = PlayerSubtitleUtils.sidecarMimeCandidates(body, "https://x/file.srt")
        assertEquals(MimeTypes.TEXT_VTT, candidates.first())
        assertTrue(candidates.contains(MimeTypes.APPLICATION_SUBRIP))
        assertEquals(candidates.size, candidates.distinct().size)
    }

    @Test
    fun mergeOverlappingCues_mergesMultipleUnpositionedCues() {
        val cue1 = androidx.media3.common.text.Cue.Builder().setText(">> (sputtering)").build()
        val cue2 = androidx.media3.common.text.Cue.Builder().setText(">> HEY!").build()
        val merged = PlayerSubtitleUtils.mergeOverlappingCues(listOf(cue1, cue2))
        assertEquals(1, merged.size)
        assertEquals(">> (sputtering)\n>> HEY!", merged[0].text.toString())
    }

    @Test
    fun mergeOverlappingCues_preservesPositionedCues() {
        val cue1 = androidx.media3.common.text.Cue.Builder().setText("TOP").setLine(0.1f, androidx.media3.common.text.Cue.LINE_TYPE_FRACTION).build()
        val cue2 = androidx.media3.common.text.Cue.Builder().setText("BOTTOM").setLine(0.9f, androidx.media3.common.text.Cue.LINE_TYPE_FRACTION).build()
        val result = PlayerSubtitleUtils.mergeOverlappingCues(listOf(cue1, cue2))
        assertEquals(2, result.size)
        assertEquals("TOP", result[0].text.toString())
        assertEquals("BOTTOM", result[1].text.toString())
    }

    @Test
    fun mergeOverlappingCues_singleCue_returnsSame() {
        val list = listOf(androidx.media3.common.text.Cue.Builder().setText("Single").build())
        org.junit.Assert.assertSame(list, PlayerSubtitleUtils.mergeOverlappingCues(list))
    }

    @Test
    fun normalizeLanguageCode_mapsEnglishLanguageNames() {
        assertEquals("tr", PlayerSubtitleUtils.normalizeLanguageCode("TURKISH"))
        assertEquals("no", PlayerSubtitleUtils.normalizeLanguageCode("Norwegian"))
        assertEquals("pl", PlayerSubtitleUtils.normalizeLanguageCode("POLISH"))
        assertEquals("ro", PlayerSubtitleUtils.normalizeLanguageCode("ROMANIAN"))
        assertEquals("th", PlayerSubtitleUtils.normalizeLanguageCode("THAI"))
        assertEquals("vi", PlayerSubtitleUtils.normalizeLanguageCode("VIETNAMESE"))
        assertEquals("sv", PlayerSubtitleUtils.normalizeLanguageCode("swedish"))
        assertEquals("tr", PlayerSubtitleUtils.normalizeLanguageCode("Turkish (Forced)"))
        assertEquals("sr", PlayerSubtitleUtils.normalizeLanguageCode("hbs-srp"))
    }

    @Test
    fun normalizeLanguageCode_mapsOpenSubtitlesSpanishEuToSpanish() {
        assertEquals("es", PlayerSubtitleUtils.normalizeLanguageCode("spn"))
        assertEquals("es", PlayerSubtitleUtils.normalizeLanguageCode("SPN"))
        assertEquals("es", PlayerSubtitleUtils.normalizeLanguageCode("sp"))
        assertEquals("es", PlayerSubtitleUtils.normalizeLanguageCode("esp"))
        assertEquals("es-419", PlayerSubtitleUtils.normalizeLanguageCode("spl"))
        assertTrue(PlayerSubtitleUtils.matchesLanguageCode("spn", "es"))
        assertTrue(PlayerSubtitleUtils.matchesLanguageCode("SPN", "es"))
    }

    @Test
    fun mozambicanPortugueseHasRegionalLabelInPortugueseGroup() {
        val expected = Locale.forLanguageTag("pt-MZ").getDisplayName(Locale.getDefault())
            .replaceFirstChar { it.uppercase() }
        for (code in listOf("pom", "POM", "pt-MZ", "pt_MZ", "Portuguese (MZ)", "Portuguese (Mozambique)")) {
            val normalized = PlayerSubtitleUtils.normalizeLanguageCode(code)
            assertEquals("pt-mz", normalized)
            assertEquals(expected, languageCodeToName(normalized))
            assertTrue(PlayerSubtitleUtils.matchesLanguageCode(code, "pt"))
            assertFalse(PlayerSubtitleUtils.matchesLanguageCode(code, "pt-br"))
            assertTrue(SubtitleLanguageMatching.matchesLanguageCode(code, "por"))
            assertFalse(SubtitleLanguageMatching.matchesLanguageCode(code, "pob"))
        }
        assertEquals(expected, languageCodeToName("pom"))
        assertEquals("pt-br", PlayerSubtitleUtils.normalizeLanguageCode("pob"))
        assertFalse(PlayerSubtitleUtils.matchesLanguageCode("pob", "pt"))
        assertFalse(PlayerSubtitleUtils.matchesLanguageCode("pob", "pom"))
    }

    @Test
    fun normalizeLanguageCode_mapsMontenegrinToSerbianMontenegro() {
        assertEquals("sr-me", PlayerSubtitleUtils.normalizeLanguageCode("mne"))
        assertEquals("sr-me", PlayerSubtitleUtils.normalizeLanguageCode("ME"))
        assertEquals("sr-me", PlayerSubtitleUtils.normalizeLanguageCode("cnr"))
        assertEquals("sr-me", PlayerSubtitleUtils.normalizeLanguageCode("Montenegrin"))
        assertTrue(PlayerSubtitleUtils.matchesLanguageCode("mne", "sr"))
        assertTrue(PlayerSubtitleUtils.matchesLanguageCode("mne", "sr-me"))
    }

    @Test
    fun normalizeLanguageCode_mapsCantoneseUnderChinese() {
        assertEquals("zh-ca", PlayerSubtitleUtils.normalizeLanguageCode("zhc"))
        assertEquals("zh-ca", PlayerSubtitleUtils.normalizeLanguageCode("ZHC"))
        assertEquals("zh-ca", PlayerSubtitleUtils.normalizeLanguageCode("zc"))
        assertEquals("zh-ca", PlayerSubtitleUtils.normalizeLanguageCode("yue"))
        assertEquals("zh-ca", PlayerSubtitleUtils.normalizeLanguageCode("zh-ca"))
        assertEquals("zh-ca", PlayerSubtitleUtils.normalizeLanguageCode("Cantonese"))
        assertEquals("zh-ca", PlayerSubtitleUtils.normalizeLanguageCode("Chinese (Cantonese)"))
        assertTrue(PlayerSubtitleUtils.matchesLanguageCode("zhc", "zh"))
        assertTrue(PlayerSubtitleUtils.matchesLanguageCode("zhc", "zh-ca"))
        val chinese = Locale.forLanguageTag("zh").getDisplayLanguage(Locale.getDefault())
        val cantonese = Locale.forLanguageTag("yue").getDisplayLanguage(Locale.getDefault())
        val label = languageCodeToName("zh-ca")
        assertEquals("$chinese ($cantonese)", label)
        assertEquals(label, languageCodeToName("zhc"))
        assertFalse(label.contains("Canada", ignoreCase = true))
    }
}
