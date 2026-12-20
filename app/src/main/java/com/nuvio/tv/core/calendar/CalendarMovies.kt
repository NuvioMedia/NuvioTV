package com.nuvio.tv.core.calendar

import android.util.Log
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.data.mediaserver.ServerItemRef
import com.nuvio.tv.data.remote.api.TmdbApi
import com.nuvio.tv.data.remote.api.TmdbMovieReleaseDateCountry
import com.nuvio.tv.domain.model.CalendarEpisode
import com.nuvio.tv.domain.model.EpisodeSchedule
import com.nuvio.tv.domain.model.EpisodeScheduleResult
import com.nuvio.tv.domain.model.LibraryEntry
import kotlinx.coroutines.CancellationException
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "CalendarMovies"
internal const val CALENDAR_MAX_MOVIE_CANDIDATES = 50

// TMDB release type for digital (VOD, purchase or rental) releases.
// https://developer.themoviedb.org/reference/movie-release-dates
internal const val TMDB_RELEASE_TYPE_DIGITAL = 4
private const val FALLBACK_REGION = "US"

internal fun String.isMovieType(): Boolean = equals("movie", ignoreCase = true)

internal val CalendarTarget.isMovie: Boolean
    get() = contentType.isMovieType()

/**
 * Movies in the library that may still get a digital release: not watched, not in progress, and
 * released this year or last year, so an old watchlist does not cost a lookup per movie.
 */
internal fun calendarMovieCandidates(
    library: List<LibraryEntry>,
    watchedIds: Set<String>,
    progressIds: Set<String>,
    currentYear: Int,
    limit: Int = CALENDAR_MAX_MOVIE_CANDIDATES
): List<CalendarTarget> = library.asSequence()
    .filter { entry ->
        entry.type.isMovieType() &&
            entry.id.isNotBlank() &&
            !ServerItemRef.isServerId(entry.id) &&
            entry.isFollowedList() &&
            !entry.isPausedOrDropped()
    }
    .filter { entry -> releaseStartYear(entry.releaseInfo)?.let { it >= currentYear - 1 } ?: true }
    .filterNot { entry -> entry.id in watchedIds || entry.id in progressIds }
    .distinctBy { it.id }
    .sortedByDescending { it.listedAt }
    .take(limit)
    .map { entry -> CalendarTarget(entry.id, entry.type, entry.name, entry.poster, entry.background, entry.logo) }
    .toList()

/**
 * The digital release day from the first of [preferredRegions] that has one, else the earliest
 * digital release in any region.
 */
internal fun pickDigitalReleaseDate(
    countries: List<TmdbMovieReleaseDateCountry>,
    preferredRegions: List<String>
): LocalDate? {
    fun TmdbMovieReleaseDateCountry.earliestDigital(): LocalDate? = releaseDates.orEmpty()
        .asSequence()
        .filter { it.type == TMDB_RELEASE_TYPE_DIGITAL }
        .mapNotNull { parseTmdbReleaseDay(it.releaseDate) }
        .minOrNull()

    val byRegion = countries.associateBy { it.iso31661?.uppercase(Locale.US) }
    preferredRegions.asSequence()
        .map { it.uppercase(Locale.US) }
        .distinct()
        .forEach { region -> byRegion[region]?.earliestDigital()?.let { return it } }
    return countries.mapNotNull { it.earliestDigital() }.minOrNull()
}

internal fun calendarMovieRegions(locale: Locale = Locale.getDefault()): List<String> =
    listOfNotNull(locale.country.takeIf { it.length == 2 }, FALLBACK_REGION).distinct()

// TMDB stores the release day at midnight UTC, so the date part is the release day everywhere.
private fun parseTmdbReleaseDay(raw: String?): LocalDate? {
    val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return runCatching { OffsetDateTime.parse(value).toLocalDate() }.getOrNull()
        ?: runCatching { LocalDate.parse(value.take(10)) }.getOrNull()
}

/** Looks up a movie's digital release day on TMDB and shapes it like a one-entry schedule. */
@Singleton
class MovieDigitalReleaseSource @Inject constructor(
    private val tmdbService: TmdbService,
    private val tmdbApi: TmdbApi
) {
    suspend fun fetch(target: CalendarTarget): EpisodeScheduleResult {
        return try {
            val tmdbId = tmdbService.ensureTmdbId(target.contentId, "movie")?.toIntOrNull()
                ?: return EpisodeScheduleResult.Missing
            val response = tmdbApi.getMovieReleaseDates(tmdbId, BuildConfig.TMDB_API_KEY)
            if (!response.isSuccessful) {
                return if (response.code() == 404) EpisodeScheduleResult.Missing else EpisodeScheduleResult.Failed
            }
            val digital = pickDigitalReleaseDate(response.body()?.results.orEmpty(), calendarMovieRegions())
            EpisodeScheduleResult.Found(
                EpisodeSchedule(
                    name = null,
                    poster = null,
                    background = null,
                    logo = null,
                    episodes = listOfNotNull(digital?.let { digitalReleaseEntry(target.contentId, it) })
                )
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.d(TAG, "Digital release lookup failed id=${target.contentId}: ${error.javaClass.simpleName}")
            EpisodeScheduleResult.Failed
        }
    }
}

/** A movie's digital release is stored as one entry with no season or episode. */
internal fun digitalReleaseEntry(contentId: String, date: LocalDate): CalendarEpisode =
    CalendarEpisode(videoId = contentId, season = 0, episode = 0, title = null, released = date.toString())
