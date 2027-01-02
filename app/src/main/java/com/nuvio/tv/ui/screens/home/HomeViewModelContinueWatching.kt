package com.nuvio.tv.ui.screens.home

import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.tracking.RewatchRunPosition
import com.nuvio.tv.core.player.PlayerSessionTracker
import com.nuvio.tv.core.util.isEpisodeReleaseAired
import com.nuvio.tv.core.util.parseEpisodeReleaseInstant
import com.nuvio.tv.core.util.parseEpisodeReleaseLocalDate
import com.nuvio.tv.core.util.selectEpisodeReleaseValue
import com.nuvio.tv.data.repository.AddonEpisodeAirDate
import com.nuvio.tv.data.simkl.SimklLibraryEntry
import com.nuvio.tv.data.simkl.SimklSyncSnapshot
import com.nuvio.tv.data.simkl.mediaReference
import com.nuvio.tv.data.simkl.rewatchSessionMediaReference
import com.nuvio.tv.data.simkl.runningRewatchSessionsOf
import com.nuvio.tv.domain.model.ContinueWatchingSortMode
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MDBListRatings
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.Video
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.model.normalizeLanguageCode
import com.nuvio.tv.domain.model.countryToLanguageCode
import com.nuvio.tv.ui.util.formatEpisodeAirDateLabel
import com.nuvio.tv.ui.util.parseEpisodeReleaseDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

private const val CW_MAX_RECENT_PROGRESS_ITEMS = 300
private const val CW_MAX_NEXT_UP_LOOKUPS = 32
private const val CW_MAX_NEXT_UP_CONCURRENCY = 4
private const val CW_MAX_ENRICHMENT_CONCURRENCY = 4
private const val CW_PROGRESS_DEBOUNCE_MS = 500L

private data class ProgressSnapshot(
    val items: List<WatchProgress>,
    val nextUpSeeds: List<WatchProgress>,
    val hasLoadedRemoteProgress: Boolean
)

internal data class ContinueWatchingSettingsSnapshot(
    val items: List<WatchProgress>,
    val nextUpSeeds: List<WatchProgress>,
    val daysCap: Int,
    val dismissedNextUp: Set<String>,
    val showUnairedNextUp: Boolean,
    val nextUpFromFurthestEpisode: Boolean,
    val continueWatchingSortMode: ContinueWatchingSortMode,
    val watchedItemsVersion: Int,  // triggers re-evaluation when watched items change
    val hasLoadedRemoteProgress: Boolean,
    /**
     * The account's rewatch runs. A run decides which episode a series offers next, so a change of
     * the account's runs has to re-run the pipeline rather than wait for a watch to move.
     */
    val rewatchRuns: List<RewatchRunPosition> = emptyList()
)

/**
 * Lightweight projection of [Meta] for CW pipeline caching.
 * Drops cast, crew, trailers, streams, release dates, and other heavy fields
 * that are never read by continue-watching or badge evaluation.
 */
internal data class CwMetaSummary(
    val id: String,
    val name: String,
    val poster: String?,
    val backdropUrl: String?,
    val logo: String?,
    val description: String?,
    val genres: List<String>,
    val releaseInfo: String?,
    val imdbRating: Float?,
    val language: String?,
    val country: String?,
    val videos: List<CwVideoSummary>,
    val runtime: String? = null,
    val released: String? = null,
    val ageRating: String? = null
) {
    fun watchableEpisodes(): List<CwVideoSummary> {
        val candidates = videos.filter { it.season != null && it.episode != null && (it.season ?: 0) > 0 }
        fun isFutureRelease(raw: String?): Boolean = isEpisodeReleaseAired(raw) == false
        val unavailableSeasons = candidates.groupBy { it.season }
            .filter { (_, eps) ->
                val first = eps.minByOrNull { it.episode ?: Int.MAX_VALUE } ?: return@filter false
                if (first.available == false) return@filter true
                isFutureRelease(first.released)
            }.keys
        return candidates
            .filter { it.season !in unavailableSeasons }
            .filter { it.available != false && !isFutureRelease(it.released) }
    }

    /**
     * Returns the start-of-day (00:00 UTC) epochMs of the earliest upcoming season's
     * first episode release date minus 7 days, or null if no upcoming seasons are known.
     * Subtracts 7 days so revalidation triggers a week before the premiere,
     * allowing the countdown badge ("Airs in X days") to appear in CW.
     * Uses start-of-day so revalidation triggers right after midnight, not at
     * the exact broadcast time.
     */
    fun earliestUpcomingSeasonMs(): Long? {
        val today = java.time.LocalDate.now()
        val sevenDaysMs = 7L * 24 * 60 * 60 * 1000
        val candidates = videos.filter { (it.season ?: 0) > 0 }
        return candidates.groupBy { it.season }
            .mapNotNull { (_, eps) ->
                val first = eps.minByOrNull { it.episode ?: Int.MAX_VALUE } ?: return@mapNotNull null
                if (first.available == false) return@mapNotNull null
                val date = parseEpisodeReleaseDate(first.released)
                if (date == null) return@mapNotNull null
                if (date.isAfter(today)) {
                    val premiereMs = date.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
                    // Trigger revalidation 7 days before premiere so countdown badge shows up
                    (premiereMs - sevenDaysMs).coerceAtLeast(System.currentTimeMillis())
                } else null
            }
            .minOrNull()
    }

    /**
     * Earliest not-yet-aired episode release instant (mid-season or new season).
     * Used as a revalidation deadline so currently-airing "caught up" series are
     * re-checked the day a new episode drops, instead of waiting the default 7-day TTL.
     */
    fun earliestUpcomingEpisodeMs(now: Instant = Instant.now(), includeUnavailable: Boolean = false): Long? {
        return videos
            .asSequence()
            .filter { (it.season ?: 0) > 0 && (includeUnavailable || it.available != false) }
            .mapNotNull { video -> parseEpisodeReleaseInstant(video.released) }
            .filter { it.isAfter(now) }
            .minOrNull()
            ?.toEpochMilli()
    }

    fun earliestRevalidationMs(now: Instant = Instant.now(), showUnairedNextUp: Boolean = true): Long? {
        // With previews hidden, recheck at airtime even if the add-on still flags it unavailable.
        if (!showUnairedNextUp) return earliestUpcomingEpisodeMs(now, includeUnavailable = true)
        return listOfNotNull(earliestUpcomingEpisodeMs(now), earliestUpcomingSeasonMs()).minOrNull()
    }
}

internal data class CwVideoSummary(
    val id: String,
    val title: String?,
    val released: String?,
    val thumbnail: String?,
    val season: Int?,
    val episode: Int?,
    val overview: String?,
    val available: Boolean? = null,
    val rating: Double? = null
)

private fun Meta.toCwSummary(): CwMetaSummary = CwMetaSummary(
    id = id,
    name = name,
    poster = poster,
    backdropUrl = backdropUrl,
    logo = logo,
    description = description,
    genres = genres,
    releaseInfo = releaseInfo,
    imdbRating = imdbRating,
    language = language,
    country = country,
    videos = videos.map { v ->
        CwVideoSummary(
            id = v.id,
            title = v.title,
            released = v.released,
            thumbnail = v.thumbnail,
            season = v.season,
            episode = v.episode,
            overview = v.overview,
            available = v.available,
            rating = v.rating
        )
    },
    runtime = runtime,
    released = released,
    ageRating = ageRating
)

private data class NextUpTmdbData(
    val thumbnail: String?,
    val backdrop: String?,
    val poster: String?,
    val logo: String?,
    val name: String?,
    val episodeTitle: String?,
    val airDate: String?,
    val overview: String?,
    val showDescription: String?,
    val rating: Double?,
    val contentLanguage: String? = null,
    val runtimeMinutes: Int? = null,
    val ageRating: String? = null
)

internal data class NextUpResolution(
    val season: Int,
    val episode: Int,
    val videoId: String,
    val episodeTitle: String?,
    val released: String?,
    val hasAired: Boolean,
    val airDateLabel: String?,
    val lastWatched: Long
)

private data class NextUpReleaseState(
    val sortTimestamp: Long,
    val releaseTimestamp: Long?,
    val isReleaseAlert: Boolean,
    val isNewSeasonRelease: Boolean
)

internal class CwDebugSession {
    fun markPhase(value: String) = Unit
    fun logStart(
        snapshot: ContinueWatchingSettingsSnapshot,
        recentItemsCount: Int,
        recentSeedsCount: Int,
        cutoffMs: Long?
    ) = Unit
    fun recordInProgressCount(count: Int) = Unit
    fun recordNextUpBuildComplete(count: Int, elapsedMs: Long) = Unit
    fun recordLightweightRendered(count: Int, elapsedMs: Long) = Unit
    fun recordInitialRendered(count: Int, elapsedMs: Long) = Unit
    fun recordPartialRendered(count: Int, elapsedMs: Long) = Unit
    fun recordEnrichmentDelay(delayMs: Long) = Unit
    fun recordEnrichmentComplete(elapsedMs: Long, changed: Boolean) = Unit
    fun recordMetaCacheHit(progress: WatchProgress) = Unit
    fun recordMetaAttempt(
        progress: WatchProgress,
        type: String,
        candidateId: String,
        elapsedMs: Long,
        outcome: String
    ) = Unit
    fun recordMetaResolveFinished(
        progress: WatchProgress,
        elapsedMs: Long,
        success: Boolean,
        attempts: Int
    ) = Unit
    fun recordMetaTimeout() = Unit
    fun recordMetaError() = Unit
    fun recordTmdbIdLookup(progress: WatchProgress, candidateCount: Int, resolved: Boolean, elapsedMs: Long) = Unit
    fun recordTmdbIdCacheHit(progress: WatchProgress, resolved: Boolean) = Unit
    fun recordTmdbCall(kind: String, elapsedMs: Long, success: Boolean) = Unit
    fun recordNextUpAttempt(progress: WatchProgress) = Unit
    fun recordNextUpResult(progress: WatchProgress, reason: String, elapsedMs: Long, resolved: Boolean) = Unit
    fun recordNextUpCacheHit(progress: WatchProgress, resolved: Boolean, showUnairedNextUp: Boolean) = Unit
    fun logSummary(cancelled: Boolean = false) = Unit
}

/** [read]'s result, or [default] when it fails. Cancellation is rethrown, never turned into [default]. */
private inline fun <T> readOrDefault(default: T, read: () -> T): T = try {
    read()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    default
}

/**
 * Holds pipeline runs while the in-app player is open. Home is covered then, and a rebuild (for
 * example when the episode crosses the watched threshold) allocates enough to stall playback
 * on low-memory TV devices. The hold also covers pause, buffering and seeks, so a held rebuild
 * cannot start mid-episode and keep running once playback resumes. The latest snapshot runs
 * once the player closes.
 */
private fun Flow<ContinueWatchingSettingsSnapshot>.holdWhilePlayerOpen(): Flow<ContinueWatchingSettingsSnapshot> =
    combine(this, PlayerSessionTracker.isSessionOpen) { snapshot, playerOpen ->
        snapshot.takeUnless { playerOpen }
    }
        .filterNotNull()
        .distinctUntilChanged { old, new -> old === new }

