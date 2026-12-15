package com.nuvio.tv.data.trakt

import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.tracking.TrackingMediaReference
import com.nuvio.tv.core.tracking.buildTrackingMediaReference
import com.nuvio.tv.data.local.TraktAuthState
import com.nuvio.tv.data.remote.api.TraktApi
import com.nuvio.tv.data.remote.dto.trakt.TraktHistoryAddNotFoundDto
import com.nuvio.tv.data.remote.dto.trakt.TraktHistoryAddResponseDto
import com.nuvio.tv.data.remote.dto.trakt.TraktHistoryRemoveCountDto
import com.nuvio.tv.data.remote.dto.trakt.TraktHistoryRemoveResponseDto
import com.nuvio.tv.data.remote.dto.trakt.TraktMovieDto
import com.nuvio.tv.data.remote.dto.trakt.TraktRatingsRequestDto
import com.nuvio.tv.data.repository.EpisodeMappingEntry
import com.nuvio.tv.data.repository.TraktAuthService
import com.nuvio.tv.data.repository.TraktEpisodeMappingService
import com.nuvio.tv.data.repository.TraktEpisodeResolution
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

class TraktRatingsTest {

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

    private val activities = TraktSyncActivities(all = "2026-12-09T09:00:00.000Z")
    private val shawshankRating = TraktSyncRating(
        type = TraktRatingType.MOVIE,
        media = TraktSyncMedia(TraktSyncIds(trakt = 234, imdb = "tt0111161", tmdb = 278), "The Shawshank Redemption"),
        rating = 9
    )
    private val jjkEpisodeRating = TraktSyncRating(
        type = TraktRatingType.EPISODE,
        media = TraktSyncMedia(TraktSyncIds(trakt = 158594, imdb = "tt12343534"), "Jujutsu Kaisen"),
        rating = 8,
        season = 1,
        number = 25
    )
    private val api = mockk<TraktApi>()
    private val mapping = mockk<TraktEpisodeMappingService>()
    private val auth = mockk<TraktAuthService> {
        coEvery { getCurrentAuthState() } returns TraktAuthState(accessToken = "token", refreshToken = "refresh")
        coEvery { executeAuthorizedWriteRequest<Any>(any()) } coAnswers {
            firstArg<suspend (String) -> Response<Any>>().invoke("Bearer token")
        }
    }

    private fun ratings(snapshot: TraktSyncSnapshot): Pair<TraktRatings, TraktSyncRepository> {
        val profiles = mockk<ProfileManager> { every { activeProfileId } returns MutableStateFlow(1) }
        val remote = mockk<TraktSyncRemote> { coEvery { fetchActivities() } returns activities }
        val repository = TraktSyncRepository(TraktSyncEngine(remote), MemoryStorage(snapshot), auth, profiles)
        return TraktRatings(api, auth, repository, mapping, profiles) to repository
    }

    private fun snapshot(vararg ratings: TraktSyncRating) =
        TraktSyncSnapshot(schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION, isInitialized = true, activities = activities, ratings = ratings.toList())

    private fun movie(): TrackingMediaReference =
        buildTrackingMediaReference(contentType = "movie", parentMetaId = "tt0111161", title = "The Shawshank Redemption")

    private fun jjkEpisode(): TrackingMediaReference = buildTrackingMediaReference(
        contentType = "series",
        parentMetaId = "tt12343534",
        videoId = "kitsu:45857:1",
        title = "Jujutsu Kaisen",
        seasonNumber = 2,
        episodeNumber = 1
    )

    @Test
    fun `a stored movie rating is read by any id`() = runBlocking {
        val (ratings, repository) = ratings(snapshot(shawshankRating))
        repository.ensureLoaded()

        assertEquals(9.0, ratings.rating(movie()))
        assertEquals(
            9.0,
            ratings.rating(buildTrackingMediaReference(contentType = "movie", parentMetaId = "tmdb:278"))
        )
    }

