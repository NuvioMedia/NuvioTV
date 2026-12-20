package com.nuvio.tv.core.tmdb

import com.nuvio.tv.BuildConfig
import com.nuvio.tv.data.local.TmdbSettingsDataStore
import com.nuvio.tv.data.remote.api.TmdbApi
import com.nuvio.tv.data.remote.api.TmdbDiscoverResponse
import com.nuvio.tv.data.remote.api.TmdbDiscoverResult
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.model.TmdbDiscoverDefaults
import com.nuvio.tv.domain.model.TmdbDiscoverEntity
import com.nuvio.tv.domain.model.TmdbDiscoverFilters
import com.nuvio.tv.domain.model.TmdbDiscoverSort
import com.nuvio.tv.domain.model.TmdbDiscoverTab
import com.nuvio.tv.domain.model.TmdbIncludeMode
import com.nuvio.tv.domain.model.isTv
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

data class TmdbDiscoverPage(
    val items: List<MetaPreview>,
    val page: Int,
    val totalPages: Int,
    val totalResults: Int
) {
    val hasMore: Boolean get() = page < totalPages && items.isNotEmpty()
}

/**
 * Browses all of TMDB through /discover/movie and /discover/tv for the optional TMDB Discover mode.
 * The addon catalog Discover stays the default and does not use this class.
 */