@OptIn(kotlinx.coroutines.FlowPreview::class)
internal fun HomeViewModel.loadContinueWatchingPipeline(
    allowZeroInitialDebounce: Boolean = false
) {
    cwPipelineJob?.cancel()
    cwPipelineJob = viewModelScope.launch {
        val useZeroInitialDebounce = allowZeroInitialDebounce &&
            cwInitialZeroDebounceConsumed.compareAndSet(false, true)
        watchProgressRepository.progressProviderResolved.first { it }
        watchedSeriesStateHolder.loadFromDisk(profileManager.activeProfileId.value)
        combine(
            combine(
                watchProgressRepository.allProgress,
                watchProgressRepository.observeNextUpSeeds(),
                watchProgressRepository.observeRemoteProgressLoaded()
            ) { items, nextUpSeeds, hasLoaded ->
                ProgressSnapshot(items, nextUpSeeds, hasLoaded)
            },
            combine(
                traktSettingsDataStore.continueWatchingDaysCap,
                traktSettingsDataStore.dismissedNextUpKeys,
                layoutPreferenceDataStore.showUnairedNextUp,
                layoutPreferenceDataStore.nextUpFromFurthestEpisode,
                layoutPreferenceDataStore.continueWatchingSortMode
            ) { daysCap, dismissedNextUp, showUnairedNextUp, nextUpFromFurthest, sortMode ->
                arrayOf(daysCap, dismissedNextUp, showUnairedNextUp, nextUpFromFurthest, sortMode)
            },
            watchProgressRepository.watchedItems.map { it.size },
            cwPipelineRefreshTrigger,
            combine(
                simklSyncRepository.state.map { state -> state.snapshot.rewatchRuns },
                cwOptimisticRewatchRuns
            ) { accountRuns, optimisticRuns ->
                mergeOptimisticRewatchRuns(accountRuns, optimisticRuns)
            }.distinctUntilChanged()
        ) { progressSnapshot, settingsSnapshot, watchedItemsSize, _, rewatchRuns ->
            val (items, nextUpSeeds, hasLoadedRemoteProgress) = progressSnapshot
            @Suppress("UNCHECKED_CAST")
            val daysCap = settingsSnapshot[0] as Int
            val dismissedNextUp = settingsSnapshot[1] as Set<String>
            val showUnairedNextUp = settingsSnapshot[2] as Boolean
            val nextUpFromFurthestEpisode = settingsSnapshot[3] as Boolean
            val continueWatchingSortMode = settingsSnapshot[4] as ContinueWatchingSortMode
            ContinueWatchingSettingsSnapshot(
                items = items,
                nextUpSeeds = nextUpSeeds,
                daysCap = daysCap,
                dismissedNextUp = dismissedNextUp,
                showUnairedNextUp = showUnairedNextUp,
                nextUpFromFurthestEpisode = nextUpFromFurthestEpisode,
                continueWatchingSortMode = continueWatchingSortMode,
                watchedItemsVersion = watchedItemsSize,
                hasLoadedRemoteProgress = hasLoadedRemoteProgress,
                rewatchRuns = rewatchRuns
            )
        }.debounce {
            if (useZeroInitialDebounce && !_initialCwResolved.value) {
                0L
            } else {
                CW_PROGRESS_DEBOUNCE_MS
            }
        }.holdWhilePlayerOpen().collectLatest { snapshot ->
            cwLastCycleStartedAtMs = System.currentTimeMillis()
            val debug = CwDebugSession()
            val pipelineProfileId = profileManager.activeProfileId.value
            try {
                debug.markPhase("filter-snapshot")
                val cycleStartMs = SystemClock.elapsedRealtime()
                val useTrackingProvider = watchProgressRepository.hasActiveTrackingProgressProvider()
                val items = snapshot.items
                // A rewatch run the user is following decides where its series sits in Next Up, so
                // a seed a run is newer than carries the run position instead of the old watch
                // position. Everything downstream reads this list, which is why the runs are
                // applied here rather than at the resolver: the resolver offers the episode after
                // the seed it is given, and with the run as the seed that is the next step of the
                // run. A run whose series has no local seed at all is added as a seed, because with
                // a provider owning the completed history there is nothing else to carry it.
                val nextUpSeeds = applyRewatchRunPositions(snapshot.nextUpSeeds, snapshot.rewatchRuns)
                val daysCap = snapshot.daysCap
                // Closing a run used to leave a dismissal under the card's content id. A new run of
                // the same title opened on Simkl is a running run, so it outranks that dismissal.
                // Only a run whose card is on screen does: the dismissal of a canonical card that is
                // newer than the run holds.
                val dismissedNextUp = withoutLiveRewatchDismissals(
                    dismissed = snapshot.dismissedNextUp,
                    runs = runsLeadingTheirSeries(snapshot.nextUpSeeds, snapshot.rewatchRuns)
                )
                val showUnairedNextUp = snapshot.showUnairedNextUp
                val nextUpFromFurthestEpisode = snapshot.nextUpFromFurthestEpisode
                val continueWatchingSortMode = snapshot.continueWatchingSortMode
                val cutoffMs = watchProgressRepository.activeProviderContinueWatchingCutoffEpochMs(
                    daysCap = daysCap,
                    nowEpochMs = System.currentTimeMillis()
                )
                val recentItems = items
                    .asSequence()
                    .filter { progress -> cutoffMs == null || progress.lastWatched >= cutoffMs }
                    .sortedByDescending { it.lastWatched }
                    .take(CW_MAX_RECENT_PROGRESS_ITEMS)
                    .toList()

                val recentNextUpSeeds = nextUpSeeds
                    .asSequence()
                    .filter { progress -> cutoffMs == null || progress.lastWatched >= cutoffMs }
                    .sortedByDescending { it.lastWatched }
                    .take(CW_MAX_RECENT_PROGRESS_ITEMS)
                    .toList()
                val completedSeedsByContent = nextUpSeeds
                    .asSequence()
                    .filter { shouldUseAsCompletedSeed(it) }
                    .mapNotNull { seed ->
                        val season = seed.season ?: return@mapNotNull null
                        val episode = seed.episode ?: return@mapNotNull null
                        seed.contentId to CompletedEpisodeSeed(
                            season = season,
                            episode = episode,
                            completedAt = seed.lastWatched
                        )
                    }
                    .groupBy(keySelector = { it.first }, valueTransform = { it.second })
                // All series that still have at least one watched-episode seed.
                // Used to drop cached next-up items for series whose episodes
                // have been fully unmarked as watched.
                val activeSeedContentIds = nextUpSeeds
                    .mapTo(mutableSetOf()) { it.contentId }
                // Evict in-memory next-up caches for series that lost all seeds
                // (e.g. user unmarked all episodes as watched).
                // Skip eviction when seeds haven't loaded yet to avoid wiping
                // valid cached items before Trakt responds.
                if (snapshot.hasLoadedRemoteProgress) {
                    synchronized(discoveredOlderNextUpItems) {
                        discoveredOlderNextUpItems.removeAll { it.info.contentId !in activeSeedContentIds }
                    }
                    synchronized(cwEnrichedNextUpOverlay) {
                        cwEnrichedNextUpOverlay.keys.removeAll { it !in activeSeedContentIds }
                    }
                }

                debug.logStart(
                    snapshot = snapshot,
                    recentItemsCount = recentItems.size,
                    recentSeedsCount = recentNextUpSeeds.size,
                    cutoffMs = cutoffMs
                )

                // Load cached CW snapshots for instant render before Trakt responds
                val (cachedNextUp, cachedInProgress) = coroutineScope {
                    val nextUpDeferred = async(Dispatchers.IO) {
                        readOrDefault(emptyList()) { cwEnrichmentCache.getNextUpSnapshot(pipelineProfileId) }
                    }
                    val inProgressDeferred = async(Dispatchers.IO) {
                        readOrDefault(emptyList()) { cwEnrichmentCache.getInProgressSnapshot(pipelineProfileId) }
                    }
                    nextUpDeferred.await() to inProgressDeferred.await()
                }
                if (cwNoNextUpSeedsProfileId != pipelineProfileId) {
                    // A cancelled read ends this cycle. Swallowed, a cycle cancelled by a profile
                    // switch went on to publish its rows and claim the seeds for its profile.
                    val storedNoNextUp = readOrDefault(emptyMap()) { cwEnrichmentCache.getNoNextUpSeeds(pipelineProfileId) }
                    cwNoNextUpSeeds.value = storedNoNextUp
                    cwNoNextUpSeedsProfileId = pipelineProfileId
                }
                // Build enrichment lookup from cached snapshots (replaces old CwEnrichmentEntry)
                val cachedEnrichmentFromInProgress = cachedInProgress.associateBy { it.contentId }
                val cachedEnrichmentFromNextUp = cachedNextUp.associateBy { it.contentId }

                // Seed the in-memory enrichment overlay from disk cache on first cycle
                // so that fresh builds use enriched titles/thumbnails from the start.
                if (cwEnrichedNextUpOverlay.isEmpty() && cachedNextUp.isNotEmpty()) {
                    cachedNextUp.forEach { cached ->
                        cwDiskSeededNextUpOverlayIds += cached.contentId
                        cwEnrichedNextUpOverlay[cached.contentId] = NextUpInfo(
                            contentId = cached.contentId,
                            contentType = cached.contentType,
                            name = cached.name,
                            poster = cached.poster,
                            backdrop = cached.backdrop,
                            logo = cached.logo,
                            videoId = cached.videoId,
                            season = cached.season,
                            episode = cached.episode,
                            episodeTitle = cached.episodeTitle,
                            episodeDescription = cached.episodeDescription,
                            thumbnail = cached.thumbnail,
                            released = cached.released,
                            hasAired = cached.hasAired,
                            airDateLabel = cached.airDateLabel,
                            lastWatched = cached.lastWatched,
                            imdbRating = cached.imdbRating,
                            genres = cached.genres,
                            releaseInfo = cached.releaseInfo,
                            sortTimestamp = cached.sortTimestamp,
                            releaseTimestamp = cached.releaseTimestamp,
                            isReleaseAlert = cached.isReleaseAlert,
                            isNewSeasonRelease = cached.isNewSeasonRelease,
                            seedSeason = cached.seedSeason,
                            seedEpisode = cached.seedEpisode,
                            contentLanguage = cached.contentLanguage
                        )
                    }
                }
                val inProgressOnly = buildList {
                    val liveInProgress = deduplicateInProgress(
                        recentItems.filter { shouldTreatAsInProgressForContinueWatching(it) }
                    ).filter { progress ->
                        shouldTreatAsActiveInProgressForNextUpSuppression(
                            progress = progress,
                            completedSeeds = completedSeedsByContent[progress.contentId].orEmpty(),
                            nextUpFromFurthestEpisode = nextUpFromFurthestEpisode
                        )
                    }
                    if (liveInProgress.isNotEmpty()) {
                        liveInProgress.forEach { progress ->
                            val cached = cachedEnrichmentFromInProgress[progress.contentId]
                            // Episode details saved for another episode would show until enrichment
                            // replaces them, so they are only used for the same episode.
                            val sameEpisode = cached != null &&
                                cached.season == progress.season && cached.episode == progress.episode
                            val displayProgress = if (cached != null && (cached.backdrop != null || cached.poster != null || cached.logo != null || cached.name.isNotBlank())) {
                                progress.copy(
                                    backdrop = cached.backdrop ?: progress.backdrop,
                                    poster = cached.poster ?: progress.poster,
                                    logo = cached.logo ?: progress.logo,
                                    name = cached.name.takeIf { it.isNotBlank() } ?: progress.name,
                                    // The last shown title is the enriched one. A title from remote
                                    // progress (e.g. Trakt or Simkl) is never replaced by it, so
                                    // preferring that one swapped the title on every launch.
                                    episodeTitle = if (sameEpisode) (cached.episodeTitle ?: progress.episodeTitle) else progress.episodeTitle,
                                    videoId = if (sameEpisode) (progress.videoId.takeIf { it.isNotBlank() } ?: cached.videoId) else progress.videoId
                                )
                            } else {
                                progress
                            }
                            add(
                                ContinueWatchingItem.InProgress(
                                    progress = displayProgress,
                                    episodeThumbnail = cached?.takeIf { sameEpisode }?.episodeThumbnail,
                                    episodeDescription = cached?.takeIf { sameEpisode }?.episodeDescription,
                                    episodeImdbRating = cached?.takeIf { sameEpisode }?.episodeImdbRating,
                                    genres = cached?.genres ?: emptyList(),
                                    releaseInfo = cached?.releaseInfo,
                                    contentLanguage = cached?.contentLanguage,
                                    mdbListRatings = cached?.mdbListRatings,
                                    runtime = cached?.runtime,
                                    released = cached?.released,
                                    ageRating = cached?.ageRating
                                )
                            )
                        }
                    }
                    if (
                        shouldRestoreCachedInProgress(
                            hasLiveInProgress = liveInProgress.isNotEmpty(),
                            hasActiveTrackingProvider = useTrackingProvider,
                            hasCachedInProgress = cachedInProgress.isNotEmpty(),
                            hasProviderItems = items.isNotEmpty(),
                            hasLoadedRemoteProgress = snapshot.hasLoadedRemoteProgress
                        )
                    ) {
                        cachedInProgress.forEach { cached ->
                            add(
                                ContinueWatchingItem.InProgress(
                                    progress = WatchProgress(
                                        contentId = cached.contentId,
                                        contentType = cached.contentType,
                                        name = cached.name,
                                        poster = cached.poster,
                                        backdrop = cached.backdrop,
                                        logo = cached.logo,
                                        videoId = cached.videoId,
                                        season = cached.season,
                                        episode = cached.episode,
                                        episodeTitle = cached.episodeTitle,
                                        position = cached.position,
                                        duration = cached.duration,
                                        lastWatched = cached.lastWatched,
                                        progressPercent = cached.progressPercent
                                    ),
                                    episodeThumbnail = cached.episodeThumbnail,
                                    episodeDescription = cached.episodeDescription,
                                    episodeImdbRating = cached.episodeImdbRating,
                                    genres = cached.genres,
                                    releaseInfo = cached.releaseInfo,
                                    mdbListRatings = cached.mdbListRatings,
                                    runtime = cached.runtime,
                                    released = cached.released,
                                    ageRating = cached.ageRating
                                )
                            )
                        }
                    }
                }
                debug.recordInProgressCount(inProgressOnly.size)

                debug.markPhase("render-in-progress")
                // Render in-progress items + cached next-up immediately
                val currentSeedByContentId = nextUpSeeds
                    .filter { it.season != null && it.episode != null }
                    .associateBy({ it.contentId }, { (it.season!! to it.episode!!) })
                val cachedNextUpItems = cachedNextUp.mapNotNull { cached ->
                    // Skip if this show is already in-progress (suppression)
                    if (inProgressOnly.any { it.progress.contentId == cached.contentId }) return@mapNotNull null
                    // Skip dismissed items
                    if (nextUpDismissKey(cached.contentId, cached.seedSeason, cached.seedEpisode) in dismissedNextUp) return@mapNotNull null
                    // Recalculate release alert flags from persisted timestamps so that
                    // badges appear correctly even when the cache was written before the
                    // new season aired (fixes stale isNewSeasonRelease/isReleaseAlert/hasAired).
                    val (freshHasAired, freshIsReleaseAlert, freshIsNewSeasonRelease) = recalculateCachedReleaseBadge(cached)
                    // Respect "show unaired" setting (use recalculated hasAired)
                    if (!freshHasAired && !showUnairedNextUp) return@mapNotNull null
                    // Drop if the series no longer has any watched-episode seeds
                    // (e.g. user unmarked all episodes as watched).
                    if (snapshot.hasLoadedRemoteProgress && cached.contentId !in activeSeedContentIds) return@mapNotNull null
                    // Skip fully-watched shows unless:
                    // - the cached item is an unaired upcoming episode (new season in 7-day window)
                    // - the series has an active seed (user is rewatching)
                    if (cached.contentId in fullyWatchedSeriesIds.fullyWatchedSeriesIds.value) {
                        if (freshHasAired && cached.contentId !in activeSeedContentIds) return@mapNotNull null
                    }
                    val currentSeed = currentSeedByContentId[cached.contentId]
                    if (currentSeed != null && cached.seedSeason != null && cached.seedEpisode != null) {
                        val (curSeason, curEpisode) = currentSeed
                        val seedAdvanced = curSeason > cached.seedSeason ||
                            (curSeason == cached.seedSeason && curEpisode > cached.seedEpisode)
                        if (seedAdvanced) return@mapNotNull null
                    }
                    ContinueWatchingItem.NextUp(
                        info = NextUpInfo(
                            contentId = cached.contentId,
                            contentType = cached.contentType,
                            name = cached.name,
                            poster = cached.poster,
                            backdrop = cached.backdrop,
                            logo = cached.logo,
                            videoId = cached.videoId,
                            season = cached.season,
                            episode = cached.episode,
                            episodeTitle = cached.episodeTitle,
                            episodeDescription = cached.episodeDescription,
                            thumbnail = cached.thumbnail,
                            released = cached.released,
                            hasAired = freshHasAired,
                            airDateLabel = cached.airDateLabel,
                            lastWatched = cached.lastWatched,
                            imdbRating = cached.imdbRating,
                            genres = cached.genres,
                            releaseInfo = cached.releaseInfo,
                            sortTimestamp = if (freshIsReleaseAlert && cached.releaseTimestamp != null) cached.releaseTimestamp else cached.lastWatched,
                            releaseTimestamp = cached.releaseTimestamp,
                            isReleaseAlert = freshIsReleaseAlert,
                            isNewSeasonRelease = freshIsNewSeasonRelease,
                            seedSeason = cached.seedSeason,
                            seedEpisode = cached.seedEpisode,
                            contentLanguage = cached.contentLanguage
                        )
                    )
                }
                // Keep the card of a series whose episode was just finished until its fresh
                // next-up replaces it. Dropping it here and adding it back below moved focus
                // to the neighbouring card.
                val awaitingNextUpItems = continueWatchingCardsAwaitingNextUp(
                    shownItems = _uiState.value.continueWatchingItems,
                    placedContentIds = inProgressOnly.mapTo(mutableSetOf()) { it.progress.contentId } +
                        cachedNextUpItems.map { it.info.contentId },
                    seededContentIds = activeSeedContentIds,
                    dismissedNextUpKeys = dismissedNextUp
                )
                if (inProgressOnly.isNotEmpty() || cachedNextUpItems.isNotEmpty()) {
                    val initialItems = applyContinueWatchingEnrichmentOverlay(
                        mergeContinueWatchingItems(
                            inProgressItems = inProgressOnly +
                                awaitingNextUpItems.filterIsInstance<ContinueWatchingItem.InProgress>(),
                            nextUpItems = cachedNextUpItems +
                                awaitingNextUpItems.filterIsInstance<ContinueWatchingItem.NextUp>(),
                            mode = continueWatchingSortMode,
                            nextUpFromFurthestEpisode = nextUpFromFurthestEpisode
                        )
                    )
                    val (mainItems, upcomingOnly) = splitUpcomingItems(initialItems, continueWatchingSortMode)

                    _uiState.update { state ->
                        val holdForRewatchClose = shouldHoldContinueWatchingDuringRewatchClose(
                            currentMain = state.continueWatchingItems,
                            currentUpcoming = state.upcomingItems,
                            incomingMain = mainItems,
                            incomingUpcoming = upcomingOnly,
                            rewatchClosePending = cwPendingRewatchCloseContentIds.isNotEmpty()
                        )
                        if (holdForRewatchClose) {
                            state
                        } else if (mainItems.isEmpty() && upcomingOnly.isEmpty() && state.continueWatchingItems.isNotEmpty()) {
                            state
                        } else if (state.continueWatchingItems == mainItems && state.upcomingItems == upcomingOnly) {
                            state
                        } else if (!snapshot.hasLoadedRemoteProgress && state.continueWatchingItems.isNotEmpty() && mainItems.size < state.continueWatchingItems.size) {
                            state
                        } else {
                            state.copy(continueWatchingItems = mainItems, upcomingItems = upcomingOnly)
                        }
                    }
                    _initialCwResolved.value = true
                    debug.recordInitialRendered(
                        count = initialItems.size,
                        elapsedMs = SystemClock.elapsedRealtime() - cycleStartMs
                    )
                    // Persist in-progress snapshot early so force-close doesn't lose items.
                    if (inProgressOnly.isNotEmpty() && snapshot.hasLoadedRemoteProgress) {
                        viewModelScope.launch(Dispatchers.IO) {
                            val brokenUrls = com.nuvio.tv.ui.components.brokenImageUrls
                            val ipSnap = inProgressOnly.map { item ->
                                com.nuvio.tv.data.local.CachedInProgressItem(
                                    contentId = item.progress.contentId, contentType = item.progress.contentType,
                                    name = item.progress.name, poster = item.progress.poster,
                                    backdrop = item.progress.backdrop, logo = item.progress.logo,
                                    videoId = item.progress.videoId, season = item.progress.season,
                                    episode = item.progress.episode, episodeTitle = item.progress.episodeTitle,
                                    position = item.progress.position, duration = item.progress.duration,
                                    lastWatched = item.progress.lastWatched, progressPercent = item.progress.progressPercent,
                                    episodeThumbnail = item.episodeThumbnail?.takeIf { it !in brokenUrls },
                                    episodeDescription = item.episodeDescription,
                                    episodeImdbRating = item.episodeImdbRating,
                                    genres = item.genres, releaseInfo = item.releaseInfo,
                                    contentLanguage = item.contentLanguage,
                                    mdbListRatings = item.mdbListRatings,
                                    runtime = item.runtime,
                                    released = item.released,
                                    ageRating = item.ageRating
                                )
                            }
                            runCatching {
                                if (profileManager.activeProfileId.value == pipelineProfileId) {
                                    cwEnrichmentCache.saveInProgressSnapshot(ipSnap, profileId = pipelineProfileId)
                                }
                            }
                        }
                    }
                }

                debug.markPhase("build-next-up")
                val nextUpStartMs = SystemClock.elapsedRealtime()
                val publishedPartialNextUpCount = AtomicInteger(0)
                val partialPublishMutex = Mutex()
                val nextUpItems = buildLightweightNextUpItems(
                    pipelineProfileId = pipelineProfileId,
                    allProgress = recentItems,
                    nextUpSeeds = recentNextUpSeeds,
                    inProgressItems = inProgressOnly,
                    dismissedNextUp = dismissedNextUp,
                    showUnairedNextUp = showUnairedNextUp,
                    nextUpFromFurthestEpisode = nextUpFromFurthestEpisode,
                    debug = debug,
                    onPartialUpdate = { partialNextUpItems ->
                        partialPublishMutex.withLock {
                            val partialCount = partialNextUpItems.size
                            if (partialCount > publishedPartialNextUpCount.get()) {
                                publishedPartialNextUpCount.set(partialCount)
                                val freshIds = partialNextUpItems.map { it.info.contentId }.toSet()
                                val cachedPartialNextUp = partialNextUpItems.map { nextUp ->
                                    val cached = cachedEnrichmentFromNextUp[nextUp.info.contentId]
                                    if (cached != null && cached.season == nextUp.info.season && cached.episode == nextUp.info.episode) {
                                        nextUp.copy(info = nextUp.info.copy(
                                            thumbnail = nextUp.info.thumbnail ?: cached.thumbnail,
                                            backdrop = cached.backdrop ?: nextUp.info.backdrop,
                                            poster = cached.poster ?: nextUp.info.poster,
                                            logo = cached.logo ?: nextUp.info.logo,
                                            name = cached.name.takeIf { it.isNotBlank() } ?: nextUp.info.name,
                                            contentLanguage = nextUp.info.contentLanguage ?: cached.contentLanguage
                                        ))
                                    } else nextUp
                                }
                                // Keep cached next-up items for series not yet processed
                                // by the fresh pipeline so they don't disappear mid-build.
                                val retainedCached = cachedNextUpItems.filter {
                                    it.info.contentId !in freshIds
                                }
                                val retainedAwaiting = awaitingNextUpItems.filter {
                                    it.contentId() !in freshIds
                                }
                                val partialItems = applyContinueWatchingEnrichmentOverlay(
                                    mergeContinueWatchingItems(
                                        inProgressItems = inProgressOnly +
                                            retainedAwaiting.filterIsInstance<ContinueWatchingItem.InProgress>(),
                                        nextUpItems = cachedPartialNextUp + retainedCached +
                                            retainedAwaiting.filterIsInstance<ContinueWatchingItem.NextUp>(),
                                        mode = continueWatchingSortMode,
                                        nextUpFromFurthestEpisode = nextUpFromFurthestEpisode
                                    )
                                )
                                val (partialMain, partialUpcoming) = splitUpcomingItems(partialItems, continueWatchingSortMode)
                                _uiState.update { state ->
                                    val holdForRewatchClose = shouldHoldContinueWatchingDuringRewatchClose(
                                        currentMain = state.continueWatchingItems,
                                        currentUpcoming = state.upcomingItems,
                                        incomingMain = partialMain,
                                        incomingUpcoming = partialUpcoming,
                                        rewatchClosePending = cwPendingRewatchCloseContentIds.isNotEmpty()
                                    )
                                    if (holdForRewatchClose) {
                                        state
                                    } else if (state.continueWatchingItems == partialMain && state.upcomingItems == partialUpcoming) {
                                        state
                                    } else if (!snapshot.hasLoadedRemoteProgress && state.continueWatchingItems.isNotEmpty()) {
                                        // Don't overwrite with partial data until remote progress
                                        // has loaded. Partial next-up resolution should not replace
                                        // cached items that include Trakt in-progress entries.
                                        state
                                    } else {
                                        state.copy(continueWatchingItems = partialMain, upcomingItems = partialUpcoming)
                                    }
                                }
                                debug.recordPartialRendered(
                                    count = partialItems.size,
                                    elapsedMs = SystemClock.elapsedRealtime() - cycleStartMs
                                )
                            }
                        }
                    }
                )
                debug.recordNextUpBuildComplete(
                    count = nextUpItems.size,
                    elapsedMs = SystemClock.elapsedRealtime() - nextUpStartMs
                )

                // Badge evaluation is handled exclusively by publishBadgeUpdate below,
                // which uses getWatchedShowEpisodes() as the single source of truth.
                // No seed-based heuristics here.
                val allWatchedItems = watchProgressRepository.watchedItems.first()
                // --- Async badge evaluation ---
                // Resolve meta for all series with watched episodes and evaluate badges.
                // Uses getWatchedShowEpisodes() as the single source of truth.
                launch(Dispatchers.IO) {
                    val allWatchedEpisodes = watchProgressRepository.getWatchedShowEpisodes()

                    // Skip badge evaluation if watched episodes haven't changed since
                    // last cycle (e.g. position save triggered pipeline restart).
                    val currentKeys = allWatchedEpisodes.keys
                    if (currentKeys == cwLastBadgeEpisodeKeys) {
                        // Keys unchanged — just re-run publishBadgeUpdate with cached data
                        // in case in-memory badge episode cache was populated by a prior cycle.
                        publishBadgeUpdate(allWatchedEpisodes, pipelineProfileId)
                        return@launch
                    }
                    cwLastBadgeEpisodeKeys = currentKeys.toSet()

                    val showIdSiblings = watchProgressRepository.getShowIdSiblings()
                    cwLastShowIdSiblings = showIdSiblings

                    // Deduplicate IDs using Trakt's sibling mapping (IMDB ↔ TMDB from
                    // the same show). Resolve meta once per show, then cross-cache the
                    // result under all sibling IDs. When multiple TMDB shows share the
                    // same IMDB (e.g. Trakt season splits), they have separate Trakt
                    // entries with distinct sibling sets, so they won't collide.
                    val resolvableIds = allWatchedEpisodes.keys.filter { contentId ->
                        if (contentId.startsWith("trakt:")) return@filter false
                        val cacheKey = "series:$contentId"
                        synchronized(cwBadgeEpisodeCache) {
                            !cwBadgeEpisodeCache.containsKey(cacheKey) &&
                                !cwBadgeEpisodeCache.containsKey("tv:$contentId")
                        }
                    }
                    // Build groups from sibling map: cluster IDs that belong to the same show.
                    val visited = mutableSetOf<String>()
                    // IDs with ambiguous siblings (shared IMDB across multiple shows)
                    // must not be pulled into other groups via cross-caching.
                    val ambiguousIds = showIdSiblings.entries
                        .filter { "__ambiguous__" in it.value }
                        .map { it.key }
                        .toSet()
                    val idGroups = mutableListOf<List<String>>()
                    for (id in resolvableIds) {
                        if (id in visited) continue
                        val siblings = showIdSiblings[id]
                        val group = if (siblings != null && "__ambiguous__" !in siblings) {
                            val cluster = (siblings + id)
                                .filter { it in resolvableIds && !it.startsWith("trakt:") && it !in ambiguousIds }
                            if (cluster.isEmpty()) listOf(id)
                            else cluster.sortedBy { if (it.startsWith("tt")) 0 else 1 }
                        } else {
                            listOf(id)
                        }
                        visited.addAll(group)
                        idGroups.add(group)
                    }
                    val staleGroups = idGroups.filter { group ->
                        fullyWatchedSeriesIds.filterStaleIds(setOf(group.first())).isNotEmpty()
                    }
                    // Split into first-time (never validated) vs revalidation (expired deadline).
                    val (firstTimeGroups, revalidationGroups) = staleGroups.partition { group ->
                        !fullyWatchedSeriesIds.hasBeenValidated(group.first())
                    }

                    // First-time: resolve as fast as possible so badges appear quickly.
                    if (firstTimeGroups.isNotEmpty()) {
                        val metaSemaphore = Semaphore(2)
                        firstTimeGroups.map { group ->
                            async {
                                metaSemaphore.withPermit {
                                    resolveBadgeGroup(group)
                                }
                            }
                        }.awaitAll()
                    }

                    // Revalidation: process gently to avoid CPU/memory spikes.
                    if (revalidationGroups.isNotEmpty()) {
                        for (group in revalidationGroups) {
                            resolveBadgeGroup(group)
                            kotlinx.coroutines.yield()
                        }
                    }

                    // Single badge evaluation after all meta is resolved.
                    publishBadgeUpdate(allWatchedEpisodes, pipelineProfileId)
                }

                // --- CW next-up injection ---
                // Discover next-up items for older seeds and inject release alerts into CW.
                // Hidden (dropped) shows are already filtered out by observeWatchedShowSeeds().
                val conclusivelyProcessedOlderContentIds = ConcurrentHashMap.newKeySet<String>()
                val resolvedOlderNextUpContentIds = ConcurrentHashMap.newKeySet<String>()
                if (true) {
                    val recentSeedContentIds = recentNextUpSeeds
                        .filter { isSeriesTypeCW(it.contentType) && it.season != null && it.episode != null }
                        .map { it.contentId }
                        .toSet()
                    val allSeedContentIds = nextUpSeeds
                        .filter { isSeriesTypeCW(it.contentType) && it.season != null && it.episode != null }
                        .map { it.contentId }
                        .toSet()
                    // Include seeds that were in the recent window but didn't fit
                    // into CW_MAX_NEXT_UP_LOOKUPS — they were never processed by
                    // buildLightweightNextUpItems and need async resolution.
                    val processedContentIds = synchronized(cwLastProcessedNextUpContentIds) {
                        cwLastProcessedNextUpContentIds.toSet()
                    }
                    val olderSeedContentIds = allSeedContentIds - processedContentIds - cwProcessedOlderSeedContentIds
                    val uncachedOlderSeedIds = olderSeedContentIds.filter { contentId ->
                        // Skip series validated recently — no new episodes expected within TTL.
                        if (fullyWatchedSeriesIds.isSeriesValidationFresh(contentId)) return@filter false
                        // Allow series in disk cache to be re-resolved when their
                        // validation TTL has expired — otherwise stale badge flags
                        // (isNewSeasonRelease, isReleaseAlert) never get refreshed and
                        // new seasons won't show the correct badge until manual cache clear.
                        synchronized(cwNextUpResolutionCache) {
                            cwNextUpResolutionCache.keys.none { it.startsWith("$contentId|") }
                        }
                    }.toSet()
                    if (uncachedOlderSeedIds.isNotEmpty()) {
                        val seedsFromNextUp = nextUpSeeds
                            .filter { it.contentId in uncachedOlderSeedIds }
                            .filter { isSeriesTypeCW(it.contentType) && it.season != null && it.episode != null && it.season != 0 }
                            .filter { shouldUseAsCompletedSeed(it) }
                        val seedsFromWatchedItems = uncachedOlderSeedIds
                            .filter { contentId -> seedsFromNextUp.none { it.contentId == contentId } }
                            .mapNotNull { contentId ->
                                val latestEpisode = allWatchedItems
                                    .filter { it.contentId == contentId && it.season != null && it.episode != null }
                                    .maxWithOrNull(compareBy({ it.season }, { it.episode }))
                                    ?: return@mapNotNull null
                                WatchProgress(
                                    contentId = contentId,
                                    contentType = "series",
                                    name = latestEpisode.title,
                                    poster = null, backdrop = null, logo = null,
                                    videoId = contentId,
                                    season = latestEpisode.season,
                                    episode = latestEpisode.episode,
                                    episodeTitle = null,
                                    position = 1L, duration = 1L,
                                    lastWatched = latestEpisode.watchedAt,
                                    progressPercent = 100f
                                )
                            }
                        val uncachedSeeds = (seedsFromNextUp + seedsFromWatchedItems)
                            .groupBy { it.contentId }
                            .mapNotNull { (_, items) -> choosePreferredNextUpSeed(items, nextUpFromFurthestEpisode) }
                        if (uncachedSeeds.isNotEmpty()) {
                            launch(Dispatchers.IO) {
                                // Process sequentially with yielding to avoid CPU/GC spikes.
                                // Emit partial updates every few resolved items so user sees
                                // new CW entries appearing progressively.
                                val discoveredNextUpItems = mutableListOf<ContinueWatchingItem.NextUp>()
                                var resolvedSinceLastEmit = 0
                                for (seed in uncachedSeeds) {
                                    cwProcessedOlderSeedContentIds += seed.contentId
                                    // Re-check freshness — badge pipeline may have validated
                                    // this series while we were processing earlier seeds.
                                    if (fullyWatchedSeriesIds.isSeriesValidationFresh(seed.contentId)) {
                                        kotlinx.coroutines.yield()
                                        continue
                                    }
                                    val item = buildNextUpItem(
                                        progress = seed,
                                        showUnairedNextUp = showUnairedNextUp,
                                        pipelineProfileId = pipelineProfileId
                                    ).also { resolved ->
                                        logSimklAsyncNextUpResolution(
                                            seed = seed,
                                            resolved = resolved,
                                            watchedItems = allWatchedItems
                                        )
                                    }
                                    if (item != null) {
                                        conclusivelyProcessedOlderContentIds += seed.contentId
                                        if (
                                            cutoffMs == null ||
                                            item.info.sortTimestamp >= cutoffMs ||
                                            item.info.isReleaseAlert
                                        ) {
                                            resolvedOlderNextUpContentIds += seed.contentId
                                        }
                                        // Same mid-season case as the lightweight path.
                                        if (seed.contentId in fullyWatchedSeriesIds.fullyWatchedSeriesIds.value &&
                                            fullyWatchedNextUpAction(item.info.hasAired) ==
                                            FullyWatchedNextUpAction.KEEP_AND_CLEAR_BADGE
                                        ) {
                                            clearStaleFullyWatchedForAiredNextUp(
                                                contentId = seed.contentId,
                                                nextSeason = item.info.season,
                                                nextEpisode = item.info.episode,
                                                pipelineProfileId = pipelineProfileId
                                            )
                                        }
                                        discoveredNextUpItems.add(item)
                                        resolvedSinceLastEmit++
                                        if (resolvedSinceLastEmit >= 3) {
                                            resolvedSinceLastEmit = 0
                                            // Partial emit: inject discovered items into UI.
                                            // Items within the daysCap window are injected normally.
                                            // Items outside the window are only injected if they're release alerts.
                                            val partialToInject = if (cutoffMs != null) {
                                                discoveredNextUpItems.filter { item ->
                                                    item.info.sortTimestamp >= cutoffMs || item.info.isReleaseAlert
                                                }
                                            } else {
                                                discoveredNextUpItems.toList()
                                            }
                                            if (partialToInject.isNotEmpty()) {
                                                applyConclusiveOlderNextUpResults(
                                                    resolvedItems = partialToInject,
                                                    conclusivelyProcessedContentIds =
                                                        conclusivelyProcessedOlderContentIds.toSet(),
                                                    completedSeedsByContent = completedSeedsByContent,
                                                    nextUpFromFurthestEpisode = nextUpFromFurthestEpisode,
                                                    dismissedNextUpKeys = dismissedNextUp,
                                                    sortMode = continueWatchingSortMode,
                                                    pipelineProfileId = pipelineProfileId,
                                                    persistSnapshot = false
                                                )
                                            }
                                        }
                                    } else {
                                        val seedKey = "${seed.contentId}|${seed.season ?: 1}|${seed.episode ?: 1}"
                                        synchronized(cwNextUpResolutionCache) {
                                            cwNextUpResolutionCache[seedKey] = null
                                        }
                                        // No next-up — mark as validated with smart deadline
                                        // ONLY if meta was actually resolved (confirming no next episode).
                                        // If meta was unavailable (network error), skip marking to avoid
                                        // incorrectly removing the series from Continue Watching.
                                        val metaWasResolved = synchronized(cwMetaCache) {
                                            cwMetaCache["${seed.contentType}:${seed.contentId}"]
                                                ?: cwMetaCache["series:${seed.contentId}"]
                                                ?: cwMetaCache["tv:${seed.contentId}"]
                                        } != null
                                        if (metaWasResolved) {
                                            conclusivelyProcessedOlderContentIds += seed.contentId
                                            val resolvedItemsToRetain = if (cutoffMs != null) {
                                                discoveredNextUpItems.filter { resolvedItem ->
                                                    resolvedItem.info.sortTimestamp >= cutoffMs ||
                                                        resolvedItem.info.isReleaseAlert
                                                }
                                            } else {
                                                discoveredNextUpItems.toList()
                                            }
                                            applyConclusiveOlderNextUpResults(
                                                resolvedItems = resolvedItemsToRetain,
                                                conclusivelyProcessedContentIds =
                                                    conclusivelyProcessedOlderContentIds.toSet(),
                                                completedSeedsByContent = completedSeedsByContent,
                                                nextUpFromFurthestEpisode = nextUpFromFurthestEpisode,
                                                dismissedNextUpKeys = dismissedNextUp,
                                                sortMode = continueWatchingSortMode,
                                                pipelineProfileId = pipelineProfileId,
                                                persistSnapshot = false
                                            )
                                            val nextContentMs = cwBadgeNextSeasonMs[seed.contentId]
                                            val deadline = nextContentMs
                                                ?: (System.currentTimeMillis() + 7L * 24 * 60 * 60 * 1000)
                                            fullyWatchedSeriesIds.updateIdsWithValidation(
                                                validatedIds = setOf(seed.contentId),
                                                profileId = pipelineProfileId,
                                                revalidateAt = mapOf(seed.contentId to deadline),
                                                forceValidation = true
                                            ) { ids -> ids }
                                        }
                                    }
                                    kotlinx.coroutines.yield()
                                }

                                // Re-run badge evaluation with episode caches populated
                                // by buildNextUpItem — picks up fully-watched series
                                // discovered during async inject and persists their
                                // deadlines so they're skipped on next launch.
                                val asyncWatchedEpisodes = watchProgressRepository.getWatchedShowEpisodes()
                                publishBadgeUpdate(asyncWatchedEpisodes, pipelineProfileId)

                                if (conclusivelyProcessedOlderContentIds.isNotEmpty()) {
                                    val itemsToInject = if (cutoffMs != null) {
                                        discoveredNextUpItems.filter { item ->
                                            item.info.sortTimestamp >= cutoffMs || item.info.isReleaseAlert
                                        }
                                    } else {
                                        discoveredNextUpItems.toList()
                                    }
                                    applyConclusiveOlderNextUpResults(
                                        resolvedItems = itemsToInject,
                                        conclusivelyProcessedContentIds =
                                            conclusivelyProcessedOlderContentIds.toSet(),
                                        completedSeedsByContent = completedSeedsByContent,
                                        nextUpFromFurthestEpisode = nextUpFromFurthestEpisode,
                                        dismissedNextUpKeys = dismissedNextUp,
                                        sortMode = continueWatchingSortMode,
                                        pipelineProfileId = pipelineProfileId,
                                        persistSnapshot = true
                                    )
                                }
                            }
                        }
                    }
                }

                debug.markPhase("merge-lightweight")
                // Include previously discovered older next-up items so they survive collectLatest restarts.
                val persistedOlderItems = synchronized(discoveredOlderNextUpItems) {
                    discoveredOlderNextUpItems.toList()
                }
                // Preserve cached next-up items from disk until async inject re-verifies them.
                // Drop items whose series no longer has any watched-episode seeds (only if seeds have loaded).
                val cachedOlderNextUp = cachedNextUp
                    .filter { !snapshot.hasLoadedRemoteProgress || it.contentId in activeSeedContentIds }
                    .map { cached ->
                        val (freshHasAired, freshIsReleaseAlert, freshIsNewSeasonRelease) = recalculateCachedReleaseBadge(cached)
                        ContinueWatchingItem.NextUp(
                            info = NextUpInfo(
                                contentId = cached.contentId,
                                contentType = cached.contentType,
                                name = cached.name,
                                poster = cached.poster,
                                backdrop = cached.backdrop,
                                logo = cached.logo,
                                videoId = cached.videoId,
                                season = cached.season,
                                episode = cached.episode,
                                episodeTitle = cached.episodeTitle,
                                episodeDescription = cached.episodeDescription,
                                thumbnail = cached.thumbnail,
                                released = cached.released,
                                hasAired = freshHasAired,
                                airDateLabel = cached.airDateLabel,
                                lastWatched = cached.lastWatched,
                                imdbRating = cached.imdbRating,
                                genres = cached.genres,
                                releaseInfo = cached.releaseInfo,
                                sortTimestamp = if (freshIsReleaseAlert && cached.releaseTimestamp != null) cached.releaseTimestamp else cached.lastWatched,
                                releaseTimestamp = cached.releaseTimestamp,
                                isReleaseAlert = freshIsReleaseAlert,
                                isNewSeasonRelease = freshIsNewSeasonRelease,
                                seedSeason = cached.seedSeason,
                                seedEpisode = cached.seedEpisode,
                                contentLanguage = cached.contentLanguage
                            )
                        )
                    }
                val recentIds = nextUpItems.map { it.info.contentId }.toSet()
                val inProgressIds = inProgressOnly.map { it.progress.contentId }.toSet()
                // Exclude cached older items for series that the fresh pipeline evaluated
                // but didn't produce a next-up for (e.g. fully watched series).
                val rejectedByFreshPipeline = synchronized(cwLastProcessedNextUpContentIds) {
                    cwLastProcessedNextUpContentIds.toSet()
                } - recentIds
                val olderToInclude = (persistedOlderItems + cachedOlderNextUp)
                    .distinctBy { it.info.contentId }
                    .filter {
                        val isCachedFromDisk = cachedOlderNextUp.any { c -> c.info.contentId == it.info.contentId }
                        val pass =
                            (!snapshot.hasLoadedRemoteProgress || it.info.contentId in activeSeedContentIds || isCachedFromDisk) &&
                            it.info.contentId !in recentIds &&
                            it.info.contentId !in inProgressIds &&
                            (
                                it.info.contentId !in conclusivelyProcessedOlderContentIds ||
                                    it.info.contentId in resolvedOlderNextUpContentIds
                            ) &&
                            // Reject items the fresh pipeline evaluated but produced no
                            // next-up for (e.g. fully watched series).  Cached-from-disk
                            // items survive only until the fresh pipeline processes their
                            // seed — once rejected there, they are removed immediately.
                            it.info.contentId !in rejectedByFreshPipeline &&
                            // Respect "show unaired" setting for all items including cached.
                            (it.info.hasAired || showUnairedNextUp) &&
                            nextUpDismissKey(it.info.contentId, it.info.seedSeason, it.info.seedEpisode) !in dismissedNextUp &&
                            !watchProgressRepository.isDroppedShow(it.info.contentId)
                        pass
                    }
                val allNextUpItems = nextUpItems + olderToInclude
                val freshContentIds = allNextUpItems.map { it.info.contentId }.toSet()
                val retainedFromCache = cachedNextUpItems.filter {
                    it.info.contentId !in freshContentIds &&
                        (
                            it.info.contentId !in conclusivelyProcessedOlderContentIds ||
                                it.info.contentId in resolvedOlderNextUpContentIds
                        ) &&
                        it.info.contentId !in rejectedByFreshPipeline &&
                        nextUpDismissKey(it.info.contentId, it.info.seedSeason, it.info.seedEpisode) !in dismissedNextUp
                }
                val finalNextUpItems = allNextUpItems + retainedFromCache
                val normalItems = applyContinueWatchingEnrichmentOverlay(
                    mergeContinueWatchingItems(
                        inProgressItems = inProgressOnly,
                        nextUpItems = finalNextUpItems.map { nextUp ->
                            val cached = cachedEnrichmentFromNextUp[nextUp.info.contentId]
                            if (cached != null && cached.season == nextUp.info.season && cached.episode == nextUp.info.episode) {
                                nextUp.copy(info = nextUp.info.copy(
                                    thumbnail = nextUp.info.thumbnail ?: cached.thumbnail,
                                    backdrop = cached.backdrop ?: nextUp.info.backdrop,
                                    poster = cached.poster ?: nextUp.info.poster,
                                    logo = cached.logo ?: nextUp.info.logo,
                                    name = cached.name.takeIf { it.isNotBlank() } ?: nextUp.info.name,
                                    episodeDescription = nextUp.info.episodeDescription ?: cached.episodeDescription,
                                    imdbRating = nextUp.info.imdbRating ?: cached.imdbRating,
                                    genres = nextUp.info.genres.ifEmpty { cached.genres },
                                    releaseInfo = nextUp.info.releaseInfo ?: cached.releaseInfo,
                                    contentLanguage = nextUp.info.contentLanguage ?: cached.contentLanguage
                                ))
                            } else nextUp
                        },
                        mode = continueWatchingSortMode,
                        nextUpFromFurthestEpisode = nextUpFromFurthestEpisode
                    )
                )
                val (normalMain, normalUpcoming) = splitUpcomingItems(normalItems, continueWatchingSortMode)

                _uiState.update { state ->
                    // Don't overwrite cached CW with empty data while sources are still loading.
                    // Once remote progress is confirmed loaded (Nuvio Sync completed or Trakt
                    // responded), trust the empty result — items may have been deleted remotely.
                    val holdForRewatchClose = shouldHoldContinueWatchingDuringRewatchClose(
                        currentMain = state.continueWatchingItems,
                        currentUpcoming = state.upcomingItems,
                        incomingMain = normalMain,
                        incomingUpcoming = normalUpcoming,
                        rewatchClosePending = cwPendingRewatchCloseContentIds.isNotEmpty()
                    )
                    val shouldProtectCache = normalMain.isEmpty() && normalUpcoming.isEmpty() &&
                        state.continueWatchingItems.isNotEmpty() &&
                        !snapshot.hasLoadedRemoteProgress
                    val shouldPreventShrink = !snapshot.hasLoadedRemoteProgress &&
                        state.continueWatchingItems.isNotEmpty() &&
                        normalMain.size < state.continueWatchingItems.size
                    if (holdForRewatchClose || shouldProtectCache || shouldPreventShrink) {
                        state
                    } else if (state.continueWatchingItems == normalMain && state.upcomingItems == normalUpcoming) {
                        state
                    } else {
                        state.copy(continueWatchingItems = normalMain, upcomingItems = normalUpcoming)
                    }
                }
                val displayedForDiagnostics = _uiState.value.continueWatchingItems + _uiState.value.upcomingItems
                viewModelScope.launch(Dispatchers.Default) {
                    SimklContinueWatchingDisplayLogger.log(
                        buildSimklCwDisplayDiagnosticReport(
                            displayedItems = displayedForDiagnostics,
                            liveProgress = items,
                            nextUpSeeds = nextUpSeeds,
                            watchedItems = allWatchedItems,
                            freshNextUpItems = nextUpItems,
                            olderResolvedNextUpItems = persistedOlderItems,
                            cachedNextUpItems = cachedNextUpItems,
                            preferFurthestEpisode = nextUpFromFurthestEpisode,
                            hasLoadedRemoteProgress = snapshot.hasLoadedRemoteProgress
                        )
                    )
                }
                debug.recordLightweightRendered(
                    count = normalItems.size,
                    elapsedMs = SystemClock.elapsedRealtime() - cycleStartMs
                )
                // Signal that the first CW cycle completed (items or confirmed empty).
                if (!_initialCwResolved.value) {
                    val hasRealData = normalItems.isNotEmpty() ||
                        !useTrackingProvider ||
                        items.isNotEmpty() ||
                        snapshot.hasLoadedRemoteProgress
                    if (hasRealData) {
                        _initialCwResolved.value = true
                    }
                }

                // Save lightweight CW snapshot to disk immediately so cache stays fresh
                // even if enrichment is cancelled by collectLatest.
                if (!useTrackingProvider || snapshot.hasLoadedRemoteProgress || normalItems.isNotEmpty()) {
                    // The rows are read now, while they are this cycle's. Read inside the job, after a
                    // switch and back (A -> B -> A) they could be B's and still pass the check below.
                    val currentItems = _uiState.value.continueWatchingItems + _uiState.value.upcomingItems
                    viewModelScope.launch(Dispatchers.IO) {
                        val brokenUrls = com.nuvio.tv.ui.components.brokenImageUrls
                        val ratingVisibility = layoutPreferenceDataStore.detailImdbRatingsVisibility.first()
                        val nextUpSnap = currentItems.mapNotNull { item ->
                            val nu = item as? ContinueWatchingItem.NextUp ?: return@mapNotNull null
                            val info = nu.info
                            com.nuvio.tv.data.local.CachedNextUpItem(
                                contentId = info.contentId, contentType = info.contentType, name = info.name,
                                poster = info.poster, backdrop = info.backdrop, logo = info.logo,
                                videoId = info.videoId, season = info.season, episode = info.episode,
                                episodeTitle = info.episodeTitle, episodeDescription = info.episodeDescription,
                                thumbnail = info.thumbnail?.takeIf { it !in brokenUrls },
                                released = info.released, hasAired = info.hasAired, airDateLabel = info.airDateLabel,
                                lastWatched = info.lastWatched, imdbRating = info.imdbRating, genres = info.genres,
                                releaseInfo = info.releaseInfo, sortTimestamp = info.sortTimestamp,
                                releaseTimestamp = info.releaseTimestamp, isReleaseAlert = info.isReleaseAlert,
                                isNewSeasonRelease = info.isNewSeasonRelease, seedSeason = info.seedSeason,
                                seedEpisode = info.seedEpisode, contentLanguage = info.contentLanguage,
                                ratingVisible = ratingVisibility.showEpisodeRating(isWatched = false)
                            )
                        }
                        val ipSnap = currentItems.mapNotNull { item ->
                            val ip = item as? ContinueWatchingItem.InProgress ?: return@mapNotNull null
                            val p = ip.progress
                            val isSeries = p.contentType.let { it == "series" || it == "anime" || it == "tv" }
                            com.nuvio.tv.data.local.CachedInProgressItem(
                                contentId = p.contentId, contentType = p.contentType, name = p.name,
                                poster = p.poster, backdrop = p.backdrop, logo = p.logo,
                                videoId = p.videoId, season = p.season, episode = p.episode,
                                episodeTitle = p.episodeTitle, position = p.position, duration = p.duration,
                                lastWatched = p.lastWatched, progressPercent = p.progressPercent,
                                episodeThumbnail = ip.episodeThumbnail?.takeIf { it !in brokenUrls },
                                episodeDescription = ip.episodeDescription, episodeImdbRating = ip.episodeImdbRating,
                                genres = ip.genres, releaseInfo = ip.releaseInfo,
                                contentLanguage = ip.contentLanguage,
                                mdbListRatings = ip.mdbListRatings,
                                runtime = ip.runtime,
                                released = ip.released,
                                ageRating = ip.ageRating,
                                ratingVisible = !isSeries || ratingVisibility.showEpisodeRating(isWatched = p.isCompleted())
                            )
                        }
                        if (profileManager.activeProfileId.value == pipelineProfileId) {
                            runCatching { cwEnrichmentCache.saveNextUpSnapshot(nextUpSnap, force = true, profileId = pipelineProfileId) }
                            runCatching { cwEnrichmentCache.saveInProgressSnapshot(ipSnap, force = true, profileId = pipelineProfileId) }
                        }
                    }
                }

                // Rich metadata only runs after the final lightweight CW list is visible.
                // If TMDB enrichment is enabled for CW, skip grace period to avoid
                // visible flash of addon data being replaced by TMDB data.
                debug.markPhase("enrichment-grace")
                val tmdbEnrichCw = currentTmdbSettings.enabled && currentTmdbSettings.enrichContinueWatching
                val enrichmentDelayMs = if (tmdbEnrichCw) 0L else remainingContinueWatchingEnrichmentGraceMs()
                debug.recordEnrichmentDelay(enrichmentDelayMs)
                if (enrichmentDelayMs > 0L) {
                    delay(enrichmentDelayMs)
                }

                debug.markPhase("enrich-visible-items")
                val enrichStartMs = SystemClock.elapsedRealtime()
                val changed = enrichVisibleContinueWatchingItems(
                    finalItems = normalItems,
                    debug = debug,
                    pipelineProfileId = pipelineProfileId
                )
                debug.recordEnrichmentComplete(
                    elapsedMs = SystemClock.elapsedRealtime() - enrichStartMs,
                    changed = changed
                )
                debug.markPhase("completed")
                debug.logSummary()
            } catch (cancelled: CancellationException) {
                debug.logSummary(cancelled = true)
                throw cancelled
            }
        }
    }
}

