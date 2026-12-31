package com.nuvio.tv.ui.screens.player

import android.text.SpannableStringBuilder
import android.text.Spanned
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Tracks
import androidx.media3.common.text.Cue
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import com.nuvio.tv.ui.util.LANGUAGE_OVERRIDES
import com.nuvio.tv.ui.util.resolveLanguageNameAlias

private val UNKNOWN_LANGUAGE_CODES = setOf("", "und", "unk", "unknown")

object PlayerSubtitleUtils {
    private val WHITESPACE = Regex("\\s+")
    private const val NORMALIZED_LANGUAGE_CACHE_LIMIT = 2_000
    private val normalizedLanguageCache = ConcurrentHashMap<String, String>()
    fun normalizeLanguageCode(lang: String): String {
        normalizedLanguageCache[lang]?.let { return it }
        if (normalizedLanguageCache.size >= NORMALIZED_LANGUAGE_CACHE_LIMIT) normalizedLanguageCache.clear()
        return computeNormalizedLanguageCode(lang).also { normalizedLanguageCache[lang] = it }
    }

    private fun computeNormalizedLanguageCode(lang: String): String {
        val code = lang.trim().lowercase()
        if (code.isBlank()) return ""

        val normalizedCode = code.replace('_', '-')
        val tokenized = normalizedCode
            .replace('-', ' ')
            .replace('.', ' ')
            .replace('/', ' ')
            .replace(WHITESPACE, " ")
            .trim()

        fun containsAny(vararg values: String): Boolean = values.any { value ->
            tokenized.contains(value)
        }

        if (containsAny("portuguese", "portugues")) {
            if (containsAny("brazil", "brasil", "brazilian", "brasileiro", "pt br", "ptbr", "pob", "(br)")) {
                return "pt-br"
            }
            if (containsAny("portugal", "european", "europeu", "iberian", "pt pt", "ptpt")) {
                return "pt"
            }
            return "pt"
        }

        if (containsAny("spanish", "espanol", "español", "castellano")) {
            if (containsAny("latin", "latino", "latinoamerica", "latinoamericano", "lat am", "latam", "es 419", "es419", "la", "(419)")) {
                return "es-419"
            }
            return "es"
        }

        if (containsAny("bahasa indonesia", "indonesian", "indonesia")) {
            return "id"
        }
        if (containsAny("bahasa malaysia", "bahasa melayu", "malaysian")) {
            return "ms"
        }

        if (containsAny("hbs")) {
            stripPrefixAndNormalizeLanguageCode(tokenized, "hbs")?.let { return it }
        }

        resolveLanguageNameAlias(tokenized)?.let { return it }

        // LANGUAGE_OVERRIDES uses pt-BR (mixed case) — normalize to lowercase for consistency
        return LANGUAGE_OVERRIDES[code]?.lowercase()
            ?: LANGUAGE_OVERRIDES[normalizedCode]?.lowercase()
            ?: normalizedCode
    }

    private fun stripPrefixAndNormalizeLanguageCode(language: String, prefix: String): String? {
        val stripped = language.replace(prefix,"").trim()
        return LANGUAGE_OVERRIDES[stripped]?.lowercase()
    }

    // "FRC"/"FORC" only count as whole words; "forcé" is covered because é ends the word.
    private val forcedNamePattern =
        Regex("""forced|forzat|forzad|forçad|erzwungen|(?:^|[^a-z0-9])(?:frc|forc)(?:[^a-z0-9]|$)""")

    fun nameIndicatesForced(name: String): Boolean =
        forcedNamePattern.containsMatchIn(name.lowercase(Locale.ROOT))

    /** Only [label] is checked for abbreviations: "frc" is also the Cajun French language code. */
    fun isForcedTrack(label: String?, language: String?, trackId: String?, hasForcedFlag: Boolean): Boolean =
        hasForcedFlag ||
            listOfNotNull(label, language, trackId).any {
                it.contains("forced", ignoreCase = true) ||
                    (it.contains("songs", ignoreCase = true) && it.contains("sign", ignoreCase = true))
            } ||
            (label != null && nameIndicatesForced(label))

