package com.nuvio.tv.data.repository

import android.util.Log
import com.nuvio.tv.data.remote.api.TraktApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

internal sealed interface TraktEpisodeResolution {
    data object Unchanged : TraktEpisodeResolution
    data class Mapped(val entry: EpisodeMappingEntry) : TraktEpisodeResolution
    data object Unavailable : TraktEpisodeResolution
}

internal sealed interface AddonEpisodeResolution {
    data object Unchanged : AddonEpisodeResolution
    data class Mapped(val entry: EpisodeMappingEntry) : AddonEpisodeResolution
    data object Unavailable : AddonEpisodeResolution
}

@Singleton
class TraktEpisodeMappingService @Inject constructor(
    private val traktApi: TraktApi,
    private val traktAuthService: TraktAuthService,
    private val addonEpisodeListService: AddonEpisodeListService
) {
    companion object {
        private const val TAG = "TraktEpMapSvc"
    }

    internal suspend fun isTraktAuthenticated(): Boolean =
        traktAuthService.getCurrentAuthState().isAuthenticated

    private val cacheMutex = Mutex()
    private val mappingCache = mutableMapOf<String, EpisodeMappingEntry>()
    private val traktEpisodesCache = mutableMapOf<String, List<EpisodeMappingEntry>>()
    private val reverseMappingCache = mutableMapOf<String, EpisodeMappingEntry>()
    private val traktEpisodesInFlight = mutableMapOf<String, CompletableDeferred<List<EpisodeMappingEntry>>>()

    internal suspend fun prefetchEpisodeMapping(
        contentId: String?,
        contentType: String?,
        videoId: String?,
        season: Int?,
        episode: Int?
    ): EpisodeMappingEntry? {
        return resolveEpisodeMapping(contentId, contentType, videoId, season, episode)
    }

    /**
     * Pre-fetches addon episode data for [contentIds] so that subsequent calls to
     * [resolveAddonEpisodeMapping] hit the cache. Limits concurrency to [concurrency].
     */
    internal suspend fun prefetchAddonEpisodes(
        contentIds: List<String>,
        concurrency: Int = 8
    ) = addonEpisodeListService.prefetch(contentIds, concurrency)

    internal suspend fun resolveAddonEpisodeMapping(
        contentId: String?,
        contentType: String?,
        season: Int?,
        episode: Int?,
        episodeTitle: String? = null
    ): EpisodeMappingEntry? =
        (resolveAddonEpisode(contentId, contentType, season, episode, episodeTitle) as? AddonEpisodeResolution.Mapped)?.entry

    internal suspend fun resolveAddonEpisode(
        contentId: String?,
        contentType: String?,
        season: Int?,
        episode: Int?,
        episodeTitle: String? = null
    ): AddonEpisodeResolution {
        if (!traktAuthService.getCurrentAuthState().isAuthenticated) return AddonEpisodeResolution.Unavailable

        val requestedSeason = season ?: return AddonEpisodeResolution.Unchanged
        val requestedEpisode = episode ?: return AddonEpisodeResolution.Unchanged
        val resolvedContentId = contentId?.takeIf { it.isNotBlank() } ?: return AddonEpisodeResolution.Unchanged
        val resolvedContentType = contentType?.takeIf { it.isNotBlank() } ?: return AddonEpisodeResolution.Unchanged
        val reverseKey = reverseCacheKey(
            contentId = resolvedContentId,
            contentType = resolvedContentType,
            season = requestedSeason,
            episode = requestedEpisode,
            title = episodeTitle
        )
        cacheMutex.withLock {
            reverseMappingCache[reverseKey]?.let { return AddonEpisodeResolution.Mapped(it) }
        }

        val addonEpisodes = getAddonEpisodes(resolvedContentId, resolvedContentType)
        if (addonEpisodes.isEmpty()) return AddonEpisodeResolution.Unavailable

        // Like the mobile app, only remap when the addon lacks this exact episode. Remapping
        // episodes the addon already has mis-maps long shows whose season counts differ
        // somewhere (e.g. The Daily Show), since the fallback is a whole-show index.
        val addonHasEpisode = addonEpisodes.any {
            it.season == requestedSeason && it.episode == requestedEpisode
        }

        val showLookupId = resolveShowLookupId(contentId = resolvedContentId, videoId = null)
            ?: return AddonEpisodeResolution.Unchanged
        val traktEpisodes = getTraktEpisodes(showLookupId)
        if (traktEpisodes.isEmpty()) return AddonEpisodeResolution.Unavailable
        if (addonHasEpisode && hasSameSeasonNumbers(addonEpisodes, traktEpisodes)) {
            return AddonEpisodeResolution.Unchanged
        }

        val mapped = reverseRemapEpisodeByTitleOrIndex(
            requestedSeason = requestedSeason,
            requestedEpisode = requestedEpisode,
            requestedTitle = episodeTitle,
            addonEpisodes = addonEpisodes,
            traktEpisodes = traktEpisodes
        ) ?: return AddonEpisodeResolution.Unchanged

        cacheMutex.withLock {
            reverseMappingCache[reverseKey] = mapped
        }
        return AddonEpisodeResolution.Mapped(mapped)
    }

    internal suspend fun getCachedEpisodeMapping(
        contentId: String?,
        contentType: String?,
        videoId: String?,
        season: Int?,
        episode: Int?
    ): EpisodeMappingEntry? {
        val key = cacheKey(contentId, contentType, videoId, season, episode) ?: return null
        return cacheMutex.withLock { mappingCache[key] }
    }

    internal suspend fun resolveEpisodeMapping(
        contentId: String?,
        contentType: String?,
        videoId: String?,
        season: Int?,
        episode: Int?,
        episodeTitle: String? = null
    ): EpisodeMappingEntry? =
        (resolveTraktEpisode(contentId, contentType, videoId, season, episode, episodeTitle)
            as? TraktEpisodeResolution.Mapped)?.entry

    internal suspend fun resolveTraktEpisode(
        contentId: String?,
        contentType: String?,
        videoId: String?,
        season: Int?,
        episode: Int?,
        episodeTitle: String? = null
    ): TraktEpisodeResolution {
        if (!traktAuthService.getCurrentAuthState().isAuthenticated) return TraktEpisodeResolution.Unchanged

        val key = cacheKey(contentId, contentType, videoId, season, episode) ?: return TraktEpisodeResolution.Unchanged
        cacheMutex.withLock {
            mappingCache[key]?.let { return TraktEpisodeResolution.Mapped(it) }
        }

        val requestedSeason = season ?: return TraktEpisodeResolution.Unchanged
        val requestedEpisode = episode ?: return TraktEpisodeResolution.Unchanged
        val resolvedContentId = contentId?.takeIf { it.isNotBlank() } ?: return TraktEpisodeResolution.Unchanged
        val resolvedContentType = contentType?.takeIf { it.isNotBlank() } ?: return TraktEpisodeResolution.Unchanged

        val addonEpisodes = getAddonEpisodes(resolvedContentId, resolvedContentType)
        if (addonEpisodes.isEmpty()) return TraktEpisodeResolution.Unavailable

        val showLookupId = resolveShowLookupId(contentId = resolvedContentId, videoId = videoId)
            ?: return TraktEpisodeResolution.Unchanged
        val traktEpisodes = getTraktEpisodes(showLookupId)
        if (traktEpisodes.isEmpty()) return TraktEpisodeResolution.Unavailable

        if (hasSameSeasonStructure(addonEpisodes, traktEpisodes)) {
            return TraktEpisodeResolution.Unchanged
        }

        // Writes (scrobbles, marking watched/unwatched) keep the addon's number when Trakt has
        // that exact episode, both list the same seasons and no unique title match says
        // otherwise, matching how reads keep Trakt's number when the addon has it. Episodes
        // Trakt lacks, and shows split into different seasons (anime), use the index.
        val mapped = remapEpisodeByTitleOrIndex(
            requestedSeason = requestedSeason,
            requestedEpisode = requestedEpisode,
            requestedVideoId = videoId,
            requestedTitle = episodeTitle,
            addonEpisodes = addonEpisodes,
            traktEpisodes = traktEpisodes,
            preferSameNumberOverIndex = hasSameSeasonNumbers(addonEpisodes, traktEpisodes)
        ) ?: return TraktEpisodeResolution.Unavailable

        cacheMutex.withLock {
            mappingCache[key] = mapped
        }
        return TraktEpisodeResolution.Mapped(mapped)
    }

    private suspend fun getAddonEpisodes(
        contentId: String,
        contentType: String
    ): List<EpisodeMappingEntry> = addonEpisodeListService.episodes(contentId, contentType)

    private suspend fun getTraktEpisodes(showLookupId: String): List<EpisodeMappingEntry> {
        val deferred = CompletableDeferred<List<EpisodeMappingEntry>>()
        val pending = cacheMutex.withLock {
            traktEpisodesCache[showLookupId]?.let { return it }
            traktEpisodesInFlight.getOrPut(showLookupId) { deferred }
        }
        if (pending !== deferred) return pending.await()

        var episodes = emptyList<EpisodeMappingEntry>()
        try {
            episodes = fetchTraktEpisodes(showLookupId)
            return episodes
        } finally {
            withContext(NonCancellable) {
                cacheMutex.withLock {
                    if (episodes.isNotEmpty()) {
                        traktEpisodesCache[showLookupId] = episodes
                    }
                    traktEpisodesInFlight.remove(showLookupId)
                    deferred.complete(episodes)
                }
            }
        }
    }

    private suspend fun fetchTraktEpisodes(showLookupId: String): List<EpisodeMappingEntry> {
        val seasonsResponse = traktAuthService.executeAuthorizedRequest { authHeader ->
            traktApi.getShowSeasons(
                authorization = authHeader,
                id = showLookupId,
                extended = "full,episodes"
            )
        } ?: return emptyList()
        if (!seasonsResponse.isSuccessful) {
            Log.w(
                TAG,
                "getTraktEpisodes: seasons request failed code=${seasonsResponse.code()} id=$showLookupId"
            )
            return emptyList()
        }

        return seasonsResponse.body()
            .orEmpty()
            .asSequence()
            .filter { (it.number ?: 0) > 0 }
            .sortedBy { it.number }
            .flatMap { seasonDto ->
                seasonDto.episodes.orEmpty().asSequence()
                    .mapNotNull { episodeDto ->
                        val seasonNumber = episodeDto.season ?: seasonDto.number ?: return@mapNotNull null
                        val episodeNumber = episodeDto.number ?: return@mapNotNull null
                        EpisodeMappingEntry(
                            season = seasonNumber,
                            episode = episodeNumber,
                            title = episodeDto.title,
                            airedAtMs = parseEpisodeAiredAtMs(episodeDto.firstAired)
                        )
                    }
            }
            .toList()
    }

    private fun cacheKey(
        contentId: String?,
        contentType: String?,
        videoId: String?,
        season: Int?,
        episode: Int?
    ): String? {
        val resolvedContentId = contentId?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val resolvedContentType = contentType?.trim()?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
        val resolvedSeason = season ?: return null
        val resolvedEpisode = episode ?: return null
        val resolvedVideoId = videoId?.trim().orEmpty()
        return "$resolvedContentType|$resolvedContentId|$resolvedVideoId|$resolvedSeason|$resolvedEpisode"
    }

    private fun reverseCacheKey(
        contentId: String,
        contentType: String,
        season: Int,
        episode: Int,
        title: String?
    ): String {
        val normalizedTitle = title?.trim()?.lowercase().orEmpty()
        return "reverse|${contentType.trim().lowercase()}|${contentId.trim()}|$season|$episode|$normalizedTitle"
    }

    private fun resolveShowLookupId(contentId: String?, videoId: String?): String? {
        val contentIds = toTraktIds(parseContentIds(contentId))
        if (contentIds.hasAnyId()) {
            return when {
                !contentIds.imdb.isNullOrBlank() -> contentIds.imdb
                contentIds.trakt != null -> contentIds.trakt.toString()
                !contentIds.slug.isNullOrBlank() -> contentIds.slug
                else -> null
            }
        }

        val videoIds = toTraktIds(parseContentIds(videoId))
        return when {
            !videoIds.imdb.isNullOrBlank() -> videoIds.imdb
            videoIds.trakt != null -> videoIds.trakt.toString()
            !videoIds.slug.isNullOrBlank() -> videoIds.slug
            else -> null
        }
    }
}