@Singleton
class TmdbDiscoverBrowser @Inject constructor(
    private val tmdbApi: TmdbApi,
    private val tmdbSettingsDataStore: TmdbSettingsDataStore
) {
    private val genreCache = ConcurrentHashMap<String, List<Pair<Int, String>>>()
    /** Trending people per language, with when they were fetched; TMDB only updates the list weekly. */
    private val trendingPeopleCache = ConcurrentHashMap<String, Pair<Long, List<TmdbDiscoverEntity>>>()

    suspend fun discover(
        tab: TmdbDiscoverTab,
        filters: TmdbDiscoverFilters,
        page: Int,
        today: LocalDate = LocalDate.now()
    ): TmdbDiscoverPage = withContext(Dispatchers.IO) {
        val language = tmdbSettingsDataStore.settings.first().language
        val isTv = tab.isTv(filters)
        val request = buildTmdbDiscoverRequest(tab, filters, today)
        val httpResponse = if (isTv) {
            tmdbApi.discoverTv(
                apiKey = BuildConfig.TMDB_API_KEY,
                language = language,
                page = page,
                sortBy = request.sortBy,
                withCompanies = request.withCompanies,
                withNetworks = request.withNetworks,
                firstAirDateLte = request.dateLte,
                voteCountGte = request.voteCountGte,
                withGenres = request.withGenres,
                firstAirDateGte = request.dateGte,
                voteAverageGte = request.voteAverageGte,
                withOriginalLanguage = request.originalLanguage,
                withOriginCountry = request.originCountry,
                withKeywords = request.withKeywords,
                withStatus = request.withStatus,
                withoutCompanies = request.withoutCompanies,
                withoutGenres = request.withoutGenres,
                withoutKeywords = request.withoutKeywords,
                runtimeGte = request.runtimeGte,
                runtimeLte = request.runtimeLte,
                withType = request.withType,
                airDateGte = request.airDateGte,
                airDateLte = request.airDateLte,
                includeAdult = false
            )
        } else {
            tmdbApi.discoverMovies(
                apiKey = BuildConfig.TMDB_API_KEY,
                language = language,
                page = page,
                sortBy = request.sortBy,
                withCompanies = request.withCompanies,
                releaseDateLte = request.dateLte,
                voteCountGte = request.voteCountGte,
                withGenres = request.withGenres,
                releaseDateGte = request.dateGte,
                voteAverageGte = request.voteAverageGte,
                withOriginalLanguage = request.originalLanguage,
                withOriginCountry = request.originCountry,
                withKeywords = request.withKeywords,
                withoutCompanies = request.withoutCompanies,
                withoutGenres = request.withoutGenres,
                withoutKeywords = request.withoutKeywords,
                runtimeGte = request.runtimeGte,
                runtimeLte = request.runtimeLte,
                withPeople = request.withPeople,
                certificationCountry = request.certificationCountry,
                certification = request.certification,
                withReleaseType = request.withReleaseType,
                includeAdult = false
            )
        }
        if (!httpResponse.isSuccessful) error("TMDB discover failed (HTTP ${httpResponse.code()})")
        val response: TmdbDiscoverResponse = httpResponse.body() ?: error("TMDB discover returned no data")

        val items = response.results.orEmpty()
            .mapNotNull { it.toPreview(isTv) }
            .distinctBy { it.id }
        TmdbDiscoverPage(
            items = items,
            page = response.page ?: page,
            // TMDB refuses pages past 500.
            totalPages = (response.totalPages ?: page).coerceAtMost(500),
            totalResults = response.totalResults ?: items.size
        )
    }

    suspend fun genres(isTv: Boolean): List<Pair<Int, String>> = withContext(Dispatchers.IO) {
        val language = tmdbSettingsDataStore.settings.first().language
        val cacheKey = "${if (isTv) "tv" else "movie"}|$language"
        genreCache[cacheKey]?.let { return@withContext it }
        val response = if (isTv) {
            tmdbApi.getTvGenres(BuildConfig.TMDB_API_KEY, language)
        } else {
            tmdbApi.getMovieGenres(BuildConfig.TMDB_API_KEY, language)
        }
        val genres = response.body()?.genres.orEmpty()
            .filter { it.name.isNotBlank() }
            .map { it.id to it.name }
        if (genres.isNotEmpty()) genreCache[cacheKey] = genres
        genres
    }

    suspend fun searchCompanies(query: String): List<TmdbDiscoverEntity> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        tmdbApi.searchCompanies(BuildConfig.TMDB_API_KEY, query.trim()).body()?.results.orEmpty()
            .mapNotNull { result ->
                val name = result.name?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val label = result.originCountry?.takeIf { it.isNotBlank() }?.let { "$name ($it)" } ?: name
                TmdbDiscoverEntity(result.id, label)
            }
    }

    /**
     * People trending on TMDB this week, kept to those known for widely rated titles: the raw trending and
     * popular lists are full of names few viewers would recognise. Kept for [TRENDING_PEOPLE_CACHE_MS].
     */
    suspend fun trendingPeople(): List<TmdbDiscoverEntity> = withContext(Dispatchers.IO) {
        val language = tmdbSettingsDataStore.settings.first().language
        val cacheKey = language.orEmpty()
        trendingPeopleCache[cacheKey]
            ?.takeIf { (fetchedAt, _) -> System.currentTimeMillis() - fetchedAt < TRENDING_PEOPLE_CACHE_MS }
            ?.let { (_, cached) -> return@withContext cached }
        val people = (1..TRENDING_PEOPLE_PAGES).flatMap { page ->
            runCatching {
                tmdbApi.trendingPeople("week", BuildConfig.TMDB_API_KEY, language, page).body()?.results
            }.getOrNull().orEmpty()
        }
        people
            .filter { person ->
                !person.adult && person.knownFor.maxOfOrNull { it.voteCount ?: 0 }.let { (it ?: 0) >= KNOWN_FOR_MIN_VOTES }
            }
            .distinctBy { it.id }
            .mapNotNull { person ->
                val name = person.name?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val label = person.knownForDepartment?.takeIf { it.isNotBlank() }?.let { "$name · $it" } ?: name
                TmdbDiscoverEntity(person.id, label, imagePath = person.profilePath?.takeIf { it.isNotBlank() })
            }
            .also { result ->
                if (result.isNotEmpty()) trendingPeopleCache[cacheKey] = System.currentTimeMillis() to result
            }
    }

    suspend fun searchPeople(query: String): List<TmdbDiscoverEntity> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        val language = tmdbSettingsDataStore.settings.first().language
        tmdbApi.searchPeople(BuildConfig.TMDB_API_KEY, query.trim(), language).body()?.results.orEmpty()
            .sortedByDescending { it.popularity ?: 0.0 }
            .mapNotNull { result ->
                val name = result.name?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val label = result.knownForDepartment?.takeIf { it.isNotBlank() }?.let { "$name · $it" } ?: name
                TmdbDiscoverEntity(result.id, label, imagePath = result.profilePath?.takeIf { it.isNotBlank() })
            }
    }

    suspend fun searchKeywords(query: String): List<TmdbDiscoverEntity> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        tmdbApi.searchKeywords(BuildConfig.TMDB_API_KEY, query.trim()).body()?.results.orEmpty()
            .mapNotNull { result ->
                val name = result.name?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                TmdbDiscoverEntity(result.id, name)
            }
    }

    private fun TmdbDiscoverResult.toPreview(isTv: Boolean): MetaPreview? {
        val title = title?.takeIf { it.isNotBlank() }
            ?: name?.takeIf { it.isNotBlank() }
            ?: originalTitle?.takeIf { it.isNotBlank() }
            ?: originalName?.takeIf { it.isNotBlank() }
            ?: return null
        val date = (if (isTv) firstAirDate else releaseDate)?.takeIf { it.isNotBlank() }
        return MetaPreview(
            id = "tmdb:$id",
            type = if (isTv) ContentType.SERIES else ContentType.MOVIE,
            rawType = if (isTv) "series" else "movie",
            name = title,
            poster = imageUrl(posterPath, "w500") ?: imageUrl(backdropPath, "w780"),
            posterShape = PosterShape.POSTER,
            background = imageUrl(backdropPath, "w1280"),
            logo = null,
            description = overview?.takeIf { it.isNotBlank() },
            releaseInfo = date?.take(4),
            released = date,
            imdbRating = voteAverage?.toFloat()?.takeIf { it > 0f },
            voteCount = voteCount,
            genres = emptyList()
        )
    }

    private fun imageUrl(path: String?, size: String): String? {
        val clean = path?.takeIf { it.isNotBlank() } ?: return null
        return "https://image.tmdb.org/t/p/$size$clean"
    }
}

