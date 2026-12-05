package com.nuvio.tv.core.calendar

import android.util.Log
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.core.player.PlayerSessionTracker
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.CalendarSnapshot
import com.nuvio.tv.data.local.CalendarStore
import com.nuvio.tv.data.local.ContinueWatchingEnrichmentCache
import com.nuvio.tv.core.util.parseEpisodeReleaseInstant
import com.nuvio.tv.domain.model.LibraryEntry
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.model.WatchedItem
import com.nuvio.tv.data.remote.supabase.SupabaseCalendarRemoteDataSource
import com.nuvio.tv.domain.model.AuthState
import com.nuvio.tv.domain.model.CalendarSeries
import com.nuvio.tv.domain.repository.LibraryRepository
import com.nuvio.tv.domain.repository.MetaRepository
import com.nuvio.tv.domain.repository.WatchProgressRepository
import io.github.jan.supabase.exceptions.RestException
import io.github.jan.supabase.postgrest.exception.PostgrestRestException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Year
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "CalendarRepository"
internal const val CALENDAR_FETCH_CONCURRENCY = 3
internal const val CALENDAR_FETCH_BATCH_SIZE = 6
private const val TARGETS_SHARE_TIMEOUT_MS = 5_000L
private const val SOURCE_WAIT_MS = 15_000L

