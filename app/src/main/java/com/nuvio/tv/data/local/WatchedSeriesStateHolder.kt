package com.nuvio.tv.data.local

import android.util.Log
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.nuvio.tv.core.profile.ProfileManager
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Shared holder for fully-watched series IDs derived from the CW pipeline.
 * Updated by HomeViewModel, observed by any screen that needs series watched badges.
 * Persisted per profile so badges appear instantly on cold start.
 *
 * Loads the active profile's ids itself, so a screen opened before Home (e.g. Details after a
 * process restore) works on that profile's saved ids. Readers only ever get the active profile's ids.
 * A load that fails is retried until it lands or the profile changes, and a store that fails or is
 * cancelled under a write (its profile was deleted) does not stop the writes or loads after it.
 *
 * Uses per-series revalidation deadlines instead of a global TTL:
 * - Default: 7 days after last validation
 * - If a known upcoming season release date exists, revalidate at that date
 */
@Singleton
class WatchedSeriesStateHolder internal constructor(
    private val factory: ProfileDataStoreFactory,
    private val profileManager: ProfileManager,
    dispatcher: CoroutineDispatcher
) {
    @Inject
    constructor(
        factory: ProfileDataStoreFactory,
        profileManager: ProfileManager
    ) : this(factory, profileManager, Dispatchers.IO)

    companion object {
        private const val TAG = "WatchedSeriesState"
        private const val FEATURE = "watched_series_cache"
        private val KEY = stringSetPreferencesKey("fully_watched_ids")
        private val REVALIDATE_KEY = stringPreferencesKey("revalidate_after")
        private val VALIDATION_RESET_KEY = intPreferencesKey("validation_reset_version")
        private const val VALIDATION_RESET_VERSION = 1
        private const val DEFAULT_TTL_MS = 7L * 24 * 60 * 60 * 1000 // 7 days
        /** The wait before the holder retries a load of the active profile that did not land; it doubles up to [LOAD_RETRY_MAX_DELAY_MS]. */
        internal const val LOAD_RETRY_INITIAL_DELAY_MS = 500L
        internal const val LOAD_RETRY_MAX_DELAY_MS = 30_000L
    }

    /** A queued DataStore write. [onDropped] runs instead of [run] for an entry the queue drops unrun. */
    private class QueuedWrite(val run: suspend () -> Unit, val onDropped: () -> Unit = {})

    /** Writes made for a profile before its persisted state was loaded, applied on top of it by the load. */
    private data class PendingWrites(
        val addedIds: Set<String> = emptySet(),
        val removedIds: Set<String> = emptySet(),
        val idsCleared: Boolean = false,
        val removedDeadlines: Set<String> = emptySet(),
        val deadlinesCleared: Boolean = false
    )

    /**
     * The in-memory badge ids and revalidation deadlines (contentId → epochMs when a re-check is
     * needed), with the profile they belong to, replaced as one value. [profileId] is null when
     * nothing is held; [loaded] is true once [profileId]'s persisted state has been merged in.
     */
    private data class Memory(
        val profileId: Int? = null,
        val ids: Set<String> = emptySet(),
        val deadlines: Map<String, Long> = emptyMap(),
        val loaded: Boolean = false,
        val pending: PendingWrites = PendingWrites(),
        val optimistic: Map<String, SeriesToggle> = emptyMap()
    )

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val loadMutex = Mutex()
    private val gson = Gson()
    private val memory = MutableStateFlow(Memory())
    // loadMutex serializes reads. The holder lock guards the profile and generation of that read.
    private var loadingProfileId: Int? = null
    private var stateGeneration: Long = 0L
    /** DataStore writes, applied one at a time in the order they were made. */
    private val writes = Channel<QueuedWrite>(Channel.UNLIMITED)

    /** The active profile's ids; another profile's ids are never returned, even right after a switch. */
    val fullyWatchedSeriesIds: StateFlow<Set<String>> = ActiveProfileIds(includePending = true)

    /** Library automation must never persist the result of an unconfirmed poster action. */
    internal val confirmedSeriesIds: StateFlow<Set<String>> = ActiveProfileIds(includePending = false)

    init {
        scope.launch { applyQueuedWrites() }
        scope.launch {
            try {
                followActiveProfile()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Watched series stopped following the active profile: ${e.message}")
            }
        }
    }

    /**
     * Applies the queued writes one at a time. A write that fails is logged and skipped, and so is one
     * whose store throws [CancellationException] because the store's own scope was cancelled (its profile
     * was deleted mid-write): only the cancellation of this loop ends it. If it ends, the queue is closed
     * and whatever is left in it is dropped, so nothing waits on it.
     */
    private suspend fun applyQueuedWrites() {
        try {
            for (write in writes) {
                try {
                    write.run()
                } catch (e: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    Log.w(TAG, "Watched series write cancelled by its store: ${e.message}")
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to store watched series: ${e.message}")
                }
            }
        } finally {
            writes.close()
            while (true) {
                val dropped = writes.tryReceive().getOrNull() ?: break
                dropped.onDropped()
            }
        }
    }

    /**
     * Loads the active profile once it is resolved, and again whenever it is not loaded: after a switch,
     * and after its memory was dropped without a switch this saw (a switch away and back that the
     * active-profile flow conflated, with [clearInMemory] in between). A load that does not land (it
     * failed, or the profile's memory was cleared while it ran) is retried after a delay that doubles up
     * to [LOAD_RETRY_MAX_DELAY_MS], until it lands or another profile becomes active. A load skipped
     * because another profile was active by then waits for [profileId] to be active again: a switch away
     * and back that the combined flow below never saw would otherwise leave [profileId] unloaded, while a
     * switch it does see replaces this wait with the new profile's load.
     */
    private suspend fun followActiveProfile() {
        profileManager.activeProfileReady.first { it }
        combine(profileManager.activeProfileId, memory) { profileId, current ->
            profileId to (current.loaded && current.profileId == profileId)
        }.distinctUntilChanged().collectLatest { (profileId, loaded) ->
            releaseMemoryOfOtherProfile(profileId)
            if (loaded) return@collectLatest
            var retryDelayMs = LOAD_RETRY_INITIAL_DELAY_MS
            while (true) {
                loadFromDisk(profileId)
                if (isLoaded(profileId)) break
                if (!isActive(profileId)) {
                    profileManager.activeProfileId.first { it == profileId }
                    continue
                }
                delay(retryDelayMs)
                retryDelayMs = (retryDelayMs * 2).coerceAtMost(LOAD_RETRY_MAX_DELAY_MS)
            }
        }
    }

    private fun store(profileId: Int) = factory.get(profileId, FEATURE)

    private fun isActive(profileId: Int) = profileManager.activeProfileId.value == profileId

    private fun visibleIds(current: Memory, activeProfileId: Int, includePending: Boolean): Set<String> {
        if (current.profileId != activeProfileId) return emptySet()
        if (!includePending || current.optimistic.isEmpty()) return current.ids
        return current.ids.toMutableSet().apply {
            current.optimistic.forEach { (id, toggle) ->
                if (toggle.watched) add(id) else remove(id)
            }
        }
    }

    // A pending click changes only what readers see. Disk loads and other writers can still
    // update the underlying ids, so failure just reveals the latest value for this series.
    internal class SeriesToggle(val profileId: Int, val id: String, val watched: Boolean)

    @Synchronized
    internal fun beginSeriesToggle(id: String, watched: Boolean, originalId: String? = null): SeriesToggle? {
        val profileId = profileManager.activeProfileId.value
        // The IO collector may still hold the previous profile when the menu opens.
        releaseMemoryOfOtherProfile(profileId)
        val current = claimMemoryFor(profileId) ?: return null
        val ids = setOfNotNull(id, originalId)
        if (ids.any { it in current.optimistic }) return null
        val toggle = SeriesToggle(profileId, id, watched)
        memory.value = current.copy(optimistic = current.optimistic + ids.associateWith { toggle })
        return toggle
    }

    /** A TMDB lookup that failed when opening the menu may succeed on the retry at click time. */
    @Synchronized
    internal fun includeCanonicalId(toggle: SeriesToggle, canonicalId: String): Boolean {
        if (!isCurrent(toggle)) return false
        val current = memory.value
        current.optimistic[canonicalId]?.let { return it === toggle }
        memory.value = current.copy(optimistic = current.optimistic + (canonicalId to toggle))
        return true
    }

    internal fun pendingSeriesToggle(id: String): Flow<Boolean> =
        combine(memory, profileManager.activeProfileId) { current, active ->
            current.profileId == active && id in current.optimistic
        }.distinctUntilChanged()

    internal fun isCurrent(toggle: SeriesToggle): Boolean =
        isActive(toggle.profileId) && memory.value.optimistic[toggle.id] === toggle

    @Synchronized
    internal fun finishSeriesToggle(toggle: SeriesToggle, succeeded: Boolean) {
        val current = memory.value
        if (current.optimistic[toggle.id] !== toggle) return
        val affected = current.optimistic.filterValues { it === toggle }.keys
        val cleared = current.copy(optimistic = current.optimistic - affected)
        if (!succeeded || !isActive(toggle.profileId)) {
            memory.value = cleared
            return
        }
        // An old negative result may have a permanent deadline. Let Home recalculate it
        // from the aired episodes, including when the old deadline is still on disk.
        val ids = if (toggle.watched) current.ids + affected else current.ids - affected
        write(
            cleared, ids, current.deadlines - affected,
            removedDeadlines = if (current.loaded) affected.intersect(current.deadlines.keys) else affected,
            removedIds = if (toggle.watched) emptySet() else affected
        )
    }

    /** The deadlines while they belong to the active profile. */
    private fun activeDeadlines(): Map<String, Long> {
        val current = memory.value
        return if (current.profileId == profileManager.activeProfileId.value) current.deadlines else emptyMap()
    }

    /**
     * [fullyWatchedSeriesIds], written out rather than derived with `stateIn`: [value] is computed from
     * the memory and the active profile on every read, so a reader right after a switch never gets the
     * previous profile's ids, even before any collector has run. A `stateIn` flow would only update once
     * its collector ran. Collectors get the same value, deduplicated, so a write that changes only
     * deadlines emits nothing to them. (Implementing StateFlow needs an opt-in from coroutines 1.9 on.)
     */
    private inner class ActiveProfileIds(private val includePending: Boolean) : StateFlow<Set<String>> {
        override val value: Set<String>
            get() = visibleIds(memory.value, profileManager.activeProfileId.value, includePending)
        override val replayCache: List<Set<String>>
            get() = listOf(value)

        override suspend fun collect(collector: FlowCollector<Set<String>>): Nothing {
            combine(memory, profileManager.activeProfileId) { current, active -> visibleIds(current, active, includePending) }
                .distinctUntilChanged()
                .collect(collector)
            awaitCancellation()
        }
    }

    /** Drops what memory holds for a profile other than [profileId]. */
    @Synchronized
    private fun releaseMemoryOfOtherProfile(profileId: Int) {
        val owner = memory.value.profileId
        if (owner != null && owner != profileId && isActive(profileId)) {
            stateGeneration += 1L
            memory.value = Memory()
        }
    }

    /**
     * Loads [profileId]'s persisted ids into memory, under the writes made for it before the load. Does
     * nothing while [profileId] is not the active profile or once it is loaded.
     *
     * A failure is logged, not thrown, so a caller such as Home's pipeline carries on: its writes are
     * applied on top of the persisted ids once a load lands, and the holder retries its own load of the
     * active profile. Only the caller's own cancellation is passed on; a store cancelled under the read
     * (its profile was being deleted) counts as a failure.
     */
    suspend fun loadFromDisk(profileId: Int = profileManager.activeProfileId.value) {
        try {
            loadPersisted(profileId)
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Watched series load cancelled by its store: ${e.message}")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load watched series: ${e.message}")
        }
    }

    private suspend fun loadPersisted(profileId: Int) {
        if (isLoaded(profileId) || !isActive(profileId)) return
        loadMutex.withLock {
            if (isLoaded(profileId) || !isActive(profileId)) return
            val capturedGeneration = synchronized(this) {
                loadingProfileId = profileId
                stateGeneration
            }
            try {
                // Read only after every write already made has been stored.
                awaitQueuedWrites()
                val persisted: Set<String>
                val loadedRevalidateMap: Map<String, Long>
                if (factory.isProfileDeleted(profileId)) {
                    // Its store is gone, and opening it would create it again: the profile loads as empty.
                    persisted = emptySet()
                    loadedRevalidateMap = emptyMap()
                } else {
                    val prefs = store(profileId).data.first()
                    persisted = prefs[KEY] ?: emptySet()
                    if ((prefs[VALIDATION_RESET_KEY] ?: 0) < VALIDATION_RESET_VERSION) {
                        // Deadlines stored before the reset version are dropped. The queue stores the reset: the
                        // first write to reach the store applies it before its own change (see [enqueueWrite]),
                        // so a deadline written since the read is kept.
                        loadedRevalidateMap = emptyMap()
                        enqueueWrite(profileId) { }
                    } else {
                        loadedRevalidateMap = parseTimestamps(prefs[REVALIDATE_KEY])
                    }
                }
                synchronized(this) {
                    if (stateGeneration != capturedGeneration || isLoaded(profileId)) {
                        return@synchronized
                    }
                    // Another profile became active while the disk read ran; its own load publishes it.
                    if (profileManager.activeProfileId.value != profileId) return@synchronized
                    val current = memory.value
                    memory.value = if (current.profileId != profileId) {
                        // Memory is empty or holds another profile's ids: start from this profile's disk state.
                        Memory(profileId, persisted, loadedRevalidateMap, loaded = true)
                    } else {
                        // Writes for this profile landed before its load: apply them on top of the persisted
                        // state instead of replacing it. Their stored deltas may already be in [persisted];
                        // applying them again changes nothing.
                        val pending = current.pending
                        val baseIds = if (pending.idsCleared) emptySet() else persisted - pending.removedIds
                        val baseDeadlines = if (pending.deadlinesCleared) {
                            emptyMap()
                        } else {
                            loadedRevalidateMap - pending.removedDeadlines
                        }
                        Memory(
                            profileId, baseIds + pending.addedIds, baseDeadlines + current.deadlines,
                            loaded = true, optimistic = current.optimistic
                        )
                    }
                }
            } finally {
                synchronized(this) { loadingProfileId = null }
            }
        }
    }

    /**
     * Waits for [profileId]'s persisted ids or a switch away. Returns true only if the profile is
     * active and loaded, so a switch away and back cannot pass for a successful load.
     *
     * It never loads by itself; it joins the holder's own load of the active profile, which is retried
     * until it lands. So a [profileId] captured before the active profile was resolved (the default 1)
     * is never loaded by mistake: the wait ends when the resolved profile replaces it. While the active
     * profile's store keeps failing, this keeps waiting with the retries; callers wait in a scope that
     * ends with their screen.
     */
    suspend fun awaitLoaded(profileId: Int = profileManager.activeProfileId.value): Boolean {
        combine(memory, profileManager.activeProfileId) { current, active ->
            (current.loaded && current.profileId == profileId) || active != profileId
        }.first { it }
        return isActive(profileId) && isLoaded(profileId)
    }

    private fun isLoaded(profileId: Int): Boolean {
        val current = memory.value
        return current.loaded && current.profileId == profileId
    }

    /**
     * Sets [profileId]'s badge ids. Returns [profileId], or null when the write was dropped because
     * [profileId] is no longer active or the in-memory state belongs to another profile.
     */
    @Synchronized
    fun update(ids: Set<String>, profileId: Int = profileManager.activeProfileId.value): Int? {
        val current = claimMemoryFor(profileId) ?: return null
        write(current, ids, current.deadlines)
        return profileId
    }

    /**
     * Changes [profileId]'s badge ids by [transform], applied to the ids in memory under the lock, so a
     * change computed from a read of the ids cannot drop a write that lands in between. Returns
     * [profileId] when the ids changed; null when the write was dropped, as [update] does, or when
     * [transform] left the ids as they were, so a caller reverts only a change it made.
     */
    @Synchronized
    fun updateIds(
        profileId: Int = profileManager.activeProfileId.value,
        transform: (Set<String>) -> Set<String>
    ): Int? {
        val current = claimMemoryFor(profileId) ?: return null
        val ids = transform(current.ids)
        if (ids == current.ids) return null
        write(current, ids, current.deadlines)
        return profileId
    }

    /**
     * Adds a badge from partial episodes. If the badge changes, Home must re-check the series even
     * when it previously stored a deadline for the removed badge, possibly still on disk only.
     */
    @Synchronized
    fun addIdsWithoutValidation(contentIds: Set<String>, profileId: Int) {
        val current = claimMemoryFor(profileId) ?: return
        val ids = current.ids + contentIds
        if (ids == current.ids) return
        val removedDeadlines = if (current.loaded) contentIds.intersect(current.deadlines.keys) else contentIds
        write(current, ids, current.deadlines - contentIds, removedDeadlines = removedDeadlines)
    }

    /**
     * Clears [profileId]'s stored badge ids, whether or not it is still active or its ids are in
     * memory (e.g. when its progress source changed). The in-memory ids go too while they are its own.
     */
    @Synchronized
    fun clearStoredIds(profileId: Int) {
        val current = memory.value
        val ownsMemory = current.profileId == profileId ||
            (current.profileId == null && profileManager.activeProfileId.value == profileId)
        if (ownsMemory) {
            memory.value = if (current.profileId == profileId) {
                current.copy(
                    ids = emptySet(),
                    optimistic = emptyMap(),
                    pending = current.pending.copy(addedIds = emptySet(), removedIds = emptySet(), idsCleared = true)
                )
            } else {
                Memory(profileId, pending = PendingWrites(idsCleared = true))
            }
        } else if (loadingProfileId == profileId) {
            // No pending clear can be recorded in this memory. Retry the read behind the queued clear.
            stateGeneration += 1L
        }
        enqueueWrite(profileId) { prefs -> prefs[KEY] = emptySet() }
    }

    /**
     * The memory, claimed for [profileId], when a write for [profileId] may change it and [profileId]'s
     * store: the profile is still active and the memory is empty or already its own. A write computed
     * for another profile (e.g. by a pipeline that outlived a switch) is dropped, so it reaches neither
     * the new profile's memory nor its store.
     */
    private fun claimMemoryFor(profileId: Int): Memory? {
        if (profileManager.activeProfileId.value != profileId) return null
        val current = memory.value
        if (current.profileId == profileId) return current
        if (current.profileId != null) return null
        return Memory(profileId).also { memory.value = it }
    }

    /**
     * Replaces [current]'s ids and deadlines and stores what changed as a delta, so a write made before
     * the profile's load changes only what it added or removed. Called with the lock held.
     *
     * Before the load, [current] holds only the ids written since, not the persisted ones. A write then
     * can normally remove only ids added since. A successful explicit unmark supplies [removedIds]
     * so its known aliases are removed even if they are still on disk only.
     */
    private fun write(
        current: Memory,
        ids: Set<String>,
        deadlines: Map<String, Long>,
        removedDeadlines: Set<String> = current.deadlines.keys - deadlines.keys,
        deadlinesCleared: Boolean = false,
        removedIds: Set<String> = current.ids - ids
    ) {
        val profileId = current.profileId ?: return
        val addedIds = ids - current.ids
        val setDeadlines = deadlines.filter { (id, deadline) -> current.deadlines[id] != deadline }
        val pending = if (current.loaded) {
            current.pending
        } else {
            val p = current.pending
            p.copy(
                addedIds = p.addedIds - removedIds + addedIds,
                removedIds = p.removedIds - addedIds + removedIds,
                removedDeadlines = p.removedDeadlines - setDeadlines.keys + removedDeadlines,
                deadlinesCleared = p.deadlinesCleared || deadlinesCleared
            )
        }
        memory.value = current.copy(ids = ids, deadlines = deadlines, pending = pending)
        val idsChanged = addedIds.isNotEmpty() || removedIds.isNotEmpty()
        val deadlinesChanged = setDeadlines.isNotEmpty() || removedDeadlines.isNotEmpty()
        if (!idsChanged && !deadlinesChanged && !deadlinesCleared) return
        enqueueWrite(profileId) { prefs ->
            if (idsChanged) prefs[KEY] = (prefs[KEY].orEmpty() - removedIds) + addedIds
            if (deadlinesCleared) {
                prefs.remove(REVALIDATE_KEY)
            } else if (deadlinesChanged) {
                prefs[REVALIDATE_KEY] = gson.toJson(parseTimestamps(prefs[REVALIDATE_KEY]) - removedDeadlines + setDeadlines)
            }
        }
    }

    private fun enqueueWrite(profileId: Int, transform: (MutablePreferences) -> Unit) {
        writes.trySend(
            QueuedWrite(run = {
                // A deleted profile's store is gone; writing to it would create it again.
                if (!factory.isProfileDeleted(profileId)) {
                    store(profileId).edit { prefs ->
                        // Deadlines stored before the reset version are dropped by the first write to reach
                        // the store, before its own change, never after it.
                        if ((prefs[VALIDATION_RESET_KEY] ?: 0) < VALIDATION_RESET_VERSION) {
                            prefs.remove(REVALIDATE_KEY)
                            prefs[VALIDATION_RESET_KEY] = VALIDATION_RESET_VERSION
                        }
                        transform(prefs)
                    }
                }
            })
        )
    }

    /** Waits until every write queued so far has been applied; returns at once if the queue has stopped. */
    private suspend fun awaitQueuedWrites() {
        val stored = CompletableDeferred<Unit>()
        val queued = writes.trySend(
            QueuedWrite(run = { stored.complete(Unit) }, onDropped = { stored.complete(Unit) })
        )
        if (queued.isFailure) return
        stored.await()
    }

    /**
     * Clear in-memory state only — does NOT touch DataStore on disk. Drops only memory that belongs to a
     * profile other than the active one: a no-op while memory is empty or the active profile's, so it never
     * discards the holder's own load of the active profile (e.g. when a Home that outlived a switch calls it).
     */
    fun clearInMemory() {
        releaseMemoryOfOtherProfile(profileManager.activeProfileId.value)
    }

    /**
     * Update badge IDs and mark the given series as freshly validated.
     * [revalidateAt] allows setting per-series deadlines (e.g. upcoming season premiere).
     * Series not in [revalidateAt] get the default 7-day TTL.
     */
    @Synchronized
    fun updateWithValidation(
        ids: Set<String>,
        validatedIds: Set<String>,
        revalidateAt: Map<String, Long> = emptyMap(),
        profileId: Int = profileManager.activeProfileId.value
    ) {
        val current = claimMemoryFor(profileId) ?: return
        applyValidation(current, ids, validatedIds, revalidateAt)
    }

    private fun applyValidation(
        current: Memory,
        ids: Set<String>,
        validatedIds: Set<String>,
        revalidateAt: Map<String, Long>
    ) {
        val idsChanged = current.ids != ids
        val now = System.currentTimeMillis()
        val defaultDeadline = now + DEFAULT_TTL_MS
        val updated = current.deadlines.toMutableMap()
        validatedIds.forEach { id ->
            updated[id] = revalidateAt[id] ?: defaultDeadline
        }
        // Prune entries for series no longer in badge set AND not freshly validated.
        // Skip pruning when only adding deadlines (validatedIds not in ids) to avoid
        // removing deadlines set by earlier calls in the same async inject loop.
        if (idsChanged) {
            updated.keys.retainAll(ids + validatedIds)
        }
        write(current, ids, updated)
    }

    /**
     * [updateWithValidation] with the ids [transform] makes of [profileId]'s ids in memory, under the lock,
     * as [updateIds] does: a write for another series that lands between a caller's read of the ids and its
     * own write is kept. By default it does nothing when [transform] leaves the ids unchanged. Callers that
     * refresh deadlines even for unchanged ids can set [forceValidation]. Returns the visible ids
     * after the change, or null if the profile could not claim the holder.
     */
    @Synchronized
    fun updateIdsWithValidation(
        validatedIds: Set<String>,
        profileId: Int = profileManager.activeProfileId.value,
        revalidateAt: Map<String, Long> = emptyMap(),
        forceValidation: Boolean = false,
        transform: (Set<String>) -> Set<String>
    ): Set<String>? {
        val current = claimMemoryFor(profileId) ?: return null
        val ids = transform(current.ids)
        if (!isActive(profileId)) return null
        if (forceValidation || ids != current.ids) {
            applyValidation(current, ids, validatedIds, revalidateAt)
        }
        if (!isActive(profileId)) return null
        return visibleIds(memory.value, profileId, includePending = true)
    }

    /**
     * Returns true if the given series does not yet need re-validation.
     */
    fun isSeriesValidationFresh(contentId: String): Boolean {
        val deadline = activeDeadlines()[contentId] ?: return false
        return System.currentTimeMillis() < deadline
    }

    /**
     * Returns true if the series has ever been validated (has an entry in the map).
     */
    fun hasBeenValidated(contentId: String): Boolean {
        return contentId in activeDeadlines()
    }

    /**
     * Clears all revalidation deadlines, forcing every series to be re-evaluated
     * on the next CW pipeline cycle. Called when the user manually clears the CW cache.
     */
    @Synchronized
    fun clearValidationState(profileId: Int = profileManager.activeProfileId.value) {
        val current = claimMemoryFor(profileId) ?: return
        write(current, current.ids, emptyMap(), deadlinesCleared = true)
    }

    /**
     * Clears the revalidation deadline of the given series only.
     *
     * A changed rewatch run can put a series back into Continue Watching, and the older-seed path
     * skips a series whose deadline is still fresh. Expiring only the changed ids keeps the rest of
     * the row on its deadlines.
     */
    @Synchronized
    fun clearValidationStateFor(
        contentIds: Set<String>,
        profileId: Int = profileManager.activeProfileId.value
    ) {
        if (contentIds.isEmpty()) return
        val current = claimMemoryFor(profileId) ?: return
        val updated = current.deadlines - contentIds
        // Before the load, the persisted deadlines of [contentIds] are not in memory yet.
        if (current.loaded && updated.size == current.deadlines.size) return
        write(current, current.ids, updated, removedDeadlines = contentIds)
    }

    /**
     * Filters the given set to only those series that need re-validation
     * (past their revalidation deadline or never validated).
     */
    fun filterStaleIds(ids: Set<String>): Set<String> {
        val now = System.currentTimeMillis()
        val deadlines = activeDeadlines()
        return ids.filter { id ->
            val deadline = deadlines[id] ?: return@filter true
            now >= deadline
        }.toSet()
    }

    private fun parseTimestamps(json: String?): Map<String, Long> {
        if (json.isNullOrBlank()) return emptyMap()
        return runCatching {
            val type = object : TypeToken<Map<String, Long>>() {}.type
            gson.fromJson<Map<String, Long>>(json, type) ?: emptyMap()
        }.getOrDefault(emptyMap())
    }
}
