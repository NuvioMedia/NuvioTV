package com.nuvio.tv.core.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal data class StartupPull(
    val userId: String,
    val profileId: Int,
    val force: Boolean,
    val includeProfileSettings: Boolean
) {
    val key get() = "${userId}_p$profileId"
}

/** Finish in-flight DataStore writes before pulling the most recently selected profile. */
internal class StartupPullScheduler(
    private val scope: CoroutineScope,
    private val pull: suspend (StartupPull) -> Boolean
) {
    private var running: Job? = null
    private var pending: StartupPull? = null

    val isBusy: Boolean
        @Synchronized get() = running != null

    @Synchronized
    fun enqueue(request: StartupPull): Boolean {
        if (running != null) {
            if (request.force) {
                pending = request.copy(
                    includeProfileSettings = request.includeProfileSettings || pending?.includeProfileSettings == true
                )
            }
            return false
        }

        var succeeded = false
        val job = scope.launch(start = CoroutineStart.LAZY) { succeeded = pull(request) }
        running = job
        job.invokeOnCompletion {
            synchronized(this) {
                if (running !== job) return@invokeOnCompletion
                running = null
                val next = pending ?: return@invokeOnCompletion
                pending = null
                val covered = succeeded && next.key == request.key &&
                    (!next.includeProfileSettings || request.includeProfileSettings)
                if (!covered) enqueue(next)
            }
        }
        job.start()
        return true
    }

    @Synchronized
    fun cancel() {
        pending = null
        val job = running
        running = null
        job?.cancel()
    }
}
