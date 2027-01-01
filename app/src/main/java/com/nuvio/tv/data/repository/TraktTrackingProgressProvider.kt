package com.nuvio.tv.data.repository

import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.tracking.TrackingProgressProvider
import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.TraktAuthDataStore
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.data.trakt.TraktHistoryService
import com.nuvio.tv.data.trakt.TraktSyncRepository
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.model.WatchedItem
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class TraktTrackingProgressProvider @Inject constructor(
    private val syncRepository: TraktSyncRepository,
    private val historyService: TraktHistoryService,
    private val episodeMappingService: TraktEpisodeMappingService,
    private val layoutPreferences: LayoutPreferenceDataStore,
    private val profileManager: ProfileManager,
    private val mappingStorage: TraktEpisodeMappingStorage,
    settingsDataStore: TraktSettingsDataStore,
    authDataStore: TraktAuthDataStore
) : TrackingProgressProvider {
    private val addonEpisodes = ConcurrentHashMap<String, AddonEpisode>()
    private val mappingSemaphore = Semaphore(MAPPING_CONCURRENCY)
    private val storedMappingProfiles = ConcurrentHashMap.newKeySet<Int>()
    private val storedMappingLock = Mutex()
    private val pendingMappingSaves = ConcurrentHashMap.newKeySet<Int>()
    private val mappingSaveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override val providerId = TrackingProviderId.TRAKT
    override val isAuthenticated = authDataStore.isEffectivelyAuthenticated
    override val ownsCompletedHistoryProjection = true
    override val clearsLocalProgressOnSelection = true
    override val allProgress = combine(
        syncRepository.projection,
        settingsDataStore.continueWatchingDaysCap
    ) { projection, daysCap ->
        projection.progress.withinContinueWatchingWindow(daysCap, System.currentTimeMillis())
    }.distinctUntilChanged().inAddonNumbering().loadOnStart()
    override val remoteProgressLoaded = syncRepository.state.map { state ->
        state.hasLoaded && state.snapshot.isInitialized
    }.distinctUntilChanged()
    override val watchedMovieIds = syncRepository.projection.map { it.watchedMovieIds }.loadOnStart()
    override val nextUpSeeds = combine(
        syncRepository.projection,
        allProgress.map { items ->
            val now = System.currentTimeMillis()
            items.filter { progress ->
                progress.source == WatchProgress.SOURCE_TRAKT_HISTORY ||
                    progress.isRecentCompletedPlaybackSeed(now)
            }
        },
        layoutPreferences.nextUpFromFurthestEpisode
    ) { projection, recent, useFurthest ->
        mergeTrackingNextUpSeeds(projection.nextUp(useFurthest), recent, useFurthest)
    }.distinctUntilChanged()

    override fun episodeProgress(contentId: String): Flow<Map<Pair<Int, Int>, WatchProgress>> =
        syncRepository.projection.map { it.episodeProgress(contentId) }
            .distinctUntilChanged()
            .transformLatest { progress ->
                val items = progress.values.toList()
                loadStoredMappings(activeProfileId())
                emit(items.map(::withKnownAddonEpisode).toEpisodeMap())
                if (resolveAddonEpisodes(items)) emit(items.map(::withKnownAddonEpisode).toEpisodeMap())
            }
            .loadOnStart()

    override fun airedEpisodeOrder(contentId: String): Flow<List<Pair<Int, Int>>> = flowOf(emptyList())

    override fun isWatched(
        contentId: String,
        videoId: String?,
        season: Int?,
        episode: Int?
    ): Flow<Boolean> = if (season != null && episode != null) {
        episodeProgress(contentId).map { progress -> progress[season to episode]?.isCompleted() == true }
            .distinctUntilChanged()
    } else {
        syncRepository.projection.map { it.isMovieWatched(contentId, videoId) }.loadOnStart()
    }

    override suspend fun watchedShowEpisodes(): Map<String, Set<Pair<Int, Int>>> {
        syncRepository.ensureLoaded()
        return syncRepository.projection.value.watchedShowEpisodes
    }

    override suspend fun showIdSiblings(): Map<String, Set<String>> {
        syncRepository.ensureLoaded()
        return syncRepository.projection.value.showIdSiblings
    }

    override suspend fun refresh(intent: TrackingRefreshIntent) = syncRepository.refresh(intent)

    override suspend fun removeProgress(contentId: String, season: Int?, episode: Int?) =
        historyService.removePlayback(contentId, season, episode)

    override fun applyOptimisticProgress(progress: WatchProgress, quiet: Boolean) = Unit

    override fun applyOptimisticRemoval(contentId: String, season: Int?, episode: Int?) = Unit

    override fun clearOptimistic() = Unit

    override fun retainsLocalProgress(contentId: String): Boolean =
        shouldRetainTraktLocalProgress(contentId)

    override fun retainsLocalWatchedEpisode(item: WatchedItem): Boolean =
        shouldRetainTraktLocalWatchedEpisode(item)

    override fun isHiddenFromProgress(contentId: String): Boolean =
        syncRepository.projection.value.isHidden(contentId)

    override fun continueWatchingCutoffEpochMs(daysCap: Int, nowEpochMs: Long): Long? =
        traktContinueWatchingCutoffEpochMs(daysCap, nowEpochMs)

    override fun shouldUseAsNextUpSeed(progress: WatchProgress, nowEpochMs: Long): Boolean =
        shouldUseTraktNextUpSeed(progress, nowEpochMs)

    override fun normalizeParentContentId(parentContentId: String, videoId: String?): String =
        resolveEffectiveContentId(parentContentId, videoId)

    override suspend fun prepareNextUpSeed(progress: WatchProgress): WatchProgress {
        val season = progress.season ?: return progress
        val episode = progress.episode ?: return progress
        val addon = addonEpisode(progress.contentId, season, episode, progress.episodeTitle) ?: return progress
        return progress.copy(
            season = addon.season,
            episode = addon.episode,
            videoId = addon.videoId ?: progress.videoId
        )
    }

    private fun Flow<List<WatchProgress>>.inAddonNumbering(): Flow<List<WatchProgress>> =
        transformLatest { items ->
            loadStoredMappings(activeProfileId())
            emit(items.map(::withKnownPlaybackEpisode))
            if (resolveAddonEpisodes(items.filterNot { it.isCompleted() })) emit(items.map(::withKnownPlaybackEpisode))
        }

    private fun withKnownPlaybackEpisode(progress: WatchProgress): WatchProgress =
        if (progress.isCompleted()) progress else withKnownAddonEpisode(progress)

    private suspend fun resolveAddonEpisodes(items: List<WatchProgress>): Boolean {
        loadStoredMappings(activeProfileId())
        val pending = items.filter { progress ->
            val season = progress.season ?: return@filter false
            val episode = progress.episode ?: return@filter false
            !addonEpisodes.containsKey(addonEpisodeKey(progress.contentId, season, episode))
        }
        if (pending.isEmpty()) return false
        val resolved = coroutineScope {
            pending.map { progress ->
                async {
                    mappingSemaphore.withPermit {
                        addonEpisode(progress.contentId, progress.season!!, progress.episode!!, progress.episodeTitle)
                    }
                }
            }.awaitAll()
        }
        return resolved.any { it != null }
    }

    private suspend fun addonEpisode(
        contentId: String,
        season: Int,
        episode: Int,
        episodeTitle: String?
    ): EpisodeMappingEntry? {
        val profileId = activeProfileId()
        loadStoredMappings(profileId)
        val key = addonEpisodeKey(profileId, contentId, season, episode)
        addonEpisodes[key]?.let { return it.entry }
        val resolution = try {
            episodeMappingService.resolveAddonEpisode(
                contentId = contentId,
                contentType = "series",
                season = season,
                episode = episode,
                episodeTitle = episodeTitle
            )
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            return null
        }
        val entry = when (resolution) {
            AddonEpisodeResolution.Unavailable -> return null
            AddonEpisodeResolution.Unchanged -> null
            is AddonEpisodeResolution.Mapped -> resolution.entry
        }
        addonEpisodes[key] = AddonEpisode(
            profileId = profileId,
            contentId = contentId.trim(),
            season = season,
            episode = episode,
            entry = entry,
            resolvedAtMs = System.currentTimeMillis()
        )
        scheduleMappingSave(profileId)
        return entry
    }

    private suspend fun loadStoredMappings(profileId: Int) {
        if (profileId in storedMappingProfiles) return
        storedMappingLock.withLock {
            if (profileId in storedMappingProfiles) return
            val stored = try {
                mappingStorage.load(profileId)?.let { mappingJson.decodeFromString(StoredAddonEpisodes.serializer(), it) }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
            val cutoff = System.currentTimeMillis() - MAPPING_MAX_AGE_MS
            stored?.takeIf { it.version == MAPPING_STORAGE_VERSION }?.episodes.orEmpty()
                .filter { it.resolvedAtMs >= cutoff }
                .forEach { item ->
                    addonEpisodes.putIfAbsent(
                        addonEpisodeKey(profileId, item.contentId, item.season, item.episode),
                        item.toAddonEpisode(profileId)
                    )
                }
            storedMappingProfiles += profileId
        }
    }

    private fun scheduleMappingSave(profileId: Int) {
        if (!pendingMappingSaves.add(profileId)) return
        mappingSaveScope.launch {
            delay(MAPPING_SAVE_DELAY_MS)
            pendingMappingSaves.remove(profileId)
            val episodes = addonEpisodes.values
                .filter { it.profileId == profileId }
                .sortedByDescending { it.resolvedAtMs }
                .take(MAX_STORED_MAPPINGS)
                .map { it.toStored() }
            try {
                mappingStorage.save(
                    profileId,
                    mappingJson.encodeToString(
                        StoredAddonEpisodes.serializer(),
                        StoredAddonEpisodes(MAPPING_STORAGE_VERSION, episodes)
                    )
                )
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
            }
        }
    }

    private fun activeProfileId(): Int = profileManager.activeProfileId.value

    private fun withKnownAddonEpisode(progress: WatchProgress): WatchProgress {
        val season = progress.season ?: return progress
        val episode = progress.episode ?: return progress
        val addon = addonEpisodes[addonEpisodeKey(progress.contentId, season, episode)]?.entry ?: return progress
        return progress.copy(
            season = addon.season,
            episode = addon.episode,
            episodeTitle = addon.title ?: progress.episodeTitle,
            videoId = addon.videoId ?: "${progress.contentId}:${addon.season}:${addon.episode}"
        )
    }

    private fun <T> Flow<T>.loadOnStart(): Flow<T> = onStart {
        syncRepository.ensureLoaded()
        syncRepository.refreshAsync(TrackingRefreshIntent.AUTOMATIC)
    }.distinctUntilChanged()

    private fun addonEpisodeKey(contentId: String, season: Int, episode: Int): String =
        addonEpisodeKey(activeProfileId(), contentId, season, episode)

    private fun addonEpisodeKey(profileId: Int, contentId: String, season: Int, episode: Int): String =
        "$profileId|${contentId.trim()}|$season|$episode"

    private data class AddonEpisode(
        val profileId: Int,
        val contentId: String,
        val season: Int,
        val episode: Int,
        val entry: EpisodeMappingEntry?,
        val resolvedAtMs: Long
    )

    private fun AddonEpisode.toStored() = StoredAddonEpisode(
        contentId = contentId,
        season = season,
        episode = episode,
        resolvedAtMs = resolvedAtMs,
        addonSeason = entry?.season,
        addonEpisode = entry?.episode,
        title = entry?.title,
        videoId = entry?.videoId,
        airedAtMs = entry?.airedAtMs
    )

    private fun StoredAddonEpisode.toAddonEpisode(profileId: Int) = AddonEpisode(
        profileId = profileId,
        contentId = contentId,
        season = season,
        episode = episode,
        entry = if (addonSeason != null && addonEpisode != null) {
            EpisodeMappingEntry(
                season = addonSeason,
                episode = addonEpisode,
                title = title,
                videoId = videoId,
                airedAtMs = airedAtMs
            )
        } else {
            null
        },
        resolvedAtMs = resolvedAtMs
    )

    @Serializable
    private data class StoredAddonEpisodes(
        val version: Int = 0,
        val episodes: List<StoredAddonEpisode> = emptyList()
    )

    @Serializable
    private data class StoredAddonEpisode(
        val contentId: String,
        val season: Int,
        val episode: Int,
        val resolvedAtMs: Long,
        val addonSeason: Int? = null,
        val addonEpisode: Int? = null,
        val title: String? = null,
        val videoId: String? = null,
        val airedAtMs: Long? = null
    )

    private companion object {
        val MAPPING_CONCURRENCY = maxOf(2, minOf(Runtime.getRuntime().availableProcessors() * 2, 16))
        const val MAPPING_STORAGE_VERSION = 1
        const val MAPPING_MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000
        const val MAPPING_SAVE_DELAY_MS = 1_000L
        const val MAX_STORED_MAPPINGS = 5_000
        val mappingJson = Json { ignoreUnknownKeys = true; encodeDefaults = false; explicitNulls = false }
    }
}



private fun List<WatchProgress>.toEpisodeMap(): Map<Pair<Int, Int>, WatchProgress> =
    mapNotNull { progress ->
        val season = progress.season ?: return@mapNotNull null
        val episode = progress.episode ?: return@mapNotNull null
        (season to episode) to progress
    }.toMap()

internal fun List<WatchProgress>.withinContinueWatchingWindow(daysCap: Int, nowEpochMs: Long): List<WatchProgress> {
    val cutoff = traktContinueWatchingCutoffEpochMs(daysCap, nowEpochMs)
    var historyCount = 0
    return filter { progress ->
        if (cutoff != null && progress.lastWatched < cutoff) return@filter false
        if (progress.source != WatchProgress.SOURCE_TRAKT_HISTORY) return@filter true
        historyCount += 1
        historyCount <= MAX_RECENT_HISTORY_SHOWS
    }
}

private const val MAX_RECENT_HISTORY_SHOWS = 300

internal fun shouldRetainTraktLocalProgress(contentId: String): Boolean =
    !isTraktCompatibleId(contentId)

internal fun shouldRetainTraktLocalWatchedEpisode(item: WatchedItem): Boolean =
    item.season != null &&
        item.episode != null &&
        (item.contentType.equals("series", ignoreCase = true) ||
            item.contentType.equals("tv", ignoreCase = true))

internal fun traktContinueWatchingCutoffEpochMs(daysCap: Int, nowEpochMs: Long): Long? {
    if (daysCap == TraktSettingsDataStore.CONTINUE_WATCHING_DAYS_CAP_ALL) return null
    return nowEpochMs - daysCap.toLong() * 24L * 60L * 60L * 1_000L
}

internal fun shouldUseTraktNextUpSeed(progress: WatchProgress, nowEpochMs: Long): Boolean {
    if (!progress.isCompleted()) return false
    if (progress.source != WatchProgress.SOURCE_TRAKT_PLAYBACK) return true
    val explicitPercent = progress.progressPercent ?: return false
    if (explicitPercent < 95f) return false
    return nowEpochMs - progress.lastWatched in 0..3 * 60_000L
}

private fun WatchProgress.isRecentCompletedPlaybackSeed(nowEpochMs: Long): Boolean {
    if (!contentType.equals("series", ignoreCase = true)) return false
    if (!isCompleted() || source != WatchProgress.SOURCE_TRAKT_PLAYBACK) return false
    if (season == null || episode == null || season == 0) return false
    return nowEpochMs - lastWatched in 0..3 * 60_000L
}

private fun mergeTrackingNextUpSeeds(
    canonical: List<WatchProgress>,
    optimistic: List<WatchProgress>,
    useFurthest: Boolean
): List<WatchProgress> {
    val merged = linkedMapOf<String, WatchProgress>()
    canonical.forEach { seed -> merged[trackingNextUpKey(seed)] = seed }
    optimistic.forEach { seed ->
        val key = trackingNextUpKey(seed)
        val existing = merged[key]
        if (existing == null || shouldReplaceTrackingSeed(existing, seed, useFurthest)) {
            merged[key] = seed
        }
    }
    return merged.values.sortedByDescending(WatchProgress::lastWatched)
}

private fun trackingNextUpKey(progress: WatchProgress): String =
    progress.traktShowId?.let { "trakt_show:$it" } ?: progress.contentId.trim()

private fun shouldReplaceTrackingSeed(
    existing: WatchProgress,
    candidate: WatchProgress,
    useFurthest: Boolean
): Boolean {
    if (!useFurthest) return candidate.lastWatched >= existing.lastWatched
    val candidatePosition = (candidate.season ?: -1) to (candidate.episode ?: -1)
    val existingPosition = (existing.season ?: -1) to (existing.episode ?: -1)
    return candidatePosition.first > existingPosition.first ||
        candidatePosition.first == existingPosition.first &&
        (candidatePosition.second > existingPosition.second ||
            candidatePosition.second == existingPosition.second &&
            candidate.lastWatched >= existing.lastWatched)
}
