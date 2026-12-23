package com.nuvio.tv.data.trakt

import android.content.Context
import android.util.Log
import com.nuvio.tv.R
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import com.nuvio.tv.data.remote.api.TraktApi
import com.nuvio.tv.data.remote.dto.trakt.TraktHistoryAddRequestDto
import com.nuvio.tv.data.remote.dto.trakt.TraktHistoryAddResponseDto
import com.nuvio.tv.data.remote.dto.trakt.TraktHistoryEpisodeAddDto
import com.nuvio.tv.data.remote.dto.trakt.TraktHistoryEpisodeRemoveDto
import com.nuvio.tv.data.remote.dto.trakt.TraktHistoryMovieAddDto
import com.nuvio.tv.data.remote.dto.trakt.TraktHistoryRemoveRequestDto
import com.nuvio.tv.data.remote.dto.trakt.TraktHistoryRemoveResponseDto
import com.nuvio.tv.data.remote.dto.trakt.TraktHistorySeasonAddDto
import com.nuvio.tv.data.remote.dto.trakt.TraktHistorySeasonRemoveDto
import com.nuvio.tv.data.remote.dto.trakt.TraktHistoryShowAddDto
import com.nuvio.tv.data.remote.dto.trakt.TraktHistoryShowRemoveDto
import com.nuvio.tv.data.remote.dto.trakt.TraktIdsDto
import com.nuvio.tv.data.remote.dto.trakt.TraktMovieDto
import com.nuvio.tv.data.repository.TraktAuthService
import com.nuvio.tv.data.repository.TraktEpisodeMappingService
import com.nuvio.tv.data.repository.TraktEpisodeResolution
import com.nuvio.tv.data.repository.hasAnyId
import com.nuvio.tv.data.repository.parseContentIds
import com.nuvio.tv.data.repository.toTraktIds
import com.nuvio.tv.domain.model.WatchProgress
import dagger.hilt.android.qualifiers.ApplicationContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import retrofit2.Response