/** The query values of one TMDB discover request. Pure, so it can be unit tested. */
internal data class TmdbDiscoverRequest(
    val sortBy: String,
    val voteAverageGte: Double? = null,
    val voteCountGte: Int? = null,
    val withGenres: String? = null,
    val withoutGenres: String? = null,
    val dateGte: String? = null,
    val dateLte: String? = null,
    val runtimeGte: Int? = null,
    val runtimeLte: Int? = null,
    val originalLanguage: String? = null,
    val originCountry: String? = null,
    val withCompanies: String? = null,
    val withoutCompanies: String? = null,
    val withNetworks: String? = null,
    val withPeople: String? = null,
    val withKeywords: String? = null,
    val withoutKeywords: String? = null,
    val withStatus: String? = null,
    val withType: String? = null,
    val airDateGte: String? = null,
    val airDateLte: String? = null,
    val certificationCountry: String? = null,
    val certification: String? = null,
    val withReleaseType: String? = null
)

internal fun buildTmdbDiscoverRequest(
    tab: TmdbDiscoverTab,
    filters: TmdbDiscoverFilters,
    today: LocalDate
): TmdbDiscoverRequest {
    val isTv = tab.isTv(filters)
    val isAnime = tab == TmdbDiscoverTab.ANIME
    val dateField = if (isTv) "first_air_date" else "primary_release_date"

    val sortBy = when (filters.sort) {
        TmdbDiscoverSort.POPULAR -> "popularity.desc"
        TmdbDiscoverSort.TOP_RATED -> "vote_average.desc"
        TmdbDiscoverSort.MOST_VOTED -> "vote_count.desc"
        TmdbDiscoverSort.NEWEST -> "$dateField.desc"
        TmdbDiscoverSort.OLDEST -> "$dateField.asc"
    }

    // Anime always needs Animation, so it can only be combined with other genres as "match all".
    val includedGenres = buildList {
        if (isAnime) add(TmdbDiscoverDefaults.ANIMATION_GENRE_ID)
        addAll(filters.includedGenres.filterNot { isAnime && it == TmdbDiscoverDefaults.ANIMATION_GENRE_ID })
    }
    val genreSeparator = if (filters.matchAllGenres || isAnime) "," else "|"

    val dateGte = filters.yearFrom?.let { "$it-01-01" }
    // Newest-first would otherwise start with announced titles years away.
    val dateLte = filters.yearTo?.let { "$it-12-31" }
        ?: if (filters.sort == TmdbDiscoverSort.NEWEST) today.toString() else null

    val (includedCompanies, excludedCompanies) = filters.companies.partition { it.mode == TmdbIncludeMode.INCLUDE }
    val (includedKeywords, excludedKeywords) = filters.keywords.partition { it.mode == TmdbIncludeMode.INCLUDE }
    // Keep anime on its own tab, unless the user has asked for the "anime" theme on purpose.
    val excludedKeywordIds = excludedKeywords.map { it.id }.let { ids ->
        val keepAnime = isAnime || includedKeywords.any { it.id == TmdbDiscoverDefaults.ANIME_KEYWORD_ID }
        if (keepAnime || TmdbDiscoverDefaults.ANIME_KEYWORD_ID in ids) ids else ids + TmdbDiscoverDefaults.ANIME_KEYWORD_ID
    }

    return TmdbDiscoverRequest(
        sortBy = sortBy,
        voteAverageGte = filters.minRatingTenths.takeIf { it > 0 }?.let { it / 10.0 },
        voteCountGte = filters.minVotes.takeIf { it > 0 },
        withGenres = includedGenres.takeIf { it.isNotEmpty() }?.joinToString(genreSeparator),
        withoutGenres = filters.excludedGenres.takeIf { it.isNotEmpty() }?.joinToString(","),
        dateGte = dateGte,
        dateLte = dateLte,
        runtimeGte = filters.runtimeMin?.takeIf { it > 0 },
        runtimeLte = filters.runtimeMax?.takeIf { it > 0 },
        originalLanguage = if (isAnime) TmdbDiscoverDefaults.ANIME_LANGUAGE else filters.originalLanguage,
        originCountry = filters.originCountry,
        withCompanies = includedCompanies.joinIds("|"),
        withoutCompanies = excludedCompanies.joinIds(","),
        withNetworks = if (isTv) filters.networks.joinIds("|") else null,
        withPeople = if (!isTv) filters.people.joinIds(",") else null,
        withKeywords = includedKeywords.joinIds("|"),
        withoutKeywords = excludedKeywordIds.takeIf { it.isNotEmpty() }?.joinToString(","),
        withStatus = if (isTv) filters.statuses.takeIf { it.isNotEmpty() }
            ?.sortedBy { it.tmdbValue }?.joinToString("|") { it.tmdbValue.toString() } else null,
        withType = if (isTv) filters.showTypes.takeIf { it.isNotEmpty() }
            ?.sortedBy { it.tmdbValue }?.joinToString("|") { it.tmdbValue.toString() } else null,
        airDateGte = if (isTv) filters.airedWithinDays?.let { today.minusDays(it.toLong()).toString() } else null,
        airDateLte = if (isTv && filters.airedWithinDays != null) today.toString() else null,
        certificationCountry = if (!isTv && filters.certifications.isNotEmpty()) "US" else null,
        certification = if (!isTv) filters.certifications.takeIf { it.isNotEmpty() }
            ?.let { set -> TmdbDiscoverDefaults.US_CERTIFICATIONS.filter { it in set } }?.joinToString("|") else null,
        withReleaseType = if (!isTv) filters.releaseTypes.takeIf { it.isNotEmpty() }
            ?.sortedBy { it.tmdbValue }?.joinToString("|") { it.tmdbValue.toString() } else null
    )
}

/** Two pages of weekly trending people leave about 20 well-known names after filtering. */
private const val TRENDING_PEOPLE_PAGES = 2
private const val KNOWN_FOR_MIN_VOTES = 2_000
private const val TRENDING_PEOPLE_CACHE_MS = 6 * 60 * 60 * 1000L

private fun List<TmdbDiscoverEntity>.joinIds(separator: String): String? =
    takeIf { it.isNotEmpty() }?.joinToString(separator) { it.id.toString() }
