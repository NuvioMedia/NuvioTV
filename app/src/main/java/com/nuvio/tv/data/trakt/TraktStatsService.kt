package com.nuvio.tv.data.trakt

import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.remote.api.TraktApi
import com.nuvio.tv.data.repository.TraktAuthService
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class TraktCachedStats(
    val moviesWatched: Int = 0,
    val showsWatched: Int = 0,
    val episodesWatched: Int = 0,
    val totalWatchedHours: Int = 0
)

@Singleton
class TraktStatsService @Inject constructor(
    private val traktApi: TraktApi,
    private val authService: TraktAuthService,
    private val profileManager: ProfileManager
) {
    private val mutex = Mutex()
    private val cached = mutableMapOf<Int, TraktCachedStats>()

    suspend fun getCachedStats(forceRefresh: Boolean = false): TraktCachedStats? {
        val profileId = profileManager.activeProfileId.value
        if (!forceRefresh) mutex.withLock { cached[profileId] }?.let { return it }
        val response = authService.executeAuthorizedRequest { auth ->
            traktApi.getUserStats(authorization = auth, id = "me")
        } ?: return null
        if (!response.isSuccessful) return null
        val body = response.body() ?: return null
        val totalMinutes = (body.movies?.minutes ?: 0) + (body.episodes?.minutes ?: 0)
        val stats = TraktCachedStats(
            moviesWatched = body.movies?.watched ?: 0,
            showsWatched = body.shows?.watched ?: 0,
            episodesWatched = body.episodes?.watched ?: 0,
            totalWatchedHours = totalMinutes / 60
        )
        mutex.withLock { cached[profileId] = stats }
        return stats
    }

    suspend fun clear() = mutex.withLock { cached.remove(profileManager.activeProfileId.value) }
}
