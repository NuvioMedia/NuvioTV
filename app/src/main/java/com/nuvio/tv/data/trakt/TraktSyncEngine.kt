package com.nuvio.tv.data.trakt

import javax.inject.Inject

class TraktSyncEngine internal constructor(
    private val remote: TraktSyncRemote,
    private val nowEpochMs: () -> Long
) {
    @Inject
    constructor(remote: TraktSyncRemote) : this(remote, System::currentTimeMillis)

    suspend fun synchronize(current: TraktSyncSnapshot): TraktSyncSnapshot {
        val activities = remote.fetchActivities()
        val previous = current.activities
        if (!current.isInitialized || previous == null || current.schemaVersion < TRAKT_SNAPSHOT_SCHEMA_VERSION) {
            return initialSync(activities)
        }
        if (activities.all != null && activities.all == previous.all && current.ratings != null) {
            return current.copy(activities = activities, lastCheckedAtEpochMs = nowEpochMs())
        }

        val moviesChanged = activities.moviesWatchedAt != previous.moviesWatchedAt
        val episodesChanged = activities.episodesWatchedAt != previous.episodesWatchedAt
        val playbackChanged = moviesChanged ||
            episodesChanged ||
            activities.moviesPausedAt != previous.moviesPausedAt ||
            activities.episodesPausedAt != previous.episodesPausedAt
        val droppedChanged = activities.showsDroppedAt != previous.showsDroppedAt ||
            activities.showsHiddenAt != previous.showsHiddenAt
        val ratingsChanged = current.ratings == null ||
            activities.moviesRatedAt != previous.moviesRatedAt ||
            activities.showsRatedAt != previous.showsRatedAt ||
            activities.episodesRatedAt != previous.episodesRatedAt

        val watchedMovies = if (moviesChanged) remote.fetchWatchedMovies() else current.watchedMovies
        val watchedShows = if (episodesChanged) remote.fetchWatchedShows() else current.watchedShows
        val playback = if (playbackChanged) remote.fetchPlayback() else current.playback
        val droppedShows = if (droppedChanged) remote.fetchDroppedShows() else current.droppedShows
        val ratings = if (ratingsChanged) remote.fetchRatings() else current.ratings
        val now = nowEpochMs()
        return current.copy(
            activities = activities,
            watchedMovies = watchedMovies,
            watchedShows = watchedShows,
            playback = playback,
            droppedShows = droppedShows,
            ratings = ratings,
            lastSyncedAtEpochMs = now,
            lastCheckedAtEpochMs = now
        )
    }

    private suspend fun initialSync(activities: TraktSyncActivities): TraktSyncSnapshot {
        val watchedMovies = remote.fetchWatchedMovies()
        val watchedShows = remote.fetchWatchedShows()
        val playback = remote.fetchPlayback()
        val droppedShows = remote.fetchDroppedShows()
        val ratings = remote.fetchRatings()
        val now = nowEpochMs()
        return TraktSyncSnapshot(
            schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION,
            isInitialized = true,
            activities = activities,
            watchedMovies = watchedMovies,
            watchedShows = watchedShows,
            playback = playback,
            droppedShows = droppedShows,
            ratings = ratings,
            lastSyncedAtEpochMs = now,
            lastCheckedAtEpochMs = now
        )
    }
}
