package com.nuvio.tv.ui.screens.search.tmdb

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.TmdbDiscoverFilters
import com.nuvio.tv.domain.model.TmdbDiscoverSort
import com.nuvio.tv.domain.model.TmdbDiscoverTab
import com.nuvio.tv.domain.model.TmdbIncludeMode
import com.nuvio.tv.domain.model.TmdbReleaseType
import com.nuvio.tv.domain.model.TmdbShowStatus
import com.nuvio.tv.domain.model.TmdbShowType
import java.text.NumberFormat
import java.util.Locale

@Composable
internal fun TmdbDiscoverTab.label(): String = stringResource(
    when (this) {
        TmdbDiscoverTab.MOVIES -> R.string.tmdb_discover_tab_movies
        TmdbDiscoverTab.SHOWS -> R.string.tmdb_discover_tab_shows
        TmdbDiscoverTab.ANIME -> R.string.tmdb_discover_tab_anime
    }
)

@Composable
internal fun TmdbDiscoverSort.label(): String = stringResource(
    when (this) {
        TmdbDiscoverSort.POPULAR -> R.string.tmdb_discover_sort_popular
        TmdbDiscoverSort.TOP_RATED -> R.string.tmdb_discover_sort_top_rated
        TmdbDiscoverSort.MOST_VOTED -> R.string.tmdb_discover_sort_most_voted
        TmdbDiscoverSort.NEWEST -> R.string.tmdb_discover_sort_newest
        TmdbDiscoverSort.OLDEST -> R.string.tmdb_discover_sort_oldest
    }
)

@Composable
internal fun TmdbShowStatus.label(): String = stringResource(
    when (this) {
        TmdbShowStatus.RETURNING -> R.string.tmdb_discover_status_returning
        TmdbShowStatus.PLANNED -> R.string.tmdb_discover_status_planned
        TmdbShowStatus.IN_PRODUCTION -> R.string.tmdb_discover_status_in_production
        TmdbShowStatus.ENDED -> R.string.tmdb_discover_status_ended
        TmdbShowStatus.CANCELED -> R.string.tmdb_discover_status_canceled
        TmdbShowStatus.PILOT -> R.string.tmdb_discover_status_pilot
    }
)

@Composable
internal fun TmdbShowType.label(): String = stringResource(
    when (this) {
        TmdbShowType.DOCUMENTARY -> R.string.tmdb_discover_type_documentary
        TmdbShowType.NEWS -> R.string.tmdb_discover_type_news
        TmdbShowType.MINISERIES -> R.string.tmdb_discover_type_miniseries
        TmdbShowType.REALITY -> R.string.tmdb_discover_type_reality
        TmdbShowType.SCRIPTED -> R.string.tmdb_discover_type_scripted
        TmdbShowType.TALK_SHOW -> R.string.tmdb_discover_type_talk_show
        TmdbShowType.VIDEO -> R.string.tmdb_discover_type_video
    }
)

@Composable
internal fun TmdbReleaseType.label(): String = stringResource(
    when (this) {
        TmdbReleaseType.PREMIERE -> R.string.tmdb_discover_release_premiere
        TmdbReleaseType.THEATRICAL_LIMITED -> R.string.tmdb_discover_release_limited
        TmdbReleaseType.THEATRICAL -> R.string.tmdb_discover_release_theatrical
        TmdbReleaseType.DIGITAL -> R.string.tmdb_discover_release_digital
        TmdbReleaseType.PHYSICAL -> R.string.tmdb_discover_release_physical
        TmdbReleaseType.TV -> R.string.tmdb_discover_release_tv
    }
)

internal fun languageLabel(code: String): String {
    // TMDB's "cn" is Cantonese (ISO "yue") and "sh" is Serbo-Croatian, which has no ISO 639-1 code any more.
    val tag = when (code) {
        "cn" -> "yue"
        else -> code
    }
    val name = Locale.forLanguageTag(tag).getDisplayLanguage(Locale.getDefault())
    return when {
        name.isNotBlank() && !name.equals(tag, ignoreCase = true) -> name.replaceFirstChar { it.titlecase(Locale.getDefault()) }
        code == "sh" -> "Serbo-Croatian"
        else -> code.uppercase(Locale.ROOT)
    }
}

internal fun countryLabel(code: String): String {
    val name = Locale.Builder().setRegion(code).build().getDisplayCountry(Locale.getDefault())
    return name.takeIf { it.isNotBlank() && it != code } ?: FormerCountryNames[code] ?: code
}