    fun isUnknownLanguage(language: String?): Boolean {
        if (language.isNullOrBlank()) return true
        return normalizeLanguageCode(language) in UNKNOWN_LANGUAGE_CODES
    }

    fun matchesLanguageCode(language: String?, target: String): Boolean {
        if (language.isNullOrBlank()) return false
        val normalizedLanguage = normalizeLanguageCode(language)
        val normalizedTarget = normalizeLanguageCode(target)
        if (matchesNormalizedLanguage(normalizedLanguage, normalizedTarget)) {
            return true
        }

        val subtags = language.trim().lowercase()
            .replace('_', '-')
            .split('-', '.', '/', ' ')
            .map { it.trim() }
            .filter { it.isNotBlank() }
        if (subtags.size <= 1) {
            return false
        }
        for (subtag in subtags.drop(1)) {
            if (subtag.length != 3) continue
            val normalizedSubtag = normalizeLanguageCode(subtag)
            if (matchesNormalizedLanguage(normalizedSubtag, normalizedTarget)) {
                return true
            }
        }
        return false
    }

    private fun matchesNormalizedLanguage(
        normalizedLanguage: String,
        normalizedTarget: String
    ): Boolean {
        // Exact regional targets: "pt" should not match "pt-br", "es" should not match "es-419"
        if (normalizedTarget == "pt") {
            return normalizedLanguage == "pt"
        }
        if (normalizedTarget == "es") {
            return normalizedLanguage == "es"
        }
        return normalizedLanguage == normalizedTarget ||
            normalizedLanguage.startsWith("$normalizedTarget-") ||
            normalizedLanguage.startsWith("${normalizedTarget}_")
    }

    /**
     * Detects the regional variant of an embedded subtitle track by inspecting
     * its name, language, and trackId fields. Returns a normalized language key
     * that preserves the accent (e.g. "pt-br", "es-419") when detectable,
     * or falls back to the base language code.
     */
    fun detectTrackLanguageVariant(language: String?, name: String?, trackId: String?): String {
        val baseLang = normalizeLanguageCode(language ?: "")
        val haystack = listOfNotNull(name, language, trackId)
            .joinToString(" ")
            .lowercase()

        // Portuguese: detect Brazilian vs European from tags
        if (baseLang == "pt" || baseLang == "por") {
            val hasBrazilian = BRAZILIAN_TAGS.any { haystack.contains(it) }
            val hasEuropean = EUROPEAN_PT_TAGS.any { haystack.contains(it) }
            if (hasBrazilian && !hasEuropean) return "pt-br"
            if (hasEuropean && !hasBrazilian) return "pt"
            return baseLang
        }

        // Spanish: detect Latin American from tags
        if (baseLang == "es" || baseLang == "spa") {
            val hasLatino = LATINO_TAGS.any { haystack.contains(it) }
            val hasCastilian = CASTILIAN_TAGS.any { haystack.contains(it) }
            if (hasLatino && !hasCastilian) return "es-419"
            if (hasCastilian && !hasLatino) return "es"
            return baseLang
        }

        if (baseLang == "ms" || baseLang == "msa" || baseLang == "may") {
            val hasIndonesian = INDONESIAN_TAGS.any { haystack.contains(it) }
            if (hasIndonesian) return "id"
            return baseLang
        }

        return baseLang
    }

