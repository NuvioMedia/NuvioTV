package com.nuvio.tv.core.sync

import android.os.SystemClock
import android.util.Log
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.core.di.StartupSyncScope
import com.nuvio.tv.core.plugin.PluginManager
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.ContinueWatchingEnrichmentCache
import com.nuvio.tv.data.local.StartupSyncPreferences
import com.nuvio.tv.data.local.effectivePluginProfileId
import com.nuvio.tv.data.local.WatchProgressPreferences
import com.nuvio.tv.data.repository.AddonRepositoryImpl
import com.nuvio.tv.data.repository.LibraryRepositoryImpl
import com.nuvio.tv.data.repository.WatchProgressRepositoryImpl
import com.nuvio.tv.domain.model.AccountSession
import com.nuvio.tv.domain.model.AuthState
import com.nuvio.tv.domain.model.LibrarySourceMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

private const val TAG = "StartupSyncService"
private const val FORCE_RESYNC_MIN_INTERVAL_MS = 30_000L
private const val FULL_STARTUP_PULL_TTL_MS = 6 * 60 * 60 * 1000L
private const val FOREGROUND_ACTIVITY_PULL_DELAY_MS = 2_500L
private const val FOREGROUND_ACTIVITY_PULL_MIN_INTERVAL_MS = 2 * 60_000L
private const val FOREGROUND_PANEL_PULL_MIN_INTERVAL_MS = 15 * 60_000L
private const val PERIODIC_SURFACE_PULL_INTERVAL_MS = 15 * 60_000L

private enum class StartupPullOutcome { COMPLETE, SUPERSEDED, INCOMPLETE }

internal data class SurfacePullFreshness(
    val key: String? = null,
    val pulledAtMs: Long = 0L
) {
    fun isRecent(candidateKey: String, nowMs: Long, minIntervalMs: Long): Boolean {
        return key == candidateKey &&
            pulledAtMs > 0L &&
            nowMs >= pulledAtMs &&
            nowMs - pulledAtMs < minIntervalMs
    }
}

/**
 * Drops Continue Watching snapshot entries of [profileId] whose watch progress no longer exists.
 * Reads and writes target [profileId] explicitly, so a profile switch while the sync runs cannot
 * filter or overwrite the snapshots of the profile that became active. The cache filters under one
 * lock, so a snapshot the Home pipeline saves meanwhile is not overwritten with older rows.
 */
internal suspend fun evictDeletedContinueWatchingSnapshots(
    profileId: Int,
    watchProgressPreferences: WatchProgressPreferences,
    cwEnrichmentCache: ContinueWatchingEnrichmentCache
) {
    val currentContentIds = watchProgressPreferences.getAllRawEntries(profileId)
        .values.mapTo(mutableSetOf()) { it.contentId }
    cwEnrichmentCache.retainSnapshotEntries(profileId, currentContentIds)
}