private fun deduplicateInProgress(items: List<WatchProgress>): List<WatchProgress> {
    val (series, nonSeries) = items.partition { isSeriesTypeCW(it.contentType) }
    val latestPerShow = series
        .sortedByDescending { it.lastWatched }
        .distinctBy { it.contentId }
    return (nonSeries + latestPerShow).sortedByDescending { it.lastWatched }
}

// Same rule the player uses to resume, so CW never shows items that would restart from 0
private fun shouldTreatAsInProgressForContinueWatching(progress: WatchProgress): Boolean =
    progress.isInProgress()

internal fun HomeViewModel.shouldUseAsCompletedSeed(progress: WatchProgress): Boolean {
    if (isMalformedNextUpSeedContentId(progress.contentId)) return false
    return watchProgressRepository.shouldUseAsNextUpSeed(progress, System.currentTimeMillis())
}

internal data class CompletedEpisodeSeed(
    val season: Int,
    val episode: Int,
    val completedAt: Long
)

internal fun shouldTreatAsActiveInProgressForNextUpSuppression(
    progress: WatchProgress,
    completedSeeds: List<CompletedEpisodeSeed>,
    nextUpFromFurthestEpisode: Boolean
): Boolean {
    if (!shouldTreatAsInProgressForContinueWatching(progress)) return false
    return !isInProgressSupersededByNewerCompletion(progress, completedSeeds, nextUpFromFurthestEpisode)
}