    @Test
    fun `an anime episode rating is read in addon numbering`() = runBlocking {
        coEvery { mapping.resolveTraktEpisode(any(), any(), any(), 2, 1, any()) } returns TraktEpisodeResolution.Mapped(EpisodeMappingEntry(1, 25))
        val (ratings, repository) = ratings(snapshot(jjkEpisodeRating))
        repository.ensureLoaded()

        withTimeout(2_000) {
            while (ratings.rating(jjkEpisode()) == null) kotlinx.coroutines.delay(10)
        }

        assertEquals(8.0, ratings.rating(jjkEpisode()))
    }

    @Test
    fun `rating an anime episode writes Trakt numbering and applies locally`() = runBlocking {
        coEvery { mapping.resolveTraktEpisode(any(), any(), any(), 2, 1, any()) } returns TraktEpisodeResolution.Mapped(EpisodeMappingEntry(1, 25))
        val body = slot<TraktRatingsRequestDto>()
        coEvery { api.addRatings(any(), capture(body)) } returns Response.success(
            TraktHistoryAddResponseDto(added = TraktHistoryRemoveCountDto(episodes = 1))
        )
        val (ratings, repository) = ratings(snapshot())
        repository.ensureLoaded()

        val result = ratings.rate(1, jjkEpisode(), 7)

        assertTrue(result.isComplete)
        val season = body.captured.shows!!.single().seasons!!.single()
        assertEquals(1, season.number)
        assertEquals(25, season.episodes.single().number)
        assertEquals(7, season.episodes.single().rating)
        assertEquals(7.0, ratings.rating(jjkEpisode()))
    }

    @Test
    fun `an episode whose Trakt numbering is unknown is not rated`() = runBlocking {
        coEvery { mapping.resolveTraktEpisode(any(), any(), any(), 2, 1, any()) } returns TraktEpisodeResolution.Unavailable
        val (ratings, repository) = ratings(snapshot())
        repository.ensureLoaded()

        val result = ratings.rate(1, jjkEpisode(), 7)

        assertFalse(result.isComplete)
        io.mockk.coVerify(exactly = 0) { api.addRatings(any(), any()) }
    }

    @Test
    fun `an id Trakt does not know is not saved`() = runBlocking {
        coEvery { api.addRatings(any(), any()) } returns Response.success(
            TraktHistoryAddResponseDto(
                added = TraktHistoryRemoveCountDto(movies = 0),
                notFound = TraktHistoryAddNotFoundDto(movies = listOf(TraktMovieDto()))
            )
        )
        val (ratings, repository) = ratings(snapshot())
        repository.ensureLoaded()

        val result = ratings.rate(1, movie(), 5)

        assertFalse(result.isComplete)
        assertNull(ratings.rating(movie()))
    }

    @Test
    fun `removing a rating clears it`() = runBlocking {
        coEvery { api.removeRatings(any(), any()) } returns Response.success(
            TraktHistoryRemoveResponseDto(deleted = TraktHistoryRemoveCountDto(movies = 1))
        )
        val (ratings, repository) = ratings(snapshot(shawshankRating))
        repository.ensureLoaded()

        assertTrue(ratings.rate(1, movie(), null).isComplete)
        assertNull(ratings.rating(movie()))
    }

    @Test
    fun `a movie and a show sharing a tmdb id keep separate ratings`() = runBlocking {
        val show = TraktSyncRating(
            type = TraktRatingType.SHOW,
            media = TraktSyncMedia(TraktSyncIds(trakt = 1, tmdb = 278), "Some Show"),
            rating = 3
        )
        val (ratings, repository) = ratings(snapshot(shawshankRating, show))
        repository.ensureLoaded()

        assertEquals(9.0, ratings.rating(buildTrackingMediaReference(contentType = "movie", parentMetaId = "tmdb:278")))
        assertEquals(3.0, ratings.rating(buildTrackingMediaReference(contentType = "series", parentMetaId = "tmdb:278")))
    }
}
