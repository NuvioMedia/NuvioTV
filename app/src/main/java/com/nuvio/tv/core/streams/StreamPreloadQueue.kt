package com.nuvio.tv.core.streams

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Where a background source search was requested from. */
enum class StreamPreloadOrigin {
    CONTINUE_WATCHING,
    DETAILS
}

/**
 * Bounded background consumers of the repository's shared stream-search sessions.
 *
 * The queue never stores stream results itself: each search only warms the session the
 * stream screen and the player observe afterwards. Only the latest request of each origin
 * waits in the queue (the focused Continue Watching card, the detail page's Play target),
 * replacing an older one that has not started yet, and detail-page requests run first.
 */
class StreamPreloadQueue(
    scope: CoroutineScope,
    private val profileId: () -> Int,
    private val enabled: (StreamPreloadOrigin) -> Boolean,
    private val paused: () -> Boolean,
    private val search: suspend (Target) -> Boolean,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val onEvent: (Target, String, Long) -> Unit = { _, _, _ -> },
    private val onError: (Throwable) -> Unit = {}
) {
    data class Target(
        val origin: StreamPreloadOrigin,
        val profileId: Int,
        val type: String,
        val videoId: String,
        val season: Int?,
        val episode: Int?
    )

    private data class Key(
        val profileId: Int,
        val type: String,
        val videoId: String,
        val season: Int?,
        val episode: Int?
    )

    private data class Entry(val target: Target, val key: Key, val queuedAtMs: Long)

    private val lock = Any()
    private val queue = ArrayList<Entry>()
    private val pending = HashSet<Key>()
    private val cooldownUntil = LinkedHashMap<Key, Long>()
    private val wake = Channel<Unit>(WORKERS)

    init {
        repeat(WORKERS) {
            scope.launch {
                for (signal in wake) drain()
            }
        }
    }

    fun offer(target: Target) {
        if (!enabled(target.origin) || profileId() != target.profileId || paused()) return
        val key = Key(target.profileId, target.type, target.videoId, target.season, target.episode)
        synchronized(lock) {
            if (key in pending || (cooldownUntil[key] ?: 0L) > nowMs()) return
            // The user moved on: an older target of the same origin that has not started is obsolete.
            val obsolete = queue.filter { it.target.origin == target.origin && it.target.profileId == target.profileId }
            queue.removeAll(obsolete.toSet())
            obsolete.forEach { pending.remove(it.key) }
            if (queue.size >= MAX_QUEUED) {
                if (target.origin != StreamPreloadOrigin.DETAILS) return
                val evicted = queue.indexOfLast { it.target.origin != StreamPreloadOrigin.DETAILS }
                if (evicted < 0) return
                pending.remove(queue.removeAt(evicted).key)
            }
            pending.add(key)
            val entry = Entry(target, key, nowMs())
            if (target.origin == StreamPreloadOrigin.DETAILS) queue.add(0, entry) else queue.add(entry)
        }
        wake.trySend(Unit)
    }

    /** Drops queued work for [origin] after its setting is turned off. */
    fun disable(origin: StreamPreloadOrigin) = synchronized(lock) {
        val removed = queue.filter { it.target.origin == origin }
        queue.removeAll(removed.toSet())
        removed.forEach { pending.remove(it.key) }
        cooldownUntil.clear()
    }

    private suspend fun drain() {
        while (true) {
            val entry = synchronized(lock) { if (queue.isEmpty()) null else queue.removeAt(0) } ?: return
            val target = entry.target
            val startedAt = nowMs()
            var success = false
            var outcome: String
            try {
                outcome = when {
                    !enabled(target.origin) -> "skipped-disabled"
                    profileId() != target.profileId -> "skipped-profile-changed"
                    paused() -> "skipped-playback"
                    startedAt - entry.queuedAtMs >= STALE_AFTER_MS -> "skipped-stale"
                    else -> {
                        onEvent(target, "started", 0L)
                        val result = withTimeoutOrNull(timeoutMs) { search(target) }
                        success = result == true
                        when (result) {
                            null -> "timeout"
                            true -> "completed"
                            false -> "empty-or-unavailable"
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                outcome = "cancelled"
                if (!currentCoroutineContext().isActive) throw cancelled
            } catch (error: Throwable) {
                outcome = "failed"
                onError(error)
            } finally {
                synchronized(lock) {
                    pending.remove(entry.key)
                    cooldownUntil[entry.key] = nowMs() + if (success) SUCCESS_COOLDOWN_MS else RETRY_COOLDOWN_MS
                    while (cooldownUntil.size > MAX_COOLDOWNS) cooldownUntil.remove(cooldownUntil.keys.first())
                }
            }
            onEvent(target, outcome, nowMs() - startedAt)
        }
    }

    companion object {
        const val WORKERS = 2
        const val MAX_QUEUED = 8
        const val MAX_COOLDOWNS = 64
        const val DEFAULT_TIMEOUT_MS = 45_000L
        const val STALE_AFTER_MS = 15_000L
        const val SUCCESS_COOLDOWN_MS = 60_000L
        const val RETRY_COOLDOWN_MS = 15_000L
    }
}
