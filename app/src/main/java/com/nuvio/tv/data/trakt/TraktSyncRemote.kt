package com.nuvio.tv.data.trakt

import com.nuvio.tv.core.network.retryAfterDelayMillis
import com.nuvio.tv.data.remote.api.TraktApi
import com.nuvio.tv.data.remote.dto.trakt.TraktEpisodeDto
import com.nuvio.tv.data.remote.dto.trakt.TraktIdsDto
import com.nuvio.tv.data.remote.dto.trakt.TraktLastActivitiesResponseDto
import com.nuvio.tv.data.remote.dto.trakt.TraktPlaybackItemDto
import com.nuvio.tv.data.remote.dto.trakt.TraktRatingItemDto
import com.nuvio.tv.data.remote.dto.trakt.TraktWatchedMovieItemDto
import com.nuvio.tv.data.remote.dto.trakt.TraktWatchedShowItemDto
import com.nuvio.tv.data.repository.TraktAuthService
import java.io.IOException
import java.time.Instant
import javax.inject.Inject
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import retrofit2.Response

interface TraktSyncRemote {
    suspend fun fetchActivities(): TraktSyncActivities
    suspend fun fetchWatchedMovies(): List<TraktSyncMovie>
    suspend fun fetchWatchedShows(): List<TraktSyncShow>
    suspend fun fetchPlayback(): List<TraktSyncPlayback>
    suspend fun fetchDroppedShows(): List<TraktSyncMedia>
    suspend fun fetchRatings(): List<TraktSyncRating>
}

internal class TraktActivityRateLimit(code: Int, val retryAfterMs: Long) :
    IOException("Trakt request failed with $code")