    internal val BRAZILIAN_TAGS = listOf(
        "pt-br", "pt_br", "pob", "brazilian", "brazil", "brasil", "brasileiro", " br", "(br)"
    )
    internal val EUROPEAN_PT_TAGS = listOf(
        "pt-pt", "pt_pt", "iberian", "european", "portugal", "europeu", " eu", "(eu)"
    )
    internal val LATINO_TAGS = listOf(
        "es-419", "es_419", "es-la", "es-lat", "latino", "latinoamerica",
        "latinoamericano", "latam", "lat am", "latin america"
    )
    internal val CASTILIAN_TAGS = listOf(
        "es-es", "es_es", "castilian", "castellano", "spain", "españa", "espana", "iberian"
    )
    internal val INDONESIAN_TAGS = listOf(
        "indonesia", "indonesian", "bahasa indonesia"
    )

    fun mimeTypeFromUrl(url: String): String {
        val normalizedPath = url
            .substringBefore('#')
            .substringBefore('?')
            .trimEnd('/')
            .lowercase()

        return when {
            normalizedPath.endsWith(".srt") -> MimeTypes.APPLICATION_SUBRIP
            normalizedPath.endsWith(".vtt") || normalizedPath.endsWith(".webvtt") -> MimeTypes.TEXT_VTT
            normalizedPath.endsWith(".ass") || normalizedPath.endsWith(".ssa") -> MimeTypes.TEXT_SSA
            normalizedPath.endsWith(".ttml") || normalizedPath.endsWith(".dfxp") -> MimeTypes.APPLICATION_TTML
            else -> MimeTypes.APPLICATION_SUBRIP
        }
    }

    /**
     * Sniffs subtitle format from body content, falling back to [mimeTypeFromUrl] when ambiguous.
     * Addon URLs often omit extensions (`/download/12345`), so URL-only mime is frequently wrong.
     */
    fun sniffSubtitleMimeType(rawText: String, sourceUrl: String = ""): String {
        val text = rawText.replace("\uFEFF", "").trimStart()
        if (text.isEmpty()) return mimeTypeFromUrl(sourceUrl)

        if (text.startsWith("WEBVTT", ignoreCase = true)) {
            return MimeTypes.TEXT_VTT
        }

        val head = text.take(4_000)
        if (
            head.startsWith("[Script Info]", ignoreCase = true) ||
            head.contains("[V4+ Styles]", ignoreCase = true) ||
            head.contains("[V4 Styles]", ignoreCase = true) ||
            Regex("""(?im)^\s*Dialogue:""").containsMatchIn(head)
        ) {
            return MimeTypes.TEXT_SSA
        }

        val lowerHead = head.lowercase()
        if (
            (lowerHead.startsWith("<?xml") || lowerHead.contains("<tt ")) &&
            (lowerHead.contains("ttml") || lowerHead.contains(":tt") || lowerHead.contains("<tt "))
        ) {
            return MimeTypes.APPLICATION_TTML
        }

        // SRT: optional index line + HH:MM:SS,mmm --> HH:MM:SS,mmm
        if (
            Regex(
                """(?m)^\d+\s*\r?\n\d{1,2}:\d{2}:\d{2}[,.]\d{1,3}\s*-->\s*\d{1,2}:\d{2}:\d{2}[,.]\d{1,3}"""
            ).containsMatchIn(text.take(800)) ||
            Regex(
                """(?m)^\d{1,2}:\d{2}:\d{2}[,.]\d{1,3}\s*-->\s*\d{1,2}:\d{2}:\d{2}[,.]\d{1,3}"""
            ).containsMatchIn(text.take(400))
        ) {
            return MimeTypes.APPLICATION_SUBRIP
        }

        return mimeTypeFromUrl(sourceUrl)
    }

    /**
     * Ordered mime candidates for robust sidecar parsing: sniffed content first, then URL hint,
     * then common text formats.
     */
    fun sidecarMimeCandidates(rawText: String, sourceUrl: String): List<String> {
        val sniffed = sniffSubtitleMimeType(rawText, sourceUrl)
        val fromUrl = mimeTypeFromUrl(sourceUrl)
        return linkedSetOf(
            sniffed,
            fromUrl,
            MimeTypes.APPLICATION_SUBRIP,
            MimeTypes.TEXT_VTT,
            MimeTypes.TEXT_SSA,
            MimeTypes.APPLICATION_TTML
        ).toList()
    }

