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
    }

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
        val pending: PendingWrites = PendingWrites()
    )

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val loadMutex = Mutex()
    private val gson = Gson()
    private val memory = MutableStateFlow(Memory())
    @Volatile
    private var stateGeneration: Long = 0L
    /** DataStore writes, applied one at a time in the order they were made. */
    private val writes = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    /** The active profile's ids; another profile's ids are never returned, even right after a switch. */
    val fullyWatchedSeriesIds: StateFlow<Set<String>> = ActiveProfileIds()

    init {
        scope.launch {
            for (write in writes) {
                try {
                    write()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to store watched series: ${e.message}")
                }
            }
        }
        scope.launch {
            try {
                profileManager.activeProfileReady.first { it }
                profileManager.activeProfileId.collectLatest { profileId ->
                    releaseMemoryOfOtherProfile(profileId)
                    try {
                        loadFromDisk(profileId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to load watched series: ${e.message}")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Watched series stopped following the active profile: ${e.message}")
            }
        }
    }

    private fun store(profileId: Int) = factory.get(profileId, FEATURE)

    private fun visibleIds(current: Memory, activeProfileId: Int): Set<String> =
        if (current.profileId == activeProfileId) current.ids else emptySet()

    /** The deadlines while they belong to the active profile. */
    private fun activeDeadlines(): Map<String, Long> {
        val current = memory.value
        return if (current.profileId == profileManager.activeProfileId.value) current.deadlines else emptyMap()
    }

    private inner class ActiveProfileIds : StateFlow<Set<String>> {
        override val value: Set<String>
            get() = visibleIds(memory.value, profileManager.activeProfileId.value)
        override val replayCache: List<Set<String>>
            get() = listOf(value)

        override suspend fun collect(collector: FlowCollector<Set<String>>): Nothing {
            combine(memory, profileManager.activeProfileId, ::visibleIds)
                .distinctUntilChanged()
                .collect(collector)
            awaitCancellation()
        }
    }

    /** Drops what memory holds for a profile other than [profileId]. */
    @Synchronized
    private fun releaseMemoryOfOtherProfile(profileId: Int) {
        val owner = memory.value.profileId
        if (owner != null && owner != profileId) {
            stateGeneration += 1L
            memory.value = Memory()
        }
    }

    suspend fun loadFromDisk(profileId: Int = profileManager.activeProfileId.value) {
        if (isLoaded(profileId)) return
        loadMutex.withLock {
            if (isLoaded(profileId)) return
            val capturedGeneration = stateGeneration
            // Read only after every write already made has been stored.
            awaitQueuedWrites()
            val prefs = store(profileId).data.first()
            val persisted = prefs[KEY] ?: emptySet()
            val resetVersion = prefs[VALIDATION_RESET_KEY] ?: 0
            val loadedRevalidateMap = if (resetVersion < VALIDATION_RESET_VERSION) {
                store(profileId).edit { p ->
                    p.remove(REVALIDATE_KEY)
                    p[VALIDATION_RESET_KEY] = VALIDATION_RESET_VERSION
                }
                emptyMap()
            } else {
                parseTimestamps(prefs[REVALIDATE_KEY])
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
                    Memory(profileId, baseIds + pending.addedIds, baseDeadlines + current.deadlines, loaded = true)
                }
            }
        }
    }

    /** Returns once [profileId]'s persisted ids are in memory, or once it is no longer the active profile. */
    suspend fun awaitLoaded(profileId: Int = profileManager.activeProfileId.value) {
        combine(memory, profileManager.activeProfileId) { current, active ->
            (current.loaded && current.profileId == profileId) || active != profileId
        }.first { it }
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
                    pending = current.pending.copy(addedIds = emptySet(), removedIds = emptySet(), idsCleared = true)
                )
            } else {
                Memory(profileId, pending = PendingWrites(idsCleared = true))
            }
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
     */
    private fun write(
        current: Memory,
        ids: Set<String>,
        deadlines: Map<String, Long>,
        removedDeadlines: Set<String> = current.deadlines.keys - deadlines.keys,
        deadlinesCleared: Boolean = false
    ) {
        val profileId = current.profileId ?: return
        val addedIds = ids - current.ids
        val removedIds = current.ids - ids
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
        writes.trySend {
            // A deleted profile's store is gone; writing to it would create it again.
            if (!factory.isProfileDeleted(profileId)) {
                store(profileId).edit { prefs -> transform(prefs) }
            }
        }
    }

    private suspend fun awaitQueuedWrites() {
        val stored = CompletableDeferred<Unit>()
        writes.trySend { stored.complete(Unit) }
        stored.await()
    }

    /**
     * Clear in-memory state only — does NOT touch DataStore on disk. A no-op while the memory already
     * belongs to the active profile, which the holder has loaded itself.
     */
    @Synchronized
    fun clearInMemory() {
        if (memory.value.profileId == profileManager.activeProfileId.value) return
        stateGeneration += 1L
        memory.value = Memory()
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
