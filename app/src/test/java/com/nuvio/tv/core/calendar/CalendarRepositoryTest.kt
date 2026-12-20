package com.nuvio.tv.core.calendar

import android.content.Context
import com.nuvio.tv.cachedNextUp
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.core.player.PlayerSessionTracker
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.CalendarSnapshot
import com.nuvio.tv.data.local.CalendarStore
import com.nuvio.tv.data.local.ContinueWatchingEnrichmentCache
import com.nuvio.tv.data.remote.supabase.CalendarRemoteSeries
import com.nuvio.tv.data.remote.supabase.SupabaseCalendarRemoteDataSource
import com.nuvio.tv.domain.model.AuthState
import com.nuvio.tv.domain.model.CalendarEpisode
import com.nuvio.tv.domain.model.CalendarSeries
import com.nuvio.tv.domain.model.EpisodeSchedule
import com.nuvio.tv.domain.model.EpisodeScheduleResult
import com.nuvio.tv.domain.model.LibraryEntry
import com.nuvio.tv.domain.repository.LibraryRepository
import com.nuvio.tv.domain.repository.MetaRepository
import com.nuvio.tv.domain.repository.WatchProgressRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant
import java.time.LocalDate
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

class CalendarRepositoryTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val authState = MutableStateFlow<AuthState>(AuthState.FullAccount("user", "user@example.com"))
    private val fetched: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val pushed: MutableList<List<CalendarSeries>> = Collections.synchronizedList(mutableListOf())
    private val remoteRows = mutableListOf<CalendarRemoteSeries>()
    private val concurrent = AtomicInteger()
    private val peakConcurrency = AtomicInteger()
    private var pushFailures = 0

    private val remote = mockk<SupabaseCalendarRemoteDataSource> {
        coEvery { pull(any(), any()) } answers { remoteRows.toList() }
        coEvery { push(any(), any()) } answers {
            if (pushFailures > 0) {
                pushFailures--
                error("offline")
            }
            pushed += secondArg<List<CalendarSeries>>()
        }
    }

    private val metaRepository = mockk<MetaRepository> {
        coEvery { getEpisodeSchedule(any(), any()) } coAnswers {
            val id = secondArg<String>()
            peakConcurrency.accumulateAndGet(concurrent.incrementAndGet(), ::maxOf)
            delay(20)
            concurrent.decrementAndGet()
            fetched += id
            EpisodeScheduleResult.Found(
                EpisodeSchedule(
                    name = "Name $id",
                    poster = null,
                    background = null,
                    logo = null,
                    episodes = listOf(CalendarEpisode("$id:1:1", 1, 1, "Pilot", upcomingRelease()))
                )
            )
        }
    }

    @Test
    fun `first refresh fetches every series, saves them and pushes one batch`() = runBlocking {
        val repository = newRepository(libraryIds = (1..8).map { "tt$it" })

        refreshAndWait(repository, 1)

        assertEquals((1..8).map { "tt$it" }.toSet(), fetched.toSet())
        assertTrue(peakConcurrency.get() <= CALENDAR_FETCH_CONCURRENCY)
        assertEquals(1, pushed.size)
        assertEquals(8, pushed.single().size)
        assertEquals(8, repository.series.first().size)
        assertEquals(8, newStore().read("user_p1").series.size)
    }

    @Test
    fun `library movies get their digital release from TMDB and are not synced`() = runBlocking {
        val repository = newRepository(libraryIds = listOf("tt1"), movieIds = listOf("tt-movie"))

        refreshAndWait(repository, 1)

        assertEquals(listOf("tt1"), fetched.toList())
        assertEquals(listOf("tt-movie"), movieFetches.toList())
        assertEquals(listOf("tt1"), pushed.single().map { it.contentId })
        val movie = repository.series.first().single { it.contentId == "tt-movie" }
        assertEquals("movie", movie.contentType)
        assertEquals(LocalDate.now().plusDays(10).toString(), movie.episodes.single().released)
    }

    @Test
    fun `rows refreshed by another device are not fetched again`() = runBlocking {
        val now = System.currentTimeMillis()
        remoteRows += CalendarRemoteSeries(
            contentId = "tt1",
            name = "From another device",
            fetchedAt = now,
            nextRefreshAt = now + 86_400_000L,
            updatedAt = "2026-11-30T10:00:00+00:00"
        )
        val repository = newRepository(libraryIds = listOf("tt1", "tt2"))

        refreshAndWait(repository, 1)

        assertEquals(listOf("tt2"), fetched.toList())
        assertEquals(listOf("tt2"), pushed.single().map { it.contentId })
        assertEquals("From another device", repository.series.first().first { it.contentId == "tt1" }.name)
    }

    @Test
    fun `a second refresh with nothing due makes no requests`() = runBlocking {
        val repository = newRepository(libraryIds = listOf("tt1", "tt2"))
        refreshAndWait(repository, 1)
        fetched.clear()
        pushed.clear()

        refreshAndWait(repository, 2)

        assertTrue(fetched.isEmpty())
        assertTrue(pushed.isEmpty())
    }

    @Test
    fun `expiring the calendar makes every series due again`() = runBlocking {
        val repository = newRepository(libraryIds = listOf("tt1", "tt2"))
        refreshAndWait(repository, 1)
        fetched.clear()

        repository.expireAll()
        refreshAndWait(repository, 2)

        assertEquals(setOf("tt1", "tt2"), fetched.toSet())
    }

    @Test
    fun `signed out profiles refresh locally without the server`() = runBlocking {
        authState.value = AuthState.SignedOut
        val repository = newRepository(libraryIds = listOf("tt1"))

        refreshAndWait(repository, 1)

        assertEquals(listOf("tt1"), fetched.toList())
        coVerify(exactly = 0) { remote.pull(any(), any()) }
        coVerify(exactly = 0) { remote.push(any(), any()) }
        assertEquals(1, newStore().read("local_p1").series.size)
    }

    @Test
    fun `a failed push is retried on the next refresh`() = runBlocking {
        pushFailures = 1
        val repository = newRepository(libraryIds = listOf("tt1"))

        refreshAndWait(repository, 1)
        assertEquals(setOf("tt1"), newStore().read("user_p1").pending)

        refreshAndWait(repository, 2)
        assertEquals(listOf("tt1"), pushed.single().map { it.contentId })
        assertTrue(newStore().read("user_p1").pending.isEmpty())
        assertEquals(1, fetched.size)
    }

    @Test
    fun `fetching waits while the player is open`() = runBlocking {
        val repository = newRepository(libraryIds = listOf("tt1"))
        val session = PlayerSessionTracker.open()
        try {
            repository.refresh()
            delay(300)
            assertTrue(fetched.isEmpty())
        } finally {
            session.close()
        }

        withTimeout(5_000) { repository.completedRefreshes.first { it >= 1 } }
        assertEquals(listOf("tt1"), fetched.toList())
    }

    @Test
    fun `after a switch the calendar pairs the new profile's stored rows with its own Next Up rows`() = runBlocking {
        // More followed series than the target limit so the first two stay only via CW or calendar.
        val libraryIds = (0 until CALENDAR_MAX_TARGETS + 2).map { "tt%07d".format(it) }
        val (p1CwId, p2CalId) = libraryIds[0] to libraryIds[1]
        val activeProfile = MutableStateFlow(1)
        val nowMs = System.currentTimeMillis()
        newStore().write(
            "user_p2",
            CalendarSnapshot(listOf(CalendarSeries(p2CalId, "series", episodes = listOf(CalendarEpisode("$p2CalId:1:1", 1, 1, "Pilot", upcomingRelease())), fetchedAt = nowMs, nextRefreshAt = nowMs + 86_400_000L)))
        )
        val p1NextUp = listOf(cachedNextUp(p1CwId, season = 2, episode = 1, episodeTitle = null, hasAired = false))
        val cwCache = mockk<ContinueWatchingEnrichmentCache> {
            every { snapshotVersion } returns MutableStateFlow(1)
            coEvery { getNextUpSnapshot() } answers { if (activeProfile.value == 1) p1NextUp else emptyList() }
            coEvery { getNextUpSnapshot(1) } returns p1NextUp
            coEvery { getNextUpSnapshot(2) } returns emptyList()
        }
        val repository = newRepository(libraryIds, activeProfile, cwCache)
        val latest = MutableStateFlow<List<String>>(emptyList())
        val collector = launch(Dispatchers.IO) { repository.targets.collect { latest.value = it.map { s -> s.contentId } } }
        try {
            withTimeout(5_000) { latest.first { p1CwId in it } }
            activeProfile.value = 2
            val afterSwitch = withTimeout(5_000) { latest.first { p2CalId in it } }
            assertFalse(p1CwId in afterSwitch)
        } finally {
            collector.cancelAndJoin()
        }
    }

    private suspend fun refreshAndWait(repository: CalendarRepository, runs: Int) {
        repository.refresh()
        withTimeout(5_000) { repository.completedRefreshes.first { it >= runs } }
    }

    private fun newStore(): CalendarStore {
        val context = mockk<Context> { every { filesDir } returns folder.root }
        return CalendarStore(context)
    }

    private val movieFetches: MutableList<String> = Collections.synchronizedList(mutableListOf())

    private val movieReleases = mockk<MovieDigitalReleaseSource> {
        coEvery { fetch(any()) } coAnswers {
            val id = firstArg<CalendarTarget>().contentId
            movieFetches += id
            EpisodeScheduleResult.Found(
                EpisodeSchedule(
                    name = null,
                    poster = null,
                    background = null,
                    logo = null,
                    episodes = listOf(digitalReleaseEntry(id, LocalDate.now().plusDays(10)))
                )
            )
        }
    }

    private fun newRepository(
        libraryIds: List<String>,
        activeProfile: MutableStateFlow<Int> = MutableStateFlow(1),
        cwEnrichmentCache: ContinueWatchingEnrichmentCache = mockk {
            every { snapshotVersion } returns MutableStateFlow(0)
            coEvery { getNextUpSnapshot(any()) } returns emptyList()
        },
        movieIds: List<String> = emptyList()
    ): CalendarRepository {
        val authManager = mockk<AuthManager> { every { authState } returns this@CalendarRepositoryTest.authState }
        val profileManager = mockk<ProfileManager> { every { activeProfileId } returns activeProfile }
        val libraryRepository = mockk<LibraryRepository> {
            every { libraryItems } returns flowOf(
                libraryIds.mapIndexed { index, id -> libraryEntry(id, index.toLong()) } +
                    movieIds.mapIndexed { index, id -> libraryEntry(id, index.toLong(), type = "movie") }
            )
        }
        val watchProgressRepository = mockk<WatchProgressRepository> {
            every { allProgress } returns flowOf(emptyList())
            every { watchedItems } returns flowOf(emptyList())
            every { observeNextUpSeeds() } returns flowOf(emptyList())
            every { isDroppedShow(any()) } returns false
            coEvery { getWatchedShowEpisodes() } returns emptyMap()
            coEvery { getShowIdSiblings() } returns emptyMap()
        }
        return CalendarRepository(
            store = newStore(),
            remote = remote,
            metaRepository = metaRepository,
            authManager = authManager,
            profileManager = profileManager,
            libraryRepository = libraryRepository,
            watchProgressRepository = watchProgressRepository,
            cwEnrichmentCache = cwEnrichmentCache,
            movieReleases = movieReleases
        )
    }

    private fun upcomingRelease(): String = Instant.now().plusSeconds(3 * 86_400L).toString()

    private fun libraryEntry(id: String, listedAt: Long, type: String = "series") = LibraryEntry(
        id = id,
        type = type,
        name = id,
        poster = null,
        background = null,
        logo = null,
        description = null,
        releaseInfo = null,
        imdbRating = null,
        genres = emptyList(),
        addonBaseUrl = null,
        listedAt = listedAt
    )
}