@Singleton
class TraktHistoryService @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val traktApi: TraktApi,
    private val authService: TraktAuthService,
    private val episodeMappingService: TraktEpisodeMappingService,
    private val tmdbService: TmdbService,
    private val syncRepository: TraktSyncRepository
) {
    suspend fun markAsWatched(progress: WatchProgress, title: String?, year: Int?) {
        val initial = if (progress.isSeriesEpisode()) {
            when (val resolution = resolveTraktEpisode(progress)) {
                TraktEpisodeResolution.Unchanged -> progress
                is TraktEpisodeResolution.Mapped -> progress.copy(
                    season = resolution.entry.season,
                    episode = resolution.entry.episode,
                    videoId = resolution.entry.videoId ?: progress.videoId
                )
                TraktEpisodeResolution.Unavailable -> {
                    Log.w(TAG, "markAsWatched: Trakt episode unknown for ${progress.contentId}")
                    throw IllegalStateException(appContext.getString(R.string.trakt_error_request_failed))
                }
            }
        } else {
            progress
        }
        val ids = resolveHistoryIds(initial)
        if (!ids.hasAnyId()) {
            Log.w(TAG, "markAsWatched: no Trakt ids for ${progress.contentId}")
            return
        }
        val response = authService.executeAuthorizedWriteRequest { auth ->
            traktApi.addHistory(auth, historyAddRequest(initial, ids, title, year))
        } ?: throw IllegalStateException(appContext.getString(R.string.trakt_error_request_failed))

        val body = response.body()
        if (!response.isSuccessful || body.hasNotFound()) {
            throw IllegalStateException(appContext.getString(R.string.trakt_error_mark_watched_failed, response.code()))
        }
        if (!body.hasAdded()) {
            syncRepository.refreshAsync(TrackingRefreshIntent.INVALIDATED)
            return
        }

        val media = TraktSyncMedia(ids.toSyncIds() ?: return, title, year)
        val receipt = if (initial.isSeriesEpisode()) {
            TraktMutationReceipt.HistoryAdded(
                shows = listOf(TraktReceiptShow(media, listOf(initial.season!! to initial.episode!!))),
                watchedAtMs = initial.lastWatched.takeIf { it > 0L } ?: System.currentTimeMillis()
            )
        } else {
            TraktMutationReceipt.HistoryAdded(
                movies = listOf(media),
                watchedAtMs = initial.lastWatched.takeIf { it > 0L } ?: System.currentTimeMillis()
            )
        }
        commitAndRefresh(receipt)
    }

    suspend fun markSeasonWatchedBatch(progressList: List<WatchProgress>) {
        if (progressList.isEmpty()) return
        val first = progressList.first()
        val ids = resolveHistoryIds(first)
        if (!ids.hasAnyId()) {
            Log.w(TAG, "markSeasonWatchedBatch: no Trakt ids for ${first.contentId}")
            return
        }
        val watchedAtMs = System.currentTimeMillis()
        val title = first.name.takeIf(String::isNotBlank)
        val resolved = progressList.mapNotNull { item ->
            val season = item.season ?: return@mapNotNull null
            val episode = item.episode ?: return@mapNotNull null
            traktEpisode(item.contentId, item.contentType, item.videoId, season, episode, item.episodeTitle)
        }.distinct()
        if (resolved.isEmpty()) {
            syncRepository.refreshAsync(TrackingRefreshIntent.INVALIDATED)
            return
        }
        val episodes = if (progressList.size > 1) withoutWatchedEpisodes(ids, resolved) else resolved
        if (episodes.isEmpty()) return
        val response = authService.executeAuthorizedWriteRequest { auth ->
            traktApi.addHistory(auth, showHistoryAddRequest(ids, title, episodes, watchedAtMs))
        }
        if (response?.isSuccessful != true) {
            throw IllegalStateException("Trakt batch mark watched failed (${response?.code()})")
        }
        if ((response.body()?.added?.episodes ?: 0) <= 0) {
            syncRepository.refreshAsync(TrackingRefreshIntent.INVALIDATED)
            return
        }
        val media = TraktSyncMedia(ids.toSyncIds() ?: return, title)
        commitAndRefresh(
            TraktMutationReceipt.HistoryAdded(
                shows = listOf(TraktReceiptShow(media, episodes)),
                watchedAtMs = watchedAtMs
            )
        )
    }

    suspend fun removeFromHistory(contentId: String, videoId: String?, season: Int?, episode: Int?) {
        var ids = toTraktIds(parseContentIds(contentId))
        if (!ids.hasAnyId() && !videoId.isNullOrBlank() && videoId != contentId) {
            ids = toTraktIds(parseContentIds(videoId))
        }
        if (!ids.hasAnyId()) {
            syncRepository.refreshAsync(TrackingRefreshIntent.INVALIDATED)
            return
        }
        val syncIds = ids.toSyncIds() ?: return
        if (season == null || episode == null) {
            val response = authService.executeAuthorizedWriteRequest { auth ->
                traktApi.removeHistory(auth, TraktHistoryRemoveRequestDto(movies = listOf(TraktMovieDto(ids = ids))))
            }
            if (response?.isSuccessful == true && (response.body()?.deleted?.movies ?: 0) > 0) {
                commitAndRefresh(TraktMutationReceipt.HistoryRemoved(movies = listOf(syncIds)))
            } else {
                syncRepository.refreshAsync(TrackingRefreshIntent.INVALIDATED)
            }
            return
        }
        val target = traktEpisode(contentId, "series", videoId, season, episode)
        val response = target?.let {
            authService.executeAuthorizedWriteRequest { auth ->
                traktApi.removeHistory(auth, showHistoryRemoveRequest(ids, listOf(target)))
            }
        }
        val removed = target?.takeIf { response.deletedEpisodes() > 0 }
        if (removed == null) {
            syncRepository.refreshAsync(TrackingRefreshIntent.INVALIDATED)
            return
        }
        commitAndRefresh(
            TraktMutationReceipt.HistoryRemoved(shows = listOf(TraktReceiptShow(TraktSyncMedia(syncIds), listOf(removed))))
        )
    }

    suspend fun removeSeasonFromHistoryBatch(contentId: String, episodes: List<Pair<Int, Int>>) {
        if (episodes.isEmpty()) return
        val ids = toTraktIds(parseContentIds(contentId))
        if (!ids.hasAnyId()) {
            Log.w(TAG, "removeSeasonFromHistoryBatch: no Trakt ids for $contentId")
            return
        }
        val targets = episodes.mapNotNull { (season, episode) ->
            traktEpisode(contentId, "series", null, season, episode)
        }.distinct()
        val response = targets.takeIf { it.isNotEmpty() }?.let {
            authService.executeAuthorizedWriteRequest { auth ->
                traktApi.removeHistory(auth, showHistoryRemoveRequest(ids, targets))
            }
        }
        val removed = targets.takeIf { response.deletedEpisodes() > 0 }.orEmpty()
        if (removed.isEmpty()) {
            syncRepository.refreshAsync(TrackingRefreshIntent.INVALIDATED)
            return
        }
        val syncIds = ids.toSyncIds() ?: return
        commitAndRefresh(
            TraktMutationReceipt.HistoryRemoved(shows = listOf(TraktReceiptShow(TraktSyncMedia(syncIds), removed)))
        )
    }

    suspend fun removePlayback(contentId: String, season: Int?, episode: Int?) {
        syncRepository.refresh(TrackingRefreshIntent.INVALIDATED)
        val target = toTraktIds(parseContentIds(contentId)).toSyncIds() ?: return
        val canonical = traktCanonicalContentId(contentId)
        val contentType = if (season != null) {
            "series"
        } else {
            syncRepository.projection.value.progress
                .firstOrNull { traktCanonicalContentId(it.contentId) == canonical }
                ?.contentType
        }
        val isMovie = contentType?.equals("movie", ignoreCase = true)
        val traktEpisode = if (season != null && episode != null) {
            episodeMappingService.resolveEpisodeMapping(
                contentId = contentId,
                contentType = "series",
                videoId = null,
                season = season,
                episode = episode
            )?.let { it.season to it.episode }
        } else {
            null
        }
        val matches = syncRepository.state.value.snapshot.playback.filter { item ->
            val movieMatch = isMovie != false && item.movie?.ids?.matchesTarget(target, typeKnown = isMovie != null) == true
            val showMatch = isMovie != true &&
                item.show?.ids?.matchesTarget(target, typeKnown = isMovie != null) == true &&
                item.episode.matchesEpisode(season, episode, traktEpisode)
            movieMatch || showMatch
        }
        val removed = linkedSetOf<Long>()
        matches.forEach { item ->
            if (item.id <= 0L) return@forEach
            val response = authService.executeAuthorizedWriteRequest { auth -> traktApi.deletePlayback(auth, item.id) }
            if (response?.isSuccessful == true || response?.code() == 404) removed += item.id
        }
        if (removed.isNotEmpty()) commitAndRefresh(TraktMutationReceipt.PlaybackRemoved(removed))
    }

    private suspend fun withoutWatchedEpisodes(ids: TraktIdsDto, episodes: List<Pair<Int, Int>>): List<Pair<Int, Int>> {
        val syncIds = ids.toSyncIds() ?: return episodes
        syncRepository.refresh(TrackingRefreshIntent.AUTOMATIC)
        val snapshot = syncRepository.state.value.snapshot
        val show = snapshot.watchedShows.filter { it.media.ids.matches(syncIds) }.singleOrNull() ?: return episodes
        val paused = snapshot.playback
            .filter { it.show?.ids?.matches(syncIds) == true }
            .mapNotNullTo(mutableSetOf()) { item -> item.episode?.let { it.season to it.number } }
        return episodes.filter { episode -> episode in paused || !show.hasWatched(episode.first, episode.second) }
    }

    private suspend fun commitAndRefresh(receipt: TraktMutationReceipt) {
        syncRepository.commit(receipt)
        syncRepository.refreshAsync(TrackingRefreshIntent.INVALIDATED)
    }

    private suspend fun resolveTraktEpisode(progress: WatchProgress): TraktEpisodeResolution =
        episodeMappingService.resolveTraktEpisode(
            contentId = progress.contentId,
            contentType = progress.contentType,
            videoId = progress.videoId,
            season = progress.season,
            episode = progress.episode,
            episodeTitle = progress.episodeTitle
        )

    private suspend fun traktEpisode(
        contentId: String,
        contentType: String,
        videoId: String?,
        season: Int,
        episode: Int,
        episodeTitle: String? = null
    ): Pair<Int, Int>? =
        when (val resolution = episodeMappingService.resolveTraktEpisode(contentId, contentType, videoId, season, episode, episodeTitle)) {
            TraktEpisodeResolution.Unchanged -> season to episode
            is TraktEpisodeResolution.Mapped -> resolution.entry.season to resolution.entry.episode
            TraktEpisodeResolution.Unavailable -> {
                Log.w(TAG, "Trakt episode unknown for $contentId S${season}E$episode")
                null
            }
        }

    private suspend fun resolveHistoryIds(progress: WatchProgress): TraktIdsDto {
        val contentIds = enrichWithImdb(toTraktIds(parseContentIds(progress.contentId)), progress.contentType)
        if (contentIds.hasAnyId()) return contentIds
        val videoIds = enrichWithImdb(toTraktIds(parseContentIds(progress.videoId)), progress.contentType)
        if (videoIds.hasAnyId()) return videoIds
        return contentIds
    }

    private suspend fun enrichWithImdb(ids: TraktIdsDto, contentType: String): TraktIdsDto {
        val tmdb = ids.tmdb
        if (tmdb == null || !ids.imdb.isNullOrBlank()) return ids
        val imdb = tmdbService.tmdbToImdb(tmdb, contentType) ?: return ids
        return ids.copy(imdb = imdb)
    }

    private fun historyAddRequest(
        progress: WatchProgress,
        ids: TraktIdsDto,
        title: String?,
        year: Int?
    ): TraktHistoryAddRequestDto {
        val watchedAt = traktUtcDateTime(progress.lastWatched)
        if (!progress.isSeriesEpisode()) {
            return TraktHistoryAddRequestDto(
                movies = listOf(TraktHistoryMovieAddDto(title = title, year = year, ids = ids, watchedAt = watchedAt))
            )
        }
        return TraktHistoryAddRequestDto(
            shows = listOf(
                TraktHistoryShowAddDto(
                    title = title,
                    year = year,
                    ids = ids,
                    seasons = listOf(
                        TraktHistorySeasonAddDto(
                            number = progress.season,
                            episodes = listOf(TraktHistoryEpisodeAddDto(number = progress.episode, watchedAt = watchedAt))
                        )
                    )
                )
            )
        )
    }

    private fun showHistoryAddRequest(
        ids: TraktIdsDto,
        title: String?,
        episodes: List<Pair<Int, Int>>,
        watchedAtMs: Long
    ): TraktHistoryAddRequestDto {
        val watchedAt = traktUtcDateTime(watchedAtMs)
        return TraktHistoryAddRequestDto(
            shows = listOf(
                TraktHistoryShowAddDto(
                    title = title,
                    ids = ids,
                    seasons = episodes.groupBy({ it.first }, { it.second }).map { (season, numbers) ->
                        TraktHistorySeasonAddDto(
                            number = season,
                            episodes = numbers.map { TraktHistoryEpisodeAddDto(number = it, watchedAt = watchedAt) }
                        )
                    }
                )
            )
        )
    }

    private fun showHistoryRemoveRequest(ids: TraktIdsDto, episodes: List<Pair<Int, Int>>) =
        TraktHistoryRemoveRequestDto(
            shows = listOf(
                TraktHistoryShowRemoveDto(
                    ids = ids,
                    seasons = episodes.groupBy({ it.first }, { it.second }).map { (season, numbers) ->
                        TraktHistorySeasonRemoveDto(
                            number = season,
                            episodes = numbers.map(::TraktHistoryEpisodeRemoveDto)
                        )
                    }
                )
            )
        )

    private companion object {
        const val TAG = "TraktHistory"
    }
}

