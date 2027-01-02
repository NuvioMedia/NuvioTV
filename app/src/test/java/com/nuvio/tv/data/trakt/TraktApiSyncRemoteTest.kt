package com.nuvio.tv.data.trakt

import com.nuvio.tv.data.local.TraktAuthDataStore
import com.nuvio.tv.data.local.TraktAuthState
import com.nuvio.tv.data.remote.api.TraktApi
import com.nuvio.tv.data.remote.dto.trakt.TraktLastActivitiesResponseDto
import com.nuvio.tv.data.remote.dto.trakt.TraktPlaybackItemDto
import com.nuvio.tv.data.remote.dto.trakt.TraktWatchedShowItemDto
import com.nuvio.tv.data.repository.TraktAuthService
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import okhttp3.Headers.Companion.headersOf
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory

class TraktApiSyncRemoteTest {

    private val moshi = Moshi.Builder().build()

    private val watchedShowsJson = """
        [
          {
            "plays": 3,
            "last_watched_at": "2026-02-01T20:00:00.000Z",
            "last_updated_at": "2026-02-01T20:00:00.000Z",
            "reset_at": "2026-01-01T00:00:00.000Z",
            "show": {
              "title": "Breaking Bad",
              "year": 2008,
              "ids": {"trakt": 1388, "slug": "breaking-bad", "tvdb": 81189, "imdb": "tt0903747", "tmdb": 1396, "plex": {"guid": "5d9c086c46115600200aa2fe", "slug": "breaking-bad"}},
              "aired_episodes": 62
            },
            "seasons": [
              {"number": 1, "episodes": [
                {"number": 1, "plays": 1, "last_watched_at": "2020-03-01T20:00:00.000Z"},
                {"number": 2, "plays": 2, "last_watched_at": "2026-02-01T20:00:00.000Z"}
              ]}
            ]
          }
        ]
    """.trimIndent()

    private val playbackJson = """
        [
          {
            "progress": 18.0503,
            "paused_at": "2026-06-21T18:33:04.000Z",
            "id": 1782072247,
            "type": "episode",
            "episode": {"season": 2, "number": 1, "title": "Home Away from Home", "ids": {"trakt": 13964385, "tvdb": 11585254, "imdb": "tt33566895", "tmdb": 6900379}},
            "show": {"title": "Sugar", "year": 2024, "ids": {"trakt": 196180, "slug": "sugar-2024", "tvdb": 421070, "imdb": "tt16418808", "tmdb": 203744}}
          }
        ]
    """.trimIndent()

    private val activitiesJson = """
        {
          "all": "2026-12-09T09:10:19.000Z",
          "movies": {"watched_at": "2026-05-07T10:54:36.000Z", "paused_at": "2026-03-30T08:20:05.000Z", "hidden_at": "2026-03-30T07:42:46.000Z"},
          "episodes": {"watched_at": "2026-09-22T06:01:31.000Z", "paused_at": "2026-12-09T09:10:19.000Z"},
          "shows": {"hidden_at": "2026-04-03T20:56:58.000Z", "dropped_at": "2026-05-28T21:42:11.000Z"}
        }
    """.trimIndent()

    private val authService = mockk<TraktAuthService> {
        coEvery { executeAuthorizedRequest<Any>(false, any()) } coAnswers {
            secondArg<suspend (String) -> Response<Any>>().invoke("Bearer token")
        }
        coEvery { executeAuthorizedRequest<Any>(any()) } coAnswers {
            firstArg<suspend (String) -> Response<Any>>().invoke("Bearer token")
        }
    }

    private inline fun <reified T> parseList(raw: String): List<T> =
        moshi.adapter<List<T>>(Types.newParameterizedType(List::class.java, T::class.java)).fromJson(raw)!!

    private fun <T> page(items: List<T>, page: Int, pageCount: Int): Response<List<T>> =
        Response.success(
            items,
            headersOf("X-Pagination-Page", "$page", "X-Pagination-Page-Count", "$pageCount")
        )

    @Test
    fun `activities keep the show dropped and hidden markers`() = runTest {
        val api = mockk<TraktApi> {
            coEvery { getLastActivities(any()) } returns
                Response.success(moshi.adapter(TraktLastActivitiesResponseDto::class.java).fromJson(activitiesJson))
        }

        val activities = TraktApiSyncRemote(api, authService).fetchActivities()

        assertEquals("2026-12-09T09:10:19.000Z", activities.all)
        assertEquals("2026-05-28T21:42:11.000Z", activities.showsDroppedAt)
        assertEquals("2026-04-03T20:56:58.000Z", activities.showsHiddenAt)
        assertEquals("2026-12-09T09:10:19.000Z", activities.episodesPausedAt)
    }

    @Test
    fun `activity limits reach the sync caller without an internal retry`() = runTest {
        val store = mockk<TraktAuthDataStore> {
            coEvery { getCurrentState() } returns TraktAuthState(
                accessToken = "token", refreshToken = "refresh",
                createdAt = System.currentTimeMillis() / 1000, expiresIn = 3600
            )
        }
        MockWebServer().use { server ->
            val api = Retrofit.Builder().baseUrl(server.url("/"))
                .addConverterFactory(MoshiConverterFactory.create(moshi))
                .build().create(TraktApi::class.java)
            val auth = spyk(TraktAuthService(mockk(), api, store, mockk())) {
                every { hasRequiredCredentials() } returns true
            }
            val remote = TraktApiSyncRemote(api, auth)
            server.enqueue(MockResponse().setResponseCode(420).setHeader("Retry-After", "900"))
            server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "120"))
            server.enqueue(MockResponse().setResponseCode(420))

