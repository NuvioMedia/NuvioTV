package com.nuvio.tv.data.repository

import android.content.Context
import com.nuvio.tv.R
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.TraktAuthDataStore
import com.nuvio.tv.data.local.TraktAuthState
import com.nuvio.tv.data.local.TraktLibraryStore
import com.nuvio.tv.data.remote.api.TraktApi
import com.nuvio.tv.data.remote.dto.trakt.TraktIdsDto
import com.nuvio.tv.data.remote.dto.trakt.TraktListIdsDto
import com.nuvio.tv.data.remote.dto.trakt.TraktListItemDto
import com.nuvio.tv.data.remote.dto.trakt.TraktListItemsMutationResponseDto
import com.nuvio.tv.data.remote.dto.trakt.TraktListMutationCountDto
import com.nuvio.tv.data.remote.dto.trakt.TraktListSummaryDto
import com.nuvio.tv.data.remote.dto.trakt.TraktShowDto
import com.nuvio.tv.domain.model.LibraryEntryInput
import com.nuvio.tv.domain.model.LibraryListPrivacy
import com.nuvio.tv.domain.model.ListMembershipChanges
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import retrofit2.Response
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class TraktLibraryServiceDiskCacheTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val createdServices = mutableListOf<TraktLibraryService>()

    @After
    fun tearDown() {
        createdServices.forEach(TraktLibraryService::shutdownForTest)
        createdServices.clear()
    }

    private fun newStore(): TraktLibraryStore {
        val context = mockk<Context> { every { filesDir } returns folder.root }
        return TraktLibraryStore(context)
    }

    private fun authState(slug: String? = "alice"): TraktAuthState = TraktAuthState(
        accessToken = "access-token",
        refreshToken = "refresh-token",
        username = slug,
        userSlug = slug
    )

    private fun showItem(
        imdb: String,
        title: String,
        rank: Int = 1,
        listedAt: String = "2026-12-01T10:00:00.000Z"
    ): TraktListItemDto = TraktListItemDto(
        rank = rank,
        listedAt = listedAt,
        type = "show",
        show = TraktShowDto(
            title = title,
            year = 2026,
            ids = TraktIdsDto(trakt = rank * 10, imdb = imdb, tmdb = rank * 100)
        )
    )

    private suspend fun waitUntil(timeoutMs: Long = 2_000L, condition: suspend () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!condition()) {
                delay(10)
            }
        }
    }

    private fun createService(
        store: TraktLibraryStore,
        activeProfileId: MutableStateFlow<Int> = MutableStateFlow(1),
        authByProfile: Map<Int, MutableStateFlow<TraktAuthState>>,
        watchlistShows: suspend () -> Response<List<TraktListItemDto>>,
        personalLists: suspend () -> Response<List<TraktListSummaryDto>> = { Response.success(emptyList()) },
        traktApiExtra: (TraktApi) -> Unit = {}
    ): TraktLibraryService {
        val appContext = mockk<Context>(relaxed = true) {
            every { getString(R.string.library_watchlist) } returns "Watchlist"
        }
        val traktApi = mockk<TraktApi>(relaxed = true)
        coEvery {
            traktApi.getUserWatchlist(
                authorization = any(),
                id = any(),
                type = "movies",
                sort = any(),
                extended = any(),
                page = any(),
                limit = any()
            )
        } returns Response.success(emptyList())
        coEvery {
            traktApi.getUserWatchlist(
                authorization = any(),
                id = any(),
                type = "shows",
                sort = any(),
                extended = any(),
                page = any(),
                limit = any()
            )
        } coAnswers { watchlistShows() }
        coEvery {
            traktApi.getUserLists(authorization = any(), id = any())
        } coAnswers { personalLists() }
        traktApiExtra(traktApi)

        val traktAuthService = mockk<TraktAuthService>()
        coEvery {
            traktAuthService.executeAuthorizedRequest<Any>(any())
        } coAnswers {
            val call = firstArg<suspend (String) -> Response<Any>>()
            call("Bearer test-token")
        }
        val profileManager = mockk<ProfileManager> {
            every { this@mockk.activeProfileId } returns activeProfileId
        }
        val traktAuthDataStore = mockk<TraktAuthDataStore> {
            every { stateForProfile(any()) } answers {
                authByProfile[firstArg()] ?: MutableStateFlow(TraktAuthState())
            }
        }
        return TraktLibraryService(
            appContext = appContext,
            traktApi = traktApi,
            traktAuthService = traktAuthService,
            profileManager = profileManager,
            traktAuthDataStore = traktAuthDataStore,
            libraryStore = store
        ).also { createdServices += it }
    }

    @Test
    fun `persisted snapshot emits immediately while network is pending and survives offline restart`() = runBlocking {
        val store = newStore()
        val auth1 = MutableStateFlow(authState("alice"))
        val firstService = createService(
            store = store,
            authByProfile = mapOf(1 to auth1),
            watchlistShows = { Response.success(listOf(showItem("tt0000001", "Cached Show"))) }
        )

        val initial = withTimeout(2_000) { firstService.observeAllItems().first { it.isNotEmpty() } }
        assertEquals(listOf("tt0000001"), initial.map { it.id })
        waitUntil { store.read(1)?.entriesByList?.get(TraktLibraryService.WATCHLIST_KEY)?.map { it.id } == listOf("tt0000001") }
        assertEquals("alice", store.read(1)?.accountKey)
        firstService.shutdownForTest()

        // Cold start with a pending network fetch: observers must immediately emit the disk snapshot.
        val fetchStarted = CompletableDeferred<Unit>()
        val releaseNetwork = CompletableDeferred<Unit>()
        val pendingService = createService(
            store = store,
            authByProfile = mapOf(1 to auth1),
            watchlistShows = {
                fetchStarted.complete(Unit)
                releaseNetwork.await()
                Response.success(listOf(showItem("tt0000003", "Network Show")))
            }
        )
        withTimeout(2_000) { fetchStarted.await() }
        assertEquals(
            listOf("tt0000001"),
            withTimeout(1_000) { pendingService.observeAllItems().first { it.isNotEmpty() } }.map { it.id }
        )
        assertEquals(
            setOf(TraktLibraryService.WATCHLIST_KEY),
            withTimeout(1_000) { pendingService.observeMembership("tt0000001", "series").first { it.isNotEmpty() } }
        )
        releaseNetwork.complete(Unit)
        waitUntil { store.read(1)?.entriesByList?.get(TraktLibraryService.WATCHLIST_KEY)?.map { it.id } == listOf("tt0000003") }
        pendingService.shutdownForTest()

        // Cold start while offline: disk cache populates immediately, failed attempt throttles ensureFresh,
        // and explicit refreshNow still fetches once online.
        val offline = AtomicBoolean(true)
        val offlineFetches = AtomicInteger(0)
        val offlineService = createService(
            store = store,
            authByProfile = mapOf(1 to auth1),
            watchlistShows = {
                offlineFetches.incrementAndGet()
                if (offline.get()) throw IOException("offline")
                Response.success(listOf(showItem("tt0000002", "Fresh Show")))
            }
        )

        val restoredItems = withTimeout(2_000) { offlineService.observeAllItems().first { it.isNotEmpty() } }
        assertEquals(listOf("tt0000003"), restoredItems.map { it.id })
        assertEquals(
            listOf(TraktLibraryService.WATCHLIST_KEY),
            withTimeout(2_000) { offlineService.observeListTabs().first { it.isNotEmpty() } }.map { it.key }
        )
        assertEquals(
            setOf(TraktLibraryService.WATCHLIST_KEY),
            withTimeout(2_000) { offlineService.observeMembership("tt0000003", "series").first { it.isNotEmpty() } }
        )
        waitUntil { offlineFetches.get() >= 1 && !offlineService.observeIsRefreshing().first() }
        val attemptsAfterInitialFailure = offlineFetches.get()

        // Non-forced ensureFresh within TTL must be throttled after a failed attempt when cached data exists.
        offlineService.ensureFresh()
        assertEquals(attemptsAfterInitialFailure, offlineFetches.get())

        // Forced refreshNow still updates memory and disk once network recovers.
        offline.set(false)
        offlineService.refreshNow()

        assertEquals(
            listOf("tt0000002"),
            withTimeout(2_000) { offlineService.observeAllItems().first { it.firstOrNull()?.id == "tt0000002" } }.map { it.id }
        )
        waitUntil { store.read(1)?.entriesByList?.get(TraktLibraryService.WATCHLIST_KEY)?.map { it.id } == listOf("tt0000002") }
    }

    @Test
    fun `service round trip preserves multi-list membership, aliases, and ordering across restart`() = runBlocking {
        val store = newStore()
        val auth1 = MutableStateFlow(authState("alice"))
        val personalTabDto = TraktListSummaryDto(
            name = "Favorites",
            description = "Best shows",
            privacy = "private",
            type = "personal",
            sortBy = "rank",
            sortHow = "asc",
            ids = TraktListIdsDto(trakt = 77L, slug = "favorites")
        )
        val sharedShow = showItem("tt1000001", "Shared Show", rank = 1, listedAt = "2026-12-02T10:00:00.000Z")
        val olderShow = showItem("tt1000002", "Older Show", rank = 2, listedAt = "2026-12-01T10:00:00.000Z")

        val firstService = createService(
            store = store,
            authByProfile = mapOf(1 to auth1),
            watchlistShows = { Response.success(listOf(sharedShow, olderShow)) },
            personalLists = { Response.success(listOf(personalTabDto)) },
            traktApiExtra = { api ->
                coEvery {
                    api.getUserListItems(
                        authorization = any(),
                        id = any(),
                        listId = "77",
                        type = "movie",
                        extended = any(),
                        page = any(),
                        limit = any(),
                        sortBy = any(),
                        sortHow = any()
                    )
                } returns Response.success(emptyList())
                coEvery {
                    api.getUserListItems(
                        authorization = any(),
                        id = any(),
                        listId = "77",
                        type = "show",
                        extended = any(),
                        page = any(),
                        limit = any(),
                        sortBy = any(),
                        sortHow = any()
                    )
                } returns Response.success(listOf(sharedShow))
            }
        )

        waitUntil { store.read(1)?.listTabs?.size == 2 }
        firstService.shutdownForTest()

        val offlineRestart = createService(
            store = store,
            authByProfile = mapOf(1 to auth1),
            watchlistShows = { throw IOException("offline") }
        )

        val restoredTabs = withTimeout(2_000) { offlineRestart.observeListTabs().first { it.size == 2 } }
        assertEquals(listOf("watchlist", "personal:77"), restoredTabs.map { it.key })

        val restoredItems = withTimeout(2_000) { offlineRestart.observeAllItems().first { it.size == 2 } }
        assertEquals(listOf("tt1000001", "tt1000002"), restoredItems.map { it.id })
        assertEquals(setOf("watchlist", "personal:77"), restoredItems.first().listKeys)
        assertEquals(
            setOf("watchlist", "personal:77"),
            withTimeout(2_000) { offlineRestart.observeMembership("tmdb:100", "series").first { it.isNotEmpty() } }
        )
    }

    @Test
    fun `logout clears memory state and deletes the disk cache for the profile`() = runBlocking {
        val store = newStore()
        val auth1 = MutableStateFlow(authState("alice"))
        val service = createService(
            store = store,
            authByProfile = mapOf(1 to auth1),
            watchlistShows = { Response.success(listOf(showItem("tt0000001", "Show"))) }
        )

        waitUntil { store.read(1) != null }
        assertNotNull(store.read(1))

        auth1.value = TraktAuthState()

        waitUntil { store.read(1) == null }
        assertNull(store.read(1))
        assertTrue(withTimeout(2_000) { service.observeAllItems().first { it.isEmpty() } }.isEmpty())
    }

    @Test
    fun `profile switching isolates cached snapshots and cancels stale in-flight refreshes`() = runBlocking {
        val store = newStore()
        val activeProfile = MutableStateFlow(1)
        val auth1 = MutableStateFlow(authState("alice"))
        val auth2 = MutableStateFlow(authState("bob"))
        val profile1SlowFetchStarted = CompletableDeferred<Unit>()
        val releaseProfile1SlowFetch = CompletableDeferred<Unit>()
        val blockProfile1 = AtomicBoolean(false)

        val service = createService(
            store = store,
            activeProfileId = activeProfile,
            authByProfile = mapOf(1 to auth1, 2 to auth2),
            watchlistShows = {
                if (activeProfile.value == 1) {
                    if (blockProfile1.get()) {
                        profile1SlowFetchStarted.complete(Unit)
                        releaseProfile1SlowFetch.await()
                        Response.success(listOf(showItem("tt9999999", "Stale Profile 1 Fetch")))
                    } else {
                        Response.success(listOf(showItem("tt1111111", "Alice Show")))
                    }
                } else {
                    Response.success(listOf(showItem("tt2222222", "Bob Show")))
                }
            }
        )

        waitUntil { store.read(1)?.entriesByList?.get(TraktLibraryService.WATCHLIST_KEY)?.map { it.id } == listOf("tt1111111") }
        activeProfile.value = 2
        waitUntil { store.read(2)?.entriesByList?.get(TraktLibraryService.WATCHLIST_KEY)?.map { it.id } == listOf("tt2222222") }

        // Switch 2 -> 1 with a blocked network call returning a distinct ID, then quickly back 1 -> 2.
        blockProfile1.set(true)
        activeProfile.value = 1
        withTimeout(2_000) { profile1SlowFetchStarted.await() }
        assertEquals(
            listOf("tt1111111"),
            withTimeout(1_000) { service.observeAllItems().first { it.firstOrNull()?.id == "tt1111111" } }.map { it.id }
        )

        activeProfile.value = 2
        assertEquals(
            listOf("tt2222222"),
            withTimeout(2_000) { service.observeAllItems().first { it.firstOrNull()?.id == "tt2222222" } }.map { it.id }
        )
        releaseProfile1SlowFetch.complete(Unit)
        delay(100)
        assertEquals(
            listOf("tt2222222"),
            withTimeout(1_000) { service.observeAllItems().first() }.map { it.id }
        )
        assertEquals(
            listOf("tt1111111"),
            store.read(1)?.entriesByList?.get(TraktLibraryService.WATCHLIST_KEY)?.map { it.id }
        )
        assertEquals(
            listOf("tt2222222"),
            store.read(2)?.entriesByList?.get(TraktLibraryService.WATCHLIST_KEY)?.map { it.id }
        )
    }

    @Test
    fun `account mismatch discards stale cache and unknown login account does not restore another users cache`() = runBlocking {
        val store = newStore()
        val auth1 = MutableStateFlow(authState(slug = null))
        val fetches = AtomicInteger(0)
        val service = createService(
            store = store,
            authByProfile = mapOf(1 to auth1),
            watchlistShows = {
                val n = fetches.incrementAndGet()
                val imdb = if (n == 1) "tt1000001" else "tt2000002"
                Response.success(listOf(showItem(imdb, "Show $n")))
            }
        )

        withTimeout(2_000) { service.observeAllItems().first { it.firstOrNull()?.id == "tt1000001" } }
        assertEquals(1, fetches.get())

        // Resolving username/slug after token login tags the snapshot without re-fetching.
        auth1.value = authState(slug = "alice")
        waitUntil { store.read(1)?.accountKey == "alice" }
        assertEquals(1, fetches.get())

        // Switching to a different Trakt account on the same profile discards Alice's cache and refetches.
        auth1.value = authState(slug = "bob")
        waitUntil {
            store.read(1)?.accountKey == "bob" &&
                store.read(1)?.entriesByList?.get(TraktLibraryService.WATCHLIST_KEY)?.map { it.id } == listOf("tt2000002")
        }
        service.shutdownForTest()

        // A brand-new login with null accountKey must not display Bob's cached library before fetching.
        val releaseNewLoginFetch = CompletableDeferred<Unit>()
        val newLoginFetchStarted = CompletableDeferred<Unit>()
        val freshLoginService = createService(
            store = store,
            authByProfile = mapOf(1 to MutableStateFlow(authState(slug = null))),
            watchlistShows = {
                newLoginFetchStarted.complete(Unit)
                releaseNewLoginFetch.await()
                Response.success(emptyList())
            }
        )
        withTimeout(2_000) { newLoginFetchStarted.await() }
        assertTrue(withTimeout(1_000) { freshLoginService.observeAllItems().first() }.isEmpty())
        releaseNewLoginFetch.complete(Unit)
        Unit
    }

    @Test
    fun `confirmed mutations persist to disk while failed mutations roll back memory and keep disk intact`() = runBlocking {
        val store = newStore()
        val auth1 = MutableStateFlow(authState("alice"))
        val service = createService(
            store = store,
            authByProfile = mapOf(1 to auth1),
            watchlistShows = { Response.success(listOf(showItem("tt0000001", "Original Show"))) },
            traktApiExtra = { api ->
                coEvery { api.createUserList(any(), any(), any()) } returns Response.success(
                    TraktListSummaryDto(
                        name = "Weekend",
                        description = "Queue",
                        privacy = "private",
                        type = "personal",
                        ids = TraktListIdsDto(trakt = 77L, slug = "weekend")
                    )
                )
                coEvery { api.addToWatchlist(any(), any()) } returns Response.success(
                    TraktListItemsMutationResponseDto(
                        added = TraktListMutationCountDto(shows = 1)
                    )
                )
                coEvery { api.removeFromWatchlist(any(), any()) } returns Response.error(500, "err".toResponseBody())
            }
        )

        waitUntil { store.read(1) != null }

        service.createPersonalList(name = "Weekend", description = "Queue", privacy = LibraryListPrivacy.PRIVATE)
        assertTrue(store.read(1)?.listTabs.orEmpty().any { it.key == "personal:77" })

        val addedItem = LibraryEntryInput(
            itemId = "tt0000099",
            itemType = "series",
            title = "Added Show",
            imdbId = "tt0000099"
        )
        service.applyMembershipChanges(
            item = addedItem,
            changes = ListMembershipChanges(mapOf(TraktLibraryService.WATCHLIST_KEY to true))
        )
        assertTrue(
            store.read(1)?.entriesByList?.get(TraktLibraryService.WATCHLIST_KEY).orEmpty()
                .any { it.id == "tt0000099" }
        )

        // Failed removal must roll back in memory and preserve the item on disk.
        val failure = runCatching {
            service.applyMembershipChanges(
                item = addedItem,
                changes = ListMembershipChanges(mapOf(TraktLibraryService.WATCHLIST_KEY to false))
            )
        }
        assertTrue(failure.isFailure)
        assertTrue(withTimeout(1_000) { service.observeAllItems().first() }.any { it.id == "tt0000099" })
        assertTrue(
            store.read(1)?.entriesByList?.get(TraktLibraryService.WATCHLIST_KEY).orEmpty()
                .any { it.id == "tt0000099" }
        )
    }
}
