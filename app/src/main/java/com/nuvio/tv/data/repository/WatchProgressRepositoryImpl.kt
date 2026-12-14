package com.nuvio.tv.data.repository

import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.sync.WatchProgressSyncService
import com.nuvio.tv.core.sync.WatchStateMutationStore
import com.nuvio.tv.core.sync.WatchedItemsSyncService
import android.os.SystemClock
import android.util.Log
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.data.local.WatchProgressSource
import com.nuvio.tv.data.local.WatchProgressPreferences
import com.nuvio.tv.data.local.WatchedItemsPreferences
import com.nuvio.tv.data.mediaserver.ServerItemRef
import com.nuvio.tv.data.mediaserver.ServerWatchMark
import com.nuvio.tv.data.mediaserver.ServerWatched
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.model.WatchedItem
import com.nuvio.tv.domain.model.WatchedMutationKey
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.core.tracking.TrackingHistoryItem
import com.nuvio.tv.core.tracking.TrackingHistoryWriter
import com.nuvio.tv.core.tracking.TrackingHistoryWriterRegistry
import com.nuvio.tv.core.tracking.TrackingMediaKind
import com.nuvio.tv.core.tracking.TrackingMediaReference
import com.nuvio.tv.core.tracking.TrackingProgressProvider
import com.nuvio.tv.core.tracking.TrackingProgressProviderRegistry
import com.nuvio.tv.core.tracking.mergeProgressProjectionWithRetainedLocal
import com.nuvio.tv.core.tracking.mergeWatchedEpisodeProjection
import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import com.nuvio.tv.core.tracking.buildTrackingMediaReference
import com.nuvio.tv.core.tracking.effectiveWatchProgressSource
import com.nuvio.tv.core.tracking.localCompletionThresholdFor
import kotlinx.coroutines.CancellationException
import com.nuvio.tv.core.tracking.providerId
import com.nuvio.tv.domain.repository.MetaRepository
import com.nuvio.tv.domain.repository.WatchProgressRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.async
import javax.inject.Inject
import javax.inject.Singleton

private const val REMOTE_PROGRESS_WRITE_DEDUP_WINDOW_MS = 5_000L

private data class RemoteProgressWriteKey(
    val profileId: Int,
    val progressKey: String
)

private data class RemoteProgressWrite(
    val progress: WatchProgress,
    val sentAtMs: Long
)

internal class RemoteProgressWriteDeduplicator(
    private val windowMs: Long = REMOTE_PROGRESS_WRITE_DEDUP_WINDOW_MS
) {
    private val lock = Any()
    private val recentWrites = mutableMapOf<RemoteProgressWriteKey, RemoteProgressWrite>()

    fun shouldSend(
        profileId: Int,
        progressKey: String,
        progress: WatchProgress,
        nowMs: Long
    ): Boolean = synchronized(lock) {
        recentWrites.entries.removeAll { (_, write) ->
            val elapsedMs = nowMs - write.sentAtMs
            elapsedMs < 0L || elapsedMs >= windowMs
        }
        val key = RemoteProgressWriteKey(profileId, progressKey)
        val normalizedProgress = progress.copy(lastWatched = 0L)
        if (recentWrites[key]?.progress == normalizedProgress) {
            return@synchronized false
        }
        recentWrites[key] = RemoteProgressWrite(normalizedProgress, nowMs)
        true
    }
}

internal fun resolveProviderEpisodeProgress(
    contentId: String,
    season: Int,
    episode: Int,
    episodeProgress: Map<Pair<Int, Int>, WatchProgress>,
    allProgress: List<WatchProgress>
): WatchProgress? {
    val liveProgress = allProgress
        .asSequence()
        .filter { progress ->
            progress.contentId.equals(contentId, ignoreCase = true) &&
                progress.season == season &&
                progress.episode == episode
        }
        .maxByOrNull(WatchProgress::lastWatched)
    return listOfNotNull(episodeProgress[season to episode], liveProgress)
        .maxByOrNull(WatchProgress::lastWatched)
}

