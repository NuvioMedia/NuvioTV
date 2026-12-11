package com.nuvio.tv.ui.screens.detail

import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.WatchedSeriesStateHolder
import com.nuvio.tv.domain.repository.WatchProgressRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A series' fully-watched badge as Details sees it: the ids it is saved under, whether every episode is
 * watched, and the profile whose episodes that was computed from (null while it is not one known profile).
 */
internal data class SeriesWatchedBadge(val seriesIds: Set<String>, val allWatched: Boolean, val episodesProfileId: Int?)

/**
 * Keeps a series' fully-watched badge in the active profile's saved badge ids in step with Details.
 *
 * One sync runs at a time: a newer [sync] cancels the one before it. Each sync waits for the active
 * profile to be resolved (before that it is the default 1, and a write for it would be dropped). It then
 * evaluates the badge, so it writes what the screen shows then, never a value captured before the wait.
 * A badge computed from another profile's episodes (e.g. the default profile's, before the resolved
 * profile's arrived) is not written; the screen syncs again once that profile's episodes arrive.
 *
 * What it writes depends on whether the episodes are known to be complete for that profile:
 * - Complete: the profile's progress provider, resolved from that profile's own settings, has finished
 *   its first remote load ([WatchProgressRepository.observeRemoteProgressLoaded]), or the profile has no
 *   remote provider (its local episodes are then all there is), and its saved ids are loaded (a removal
 *   needs them to apply to). The badge is added or removed, and a change gives the series a fresh
 *   revalidation deadline.
 * - Not complete within [COMPLETE_EPISODES_WAIT_MS] (the provider's load failed or is still running, e.g.
 *   Simkl offline, or a Trakt user's history is not in yet after a process restore): the episodes on
 *   screen can be the local ones only. A badge is only added then, without a deadline, so Home's
 *   pipeline still re-checks the series. Every episode watched is safe to show even from partial data;
 *   a removal or a fresh deadline from it could drop a badge the full data would keep.
 *
 * The wait for completeness is bounded, so a mark made while a provider keeps failing still badges the
 * series. The wait for the resolved profile is not: it ends once the profile store is read.
 */
internal class SeriesWatchedBadgeSync(
    private val scope: CoroutineScope,
    private val profileManager: ProfileManager,
    private val watchedSeriesStateHolder: WatchedSeriesStateHolder,
    private val watchProgressRepository: WatchProgressRepository
) {
    private var job: Job? = null

    /** Syncs the badge [evaluate] returns once the wait is over; nothing when it returns null. */
    fun sync(evaluate: () -> SeriesWatchedBadge?) {
        job?.cancel()
        job = scope.launch {
            profileManager.activeProfileReady.first { it }
            val profileId = profileManager.activeProfileId.value
            val complete = withTimeoutOrNull(COMPLETE_EPISODES_WAIT_MS) {
                watchProgressRepository.observeRemoteProgressLoaded(profileId).first { it }
                watchedSeriesStateHolder.awaitLoaded(profileId)
            } != null
            // Another profile can have become active during the wait; that one is not this sync's.
            if (profileManager.activeProfileId.value != profileId) return@launch
            val badge = evaluate() ?: return@launch
            if (badge.episodesProfileId != profileId) return@launch
            if (complete) {
                // Changed under the holder's lock, so a write for another series (e.g. Home's) is kept.
                watchedSeriesStateHolder.updateIdsWithValidation(badge.seriesIds, profileId) { ids ->
                    if (badge.allWatched) ids + badge.seriesIds else ids - badge.seriesIds
                }
            } else if (badge.allWatched) {
                watchedSeriesStateHolder.updateIds(profileId) { ids -> ids + badge.seriesIds }
            }
        }
    }

    internal companion object {
        /**
         * How long a sync waits for the profile's episodes to be complete before it only adds. Long enough
         * for a provider's first load on a slow TV box and network; a mark made while the provider keeps
         * failing badges the series this long after it.
         */
        const val COMPLETE_EPISODES_WAIT_MS = 10_000L
    }
}
