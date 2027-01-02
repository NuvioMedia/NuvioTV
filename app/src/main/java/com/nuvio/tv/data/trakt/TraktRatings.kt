package com.nuvio.tv.data.trakt

import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.tracking.TrackingMediaKind
import com.nuvio.tv.core.tracking.TrackingMediaReference
import com.nuvio.tv.core.tracking.TrackingMutationResult
import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.core.tracking.TrackingRatingProvider
import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import com.nuvio.tv.data.remote.api.TraktApi
import com.nuvio.tv.data.remote.dto.trakt.TraktHistoryAddNotFoundDto
import com.nuvio.tv.data.remote.dto.trakt.TraktHistoryRemoveNotFoundDto
import com.nuvio.tv.data.remote.dto.trakt.TraktIdsDto
import com.nuvio.tv.data.remote.dto.trakt.TraktRatingEpisodeDto
import com.nuvio.tv.data.remote.dto.trakt.TraktRatingMediaDto
import com.nuvio.tv.data.remote.dto.trakt.TraktRatingSeasonDto
import com.nuvio.tv.data.remote.dto.trakt.TraktRatingsRequestDto
import com.nuvio.tv.data.repository.TraktAuthService
import com.nuvio.tv.data.repository.TraktEpisodeMappingService
import com.nuvio.tv.data.repository.TraktEpisodeResolution
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@Singleton
class TraktRatings @Inject constructor(
    private val api: TraktApi,
    private val authService: TraktAuthService,
    private val syncRepository: TraktSyncRepository,
    private val episodeMappingService: TraktEpisodeMappingService,
    private val profiles: ProfileManager
) : TrackingRatingProvider {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val traktEpisodes = ConcurrentHashMap<String, Pair<Int, Int>>()
    private val resolving = ConcurrentHashMap.newKeySet<String>()
    private val resolvedVersion = MutableStateFlow(0)

    override val providerId = TrackingProviderId.TRAKT
    override val changes: Flow<Any?> = combine(syncRepository.state, resolvedVersion) { state, version -> state to version }

    override fun supports(media: TrackingMediaReference): Boolean =
        media.traktIds() != null && (media.episode == null || media.episode.season != null)

    override fun rating(media: TrackingMediaReference): Double? {
        val ratings = syncRepository.state.value.snapshot.ratings ?: return null
        val ids = media.traktIds()?.toSyncIds() ?: return null
        val type = media.ratingType()
        val episode = if (type == TraktRatingType.EPISODE) {
            knownTraktEpisode(media) ?: return null
        } else {
            null
        }
        return ratings.firstOrNull { it.matches(type, ids, episode?.first, episode?.second) }?.rating?.toDouble()
    }

    override suspend fun rate(profileId: Int, media: TrackingMediaReference, rating: Int?): TrackingMutationResult {
        if (profileId != profiles.activeProfileId.value) return notFound()
        syncRepository.ensureLoaded()
        val ids = media.traktIds() ?: return notFound()
        val syncIds = ids.toSyncIds() ?: return notFound()
        val type = media.ratingType()
        val episode = if (type == TraktRatingType.EPISODE) resolveTraktEpisode(media) ?: return notFound() else null
        val body = ratingRequest(type, ids, rating, episode)
        val succeeded = if (rating == null) {
            val response = authService.executeAuthorizedWriteRequest { auth -> api.removeRatings(auth, body) }
            response?.isSuccessful == true && response.body()?.notFound.isEmpty()
        } else {
            val response = authService.executeAuthorizedWriteRequest { auth -> api.addRatings(auth, body) }
            val added = response?.body()?.added
            response?.isSuccessful == true &&
                response.body()?.notFound.isEmpty() &&
                (added?.movies ?: 0) + (added?.shows ?: 0) + (added?.episodes ?: 0) > 0
        }
        if (!succeeded) return notFound()
        syncRepository.commit(
            TraktMutationReceipt.RatingChanged(
                type = type,
                media = TraktSyncMedia(syncIds, media.title, media.year),
                rating = rating,
                ratedAtMs = System.currentTimeMillis(),
                season = episode?.first,
                number = episode?.second
            )
        )
        syncRepository.refreshAsync(TrackingRefreshIntent.INVALIDATED)
        return TrackingMutationResult(attemptedCount = 1, addedCount = if (rating == null) 0 else 1)
    }

    override fun onEnabled() {
        syncRepository.refreshAsync(TrackingRefreshIntent.INVALIDATED)
    }

    private fun knownTraktEpisode(media: TrackingMediaReference): Pair<Int, Int>? {
        val key = episodeKey(media) ?: return null
        traktEpisodes[key]?.let { return it }
        if (resolving.add(key)) {
            scope.launch {
                try {
                    resolveTraktEpisode(media)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                } finally {
                    resolving.remove(key)
                }
            }
        }
        return null
    }

    private suspend fun resolveTraktEpisode(media: TrackingMediaReference): Pair<Int, Int>? {
        val episode = media.episode ?: return null
        val season = episode.season ?: return null
        val key = episodeKey(media) ?: return null
        traktEpisodes[key]?.let { return it }
        val contentId = media.catalog?.contentId ?: media.ids.imdb
        val resolution = contentId?.let {
            episodeMappingService.resolveTraktEpisode(
                contentId = it,
                contentType = media.catalog?.contentType ?: "series",
                videoId = media.catalog?.videoId,
                season = season,
                episode = episode.number,
                episodeTitle = episode.title
            )
        } ?: TraktEpisodeResolution.Unchanged
        val resolved = when (resolution) {
            TraktEpisodeResolution.Unchanged -> season to episode.number
            is TraktEpisodeResolution.Mapped -> resolution.entry.season to resolution.entry.episode
            TraktEpisodeResolution.Unavailable -> return null
        }
        traktEpisodes[key] = resolved
        resolvedVersion.update { it + 1 }
        return resolved
    }

    private fun episodeKey(media: TrackingMediaReference): String? {
        val episode = media.episode ?: return null
        return listOf(
            profiles.activeProfileId.value,
            media.stableKey,
            media.catalog?.videoId.orEmpty(),
            episode.season ?: return null,
            episode.number
        ).joinToString("|")
    }

    private fun notFound() = TrackingMutationResult(attemptedCount = 1, notFoundCount = 1)
}