/** Countries TMDB still lists that the system no longer names. */
private val FormerCountryNames = mapOf(
    "AN" to "Netherlands Antilles",
    "BU" to "Burma",
    "CS" to "Serbia and Montenegro",
    "SU" to "Soviet Union",
    "TP" to "East Timor",
    "XC" to "Czechoslovakia",
    "XG" to "East Germany",
    "XI" to "Northern Ireland",
    "XK" to "Kosovo",
    "YU" to "Yugoslavia",
    "ZR" to "Zaire"
)

internal fun formatCount(value: Int): String = NumberFormat.getIntegerInstance().format(value)

internal fun formatRating(tenths: Int): String = String.format(Locale.getDefault(), "%.1f", tenths / 10f)

@Composable
internal fun ratingValueText(tenths: Int): String =
    if (tenths <= 0) stringResource(R.string.tmdb_discover_any)
    else stringResource(R.string.tmdb_discover_rating_value, formatRating(tenths))

@Composable
internal fun votesText(votes: Int): String =
    if (votes <= 0) stringResource(R.string.tmdb_discover_any)
    else stringResource(R.string.tmdb_discover_rating_value, formatCount(votes))

@Composable
internal fun runtimeRangeText(min: Int?, max: Int?): String {
    val any = stringResource(R.string.tmdb_discover_any)
    return when {
        min == null && max == null -> any
        min != null && max != null -> stringResource(R.string.tmdb_discover_runtime_range, min, max)
        min != null -> stringResource(R.string.tmdb_discover_runtime_at_least, min)
        else -> stringResource(R.string.tmdb_discover_runtime_at_most, max ?: 0)
    }
}

@Composable
internal fun yearRangeText(from: Int?, to: Int?): String {
    if (from == null && to == null) return stringResource(R.string.tmdb_discover_any)
    val start = from?.toString() ?: "…"
    val end = to?.toString() ?: stringResource(R.string.tmdb_discover_year_now)
    return stringResource(R.string.tmdb_discover_year_range, start, end)
}

/** Short labels for the read-only pills under the Discover title. */
@Composable
internal fun activeFilterLabels(
    filters: TmdbDiscoverFilters,
    isTv: Boolean,
    genres: List<Pair<Int, String>>
): List<String> {
    val genreNames = genres.toMap()
    val labels = mutableListOf<String>()
    if (filters.minRatingTenths > 0) {
        labels += stringResource(R.string.tmdb_discover_pill_rating, formatRating(filters.minRatingTenths))
    }
    if (filters.minVotes > 0) {
        labels += stringResource(R.string.tmdb_discover_votes_min_value, formatCount(filters.minVotes))
    }
    if (isTv && filters.statuses.isNotEmpty()) {
        labels += filters.statuses.sortedBy { it.tmdbValue }.map { it.label() }.joinToString(", ")
    }
    if (filters.includedGenres.isNotEmpty()) {
        val separator = if (filters.matchAllGenres) " + " else " / "
        labels += filters.includedGenres.mapNotNull { genreNames[it] }.joinToString(separator)
    }
    if (filters.excludedGenres.isNotEmpty()) {
        labels += filters.excludedGenres.mapNotNull { genreNames[it] }.joinToString(", ") { "✕ $it" }
    }
    if (filters.runtimeMin != null || filters.runtimeMax != null) {
        labels += runtimeRangeText(filters.runtimeMin, filters.runtimeMax)
    }
    if (filters.yearFrom != null || filters.yearTo != null) {
        labels += yearRangeText(filters.yearFrom, filters.yearTo)
    }
    if (isTv) {
        filters.airedWithinDays?.let { labels += stringResource(R.string.tmdb_discover_aired_days, it) }
        if (filters.showTypes.isNotEmpty()) labels += filters.showTypes.map { it.label() }.joinToString(", ")
        if (filters.networks.isNotEmpty()) labels += filters.networks.joinToString(", ") { it.name }
    } else {
        if (filters.people.isNotEmpty()) labels += filters.people.joinToString(", ") { it.name.substringBefore(" · ") }
        if (filters.certifications.isNotEmpty()) labels += filters.certifications.joinToString(", ")
        if (filters.releaseTypes.isNotEmpty()) labels += filters.releaseTypes.map { it.label() }.joinToString(", ")
    }
    filters.originalLanguage?.let { labels += languageLabel(it) }
    filters.originCountry?.let { labels += countryLabel(it) }
    if (filters.companies.isNotEmpty()) labels += filters.companies.joinToString(", ") { it.displayLabel() }
    if (filters.keywords.isNotEmpty()) labels += filters.keywords.joinToString(", ") { it.displayLabel() }
    return labels.filter { it.isNotBlank() }
}

internal fun com.nuvio.tv.domain.model.TmdbDiscoverEntity.displayLabel(): String =
    if (mode == TmdbIncludeMode.EXCLUDE) "✕ $name" else name