class TraktApiSyncRemote @Inject constructor(
    private val api: TraktApi,
    private val authService: TraktAuthService
) : TraktSyncRemote {
    private val requestPermits = Semaphore(MAX_CONCURRENT_REQUESTS)

    override suspend fun fetchActivities(): TraktSyncActivities {
        // Let the refresh gate honor the full Retry-After instead of retrying inside the sync.
        val response = requestPermits.withPermit {
            authService.executeAuthorizedRequest(retryRateLimit = false) { auth -> api.getLastActivities(auth) }
        } ?: throw IOException("Trakt request was not sent")
        if (response.code() == 420 || response.code() == 429) {
            val delayMs = retryAfterDelayMillis(
                retryAfterHeader = response.headers()["Retry-After"],
                nowEpochMs = System.currentTimeMillis(),
                fallbackDelayMs = TRAKT_AUTOMATIC_REFRESH_INTERVAL_MS
            )
            throw TraktActivityRateLimit(response.code(), delayMs.coerceAtLeast(TRAKT_ERROR_RETRY_INTERVAL_MS))
        }
        if (!response.isSuccessful) throw IOException("Trakt request failed with ${response.code()}")
        return response.body()?.toSyncActivities() ?: throw IOException("Trakt returned no activities")
    }

    override suspend fun fetchWatchedMovies(): List<TraktSyncMovie> =
        paged(WATCHED_PAGE_LIMIT) { auth, page ->
            api.getWatched(auth, type = "movies", extended = WATCHED_MOVIES_EXTENDED, page = page, limit = WATCHED_PAGE_LIMIT)
        }.mapNotNull(TraktWatchedMovieItemDto::toSyncMovie)

    override suspend fun fetchWatchedShows(): List<TraktSyncShow> =
        paged(WATCHED_PAGE_LIMIT) { auth, page ->
            api.getWatchedShows(auth, extended = WATCHED_SHOWS_EXTENDED, page = page, limit = WATCHED_PAGE_LIMIT)
        }.mapNotNull(TraktWatchedShowItemDto::toSyncShow)

    override suspend fun fetchPlayback(): List<TraktSyncPlayback> =
        PLAYBACK_TYPES.inParallel { type ->
            paged(PLAYBACK_PAGE_LIMIT) { auth, page ->
                api.getPlayback(auth, type = type, page = page, limit = PLAYBACK_PAGE_LIMIT)
            }.mapNotNull(TraktPlaybackItemDto::toSyncPlayback)
        }

    override suspend fun fetchDroppedShows(): List<TraktSyncMedia> =
        paged(HIDDEN_PAGE_LIMIT) { auth, page ->
            api.getHiddenItems(auth, section = "dropped", type = "show", page = page, limit = HIDDEN_PAGE_LIMIT)
        }.mapNotNull { item ->
            val show = item.show ?: return@mapNotNull null
            val ids = show.ids?.toSyncIds() ?: return@mapNotNull null
            TraktSyncMedia(ids, show.title, show.year)
        }

    override suspend fun fetchRatings(): List<TraktSyncRating> =
        RATING_TYPES.inParallel { type ->
            paged(RATINGS_PAGE_LIMIT) { auth, page ->
                api.getRatings(auth, type = type, page = page, limit = RATINGS_PAGE_LIMIT)
            }.mapNotNull(TraktRatingItemDto::toSyncRating)
        }

    private suspend fun <T> paged(
        limit: Int,
        call: suspend (authorization: String, page: Int) -> Response<List<T>>
    ): List<T> {
        val (first, pageCount) = fetchPage(1, call)
        if (first.isEmpty()) return first
        if (pageCount == null) {
            val items = first.toMutableList()
            var page = 1
            var last = first
            while (last.size >= limit) {
                page += 1
                if (page > MAX_PAGES) throw IOException("Trakt pagination exceeded $MAX_PAGES pages")
                last = fetchPage(page, call).first
                items += last
            }
            return items
        }
        if (pageCount > MAX_PAGES) throw IOException("Trakt pagination exceeded $MAX_PAGES pages")
        if (pageCount <= 1) return first
        return first + (2..pageCount).toList().inParallel { page -> fetchPage(page, call).first }
    }

    private suspend fun <T> fetchPage(
        page: Int,
        call: suspend (authorization: String, page: Int) -> Response<List<T>>
    ): Pair<List<T>, Int?> {
        val response = requestPermits.withPermit {
            authService.executeAuthorizedRequest { auth -> call(auth, page) }
        } ?: throw IOException("Trakt request was not sent")
        if (!response.isSuccessful) throw IOException("Trakt request failed with ${response.code()}")
        return response.body().orEmpty() to response.headers()["X-Pagination-Page-Count"]?.toIntOrNull()
    }

    private suspend fun <A, B> List<A>.inParallel(block: suspend (A) -> List<B>): List<B> =
        coroutineScope { map { item -> async { block(item) } }.awaitAll().flatten() }

    private companion object {
        const val WATCHED_PAGE_LIMIT = 250
        const val PLAYBACK_PAGE_LIMIT = 250
        const val HIDDEN_PAGE_LIMIT = 250
        const val RATINGS_PAGE_LIMIT = 250
        const val MAX_CONCURRENT_REQUESTS = 4
        const val MAX_PAGES = 1_000
        const val WATCHED_MOVIES_EXTENDED = "full"
        const val WATCHED_SHOWS_EXTENDED = "full,progress"
        val PLAYBACK_TYPES = listOf("movies", "episodes")
        val RATING_TYPES = listOf("movies", "shows", "episodes")
    }
}

internal fun parseTraktTimestamp(value: String?): Long? =
    value?.takeIf(String::isNotBlank)?.let { raw -> runCatching { Instant.parse(raw).toEpochMilli() }.getOrNull() }

internal fun TraktIdsDto.toSyncIds(): TraktSyncIds? =
    TraktSyncIds(
        trakt = trakt,
        slug = slug?.takeIf(String::isNotBlank),
        imdb = imdb?.takeIf(String::isNotBlank),
        tmdb = tmdb,
        tvdb = tvdb
    ).takeIf(TraktSyncIds::hasAnyId)

private fun TraktLastActivitiesResponseDto.toSyncActivities() = TraktSyncActivities(
    all = all,
    moviesWatchedAt = movies?.watchedAt,
    moviesPausedAt = movies?.pausedAt,
    episodesWatchedAt = episodes?.watchedAt,
    episodesPausedAt = episodes?.pausedAt,
    showsHiddenAt = shows?.hiddenAt,
    showsDroppedAt = shows?.droppedAt,
    watchlistUpdatedAt = watchlist?.updatedAt,
    listsUpdatedAt = lists?.updatedAt,
    moviesRatedAt = movies?.ratedAt,
    showsRatedAt = shows?.ratedAt,
    episodesRatedAt = episodes?.ratedAt
)