@Singleton
class StartupSyncService @Inject constructor(
    private val authManager: AuthManager,
    private val pluginSyncService: PluginSyncService,
    private val addonSyncService: AddonSyncService,
    private val collectionSyncService: CollectionSyncService,
    private val homeCatalogSettingsSyncService: HomeCatalogSettingsSyncService,
    private val watchProgressSyncService: WatchProgressSyncService,
    private val librarySyncService: LibrarySyncService,
    private val watchedItemsSyncService: WatchedItemsSyncService,
    private val profileSettingsSyncService: ProfileSettingsSyncService,
    private val providerCredentialSyncService: ProviderCredentialSyncService,
    private val profileSyncService: ProfileSyncService,
    private val pluginManager: PluginManager,
    private val addonRepository: AddonRepositoryImpl,
    private val watchProgressRepository: WatchProgressRepositoryImpl,
    private val libraryRepository: LibraryRepositoryImpl,
    private val watchProgressPreferences: WatchProgressPreferences,
    private val profileManager: ProfileManager,
    private val startupSyncPreferences: StartupSyncPreferences,
    private val cwEnrichmentCache: ContinueWatchingEnrichmentCache,
    @param:StartupSyncScope private val scope: CoroutineScope
) {
    private val startupPulls = StartupPullScheduler(scope, ::activeProfileIdFor, ::runStartupPull)
    @Volatile private var activityPullJob: Job? = null
    private var periodicSurfacePullJob: Job? = null
    private val pluginStartupRefreshStarted = java.util.concurrent.atomic.AtomicBoolean(false)
    private val pluginSyncGenerationLock = Any()
    private var pluginSyncGeneration = 0
    private val pluginSyncScheduler = PluginSyncScheduler(
        scope = scope,
        onReplace = {
            synchronized(pluginSyncGenerationLock) { pluginSyncGeneration++ }
        },
        currentGeneration = {
            synchronized(pluginSyncGenerationLock) { pluginSyncGeneration }
        }
    ) { profileId, generation ->
        pullPlugins(profileId, generation)
    }
    private data class CompletedPull(val key: String, val includedSettings: Boolean, val atMs: Long)

    @Volatile private var lastPull: CompletedPull? = null
    @Volatile private var activityPullFreshness = SurfacePullFreshness()
    @Volatile private var foregroundPanelPullJob: Job? = null
    @Volatile private var foregroundPanelPullFreshness = SurfacePullFreshness()
    @Volatile
    private var forceSyncRequested: Boolean = false
    @Volatile
    private var forceSyncIncludesProfileSettings: Boolean = true

    init {
        scope.launch {
            profileManager.activeProfileReady.first { ready -> ready }
            if (authManager.authState.first { it !is AuthState.Loading } !is AuthState.FullAccount) {
                refreshPluginRepositoriesOnce()
            }
        }
        scope.launch {
            authManager.authState.collect { state ->
                when (state) {
                    is AuthState.FullAccount -> {
                        val force = forceSyncRequested
                        val includeProfileSettings = if (force) forceSyncIncludesProfileSettings else true
                        val started = scheduleStartupPull(
                            session = state.session,
                            force = force,
                            includeProfileSettings = includeProfileSettings
                        )
                        if (force && started) forceSyncRequested = false
                    }
                    is AuthState.SignedOut -> {
                        startupPulls.cancel()
                        activityPullJob?.cancel()
                        activityPullJob = null
                        foregroundPanelPullJob?.cancel()
                        foregroundPanelPullJob = null
                        periodicSurfacePullJob?.cancel()
                        periodicSurfacePullJob = null
                        pluginSyncScheduler.cancel()
                        lastPull = null
                        activityPullFreshness = SurfacePullFreshness()
                        foregroundPanelPullFreshness = SurfacePullFreshness()
                        forceSyncRequested = false
                        forceSyncIncludesProfileSettings = true
                    }
                    is AuthState.Loading -> {
                        if (startupPulls.isBusy) lastPull = null
                    }
                }
            }
        }
    }

    fun startPeriodicSurfacePulls() {
        if (periodicSurfacePullJob?.isActive == true) return
        periodicSurfacePullJob = scope.launch {
            while (true) {
                delay(PERIODIC_SURFACE_PULL_INTERVAL_MS)
                scheduleActivityPull(reason = "periodic")
            }
        }
    }

    fun stopPeriodicSurfacePulls() {
        periodicSurfacePullJob?.cancel()
        periodicSurfacePullJob = null
    }

    fun requestSyncNow(includeProfileSettings: Boolean = true) {
        forceSyncRequested = true
        forceSyncIncludesProfileSettings = forceSyncIncludesProfileSettings || includeProfileSettings
        when (val state = authManager.authState.value) {
            is AuthState.FullAccount -> {
                val started = scheduleStartupPull(
                    session = state.session,
                    force = true,
                    includeProfileSettings = includeProfileSettings
                )
                if (started) forceSyncRequested = false
            }
            else -> Unit
        }
    }

    /**
     * Pulls [profileId]'s watch progress after Nuvio Sync became its progress source. [requestSyncNow]
     * does not fit here: it applies the cloud profile settings first, and those still name the previous
     * source until the new one is pushed. It is also skipped shortly after another full pull, and the
     * progress cleared for the previous source would stay missing until the next one.
     */
    fun requestWatchProgressPull(profileId: Int) {
        if (authManager.authState.value !is AuthState.FullAccount) return
        scope.launch {
            syncWatchProgressSnapshot(
                profileId = profileId,
                pushUnsynced = true,
                failureMessage = "Failed to pull watch progress after a source change"
            )
        }
    }

    fun requestForegroundSync() {
        scheduleActivityPull(
            reason = "foreground",
            delayMs = FOREGROUND_ACTIVITY_PULL_DELAY_MS,
            minIntervalMs = FOREGROUND_ACTIVITY_PULL_MIN_INTERVAL_MS
        )
        scheduleForegroundPanelPull()
    }

    /** In-app navigation never resumes the activity, so it asks for the same throttled pull. */
    fun requestNavigationSync() {
        scheduleActivityPull(
            reason = "navigation",
            delayMs = FOREGROUND_ACTIVITY_PULL_DELAY_MS,
            minIntervalMs = FOREGROUND_ACTIVITY_PULL_MIN_INTERVAL_MS
        )
    }

    /**
     * Pulls the panel-owned data (addons, profile settings, home catalog settings) when the app
     * comes back to the foreground, so changes made from the web panel are applied without a
     * cold start. Throttled per profile so a simple return does not trigger a pull every time.
     */
    private fun scheduleForegroundPanelPull() {
        val state = authManager.authState.value as? AuthState.FullAccount ?: return
        val key = pullKey(state.session)
        val now = SystemClock.elapsedRealtime()
        if (
            startupPulls.isBusy ||
            foregroundPanelPullJob?.isActive == true ||
            foregroundPanelPullFreshness.isRecent(key, now, FOREGROUND_PANEL_PULL_MIN_INTERVAL_MS)
        ) {
            return
        }

        foregroundPanelPullJob = scope.launch {
            delay(FOREGROUND_ACTIVITY_PULL_DELAY_MS)
            val currentState = authManager.authState.value as? AuthState.FullAccount ?: return@launch
            // The full startup pull already covers these surfaces.
            if (pullKey(currentState.session) != key || startupPulls.isBusy) return@launch
            val profileId = profileManager.activeProfileId.value
            Log.d(TAG, "Foreground panel sync started profile=$profileId")
            val succeeded = coroutineScope {
                val addons = async { pullRealtimeAddons(profileId) }
                val profileSettings = async {
                    profileSettingsSyncService.pullCurrentProfileFromRemote()
                        .onSuccess { applied ->
                            Log.d(TAG, "Foreground profile settings pull completed profile=$profileId applied=$applied")
                        }
                        .onFailure { error ->
                            Log.e(TAG, "Foreground profile settings pull failed profile=$profileId", error)
                        }
                        .isSuccess
                }
                val homeCatalogs = async {
                    homeCatalogSettingsSyncService.pullFromRemote(profileId)
                        .onSuccess { applied ->
                            Log.d(TAG, "Foreground home catalog pull completed profile=$profileId applied=$applied")
                        }
                        .onFailure { error ->
                            Log.e(TAG, "Foreground home catalog pull failed profile=$profileId", error)
                        }
                        .isSuccess
                }
                addons.await() && profileSettings.await() && homeCatalogs.await()
            }
            if (succeeded) {
                foregroundPanelPullFreshness = SurfacePullFreshness(
                    key = key,
                    pulledAtMs = SystemClock.elapsedRealtime()
                )
            }
            Log.d(TAG, "Foreground panel sync completed profile=$profileId succeeded=$succeeded")
        }
    }

    private val _manualAddonRefreshes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Emits after a manual addon refresh, so screens holding catalogs can re-request them. */
    val manualAddonRefreshes: SharedFlow<Unit> = _manualAddonRefreshes.asSharedFlow()

    fun requestAddonSyncNow() {
        val profileId = profileManager.activeProfileId.value
        Log.d(TAG, "Manual addon sync enqueued for profile $profileId")
        scope.launch {
            Log.d(TAG, "Manual addon sync starting for profile $profileId")

            addonRepository.isSyncingFromRemote = true
            try {
                val remote = addonSyncService.getRemoteAddons(profileId).getOrThrow()
                if (addonRepository.reconcileWithRemoteAddonUrls(remote)?.applied != true) return@launch
                Log.d(TAG, "Manual addon sync pulled ${remote.urls.size} addons for profile $profileId")
            } catch (e: Exception) {
                Log.e(TAG, "Manual addon sync failed for profile $profileId", e)
            } finally {
                addonRepository.isSyncingFromRemote = false
                // The user asked for a refresh, so let screens holding catalogs re-request them
                // even when the addon list itself came back unchanged.
                _manualAddonRefreshes.tryEmit(Unit)
            }
        }
    }

    fun requestRealtimeSurfacePull(profileId: Int, surface: String) {
        if (!authManager.isAuthenticated) return
        if (surface != "profiles" && profileManager.activeProfileId.value != profileId) {
            Log.d(TAG, "Ignoring realtime surface=$surface for inactive profile $profileId")
            return
        }

        scope.launch {
            Log.i(TAG, "Realtime surface pull requested profile=$profileId surface=$surface")
            when (surface) {
                "addons" -> pullRealtimeAddons(profileId)
                "plugins" -> enqueuePluginSync()
                "library" -> pullNuvioLibrary(profileId)
                "watch_progress" -> {
                    syncWatchProgressDelta(
                        profileId = profileId,
                        pushUnsynced = false,
                        failureMessage = "Realtime watch progress pull failed"
                    )
                }
                "watched_items" -> {
                    if (watchProgressSyncService.shouldUseSupabaseWatchProgressSync(profileId)) {
                        pullWatchedItemsDelta(profileId = profileId, pushUnsynced = false)
                    } else {
                        watchProgressRepository.hasCompletedInitialWatchedItemsPull = true
                    }
                }
                "profile_settings" -> {
                    profileSettingsSyncService.pullCurrentProfileFromRemote()
                        .onSuccess { applied ->
                            Log.d(TAG, "Realtime profile settings pull completed profile=$profileId applied=$applied")
                        }
                        .onFailure { error ->
                            Log.e(TAG, "Realtime profile settings pull failed profile=$profileId", error)
                        }
                }
                "provider_credentials" -> {
                    providerCredentialSyncService.syncFromRemote(profileId)
                        .onSuccess { applied ->
                            Log.d(TAG, "Realtime provider credential pull completed profile=$profileId applied=$applied")
                        }
                        .onFailure { error ->
                            Log.e(TAG, "Realtime provider credential pull failed profile=$profileId", error)
                        }
                }
                "collections" -> {
                    collectionSyncService.pullFromRemote(profileId)
                        .onSuccess { applied ->
                            Log.d(TAG, "Realtime collections pull completed profile=$profileId applied=$applied")
                        }
                        .onFailure { error ->
                            Log.e(TAG, "Realtime collections pull failed profile=$profileId", error)
                        }
                }
                "home_catalog_settings" -> {
                    homeCatalogSettingsSyncService.pullFromRemote(profileId)
                        .onSuccess { applied ->
                            Log.d(TAG, "Realtime home catalog settings pull completed profile=$profileId applied=$applied")
                        }
                        .onFailure { error ->
                            Log.e(TAG, "Realtime home catalog settings pull failed profile=$profileId", error)
                        }
                }
                "profiles" -> {
                    profileSyncService.pullFromRemote(force = true)
                        .onSuccess { profiles ->
                            Log.d(TAG, "Realtime profiles pull completed count=${profiles.size}")
                        }
                        .onFailure { error ->
                            Log.e(TAG, "Realtime profiles pull failed", error)
                        }
                }
                else -> Log.w(TAG, "Unknown realtime sync surface=$surface profile=$profileId")
            }
        }
    }

    private fun scheduleActivityPull(
        reason: String,
        delayMs: Long = 0L,
        minIntervalMs: Long = 0L
    ): Boolean {
        val state = authManager.authState.value as? AuthState.FullAccount ?: return false
        val key = pullKey(state.session)
        val now = SystemClock.elapsedRealtime()
        if (startupPulls.isBusy || activityPullJob?.isActive == true) return false
        if (activityPullFreshness.isRecent(key, now, minIntervalMs)) return false

        activityPullJob = scope.launch {
            if (delayMs > 0L) delay(delayMs)
            val currentState = authManager.authState.value as? AuthState.FullAccount ?: return@launch
            if (pullKey(currentState.session) != key || startupPulls.isBusy) return@launch
            val profileId = profileManager.activeProfileId.value
            Log.d(TAG, "Activity sync started profile=$profileId reason=$reason")
            val succeeded = coroutineScope {
                val watchState = async { pullPeriodicWatchState() }
                val library = async { pullPeriodicLibrary() }
                watchState.await() && library.await()
            }
            if (succeeded) {
                activityPullFreshness = SurfacePullFreshness(
                    key = key,
                    pulledAtMs = SystemClock.elapsedRealtime()
                )
            }
            Log.d(TAG, "Activity sync completed profile=$profileId reason=$reason succeeded=$succeeded")
        }
        return true
    }

    private suspend fun pullPeriodicWatchState(): Boolean {
        if (authManager.authState.value !is AuthState.FullAccount) return false

        val profileId = profileManager.activeProfileId.value
        val shouldUseSupabaseWatchProgressSync = watchProgressSyncService.shouldUseSupabaseWatchProgressSync(profileId)
        Log.d(
            TAG,
            "Periodic watch state pull: profile=$profileId shouldUseSupabaseWatchProgressSync=$shouldUseSupabaseWatchProgressSync"
        )

        if (shouldUseSupabaseWatchProgressSync) {
            val watchedItemsSucceeded = pullWatchedItemsDelta(profileId)
            val watchProgressSucceeded = syncWatchProgressDelta(
                profileId = profileId,
                pushUnsynced = true,
                failureMessage = "Periodic watch progress pull failed"
            ).isSuccess
            return watchedItemsSucceeded && watchProgressSucceeded
        } else {
            watchProgressRepository.hasCompletedInitialPull = true
            watchProgressRepository.hasCompletedInitialWatchedItemsPull = true
            Log.d(TAG, "Skipping periodic Supabase watch state pull for profile $profileId because a tracking provider is active")
            return true
        }
    }

    private suspend fun pullPeriodicLibrary(): Boolean {
        if (authManager.authState.value !is AuthState.FullAccount) return false

        val profileId = profileManager.activeProfileId.value
        Log.d(TAG, "Periodic library pull requested profile=$profileId")
        return pullNuvioLibrary(profileId)
    }

    private fun pullKey(session: AccountSession): String = session.pullKey(profileManager.activeProfileId.value)

    private fun scheduleStartupPull(
        session: AccountSession,
        force: Boolean = false,
        includeProfileSettings: Boolean = true
    ): Boolean {
        val request = StartupPull(session, profileManager.activeProfileId.value, force, includeProfileSettings)
        val key = request.key
        val now = SystemClock.elapsedRealtime()
        val previous = lastPull
        val sameKey = previous?.key == key
        val coversProfileSettings = !includeProfileSettings || previous?.includedSettings == true
        if (!force && sameKey && coversProfileSettings) {
            return false
        }
        if (
            force &&
            sameKey &&
            coversProfileSettings &&
            !startupPulls.isBusy &&
            now - previous.atMs < FORCE_RESYNC_MIN_INTERVAL_MS
        ) {
            return false
        }
        return startupPulls.enqueue(request)
    }

    private suspend fun runStartupPull(request: StartupPull): Boolean {
        // The initial StateFlow value is 1 until the persisted profile is loaded.
        profileManager.activeProfileReady.first { it }
        val key = request.key
        activityPullJob?.cancel()
        activityPullJob = null

        val maxAttempts = 3
        var syncCompleted = false
        for (attempt in 1..maxAttempts) {
            if (!isCurrent(request)) return false
            val profiles = profileSyncService.pullFromRemote()
            // Refreshing the list can remove this profile and switch to the primary one.
            if (!coroutineContext.isActive || !isCurrent(request)) return false
            val refreshed = profiles.getOrNull()
            if (request.profileId != 1 && !refreshed.isNullOrEmpty() &&
                refreshed.none { it.id == request.profileId } &&
                profileManager.currentPersistedActiveProfileId() != request.profileId
            ) {
                // Both profile locks have been released. A rapid selection can skip the fallback
                // id entirely, so wait only for the removed id to disappear from the StateFlow.
                val switched = withTimeoutOrNull(ProfileManager.ACTIVE_PROFILE_TIMEOUT_MS) {
                    profileManager.activeProfileId.first { it != request.profileId }
                }
                if (switched == null) startupPulls.observeDelayedFallback(request, profileManager.activeProfileId)
                return false
            }
            val result = profiles.fold(
                onSuccess = { pullRemoteData(request) },
                onFailure = { Result.failure(it) }
            )
            // A rapid switch away and back can leave this key current but its pull incomplete.
            if (!coroutineContext.isActive || !isCurrent(request)) return false
            if (result.getOrNull() == StartupPullOutcome.SUPERSEDED) return false
            // Keep plugins available but allow an immediate retry after a failed settings
            // request or a local addon edit that superseded the response.
            if (result.getOrNull() == StartupPullOutcome.INCOMPLETE) {
                if (lastPull?.key == key) lastPull = null
                break
            }
            if (result.isSuccess) {
                val now = SystemClock.elapsedRealtime()
                lastPull = CompletedPull(key, request.includeProfileSettings, now)
                activityPullFreshness = SurfacePullFreshness(key, now)
                if (request.includeProfileSettings) {
                    foregroundPanelPullFreshness = SurfacePullFreshness(key, now)
                }
                syncCompleted = true
                break
            }

            Log.w(TAG, "Startup sync attempt $attempt failed for key=$key", result.exceptionOrNull())
            if (attempt < maxAttempts) {
                delay(3000)
            }
        }
        if (coroutineContext.isActive) enqueuePluginSync()
        return syncCompleted
    }

    private fun activeProfileIdFor(session: AccountSession): Int? {
        return if (authManager.authState.value.session == session) profileManager.activeProfileId.value else null
    }

    private fun isCurrent(request: StartupPull): Boolean =
        activeProfileIdFor(request.session) == request.profileId

    internal suspend fun restoreProfileSettings(session: AccountSession, profileId: Int) {
        profileSettingsSyncService.pullStartupSettings(session, profileId)
    }

    private suspend fun pullRemoteData(request: StartupPull): Result<StartupPullOutcome> {
        val (session, profileId, force, includeProfileSettings) = request
        val userId = session.userId
        try {
            val syncState = startupSyncPreferences.getState(profileId)
            val previous = lastPull
            val canUseWarmSync = !force &&
                previous?.key == request.key &&
                previous.atMs > 0L &&
                syncState.lastFullPullUserId == userId &&
                syncState.lastFullPullAtMs > 0L &&
                System.currentTimeMillis() - syncState.lastFullPullAtMs < FULL_STARTUP_PULL_TTL_MS &&
                (!includeProfileSettings || syncState.lastFullPullIncludedProfileSettings)

            if (canUseWarmSync) {
                return pullWarmRemoteData(request)
            }

            Log.d(TAG, "Pulling remote data for profile $profileId")
            val completed = pullBroadRemoteData(request) {
                val shouldUseSupabaseWatchProgressSync = watchProgressSyncService.shouldUseSupabaseWatchProgressSync(profileId)
                Log.d(
                    TAG,
                    "Watch progress sync: shouldUseSupabaseWatchProgressSync=$shouldUseSupabaseWatchProgressSync"
                )
                if (shouldUseSupabaseWatchProgressSync) {
                    // Watched items and progress live in separate stores, so they pull side by side.
                    coroutineScope {
                        launch { pullWatchedItemsSnapshot(profileId) }
                        syncWatchProgressSnapshot(
                            profileId = profileId,
                            pushUnsynced = true,
                            failureMessage = "Failed to sync watch progress, continuing"
                        )
                    }
                } else {
                    watchProgressRepository.hasCompletedInitialPull = true
                    watchProgressRepository.hasCompletedInitialWatchedItemsPull = true
                    Log.d(TAG, "Skipping Supabase watched items and watch progress for profile $profileId because a tracking provider is active")
                }
            }
            return Result.success(completed)
        } catch (e: Exception) {
            addonRepository.isSyncingFromRemote = false
            watchProgressRepository.isSyncingFromRemote = false
            libraryRepository.isSyncingFromRemote = false
            Log.e(TAG, "Startup sync failed", e)
            return Result.failure(e)
        }
    }

    private suspend fun pullWarmRemoteData(request: StartupPull): Result<StartupPullOutcome> {
        val profileId = request.profileId
        try {
            Log.d(TAG, "Running warm remote sync for profile $profileId")
            val completed = pullBroadRemoteData(request) {
                val shouldUseSupabaseWatchProgressSync = watchProgressSyncService.shouldUseSupabaseWatchProgressSync(profileId)
                Log.d(
                    TAG,
                    "Warm watch progress sync: shouldUseSupabaseWatchProgressSync=$shouldUseSupabaseWatchProgressSync"
                )
                if (shouldUseSupabaseWatchProgressSync) {
                    coroutineScope {
                        launch { pullWatchedItemsDelta(profileId) }
                        syncWatchProgressDelta(
                            profileId = profileId,
                            pushUnsynced = true,
                            failureMessage = "Failed to sync warm watch progress, continuing"
                        )
                    }
                } else {
                    watchProgressRepository.hasCompletedInitialPull = true
                    watchProgressRepository.hasCompletedInitialWatchedItemsPull = true
                    Log.d(TAG, "Skipping warm Supabase watch progress sync for profile $profileId because a tracking provider is active")
                }
            }
            return Result.success(completed)
        } catch (e: Exception) {
            watchProgressRepository.isSyncingFromRemote = false
            libraryRepository.isSyncingFromRemote = false
            Log.e(TAG, "Warm startup sync failed", e)
            return Result.failure(e)
        }
    }

    private suspend fun pullBroadRemoteData(
        request: StartupPull,
        pullWatchState: suspend () -> Unit
    ): StartupPullOutcome {
        val (session, profileId, _, includeProfileSettings) = request
        val userId = session.userId
        if (!isCurrent(request)) return StartupPullOutcome.SUPERSEDED
        val settingsFailed = includeProfileSettings &&
            profileSettingsSyncService.pullStartupSettings(session, profileId)
                .onSuccess { applied ->
                    Log.d(TAG, "Profile settings blob pull completed for profile $profileId (applied=$applied)")
                }
                .onFailure { e ->
                    Log.e(TAG, "Failed to pull profile settings blob, keeping local settings", e)
                }
                .isFailure
        if (!isCurrent(request)) return StartupPullOutcome.SUPERSEDED

        providerCredentialSyncService.syncFromRemote(profileId)
            .onSuccess { applied ->
                Log.d(TAG, "Provider credential sync completed for profile $profileId applied=$applied")
            }
            .onFailure { error ->
                Log.e(TAG, "Failed to sync provider credentials, keeping local credentials", error)
            }

        if (!isCurrent(request)) return StartupPullOutcome.SUPERSEDED
        var addonsSkipped = false
        val completed = coroutineScope {
            val libraryJob = async {
                if (!isCurrent(request)) return@async false
                val isTrackingLibrary = libraryRepository.sourceMode.first() != LibrarySourceMode.LOCAL
                if (!isCurrent(request)) return@async false
                if (!isTrackingLibrary) {
                    libraryRepository.isSyncingFromRemote = true
                    try {
                        val result = librarySyncService.syncFromRemote(profileId).getOrElse { throw it }
                        if (!isCurrent(request)) return@async false
                        libraryRepository.hasCompletedInitialPull = true
                        Log.d(
                            TAG,
                            "Library sync completed profile=$profileId snapshot=${result.usedSnapshot} " +
                                "upserts=${result.appliedUpserts} deletes=${result.appliedDeletes}"
                        )
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to pull library, continuing with other syncs", e)
                        if (!isCurrent(request)) return@async false
                        libraryRepository.hasCompletedInitialPull = true
                    } finally {
                        libraryRepository.isSyncingFromRemote = false
                    }
                } else {
                    libraryRepository.hasCompletedInitialPull = true
                }
                true
            }

            val addonJob = async {
                if (!isCurrent(request)) return@async false
                addonRepository.isSyncingFromRemote = true
                try {
                    val remote = addonSyncService.getRemoteAddons(profileId).getOrThrow()
                    if (!isCurrent(request)) return@async false
                    val update = addonRepository.reconcileWithRemoteAddonUrls(remote) ?: return@async false
                    addonsSkipped = !update.applied
                    Log.d(TAG, "Addon pull completed for profile $profileId (applied=${update.applied})")
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to pull addons from remote, keeping local cache", e)
                } finally {
                    addonRepository.isSyncingFromRemote = false
                }
                true
            }

            // Watch state needs the provider credentials pulled above and the addon list,
            // which Continue Watching resolves meta through. It does not wait for the
            // library or catalog pulls.
            val watchStateJob = async {
                if (!addonJob.await() || !isCurrent(request)) return@async false
                pullWatchState()
                true
            }

            val collectionJob = async {
                if (!isCurrent(request)) return@async false
                try {
                    collectionSyncService.pullFromRemote(profileId)
                        .onSuccess { applied ->
                            Log.d(TAG, "Collections pull completed for profile $profileId (applied=$applied)")
                        }
                        .onFailure { e ->
                            Log.e(TAG, "Failed to pull collections from remote, keeping local", e)
                        }
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to pull collections from remote", e)
                }
                isCurrent(request)
            }

            val homeCatalogJob = async {
                if (!isCurrent(request)) return@async false
                try {
                    homeCatalogSettingsSyncService.pullFromRemote(profileId)
                        .onSuccess { applied ->
                            Log.d(TAG, "Home catalog settings pull completed for profile $profileId (applied=$applied)")
                        }
                        .onFailure { e ->
                            Log.e(TAG, "Failed to pull home catalog settings from remote, keeping local", e)
                        }
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to pull home catalog settings from remote", e)
                }
                isCurrent(request)
            }

            collectionJob.await() && homeCatalogJob.await() && libraryJob.await() && watchStateJob.await()
        }
        if (!completed || !isCurrent(request)) return StartupPullOutcome.SUPERSEDED
        if (settingsFailed || addonsSkipped) return StartupPullOutcome.INCOMPLETE
        startupSyncPreferences.markFullPull(profileId, userId, includeProfileSettings)
        return StartupPullOutcome.COMPLETE
    }

    /**
     * Plugin reconcile downloads each repository before it returns, so it runs after the
     * startup pull has already published addons and watch state. The same effective profile
     * is pulled once more when a request arrives during the download. A different effective
     * profile cancels that download and starts its own. Profiles that use primary plugins
     * share profile 1.
     */
    private fun enqueuePluginSync() {
        if (!authManager.isAuthenticated) return
        val active = profileManager.activeProfile
        val profileId = effectivePluginProfileId(
            usesPrimaryPlugins = active?.usesPrimaryPlugins == true,
            activeProfileId = profileManager.activeProfileId.value
        )
        pluginSyncScheduler.enqueue(profileId)
    }

    private fun refreshPluginRepositoriesOnce() {
        if (!pluginStartupRefreshStarted.compareAndSet(false, true)) return
        scope.launch { pluginManager.refreshAllRepositories() }
    }

    private suspend fun pullPlugins(profileId: Int, generation: Int) {
        if (!authManager.isAuthenticated) return
        pluginManager.discardPendingSync()
        pluginManager.isSyncingFromRemote = true
        try {
            val remotePlugins = pluginSyncService.getRemoteRepoUrls().getOrElse { throw it }
            pluginManager.reconcileWithRemoteRepoUrls(
                remotePlugins = remotePlugins,
                removeMissingLocal = true
            )
            Log.d(TAG, "Pulled ${remotePlugins.size} plugin repos from remote for profile $profileId")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pull plugins from remote, keeping local cache", e)
        } finally {
            val ownsPull = synchronized(pluginSyncGenerationLock) { pluginSyncGeneration == generation }
            if (ownsPull) {
                pluginManager.isSyncingFromRemote = false
                if (coroutineContext.isActive) {
                    pluginManager.flushPendingSync()
                    refreshPluginRepositoriesOnce()
                } else {
                    pluginManager.discardPendingSync()
                }
            }
        }
    }

    private suspend fun pullNuvioLibrary(profileId: Int): Boolean {
        val isTrackingLibrary = libraryRepository.sourceMode.first() != LibrarySourceMode.LOCAL
        if (isTrackingLibrary) {
            libraryRepository.hasCompletedInitialPull = true
            Log.d(TAG, "Skipping Nuvio library pull for profile $profileId because a tracking library provider is active")
            return true
        }

        libraryRepository.isSyncingFromRemote = true
        return try {
            val result = librarySyncService.syncFromRemote(profileId).getOrElse { throw it }
            libraryRepository.hasCompletedInitialPull = true
            Log.d(
                TAG,
                "Library delta pull completed profile=$profileId snapshot=${result.usedSnapshot} " +
                    "upserts=${result.appliedUpserts} deletes=${result.appliedDeletes}"
            )
            true
        } catch (e: Exception) {
            libraryRepository.hasCompletedInitialPull = true
            Log.e(TAG, "Periodic Nuvio library pull failed profile=$profileId", e)
            false
        } finally {
            libraryRepository.isSyncingFromRemote = false
        }
    }

    private suspend fun pullRealtimeAddons(profileId: Int): Boolean {
        addonRepository.isSyncingFromRemote = true
        return try {
            val remote = addonSyncService.getRemoteAddons(profileId).getOrThrow()
            if (addonRepository.reconcileWithRemoteAddonUrls(remote)?.applied != true) return false
            Log.d(TAG, "Realtime addons pull reconciled ${remote.urls.size} addons for profile $profileId")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Realtime addons pull failed profile=$profileId", e)
            false
        } finally {
            addonRepository.isSyncingFromRemote = false
        }
    }

    private suspend fun pullWatchedItemsDelta(
        profileId: Int,
        pushUnsynced: Boolean = true
    ): Boolean {
        return try {
            Log.d(TAG, "Starting watched items delta sync for profile $profileId")
            val watchedItemsResult = watchedItemsSyncService.syncDeltaFromRemote(profileId).getOrElse { throw it }
            watchProgressRepository.hasCompletedInitialWatchedItemsPull = true
            Log.d(
                TAG,
                "Watched items sync applied ${watchedItemsResult.upsertedItems} upserts and ${watchedItemsResult.deletedItems} deletes (snapshot=${watchedItemsResult.usedSnapshot})"
            )
            if (pushUnsynced && watchedItemsResult.preservedLocalItems) {
                Log.d(TAG, "Detected unsynced watched items, pushing to remote")
                watchedItemsSyncService.pushToRemote(profileId)
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pull watched items, continuing with other syncs", e)
            false
        }
    }

    private suspend fun pullWatchedItemsSnapshot(profileId: Int) {
        try {
            Log.d(TAG, "Starting watched items snapshot sync for profile $profileId")
            val watchedItemsResult = watchedItemsSyncService.syncSnapshotFromRemote(profileId).getOrElse { throw it }
            watchProgressRepository.hasCompletedInitialWatchedItemsPull = true
            Log.d(
                TAG,
                "Watched items snapshot applied ${watchedItemsResult.upsertedItems} upserts and ${watchedItemsResult.deletedItems} deletes (snapshot=${watchedItemsResult.usedSnapshot})"
            )
            if (watchedItemsResult.preservedLocalItems) {
                Log.d(TAG, "Detected unsynced watched items after snapshot, pushing to remote")
                watchedItemsSyncService.pushToRemote(profileId)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pull watched items snapshot, continuing with other syncs", e)
        }
    }

    private suspend fun syncWatchProgressDelta(
        profileId: Int,
        pushUnsynced: Boolean,
        failureMessage: String
    ): Result<Unit> {
        return syncWatchProgressRemote(
            profileId = profileId,
            pushUnsynced = pushUnsynced,
            failureMessage = failureMessage,
            useSnapshot = false
        )
    }

    private suspend fun syncWatchProgressSnapshot(
        profileId: Int,
        pushUnsynced: Boolean,
        failureMessage: String
    ): Result<Unit> {
        return syncWatchProgressRemote(
            profileId = profileId,
            pushUnsynced = pushUnsynced,
            failureMessage = failureMessage,
            useSnapshot = true
        )
    }

    private suspend fun syncWatchProgressRemote(
        profileId: Int,
        pushUnsynced: Boolean,
        failureMessage: String,
        useSnapshot: Boolean
    ): Result<Unit> {
        watchProgressRepository.isSyncingFromRemote = true
        try {
            val syncResult = if (useSnapshot) {
                watchProgressSyncService.syncSnapshotFromRemote(profileId).getOrElse { throw it }
            } else {
                watchProgressSyncService.syncDeltaFromRemote(profileId).getOrElse { throw it }
            }
            watchProgressRepository.hasCompletedInitialPull = true
            Log.d(
                TAG,
                "Watch progress sync applied ${syncResult.upsertedEntries} upserts and ${syncResult.deletedEntries} deletes (snapshot=${syncResult.usedSnapshot})"
            )
            // Evict deleted entries from CW enrichment cache so stale items
            // don't persist on screen via loadContinueWatching() cache restore.
            if (syncResult.deletedEntries > 0) {
                evictDeletedContinueWatchingSnapshots(profileId, watchProgressPreferences, cwEnrichmentCache)
            }
            if (pushUnsynced && syncResult.preservedLocalItems) {
                Log.d(TAG, "Detected unsynced watch progress, pushing to remote")
                watchProgressSyncService.pushToRemote(profileId)
            }
            return Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, failureMessage, e)
            return Result.failure(e)
        } finally {
            watchProgressRepository.isSyncingFromRemote = false
        }
    }
}
