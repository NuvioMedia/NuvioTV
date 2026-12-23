package com.nuvio.tv.data.trakt

import android.os.SystemClock
import android.util.Log
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.tracking.TrackingRefreshGate
import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import com.nuvio.tv.data.repository.TraktAuthService
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID

@Singleton
class TraktSyncRepository internal constructor(
    private val engine: TraktSyncEngine,
    private val storage: TraktSyncStorage,
    private val authService: TraktAuthService,
    private val profileManager: ProfileManager,
    private val elapsedMs: () -> Long
) {
    @Inject
    constructor(
        engine: TraktSyncEngine,
        storage: TraktSyncStorage,
        authService: TraktAuthService,
        profileManager: ProfileManager
    ) : this(engine, storage, authService, profileManager, SystemClock::elapsedRealtime)

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false; explicitNulls = false }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val loadMutex = Mutex()
    private val snapshotMutex = Mutex()
    private val refreshGate = TrackingRefreshGate()
    // Accessed only inside refreshGate. A profile reload must not discard a server deadline.
    private val activityLimits = mutableListOf<ActivityLimit>()
    private val _state = MutableStateFlow(TraktSyncState())
    private val _projection = MutableStateFlow(TraktSnapshotProjection.Empty)
    private var loadedProfileId: Int? = null
    @Volatile
    private var profileGeneration = 0L

    val state: StateFlow<TraktSyncState> = _state.asStateFlow()
    internal val projection: StateFlow<TraktSnapshotProjection> = _projection.asStateFlow()

    init {
        scope.launch {
            profileManager.activeProfileId.collect { profileId ->
                if (loadedProfileId != profileId) {
                    profileGeneration += 1L
                    loadedProfileId = null
                    _state.value = TraktSyncState()
                    _projection.value = TraktSnapshotProjection.Empty
                    loadProfile(profileId)
                }
            }
        }
    }

    suspend fun ensureLoaded() = withContext(Dispatchers.IO) {
        val profileId = profileManager.activeProfileId.value
        if (loadedProfileId != profileId) loadProfile(profileId)
    }

    fun refreshAsync(intent: TrackingRefreshIntent) {
        scope.launch { refresh(intent) }
    }

    suspend fun refresh(intent: TrackingRefreshIntent) = withContext(Dispatchers.IO) {
        ensureLoaded()
        val profileId = profileManager.activeProfileId.value
        val generation = profileGeneration
        val auth = authService.getCurrentAuthState()
        val account = auth.userSlug ?: auth.username
        refreshGate.runIfNeeded(
            profileGeneration = generation,
            shouldRun = {
                val current = _state.value
                auth.isAuthenticated &&
                    isCurrent(profileId, generation) &&
                    !isActivityLimited(profileId, account) &&
                    shouldRunTraktRefresh(
                        intent = intent,
                        lastCheckedAtEpochMs = current.snapshot.lastCheckedAtEpochMs,
                        nowEpochMs = System.currentTimeMillis(),
                        failedAtEpochMs = current.failedAtEpochMs
                    )
            }
        ) {
            refreshSnapshot(profileId, generation, account)
        }
    }

    suspend fun clearCurrentProfile() = withContext(Dispatchers.IO) {
        val profileId = profileManager.activeProfileId.value
        profileGeneration += 1L
        snapshotMutex.withLock {
            storage.remove(profileId)
            if (profileId == profileManager.activeProfileId.value) {
                loadedProfileId = profileId
                _projection.value = TraktSnapshotProjection.Empty
                _state.value = TraktSyncState(hasLoaded = true)
            }
        }
    }

    internal suspend fun commit(receipt: TraktMutationReceipt) = withContext(Dispatchers.IO) {
        ensureLoaded()
        val profileId = profileManager.activeProfileId.value
        val generation = profileGeneration
        snapshotMutex.withLock {
            if (!isCurrent(profileId, generation)) return@withLock
            val current = _state.value
            val snapshot = current.snapshot.applyReceipt(receipt)
            if (snapshot == current.snapshot) return@withLock
            val projection = projectionFor(current.snapshot, snapshot)
            val stored = store(profileId, current.snapshot, snapshot)
            if (isCurrent(profileId, generation)) {
                _projection.value = projection
                _state.value = current.copy(snapshot = stored)
            }
        }
    }

    private suspend fun loadProfile(profileId: Int) = loadMutex.withLock {
        if (loadedProfileId == profileId) return@withLock
        val persisted = storage.load(profileId)
            ?.trim()
            ?.takeIf(String::isNotEmpty)
            ?.let { payload ->
                runCatching { decodeSnapshot(payload) }
                    .onFailure { error -> Log.w(TAG, "Unable to decode Trakt snapshot", error) }
                    .getOrNull()
            }
        val playback = persisted?.let { stored ->
            storage.loadPlayback(profileId)
                ?.trim()
                ?.takeIf(String::isNotEmpty)
                ?.let { payload ->
                    runCatching { decodePlayback(payload) }
                        .onFailure { error -> Log.w(TAG, "Unable to decode Trakt playback", error) }
                        .getOrNull()
                }
                ?.takeIf { it.storageRevision == stored.storageRevision }
        }
        val snapshot = playback?.let { stored ->
            persisted?.copy(
                playback = stored.playback,
                activities = stored.activities,
                lastSyncedAtEpochMs = stored.lastSyncedAtEpochMs,
                lastCheckedAtEpochMs = stored.lastCheckedAtEpochMs
            )
        } ?: persisted ?: TraktSyncSnapshot()
        val projection = buildProjection(snapshot)
        if (profileId == profileManager.activeProfileId.value) {
            loadedProfileId = profileId
            _projection.value = projection
            _state.value = TraktSyncState(snapshot = snapshot, hasLoaded = true)
        }
    }

    private class ActivityLimit(
        val profileId: Int,
        var account: String?,
        val startedMs: Long,
        val delayMs: Long
    )

    private fun isActivityLimited(profileId: Int, account: String?): Boolean {
        if (activityLimits.isEmpty()) return false
        val now = elapsedMs()
        activityLimits.removeAll { now - it.startedMs >= it.delayMs }
        if (account == null) return activityLimits.any { it.profileId == profileId }

        // Device login saves credentials first. Carry the original deadline over once we know the account.
        activityLimits.firstOrNull { it.profileId == profileId && it.account == null }?.account = account
        return activityLimits.any { it.account == account }
    }

    private suspend fun refreshSnapshot(profileId: Int, generation: Long, account: String?) = snapshotMutex.withLock {
        if (!isCurrent(profileId, generation)) return@withLock
        val previous = _state.value
        _state.value = previous.copy(isLoading = true)
        val result = try {
            engine.synchronize(previous.snapshot)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            Log.w(TAG, "Trakt sync failed", error)
            if (error is TraktActivityRateLimit) {
                activityLimits += ActivityLimit(profileId, account, elapsedMs(), error.retryAfterMs)
            }
            if (isCurrent(profileId, generation)) {
                _state.value = previous.copy(
                    isLoading = false,
                    hasLoaded = true,
                    errorMessage = error.message ?: "Unable to sync Trakt",
                    failedAtEpochMs = System.currentTimeMillis()
                )
            }
            return@withLock
        }
        if (!isCurrent(profileId, generation)) return@withLock
        val projection = projectionFor(previous.snapshot, result)
        val stored = store(profileId, previous.snapshot, result)
        if (isCurrent(profileId, generation)) {
            _projection.value = projection
            _state.value = TraktSyncState(snapshot = stored, hasLoaded = true)
        }
    }

    private suspend fun projectionFor(previous: TraktSyncSnapshot, next: TraktSyncSnapshot): TraktSnapshotProjection =
        when {
            !next.hasSameListsAs(previous) -> buildProjection(next)
            next.playback === previous.playback -> _projection.value
            else -> withContext(Dispatchers.Default) { _projection.value.withUpdatedPlayback(next) }
        }

    private suspend fun store(profileId: Int, previous: TraktSyncSnapshot, next: TraktSyncSnapshot): TraktSyncSnapshot {
        if (!next.hasSameListsAs(previous)) {
            val stored = next.copy(storageRevision = UUID.randomUUID().toString())
            storage.save(profileId, encodeSnapshot(stored))
            return stored
        }
        val stored = next.copy(storageRevision = previous.storageRevision)
        if (stored.playback == previous.playback && stored.activities == previous.activities) return stored
        storage.savePlayback(profileId, encodePlayback(stored))
        return stored
    }

    private fun TraktSyncSnapshot.hasSameListsAs(previous: TraktSyncSnapshot): Boolean =
        previous.isInitialized &&
            isInitialized &&
            schemaVersion == previous.schemaVersion &&
            watchedMovies === previous.watchedMovies &&
            watchedShows === previous.watchedShows &&
            droppedShows === previous.droppedShows &&
            ratings === previous.ratings

    private suspend fun encodePlayback(snapshot: TraktSyncSnapshot): String =
        withContext(Dispatchers.Default) {
            json.encodeToString(
                TraktStoredPlayback(
                    storageRevision = snapshot.storageRevision,
                    playback = snapshot.playback,
                    activities = snapshot.activities,
                    lastSyncedAtEpochMs = snapshot.lastSyncedAtEpochMs,
                    lastCheckedAtEpochMs = snapshot.lastCheckedAtEpochMs
                )
            )
        }

    private suspend fun decodePlayback(payload: String): TraktStoredPlayback =
        withContext(Dispatchers.Default) { json.decodeFromString(payload) }

    private fun isCurrent(profileId: Int, generation: Long): Boolean =
        profileId == profileManager.activeProfileId.value && generation == profileGeneration

    private suspend fun buildProjection(snapshot: TraktSyncSnapshot): TraktSnapshotProjection =
        withContext(Dispatchers.Default) { TraktSnapshotProjection.create(snapshot) }

    private suspend fun decodeSnapshot(payload: String): TraktSyncSnapshot =
        withContext(Dispatchers.Default) { json.decodeFromString(payload) }

    private suspend fun encodeSnapshot(snapshot: TraktSyncSnapshot): String =
        withContext(Dispatchers.Default) { json.encodeToString(snapshot) }

    private companion object {
        const val TAG = "TraktSync"
    }
}

@Serializable
private data class TraktStoredPlayback(
    val storageRevision: String? = null,
    val playback: List<TraktSyncPlayback> = emptyList(),
    val activities: TraktSyncActivities? = null,
    val lastSyncedAtEpochMs: Long? = null,
    val lastCheckedAtEpochMs: Long? = null
)