@Singleton
@OptIn(ExperimentalCoroutinesApi::class)
class WatchProgressRepositoryImpl(
    private val watchProgressPreferences: WatchProgressPreferences,
    private val traktSettingsDataStore: TraktSettingsDataStore,
    private val layoutPreferenceDataStore: com.nuvio.tv.data.local.LayoutPreferenceDataStore,
    private val watchProgressSyncService: WatchProgressSyncService,
    private val watchedItemsPreferences: WatchedItemsPreferences,
    private val watchedItemsSyncService: WatchedItemsSyncService,
    private val authManager: AuthManager,
    private val metaRepository: MetaRepository,
    private val tmdbService: TmdbService,
    private val profileManager: com.nuvio.tv.core.profile.ProfileManager,
    private val trackingProgressProviders: TrackingProgressProviderRegistry,
    private val trackingHistoryWriters: TrackingHistoryWriterRegistry,
    private val mutationStore: WatchStateMutationStore,
    private val serverWatched: ServerWatched,
    private val addonEventDispatcher: AddonEventDispatcher,
    syncDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO,
) : WatchProgressRepository {
    @Inject
    constructor(
        watchProgressPreferences: WatchProgressPreferences,
        traktSettingsDataStore: TraktSettingsDataStore,
        layoutPreferenceDataStore: com.nuvio.tv.data.local.LayoutPreferenceDataStore,
        watchProgressSyncService: WatchProgressSyncService,
        watchedItemsPreferences: WatchedItemsPreferences,
        watchedItemsSyncService: WatchedItemsSyncService,
        authManager: AuthManager,
        metaRepository: MetaRepository,
        tmdbService: TmdbService,
        profileManager: com.nuvio.tv.core.profile.ProfileManager,
        trackingProgressProviders: TrackingProgressProviderRegistry,
        trackingHistoryWriters: TrackingHistoryWriterRegistry,
        mutationStore: WatchStateMutationStore,
        serverWatched: ServerWatched,
        addonEventDispatcher: AddonEventDispatcher,
    ) : this(
        watchProgressPreferences = watchProgressPreferences,
        traktSettingsDataStore = traktSettingsDataStore,
        layoutPreferenceDataStore = layoutPreferenceDataStore,
        watchProgressSyncService = watchProgressSyncService,
        watchedItemsPreferences = watchedItemsPreferences,
        watchedItemsSyncService = watchedItemsSyncService,
        authManager = authManager,
        metaRepository = metaRepository,
        tmdbService = tmdbService,
        profileManager = profileManager,
        trackingProgressProviders = trackingProgressProviders,
        trackingHistoryWriters = trackingHistoryWriters,
        mutationStore = mutationStore,
        serverWatched = serverWatched,
        addonEventDispatcher = addonEventDispatcher,
        syncDispatcher = Dispatchers.IO
    )

    companion object {
        private const val TAG = "WatchProgressRepo"
        private const val METADATA_MAX_ATTEMPTS = 3
    }

    private data class EpisodeMetadata(
        val title: String?,
        val thumbnail: String?,
        val runtimeMs: Long = 0L
    )

    private data class ContentMetadata(
        val name: String?,
        val poster: String?,
        val backdrop: String?,
        val logo: String?,
        val episodes: Map<Pair<Int, Int>, EpisodeMetadata>,
        val runtimeMs: Long = 0L
    )

    private data class ProfileContentKey(
        val profileId: Int,
        val contentId: String
    )

    private val syncScope = CoroutineScope(SupervisorJob() + syncDispatcher)
    private val hydratedProgressKeys = mutableSetOf<ProfileContentKey>()
    private data class MetadataAttempt(val count: Int, val lastAttemptEpochMs: Long)
    private val metadataAttempts = mutableMapOf<ProfileContentKey, MetadataAttempt>()
    internal var metadataRetryWindowMs = 2_000L
    internal var metadataClock: () -> Long = System::currentTimeMillis
    private var lastHydratedProfileId: Int? = null
    private val syncJobs = mutableMapOf<Int, Job>()
    private val syncJobsLock = Any()
    private val trackerHistoryLock = Any()
    private var lastTrackerHistoryWrite: Job? = null
    private val remoteProgressWriteDeduplicator = RemoteProgressWriteDeduplicator()
    var isSyncingFromRemote = false
    var hasCompletedInitialPull = false
    var hasCompletedInitialWatchedItemsPull = false

    private val metadataState = MutableStateFlow<Map<String, ContentMetadata>>(emptyMap())
    private val optimisticContinueWatchingUpdates = MutableSharedFlow<WatchProgress>(
        replay = 1,
        extraBufferCapacity = 16
    )
    // Optimistic watched-movie toggles, keyed by the profile that made them.
    private val optimisticWatchedMovieAdditions = MutableStateFlow<Map<Int, Set<String>>>(emptyMap())
    private val optimisticWatchedMovieRemovals = MutableStateFlow<Map<Int, Set<String>>>(emptyMap())
    private val metadataMutex = Mutex()
    private val inFlightMetadataKeys = mutableSetOf<ProfileContentKey>()
    private val metadataHydrationLimit = 30

    private fun triggerRemoteSync(profileId: Int) {
        if (isSyncingFromRemote) return
        if (!hasCompletedInitialPull) return
        if (!authManager.isAuthenticated) return
        synchronized(syncJobsLock) {
            syncJobs.remove(profileId)?.cancel()
            syncJobs[profileId] = syncScope.launch {
                delay(2000)
                withContext(NonCancellable) {
                    watchProgressSyncService.pushToRemote(profileId)
                }
            }
        }
    }

    private fun triggerWatchedItemsSync(
        items: Collection<WatchedItem>,
        profileId: Int
    ) {
        if (items.isEmpty()) return
        triggerWatchedItemsSync(profileId)
    }

    private fun triggerWatchedItemsSync(profileId: Int) {
        if (isSyncingFromRemote) return
        if (!hasCompletedInitialWatchedItemsPull) return
        if (!authManager.isAuthenticated) return
        syncScope.launch {
            withContext(NonCancellable) {
                watchedItemsSyncService.pushToRemote(profileId)
            }
        }
    }

    private fun canAttemptMetadata(key: ProfileContentKey, now: Long = metadataClock()): Boolean =
        synchronized(metadataAttempts) {
            val attempt = metadataAttempts[key] ?: return true
            if (attempt.count >= METADATA_MAX_ATTEMPTS) return false
            now - attempt.lastAttemptEpochMs >= (metadataRetryWindowMs * attempt.count)
        }

    private fun recordMetadataAttempt(key: ProfileContentKey, now: Long = metadataClock()) {
        synchronized(metadataAttempts) {
            val current = metadataAttempts[key]
            val nextCount = (current?.count ?: 0) + 1
            metadataAttempts[key] = MetadataAttempt(count = nextCount, lastAttemptEpochMs = now)
        }
    }

    private fun hydrateMetadata(progressList: List<WatchProgress>, profileId: Int) {
        val sorted = progressList.sortedByDescending { it.lastWatched }
        val uniqueByContent = linkedMapOf<String, WatchProgress>()
        sorted.forEach { progress ->
            if (uniqueByContent.size < metadataHydrationLimit) {
                uniqueByContent.putIfAbsent(progress.contentId, progress)
            }
        }

        uniqueByContent.values.forEach { progress ->
            val contentId = progress.contentId
            if (contentId.isBlank()) return@forEach
            val key = ProfileContentKey(profileId, contentId)
            if (metadataState.value.containsKey(contentId)) return@forEach
            if (!canAttemptMetadata(key)) return@forEach

            syncScope.launch {
                val shouldFetch = metadataMutex.withLock {
                    if (profileManager.activeProfileId.value != profileId) return@withLock false
                    if (metadataState.value.containsKey(contentId)) return@withLock false
                    if (inFlightMetadataKeys.contains(key)) return@withLock false
                    if (synchronized(hydratedProgressKeys) { key in hydratedProgressKeys }) return@withLock false
                    if (!canAttemptMetadata(key)) return@withLock false
                    inFlightMetadataKeys.add(key)
                    recordMetadataAttempt(key)
                    true
                }
                if (!shouldFetch) return@launch

                try {
                    val metadata = fetchContentMetadata(
                        contentId = contentId,
                        contentType = progress.contentType
                    ) ?: return@launch
                    if (profileManager.activeProfileId.value != profileId) return@launch
                    synchronized(hydratedProgressKeys) {
                        hydratedProgressKeys.add(key)
                    }
                    synchronized(metadataAttempts) {
                        metadataAttempts.remove(key)
                    }
                    metadataState.update { current ->
                        current + (contentId to metadata)
                    }
                } finally {
                    metadataMutex.withLock {
                        inFlightMetadataKeys.remove(key)
                    }
                }
            }
        }
    }

    private suspend fun fetchContentMetadata(
        contentId: String,
        contentType: String
    ): ContentMetadata? {
        val typeCandidates = buildList {
            val normalized = contentType.lowercase()
            if (normalized.isNotBlank()) add(normalized)
            if (normalized in listOf("series", "tv")) {
                add("series")
                add("tv")
            } else {
                add("movie")
            }
        }.distinct()

        val idCandidates = buildList {
            add(contentId)
            if (contentId.startsWith("tmdb:")) add(contentId.substringAfter(':'))
            if (contentId.startsWith("trakt:")) add(contentId.substringAfter(':'))
        }.distinct()

        for (type in typeCandidates) {
            for (candidateId in idCandidates) {
                val result = withTimeoutOrNull(3500) {
                    metaRepository.getMetaFromPrimaryAddon(type = type, id = candidateId)
                        .first { it !is NetworkResult.Loading }
                } ?: continue

                val meta = (result as? NetworkResult.Success)?.data ?: continue
                val episodes = meta.videos
                    .mapNotNull { video ->
                        val season = video.season ?: return@mapNotNull null
                        val episode = video.episode ?: return@mapNotNull null
                        (season to episode) to EpisodeMetadata(
                            title = video.title,
                            thumbnail = video.thumbnail,
                            runtimeMs = (video.runtime ?: 0).toLong() * 60_000L
                        )
                    }
                    .toMap()

                return ContentMetadata(
                    name = meta.name,
                    poster = meta.poster,
                    backdrop = meta.backdropUrl,
                    logo = meta.logo,
                    episodes = episodes,
                    runtimeMs = parseRuntimeToMs(meta.runtime)
                )
            }
        }
        return null
    }

    private fun enrichWithMetadata(
        progress: WatchProgress,
        metadataMap: Map<String, ContentMetadata>
    ): WatchProgress {
        val metadata = metadataMap[progress.contentId] ?: return progress
        val episodeMeta = if (progress.season != null && progress.episode != null) {
            metadata.episodes[progress.season to progress.episode]
        } else {
            null
        }
        val shouldOverrideName = progress.name.isBlank() || progress.name == progress.contentId
        val backdrop = progress.backdrop
            ?: metadata.backdrop
            ?: episodeMeta?.thumbnail

        val episodeRuntimeMs = episodeMeta?.runtimeMs ?: 0L
        val runtimeMs = episodeRuntimeMs.takeIf { it > 0 } ?: metadata.runtimeMs

        return progress.copy(
            name = if (shouldOverrideName) metadata.name ?: progress.name else progress.name,
            poster = progress.poster ?: metadata.poster,
            backdrop = backdrop,
            logo = progress.logo ?: metadata.logo,
            duration = if (progress.duration > 0) progress.duration
                       else if (runtimeMs > 0) runtimeMs
                       else progress.duration,
            episodeTitle = progress.episodeTitle ?: episodeMeta?.title
        )
    }

    @OptIn(FlowPreview::class)
    private val progressProviderConnections = combine(
        trackingProgressProviders.providers().map { provider ->
            provider.isAuthenticated.map { authenticated -> provider.providerId to authenticated }
        }
    ) { states -> states.toMap() }
    @Volatile private var activeProgressProviderId: TrackingProviderId? = null

    private val _activeProgressProviderState = MutableStateFlow<TrackingProgressProvider?>(null)
    private val activeProgressProviderState: StateFlow<TrackingProgressProvider?> =
        _activeProgressProviderState.asStateFlow()

    private val _progressProviderResolved = MutableStateFlow(false)
    override val progressProviderResolved: StateFlow<Boolean> = _progressProviderResolved.asStateFlow()

    /**
     * The progress provider [requestedSource] resolves to: the provider it names while that provider is
     * connected, else none. Hold back a disconnect briefly so a profile whose credentials are still
     * loading after a switch doesn't resolve to local progress.
     */
    @OptIn(FlowPreview::class)
    private fun progressProviderFor(requestedSource: Flow<WatchProgressSource>): Flow<TrackingProgressProvider?> =
        combine(
            requestedSource,
            progressProviderConnections
        ) { requested, connections ->
            val provider = effectiveWatchProgressSource(requested) { providerId -> connections[providerId] == true }
                .providerId
                ?.let(trackingProgressProviders::provider)
            val shouldDebounceNull = provider == null && requested.providerId != null
            provider to shouldDebounceNull
        }.debounce { (_, shouldDebounceNull) ->
            if (shouldDebounceNull) 100L else 0L
        }.map { (provider, _) ->
            provider
        }.distinctUntilChanged()

    private val activeProgressProviderSource: Flow<TrackingProgressProvider?> =
        progressProviderFor(traktSettingsDataStore.watchProgressSource)

    // Share the profile's own resolution so each Details wait doesn't restart the disconnect debounce.
    // Clear it on a switch, even if we switch back before the next profile resolves.
    private val resolvedProfileProvider = profileManager.activeProfileId.flatMapLatest { profileId ->
        progressProviderFor(traktSettingsDataStore.observeWatchProgressSource(profileId))
            .map { profileId to it }
            .onStart<Pair<Int, TrackingProgressProvider?>?> { emit(null) }
    }.stateIn(syncScope, SharingStarted.Eagerly, null)

    init {
        syncScope.launch {
            activeProgressProviderSource.collect { provider ->
                activeProgressProviderId = provider?.providerId
                _activeProgressProviderState.value = provider
                _progressProviderResolved.value = true
            }
        }
        syncScope.launch { acknowledgeReportedProviderMarks() }
    }

    /**
     * Ends a pending provider mark once the active provider reports the item as watched. From then
     * on the provider's data decides, so an unmark made through it elsewhere shows up here.
     */
    private suspend fun acknowledgeReportedProviderMarks() {
        activeProgressProviderState
            .flatMapLatest { provider -> provider?.let(::pendingMarksReportedBy) ?: emptyFlow() }
            .collect { (profileId, reported) ->
                runCatching { watchedItemsPreferences.acknowledgePendingProviderMarks(reported, profileId) }
                    .onFailure { error -> Log.w(TAG, "Failed to acknowledge provider-reported marks", error) }
            }
    }

    /** The active profile's pending provider marks that [provider] now reports as watched. */
    private fun pendingMarksReportedBy(provider: TrackingProgressProvider): Flow<Pair<Int, Set<String>>> =
        profileManager.activeProfileId.flatMapLatest { profileId ->
            combine(
                provider.reportedWatchedMovieIds,
                watchedItemsPreferences.observePendingProviderMarks(profileId)
            ) { reported, pending ->
                profileId to pending.filterTo(linkedSetOf()) { contentId -> contentId in reported }
            }
        }

    private fun activeProgressProviderFlow(): Flow<TrackingProgressProvider?> = activeProgressProviderState

    private fun profileProgressProviderFlow(profileId: Int): Flow<TrackingProgressProvider?> =
        profileManager.activeProfileId.flatMapLatest { activeProfileId ->
            if (activeProfileId == profileId) activeProgressProviderFlow() else flowOf(null)
        }

    private suspend fun activeProgressProvider(): TrackingProgressProvider? =
        activeProgressProviderFlow().first()

    private suspend fun connectedProgressProviders(): List<TrackingProgressProvider> =
        trackingProgressProviders.providers().filter { provider -> provider.isAuthenticated.first() }

    override fun observeRemoteProgressLoaded(): Flow<Boolean> {
        return activeProgressProviderFlow().flatMapLatest { provider ->
            provider?.remoteProgressLoaded ?: flowOf(true)
        }.distinctUntilChanged()
    }

    /**
     * The active provider state is [profileId]'s once it was resolved at least once and equals what
     * [profileId]'s own stored source resolves to. The state itself is resolved from the active-profile
     * source, which can still hold the previous profile's value right after a switch (or the default
     * profile's before the active profile is resolved); comparing it with [profileId]'s own resolution
     * keeps a wait for [profileId] from ending on that profile's provider.
     */
    override fun observeRemoteProgressLoaded(profileId: Int): Flow<Boolean> =
        combine(
            profileManager.activeProfileId,
            progressProviderResolved,
            activeProgressProviderState,
            resolvedProfileProvider
        ) { activeProfileId, resolved, activeProvider, profileProvider ->
            ProfileProviderMatch(
                matches = activeProfileId == profileId && resolved && profileProvider == (profileId to activeProvider),
                provider = activeProvider
            )
        }.distinctUntilChanged().flatMapLatest { match ->
            if (!match.matches) flowOf(false) else match.provider?.remoteProgressLoaded ?: flowOf(true)
        }.distinctUntilChanged()

    /** Whether the active provider state is the one a profile's settings resolve to, and that provider. */
    private data class ProfileProviderMatch(val matches: Boolean, val provider: TrackingProgressProvider?)

    override val allProgress: Flow<List<WatchProgress>>
        get() = profileManager.activeProfileId.flatMapLatest { profileId ->
            if (lastHydratedProfileId != profileId) {
                lastHydratedProfileId = profileId
                metadataState.value = emptyMap()
                synchronized(hydratedProgressKeys) {
                    hydratedProgressKeys.removeAll { it.profileId == profileId }
                }
                synchronized(metadataAttempts) {
                    metadataAttempts.keys.removeAll { it.profileId == profileId }
                }
            }
            activeProgressProviderFlow().flatMapLatest { provider ->
                if (provider != null) {
                    combine(
                        provider.allProgress,
                        watchProgressPreferences.observeAllProgress(profileId),
                        metadataState
                    ) { items, localItems, metadata ->
                        mergeProgressProjectionWithRetainedLocal(
                            providerEntries = items,
                            localEntries = localItems,
                            retainsLocalProgress = provider::retainsLocalProgress
                        ).map { progress -> enrichWithMetadata(progress, metadata) }
                            .sortedByDescending(WatchProgress::lastWatched)
                    }.onEach { items ->
                        val needsMetadata = items.filter { progress ->
                            val key = ProfileContentKey(profileId, progress.contentId)
                            (progress.poster == null || progress.backdrop == null ||
                                progress.episodeTitle == null) &&
                                synchronized(hydratedProgressKeys) { key !in hydratedProgressKeys } &&
                                canAttemptMetadata(key)
                        }
                        if (needsMetadata.isNotEmpty()) hydrateMetadata(needsMetadata, profileId)
                    }
                } else {
                    watchProgressPreferences.observeAllProgress(profileId)
                        .onEach { items ->
                            val needsArtwork = items.filter { progress ->
                                val key = ProfileContentKey(profileId, progress.contentId)
                                progress.poster == null && progress.backdrop == null &&
                                    synchronized(hydratedProgressKeys) { key !in hydratedProgressKeys } &&
                                    canAttemptMetadata(key)
                            }
                            if (needsArtwork.isNotEmpty()) {
                                syncScope.launch { hydrateProgressArtwork(needsArtwork, profileId) }
                            }
                        }
                }
            }
        }

    override val continueWatching: Flow<List<WatchProgress>>
        get() = allProgress.map { list -> list.filter { it.isInProgress() } }

    override val watchedItems: Flow<List<WatchedItem>>
        get() = activeProgressProviderFlow().flatMapLatest { provider ->
            provider?.watchedItems ?: watchedItemsPreferences.allItems
        }.distinctUntilChanged()

    override fun getProgress(contentId: String): Flow<WatchProgress?> {
        return profileManager.activeProfileId.flatMapLatest { profileId ->
            getProgress(contentId, profileId)
        }
    }

    override fun getProgress(contentId: String, profileId: Int): Flow<WatchProgress?> {
        return profileProgressProviderFlow(profileId)
            .flatMapLatest { provider ->
                if (provider != null) {
                    provider.allProgress.map { items ->
                        items
                            .filter { it.contentId.equals(contentId, ignoreCase = true) }
                            .maxByOrNull(WatchProgress::lastWatched)
                    }
                } else {
                    watchProgressPreferences.getProgress(contentId, profileId)
                }
            }
    }

    override fun getEpisodeProgress(contentId: String, season: Int, episode: Int): Flow<WatchProgress?> {
        return profileManager.activeProfileId.flatMapLatest { profileId ->
            getEpisodeProgress(contentId, season, episode, profileId)
        }
    }

    override fun getEpisodeProgress(
        contentId: String,
        season: Int,
        episode: Int,
        profileId: Int
    ): Flow<WatchProgress?> {
        return profileProgressProviderFlow(profileId)
            .flatMapLatest { provider ->
                if (provider != null) {
                    combine(
                        provider.episodeProgress(contentId),
                        provider.allProgress
                    ) { items, allProgress ->
                        resolveProviderEpisodeProgress(
                            contentId = contentId,
                            season = season,
                            episode = episode,
                            episodeProgress = items,
                            allProgress = allProgress
                        )
                    }
                } else {
                    watchProgressPreferences.getEpisodeProgress(contentId, season, episode, profileId)
                }
            }
    }

    override fun getAllEpisodeProgress(contentId: String): Flow<Map<Pair<Int, Int>, WatchProgress>> {
        return profileManager.activeProfileId.flatMapLatest { profileId ->
            getAllEpisodeProgress(contentId, profileId)
        }
    }

    override fun getAllEpisodeProgress(
        contentId: String,
        profileId: Int
    ): Flow<Map<Pair<Int, Int>, WatchProgress>> {
        return profileProgressProviderFlow(profileId)
            .flatMapLatest { provider ->
                if (provider != null) {
                    combine(
                        provider.episodeProgress(contentId).onStart { emit(emptyMap()) },
                        provider.allProgress.map { items ->
                            items.filter {
                                it.contentId.equals(contentId, ignoreCase = true) &&
                                    it.season != null && it.episode != null
                            }
                        }
                    ) { remoteMap, liveEpisodes ->
                        val merged = remoteMap.toMutableMap()
                        liveEpisodes.forEach { episodeProgress ->
                            val seasonNum = episodeProgress.season ?: return@forEach
                            val episodeNum = episodeProgress.episode ?: return@forEach
                            merged[seasonNum to episodeNum] = episodeProgress
                        }
                        merged
                    }.distinctUntilChanged()
                } else {
                    watchProgressPreferences.getAllEpisodeProgress(contentId, profileId)
                }
            }
    }

    override fun getAiredEpisodeOrder(contentId: String): Flow<List<Pair<Int, Int>>> {
        return activeProgressProviderFlow()
            .flatMapLatest { provider ->
                provider?.airedEpisodeOrder(contentId) ?: flowOf(emptyList())
            }
            .distinctUntilChanged()
    }

    override fun observeNextUpSeeds(): Flow<List<WatchProgress>> {
        return activeProgressProviderFlow()
            .flatMapLatest { provider ->
                if (provider != null) {
                    provider.nextUpSeeds
                } else {
                    // Use watched items (fully synced with pagination) to build seeds
                    // instead of watch progress (limited to 1000 entries).
                    combine(
                        watchedItemsPreferences.allItems,
                        layoutPreferenceDataStore.nextUpFromFurthestEpisode
                    ) { items, useFurthest ->
                        items
                            .filter { item ->
                                (item.contentType.equals("series", ignoreCase = true) ||
                                    item.contentType.equals("tv", ignoreCase = true)) &&
                                    item.season != null &&
                                    item.episode != null &&
                                    item.season != 0 &&
                                    !isMalformedNextUpSeedContentId(item.contentId)
                            }
                            .groupBy { it.contentId }
                            .mapNotNull { (_, episodes) ->
                                val latest = episodes.maxWithOrNull(
                                    if (useFurthest) {
                                        compareBy<WatchedItem> { it.season ?: 0 }
                                            .thenBy { it.episode ?: 0 }
                                            .thenBy { it.watchedAt }
                                    } else {
                                        compareBy<WatchedItem> { it.watchedAt }
                                            .thenBy { it.season ?: 0 }
                                            .thenBy { it.episode ?: 0 }
                                    }
                                ) ?: return@mapNotNull null
                                WatchProgress(
                                    contentId = latest.contentId,
                                    contentType = latest.contentType,
                                    name = latest.title,
                                    poster = null,
                                    backdrop = null,
                                    logo = null,
                                    videoId = latest.contentId,
                                    season = latest.season,
                                    episode = latest.episode,
                                    episodeTitle = null,
                                    position = 1L,
                                    duration = 1L,
                                    lastWatched = latest.watchedAt,
                                    progressPercent = 100f
                                )
                            }
                    }.flowOn(Dispatchers.Default)
                }
            }
            .distinctUntilChanged()
    }

    private fun isMalformedNextUpSeedContentId(contentId: String?): Boolean {
        val trimmed = contentId?.trim().orEmpty()
        if (trimmed.isEmpty()) return true
        val lowered = trimmed.lowercase()
        return lowered == "tmdb" ||
            lowered == "imdb" ||
            lowered == "trakt" ||
            lowered == "tmdb:" ||
            lowered == "imdb:" ||
            lowered == "trakt:"
    }

    override fun observeOptimisticContinueWatchingUpdates(): Flow<WatchProgress> {
        return optimisticContinueWatchingUpdates
    }

    override suspend fun prepareNextUpSeed(progress: WatchProgress): WatchProgress {
        return activeProgressProvider()?.prepareNextUpSeed(progress) ?: progress
    }

    @OptIn(FlowPreview::class)
    override fun observeWatchedMovieIds(): Flow<Set<String>> {
        val baseFlow = activeProgressProviderFlow()
            .flatMapLatest { provider ->
                if (provider != null) {
                    // Single items marked here stay watched until the provider reports them.
                    combine(
                        provider.watchedMovieIds,
                        watchedItemsPreferences.pendingProviderMarks
                    ) { providerIds, pendingMarks -> providerIds + pendingMarks }
                } else {
                    combine(
                        watchProgressPreferences.allProgress,
                        watchedItemsPreferences.allItems
                    ) { progressList, watchedItems ->
                        val completedIds = mutableSetOf<String>()
                        val replayingIds = mutableSetOf<String>()
                        for (progress in progressList) {
                            if (progress.isCompleted()) {
                                completedIds.add(progress.contentId)
                            } else if (progress.position > 0L ||
                                progress.progressPercent?.let { it > 0f } == true
                            ) {
                                replayingIds.add(progress.contentId)
                            }
                        }
                        val watchedItemIds = watchedItems
                            .filter { it.season == null && it.episode == null }
                            .map { it.contentId }
                            .toSet()
                        (completedIds + watchedItemIds) - replayingIds
                    }.debounce(500)
                }
            }
        return combine(
            baseFlow,
            profileManager.activeProfileId,
            optimisticWatchedMovieAdditions,
            optimisticWatchedMovieRemovals
        ) { base, profileId, additions, removals ->
            (base + additions[profileId].orEmpty()) - removals[profileId].orEmpty()
        }.distinctUntilChanged()
    }

    override fun applyOptimisticWatchedMovie(ids: Set<String>, add: Boolean) {
        val profileId = profileManager.activeProfileId.value
        if (add) {
            optimisticWatchedMovieAdditions.update { it.plusIds(profileId, ids) }
            optimisticWatchedMovieRemovals.update { it.minusIds(profileId, ids) }
        } else {
            optimisticWatchedMovieRemovals.update { it.plusIds(profileId, ids) }
            optimisticWatchedMovieAdditions.update { it.minusIds(profileId, ids) }
        }
    }

    override fun revertOptimisticWatchedMovie(ids: Set<String>, add: Boolean) {
        // The active profile may have changed since the toggle, so revert it wherever it is.
        val target = if (add) optimisticWatchedMovieAdditions else optimisticWatchedMovieRemovals
        target.update { byProfile -> byProfile.keys.fold(byProfile) { acc, profileId -> acc.minusIds(profileId, ids) } }
    }

    private fun Map<Int, Set<String>>.plusIds(profileId: Int, ids: Set<String>): Map<Int, Set<String>> =
        this + (profileId to (this[profileId].orEmpty() + ids))

    private fun Map<Int, Set<String>>.minusIds(profileId: Int, ids: Set<String>): Map<Int, Set<String>> {
        val remaining = this[profileId].orEmpty() - ids
        return if (remaining.isEmpty()) this - profileId else this + (profileId to remaining)
    }

    override suspend fun getWatchedShowEpisodes(): Map<String, Set<Pair<Int, Int>>> {
        val profileId = profileManager.activeProfileId.value
        val provider = activeProgressProvider()
        if (provider != null) {
            val providerEpisodes = provider.watchedShowEpisodes()
            if (profileManager.activeProfileId.value != profileId) return emptyMap()
            val localItems = watchedItemsPreferences.getAllItems(profileId)
            if (profileManager.activeProfileId.value != profileId) return emptyMap()
            return mergeWatchedEpisodeProjection(
                providerEpisodes = providerEpisodes,
                localItems = localItems,
                retainsLocalWatchedEpisode = provider::retainsLocalWatchedEpisode
            )
        }
        return watchedItemsPreferences.getAllItems(profileId)
            .filter { it.season != null && it.episode != null }
            .groupBy { it.contentId }
            .mapValues { (_, items) -> items.map { it.season!! to it.episode!! }.toSet() }
    }

    override suspend fun getShowIdSiblings(): Map<String, Set<String>> {
        return activeProgressProvider()?.showIdSiblings().orEmpty()
    }

    override fun isWatchedByVideoId(videoId: String, episode: Int): Boolean? {
        val providerId = activeProgressProviderId ?: return null
        return trackingProgressProviders.provider(providerId)?.isWatchedByVideoId(videoId, episode)
    }

    override fun isWatched(contentId: String, videoId: String?, season: Int?, episode: Int?): Flow<Boolean> {
        return activeProgressProviderFlow()
            .flatMapLatest { provider ->
                if (provider == null) {
                    val progressFlow = if (season != null && episode != null) {
                        watchProgressPreferences.getEpisodeProgress(contentId, season, episode)
                    } else {
                        watchProgressPreferences.getProgress(contentId)
                    }
                    return@flatMapLatest combine(
                        progressFlow,
                        watchedItemsPreferences.isWatched(contentId, season, episode)
                    ) { progressEntry, itemWatched ->
                        val hasStartedReplay = progressEntry?.let { entry ->
                            !entry.isCompleted() &&
                                (entry.position > 0L || entry.progressPercent?.let { it > 0f } == true)
                        } == true

                        if (hasStartedReplay) {
                            false
                        } else {
                            (progressEntry?.isCompleted() == true) || itemWatched
                        }
                    }
                }

                val providerWatched = provider.isWatched(contentId, videoId, season, episode)
                if (season != null || episode != null) return@flatMapLatest providerWatched
                combine(providerWatched, watchedItemsPreferences.pendingProviderMarks) { watched, pendingMarks ->
                    watched || contentId in pendingMarks || (videoId != null && videoId in pendingMarks)
                }
            }
    }

    override suspend fun saveProgress(progress: WatchProgress, syncRemote: Boolean) {
        val profileId = profileManager.activeProfileId.value
        saveProgress(progress, profileId, syncRemote)
    }

    override suspend fun saveProgress(
        progress: WatchProgress,
        profileId: Int,
        syncRemote: Boolean
    ) {
        if (progress.contentType.equals("series", ignoreCase = true) ||
            progress.contentType.equals("tv", ignoreCase = true)) {
            traktSettingsDataStore.removeDismissedNextUpKeysForContent(progress.contentId, profileId)
        }
        val progressKey = progressKey(progress)
        val shouldPushRemote = syncRemote &&
            authManager.isAuthenticated &&
            remoteProgressWriteDeduplicator.shouldSend(
                profileId = profileId,
                progressKey = progressKey,
                progress = progress,
                nowMs = SystemClock.elapsedRealtime()
            )
        if (syncRemote) {
            mutationStore.queueProgressUpserts(mapOf(progressKey to progress), profileId)
        }
        if (profileManager.activeProfileId.value == profileId) {
            activeProgressProvider()?.applyOptimisticProgress(progress, quiet = !syncRemote)
        }
        watchProgressPreferences.saveProgress(progress, profileId = profileId)

        if (shouldPushRemote) {
            syncScope.launch(NonCancellable) {
                watchProgressSyncService.pushSingleToRemote(progressKey, progress, profileId)
                    .onFailure { error ->
                        Log.w(TAG, "Failed single progress push; pending mutation retained", error)
                        triggerRemoteSync(profileId)
                    }
            }
        } else if (syncRemote && authManager.isAuthenticated) {
            triggerRemoteSync(profileId)
        }

        if (progress.isCompleted()) {
            val watchedItem = progress.toWatchedItem()
            watchedItemsPreferences.markAsWatched(watchedItem, profileId = profileId)
            if (syncRemote) {
                mutationStore.queueWatchedUpserts(listOf(watchedItem), profileId)
            }
            if (syncRemote && authManager.isAuthenticated) {
                triggerWatchedItemsSync(listOf(watchedItem), profileId = profileId)
            }
            if (profileManager.activeProfileId.value == profileId) {
                optimisticContinueWatchingUpdates.tryEmit(progress)
            }
        }
    }

    override suspend fun saveProgressBatch(
        progressList: List<WatchProgress>,
        syncRemote: Boolean,
        profileId: Int?
    ) {
        if (progressList.isEmpty()) return
        val targetProfileId = profileId ?: profileManager.activeProfileId.value
        if (syncRemote) {
            mutationStore.queueProgressUpserts(
                progressList.associateBy(::progressKey),
                targetProfileId
            )
        }
        if (syncRemote) {
            if (profileManager.activeProfileId.value == targetProfileId) {
                activeProgressProvider()?.let { provider ->
                    progressList.forEach { progress -> provider.applyOptimisticProgress(progress, quiet = false) }
                }
            }
        }
        watchProgressPreferences.saveProgressBatch(progressList, profileId = targetProfileId)

        if (syncRemote && authManager.isAuthenticated) {
            triggerRemoteSync(profileId = targetProfileId)
        }

        val completedWatchedItems = progressList
            .filter { it.isCompleted() }
            .map { progress -> progress.toWatchedItem() }
        if (completedWatchedItems.isNotEmpty()) {
            watchedItemsPreferences.markAsWatchedBatch(completedWatchedItems, profileId = targetProfileId)
            if (syncRemote) {
                mutationStore.queueWatchedUpserts(completedWatchedItems, targetProfileId)
            }
            if (syncRemote && authManager.isAuthenticated) {
                triggerWatchedItemsSync(completedWatchedItems, profileId = targetProfileId)
            }
        }
    }

    override suspend fun removeProgress(contentId: String, season: Int?, episode: Int?) {
        val profileId = profileManager.activeProfileId.value
        val remoteDeleteKeys = resolveRemoteDeleteKeys(contentId, season, episode, profileId = profileId)
        mutationStore.queueProgressDeletes(remoteDeleteKeys, profileId)
        supervisorScope {
            connectedProgressProviders().map { provider ->
                async {
                    provider.applyOptimisticRemoval(contentId, season, episode)
                    runCatching { provider.removeProgress(contentId, season, episode) }
                        .onFailure { error ->
                            Log.w(TAG, "Failed ${provider.providerId.storageId} progress removal", error)
                        }
                }
            }.forEach { operation -> operation.await() }
        }
        watchProgressPreferences.removeProgress(contentId, season, episode, profileId)
        if (authManager.isAuthenticated && remoteDeleteKeys.isNotEmpty()) {
            watchProgressSyncService.deleteFromRemote(remoteDeleteKeys, profileId)
                .onFailure { error ->
                    Log.w(TAG, "removeProgress remote delete failed; pending mutation retained", error)
                }
        }
        triggerRemoteSync(profileId = profileId)
    }

    override suspend fun removeFromHistory(
        contentId: String,
        videoId: String?,
        season: Int?,
        episode: Int?,
        contentType: String?
    ) {
        if (!addonEventDispatcher.hasEnabledAddonFor(ADDON_LIBRARY_RESOURCE)) {
            removeFromHistoryInternal(contentId, videoId, season, episode, contentType)
            return
        }
        val isEpisode = season != null || episode != null
        val wasWatched = runCatching { isWatched(contentId, videoId, season, episode).first() }.getOrDefault(true)
        val type = contentType?.takeIf { it.isNotBlank() } ?: resolveAddonContentType(contentId, isEpisode)
        removeFromHistoryInternal(contentId, videoId, season, episode, contentType)
        if (!wasWatched) return
        if (!isEpisode) {
            addonEventDispatcher.library(type, contentId, AddonLibraryAction.UNWATCHED)
        } else {
            addonEventDispatcher.libraryVideos(
                type = type,
                id = contentId,
                action = AddonLibraryAction.UNWATCHED,
                videoIds = listOf(addonEpisodeVideoId(contentId, videoId, season, episode))
            )
        }
    }

    private fun addonEpisodeVideoId(contentId: String, videoId: String?, season: Int?, episode: Int?): String =
        videoId?.takeIf { it.isNotBlank() && it != contentId } ?: "$contentId:${season ?: 0}:${episode ?: 0}"

    private suspend fun resolveAddonContentType(contentId: String, isEpisode: Boolean): String {
        val profileId = profileManager.activeProfileId.value
        val knownType = runCatching {
            watchedItemsPreferences.getAllItems(profileId).firstOrNull { it.contentId == contentId }?.contentType
                ?: watchProgressPreferences.getAllRawEntries(profileId).values
                    .firstOrNull { it.contentId == contentId }?.contentType
        }.getOrNull()
        return knownType?.takeIf { it.isNotBlank() } ?: if (isEpisode) "series" else "movie"
    }

    private suspend fun removeFromHistoryInternal(
        contentId: String,
        videoId: String?,
        season: Int?,
        episode: Int?,
        contentType: String?
    ) {
        val profileId = profileManager.activeProfileId.value
        val remoteDeleteKeys = resolveRemoteDeleteKeys(contentId, season, episode, profileId = profileId)
        val watchedDeleteKey = WatchedMutationKey(contentId, season, episode)
        mutationStore.queueProgressDeletes(remoteDeleteKeys, profileId)
        mutationStore.queueWatchedDeletes(listOf(watchedDeleteKey), profileId)
        val media = buildTrackingMediaReference(
            contentType = contentType ?: if (season != null || episode != null) "series" else "movie",
            parentMetaId = contentId,
            videoId = videoId,
            seasonNumber = season,
            episodeNumber = episode
        )
        val markedAt = watchedItemsPreferences.getAllItems(profileId)
            .firstOrNull { it.contentId == contentId && it.season == season && it.episode == episode }
            ?.watchedAt
        connectedProgressProviders().forEach { provider ->
            provider.applyOptimisticRemoval(contentId, season, episode)
        }
        broadcastHistoryRemoval(profileId, listOf(TrackingHistoryItem(media, markedAt)))
        syncServerWatched(
            listOf(ServerWatchMark(contentId, contentType ?: if (season != null || episode != null) "series" else "movie", videoId, season, episode)),
            played = false,
            profileId = profileId
        )
        watchProgressPreferences.removeProgress(contentId, season, episode, profileId)
        watchedItemsPreferences.unmarkAsWatched(contentId, season, episode, profileId = profileId)
        if (authManager.isAuthenticated && remoteDeleteKeys.isNotEmpty()) {
            watchProgressSyncService.deleteFromRemote(remoteDeleteKeys, profileId)
                .onFailure { error ->
                    Log.w(TAG, "removeFromHistory remote delete failed; pending mutation retained", error)
                }
        }
        if (authManager.isAuthenticated) {
            watchedItemsSyncService.deleteFromRemote(contentId, season, episode, profileId = profileId)
                .onFailure { error ->
                    Log.w(TAG, "removeFromHistory watched item remote delete failed; pending mutation retained", error)
                    triggerWatchedItemsSync(profileId)
                }
        }
        triggerRemoteSync(profileId = profileId)
    }

    override suspend fun removeFromHistoryBatch(
        contentId: String,
        videoId: String?,
        episodes: List<Triple<Int, Int, String?>>
    ) {
        if (episodes.isEmpty()) return
        if (!addonEventDispatcher.hasEnabledAddonFor(ADDON_LIBRARY_RESOURCE)) {
            removeFromHistoryBatchInternal(contentId, videoId, episodes)
            return
        }
        val watchedEpisodes = runCatching { getWatchedShowEpisodes()[contentId] }.getOrNull()
        val type = resolveAddonContentType(contentId, isEpisode = true)
        removeFromHistoryBatchInternal(contentId, videoId, episodes)
        val changedEpisodes = episodes.filter { (season, episode, _) ->
            watchedEpisodes?.contains(season to episode) ?: true
        }
        addonEventDispatcher.libraryVideos(
            type = type,
            id = contentId,
            action = AddonLibraryAction.UNWATCHED,
            videoIds = changedEpisodes.map { (season, episode, episodeVideoId) ->
                addonEpisodeVideoId(contentId, episodeVideoId, season, episode)
            }
        )
    }

    private suspend fun removeFromHistoryBatchInternal(
        contentId: String,
        videoId: String?,
        episodes: List<Triple<Int, Int, String?>>
    ) {
        val profileId = profileManager.activeProfileId.value
        val episodePairs = episodes.map { (season, episode, _) -> season to episode }
        val remoteDeleteKeys = episodes.map { (season, episode, _) ->
            "${contentId}_s${season}e${episode}"
        } + contentId
        val watchedDeleteKeys = episodePairs.map { (season, episode) ->
            WatchedMutationKey(contentId, season, episode)
        }
        val markedAtByEpisode = watchedItemsPreferences.getAllItems(profileId)
            .filter { it.contentId == contentId && it.season != null && it.episode != null }
            .associate { (it.season!! to it.episode!!) to it.watchedAt }
        mutationStore.queueProgressDeletes(remoteDeleteKeys, profileId)
        mutationStore.queueWatchedDeletes(watchedDeleteKeys, profileId)
        watchProgressPreferences.removeProgressBatch(contentId, episodePairs, profileId)
        watchedItemsPreferences.unmarkAsWatchedBatch(contentId, episodePairs, profileId = profileId)
        connectedProgressProviders().forEach { provider ->
            episodes.forEach { (season, episode, _) ->
                provider.applyOptimisticRemoval(contentId, season, episode)
            }
        }
        val media = episodes.map { (season, episode, epVideoId) ->
            TrackingHistoryItem(
                buildTrackingMediaReference(
                    contentType = "series",
                    parentMetaId = contentId,
                    videoId = epVideoId ?: videoId,
                    seasonNumber = season,
                    episodeNumber = episode
                ),
                markedAtByEpisode[season to episode]
            )
        }
        broadcastHistoryRemoval(profileId, media)
        syncServerWatched(
            episodes.map { (season, episode, epVideoId) ->
                ServerWatchMark(contentId, "series", epVideoId ?: videoId, season, episode)
            },
            played = false,
            profileId = profileId
        )
        if (authManager.isAuthenticated) {
            watchProgressSyncService.deleteFromRemote(remoteDeleteKeys.distinct(), profileId)
                .onFailure { error -> Log.w(TAG, "removeFromHistoryBatch remote delete failed", error) }
            watchedItemsSyncService.deleteFromRemoteBatch(contentId, episodePairs, profileId = profileId)
                .onFailure { error ->
                    Log.w(TAG, "removeFromHistoryBatch watched item remote delete failed; pending mutation retained", error)
                    triggerWatchedItemsSync(profileId)
                }
        }
        triggerRemoteSync(profileId = profileId)
    }

    override suspend fun markAsCompleted(progress: WatchProgress, broadcastTrackingHistory: Boolean) {
        val profileId = profileManager.activeProfileId.value
        markAsCompleted(progress, profileId, broadcastTrackingHistory)
    }

    override suspend fun markAsCompleted(
        progress: WatchProgress,
        profileId: Int,
        broadcastTrackingHistory: Boolean
    ) {
        val emitsAddonEvent = broadcastTrackingHistory &&
            addonEventDispatcher.hasEnabledAddonFor(ADDON_LIBRARY_RESOURCE)
        val wasWatched = emitsAddonEvent && runCatching {
            isWatched(progress.contentId, progress.videoId, progress.season, progress.episode).first()
        }.getOrDefault(false)
        markAsCompletedInternal(progress, profileId, broadcastTrackingHistory)
        if (emitsAddonEvent && !wasWatched) {
            emitAddonWatchedEvents(listOf(progress))
        }
    }

    private fun emitAddonWatchedEvents(progressList: List<WatchProgress>) {
        progressList.groupBy { it.contentType to it.contentId }.forEach { (key, items) ->
            val (type, contentId) = key
            val episodes = items.filter { it.season != null || it.episode != null }
            if (episodes.size < items.size) {
                addonEventDispatcher.library(type, contentId, AddonLibraryAction.WATCHED)
            } else {
                addonEventDispatcher.libraryVideos(
                    type = type,
                    id = contentId,
                    action = AddonLibraryAction.WATCHED,
                    videoIds = episodes.map { addonEpisodeVideoId(contentId, it.videoId, it.season, it.episode) }
                )
            }
        }
    }

    private suspend fun markAsCompletedInternal(
        progress: WatchProgress,
        profileId: Int,
        broadcastTrackingHistory: Boolean
    ) {
        if (progress.contentType.equals("series", ignoreCase = true) ||
            progress.contentType.equals("tv", ignoreCase = true)) {
            traktSettingsDataStore.removeDismissedNextUpKeysForContent(progress.contentId, profileId)
        }
        val now = System.currentTimeMillis()
        val progressKey = progressKey(progress)
        val duration = progress.duration.takeIf { it > 1L }
            ?: watchProgressPreferences.getAllRawEntries(profileId)[progressKey]
                ?.duration
                ?.takeIf { it > 1L }
            ?: 1L
        val completed = progress.copy(
            position = duration,
            duration = duration,
            progressPercent = 100f,
            lastWatched = now
        )
        mutationStore.queueProgressUpserts(mapOf(progressKey to completed), profileId)
        if (profileManager.activeProfileId.value == profileId) {
            optimisticContinueWatchingUpdates.tryEmit(completed)
            activeProgressProvider()?.applyOptimisticProgress(completed, quiet = false)
        }
        watchProgressPreferences.saveProgress(completed, profileId = profileId)
        val watchedItem = completed.toWatchedItem(watchedAt = now)
        // With a tracking provider as the source, only its data decides what shows as watched, and it
        // may never report a single item such as an add-on's YouTube video, so keep the mark pending.
        val pendingProviderMark = watchedItem.season == null && watchedItem.episode == null &&
            profileManager.activeProfileId.value == profileId && activeProgressProvider() != null
        watchedItemsPreferences.markAsWatched(
            watchedItem,
            profileId = profileId,
            pendingProviderMark = pendingProviderMark
        )
        mutationStore.queueWatchedUpserts(listOf(watchedItem), profileId)
        if (broadcastTrackingHistory) {
            broadcastHistoryAdd(profileId, listOf(completed.toTrackingHistoryItem(now)))
            syncServerWatched(listOf(completed.toServerWatchMark()), played = true, profileId = profileId)
        }
        triggerRemoteSync(profileId = profileId)
        triggerWatchedItemsSync(listOf(watchedItem), profileId = profileId)
    }

    override suspend fun markAsCompletedBatch(progressList: List<WatchProgress>) {
        if (progressList.isEmpty()) return
        if (!addonEventDispatcher.hasEnabledAddonFor(ADDON_LIBRARY_RESOURCE)) {
            markAsCompletedBatchInternal(progressList)
            return
        }
        val watchedEpisodes = runCatching { getWatchedShowEpisodes() }.getOrDefault(emptyMap())
        val changedProgress = progressList.filterNot { progress ->
            val season = progress.season
            val episode = progress.episode
            if (season != null && episode != null) {
                watchedEpisodes[progress.contentId]?.contains(season to episode) == true
            } else {
                runCatching { isWatched(progress.contentId, progress.videoId, null, null).first() }.getOrDefault(false)
            }
        }
        markAsCompletedBatchInternal(progressList)
        emitAddonWatchedEvents(changedProgress)
    }

    private suspend fun markAsCompletedBatchInternal(progressList: List<WatchProgress>) {
        val profileId = profileManager.activeProfileId.value
        val firstProgress = progressList.first()
        if (firstProgress.contentType.equals("series", ignoreCase = true) ||
            firstProgress.contentType.equals("tv", ignoreCase = true)) {
            traktSettingsDataStore.removeDismissedNextUpKeysForContent(firstProgress.contentId, profileId)
        }
        val now = System.currentTimeMillis()
        val rawEntries = watchProgressPreferences.getAllRawEntries(profileId)

        val completedList = progressList.map { progress ->
            val duration = progress.duration.takeIf { it > 1L }
                ?: rawEntries[progressKey(progress)]?.duration?.takeIf { it > 1L }
                ?: 1L
            progress.copy(
                position = duration,
                duration = duration,
                progressPercent = 100f,
                lastWatched = now
            )
        }

        mutationStore.queueProgressUpserts(completedList.associateBy(::progressKey), profileId)
        if (profileManager.activeProfileId.value == profileId) {
            activeProgressProvider()?.let { provider ->
                completedList.forEach { progress ->
                    optimisticContinueWatchingUpdates.tryEmit(progress)
                    provider.applyOptimisticProgress(progress, quiet = false)
                }
            }
        }
        watchProgressPreferences.saveProgressBatch(completedList, profileId = profileId)
        val watchedItems = completedList.map { progress -> progress.toWatchedItem(watchedAt = now) }
        watchedItemsPreferences.markAsWatchedBatch(watchedItems, profileId = profileId)
        mutationStore.queueWatchedUpserts(watchedItems, profileId)
        broadcastHistoryAdd(profileId, completedList.map { it.toTrackingHistoryItem(now) })
        syncServerWatched(completedList.map { it.toServerWatchMark() }, played = true, profileId = profileId)
        triggerRemoteSync(profileId = profileId)
        triggerWatchedItemsSync(watchedItems, profileId = profileId)
    }

    private fun syncServerWatched(marks: List<ServerWatchMark>, played: Boolean, profileId: Int) {
        serverWatched.apply(marks, played) { failed -> restoreServerWatched(failed, played, profileId) }
        serverWatched.mirror(marks, played)
    }

    private suspend fun restoreServerWatched(failed: List<ServerWatchMark>, played: Boolean, profileId: Int) {
        if (!played) {
            watchedItemsPreferences.markAsWatchedBatch(
                failed.map { WatchedItem(it.contentId, it.contentType, "", it.season, it.episode, System.currentTimeMillis()) },
                profileId = profileId
            )
            return
        }
        failed.forEach { mark ->
            watchedItemsPreferences.unmarkAsWatched(mark.contentId, mark.season, mark.episode, profileId = profileId)
            watchProgressPreferences.removeProgress(mark.contentId, mark.season, mark.episode, profileId)
        }
    }

    private fun WatchProgress.toServerWatchMark() = ServerWatchMark(contentId, contentType, videoId, season, episode)

    private fun WatchProgress.toWatchedItem(watchedAt: Long = System.currentTimeMillis()): WatchedItem =
        WatchedItem(
            contentId = contentId,
            contentType = contentType,
            title = name,
            season = season,
            episode = episode,
            watchedAt = watchedAt
        )

    private fun WatchProgress.toTrackingHistoryItem(watchedAt: Long): TrackingHistoryItem =
        TrackingHistoryItem(
            media = buildTrackingMediaReference(
                contentType = contentType,
                parentMetaId = contentId,
                videoId = videoId,
                title = name,
                seasonNumber = season,
                episodeNumber = episode,
                episodeTitle = episodeTitle
            ),
            watchedAtEpochMs = watchedAt
        )

    private suspend fun broadcastHistoryAdd(
        profileId: Int,
        items: Collection<TrackingHistoryItem>
    ) {
        val items = items.filterNot { ServerItemRef.isServerId(it.media.catalog?.contentId) }
        if (items.isEmpty()) return
        dispatchHistoryWrites("add") { writer -> writer.addToHistory(profileId, items) }
    }

    private suspend fun broadcastHistoryRemoval(
        profileId: Int,
        items: Collection<TrackingHistoryItem>
    ) {
        // A series without episode coordinates is never retracted: the add side refuses the same
        // mark, and a show-level removal would also reach titles the user never meant to touch.
        val items = items.filterNot {
            ServerItemRef.isServerId(it.media.catalog?.contentId) ||
                (it.media.episode == null && it.media.kind != TrackingMediaKind.MOVIE)
        }
        if (items.isEmpty()) return
        dispatchHistoryWrites("removal") { writer -> writer.removeWatchedFromHistory(profileId, items) }
    }

    /**
     * Writers that follow a connected progress provider are awaited as before. A writer that
     * declares its own [TrackingHistoryWriter.isConnected] (Floppy, a self-hosted server that may be
     * offline) is queued in the background, so the user's mark never waits on it.
     */
    private suspend fun dispatchHistoryWrites(
        label: String,
        write: suspend (TrackingHistoryWriter) -> Unit
    ) {
        val connectedIds = connectedProgressProviders().mapTo(mutableSetOf()) { it.providerId }
        val (awaited, background) = trackingHistoryWriters.writers()
            .mapNotNull { writer ->
                when {
                    writer.providerId in connectedIds -> writer to false
                    writer.isConnected?.first() == true -> writer to true
                    else -> null
                }
            }
            .partition { !it.second }
        background.forEach { (writer, _) ->
            enqueueTrackerHistoryWrite {
                runCatching { write(writer) }
                    .onFailure { error ->
                        if (error is kotlinx.coroutines.CancellationException) throw error
                        Log.w(TAG, "Failed ${writer.providerId.storageId} history $label", error)
                    }
            }
        }
        supervisorScope {
            awaited
                .map { (writer, _) ->
                    async {
                        runCatching { write(writer) }
                            .onFailure { error ->
                                Log.w(TAG, "Failed ${writer.providerId.storageId} history $label", error)
                            }
                    }
                }
                .forEach { operation -> operation.await() }
        }
    }

    /** Background tracker writes run one after another and in order, off the caller's path. */
    private fun enqueueTrackerHistoryWrite(write: suspend () -> Unit) {
        synchronized(trackerHistoryLock) {
            val previous = lastTrackerHistoryWrite
            lastTrackerHistoryWrite = syncScope.launch {
                previous?.join()
                write()
            }
        }
    }

    override suspend fun clearAll() {
        val profileId = profileManager.activeProfileId.value
        val provider = activeProgressProvider()
        if (provider != null) {
            provider.clearOptimistic()
            watchProgressPreferences.clearAllPreservingNonTraktIds(
                profileId = profileId,
                isNonTraktId = provider::retainsLocalProgress
            )
            return
        }
        watchProgressPreferences.clearAll(profileId)
    }

    override fun isDroppedShow(contentId: String): Boolean {
        return activeProgressProviderId
            ?.let(trackingProgressProviders::provider)
            ?.isHiddenFromProgress(contentId) == true
    }

    override fun hasActiveTrackingProgressProvider(): Boolean =
        activeProgressProviderId != null

    /*
     * Only the active source has a say: with the app's own progress as the source the local bar stays
     * the one this device decides by, whatever the connected trackers count. A source that cannot
     * name its bar leaves the local one in place rather than failing the progress save.
     */
    override suspend fun sourceCompletionThreshold(contentEndPercent: Double?): Float? {
        val provider = activeProgressProvider() ?: return null
        val sourcePercent = try {
            provider.completionThresholdPercent(contentEndPercent)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            Log.w(TAG, "${provider.providerId.storageId} completion threshold unavailable", error)
            null
        }
        return localCompletionThresholdFor(sourcePercent)
    }

    override fun activeProviderOwnsCompletedHistoryProjection(): Boolean =
        activeProgressProviderId
            ?.let(trackingProgressProviders::provider)
            ?.ownsCompletedHistoryProjection == true

    override fun activeProviderContinueWatchingCutoffEpochMs(
        daysCap: Int,
        nowEpochMs: Long
    ): Long? = activeProgressProviderId
        ?.let(trackingProgressProviders::provider)
        ?.continueWatchingCutoffEpochMs(daysCap, nowEpochMs)

    override fun shouldUseAsNextUpSeed(progress: WatchProgress, nowEpochMs: Long): Boolean =
        activeProgressProviderId
            ?.let(trackingProgressProviders::provider)
            ?.shouldUseAsNextUpSeed(progress, nowEpochMs)
            ?: progress.isCompleted()

    override suspend fun normalizeParentContentId(parentContentId: String, videoId: String?): String =
        activeProgressProvider()?.normalizeParentContentId(parentContentId, videoId) ?: parentContentId

    override suspend fun normalizeParentContentId(
        parentContentId: String,
        videoId: String?,
        profileId: Int
    ): String {
        if (profileManager.activeProfileId.value != profileId) return parentContentId
        return activeProgressProvider()?.normalizeParentContentId(parentContentId, videoId)
            ?: parentContentId
    }

    private suspend fun hydrateProgressArtwork(items: List<WatchProgress>, profileId: Int) {
        items.take(10).forEach { progress ->
            if (profileManager.activeProfileId.value != profileId) return
            val key = ProfileContentKey(profileId, progress.contentId)
            if (!canAttemptMetadata(key)) return@forEach
            val shouldFetch = metadataMutex.withLock {
                if (profileManager.activeProfileId.value != profileId) return@withLock false
                if (inFlightMetadataKeys.contains(key)) return@withLock false
                if (synchronized(hydratedProgressKeys) { key in hydratedProgressKeys }) return@withLock false
                if (!canAttemptMetadata(key)) return@withLock false
                inFlightMetadataKeys.add(key)
                recordMetadataAttempt(key)
                true
            }
            if (!shouldFetch) return@forEach
            try {
                val metadata = fetchContentMetadata(
                    contentId = progress.contentId,
                    contentType = progress.contentType
                ) ?: return@forEach
                if (profileManager.activeProfileId.value != profileId) return@forEach
                val episodeRuntimeMs = if (progress.season != null && progress.episode != null)
                    metadata.episodes[progress.season to progress.episode]?.runtimeMs ?: 0L
                else 0L
                val durationMs = progress.duration.takeIf { it > 0 }
                    ?: episodeRuntimeMs.takeIf { it > 0 }
                    ?: metadata.runtimeMs

                // If addon returned no backdrop or poster, fall back to TMDB
                var backdropToSave = progress.backdrop ?: metadata.backdrop
                var posterToSave = progress.poster ?: metadata.poster
                if (backdropToSave == null && posterToSave == null) {
                    val tmdbImages = tmdbService.fetchImdbImages(progress.contentId, progress.contentType)
                    if (profileManager.activeProfileId.value != profileId) return@forEach
                    backdropToSave = tmdbImages?.backdropUrl
                    posterToSave = tmdbImages?.posterUrl
                }

                val hasNewData = posterToSave != null || backdropToSave != null
                    || metadata.logo != null || durationMs > 0
                if (hasNewData) {
                    watchProgressPreferences.saveProgress(
                        progress.copy(
                            poster = posterToSave,
                            backdrop = backdropToSave,
                            logo = progress.logo ?: metadata.logo,
                            name = progress.name.takeIf { it.isNotBlank() && it != progress.contentId }
                                ?: metadata.name ?: progress.name,
                            duration = if (durationMs > 0) durationMs else progress.duration
                        ),
                        profileId = profileId
                    )
                }
                synchronized(hydratedProgressKeys) {
                    hydratedProgressKeys.add(key)
                }
                synchronized(metadataAttempts) {
                    metadataAttempts.remove(key)
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Progress artwork hydration failed for ${progress.contentId}", e)
            } finally {
                metadataMutex.withLock {
                    inFlightMetadataKeys.remove(key)
                }
            }
        }
    }

    private fun parseRuntimeToMs(raw: String?): Long {
        val minutes = raw?.trim()?.toLongOrNull() ?: return 0L
        return minutes * 60_000L
    }

    private fun progressKey(progress: WatchProgress): String {
        return if (progress.season != null && progress.episode != null) {
            "${progress.contentId}_s${progress.season}e${progress.episode}"
        } else {
            progress.contentId
        }
    }

    private suspend fun resolveRemoteDeleteKeys(
        contentId: String,
        season: Int?,
        episode: Int?,
        profileId: Int = profileManager.activeProfileId.value
    ): List<String> {
        val rawEntries = watchProgressPreferences.getAllRawEntries(profileId)
        val keys = if (season != null && episode != null) {
            listOf("${contentId}_s${season}e${episode}", contentId)
        } else {
            val matchingLocalKeys = rawEntries
                .keys
                .filter { key ->
                    key == contentId || key.startsWith("${contentId}_")
                }
            matchingLocalKeys + contentId
        }
        val resolvedKeys = keys
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        return resolvedKeys
    }

}
