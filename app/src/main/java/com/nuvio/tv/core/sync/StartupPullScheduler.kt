package com.nuvio.tv.core.sync

import com.nuvio.tv.domain.model.AccountSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

internal fun AccountSession.pullKey(profileId: Int) = "${generation}_${userId}_p$profileId"

internal data class StartupPull(
    val session: AccountSession,
    val profileId: Int,
    val force: Boolean,
    val includeProfileSettings: Boolean
) {
    val key get() = session.pullKey(profileId)
}

/** Finish in-flight DataStore writes before pulling the most recently selected profile. */
internal class StartupPullScheduler(
    private val scope: CoroutineScope,
    private val activeProfileIdFor: (AccountSession) -> Int? = { null },
    private val pull: suspend (StartupPull) -> Boolean
) {
    private class Running(val request: StartupPull, val job: Job)

    private var running: Running? = null
    private var pending: StartupPull? = null
    private var delayedFallback: Job? = null

    val isBusy: Boolean
        @Synchronized get() = running != null

    @Synchronized
    fun enqueue(request: StartupPull): Boolean {
        val current = running
        if (current != null) {
            // A refresh may briefly publish Loading. Keep a retry for the running key
            // only if there is no selection pending. Success covers that retry below.
            val queued = pending
            val newSession = (queued ?: current.request).session != request.session
            val retry = queued == null && current.request.key == request.key
            if (request.force || newSession || retry) {
                pending = request.copy(
                    includeProfileSettings = request.includeProfileSettings ||
                        (queued?.key == request.key && queued.includeProfileSettings)
                )
            }
            return false
        }

        delayedFallback?.cancel()
        delayedFallback = null
        var succeeded = false
        val job = scope.launch(start = CoroutineStart.LAZY) { succeeded = pull(request) }
        running = Running(request, job)
        job.invokeOnCompletion {
            synchronized(this) {
                if (running?.job !== job) return@invokeOnCompletion
                running = null
                val next = pending ?: followUpForProfileChange(request) ?: return@invokeOnCompletion
                pending = null
                val covered = succeeded && next.key == request.key &&
                    (!next.includeProfileSettings || request.includeProfileSettings)
                if (!covered) enqueue(next)
            }
        }
        job.start()
        return true
    }

    // A remote deletion can change the active profile without a selection callback.
    private fun followUpForProfileChange(request: StartupPull): StartupPull? {
        val activeId = activeProfileIdFor(request.session) ?: return null
        if (activeId == request.profileId) return null
        return request.copy(profileId = activeId, force = true, includeProfileSettings = true)
    }

    @Synchronized
    fun observeDelayedFallback(request: StartupPull, activeId: StateFlow<Int>) {
        if (running?.request != request) return
        delayedFallback?.cancel()
        val watcher = scope.launch(start = CoroutineStart.LAZY) {
            activeId.first { it != request.profileId }
            synchronized(this@StartupPullScheduler) {
                if (delayedFallback !== coroutineContext.job) return@launch
                delayedFallback = null
                // A running pull checks the active profile itself when it finishes.
                if (running == null) followUpForProfileChange(request)?.let { enqueue(it) }
            }
        }
        delayedFallback = watcher
        watcher.start()
    }

    @Synchronized
    fun cancel() {
        pending = null
        delayedFallback?.cancel()
        delayedFallback = null
        val job = running?.job
        running = null
        job?.cancel()
    }
}