@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class CalendarRepository @Inject constructor(
    private val store: CalendarStore,
    private val remote: SupabaseCalendarRemoteDataSource,
    private val metaRepository: MetaRepository,
    private val authManager: AuthManager,
    profileManager: ProfileManager,
    libraryRepository: LibraryRepository,
    watchProgressRepository: WatchProgressRepository,
    private val cwEnrichmentCache: ContinueWatchingEnrichmentCache
) {
    private data class Loaded(val key: String, val snapshot: CalendarSnapshot)
    private data class FollowSources(
        val library: List<LibraryEntry>,
        val progress: List<WatchProgress>,
        val watched: List<WatchedItem>,
        val seeds: List<WatchProgress>
    )
    private data class SyncScope(val key: String, val profileId: Int, val account: Boolean)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val loadMutex = Mutex()
    private val loaded = MutableStateFlow<Loaded?>(null)
    private val requests = Channel<Unit>(Channel.CONFLATED)
    private val pendingLock = Any()
    private var pendingAll = false
    private val pendingIds = HashSet<String>()
    private val fetchPermits = Semaphore(CALENDAR_FETCH_CONCURRENCY)
    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()
    private val _completedRefreshes = MutableStateFlow(0)
    val completedRefreshes: StateFlow<Int> = _completedRefreshes.asStateFlow()

    private val syncScope: Flow<SyncScope> = combine(
        authManager.authState,
        profileManager.activeProfileId
    ) { auth, profileId ->
        when (auth) {
            is AuthState.FullAccount -> SyncScope("${auth.userId}_p$profileId", profileId, account = true)
            AuthState.SignedOut -> SyncScope("local_p$profileId", profileId, account = false)
            AuthState.Loading -> null
        }
    }.filterNotNull().distinctUntilChanged()

    private val snapshots: Flow<CalendarSnapshot> = syncScope.flatMapLatest { current ->
        flow {
            ensureLoaded(current.key)
            emitAll(loaded.mapNotNull { state -> state?.takeIf { it.key == current.key }?.snapshot })
        }
    }

    private data class PremiereWatchedRef(
        val contentId: String,
        val normalizedTitle: String,
        val releaseStartYear: Int? = null
    )

    val premiereTargets: Flow<List<CalendarTarget>> = combine(
        libraryRepository.libraryItems,
        watchProgressRepository.allProgress
            .map { progress ->
                progress.asSequence()
                    .filter { it.contentType.isEpisodic() && (it.isInProgress() || it.isCompleted()) && it.season != 0 }
                    .mapTo(HashSet()) { PremiereWatchedRef(it.contentId, normalizePremiereTitle(it.name)) }
            }
            .distinctUntilChanged(),
        watchProgressRepository.watchedItems
            .map { watched ->
                watched.asSequence()
                    .filter { it.contentType.isEpisodic() && it.season != 0 }
                    .mapTo(HashSet()) {
                        PremiereWatchedRef(
                            contentId = it.contentId,
                            normalizedTitle = normalizePremiereTitle(it.title),
                            releaseStartYear = releaseStartYear(it.releaseInfo)
                        )
                    }
            }
            .distinctUntilChanged(),
        watchProgressRepository.observeNextUpSeeds()
            .map { seeds ->
                seeds.asSequence()
                    .filter { it.contentType.isEpisodic() && it.season != 0 }
                    .mapTo(HashSet()) { PremiereWatchedRef(it.contentId, normalizePremiereTitle(it.name)) }
            }
            .distinctUntilChanged()
    ) { library, progressRefs, watchedRefs, seedRefs ->
        val currentYear = Year.now().value
        val siblings = watchProgressRepository.getShowIdSiblings()
        val watchedContentIds = HashSet<String>(progressRefs.size + watchedRefs.size + seedRefs.size)
        val watchedIdsByTitle = HashMap<String, MutableList<Set<String>>>()
        fun collect(refs: Set<PremiereWatchedRef>) {
            for (ref in refs) {
                val ids = validSiblingIds(ref.contentId, siblings)
                watchedContentIds += ids
                val eligibleForTitleFallback = ref.normalizedTitle.isNotEmpty() &&
                    (ref.releaseStartYear == null || ref.releaseStartYear >= currentYear - 1)
                if (eligibleForTitleFallback) {
                    watchedIdsByTitle.getOrPut(ref.normalizedTitle) { ArrayList() }.add(ids)
                }
            }
        }
        collect(progressRefs)
        collect(watchedRefs)
        collect(seedRefs)
        calendarPremiereCandidates(
            library = library,
            progressContentIds = watchedContentIds,
            watchedEpisodes = watchProgressRepository.getWatchedShowEpisodes(),
            siblings = siblings,
            isDropped = watchProgressRepository::isDroppedShow,
            currentYear = currentYear,
            watchedIdsByTitle = watchedIdsByTitle
        )
    }.distinctUntilChanged()
        .shareIn(scope, SharingStarted.WhileSubscribed(TARGETS_SHARE_TIMEOUT_MS), replay = 1)

    private val upcomingIds: Flow<Set<String>> = combine(
        snapshots.map { snapshot ->
            val nowMs = System.currentTimeMillis()
            snapshot.series.asSequence()
                .filter { series ->
                    series.episodes.any { episode ->
                        (parseEpisodeReleaseInstant(episode.released)?.toEpochMilli() ?: 0L) > nowMs
                    }
                }
                .mapTo(HashSet()) { it.contentId }
        },
        cwEnrichmentCache.snapshotVersion.map {
            cwEnrichmentCache.getNextUpSnapshot().asSequence()
                .filterNot { it.hasAired }
                .mapTo(HashSet()) { it.contentId }
        }
    ) { stored, continueWatching -> stored + continueWatching }
        .distinctUntilChanged()

    val targets: Flow<List<CalendarTarget>> = combine(
        combine(
            libraryRepository.libraryItems,
            watchProgressRepository.allProgress,
            watchProgressRepository.watchedItems,
            watchProgressRepository.observeNextUpSeeds()
        ) { library, progress, watched, seeds -> FollowSources(library, progress, watched, seeds) },
        premiereTargets,
        upcomingIds
    ) { sources, premieres, upcoming ->
        val siblings = watchProgressRepository.getShowIdSiblings()
        val followed = calendarTargets(
            sources.library,
            sources.progress,
            System.currentTimeMillis(),
            watchProgressRepository::isDroppedShow,
            sources.watched,
            sources.seeds,
            siblings,
            upcoming
        )
        val followedIds = followed.flatMapTo(HashSet()) { validSiblingIds(it.contentId, siblings) }
        followed + premieres.filter { premiere ->
            validSiblingIds(premiere.contentId, siblings).none { it in followedIds }
        }
    }.distinctUntilChanged()
        .shareIn(scope, SharingStarted.WhileSubscribed(TARGETS_SHARE_TIMEOUT_MS), replay = 1)

    val series: Flow<List<CalendarSeries>> = combine(snapshots, targets) { snapshot, targets ->
        val byId = snapshot.series.associateBy { it.contentId }
        targets.mapNotNull { byId[it.contentId] }
    }.distinctUntilChanged()

    val premieres: Flow<List<CalendarSeries>> = combine(snapshots, premiereTargets) { snapshot, candidates ->
        val byId = snapshot.series.associateBy { it.contentId }
        candidates.mapNotNull { byId[it.contentId] }
    }.distinctUntilChanged()

    val premiereRefreshIds: Flow<Set<String>> = combine(snapshots, premiereTargets) { snapshot, candidates ->
        val byId = snapshot.series.associateBy { it.contentId }
        val nowMs = System.currentTimeMillis()
        candidates.asSequence()
            .filter { target ->
                needsPremiereCheck(byId[target.contentId], nowMs) &&
                    isCalendarDue(byId[target.contentId], snapshot.retries[target.contentId]?.retryAt, nowMs)
            }
            .mapTo(HashSet()) { it.contentId }
    }.distinctUntilChanged()

    init {
        scope.launch {
            for (request in requests) {
                val only = synchronized(pendingLock) {
                    val scoped = if (pendingAll) null else pendingIds.toSet()
                    pendingAll = false
                    pendingIds.clear()
                    scoped
                }
                if (only != null && only.isEmpty()) continue
                try {
                    runRefresh(only)
                } catch (error: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    logFailure("Calendar refresh cancelled", error)
                } catch (error: Exception) {
                    logFailure("Calendar refresh failed", error)
                } finally {
                    _isRefreshing.value = false
                    _completedRefreshes.value += 1
                }
            }
        }
    }

    fun refresh() {
        synchronized(pendingLock) { pendingAll = true }
        requests.trySend(Unit)
    }

    suspend fun expireAll() {
        val current = withTimeoutOrNull(SOURCE_WAIT_MS) { syncScope.first() } ?: return
        val snapshot = ensureLoaded(current.key)
        save(
            current.key,
            snapshot.copy(series = snapshot.series.map { it.copy(nextRefreshAt = 0L) }, retries = emptyMap())
        )
    }

    fun refresh(only: Set<String>) {
        if (only.isEmpty()) return
        synchronized(pendingLock) { pendingIds += only }
        requests.trySend(Unit)
    }

    private suspend fun runRefresh(only: Set<String>?) {
        val current = withTimeoutOrNull(SOURCE_WAIT_MS) { syncScope.first() } ?: return
        var snapshot = ensureLoaded(current.key)
        if (only != null) {
            val scoped = withTimeoutOrNull(SOURCE_WAIT_MS) { targets.first() }
                ?.filter { it.contentId in only }
                ?: return
            val byId = snapshot.series.associateBy { it.contentId }
            val nowMs = System.currentTimeMillis()
            if (scoped.none { isCalendarDue(byId[it.contentId], snapshot.retries[it.contentId]?.retryAt, nowMs) }) return
        }
        _isRefreshing.value = true
        if (current.account) snapshot = pullRemote(current, snapshot)

        val tracked = withTimeoutOrNull(SOURCE_WAIT_MS) { targets.first() } ?: return
        val startedAt = System.currentTimeMillis()
        val byId = snapshot.series.associateBy { it.contentId }
        val due = tracked.filter { target ->
            (only == null || target.contentId in only) &&
                isCalendarDue(byId[target.contentId], snapshot.retries[target.contentId]?.retryAt, startedAt)
        }

        for (batch in due.chunked(CALENDAR_FETCH_BATCH_SIZE)) {
            if (syncScope.first() != current) return
            val results = coroutineScope {
                batch.map { target ->
                    async {
                        fetchPermits.withPermit {
                            PlayerSessionTracker.isSessionOpen.first { open -> !open }
                            target to metaRepository.getEpisodeSchedule(target.contentType, target.contentId)
                        }
                    }
                }.awaitAll()
            }
            snapshot = snapshot.withResults(results, System.currentTimeMillis())
            save(current.key, snapshot)
        }

        if (current.account && snapshot.pending.isNotEmpty()) snapshot = pushPending(current, snapshot)
        save(current.key, snapshot.pruned(tracked.mapTo(HashSet()) { it.contentId }, System.currentTimeMillis()))
    }

    private suspend fun pullRemote(current: SyncScope, snapshot: CalendarSnapshot): CalendarSnapshot {
        val rows = try {
            remote.pull(current.profileId, calendarPullSince(snapshot.cursor))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            logFailure("Calendar pull failed", error)
            return snapshot
        }
        val merged = snapshot.withRemote(rows)
        save(current.key, merged)
        return merged
    }

    private suspend fun pushPending(current: SyncScope, snapshot: CalendarSnapshot): CalendarSnapshot {
        val rows = snapshot.series.filter { it.contentId in snapshot.pending }
        return try {
            remote.push(current.profileId, rows)
            snapshot.copy(pending = emptySet()).also { save(current.key, it) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            logFailure("Calendar push failed", error)
            snapshot
        }
    }

    private fun logFailure(message: String, error: Exception) {
        when (error) {
            is PostgrestRestException -> Log.w(TAG, "$message: code=${error.code} status=${error.statusCode}")
            is RestException -> Log.w(TAG, "$message: status=${error.statusCode}")
            else -> Log.w(TAG, "$message: ${error.javaClass.simpleName}")
        }
    }

    private suspend fun ensureLoaded(key: String): CalendarSnapshot = loadMutex.withLock {
        loaded.value?.takeIf { it.key == key }?.snapshot
            ?: store.read(key).also { loaded.value = Loaded(key, it) }
    }

    private suspend fun save(key: String, snapshot: CalendarSnapshot) {
        val changed = loadMutex.withLock {
            val previous = loaded.value
            when {
                previous == null || previous.key != key -> true
                previous.snapshot == snapshot -> false
                else -> {
                    loaded.value = Loaded(key, snapshot)
                    true
                }
            }
        }
        if (changed) store.write(key, snapshot)
    }
}
