package com.nuvio.tv.data.trakt

import android.content.Context
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.data.local.TraktAuthState
import com.nuvio.tv.data.remote.api.TraktApi
import com.nuvio.tv.data.remote.dto.trakt.TraktHistoryRemoveCountDto
import com.nuvio.tv.data.remote.dto.trakt.TraktHistoryRemoveResponseDto
import com.nuvio.tv.data.repository.TraktAuthService
import com.nuvio.tv.data.repository.TraktEpisodeMappingService
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

class TraktHistoryServiceTest {

    private class MemoryStorage(initial: TraktSyncSnapshot) : TraktSyncStorage {
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false; explicitNulls = false }
        val payloads = mutableMapOf(1 to json.encodeToString(initial))
        override suspend fun load(profileId: Int): String? = payloads[profileId]
        override suspend fun save(profileId: Int, payload: String) {
            payloads[profileId] = payload
        }
        override suspend fun remove(profileId: Int) {
            payloads.remove(profileId)
        }
    }

    private val shawshankMovie = traktMovie("tt0111161", 278, 234, "The Shawshank Redemption", "2026-01-01T00:00:00Z")
    private val api = mockk<TraktApi>()
    private val auth = mockk<TraktAuthService> {
        coEvery { getCurrentAuthState() } returns TraktAuthState(accessToken = "token", refreshToken = "refresh")
        coEvery { executeAuthorizedWriteRequest<Any>(any()) } coAnswers {
            firstArg<suspend (String) -> Response<Any>>().invoke("Bearer token")
        }
    }

    private fun service(snapshot: TraktSyncSnapshot): Pair<TraktHistoryService, TraktSyncRepository> {
        val profiles = mockk<ProfileManager> { every { activeProfileId } returns MutableStateFlow(1) }
        val remote = mockk<TraktSyncRemote> {
            coEvery { fetchActivities() } returns (snapshot.activities ?: TraktSyncActivities())
        }
        val repository = TraktSyncRepository(TraktSyncEngine(remote), MemoryStorage(snapshot), auth, profiles)
        val history = TraktHistoryService(
            mockk<Context>(relaxed = true),
            api,
            auth,
            mockk<TraktEpisodeMappingService>(relaxed = true),
            mockk<TmdbService>(relaxed = true),
            repository
        )
        return history to repository
    }

    @Test
    fun `a removal Trakt did not confirm keeps the movie watched`() = runBlocking {
        coEvery { api.removeHistory(any(), any()) } returns Response.error(503, "".toResponseBody())
        val (history, repository) = service(
            TraktSyncSnapshot(
                schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION,
                isInitialized = true,
                activities = TraktSyncActivities(all = "2026-12-09T09:00:00.000Z"),
                watchedMovies = listOf(shawshankMovie)
            )
        )
        repository.ensureLoaded()

        history.removeFromHistory("tt0111161", null, null, null)

        assertTrue(repository.projection.value.isMovieWatched("tt0111161", null))
    }

    @Test
    fun `a confirmed removal is applied locally`() = runBlocking {
        coEvery { api.removeHistory(any(), any()) } returns Response.success(
            TraktHistoryRemoveResponseDto(deleted = TraktHistoryRemoveCountDto(movies = 1))
        )
        val (history, repository) = service(
            TraktSyncSnapshot(
                schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION,
                isInitialized = true,
                activities = TraktSyncActivities(all = "2026-12-09T09:00:00.000Z"),
                watchedMovies = listOf(shawshankMovie)
            )
        )
        repository.ensureLoaded()

        history.removeFromHistory("tt0111161", null, null, null)

        assertEquals(false, repository.projection.value.isMovieWatched("tt0111161", null))
    }

    @Test
    fun `removing a movie by tmdb id leaves a show with the same tmdb id alone`() = runBlocking {
        coEvery { api.deletePlayback(any(), any()) } returns Response.success(Unit)
        val movie = traktMovie("tt9999999", 1399, 1, "A Movie", "2026-01-01T00:00:00Z")
        val show = traktShow("tt0944947", 1399, 1390, "Game of Thrones", episodes = listOf())
        val (history, repository) = service(
            TraktSyncSnapshot(
                schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION,
                isInitialized = true,
                activities = TraktSyncActivities(all = "2026-12-09T09:00:00.000Z"),
                playback = listOf(
                    moviePlayback(11, movie.copy(media = movie.media.copy(ids = movie.media.ids.copy(imdb = null))), 30f, "2026-12-01T00:00:00Z"),
                    episodePlayback(22, show, 1, 2, 40f, "2026-12-02T00:00:00Z")
                )
            )
        )
        repository.ensureLoaded()

        history.removePlayback("tmdb:1399", null, null)

        coVerify(exactly = 1) { api.deletePlayback(any(), 11) }
        coVerify(exactly = 0) { api.deletePlayback(any(), 22) }
        assertEquals(listOf(22L), repository.state.value.snapshot.playback.map { it.id })
    }
}