private fun TraktRatingItemDto.toSyncRating(): TraktSyncRating? {
    val value = rating?.takeIf { it in 1..10 } ?: return null
    val ratedAtMs = parseTraktTimestamp(ratedAt)
    movie?.takeIf { type == null || type == "movie" }?.let { movie ->
        val ids = movie.ids?.toSyncIds() ?: return null
        return TraktSyncRating(TraktRatingType.MOVIE, TraktSyncMedia(ids, movie.title, movie.year), value, ratedAtMs)
    }
    val show = show ?: return null
    val media = TraktSyncMedia(show.ids?.toSyncIds() ?: return null, show.title, show.year)
    if (type == "episode" || (type == null && episode != null)) {
        val episode = episode ?: return null
        return TraktSyncRating(
            type = TraktRatingType.EPISODE,
            media = media,
            rating = value,
            ratedAtMs = ratedAtMs,
            season = episode.season ?: return null,
            number = episode.number ?: return null
        )
    }
    if (type != null && type != "show") return null
    return TraktSyncRating(TraktRatingType.SHOW, media, value, ratedAtMs)
}

private fun TraktWatchedMovieItemDto.toSyncMovie(): TraktSyncMovie? {
    val movie = movie ?: return null
    val ids = movie.ids?.toSyncIds() ?: return null
    return TraktSyncMovie(
        media = TraktSyncMedia(ids, movie.title, movie.year, movie.runtime?.takeIf { it > 0 }),
        plays = plays ?: 1,
        lastWatchedAtMs = parseTraktTimestamp(lastWatchedAt)
    )
}

private fun TraktWatchedShowItemDto.toSyncShow(): TraktSyncShow? {
    val show = show ?: return null
    val ids = show.ids?.toSyncIds() ?: return null
    return TraktSyncShow(
        media = TraktSyncMedia(ids, show.title, show.year, show.runtime?.takeIf { it > 0 }),
        plays = plays ?: 0,
        lastWatchedAtMs = parseTraktTimestamp(lastWatchedAt),
        resetAtMs = parseTraktTimestamp(resetAt),
        episodes = seasons.orEmpty().flatMap { season ->
            val seasonNumber = season.number ?: return@flatMap emptyList()
            season.episodes.orEmpty().mapNotNull { episode ->
                TraktSyncEpisode(
                    season = seasonNumber,
                    number = episode.number ?: return@mapNotNull null,
                    plays = episode.plays ?: 1,
                    lastWatchedAtMs = parseTraktTimestamp(episode.lastWatchedAt)
                )
            }
        }
    )
}

private fun TraktPlaybackItemDto.toSyncPlayback(): TraktSyncPlayback? {
    val id = id ?: return null
    val pausedAtMs = parseTraktTimestamp(pausedAt) ?: return null
    val progress = progress?.coerceIn(0f, 100f) ?: return null
    val movie = movie
    val movieIds = movie?.ids?.toSyncIds()
    if (movie != null && movieIds != null) {
        return TraktSyncPlayback(id, progress, pausedAtMs, movie = TraktSyncMedia(movieIds, movie.title, movie.year))
    }
    val show = show ?: return null
    val showIds = show.ids?.toSyncIds() ?: return null
    val episode = episode?.toSyncPlaybackEpisode() ?: return null
    return TraktSyncPlayback(
        id = id,
        progress = progress,
        pausedAtMs = pausedAtMs,
        show = TraktSyncMedia(showIds, show.title, show.year),
        episode = episode
    )
}

private fun TraktEpisodeDto.toSyncPlaybackEpisode(): TraktSyncPlaybackEpisode? =
    TraktSyncPlaybackEpisode(
        season = season ?: return null,
        number = number ?: return null,
        title = title,
        traktId = ids?.trakt
    )
