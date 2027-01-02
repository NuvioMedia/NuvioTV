package com.nuvio.tv.data.trakt

import javax.inject.Inject
import javax.inject.Singleton

data class TraktCachedStats(
    val moviesWatched: Int = 0,
    val showsWatched: Int = 0,
    val episodesWatched: Int = 0,
    val totalWatchedHours: Int = 0
)

@Singleton
class TraktStatsService @Inject constructor(
    private val syncRepository: TraktSyncRepository
) {
    suspend fun getCachedStats(): TraktCachedStats? {
        syncRepository.ensureLoaded()
        val snapshot = syncRepository.state.value.snapshot
        return snapshot.takeIf { it.isInitialized }?.toStats()
    }
}

internal fun TraktSyncSnapshot.toStats(): TraktCachedStats {
    val movies = watchedMovies.filter { it.plays > 0 }
    val shows = watchedShows.mapNotNull { show ->
        val episodes = show.episodes.filter { it.plays > 0 }
        episodes.takeIf { it.isNotEmpty() }?.let { show to it }
    }
    val minutes = movies.sumOf { movie -> (movie.media.runtimeMinutes ?: 0).toLong() * movie.plays } +
        shows.sumOf { (show, episodes) -> (show.media.runtimeMinutes ?: 0).toLong() * episodes.sumOf { it.plays } }
    return TraktCachedStats(
        moviesWatched = movies.size,
        showsWatched = shows.size,
        episodesWatched = shows.sumOf { (_, episodes) -> episodes.size },
        totalWatchedHours = (minutes / 60L).toInt()
    )
}
