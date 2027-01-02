package com.nuvio.tv.domain.model

import androidx.compose.runtime.Immutable

/** Top-level tabs of the TMDB Discover mode. Anime is TV or movies limited to Japanese animation. */
enum class TmdbDiscoverTab {
    MOVIES,
    SHOWS,
    ANIME
}

enum class TmdbDiscoverSort {
    POPULAR,
    TOP_RATED,
    MOST_VOTED,
    NEWEST,
    OLDEST
}

/** TMDB `with_status` values (TV only). */
enum class TmdbShowStatus(val tmdbValue: Int) {
    RETURNING(0),
    PLANNED(1),
    IN_PRODUCTION(2),
    ENDED(3),
    CANCELED(4),
    PILOT(5)
}

/** TMDB `with_type` values (TV only). */
enum class TmdbShowType(val tmdbValue: Int) {
    DOCUMENTARY(0),
    NEWS(1),
    MINISERIES(2),
    REALITY(3),
    SCRIPTED(4),
    TALK_SHOW(5),
    VIDEO(6)
}

/** TMDB `with_release_type` values (movies only). */
enum class TmdbReleaseType(val tmdbValue: Int) {
    PREMIERE(1),
    THEATRICAL_LIMITED(2),
    THEATRICAL(3),
    DIGITAL(4),
    PHYSICAL(5),
    TV(6)
}

enum class TmdbIncludeMode {
    INCLUDE,
    EXCLUDE
}

/** A named TMDB entity picked by the user (company, network, person or keyword). */
@Immutable
data class TmdbDiscoverEntity(
    val id: Int,
    val name: String,
    val mode: TmdbIncludeMode = TmdbIncludeMode.INCLUDE,
    /** TMDB image path, such as a person's profile photo; null when there is none. */
    val imagePath: String? = null
)

/**
 * Everything the TMDB Discover filter panel can set. One instance is kept per tab, so a genre id that
 * only exists for movies never leaks into a TV request.
 */
@Immutable
data class TmdbDiscoverFilters(
    val sort: TmdbDiscoverSort = TmdbDiscoverSort.POPULAR,
    /** Anime tab only: browse anime films instead of series. */
    val animeMovies: Boolean = false,
    /** Minimum TMDB rating in tenths (0..100), 0 means no minimum. */
    val minRatingTenths: Int = 0,
    val minVotes: Int = 0,
    val includedGenres: Set<Int> = emptySet(),
    val excludedGenres: Set<Int> = emptySet(),
    /** True: a title must have every included genre (comma). False: any of them (pipe). */
    val matchAllGenres: Boolean = true,
    val statuses: Set<TmdbShowStatus> = emptySet(),
    val showTypes: Set<TmdbShowType> = emptySet(),
    val runtimeMin: Int? = null,
    val runtimeMax: Int? = null,
    val yearFrom: Int? = null,
    val yearTo: Int? = null,
    /** TV only: an episode aired within this many days. */
    val airedWithinDays: Int? = null,
    val originalLanguage: String? = null,
    val originCountry: String? = null,
    val companies: List<TmdbDiscoverEntity> = emptyList(),
    val networks: List<TmdbDiscoverEntity> = emptyList(),
    val people: List<TmdbDiscoverEntity> = emptyList(),
    val keywords: List<TmdbDiscoverEntity> = emptyList(),
    /** Movies only, US certifications such as PG-13. */
    val certifications: Set<String> = emptySet(),
    val releaseTypes: Set<TmdbReleaseType> = emptySet()
) {
    /** Number of filters that differ from the defaults, shown on the Filters button. Sort is not counted. */
    fun activeCount(): Int = listOf(
        minRatingTenths > 0,
        minVotes > 0,
        includedGenres.isNotEmpty() || excludedGenres.isNotEmpty(),
        statuses.isNotEmpty(),
        showTypes.isNotEmpty(),
        runtimeMin != null || runtimeMax != null,
        yearFrom != null || yearTo != null,
        airedWithinDays != null,
        originalLanguage != null,
        originCountry != null,
        companies.isNotEmpty(),
        networks.isNotEmpty(),
        people.isNotEmpty(),
        keywords.isNotEmpty(),
        certifications.isNotEmpty(),
        releaseTypes.isNotEmpty()
    ).count { it }

    fun resetKeepingSort(): TmdbDiscoverFilters = TmdbDiscoverFilters(sort = sort, animeMovies = animeMovies)
}

/** Movie or TV, as the request for a tab and its filters will be sent. */
fun TmdbDiscoverTab.isTv(filters: TmdbDiscoverFilters): Boolean = when (this) {
    TmdbDiscoverTab.MOVIES -> false
    TmdbDiscoverTab.SHOWS -> true
    TmdbDiscoverTab.ANIME -> !filters.animeMovies
}

object TmdbDiscoverDefaults {
    const val ANIMATION_GENRE_ID = 16
    const val ANIME_LANGUAGE = "ja"
    /**
     * TMDB's "anime" keyword, excluded on Movies and Shows so anime stays on its own tab. TMDB cannot exclude
     * "Animation + Japanese" as a pair, so this is the closest it allows; the Anime tab itself uses the genre
     * and language, which also catch anime nobody has tagged.
     */
    const val ANIME_KEYWORD_ID = 210024
    /** Applied when sorting by rating with no vote minimum, so one-vote 10/10 titles do not fill the grid. */
    const val TOP_RATED_MIN_VOTES = 250

    val AIRED_WITHIN_DAYS = listOf(7, 30, 90, 365)
    const val FIRST_YEAR = 1920
    val US_CERTIFICATIONS = listOf("G", "PG", "PG-13", "R", "NC-17", "NR")
}
