package com.nuvio.tv.ui.screens.detail

import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.ui.screens.home.CompletedEpisodeSeed
import com.nuvio.tv.ui.screens.home.isInProgressSupersededByNewerCompletion

internal fun resolveNextToWatchLatestProgress(
    latestProgress: WatchProgress?,
    progressEntries: Collection<WatchProgress>,
    isResumable: (WatchProgress) -> Boolean,
    nextUpFromFurthestEpisode: Boolean = false
): WatchProgress? {
    val completedSeeds = progressEntries.mapNotNull { progress ->
        val season = progress.season ?: return@mapNotNull null
        val episode = progress.episode ?: return@mapNotNull null
        if (!progress.isCompleted()) return@mapNotNull null
        CompletedEpisodeSeed(season = season, episode = episode, completedAt = progress.lastWatched)
    }
    val resumeOverride = progressEntries
        .filter(isResumable)
        .filterNot { progress ->
            isInProgressSupersededByNewerCompletion(progress, completedSeeds, nextUpFromFurthestEpisode)
        }
        .maxWithOrNull(
            compareBy<WatchProgress> { it.lastWatched }
                .thenBy { it.season ?: 0 }
                .thenBy { it.episode ?: 0 }
        )
    return when {
        resumeOverride != null && (
            latestProgress == null ||
                !isResumable(latestProgress) ||
                resumeOverride.lastWatched >= latestProgress.lastWatched
            ) -> resumeOverride
        else -> latestProgress
    }
}