    /**
     * Merges simultaneously active unpositioned text cues into a single multi-line cue
     * to prevent Media3 SubtitlePainter from drawing colliding lines on top of each other.
     */
    fun mergeOverlappingCues(cues: List<Cue>): List<Cue> {
        if (cues.size <= 1) return cues
        val unpositioned = cues.filter { it.bitmap == null && it.line == Cue.DIMEN_UNSET }
        if (unpositioned.size <= 1) return cues
        if (unpositioned.size < cues.size) {
            val positioned = cues.filterNot { it.bitmap == null && it.line == Cue.DIMEN_UNSET }
            return positioned + mergeOverlappingCues(unpositioned)
        }
        val validTexts = cues.mapNotNull { it.text }.filter { it.isNotBlank() }
        if (validTexts.isEmpty()) return emptyList()

        val hasSpanned = validTexts.any { it is Spanned }
        val mergedText: CharSequence = if (hasSpanned) {
            val builder = SpannableStringBuilder()
            for (i in validTexts.indices) {
                if (i > 0) builder.append('\n')
                builder.append(validTexts[i])
            }
            builder
        } else {
            validTexts.distinct().joinToString("\n")
        }
        val first = cues[0]
        val sharesPosition = cues.all { it.position == first.position && it.positionAnchor == first.positionAnchor }
        val base = when {
            sharesPosition -> first
            else -> cues.firstOrNull { it.position == Cue.DIMEN_UNSET }
                ?: first.buildUpon()
                    .setPosition(Cue.DIMEN_UNSET)
                    .setPositionAnchor(Cue.TYPE_UNSET)
                    .setTextAlignment(null)
                    .build()
        }
        return listOf(base.buildUpon().setText(mergedText).build())
    }

    fun normalizeBottomCuePosition(cue: Cue): Cue {
        if (cue.bitmap != null || cue.verticalType != Cue.TYPE_UNSET || cue.line == Cue.DIMEN_UNSET) {
            return cue
        }
        val placedAwayFromBottom = when (cue.lineType) {
            Cue.LINE_TYPE_FRACTION -> cue.line < BOTTOM_CUE_LINE_FRACTION
            Cue.LINE_TYPE_NUMBER -> cue.line >= 0f
            else -> false
        }
        if (placedAwayFromBottom) return cue
        return cue.buildUpon()
            .setLine(Cue.DIMEN_UNSET, Cue.TYPE_UNSET)
            .setLineAnchor(Cue.TYPE_UNSET)
            .build()
    }

    fun isAssOrSsaSelected(
        tracks: Tracks?,
        sidecarKey: String?,
        hasExternalLibassTrack: Boolean = false
    ): Boolean {
        if (hasExternalLibassTrack) return true
        val selectedAss = tracks?.groups.orEmpty()
            .filter { it.type == C.TRACK_TYPE_TEXT }
            .any { group ->
                (0 until group.length).any { index ->
                    group.isTrackSelected(index) && group.getTrackFormat(index).isAssOrSsa()
                }
            }
        return selectedAss || sidecarKey?.let {
            it.contains(".ass", ignoreCase = true) || it.contains(".ssa", ignoreCase = true)
        } == true
    }

    private fun Format.isAssOrSsa(): Boolean =
        sampleMimeType == MimeTypes.TEXT_SSA || codecs
            ?.split(',')
            ?.map { it.trim().lowercase(Locale.US) }
            ?.any { codec ->
                codec == MimeTypes.TEXT_SSA || codec == "s_text/ass" || codec == "s_text/ssa" || codec.endsWith("/x-ssa")
            } == true

    private const val BOTTOM_CUE_LINE_FRACTION = 0.6f
}