internal fun isInProgressSupersededByNewerCompletion(
    progress: WatchProgress,
    completedSeeds: List<CompletedEpisodeSeed>,
    nextUpFromFurthestEpisode: Boolean
): Boolean {
    val newerSeeds = completedSeeds.filter { seed -> seed.completedAt > progress.lastWatched }
    if (!nextUpFromFurthestEpisode) return newerSeeds.isNotEmpty()
    val progressSeason = progress.season ?: return false
    val progressEpisode = progress.episode ?: return false
    return newerSeeds.any { seed ->
        seed.season > progressSeason ||
            (seed.season == progressSeason && seed.episode >= progressEpisode)
    }
}

private fun logNextUpDecision(message: String) {
    Unit
}

private fun shouldTraceNextUpSeries(progress: WatchProgress): Boolean = false

private fun WatchProgress.toNextUpTraceString(): String {
    return buildString {
        append(name)
        append("(")
        append(contentId)
        append(") s=")
        append(season)
        append(" e=")
        append(episode)
        append(" src=")
        append(source)
        append(" last=")
        append(lastWatched)
        append(" pct=")
        append(progressPercent)
        append(" videoId=")
        append(videoId)
    }
}

private fun nextUpSeedSourceRank(progress: WatchProgress): Int {
    return when (progress.source) {
        WatchProgress.SOURCE_TRAKT_PLAYBACK -> 0
        WatchProgress.SOURCE_TRAKT_SHOW_PROGRESS -> 0
        WatchProgress.SOURCE_TRAKT_HISTORY -> 1
        WatchProgress.SOURCE_LOCAL -> 2
        else -> 4
    }
}

private fun isMalformedNextUpSeedContentId(contentId: String?): Boolean {
    val trimmed = contentId?.trim().orEmpty()
    if (trimmed.isEmpty()) return true
    return when (trimmed.lowercase(Locale.US)) {
        "tmdb", "imdb", "trakt", "tmdb:", "imdb:", "trakt:" -> true
        else -> false
    }
}

private fun choosePreferredNextUpSeed(items: List<WatchProgress>, nextUpFromFurthestEpisode: Boolean = true): WatchProgress? {
    if (items.isEmpty()) return null
    val bestRank = items.minOf(::nextUpSeedSourceRank)
    return items
        .asSequence()
        .filter { nextUpSeedSourceRank(it) == bestRank }
        .maxWithOrNull(
            if (nextUpFromFurthestEpisode) {
                compareBy<WatchProgress>(
                    { it.season ?: -1 },
                    { it.episode ?: -1 },
                    { it.lastWatched }
                )
            } else {
                compareBy<WatchProgress>(
                    { it.lastWatched },
                    { it.season ?: -1 },
                    { it.episode ?: -1 }
                )
            }
        )
}

private suspend fun HomeViewModel.resolveCurrentEpisodeDescription(
    progress: WatchProgress,
    meta: CwMetaSummary,
    video: CwVideoSummary?,
    debug: CwDebugSession? = null
): String? {
    if (isSeriesTypeCW(progress.contentType)) {
        if (video != null) {
            val season = video.season
            val episode = video.episode
            val episodeOverview = video.overview?.takeIf { it.isNotBlank() }
            if (episodeOverview != null) return episodeOverview
            if (season != null && episode != null && currentTmdbSettings.enabled) {
                val tmdbId = resolveTmdbIdForNextUp(progress, meta, debug)
                if (tmdbId != null) {
                    val tmdbStartedAtMs = SystemClock.elapsedRealtime()
                    val tmdbOverview = runCatching {
                        tmdbMetadataService.fetchEpisodeEnrichment(
                            tmdbId = tmdbId,
                            seasonNumbers = listOf(season),
                            language = currentTmdbSettings.language
                        )[season to episode]?.overview
                    }.getOrNull()
                    debug?.recordTmdbCall(
                        kind = "current-episode-description",
                        elapsedMs = SystemClock.elapsedRealtime() - tmdbStartedAtMs,
                        success = !tmdbOverview.isNullOrBlank()
                    )
                    if (!tmdbOverview.isNullOrBlank()) return tmdbOverview
                }
            }
        }
    }
    return meta.description?.takeIf { it.isNotBlank() }
}

private fun resolveVideoForProgress(progress: WatchProgress, meta: CwMetaSummary): CwVideoSummary? {
    if (!isSeriesTypeCW(progress.contentType)) return null
    val videos = meta.videos.filter { it.season != null && it.episode != null && it.season != 0 }
    if (videos.isEmpty()) return null

    progress.videoId.takeIf { it.isNotBlank() }?.let { videoId ->
        videos.firstOrNull { it.id == videoId }?.let { return it }
    }

    val season = progress.season
    val episode = progress.episode
    if (season != null && episode != null) {
        videos.firstOrNull { it.season == season && it.episode == episode }?.let { return it }

        // Fallback: if not found by season+episode (anime with absolute numbering
        // on Trakt vs multi-season on addon), try global index matching.
        val addonSeasons = videos.mapTo(mutableSetOf()) { it.season }
        if (season == 1 && addonSeasons.size > 1 && episode > 0) {
            val sorted = videos.sortedWith(
                compareBy<CwVideoSummary>({ it.season ?: Int.MAX_VALUE }, { it.episode ?: Int.MAX_VALUE })
            )
            val globalIndex = episode - 1
            if (globalIndex in sorted.indices) {
                return sorted[globalIndex]
            }
        }
    }

    return null
}

private suspend fun HomeViewModel.buildLightweightNextUpItems(
    pipelineProfileId: Int,
    allProgress: List<WatchProgress>,
    nextUpSeeds: List<WatchProgress>,
    inProgressItems: List<ContinueWatchingItem.InProgress>,
    dismissedNextUp: Set<String>,
    showUnairedNextUp: Boolean,
    nextUpFromFurthestEpisode: Boolean = true,
    debug: CwDebugSession? = null,
    onPartialUpdate: suspend (List<ContinueWatchingItem.NextUp>) -> Unit = {}
): List<ContinueWatchingItem.NextUp> = coroutineScope {
    // Move seed filtering/grouping/sorting off the main thread.
    val noNextUpBefore = cwNoNextUpSeeds.value
    val skippedNoNextUpIds = mutableSetOf<String>()
    val dueNoNextUpIds = mutableSetOf<String>()
    val (latestCompletedBySeries, inProgressIds) = withContext(Dispatchers.Default) {
        val nowMs = System.currentTimeMillis()
        val completedSeedsByContent = allProgress
            .asSequence()
            .filter { isSeriesTypeCW(it.contentType) }
            .filter { it.contentId.isNotBlank() }
            .filter { shouldUseAsCompletedSeed(it) }
            .mapNotNull { seed ->
                val season = seed.season ?: return@mapNotNull null
                val episode = seed.episode ?: return@mapNotNull null
                seed.contentId to CompletedEpisodeSeed(
                    season = season,
                    episode = episode,
                    completedAt = seed.lastWatched
                )
            }
            .groupBy(keySelector = { it.first }, valueTransform = { it.second })

        val ipIds = inProgressItems
            .map { it.progress }
            .filter { progress ->
                shouldTreatAsActiveInProgressForNextUpSuppression(
                    progress = progress,
                    completedSeeds = completedSeedsByContent[progress.contentId].orEmpty(),
                    nextUpFromFurthestEpisode = nextUpFromFurthestEpisode
                )
            }
            .map { it.contentId }
            .toSet()

        val seeds = nextUpSeeds
            .filter { progress ->
                isSeriesTypeCW(progress.contentType) &&
                    progress.season != null &&
                    progress.episode != null &&
                    progress.season != 0 &&
                    shouldUseAsCompletedSeed(progress)
            }
            .groupBy { it.contentId }
            .mapNotNull { (_, items) ->
                if (items.any(::shouldTraceNextUpSeries)) {
                    val candidates = items
                        .sortedWith(
                            compareBy<WatchProgress> { nextUpSeedSourceRank(it) }
                                .thenByDescending { it.season ?: -1 }
                                .thenByDescending { it.episode ?: -1 }
                                .thenByDescending { it.lastWatched }
                        )
                        .joinToString(" || ") { it.toNextUpTraceString() }
                    logNextUpDecision("seed-group contentId=${items.first().contentId} candidates=$candidates")
                }
                val chosen = choosePreferredNextUpSeed(items, nextUpFromFurthestEpisode)
                if (chosen != null && shouldTraceNextUpSeries(chosen)) {
                    logNextUpDecision(
                        "seed-picked ${chosen.toNextUpTraceString()} rank=${nextUpSeedSourceRank(chosen)}"
                    )
                }
                chosen
            }
            .filter { it.contentId !in ipIds }
            .filter { progress ->
                nextUpDismissKey(progress.contentId, progress.season, progress.episode) !in dismissedNextUp
            }
            .sortedByDescending { it.lastWatched }
            // Skip seeds validated as "no next-up" ONLY if the seed hasn't changed.
            // The cache key includes season+episode, so a changed seed (user watched
            // a new episode) produces a cache miss and is always processed.
            .filter { progress ->
                val cacheKey = buildNextUpSeedCacheKey(progress, showUnairedNextUp)
                val recheckAt = noNextUpBefore[cacheKey]
                if (recheckAt != null && recheckAt <= nowMs) {
                    dueNoNextUpIds += progress.contentId
                    return@filter true
                }
                val inCache = synchronized(cwNextUpResolutionCache) {
                    cwNextUpResolutionCache.containsKey(cacheKey)
                }
                if (!inCache) {
                    // An earlier launch found no episode after this seed, so it is not looked
                    // up on every launch. The key holds the seed, so watching on is never skipped.
                    if (isNoNextUpStillConfirmed(recheckAt, nowMs)) {
                        skippedNoNextUpIds += progress.contentId
                        return@filter false
                    }
                    return@filter true // cache miss — seed changed or first time
                }
                val cachedValue = synchronized(cwNextUpResolutionCache) {
                    cwNextUpResolutionCache[cacheKey]
                }
                if (cachedValue != null) return@filter true // positive hit — has next-up
                // Negative hit (no next-up) — skip if TTL is fresh
                !fullyWatchedSeriesIds.isSeriesValidationFresh(progress.contentId)
            }
            .take(CW_MAX_NEXT_UP_LOOKUPS)

        seeds to ipIds
    }

    logNextUpDecision(
        "seed candidates=${latestCompletedBySeries.joinToString { "${it.name}(${it.contentId}) s=${it.season} e=${it.episode}" }} " +
            "suppressedInProgress=${inProgressIds.joinToString()}"
    )

    if (latestCompletedBySeries.isEmpty()) {
        return@coroutineScope emptyList()
    }

    val noNextUpAfter = ConcurrentHashMap(noNextUpBefore)
    val lookupSemaphore = Semaphore(CW_MAX_NEXT_UP_CONCURRENCY)
    val mergeMutex = Mutex()
    val nextUpByContent = linkedMapOf<String, ContinueWatchingItem.NextUp>()
    val processedContentIds = Collections.synchronizedSet(mutableSetOf<String>())
    val resolvedSinceLastPublish = java.util.concurrent.atomic.AtomicInteger(0)
    // Batch partial updates: publish every N resolved items instead of after each one.
    val partialPublishBatchSize = (latestCompletedBySeries.size / 3).coerceIn(2, 8)

    val jobs = latestCompletedBySeries.map { progress ->
        launch(Dispatchers.IO) {
            lookupSemaphore.withPermit {
                processedContentIds.add(progress.contentId)
                // Remap seed from Trakt numbering to addon numbering (for anime).
                // Done here (after filters) so only ~5-10 seeds are remapped, not all 189.
                val remappedProgress = watchProgressRepository.prepareNextUpSeed(progress)
                // A release can fall inside the five-minute negative cache lifetime.
                if (progress.contentId in dueNoNextUpIds) {
                    cwNextUpNegativeCacheTimestamps.remove(buildNextUpSeedCacheKey(remappedProgress, showUnairedNextUp))
                }
                val nextUp = buildNextUpItem(
                    progress = remappedProgress,
                    showUnairedNextUp = showUnairedNextUp,
                    pipelineProfileId = pipelineProfileId,
                    debug = debug
                ) ?: run {
                    // If meta was not available (network error, addon timeout),
                    // remove from processedContentIds so this series is NOT
                    // treated as "rejected". The cached CW snapshot will keep
                    // it visible until the next successful meta resolution.
                    val seedMeta = synchronized(cwMetaCache) {
                        cwMetaCache["${progress.contentType}:${progress.contentId}"]
                            ?: cwMetaCache["series:${progress.contentId}"]
                            ?: cwMetaCache["tv:${progress.contentId}"]
                    }
                    val metaResolved = seedMeta != null
                    if (!metaResolved) {
                        processedContentIds.remove(progress.contentId)
                    } else {
                        val nextRelease = seedMeta?.earliestRevalidationMs(showUnairedNextUp = showUnairedNextUp)
                        noNextUpAfter[buildNextUpSeedCacheKey(progress, showUnairedNextUp)] =
                            noNextUpRecheckAt(nextRelease, System.currentTimeMillis())
                    }
                    logNextUpDecision("drop contentId=${progress.contentId} name=${progress.name} reason=buildNextUpItem-null metaResolved=$metaResolved")
                    return@withPermit
                }
                noNextUpAfter.remove(buildNextUpSeedCacheKey(progress, showUnairedNextUp))
                val fullyWatched = fullyWatchedSeriesIds.fullyWatchedSeriesIds.value
                if (progress.contentId in fullyWatched) {
                    // See [fullyWatchedNextUpAction] — never drop when a next episode exists.
                    when (fullyWatchedNextUpAction(nextUp.info.hasAired)) {
                        FullyWatchedNextUpAction.KEEP_AND_CLEAR_BADGE -> {
                            clearStaleFullyWatchedForAiredNextUp(
                                contentId = progress.contentId,
                                nextSeason = nextUp.info.season,
                                nextEpisode = nextUp.info.episode,
                                pipelineProfileId = pipelineProfileId
                            )
                            logNextUpDecision(
                                "keep contentId=${progress.contentId} name=${progress.name} " +
                                    "reason=aired-next-up-cleared-fully-watched-badge " +
                                    "next=${nextUp.info.season}x${nextUp.info.episode}"
                            )
                        }
                        FullyWatchedNextUpAction.KEEP_WITH_BADGE -> {
                            // Unaired countdown / new-season window: badge stays, item stays.
                        }
                    }
                }
                val shouldPublish: Boolean
                val partialItems = mergeMutex.withLock {
                    nextUpByContent[progress.contentId] = nextUp
                    val count = resolvedSinceLastPublish.incrementAndGet()
                    shouldPublish = count >= partialPublishBatchSize
                    if (shouldPublish) resolvedSinceLastPublish.set(0)
                    if (shouldPublish) nextUpByContent.values.toList() else emptyList()
                }
                if (shouldPublish) {
                    onPartialUpdate(partialItems)
                }
            }
        }
    }
    jobs.joinAll()

    // Store which contentIds were evaluated so olderToInclude can skip fully-watched series.
    // Seeds skipped as confirmed without a next episode count as evaluated, so the older series
    // scan does not look them up instead.
    synchronized(cwLastProcessedNextUpContentIds) {
        cwLastProcessedNextUpContentIds.clear()
        cwLastProcessedNextUpContentIds.addAll(processedContentIds)
        cwLastProcessedNextUpContentIds.addAll(skippedNoNextUpIds)
    }
    val persistNowMs = System.currentTimeMillis()
    noNextUpAfter.entries.removeIf { it.value <= persistNowMs }
    if (
        noNextUpAfter != noNextUpBefore &&
        cwNoNextUpSeedsProfileId == pipelineProfileId &&
        profileManager.activeProfileId.value == pipelineProfileId
    ) {
        cwNoNextUpSeeds.value = noNextUpAfter
        // The write outlives cancellation, so it names the profile the seeds were loaded for: a
        // switch while it waits for the cache must not move them into the new profile's file.
        withContext(NonCancellable) {
            runCatching { cwEnrichmentCache.saveNoNextUpSeeds(noNextUpAfter, profileId = pipelineProfileId) }
        }
    }

    nextUpByContent.values.toList()
}