private fun TrackingMediaReference.ratingType(): TraktRatingType = when {
    episode != null -> TraktRatingType.EPISODE
    kind == TrackingMediaKind.MOVIE -> TraktRatingType.MOVIE
    else -> TraktRatingType.SHOW
}

private fun TrackingMediaReference.traktIds(): TraktIdsDto? =
    TraktIdsDto(
        trakt = ids.trakt?.toInt(),
        imdb = ids.imdb?.takeIf(String::isNotBlank),
        tmdb = ids.tmdb?.toInt(),
        tvdb = ids.tvdb?.toIntOrNull()
    ).takeIf { it.trakt != null || it.imdb != null || it.tmdb != null || it.tvdb != null }

private fun ratingRequest(
    type: TraktRatingType,
    ids: TraktIdsDto,
    rating: Int?,
    episode: Pair<Int, Int>?
): TraktRatingsRequestDto = when (type) {
    TraktRatingType.MOVIE -> TraktRatingsRequestDto(movies = listOf(TraktRatingMediaDto(ids = ids, rating = rating)))
    TraktRatingType.SHOW -> TraktRatingsRequestDto(shows = listOf(TraktRatingMediaDto(ids = ids, rating = rating)))
    TraktRatingType.EPISODE -> {
        val (season, number) = requireNotNull(episode)
        TraktRatingsRequestDto(
            shows = listOf(
                TraktRatingMediaDto(
                    ids = ids,
                    seasons = listOf(TraktRatingSeasonDto(season, listOf(TraktRatingEpisodeDto(number, rating))))
                )
            )
        )
    }
}

private fun TraktHistoryAddNotFoundDto?.isEmpty(): Boolean =
    this == null || movies.isNullOrEmpty() && shows.isNullOrEmpty() && seasons.isNullOrEmpty() && episodes.isNullOrEmpty()

private fun TraktHistoryRemoveNotFoundDto?.isEmpty(): Boolean =
    this == null || movies.isNullOrEmpty() && shows.isNullOrEmpty() && seasons.isNullOrEmpty() && episodes.isNullOrEmpty()
