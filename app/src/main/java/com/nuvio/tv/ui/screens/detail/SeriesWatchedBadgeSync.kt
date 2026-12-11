package com.nuvio.tv.ui.screens.detail

import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.WatchedSeriesStateHolder
import com.nuvio.tv.domain.repository.WatchProgressRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * A series' fully-watched badge as Details sees it: the ids it is saved under, whether every episode is
 * watched, and the profile whose episodes that was computed from (null while it is not one known profile).
 */
internal data class SeriesWatchedBadge(val seriesIds: Set<String>, val allWatched: Boolean, val episodesProfileId: Int?)

/**
 * Keeps a series' fully-watched badge in the active profile's saved badge ids in step with Details.
 *
 * One sync runs at a time: a newer [sync] cancels the one before it. Each sync waits for the active
 * profile to be resolved (before that it is the default 1, and a write for it would be dropped), for that
 * profile's own progress provider to finish its first remote load (before that, e.g. after a process
 * restore for a Trakt or Simkl user, the episodes on screen can be the local ones only, and a badge
 * computed from them could remove a saved one; a provider still left from the default or previous
 * profile does not count), and for that profile's saved ids to be loaded (Details can open before Home,
 * and a removal needs the saved ids to apply to). Only then does it evaluate the badge, so it writes what
 * the screen shows now, never a value captured before the wait. A badge computed from another profile's
 * episodes (e.g. the default profile's, before the resolved profile's arrived) is not written; the screen
 * syncs again once that profile's episodes arrive.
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
            watchProgressRepository.observeRemoteProgressLoaded(profileId).first { it }
            watchedSeriesStateHolder.awaitLoaded(profileId)
            // awaitLoaded also returns when another profile became active; that one is not this sync's.
            if (profileManager.activeProfileId.value != profileId) return@launch
            val badge = evaluate() ?: return@launch
            if (badge.episodesProfileId != profileId) return@launch
            // Changed under the holder's lock, so a write for another series (e.g. Home's) is kept.
            watchedSeriesStateHolder.updateIdsWithValidation(badge.seriesIds, profileId) { ids ->
                if (badge.allWatched) ids + badge.seriesIds else ids - badge.seriesIds
            }
        }
    }
}