internal fun traktUtcDateTime(epochMs: Long): String {
    val safeMs = if (epochMs > 0L) epochMs else System.currentTimeMillis()
    val formatter = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }
    return formatter.format(Date(safeMs))
}

private fun WatchProgress.isSeriesEpisode(): Boolean =
    (contentType.equals("series", ignoreCase = true) || contentType.equals("tv", ignoreCase = true)) &&
        season != null &&
        episode != null

private fun TraktHistoryAddResponseDto?.hasAdded(): Boolean {
    val added = this?.added ?: return false
    return (added.movies ?: 0) + (added.episodes ?: 0) + (added.shows ?: 0) + (added.seasons ?: 0) > 0
}

private fun TraktHistoryAddResponseDto?.hasNotFound(): Boolean {
    val notFound = this?.notFound ?: return false
    return !notFound.movies.isNullOrEmpty() ||
        !notFound.shows.isNullOrEmpty() ||
        !notFound.seasons.isNullOrEmpty() ||
        !notFound.episodes.isNullOrEmpty()
}

private fun TraktSyncIds.matchesTarget(target: TraktSyncIds, typeKnown: Boolean): Boolean =
    if (typeKnown) matches(target) else !imdb.isNullOrBlank() && imdb.equals(target.imdb, ignoreCase = true)

private fun Response<TraktHistoryRemoveResponseDto>?.deletedEpisodes(): Int =
    if (this?.isSuccessful == true) body()?.deleted?.episodes ?: 0 else 0

private fun TraktSyncPlaybackEpisode?.matchesEpisode(
    season: Int?,
    episode: Int?,
    traktEpisode: Pair<Int, Int>?
): Boolean {
    if (season == null || episode == null) return true
    val current = this?.let { it.season to it.number } ?: return false
    return current == (season to episode) || current == traktEpisode
}
