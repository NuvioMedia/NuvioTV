package com.nuvio.tv.ui.screens.detail

import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.WatchedItemsPreferences
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.repository.WatchProgressRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

/** A value read from one profile's data, with that profile. */
internal data class ProfileScoped<out T>(val profileId: Int, val value: T)

/**
 * The episode state Details reads for a series, from the active profile once it is resolved, then from
 * each profile that becomes active.
 *
 * Until it is resolved the active profile is the default 1, so a Details opened before that (e.g. restored
 * after process death while another profile was active) would show profile 1's episodes. Each value comes
 * with the profile it was read from, so a write for a profile can check that what it was computed from is
 * that profile's.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class DetailEpisodeSources(
    private val profileManager: ProfileManager,
    private val watchedItemsPreferences: WatchedItemsPreferences,
    private val watchProgressRepository: WatchProgressRepository
) {
    /** [contentId]'s episode progress. */
    fun episodeProgress(contentId: String): Flow<ProfileScoped<Map<Pair<Int, Int>, WatchProgress>>> =
        resolvedProfile { profileId -> watchProgressRepository.getAllEpisodeProgress(contentId, profileId) }

    /** [contentId]'s episodes marked watched, with its episode progress. */
    fun watchedEpisodes(
        contentId: String
    ): Flow<ProfileScoped<Pair<Set<Pair<Int, Int>>, Map<Pair<Int, Int>, WatchProgress>>>> =
        resolvedProfile { profileId ->
            combine(
                watchedItemsPreferences.getWatchedEpisodesForContent(contentId, profileId),
                watchProgressRepository.getAllEpisodeProgress(contentId, profileId),
                ::Pair
            )
        }

    /** [read] for the active profile once it is resolved, and again for each profile that becomes active. */
    fun <T> resolvedProfile(read: (profileId: Int) -> Flow<T>): Flow<ProfileScoped<T>> = flow {
        profileManager.activeProfileReady.first { it }
        emitAll(
            profileManager.activeProfileId.flatMapLatest { profileId ->
                read(profileId).map { value -> ProfileScoped(profileId, value) }
            }
        )
    }
}