private suspend fun HomeViewModel.enrichVisibleContinueWatchingItems(
    finalItems: List<ContinueWatchingItem>,
    debug: CwDebugSession? = null,
    pipelineProfileId: Int
): Boolean = coroutineScope {
    if (finalItems.isEmpty()) return@coroutineScope false

    val metaCache = cwMetaCache
    val enrichmentSemaphore = Semaphore(CW_MAX_ENRICHMENT_CONCURRENCY)
    val enrichedItems = finalItems
        .mapIndexed { index, item ->
            async(Dispatchers.IO) {
                enrichmentSemaphore.withPermit {
                    index to when (item) {
                        is ContinueWatchingItem.InProgress -> {
                            val overlay = cwEnrichedInProgressOverlay[item.progress.contentId]
                            if (overlay != null &&
                                overlay.progress.videoId == item.progress.videoId &&
                                overlay.progress.season == item.progress.season &&
                                overlay.progress.episode == item.progress.episode
                            ) {
                                overlay.copy(
                                    progress = overlay.progress.copy(
                                        position = item.progress.position,
                                        duration = item.progress.duration,
                                        lastWatched = item.progress.lastWatched,
                                        progressPercent = item.progress.progressPercent
                                    ),
                                    // Served from memory unless the MDBList settings changed since.
                                    mdbListRatings = movieMdbListRatings(item.progress)
                                )
                            } else {
                                enrichInProgressItem(item, metaCache, debug)
                            }
                        }
                        is ContinueWatchingItem.NextUp -> {
                            val overlay = reusableNextUpOverlay(
                                overlay = cwEnrichedNextUpOverlay[item.info.contentId],
                                item = item.info,
                                seededFromDisk = item.info.contentId in cwDiskSeededNextUpOverlayIds
                            )
                            if (overlay != null) {
                                // Recalculate hasAired/isReleaseAlert from current time
                                val freshHasAired = hasEpisodeAired(overlay.released, fallback = overlay.hasAired)
                                if (freshHasAired != overlay.hasAired) {
                                    val releaseTimestamp = parseEpisodeReleaseInstant(overlay.released)?.toEpochMilli()
                                    val nowMs = System.currentTimeMillis()
                                    val sixtyDaysMs = 60L * 24 * 60 * 60 * 1000
                                    val isReleaseAlert = freshHasAired &&
                                        releaseTimestamp != null &&
                                        releaseTimestamp > overlay.lastWatched &&
                                        (nowMs - releaseTimestamp) < sixtyDaysMs
                                    val isNewSeasonRelease = isReleaseAlert &&
                                        overlay.seedSeason != null &&
                                        overlay.season != overlay.seedSeason
                                    val updatedOverlay = overlay.copy(
                                        hasAired = freshHasAired,
                                        airDateLabel = if (freshHasAired) null else overlay.airDateLabel,
                                        sortTimestamp = if (isReleaseAlert && releaseTimestamp != null) releaseTimestamp else overlay.lastWatched,
                                        releaseTimestamp = releaseTimestamp,
                                        isReleaseAlert = isReleaseAlert,
                                        isNewSeasonRelease = isNewSeasonRelease
                                    )
                                    cwEnrichedNextUpOverlay[item.info.contentId] = updatedOverlay
                                    item.copy(info = updatedOverlay)
                                } else {
                                    item.copy(info = overlay)
                                }
                            } else {
                                enrichNextUpItem(item, metaCache, debug).also { enriched ->
                                    // Once enriched in this session the overlay can be reused, like
                                    // one produced by an earlier cycle. Not when the meta is missing
                                    // (the item comes back unchanged), so it is tried again.
                                    if (enriched !== item) {
                                        cwEnrichedNextUpOverlay[enriched.info.contentId] = enriched.info
                                        cwDiskSeededNextUpOverlayIds -= enriched.info.contentId
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        .awaitAll()
        .sortedBy { it.first }
        .map { it.second }

    // Re-sort if any sortTimestamp changed during enrichment (e.g. release alert
    // detected after TMDB provided a more accurate release date).
    val sortChanged = enrichedItems.zip(finalItems).any { (enriched, original) ->
        val enrichedTs = when (enriched) {
            is ContinueWatchingItem.InProgress -> enriched.progress.lastWatched
            is ContinueWatchingItem.NextUp -> enriched.info.sortTimestamp
        }
        val originalTs = when (original) {
            is ContinueWatchingItem.InProgress -> original.progress.lastWatched
            is ContinueWatchingItem.NextUp -> original.info.sortTimestamp
        }
        enrichedTs != originalTs
    }
    val sortedEnrichedItems = if (sortChanged) {
        sortContinueWatchingItems(enrichedItems, continueWatchingSortMode)
    } else {
        enrichedItems
    }

    if (sortedEnrichedItems == finalItems) return@coroutineScope false

    // Save enriched next-up info to in-memory overlay so the next CW cycle's
    // cached/partial/normal emissions use enriched data from the start,
    // preventing title/thumbnail flickering between addon and TMDB values.
    sortedEnrichedItems.forEach { item ->
        when (item) {
            is ContinueWatchingItem.NextUp -> {
                cwEnrichedNextUpOverlay[item.info.contentId] = item.info
                cwDiskSeededNextUpOverlayIds -= item.info.contentId
            }
            is ContinueWatchingItem.InProgress -> {
                cwEnrichedInProgressOverlay[item.progress.contentId] = item
            }
        }
    }

    _uiState.update { state ->
        val mergedEnrichedItems = mergeConcurrentContinueWatchingEnrichment(
            currentItems = state.continueWatchingItems + state.upcomingItems,
            originalItems = finalItems,
            enrichedItems = enrichedItems
        )
        val sortedMergedItems = sortContinueWatchingItems(
            mergedEnrichedItems,
            continueWatchingSortMode
        )
        val (enrichedMain, enrichedUpcoming) = splitUpcomingItems(
            sortedMergedItems,
            continueWatchingSortMode
        )
        if (state.continueWatchingItems == enrichedMain && state.upcomingItems == enrichedUpcoming) {
            state
        } else {
            state.copy(continueWatchingItems = enrichedMain, upcomingItems = enrichedUpcoming)
        }
    }
    persistLocalContinueWatchingMetadata(
        originalItems = finalItems,
        enrichedItems = sortedEnrichedItems,
        pipelineProfileId = pipelineProfileId
    )
    true
}

private val upcomingReleaseComparator = compareBy<ContinueWatchingItem, LocalDate?>(nullsLast()) { item ->
    parseEpisodeReleaseDate((item as? ContinueWatchingItem.NextUp)?.info?.released)
}.thenBy(nullsLast()) { item ->
    parseTimedEpisodeReleaseInstant((item as? ContinueWatchingItem.NextUp)?.info?.released)
}

private fun parseTimedEpisodeReleaseInstant(raw: String?, zoneId: ZoneId = ZoneId.systemDefault()): Instant? {
    val value = raw?.trim() ?: return null
    if (runCatching { DateTimeFormatter.ISO_DATE_TIME.parse(value) }.isFailure) {
        return runCatching { Instant.parse(value) }.getOrNull()
    }
    return parseEpisodeReleaseInstant(value, zoneId)
}

internal fun sortContinueWatchingItems(
    items: List<ContinueWatchingItem>,
    mode: ContinueWatchingSortMode
): List<ContinueWatchingItem> {
    return when (mode) {
        ContinueWatchingSortMode.DEFAULT, ContinueWatchingSortMode.SPLIT_UPCOMING -> items.sortedByDescending { item ->
            when (item) {
                is ContinueWatchingItem.InProgress -> item.progress.lastWatched
                is ContinueWatchingItem.NextUp -> item.info.sortTimestamp
            }
        }

        ContinueWatchingSortMode.STREAMING_STYLE -> {
            val (released, unreleased) = items.partition { item ->
                when (item) {
                    is ContinueWatchingItem.InProgress -> true // in-progress is always released
                    is ContinueWatchingItem.NextUp -> item.info.hasAired
                }
            }

            val sortedReleased = released.sortedByDescending { item ->
                when (item) {
                    is ContinueWatchingItem.InProgress -> item.progress.lastWatched
                    is ContinueWatchingItem.NextUp -> if (item.info.isReleaseAlert) item.info.sortTimestamp else item.info.lastWatched
                }
            }

            val sortedUnreleased = unreleased.sortedWith(upcomingReleaseComparator)

            sortedReleased + sortedUnreleased
        }
    }
}

internal fun mergeContinueWatchingItems(
    inProgressItems: List<ContinueWatchingItem.InProgress>,
    nextUpItems: List<ContinueWatchingItem.NextUp>,
    mode: ContinueWatchingSortMode = ContinueWatchingSortMode.DEFAULT,
    nextUpFromFurthestEpisode: Boolean = true
): List<ContinueWatchingItem> {
    val completedSeedsByContent = nextUpItems
        .mapNotNull { item ->
            val seedSeason = item.info.seedSeason ?: return@mapNotNull null
            val seedEpisode = item.info.seedEpisode ?: return@mapNotNull null
            item.info.contentId to CompletedEpisodeSeed(
                season = seedSeason,
                episode = seedEpisode,
                completedAt = item.info.lastWatched
            )
        }
        .groupBy(keySelector = { it.first }, valueTransform = { it.second })
    val activeInProgressItems = inProgressItems.filter { item ->
        val progress = item.progress
        !isSeriesTypeCW(progress.contentType) ||
            shouldTreatAsActiveInProgressForNextUpSuppression(
                progress = progress,
                completedSeeds = completedSeedsByContent[progress.contentId].orEmpty(),
                nextUpFromFurthestEpisode = nextUpFromFurthestEpisode
            )
    }
    val allInProgressIds = activeInProgressItems
        .asSequence()
        .map { it.progress }
        .filter { isSeriesTypeCW(it.contentType) }
        .map { it.contentId }
        .filter { it.isNotBlank() }
        .toSet()

    val filteredNextUpItems = nextUpItems.filter { item ->
        item.info.contentId !in allInProgressIds
    }

    val combined = activeInProgressItems + filteredNextUpItems

    val seen = mutableSetOf<String>()
    val deduplicated = combined.filter { item ->
        val contentId = when (item) {
            is ContinueWatchingItem.InProgress -> item.progress.contentId
            is ContinueWatchingItem.NextUp -> item.info.contentId
        }
        contentId.isBlank() || seen.add(contentId)
    }

    return sortContinueWatchingItems(deduplicated, mode)
}

/**
 * Splits items into (mainRow, upcomingRow) for [ContinueWatchingSortMode.SPLIT_UPCOMING].
 * Upcoming items are unaired NextUp episodes; everything else stays in the main row.
 * For other modes, all items go into mainRow and upcomingRow is empty.
 */
internal fun splitUpcomingItems(
    items: List<ContinueWatchingItem>,
    mode: ContinueWatchingSortMode
): Pair<List<ContinueWatchingItem>, List<ContinueWatchingItem>> {
    if (mode != ContinueWatchingSortMode.SPLIT_UPCOMING) {
        return items to emptyList()
    }
    val (upcoming, main) = items.partition { item ->
        item is ContinueWatchingItem.NextUp && !item.info.hasAired
    }
    val sortedUpcoming = upcoming.sortedWith(upcomingReleaseComparator)
    return main to sortedUpcoming
}

private suspend fun HomeViewModel.buildNextUpItem(
    progress: WatchProgress,
    showUnairedNextUp: Boolean,
    pipelineProfileId: Int,
    debug: CwDebugSession? = null
): ContinueWatchingItem.NextUp? {
    debug?.recordNextUpAttempt(progress)
    if (shouldTraceNextUpSeries(progress)) {
        logNextUpDecision(
            "build-start ${progress.toNextUpTraceString()} showUnaired=$showUnairedNextUp"
        )
    }
    val nextUp = findNextUpEpisodeFromMetaSeed(
        progress = progress,
        showUnairedNextUp = showUnairedNextUp,
        debug = debug
    ) ?: run {
        // Populate badge episode cache from meta that was already resolved by
        // findNextUpEpisodeFromMetaSeed — avoids duplicate meta fetch in badge pipeline.
        val cachedMeta = synchronized(cwMetaCache) {
            cwMetaCache["${progress.contentType}:${progress.contentId}"]
                ?: cwMetaCache["series:${progress.contentId}"]
                ?: cwMetaCache["tv:${progress.contentId}"]
        }
        if (cachedMeta != null) {
            val episodes = cachedMeta.watchableEpisodes()
                .mapNotNull { v -> v.season?.let { s -> v.episode?.let { e -> s to e } } }
                .toSet()
            val cacheKey = "series:${progress.contentId}"
            synchronized(cwBadgeEpisodeCache) {
                if (!cwBadgeEpisodeCache.containsKey(cacheKey)) {
                    cwBadgeEpisodeCache[cacheKey] = episodes
                }
            }
            cachedMeta.earliestRevalidationMs()?.let { ms ->
                cwBadgeNextSeasonMs[progress.contentId] = ms
            }
        }
        // Only mark as fully watched if meta was actually resolved (i.e. we
        // confirmed there is no next episode). When meta is unavailable
        // (network error, addon timeout) we must NOT treat the series as
        // fully watched — that would incorrectly remove it from Continue
        // Watching. The cached CW snapshot will keep it visible until the
        // next successful meta resolution.
        if (cachedMeta != null) {
            val nextContentMs = cwBadgeNextSeasonMs[progress.contentId]
            val deadline = nextContentMs
                ?: (System.currentTimeMillis() + 7L * 24 * 60 * 60 * 1000)
            fullyWatchedSeriesIds.updateIdsWithValidation(
                validatedIds = setOf(progress.contentId),
                profileId = pipelineProfileId,
                revalidateAt = mapOf(progress.contentId to deadline),
                forceValidation = true
            ) { ids -> ids }
        }
        return null
    }
    val seedMeta = resolveMetaForProgress(progress, cwMetaCache, debug)

    val name = progress.name.trim().takeIf { it.isNotEmpty() }
        ?: seedMeta?.name
        ?: progress.contentId
    val releaseState = resolveNextUpReleaseState(
        seedProgress = progress,
        nextSeason = nextUp.season,
        nextReleased = nextUp.released,
        hasAired = nextUp.hasAired
    )
    val nextUpVideo = seedMeta?.videos?.firstOrNull {
        it.season == nextUp.season && it.episode == nextUp.episode
    }
    val info = NextUpInfo(
        contentId = progress.contentId,
        contentType = progress.contentType,
        name = name,
        poster = progress.poster.normalizeImageUrl() ?: seedMeta?.poster.normalizeImageUrl(),
        backdrop = progress.backdrop.normalizeImageUrl() ?: seedMeta?.backdropUrl.normalizeImageUrl(),
        logo = progress.logo.normalizeImageUrl() ?: seedMeta?.logo.normalizeImageUrl(),
        videoId = nextUp.videoId,
        season = nextUp.season,
        episode = nextUp.episode,
        episodeTitle = nextUp.episodeTitle ?: nextUpVideo?.title,
        episodeDescription = nextUpVideo?.overview,
        thumbnail = nextUpVideo?.thumbnail.normalizeImageUrl(),
        released = nextUp.released,
        hasAired = nextUp.hasAired,
        airDateLabel = nextUp.airDateLabel,
        lastWatched = nextUp.lastWatched,
        imdbRating = null,
        genres = emptyList(),
        releaseInfo = null,
        sortTimestamp = releaseState.sortTimestamp,
        releaseTimestamp = releaseState.releaseTimestamp,
        isReleaseAlert = releaseState.isReleaseAlert,
        isNewSeasonRelease = releaseState.isNewSeasonRelease,
        seedSeason = progress.season,
        seedEpisode = progress.episode,
        contentLanguage = normalizeLanguageCode(seedMeta?.language) ?: countryToLanguageCode(seedMeta?.country)
    )
    logNextUpDecision(
        "built contentId=${progress.contentId} name=${progress.name} next=${nextUp.season}x${nextUp.episode} " +
            "videoId=${nextUp.videoId} lastWatched=${nextUp.lastWatched}"
    )
    return ContinueWatchingItem.NextUp(info)
}

/**
 * MDBList ratings for the hero of a movie in Continue Watching. Null for series: their hero is about
 * one episode, so it shows the episode rating instead of the ratings of the whole show.
 */
private suspend fun HomeViewModel.movieMdbListRatings(progress: WatchProgress): MDBListRatings? {
    if (!isContinueWatchingMovie(progress)) return null
    // Read from the store: at startup the first cards can be enriched before the settings are observed.
    val settings = mdbListSettingsDataStore.settings.firstOrNull() ?: return null
    if (!settings.showOnHero || !mdbListRepository.isAvailable(settings)) return null
    return try {
        mdbListRepository.getRatingsForItem(progress.contentId, progress.contentType)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

/** Applies changed MDBList settings to the movies already shown in Continue Watching. */
internal suspend fun HomeViewModel.refreshContinueWatchingMovieRatings() {
    val movies = _uiState.value.continueWatchingItems
        .filterIsInstance<ContinueWatchingItem.InProgress>()
        .map { it.progress }
        .filter(::isContinueWatchingMovie)
    if (movies.isEmpty()) return
    val ratingsById = withContext(Dispatchers.IO) {
        movies.map { progress -> async { progress.contentId to movieMdbListRatings(progress) } }.awaitAll().toMap()
    }
    ratingsById.forEach { (contentId, ratings) ->
        cwEnrichedInProgressOverlay.computeIfPresent(contentId) { _, overlay -> overlay.copy(mdbListRatings = ratings) }
    }
    _uiState.update { state ->
        val updated = state.continueWatchingItems.map { item ->
            if (item is ContinueWatchingItem.InProgress && item.progress.contentId in ratingsById) {
                item.copy(mdbListRatings = ratingsById[item.progress.contentId])
            } else {
                item
            }
        }
        if (updated == state.continueWatchingItems) state else state.copy(continueWatchingItems = updated)
    }
}

/** Anime and other types can carry episodes too, so a movie is what has neither a series type nor an episode. */
private fun isContinueWatchingMovie(progress: WatchProgress): Boolean =
    !isSeriesTypeCW(progress.contentType) && progress.season == null && progress.episode == null

internal suspend fun HomeViewModel.enrichInProgressItem(
    item: ContinueWatchingItem.InProgress,
    metaCache: MutableMap<String, CwMetaSummary?>,
    debug: CwDebugSession? = null
): ContinueWatchingItem.InProgress = coroutineScope {
    val shouldEnrichTmdb = currentTmdbSettings.enabled && currentTmdbSettings.enrichContinueWatching

    // Start TMDB ID resolve early (cache hit = instant, cache miss = network)
    val tmdbIdDeferred = if (shouldEnrichTmdb) {
        async(Dispatchers.IO) {
            val cacheKey = "${item.progress.contentType}:${item.progress.contentId}"
            synchronized(cwTmdbIdCache) { cwTmdbIdCache[cacheKey] }
                ?: runCatching { tmdbService.ensureTmdbId(item.progress.contentId, item.progress.contentType) }.getOrNull()
        }
    } else null

    val meta = resolveMetaForProgress(item.progress, metaCache, debug)
    if (meta == null) {
        return@coroutineScope item
    }
    val isMovie = isContinueWatchingMovie(item.progress)
    val mdbListRatingsDeferred = async(Dispatchers.IO) { movieMdbListRatings(item.progress) }
    val video = resolveVideoForProgress(item.progress, meta)
    val genres = meta.genres.take(3)
    val releaseInfo = meta.releaseInfo?.takeIf { it.isNotBlank() }
    val tmdbData = if (shouldEnrichTmdb) {
        // Use early-resolved TMDB ID if available, otherwise fall back to full resolve
        val earlyTmdbId = tmdbIdDeferred?.await()
        if (earlyTmdbId != null) {
            // Cache the early result
            val cacheKey = "${item.progress.contentType}:${item.progress.contentId}"
            synchronized(cwTmdbIdCache) { cwTmdbIdCache[cacheKey] = earlyTmdbId }
        }
        resolveContinueWatchingTmdbData(
            progress = item.progress,
            meta = meta,
            season = item.progress.season ?: 1,
            episode = item.progress.episode ?: 1,
            debug = debug
        )
    } else null
    val imdbRating = tmdbData?.rating?.toFloat() ?: meta.imdbRating

    // Fetch episode rating: external wins over addon (same as detail screen).
    val episodeRating = if (isSeriesTypeCW(item.progress.contentType) &&
        item.progress.season != null && item.progress.episode != null
    ) {
        val addonRating = resolveVideoForProgress(item.progress, meta)?.rating?.toFloat()
        val externalRating = run {
            val imdbId = extractImdbIdFromContentId(item.progress.contentId)
            val tmdbIdStr = runCatching { tmdbService.ensureTmdbId(item.progress.contentId, item.progress.contentType) }.getOrNull()
            val tmdbIdInt = tmdbIdStr?.toIntOrNull()
            if (imdbId != null || tmdbIdInt != null) {
                runCatching {
                    imdbEpisodeRatingsRepository.getEpisodeRatings(imdbId, tmdbIdInt, meta.videos.map { AddonEpisodeAirDate(it.season, it.episode, it.released) })
                }.getOrNull()?.get(item.progress.season!! to item.progress.episode!!)?.toFloat()
            } else null
        }
        externalRating ?: addonRating
    } else null

    val settings = currentTmdbSettings
    item.copy(
        progress = item.progress.copy(
            videoId = if (item.progress.source != WatchProgress.SOURCE_LOCAL && video != null) {
                video.id.takeIf { it.isNotBlank() } ?: item.progress.videoId
            } else {
                item.progress.videoId
            },
            name = if (settings.useBasicInfo) tmdbData?.name ?: meta.name else meta.name,
            poster = item.progress.poster ?: meta.poster.normalizeImageUrl() ?: if (settings.useArtwork) tmdbData?.poster.normalizeImageUrl() else null,
            backdrop = if (settings.useArtwork) tmdbData?.backdrop.normalizeImageUrl() ?: meta.backdropUrl.normalizeImageUrl() ?: item.progress.backdrop else meta.backdropUrl.normalizeImageUrl() ?: item.progress.backdrop,
            logo = if (settings.useArtwork) tmdbData?.logo.normalizeImageUrl() ?: meta.logo.normalizeImageUrl() ?: item.progress.logo else meta.logo.normalizeImageUrl() ?: item.progress.logo,
            episodeTitle = if (settings.useEpisodes) tmdbData?.episodeTitle
                ?: video?.title?.takeIf { it.isNotBlank() }
                ?: item.progress.episodeTitle
            else video?.title?.takeIf { it.isNotBlank() } ?: item.progress.episodeTitle
        ),
        episodeDescription = if (settings.useEpisodes) tmdbData?.overview
            ?: video?.overview?.takeIf { it.isNotBlank() }
            ?: meta.description?.takeIf { it.isNotBlank() }
            ?: item.episodeDescription
        else video?.overview?.takeIf { it.isNotBlank() }
            ?: meta.description?.takeIf { it.isNotBlank() }
            ?: item.episodeDescription,
        episodeThumbnail = if (settings.useEpisodes) tmdbData?.thumbnail ?: video?.thumbnail.normalizeImageUrl() ?: item.episodeThumbnail else video?.thumbnail.normalizeImageUrl() ?: item.episodeThumbnail,
        episodeImdbRating = if (isSeriesTypeCW(item.progress.contentType)) episodeRating else if (settings.useBasicInfo) imdbRating else meta.imdbRating,
        genres = genres,
        releaseInfo = releaseInfo,
        contentLanguage = tmdbData?.contentLanguage
            ?: normalizeLanguageCode(meta.language)
            ?: countryToLanguageCode(meta.country)
            ?: item.contentLanguage,
        mdbListRatings = mdbListRatingsDeferred.await(),
        runtime = if (isMovie) {
            tmdbData?.runtimeMinutes?.takeIf { settings.useDetails && it > 0 }?.toString() ?: meta.runtime
        } else null,
        released = meta.released.takeIf { isMovie },
        ageRating = if (isMovie) tmdbData?.ageRating?.takeIf { settings.useDetails } ?: meta.ageRating else null
    )
}

internal suspend fun HomeViewModel.enrichPremiereNextUpItem(
    item: ContinueWatchingItem.NextUp,
    selectVideo: (CwMetaSummary) -> CwVideoSummary?
): ContinueWatchingItem.NextUp = enrichNextUpItem(item, cwMetaCache, selectVideo = selectVideo)

private suspend fun HomeViewModel.enrichNextUpItem(
    item: ContinueWatchingItem.NextUp,
    metaCache: MutableMap<String, CwMetaSummary?>,
    debug: CwDebugSession? = null,
    selectVideo: ((CwMetaSummary) -> CwVideoSummary?)? = null
): ContinueWatchingItem.NextUp = coroutineScope {
    val progressSeed = item.info.toProgressSeed()
    val shouldEnrichTmdb = currentTmdbSettings.enabled && currentTmdbSettings.enrichContinueWatching

    // Start TMDB ID resolve early (cache hit = instant, cache miss = network)
    val tmdbIdDeferred = if (shouldEnrichTmdb) {
        async(Dispatchers.IO) {
            val cacheKey = "${progressSeed.contentType}:${progressSeed.contentId}"
            synchronized(cwTmdbIdCache) { cwTmdbIdCache[cacheKey] }
                ?: runCatching { tmdbService.ensureTmdbId(progressSeed.contentId, progressSeed.contentType) }.getOrNull()
        }
    } else null

    val meta = resolveMetaForProgress(progressSeed, metaCache, debug) ?: return@coroutineScope item
    // Enrich the selected episode. Selecting again with unaired episodes enabled can undo the filter.
    val video = selectVideo?.invoke(meta) ?: meta.videos.firstOrNull {
        it.season == item.info.season && it.episode == item.info.episode
    }

    val tmdbData = if (shouldEnrichTmdb) {
        val earlyTmdbId = tmdbIdDeferred?.await()
        if (earlyTmdbId != null) {
            val cacheKey = "${progressSeed.contentType}:${progressSeed.contentId}"
            synchronized(cwTmdbIdCache) { cwTmdbIdCache[cacheKey] = earlyTmdbId }
        }
        resolveContinueWatchingTmdbData(
            progress = progressSeed,
            meta = meta,
            season = video?.season ?: item.info.season,
            episode = video?.episode ?: item.info.episode,
            debug = debug
        )
    } else {
        null
    }
    val released = selectEpisodeReleaseValue(
        addonReleased = video?.released ?: item.info.released,
        tmdbAirDate = tmdbData?.airDate,
        useTmdbReleaseDates = false
    )
    val releaseDate = parseEpisodeReleaseDate(released)
    val todayLocal = LocalDate.now(ZoneId.systemDefault())
    val hasAired = hasEpisodeAired(released, fallback = item.info.hasAired)
    val releaseState = resolveNextUpReleaseState(
        seedProgress = progressSeed,
        nextSeason = video?.season ?: item.info.season,
        nextReleased = released,
        hasAired = hasAired
    )

    // Fetch episode rating: external wins over addon (same as detail screen).
    val episodeRating = run {
        val s = video?.season ?: item.info.season
        val e = video?.episode ?: item.info.episode
        val addonRating = video?.rating?.toFloat()
        val externalRating = run {
            val imdbId = extractImdbIdFromContentId(item.info.contentId)
            val tmdbIdStr = runCatching { tmdbService.ensureTmdbId(item.info.contentId, item.info.contentType) }.getOrNull()
            val tmdbIdInt = tmdbIdStr?.toIntOrNull()
            if (imdbId != null || tmdbIdInt != null) {
                runCatching {
                    imdbEpisodeRatingsRepository.getEpisodeRatings(imdbId, tmdbIdInt, meta.videos.map { AddonEpisodeAirDate(it.season, it.episode, it.released) })
                }.getOrNull()?.get(s to e)?.toFloat()
            } else null
        }
        externalRating ?: addonRating
    }

    val settings = currentTmdbSettings
    val enrichedInfo = item.info.copy(
        name = if (settings.useBasicInfo) tmdbData?.name ?: meta.name else meta.name,
        poster = item.info.poster ?: meta.poster.normalizeImageUrl() ?: if (settings.useArtwork) tmdbData?.poster else null,
        backdrop = if (settings.useArtwork) tmdbData?.backdrop ?: meta.backdropUrl.normalizeImageUrl() ?: item.info.backdrop else meta.backdropUrl.normalizeImageUrl() ?: item.info.backdrop,
        logo = if (settings.useArtwork) tmdbData?.logo ?: meta.logo.normalizeImageUrl() ?: item.info.logo else meta.logo.normalizeImageUrl() ?: item.info.logo,
        season = video?.season ?: item.info.season,
        episode = video?.episode ?: item.info.episode,
        videoId = video?.id?.takeIf { it.isNotBlank() } ?: item.info.videoId,
        episodeTitle = if (settings.useEpisodes) tmdbData?.episodeTitle
            ?: video?.title?.takeIf { it.isNotBlank() }
            ?: item.info.episodeTitle
        else video?.title?.takeIf { it.isNotBlank() } ?: item.info.episodeTitle,
        episodeDescription = if (settings.useEpisodes) tmdbData?.overview
            ?: video?.overview?.takeIf { it.isNotBlank() }
            ?: item.info.episodeDescription
        else video?.overview?.takeIf { it.isNotBlank() } ?: item.info.episodeDescription,
        thumbnail = if (settings.useEpisodes) tmdbData?.thumbnail ?: video?.thumbnail.normalizeImageUrl() ?: item.info.thumbnail else video?.thumbnail.normalizeImageUrl() ?: item.info.thumbnail,
        released = released,
        hasAired = hasAired,
        airDateLabel = if (hasAired || releaseDate == null) null else formatEpisodeAirDateLabel(releaseDate),
        genres = meta.genres.take(3).ifEmpty { item.info.genres },
        releaseInfo = meta.releaseInfo?.takeIf { it.isNotBlank() } ?: item.info.releaseInfo,
        sortTimestamp = releaseState.sortTimestamp,
        releaseTimestamp = releaseState.releaseTimestamp,
        isReleaseAlert = releaseState.isReleaseAlert,
        isNewSeasonRelease = releaseState.isNewSeasonRelease,
        contentLanguage = tmdbData?.contentLanguage
            ?: normalizeLanguageCode(meta.language)
            ?: countryToLanguageCode(meta.country)
            ?: item.info.contentLanguage,
        imdbRating = episodeRating
    )
    if (shouldTraceNextUpSeries(progressSeed)) {
        logNextUpDecision(
            "enrich-result contentId=${item.info.contentId} seed=${item.info.seedSeason}x${item.info.seedEpisode} " +
                "initial=${item.info.season}x${item.info.episode} final=${enrichedInfo.season}x${enrichedInfo.episode} " +
                "released=${enrichedInfo.released} hasAired=${enrichedInfo.hasAired} title=${enrichedInfo.episodeTitle}"
        )
    }
    item.copy(info = enrichedInfo)
}

private suspend fun HomeViewModel.findNextUpEpisodeFromMetaSeed(
    progress: WatchProgress,
    showUnairedNextUp: Boolean,
    debug: CwDebugSession? = null
): NextUpResolution? {
    val startedAtMs = SystemClock.elapsedRealtime()
    val cacheKey = buildNextUpSeedCacheKey(progress, showUnairedNextUp)
    synchronized(cwNextUpResolutionCache) {
        if (cwNextUpResolutionCache.containsKey(cacheKey)) {
            val cached = cwNextUpResolutionCache[cacheKey]
            if (cached != null) {
                debug?.recordNextUpCacheHit(
                    progress = progress,
                    resolved = true,
                    showUnairedNextUp = showUnairedNextUp
                )
                // Recompute hasAired from the release date so a resolution cached
                // while the episode was still unaired does not stay stuck as
                // "unaired" after the episode drops (same-session / same-day).
                val freshHasAired = hasEpisodeAired(cached.released, fallback = cached.hasAired)
                if (freshHasAired == cached.hasAired) return cached
                val refreshed = cached.copy(
                    hasAired = freshHasAired,
                    airDateLabel = if (freshHasAired) {
                        null
                    } else {
                        cached.airDateLabel
                            ?: cached.released?.let(::parseEpisodeReleaseDate)?.let(::formatEpisodeAirDateLabel)
                    }
                )
                cwNextUpResolutionCache[cacheKey] = refreshed
                return refreshed
            }
            // Negative cache entry — check TTL
            val negativeCachedAt = cwNextUpNegativeCacheTimestamps[cacheKey]
            if (negativeCachedAt != null &&
                SystemClock.elapsedRealtime() - negativeCachedAt < CW_META_NEGATIVE_CACHE_TTL_MS
            ) {
                debug?.recordNextUpCacheHit(
                    progress = progress,
                    resolved = false,
                    showUnairedNextUp = showUnairedNextUp
                )
                return null
            }
            // TTL expired — retry
            cwNextUpResolutionCache.remove(cacheKey)
            cwNextUpNegativeCacheTimestamps.remove(cacheKey)
        }
    }
    val contentId = progress.contentId
    val season = progress.season
    val episode = progress.episode
    if (season == null || episode == null || season == 0) {
        debug?.recordNextUpResult(
            progress = progress,
            reason = "missing-seed-season-episode",
            elapsedMs = SystemClock.elapsedRealtime() - startedAtMs,
            resolved = false
        )
        logNextUpDecision(
            "drop contentId=$contentId name=${progress.name} reason=missing-seed-season-episode " +
                "seed=${progress.season}x${progress.episode}"
        )
        synchronized(cwNextUpResolutionCache) {
            cwNextUpResolutionCache[cacheKey] = null
            cwNextUpNegativeCacheTimestamps[cacheKey] = SystemClock.elapsedRealtime()
        }
        return null
    }

    val meta = resolveMetaForProgress(progress, cwMetaCache, debug) ?: run {
        debug?.recordNextUpResult(
            progress = progress,
            reason = "no-meta-for-seed",
            elapsedMs = SystemClock.elapsedRealtime() - startedAtMs,
            resolved = false
        )
        logNextUpDecision("drop contentId=$contentId name=${progress.name} reason=no-meta-for-seed")
        synchronized(cwNextUpResolutionCache) {
            cwNextUpResolutionCache[cacheKey] = null
            cwNextUpNegativeCacheTimestamps[cacheKey] = SystemClock.elapsedRealtime()
        }
        return null
    }
    val nextVideo = resolveNextUpVideoFromMeta(progress, meta, showUnairedNextUp)
    if (nextVideo == null) {
        debug?.recordNextUpResult(
            progress = progress,
            reason = "no-next-video-after-seed",
            elapsedMs = SystemClock.elapsedRealtime() - startedAtMs,
            resolved = false
        )
        synchronized(cwNextUpResolutionCache) {
            cwNextUpResolutionCache[cacheKey] = null
            cwNextUpNegativeCacheTimestamps[cacheKey] = SystemClock.elapsedRealtime()
        }
        return null
    }
    if (shouldTraceNextUpSeries(progress)) {
        logNextUpDecision(
            "next-video contentId=$contentId name=${progress.name} seed=${season}x${episode} src=${progress.source} " +
                "showUnaired=$showUnairedNextUp next=${nextVideo.season}x${nextVideo.episode} released=${nextVideo.released} title=${nextVideo.title}"
        )
    }

    val nextSeason = nextVideo.season ?: return null
    val nextEpisode = nextVideo.episode ?: return null
    val rawReleased = nextVideo.released?.trim()?.takeIf { it.isNotBlank() }
    val computedHasAired = hasEpisodeAired(rawReleased, fallback = true)
    val resolution = NextUpResolution(
        season = nextSeason,
        episode = nextEpisode,
        videoId = nextVideo.id.takeIf { it.isNotBlank() }
            ?: buildLightweightEpisodeVideoId(
                contentId,
                nextSeason,
                nextEpisode
            ),
        episodeTitle = nextVideo.title?.takeIf { it.isNotBlank() },
        released = rawReleased,
        hasAired = computedHasAired,
        airDateLabel = rawReleased?.let(::parseEpisodeReleaseDate)?.let { releaseDate ->
            if (computedHasAired) null
            else formatEpisodeAirDateLabel(releaseDate)
        },
        lastWatched = progress.lastWatched
    )
    debug?.recordNextUpResult(
        progress = progress,
        reason = "resolved",
        elapsedMs = SystemClock.elapsedRealtime() - startedAtMs,
        resolved = true
    )
    synchronized(cwNextUpResolutionCache) {
        cwNextUpResolutionCache[cacheKey] = resolution
    }
    return resolution
}

// Shared with the detail screen run offer, so both read the same window.
internal const val CW_NEXT_UP_NEW_SEASON_UNAIRED_WINDOW_DAYS = 7

internal fun isNextUpEpisodeUnaired(released: String?, clock: Clock): Boolean {
    val releaseDate = parseEpisodeReleaseLocalDate(released, clock.zone) ?: return true
    val today = LocalDate.now(clock)
    if (releaseDate != today) return releaseDate.isAfter(today)

    // A plain date is eligible all day. A timestamp must reach its actual airtime.
    return parseTimedEpisodeReleaseInstant(released, clock.zone)?.isAfter(clock.instant()) == true
}

internal fun resolveNextUpVideoFromMeta(
    progress: WatchProgress,
    meta: CwMetaSummary,
    showUnairedNextUp: Boolean,
    clock: Clock = Clock.systemDefaultZone()
): CwVideoSummary? {
    val episodes = meta.videos
        .filter { video ->
            val season = video.season
            val episode = video.episode
            season != null && episode != null && season != 0
        }
        .sortedWith(compareBy<CwVideoSummary>({ it.season ?: Int.MAX_VALUE }, { it.episode ?: Int.MAX_VALUE }))

    if (episodes.isEmpty()) return null

    val seedSeason = progress.season
    val seedEpisode = progress.episode
    if (seedSeason == null || seedEpisode == null) return null

    var watchedIndex = episodes.indexOfFirst { it.season == seedSeason && it.episode == seedEpisode }

    // Fallback: if the seed wasn't found by season+episode
    if (watchedIndex < 0) {
        val videoId = progress.videoId.takeIf { it.isNotBlank() }
        if (videoId != null) {
            watchedIndex = episodes.indexOfFirst { it.id == videoId }
        }
        if (watchedIndex < 0) {
            // Index-based fallback: treat the seed as the Nth episode overall
            val addonSeasons = episodes.mapTo(mutableSetOf()) { it.season }
            if (seedSeason == 1 && addonSeasons.size > 1 && seedEpisode > 0) {
                val globalIndex = seedEpisode - 1 // 0-based
                if (globalIndex in episodes.indices) {
                    watchedIndex = globalIndex
                    logNextUpDecision(
                        "remap-index contentId=${progress.contentId} seed=${seedSeason}x${seedEpisode} " +
                            "-> ${episodes[globalIndex].season}x${episodes[globalIndex].episode} (index=$globalIndex)"
                    )
                }
            }
        }
    }

    if (watchedIndex < 0) {
        logNextUpDecision(
            "drop contentId=${progress.contentId} name=${progress.name} reason=seed-not-found-in-meta seed=${seedSeason}x${seedEpisode}"
        )
        return null
    }

    val watchedEpisodeSeason = episodes[watchedIndex].season
    val nextVideo = episodes.drop(watchedIndex + 1).firstOrNull { video ->
        if (video.season in progress.excludedNextUpSeasons) return@firstOrNull false
        if (!showUnairedNextUp) return@firstOrNull !isNextUpEpisodeUnaired(video.released, clock)

        val releaseDate = parseEpisodeReleaseLocalDate(video.released, clock.zone)
        if (video.season == watchedEpisodeSeason) {
            return@firstOrNull releaseDate != null || video.available != false
        }
        // A season premiere needs a known date within the seven-day preview window.
        releaseDate != null &&
            ChronoUnit.DAYS.between(LocalDate.now(clock), releaseDate) <= CW_NEXT_UP_NEW_SEASON_UNAIRED_WINDOW_DAYS
    }

    if (nextVideo == null) {
        logNextUpDecision(
            "drop contentId=${progress.contentId} name=${progress.name} reason=no-next-video-after-seed seed=${seedSeason}x${seedEpisode} showUnaired=$showUnairedNextUp"
        )
        return null
    }

    return nextVideo
}

private const val CW_META_NEGATIVE_CACHE_TTL_MS = 5 * 60_000L

internal suspend fun HomeViewModel.resolveCwMeta(progress: WatchProgress) =
    resolveMetaForProgress(progress, cwMetaCache)

private suspend fun HomeViewModel.resolveMetaForProgress(
    progress: WatchProgress,
    metaCache: MutableMap<String, CwMetaSummary?>,
    debug: CwDebugSession? = null
): CwMetaSummary? {
    val startedAtMs = SystemClock.elapsedRealtime()
    val cacheKey = "${progress.contentType}:${progress.contentId}"
    synchronized(metaCache) {
        if (metaCache.containsKey(cacheKey)) {
            val cached = metaCache[cacheKey]
            if (cached != null) {
                debug?.recordMetaCacheHit(progress)
                return cached
            }
            val negativeCachedAt = cwMetaNegativeCacheTimestamps[cacheKey]
            if (negativeCachedAt != null &&
                SystemClock.elapsedRealtime() - negativeCachedAt < CW_META_NEGATIVE_CACHE_TTL_MS
            ) {
                debug?.recordMetaCacheHit(progress)
                return null
            }
            metaCache.remove(cacheKey)
            cwMetaNegativeCacheTimestamps.remove(cacheKey)
        }
    }

    val idCandidates = buildList {
        add(progress.contentId)
        if (progress.contentId.startsWith("tmdb:")) add(progress.contentId.substringAfter(':'))
    }.distinct()

    val typeCandidates = listOf(progress.contentType, "series", "tv").distinct()
    val useAllAddons = externalMetaPrefetchEnabled
    val resolved = run {
        var summary: CwMetaSummary? = null
        var attempts = 0
        for (type in typeCandidates) {
            for (candidateId in idCandidates) {
                attempts += 1
                val attemptStartedAtMs = SystemClock.elapsedRealtime()
                val result = withTimeoutOrNull(6_000L) {
                    if (useAllAddons) {
                        metaRepository.getMetaFromAllAddons(
                            type = type,
                            id = candidateId
                        ).first { it !is NetworkResult.Loading }
                    } else {
                        metaRepository.getMetaFromPrimaryAddon(
                            type = type,
                            id = candidateId
                        ).first { it !is NetworkResult.Loading }
                    }
                }
                val attemptElapsedMs = SystemClock.elapsedRealtime() - attemptStartedAtMs
                if (result == null) {
                    debug?.recordMetaTimeout()
                    debug?.recordMetaAttempt(
                        progress = progress,
                        type = type,
                        candidateId = candidateId,
                        elapsedMs = attemptElapsedMs,
                        outcome = "timeout"
                    )
                    continue
                }
                when (result) {
                    is NetworkResult.Success<*> -> {
                        debug?.recordMetaAttempt(
                            progress = progress,
                            type = type,
                            candidateId = candidateId,
                            elapsedMs = attemptElapsedMs,
                            outcome = "success"
                        )
                    }
                    is NetworkResult.Error -> {
                        debug?.recordMetaError()
                        debug?.recordMetaAttempt(
                            progress = progress,
                            type = type,
                            candidateId = candidateId,
                            elapsedMs = attemptElapsedMs,
                            outcome = "error:${result.code ?: "unknown"}"
                        )
                    }
                    NetworkResult.Loading -> Unit
                }
                summary = ((result as? NetworkResult.Success<*>)?.data as? Meta)?.toCwSummary()
                if (summary != null) break
            }
            if (summary != null) break
        }
        // Fallback: if primary addon failed, try all addons before giving up.
        if (summary == null && !useAllAddons) {
            for (type in typeCandidates) {
                for (candidateId in idCandidates) {
                    attempts += 1
                    val fallbackResult = withTimeoutOrNull(6_000L) {
                        metaRepository.getMetaFromAllAddons(
                            type = type,
                            id = candidateId
                        ).first { it !is NetworkResult.Loading }
                    }
                    summary = ((fallbackResult as? NetworkResult.Success<*>)?.data as? Meta)?.toCwSummary()
                    if (summary != null) break
                }
                if (summary != null) break
            }
        }
        debug?.recordMetaResolveFinished(
            progress = progress,
            elapsedMs = SystemClock.elapsedRealtime() - startedAtMs,
            success = summary != null,
            attempts = attempts
        )
        summary
    }

    synchronized(metaCache) {
        metaCache[cacheKey] = resolved
        if (resolved == null) {
            cwMetaNegativeCacheTimestamps[cacheKey] = SystemClock.elapsedRealtime()
        } else {
            cwMetaNegativeCacheTimestamps.remove(cacheKey)
        }
    }
    shuffleHomeRefresh.update { it.copy(metadata = it.metadata + 1) }
    return resolved
}

/**
 * Resolves badge episodes for a group of sibling IDs (same show).
 * Resolves only the primary ID, then cross-caches under all siblings.
 */
private suspend fun HomeViewModel.resolveBadgeGroup(group: List<String>) {
    for (id in group) {
        val alreadyCached = synchronized(cwBadgeEpisodeCache) {
            cwBadgeEpisodeCache.containsKey("series:$id") ||
                cwBadgeEpisodeCache.containsKey("tv:$id")
        }
        if (!alreadyCached) {
            resolveBadgeEpisodes(id, "series")
        }
    }
}

/**
 * Lightweight badge-only resolve: fetches meta and extracts only aired (season, episode) pairs.
 * Does NOT populate cwMetaCache — keeps memory minimal for badge evaluation of many series.
 */
private suspend fun HomeViewModel.resolveBadgeEpisodes(
    contentId: String,
    contentType: String
): Set<Pair<Int, Int>>? {
    val cacheKey = "$contentType:$contentId"
    synchronized(cwBadgeEpisodeCache) {
        if (cwBadgeEpisodeCache.containsKey(cacheKey)) return cwBadgeEpisodeCache[cacheKey]
    }
    val existingSummary = synchronized(cwMetaCache) {
        cwMetaCache[cacheKey] ?: cwMetaCache["series:$contentId"] ?: cwMetaCache["tv:$contentId"]
    }
    if (existingSummary != null) {
        val episodes = existingSummary.watchableEpisodes()
            .mapNotNull { v -> v.season?.let { s -> v.episode?.let { e -> s to e } } }
            .toSet()
        existingSummary.earliestRevalidationMs()?.let { ms ->
            cwBadgeNextSeasonMs[contentId] = ms
        }
        synchronized(cwBadgeEpisodeCache) { cwBadgeEpisodeCache[cacheKey] = episodes }
        return episodes
    }

    if (contentId.startsWith("trakt:")) {
        synchronized(cwBadgeEpisodeCache) { cwBadgeEpisodeCache[cacheKey] = null }
        return null
    }
    val idCandidates = buildList {
        add(contentId)
        if (contentId.startsWith("tmdb:")) add(contentId.substringAfter(':'))
    }.distinct()
    val typeCandidates = listOf(contentType, "series", "tv").distinct()
    val useAllAddons = externalMetaPrefetchEnabled

    for (type in typeCandidates) {
        for (candidateId in idCandidates) {
            val result = withTimeoutOrNull(2_500L) {
                if (useAllAddons) {
                    metaRepository.getMetaFromAllAddons(type = type, id = candidateId)
                        .first { it !is NetworkResult.Loading }
                } else {
                    metaRepository.getMetaFromPrimaryAddon(type = type, id = candidateId)
                        .first { it !is NetworkResult.Loading }
                }
            } ?: continue
            val meta = (result as? NetworkResult.Success<*>)?.data as? Meta ?: continue
            val summary = meta.toCwSummary()
            val episodes = summary.watchableEpisodes()
                .mapNotNull { v -> v.season?.let { s -> v.episode?.let { e -> s to e } } }
                .toSet()
            summary.earliestRevalidationMs()?.let { ms ->
                cwBadgeNextSeasonMs[contentId] = ms
            }
            synchronized(cwBadgeEpisodeCache) { cwBadgeEpisodeCache[cacheKey] = episodes }
            return episodes
        }
    }
    synchronized(cwBadgeEpisodeCache) { cwBadgeEpisodeCache[cacheKey] = null }
    return null
}

private fun buildLightweightEpisodeVideoId(
    contentId: String,
    season: Int,
    episode: Int
): String = "$contentId:$season:$episode"

internal fun buildNextUpSeedCacheKey(
    progress: WatchProgress,
    showUnairedNextUp: Boolean
): String {
    return buildString {
        append(progress.contentId.trim())
        append("|")
        append(progress.season ?: -1)
        append("|")
        append(progress.episode ?: -1)
        append("|unaired=")
        append(showUnairedNextUp)
        if (progress.excludedNextUpSeasons.isNotEmpty()) {
            append("|excluded=")
            append(progress.excludedNextUpSeasons.sorted().joinToString(","))
        }
    }
}

private fun HomeViewModel.persistLocalContinueWatchingMetadata(
    originalItems: List<ContinueWatchingItem>,
    enrichedItems: List<ContinueWatchingItem>,
    pipelineProfileId: Int
) {
    val localItems = enrichedItems.indices.mapNotNull { index ->
        val original = originalItems.getOrNull(index) as? ContinueWatchingItem.InProgress ?: return@mapNotNull null
        val enriched = enrichedItems.getOrNull(index) as? ContinueWatchingItem.InProgress ?: return@mapNotNull null
        enriched.progress.takeIf { it != original.progress }
    }

    // Use the full UI state for cache snapshots so async-injected items are included.
    val currentUiItems = _uiState.value.continueWatchingItems + _uiState.value.upcomingItems

    // Build next-up snapshot for cache
    val brokenUrls = com.nuvio.tv.ui.components.brokenImageUrls
    viewModelScope.launch(Dispatchers.IO) {
        if (profileManager.activeProfileId.value != pipelineProfileId) return@launch
        val ratingVisibility = layoutPreferenceDataStore.detailImdbRatingsVisibility.first()
        val nextUpSnapshot = currentUiItems.mapNotNull { item ->
            val nextUp = item as? ContinueWatchingItem.NextUp ?: return@mapNotNull null
            val info = nextUp.info
            com.nuvio.tv.data.local.CachedNextUpItem(
                contentId = info.contentId,
                contentType = info.contentType,
                name = info.name,
                poster = info.poster,
                backdrop = info.backdrop,
                logo = info.logo,
                videoId = info.videoId,
                season = info.season,
                episode = info.episode,
                episodeTitle = info.episodeTitle,
                episodeDescription = info.episodeDescription,
                thumbnail = info.thumbnail?.takeIf { it !in brokenUrls },
                released = info.released,
                hasAired = info.hasAired,
                airDateLabel = info.airDateLabel,
                lastWatched = info.lastWatched,
                imdbRating = info.imdbRating,
                genres = info.genres,
                releaseInfo = info.releaseInfo,
                sortTimestamp = info.sortTimestamp,
                releaseTimestamp = info.releaseTimestamp,
                isReleaseAlert = info.isReleaseAlert,
                isNewSeasonRelease = info.isNewSeasonRelease,
                seedSeason = info.seedSeason,
                seedEpisode = info.seedEpisode,
                contentLanguage = info.contentLanguage,
                ratingVisible = ratingVisibility.showEpisodeRating(isWatched = false)
            )
        }

        // Build in-progress snapshot for cache
        val inProgressSnapshot = currentUiItems.mapNotNull { item ->
            val ip = item as? ContinueWatchingItem.InProgress ?: return@mapNotNull null
            val p = ip.progress
            val isSeries = p.contentType.let { it == "series" || it == "anime" || it == "tv" }
            com.nuvio.tv.data.local.CachedInProgressItem(
                contentId = p.contentId,
                contentType = p.contentType,
                name = p.name,
                poster = p.poster,
                backdrop = p.backdrop,
                logo = p.logo,
                videoId = p.videoId,
                season = p.season,
                episode = p.episode,
                episodeTitle = p.episodeTitle,
                position = p.position,
                duration = p.duration,
                lastWatched = p.lastWatched,
                progressPercent = p.progressPercent,
                episodeThumbnail = ip.episodeThumbnail?.takeIf { it !in brokenUrls },
                episodeDescription = ip.episodeDescription,
                episodeImdbRating = ip.episodeImdbRating,
                genres = ip.genres,
                releaseInfo = ip.releaseInfo,
                contentLanguage = ip.contentLanguage,
                mdbListRatings = ip.mdbListRatings,
                runtime = ip.runtime,
                released = ip.released,
                ageRating = ip.ageRating,
                ratingVisible = !isSeries || ratingVisibility.showEpisodeRating(isWatched = p.isCompleted())
            )
        }

        if (nextUpSnapshot.isNotEmpty()) {
            runCatching { cwEnrichmentCache.saveNextUpSnapshot(nextUpSnapshot, force = true, profileId = pipelineProfileId) }
        }
        if (inProgressSnapshot.isNotEmpty()) {
            runCatching { cwEnrichmentCache.saveInProgressSnapshot(inProgressSnapshot, force = true, profileId = pipelineProfileId) }
        }
        val persistable = localItems.filter { it.hasRenderableMetadata() }
        if (persistable.isEmpty()) return@launch
        // Only persist metadata for entries still visible in CW. Between the start
        // of this pipeline cycle and now the user may have removed items — writing
        // them back would resurrect them on next launch.
        val visibleContentIds = (_uiState.value.continueWatchingItems + _uiState.value.upcomingItems).mapNotNullTo(mutableSetOf()) { item ->
            when (item) {
                is ContinueWatchingItem.InProgress -> item.progress.contentId
                is ContinueWatchingItem.NextUp -> item.info.contentId
            }
        }
        val stillVisible = persistable.filter { it.contentId in visibleContentIds }
        if (stillVisible.isEmpty()) return@launch
        runCatching {
            watchProgressRepository.saveProgressBatch(stillVisible, syncRemote = false, profileId = pipelineProfileId)
        }
    }
}

private fun WatchProgress.hasRenderableMetadata(): Boolean {
    return name.isNotBlank() || poster != null || backdrop != null || logo != null || episodeTitle != null
}

private fun NextUpInfo.toProgressSeed(): WatchProgress {
    return WatchProgress(
        contentId = contentId,
        contentType = contentType,
        name = name,
        poster = poster,
        backdrop = backdrop,
        logo = logo,
        videoId = videoId,
        season = seedSeason ?: season,
        episode = seedEpisode ?: episode,
        episodeTitle = episodeTitle,
        position = 1L,
        duration = 1L,
        lastWatched = lastWatched
    )
}

internal fun isSeriesTypeCW(type: String?): Boolean {
    return type.equals("series", ignoreCase = true) || type.equals("tv", ignoreCase = true)
}

private fun extractImdbIdFromContentId(contentId: String): String? {
    val regex = Regex("tt\\d+")
    return regex.find(contentId)?.value
}

/** Applies enriched overlay from the previous enrichment cycle to avoid
 *  flickering between addon meta and TMDB-enriched values during fresh builds. */
private suspend fun HomeViewModel.applyContinueWatchingEnrichmentOverlay(
    items: List<ContinueWatchingItem>
): List<ContinueWatchingItem> {
    if (cwEnrichedNextUpOverlay.isEmpty() && cwEnrichedInProgressOverlay.isEmpty()) return items
    return withContext(Dispatchers.Default) {
        var sortChanged = false
        val mapped = items.map { item ->
            when (item) {
                is ContinueWatchingItem.NextUp -> {
                    val overlay = cwEnrichedNextUpOverlay[item.info.contentId]
                    if (overlay == null) {
                        // A card that was in progress before it moved on keeps its series fields too.
                        val inProgress = cwEnrichedInProgressOverlay[item.info.contentId] ?: return@map item
                        return@map item.copy(info = item.info.withSeriesFieldsFrom(inProgress))
                    }
                    if (overlay.season != item.info.season || overlay.episode != item.info.episode) {
                        // The card moved on to another episode. The overlay stays until that episode
                        // is enriched, so every emission until then keeps the series fields.
                        return@map item.copy(info = item.info.withSeriesFieldsFrom(overlay))
                    }
                    // Recalculate hasAired from current time so stale overlays
                    // don't keep episodes stuck in "upcoming".
                    val freshHasAired = hasEpisodeAired(overlay.released, fallback = overlay.hasAired)
                    val effectiveOverlay = if (freshHasAired != overlay.hasAired) {
                        val releaseTimestamp = parseEpisodeReleaseInstant(overlay.released)?.toEpochMilli()
                        val nowMs = System.currentTimeMillis()
                        val sixtyDaysMs = 60L * 24 * 60 * 60 * 1000
                        val isReleaseAlert = freshHasAired &&
                            releaseTimestamp != null &&
                            releaseTimestamp > overlay.lastWatched &&
                            (nowMs - releaseTimestamp) < sixtyDaysMs
                        val isNewSeasonRelease = isReleaseAlert &&
                            overlay.seedSeason != null &&
                            overlay.season != overlay.seedSeason
                        val updated = overlay.copy(
                            hasAired = freshHasAired,
                            airDateLabel = if (freshHasAired) null else overlay.airDateLabel,
                            sortTimestamp = if (isReleaseAlert && releaseTimestamp != null) releaseTimestamp else overlay.lastWatched,
                            releaseTimestamp = releaseTimestamp,
                            isReleaseAlert = isReleaseAlert,
                            isNewSeasonRelease = isNewSeasonRelease
                        )
                        cwEnrichedNextUpOverlay[item.info.contentId] = updated
                        updated
                    } else {
                        overlay
                    }
                    if (effectiveOverlay.sortTimestamp != item.info.sortTimestamp) sortChanged = true
                    item.copy(info = item.info.copy(
                        name = effectiveOverlay.name.takeIf { it.isNotBlank() } ?: item.info.name,
                        episodeTitle = effectiveOverlay.episodeTitle ?: item.info.episodeTitle,
                        episodeDescription = effectiveOverlay.episodeDescription ?: item.info.episodeDescription,
                        thumbnail = effectiveOverlay.thumbnail ?: item.info.thumbnail,
                        poster = effectiveOverlay.poster ?: item.info.poster,
                        backdrop = effectiveOverlay.backdrop ?: item.info.backdrop,
                        logo = effectiveOverlay.logo ?: item.info.logo,
                        imdbRating = effectiveOverlay.imdbRating ?: item.info.imdbRating,
                        genres = effectiveOverlay.genres.ifEmpty { item.info.genres },
                        releaseInfo = effectiveOverlay.releaseInfo ?: item.info.releaseInfo,
                        sortTimestamp = effectiveOverlay.sortTimestamp,
                        isReleaseAlert = effectiveOverlay.isReleaseAlert,
                        isNewSeasonRelease = effectiveOverlay.isNewSeasonRelease,
                        hasAired = effectiveOverlay.hasAired,
                        airDateLabel = effectiveOverlay.airDateLabel ?: item.info.airDateLabel,
                        releaseTimestamp = effectiveOverlay.releaseTimestamp ?: item.info.releaseTimestamp,
                        contentLanguage = effectiveOverlay.contentLanguage ?: item.info.contentLanguage,
                        mdbListRatings = effectiveOverlay.mdbListRatings ?: item.info.mdbListRatings
                    ))
                }
                is ContinueWatchingItem.InProgress -> {
                    val overlay = cwEnrichedInProgressOverlay[item.progress.contentId] ?: return@map item
                    if (overlay.progress.season != item.progress.season || overlay.progress.episode != item.progress.episode) return@map item
                    item.copy(
                        progress = item.progress.copy(
                            name = overlay.progress.name.takeIf { it.isNotBlank() } ?: item.progress.name,
                            poster = overlay.progress.poster ?: item.progress.poster,
                            backdrop = overlay.progress.backdrop ?: item.progress.backdrop,
                            logo = overlay.progress.logo ?: item.progress.logo,
                            episodeTitle = overlay.progress.episodeTitle ?: item.progress.episodeTitle
                        ),
                        episodeThumbnail = overlay.episodeThumbnail ?: item.episodeThumbnail,
                        episodeDescription = overlay.episodeDescription ?: item.episodeDescription,
                        episodeImdbRating = overlay.episodeImdbRating ?: item.episodeImdbRating,
                        genres = overlay.genres.ifEmpty { item.genres },
                        releaseInfo = overlay.releaseInfo ?: item.releaseInfo,
                        contentLanguage = overlay.contentLanguage ?: item.contentLanguage,
                        mdbListRatings = overlay.mdbListRatings ?: item.mdbListRatings,
                        runtime = overlay.runtime ?: item.runtime,
                        released = overlay.released ?: item.released,
                        ageRating = overlay.ageRating ?: item.ageRating
                    )
                }
            }
        }
        if (sortChanged) sortContinueWatchingItems(mapped, continueWatchingSortMode) else mapped
    }
}

/**
 * Clears a stale "fully watched" checkmark after Continue Watching resolves an
 * aired next episode the user has not watched yet (typical mid-season drop day).
 *
 * Also injects that episode into the badge episode cache so a later
 * [publishBadgeUpdate] pass does not re-add the badge from a stale aired list.
 */
private fun HomeViewModel.clearStaleFullyWatchedForAiredNextUp(
    contentId: String,
    nextSeason: Int?,
    nextEpisode: Int?,
    pipelineProfileId: Int
) {
    val toRemove = buildSet {
        add(contentId)
        if (contentId.startsWith("tt")) {
            tmdbService.cachedTmdbId(contentId)?.let { tmdbId ->
                add("tmdb:$tmdbId")
            }
        }
    }
    fullyWatchedSeriesIds.updateIdsWithValidation(
        validatedIds = toRemove,
        profileId = pipelineProfileId,
        revalidateAt = toRemove.associateWith { Long.MAX_VALUE }
    ) { ids -> ids - toRemove }
    synchronized(cwBadgeEpisodeCache) {
        listOf("series:$contentId", "tv:$contentId").forEach { key ->
            val existing = cwBadgeEpisodeCache[key] ?: return@forEach
            mergeAiredNextEpisodeIntoBadgeCache(existing, nextSeason, nextEpisode)?.let {
                cwBadgeEpisodeCache[key] = it
            }
        }
        // If only the tv: key was populated, mirror onto series: for publishBadgeUpdate.
        val seriesKey = "series:$contentId"
        if (!cwBadgeEpisodeCache.containsKey(seriesKey)) {
            val fromTv = cwBadgeEpisodeCache["tv:$contentId"]
            mergeAiredNextEpisodeIntoBadgeCache(fromTv, nextSeason, nextEpisode)?.let {
                cwBadgeEpisodeCache[seriesKey] = it
            }
        }
    }
}

private fun HomeViewModel.publishBadgeUpdate(
    allWatchedEpisodes: Map<String, Set<Pair<Int, Int>>>,
    pipelineProfileId: Int
) {
    val validatedNotFullyWatched = mutableSetOf<String>()
    val updatedFullyWatched = allWatchedEpisodes.keys
        .filter { contentId ->
            val cacheKey = "series:$contentId"
            val airedEpisodes = synchronized(cwBadgeEpisodeCache) {
                cwBadgeEpisodeCache[cacheKey] ?: cwBadgeEpisodeCache["tv:$contentId"]
            } ?: return@filter false
            if (airedEpisodes.isEmpty()) return@filter false
            val watched = allWatchedEpisodes[contentId] ?: return@filter false
            val allWatched = isFullyWatchedAgainstAiredList(airedEpisodes, watched)
            val fullyWatchedByCount = !allWatched &&
                watched.size >= airedEpisodes.size
            if (!allWatched && !fullyWatchedByCount && watched.isNotEmpty()) {
                validatedNotFullyWatched.add(contentId)
            }
            allWatched || fullyWatchedByCount
        }
        .toSet()
    // Expand IDs: for each fully-watched IMDB ID, also include the
    // "tmdb:<id>" variant so catalogs that use TMDB IDs get the badge too.
    // Additionally expand with anime-tracker siblings (mal:, kitsu:, anidb:, anilist:)
    // so catalogs using those IDs also show the badge.
    val siblingMap = cwLastShowIdSiblings
    val expandedFullyWatched = buildSet {
        addAll(updatedFullyWatched)
        for (contentId in updatedFullyWatched) {
            if (contentId.startsWith("tt")) {
                tmdbService.cachedTmdbId(contentId)?.let { tmdbId ->
                    add("tmdb:$tmdbId")
                }
            }
            siblingMap[contentId]?.forEach { siblingId ->
                if (siblingId != contentId && !siblingId.startsWith("__")) {
                    add(siblingId)
                }
            }
        }
    }
    val expandedNotFullyWatched = buildSet {
        addAll(validatedNotFullyWatched)
        for (contentId in validatedNotFullyWatched) {
            if (contentId.startsWith("tt")) {
                tmdbService.cachedTmdbId(contentId)?.let { tmdbId ->
                    add("tmdb:$tmdbId")
                }
            }
            siblingMap[contentId]?.forEach { siblingId ->
                if (siblingId != contentId && !siblingId.startsWith("__")) {
                    add(siblingId)
                }
            }
        }
    }
    val allValidatedIds = expandedFullyWatched + expandedNotFullyWatched
    val revalidateAt = buildMap {
        for (contentId in expandedFullyWatched) {
            // Prefer next unaired episode air time (mid-season) over default 7-day TTL.
            cwBadgeNextSeasonMs[contentId]?.let { put(contentId, it) }
        }
        for (contentId in expandedNotFullyWatched) {
            put(contentId, Long.MAX_VALUE)
        }
    }
    fullyWatchedSeriesIds.updateIdsWithValidation(
        validatedIds = allValidatedIds,
        profileId = pipelineProfileId,
        revalidateAt = revalidateAt,
        forceValidation = true
    ) { ids ->
        (ids - expandedNotFullyWatched) + expandedFullyWatched
    }
}

/**
 * Determines whether an episode has actually aired by comparing the full release
 * instant when available. Date-only metadata becomes available on its local calendar day.
 */
private fun hasEpisodeAired(raw: String?, fallback: Boolean = true): Boolean {
    return isEpisodeReleaseAired(raw) ?: fallback
}

private suspend fun HomeViewModel.resolveContinueWatchingTmdbData(
    progress: WatchProgress,
    meta: CwMetaSummary,
    season: Int,
    episode: Int,
    debug: CwDebugSession? = null
): NextUpTmdbData? {
    if (!currentTmdbSettings.enabled) return null
    val tmdbId = resolveTmdbIdForNextUp(progress, meta, debug) ?: return null
    val language = currentTmdbSettings.language

    if (!isSeriesTypeCW(progress.contentType)) {
        val startedAtMs = SystemClock.elapsedRealtime()
        val mdbEnabled = mdbListRepository.isAvailable(currentMdbListSettings)
        val (movieMeta, mdbImdbRating) = coroutineScope {
            val movieDeferred = async {
                runCatching {
                    tmdbMetadataService.fetchEnrichment(
                        tmdbId = tmdbId,
                        contentType = ContentType.MOVIE,
                        language = language
                    )
                }.getOrNull()
            }
            val mdbDeferred = if (mdbEnabled) async {
                runCatching { mdbListRepository.getImdbRatingForItem(progress.contentId, progress.contentType) }.getOrNull()
            } else null
            movieDeferred.await() to mdbDeferred?.await()
        }
        debug?.recordTmdbCall(
            kind = "in-progress-movie-enrichment",
            elapsedMs = SystemClock.elapsedRealtime() - startedAtMs,
            success = movieMeta != null
        )
        return movieMeta?.let {
            NextUpTmdbData(
                thumbnail = null,
                backdrop = it.backdrop.normalizeImageUrl(),
                poster = it.poster.normalizeImageUrl(),
                logo = it.logo.normalizeImageUrl(),
                name = it.localizedTitle?.trim()?.takeIf { t -> t.isNotEmpty() },
                episodeTitle = null,
                airDate = null,
                overview = it.description?.trim()?.takeIf { t -> t.isNotEmpty() },
                showDescription = null,
                rating = mdbImdbRating ?: it.rating,
                contentLanguage = it.language,
                runtimeMinutes = it.runtimeMinutes,
                ageRating = it.ageRating
            )
        }
    }

    val episodeStartedAtMs = SystemClock.elapsedRealtime()

    val (episodeMeta, showMeta) = coroutineScope {
        val episodeDeferred = async {
            runCatching {
                tmdbMetadataService.fetchEpisodeEnrichment(
                    tmdbId = tmdbId,
                    seasonNumbers = listOf(season),
                    language = language
                )[season to episode]
            }.getOrNull()
        }
        val showDeferred = async {
            runCatching {
                tmdbMetadataService.fetchEnrichment(
                    tmdbId = tmdbId,
                    contentType = ContentType.SERIES,
                    language = language
                )
            }.getOrNull()
        }
        episodeDeferred.await() to showDeferred.await()
    }

    debug?.recordTmdbCall(
        kind = "next-up-episode-enrichment",
        elapsedMs = SystemClock.elapsedRealtime() - episodeStartedAtMs,
        success = episodeMeta != null
    )
    debug?.recordTmdbCall(
        kind = "next-up-show-enrichment",
        elapsedMs = SystemClock.elapsedRealtime() - episodeStartedAtMs,
        success = showMeta != null
    )
    val fallback = NextUpTmdbData(
        thumbnail = episodeMeta?.thumbnail.normalizeImageUrl(),
        backdrop = showMeta?.backdrop.normalizeImageUrl(),
        poster = showMeta?.poster.normalizeImageUrl(),
        logo = showMeta?.logo.normalizeImageUrl(),
        name = showMeta?.localizedTitle?.trim()?.takeIf { it.isNotEmpty() },
        episodeTitle = episodeMeta?.title?.trim()?.takeIf { it.isNotEmpty() },
        airDate = episodeMeta?.airDate?.trim()?.takeIf { it.isNotEmpty() },
        overview = episodeMeta?.overview?.trim()?.takeIf { it.isNotEmpty() },
        showDescription = showMeta?.description?.trim()?.takeIf { it.isNotEmpty() },
        rating = showMeta?.rating,
        contentLanguage = showMeta?.language
    )

    return if (
        fallback.thumbnail == null &&
        fallback.backdrop == null &&
        fallback.poster == null &&
        fallback.airDate == null &&
        fallback.overview == null
    ) {
        null
    } else {
        fallback
    }
}

private suspend fun HomeViewModel.resolveTmdbIdForNextUp(
    progress: WatchProgress,
    meta: CwMetaSummary,
    debug: CwDebugSession? = null
): String? {
    val startedAtMs = SystemClock.elapsedRealtime()
    val cacheKey = "${progress.contentType}:${progress.contentId}"
    synchronized(cwTmdbIdCache) {
        if (cwTmdbIdCache.containsKey(cacheKey)) {
            val cached = cwTmdbIdCache[cacheKey]
            debug?.recordTmdbIdCacheHit(progress, resolved = cached != null)
            return cached
        }
    }
    val candidates = buildList {
        add(progress.contentId)
        add(meta.id)
        add(progress.videoId)
        if (progress.contentId.startsWith("trakt:")) add(progress.contentId.substringAfter(':'))
        if (meta.id.startsWith("trakt:")) add(meta.id.substringAfter(':'))
    }
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .distinct()

    for (candidate in candidates) {
        tmdbService.ensureTmdbId(candidate, progress.contentType)?.let {
            synchronized(cwTmdbIdCache) {
                cwTmdbIdCache[cacheKey] = it
            }
            debug?.recordTmdbIdLookup(
                progress = progress,
                candidateCount = candidates.size,
                resolved = true,
                elapsedMs = SystemClock.elapsedRealtime() - startedAtMs
            )
            return it
        }
    }
    synchronized(cwTmdbIdCache) {
        cwTmdbIdCache[cacheKey] = null
    }
    debug?.recordTmdbIdLookup(
        progress = progress,
        candidateCount = candidates.size,
        resolved = false,
        elapsedMs = SystemClock.elapsedRealtime() - startedAtMs
    )
    return null
}

private fun shouldFetchNextUpTmdbFallback(
    item: ContinueWatchingItem.NextUp,
    meta: CwMetaSummary,
    video: CwVideoSummary?
): Boolean {
    val hasName = !(item.info.name.isBlank() && meta.name.isNullOrBlank())
    val hasPoster = item.info.poster != null || meta.poster.normalizeImageUrl() != null
    val hasBackdrop = item.info.backdrop != null || meta.backdropUrl.normalizeImageUrl() != null
    val hasLogo = item.info.logo != null || meta.logo.normalizeImageUrl() != null
    val hasEpisodeTitle = item.info.episodeTitle != null || video?.title?.takeIf { it.isNotBlank() } != null
    val hasEpisodeDescription = item.info.episodeDescription != null || video?.overview?.takeIf { it.isNotBlank() } != null
    val hasThumbnail = item.info.thumbnail != null || video?.thumbnail.normalizeImageUrl() != null
    val hasReleaseDate = item.info.released != null || video?.released?.trim()?.takeIf { it.isNotEmpty() } != null
    return !(hasName && hasPoster && hasBackdrop && hasLogo && hasEpisodeTitle && hasEpisodeDescription && hasThumbnail && hasReleaseDate)
}

private fun resolveNextUpReleaseState(
    seedProgress: WatchProgress,
    nextSeason: Int,
    nextReleased: String?,
    hasAired: Boolean
): NextUpReleaseState {
    val releaseTimestamp = parseEpisodeReleaseInstant(nextReleased)?.toEpochMilli()
    val nowMs = System.currentTimeMillis()
    val sixtyDaysMs = 60L * 24 * 60 * 60 * 1000
    val isReleaseAlert = hasAired &&
        releaseTimestamp != null &&
        releaseTimestamp > seedProgress.lastWatched &&
        // Suppress release alerts for episodes that aired more than 60 days ago —
        // the user likely abandoned the show.
        (nowMs - releaseTimestamp) < sixtyDaysMs

    return NextUpReleaseState(
        sortTimestamp = if (isReleaseAlert) releaseTimestamp!! else seedProgress.lastWatched,
        releaseTimestamp = releaseTimestamp,
        isReleaseAlert = isReleaseAlert,
        isNewSeasonRelease = isReleaseAlert && seedProgress.season != null && nextSeason != seedProgress.season
    )
}

/**
 * Recalculates release alert badge flags from persisted timestamps in a cached next-up item.
 * This ensures that badges are correct even when the cache was written before the
 * new season actually aired (the cached flags would be stale in that case).
 *
 * Returns a triple of (hasAired, isReleaseAlert, isNewSeasonRelease).
 */
private fun recalculateCachedReleaseBadge(cached: com.nuvio.tv.data.local.CachedNextUpItem): Triple<Boolean, Boolean, Boolean> {
    val releaseTimestamp = cached.releaseTimestamp
    val nowMs = System.currentTimeMillis()
    // Recalculate hasAired: if we have a release timestamp and it's in the past, it has aired.
    val hasAired = if (releaseTimestamp != null) {
        nowMs >= releaseTimestamp
    } else {
        cached.hasAired
    }
    val sixtyDaysMs = 60L * 24 * 60 * 60 * 1000
    val isReleaseAlert = hasAired &&
        releaseTimestamp != null &&
        releaseTimestamp > cached.lastWatched &&
        (nowMs - releaseTimestamp) < sixtyDaysMs
    val isNewSeasonRelease = isReleaseAlert &&
        cached.seedSeason != null &&
        cached.season != cached.seedSeason
    return Triple(hasAired, isReleaseAlert, isNewSeasonRelease)
}

private fun String?.normalizeImageUrl(): String? = this
    ?.trim()
    ?.takeIf { it.isNotEmpty() }

internal fun nextUpDismissKey(
    contentId: String,
    season: Int?,
    episode: Int?
): String {
    return contentId.trim()
}

/**
 * The run a card stands for and the sessions that hold it, when the card is a running rewatch.
 *
 * The same matcher the row used to place the card, so the two cannot disagree about which run
 * the card stands for. One series can hold a session on several Simkl items (an anime lists each
 * season as its own), and the card stands for all of them.
 */
private fun runningRewatchFor(
    snapshot: SimklSyncSnapshot,
    contentId: String
): Pair<RewatchRunPosition, List<SimklLibraryEntry>>? {
    val run = snapshot.rewatchRuns.firstOrNull { run -> run.matches(contentId) } ?: return null
    val sessions = snapshot.rewatchSessions.runningRewatchSessionsOf(run.contentId)
        .filter { session -> session.rewatchId != null }
        .takeIf { sessions -> sessions.isNotEmpty() }
        ?: return null
    return run to sessions
}

/**
 * Ends the run a Continue Watching card stands for, when the card is the run.
 *
 * The account holds the run, so a card of a running rewatch cannot be taken out of the row locally:
 * Continue Watching reads the sessions, and the next read, here or on any other device, would put it
 * back. Closing the session takes the card out everywhere it is read and keeps the watch history
 * Simkl already has. A card whose series runs no session is left alone.
 */
internal suspend fun HomeViewModel.closeRunningRewatchFor(contentId: String): Boolean {
    val profileId = profileManager.activeProfileId.value
    val snapshot = simklSyncRepository.state.value.snapshot
    val (run, sessions) = runningRewatchFor(snapshot, contentId) ?: return false
    // Each session is closed on its own Simkl item: the series id can name another season's item,
    // where the session would not be found.
    var closed = true
    for (session in sessions) {
        val rewatchId = session.rewatchId ?: continue
        val media = session.rewatchSessionMediaReference()
            ?: snapshot.mediaReference(contentId = run.contentId, contentType = SERIES_CONTENT_TYPE)
        if (!simklRewatchWriter.closeRewatchSession(media = media, rewatchId = rewatchId)) closed = false
    }
    if (!closed) return false
    // A close is not a dismissal: a later run of the same title must be able to show up again. So
    // every dismissal saved under any id form of the run goes, the card's own one included (closing
    // a running card saves none), and only for the profile that asked for the close.
    if (profileManager.activeProfileId.value == profileId) {
        (run.matchKeys + contentId)
            .map(String::trim)
            .filter(String::isNotEmpty)
            .distinct()
            .forEach { key -> runCatching { traktSettingsDataStore.removeDismissedNextUpKeysForContent(key) } }
    }
    return true
}

private fun HomeViewModel.removeNextUpCardLocally(dismissKey: String) {
    _uiState.update { state ->
        state.copy(
            continueWatchingItems = state.continueWatchingItems.filterNot { item ->
                item is ContinueWatchingItem.NextUp &&
                    nextUpDismissKey(
                        item.info.contentId,
                        item.info.seedSeason,
                        item.info.seedEpisode
                    ) == dismissKey
            },
            upcomingItems = state.upcomingItems.filterNot { item ->
                item is ContinueWatchingItem.NextUp &&
                    nextUpDismissKey(
                        item.info.contentId,
                        item.info.seedSeason,
                        item.info.seedEpisode
                    ) == dismissKey
            }
        )
    }
}

internal fun HomeViewModel.removeContinueWatchingPipeline(
    contentId: String,
    season: Int? = null,
    episode: Int? = null,
    isNextUp: Boolean = false
) {
    if (isNextUp) {
        val dismissKey = nextUpDismissKey(contentId, season, episode)
        val snapshot = simklSyncRepository.state.value.snapshot
        // Only the run's own card ends the run on the account. The row places cards with the
        // optimistic runs too, so the card is matched against the same list.
        val rowRuns = mergeOptimisticRewatchRuns(snapshot.rewatchRuns, cwOptimisticRewatchRuns.value)
        if (
            isRewatchRunCard(rowRuns, contentId, season, episode) &&
            runningRewatchFor(snapshot, contentId) != null
        ) {
            // The close continuation writes into the row and the dismissals, which belong to the
            // profile that asked for the close. A switch while the write is in flight must not let
            // it touch the next profile.
            val closeProfileId = profileManager.activeProfileId.value
            // The run lives on the account, so the card leaves once the close write returns. Keep
            // the current row meanwhile so closing one run cannot empty it.
            cwPendingRewatchCloseContentIds += contentId
            viewModelScope.launch {
                try {
                    // Keep the card when the account close failed: removing it locally would
                    // hide a run that is still live on Simkl.
                    if (closeRunningRewatchFor(contentId)) {
                        if (profileManager.activeProfileId.value != closeProfileId) return@launch
                        removeNextUpCardLocally(dismissKey)
                        // The writer reads the sessions back in the background. Hold the row until
                        // the run is really gone, so the card cannot come back in that window.
                        withTimeoutOrNull(5_000) {
                            simklSyncRepository.state.first { state ->
                                state.snapshot.rewatchRuns.none { run -> run.matches(contentId) }
                            }
                        }
                    }
                } finally {
                    cwPendingRewatchCloseContentIds -= contentId
                }
            }
            return
        }
        removeNextUpCardLocally(dismissKey)
        viewModelScope.launch {
            traktSettingsDataStore.addDismissedNextUpKey(dismissKey)
        }
        return
    }
    viewModelScope.launch {
        // Optimistic UI: remove the item from the CW list immediately
        // so the user sees instant feedback while the DataStore write propagates.
        _uiState.update { state ->
            state.copy(
                continueWatchingItems = state.continueWatchingItems.filterNot { item ->
                    when (item) {
                        is ContinueWatchingItem.InProgress -> item.progress.contentId == contentId
                        is ContinueWatchingItem.NextUp -> item.info.contentId == contentId
                    }
                },
                upcomingItems = state.upcomingItems.filterNot { item ->
                    when (item) {
                        is ContinueWatchingItem.InProgress -> item.progress.contentId == contentId
                        is ContinueWatchingItem.NextUp -> item.info.contentId == contentId
                    }
                }
            )
        }
        val targetSeason = if (isNextUp) season else null
        val targetEpisode = if (isNextUp) episode else null
        watchProgressRepository.removeProgress(
            contentId = contentId,
            season = targetSeason,
            episode = targetEpisode
        )
    }
}

/**
 * The next-up overlay that can stand in for enriching [item] again: one for the same episode that
 * was enriched in this session. An entry restored from the disk snapshot only seeds the first
 * render; reusing it would keep stale data for good, such as an episode description the add-on
 * added after the snapshot was written.
 */
internal fun reusableNextUpOverlay(
    overlay: NextUpInfo?,
    item: NextUpInfo,
    seededFromDisk: Boolean
): NextUpInfo? = overlay?.takeIf {
    !seededFromDisk && it.season == item.season && it.episode == item.episode
}

/**
 * Keeps what a card showed for its series when the card moves on to another episode.
 *
 * The title, artwork, genres and title ratings belong to the series, so they stay from the card
 * enriched earlier until the new episode is enriched. Without this the card showed the raw progress
 * title (e.g. the Simkl one) between the two. Episode fields are left to the new episode.
 */
internal fun NextUpInfo.withSeriesFieldsFrom(source: NextUpInfo): NextUpInfo = copy(
    name = source.name.takeIf { it.isNotBlank() } ?: name,
    poster = source.poster ?: poster,
    backdrop = source.backdrop ?: backdrop,
    logo = source.logo ?: logo,
    genres = source.genres.ifEmpty { genres },
    releaseInfo = source.releaseInfo ?: releaseInfo,
    contentLanguage = source.contentLanguage ?: contentLanguage,
    mdbListRatings = source.mdbListRatings ?: mdbListRatings
)

/** [withSeriesFieldsFrom] for a card that was in progress, e.g. an episode marked watched mid-way. */
internal fun NextUpInfo.withSeriesFieldsFrom(source: ContinueWatchingItem.InProgress): NextUpInfo = copy(
    name = source.progress.name.takeIf { it.isNotBlank() } ?: name,
    poster = source.progress.poster ?: poster,
    backdrop = source.progress.backdrop ?: backdrop,
    logo = source.progress.logo ?: logo,
    genres = source.genres.ifEmpty { genres },
    releaseInfo = source.releaseInfo ?: releaseInfo,
    contentLanguage = source.contentLanguage ?: contentLanguage,
    mdbListRatings = source.mdbListRatings ?: mdbListRatings
)