            for (expectedMs in listOf(900_000L, 120_000L, TRAKT_AUTOMATIC_REFRESH_INTERVAL_MS)) {
                val error = runCatching { remote.fetchActivities() }.exceptionOrNull()
                assertEquals(expectedMs, (error as TraktActivityRateLimit).retryAfterMs)
            }
            assertEquals(3, server.requestCount)
        }
    }

    @Test
    fun `watched shows keep the reset and every episode`() = runTest {
        val items = parseList<TraktWatchedShowItemDto>(watchedShowsJson)
        val api = mockk<TraktApi> {
            coEvery { getWatchedShows(any(), "full,progress", 1, 250) } returns page(items, 1, 1)
        }

        val show = TraktApiSyncRemote(api, authService).fetchWatchedShows().single()

        assertEquals(ms("2026-01-01T00:00:00Z"), show.resetAtMs)
        assertEquals(TraktSyncIds(trakt = 1388, slug = "breaking-bad", imdb = "tt0903747", tmdb = 1396, tvdb = 81189), show.media.ids)
        assertEquals(listOf(1 to 1, 1 to 2), show.episodes.map { it.season to it.number })
        assertEquals(listOf(1 to 2), show.countedEpisodes().map { it.season to it.number })
    }

    @Test
    fun `every page is read with an explicit limit`() = runTest {
        val items = parseList<TraktWatchedShowItemDto>(watchedShowsJson)
        val api = mockk<TraktApi> {
            coEvery { getWatchedShows(any(), "full,progress", 1, 250) } returns page(items, 1, 2)
            coEvery { getWatchedShows(any(), "full,progress", 2, 250) } returns page(items, 2, 2)
        }

        val shows = TraktApiSyncRemote(api, authService).fetchWatchedShows()

        assertEquals(2, shows.size)
        coVerify(exactly = 0) { api.getWatchedShows(any(), any(), 3, any()) }
    }

    @Test
    fun `playback rows keep the episode and the position`() = runTest {
        val items = parseList<TraktPlaybackItemDto>(playbackJson)
        val api = mockk<TraktApi> {
            coEvery { getPlayback(any(), "movies", null, null, 1, 250) } returns page(emptyList(), 1, 1)
            coEvery { getPlayback(any(), "episodes", null, null, 1, 250) } returns page(items, 1, 1)
        }

        val playback = TraktApiSyncRemote(api, authService).fetchPlayback().single()

        assertEquals(1782072247L, playback.id)
        assertEquals(18.0503f, playback.progress)
        assertEquals(ms("2026-06-21T18:33:04Z"), playback.pausedAtMs)
        assertEquals(TraktSyncPlaybackEpisode(2, 1, "Home Away from Home", 13964385), playback.episode)
        assertEquals("tt16418808", playback.show?.ids?.imdb)
        assertNull(playback.movie)
    }

    @Test
    fun `a failed page fails the whole read`() = runTest {
        val api = mockk<TraktApi> {
            coEvery { getWatched(any(), "movies", "full", 1, 250) } returns
                Response.error(502, "".toResponseBody())
        }

        try {
            TraktApiSyncRemote(api, authService).fetchWatchedMovies()
            fail("expected a failure")
        } catch (_: IOException) {
        }
    }

    private fun movieItem(trakt: Int) = parseList<com.nuvio.tv.data.remote.dto.trakt.TraktWatchedMovieItemDto>(
        """[{"plays":1,"last_watched_at":"2026-01-01T00:00:00.000Z","movie":{"title":"Movie $trakt","year":2000,"ids":{"trakt":$trakt}}}]"""
    )

    @Test
    fun `later pages are read in parallel and kept in order`() = kotlinx.coroutines.runBlocking {
        val running = AtomicInteger()
        val peak = AtomicInteger()
        val api = mockk<TraktApi> {
            coEvery { getWatched(any(), "movies", "full", any(), 250) } coAnswers {
                val page = arg<Int>(3)
                peak.accumulateAndGet(running.incrementAndGet(), ::maxOf)
                delay(50)
                running.decrementAndGet()
                page(movieItem(page), page, 10)
            }
        }

        val movies = TraktApiSyncRemote(api, authService).fetchWatchedMovies()

        assertEquals((1..10).toList(), movies.map { it.media.ids.trakt })
        assertTrue("peak ${peak.get()}", peak.get() in 2..4)
    }

    @Test
    fun `a failed later page fails the whole read`() = runTest {
        val api = mockk<TraktApi> {
            coEvery { getWatched(any(), "movies", "full", 1, 250) } returns page(movieItem(1), 1, 3)
            coEvery { getWatched(any(), "movies", "full", 2, 250) } returns page(movieItem(2), 2, 3)
            coEvery { getWatched(any(), "movies", "full", 3, 250) } returns Response.error(502, "".toResponseBody())
        }

        try {
            TraktApiSyncRemote(api, authService).fetchWatchedMovies()
            fail("expected a failure")
        } catch (_: IOException) {
        }
    }

    @Test
    fun `pages without a page count are read until a short page`() = runTest {
        val full = (1..250).flatMap { movieItem(it) }
        val api = mockk<TraktApi> {
            coEvery { getWatched(any(), "movies", "full", 1, 250) } returns Response.success(full)
            coEvery { getWatched(any(), "movies", "full", 2, 250) } returns Response.success(movieItem(251))
        }

        val movies = TraktApiSyncRemote(api, authService).fetchWatchedMovies()

        assertEquals(251, movies.size)
        coVerify(exactly = 0) { api.getWatched(any(), any(), any(), 3, any()) }
    }
}
