package com.nuvio.tv.ui.screens.settings

import java.text.Normalizer
import java.util.Locale

private val DIACRITICS_MARKS = Regex("\\p{Mn}+")
private val SEARCH_SEPARATORS = Regex("""(?<!\d)\.(?!\d)|[-/_,:;()'"•·›→–—+]+""")
private val WHITESPACE_RUN = Regex("""\s+""")

/**
 * Normalizes text for accent-insensitive, punctuation-tolerant settings search while
 * preserving decimal numbers such as `5.1`, `8.1`, and `23.976`.
 */
internal fun normalizeForSearch(text: String): String {
    if (text.isBlank()) return ""
    val decomposed = Normalizer.normalize(text, Normalizer.Form.NFD)
    val withoutMarks = DIACRITICS_MARKS.replace(decomposed, "")
    val lower = withoutMarks.lowercase(Locale.ROOT)
    val separated = SEARCH_SEPARATORS.replace(lower, " ")
    return WHITESPACE_RUN.replace(separated, " ").trim()
}

internal fun compactForSearch(normalized: String): String {
    if (normalized.isEmpty()) return ""
    return buildString(normalized.length) {
        for (ch in normalized) {
            if (ch.isLetterOrDigit()) append(ch)
        }
    }
}

/**
 * Filters and ranks [entries] for [query]. Every whitespace-separated term must match at least
 * one searchable field; results are ordered by match quality (title > breadcrumb > visible
 * subtitle > hidden description & aliases), preserving catalog order on ties.
 */
internal fun searchSettings(
    query: String,
    entries: List<SettingsSearchEntry>
): List<SettingsSearchEntry> {
    val normalizedQuery = normalizeForSearch(query)
    if (normalizedQuery.isBlank()) return emptyList()

    val terms = normalizedQuery.split(' ').filter { it.isNotBlank() }
    if (terms.isEmpty()) return emptyList()

    val compactTerms = terms.map { term ->
        if (term.length >= 4) compactForSearch(term) else ""
    }

    val scored = ArrayList<ScoredSettingsEntry>()
    entries.forEachIndexed { index, entry ->
        val score = scoreEntry(
            normalizedQuery = normalizedQuery,
            terms = terms,
            compactTerms = compactTerms,
            entry = entry
        )
        if (score > 0) {
            scored += ScoredSettingsEntry(entry = entry, score = score, index = index)
        }
    }

    scored.sortWith(
        compareByDescending<ScoredSettingsEntry> { it.score }
            .thenBy { it.index }
    )
    return scored.map { it.entry }
}

internal fun quickSuggestionEntries(entries: List<SettingsSearchEntry>): List<SettingsSearchEntry> =
    entries.filter { it.isQuickSuggestion }

internal fun recentSettingsEntries(
    recentKeys: List<String>,
    entries: List<SettingsSearchEntry>
): List<SettingsSearchEntry> {
    if (recentKeys.isEmpty() || entries.isEmpty()) return emptyList()
    val entriesByKey = entries.associateBy { it.key }
    return recentKeys.mapNotNull { key -> entriesByKey[key] }
}

private data class ScoredSettingsEntry(
    val entry: SettingsSearchEntry,
    val score: Int,
    val index: Int
)

private fun scoreEntry(
    normalizedQuery: String,
    terms: List<String>,
    compactTerms: List<String>,
    entry: SettingsSearchEntry
): Int {
    var totalScore = 0

    for (i in terms.indices) {
        val term = terms[i]
        val compactTerm = compactTerms[i]
        val termScore = scoreTermInEntry(term = term, compactTerm = compactTerm, entry = entry)
        if (termScore == 0) return 0
        totalScore += termScore
    }

    totalScore += when {
        entry.normalizedTitle == normalizedQuery -> 1200
        entry.normalizedTitle.startsWith(normalizedQuery) -> 700
        entry.normalizedTitle.contains(normalizedQuery) -> 350
        else -> 0
    }

    if (entry.normalizedBreadcrumb.contains(normalizedQuery)) {
        totalScore += 150
    }
    if (entry.normalizedVisibleSubtitle.contains(normalizedQuery)) {
        totalScore += 90
    }
    if (entry.normalizedHiddenText.contains(normalizedQuery)) {
        totalScore += 50
    }

    return totalScore
}

private fun scoreTermInEntry(
    term: String,
    compactTerm: String,
    entry: SettingsSearchEntry
): Int {
    val titleScore = scoreTermInField(
        term = term,
        text = entry.normalizedTitle,
        tokens = entry.titleTokens,
        exactTokenScore = 140,
        prefixTokenScore = 110,
        substringScore = 80
    )
    if (titleScore > 0) return titleScore

    val breadcrumbScore = scoreTermInField(
        term = term,
        text = entry.normalizedBreadcrumb,
        tokens = entry.breadcrumbTokens,
        exactTokenScore = 65,
        prefixTokenScore = 50,
        substringScore = 38
    )
    if (breadcrumbScore > 0) return breadcrumbScore

    val subtitleScore = scoreTermInField(
        term = term,
        text = entry.normalizedVisibleSubtitle,
        tokens = entry.subtitleTokens,
        exactTokenScore = 36,
        prefixTokenScore = 28,
        substringScore = 20
    )
    if (subtitleScore > 0) return subtitleScore

    val hiddenScore = scoreTermInField(
        term = term,
        text = entry.normalizedHiddenText,
        tokens = entry.hiddenTokens,
        exactTokenScore = 18,
        prefixTokenScore = 14,
        substringScore = 9
    )
    if (hiddenScore > 0) return hiddenScore

    if (compactTerm.isNotEmpty() && entry.normalizedCompact.contains(compactTerm)) {
        return 5
    }

    return 0
}

private fun scoreTermInField(
    term: String,
    text: String,
    tokens: List<String>,
    exactTokenScore: Int,
    prefixTokenScore: Int,
    substringScore: Int
): Int {
    if (text.isEmpty()) return 0
    var best = 0
    for (token in tokens) {
        if (token == term) return exactTokenScore
        if (token.startsWith(term) && prefixTokenScore > best) {
            best = prefixTokenScore
        }
    }
    if (best > 0) return best
    return if (text.contains(term)) substringScore else 0
}
