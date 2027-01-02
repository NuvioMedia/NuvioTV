package com.nuvio.tv.data.repository

import android.content.Context
import com.nuvio.tv.R
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.remote.api.TraktApi
import com.nuvio.tv.data.remote.dto.trakt.TraktIdsDto
import com.nuvio.tv.data.remote.dto.trakt.TraktListIdsDto
import com.nuvio.tv.data.remote.dto.trakt.TraktListItemDto
import com.nuvio.tv.data.remote.dto.trakt.TraktListItemsMutationResponseDto
import com.nuvio.tv.data.remote.dto.trakt.TraktListMutationCountDto
import com.nuvio.tv.data.remote.dto.trakt.TraktListSummaryDto
import com.nuvio.tv.data.remote.dto.trakt.TraktShowDto
import com.nuvio.tv.data.trakt.TraktSyncActivities
import com.nuvio.tv.data.trakt.TraktSyncSnapshot
import com.nuvio.tv.data.trakt.TraktSyncState
import com.nuvio.tv.domain.model.LibraryEntryInput
import com.nuvio.tv.domain.model.LibraryListPrivacy
import com.nuvio.tv.domain.model.ListMembershipChanges
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class TraktLibraryServiceDiskCacheTest {

    private fun newStore() = FakeTraktLibraryStorage()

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
        store: FakeTraktLibraryStorage,
        activeProfileId: MutableStateFlow<Int> = MutableStateFlow(1),
        watchlistShows: suspend () -> Response<List<TraktListItemDto>>,
        personalLists: suspend () -> Response<List<TraktListSummaryDto>> = { Response.success(emptyList()) },
        syncState: MutableStateFlow<TraktSyncState> = MutableStateFlow(TraktSyncState()),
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
        return TraktLibraryService(
            appContext = appContext,
            traktApi = traktApi,
            traktAuthService = traktAuthService,
            profileManager = profileManager,
            storage = store,
            syncRepository = mockk(relaxed = true) {
                every { state } returns syncState
            }
        )
    }

    @Test
    fun `profile switch hides the previous profile library while its refresh is still running`() = runBlocking {
        val store = newStore()
        val activeProfileId = MutableStateFlow(1)
        val fetches = AtomicInteger(0)
        val secondFetchStarted = CompletableDeferred<Unit>()
        val releaseSecondFetch = CompletableDeferred<Unit>()
        val service = createService(
            store = store,
            activeProfileId = activeProfileId,
            watchlistShows = {
                when (fetches.incrementAndGet()) {
                    1 -> Response.success(listOf(showItem("tt0000001", "Alice Show")))
                    2 -> {
                        secondFetchStarted.complete(Unit)
                        releaseSecondFetch.await()
                        Response.success(listOf(showItem("tt0000001", "Alice Show")))
                    }
                    else -> Response.success(emptyList())
                }
            }
        )
        assertEquals(
            listOf("tt0000001"),
            withTimeout(2_000) { service.observeAllItems().first { it.isNotEmpty() } }.map { it.id }
        )

        val pendingRefresh = launch { service.refreshNow() }
        withTimeout(2_000) { secondFetchStarted.await() }

        activeProfileId.value = 2

        assertTrue(withTimeout(1_000) { service.observeAllItems().first { it.isEmpty() } }.isEmpty())
        assertTrue(
            withTimeout(1_000) { service.observeMembership("tt0000001", "series").first { it.isEmpty() } }.isEmpty()
        )

        releaseSecondFetch.complete(Unit)
        pendingRefresh.join()
        assertTrue(store.read(2)?.entriesByList?.values.orEmpty().flatten().none { it.id == "tt0000001" })
    }

    @Test
    fun `persisted snapshot emits immediately while network is pending and survives offline restart`() = runBlocking {
        val store = newStore()
        val firstService = createService(
            store = store,
            watchlistShows = { Response.success(listOf(showItem("tt0000001", "Cached Show"))) }
        )

        val initial = withTimeout(2_000) { firstService.observeAllItems().first { it.isNotEmpty() } }
        assertEquals(listOf("tt0000001"), initial.map { it.id })
        waitUntil { store.read(1)?.entriesByList?.get(TraktLibraryService.WATCHLIST_KEY)?.map { it.id } == listOf("tt0000001") }

        // Cold start with a pending network fetch: observers must immediately emit the disk snapshot.
        val fetchStarted = CompletableDeferred<Unit>()
        val releaseNetwork = CompletableDeferred<Unit>()
        val pendingService = createService(
            store = store,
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

        // Cold start while offline: disk cache populates immediately, failed attempt throttles ensureFresh,
        // and explicit refreshNow still fetches once online.
        val offline = AtomicBoolean(true)
        val offlineFetches = AtomicInteger(0)
        val offlineService = createService(
            store = store,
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

        val offlineRestart = createService(
            store = store,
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
    fun `disconnect clears memory state and the stored snapshot for the profile`() = runBlocking {
        val store = newStore()
        val connected = AtomicBoolean(true)
        val service = createService(
            store = store,
            // Observing the library starts a refresh, which must not bring the title back.
            watchlistShows = {
                if (!connected.get()) throw IOException("disconnected")
                Response.success(listOf(showItem("tt0000001", "Show")))
            }
        )

        waitUntil { store.read(1) != null }
        assertNotNull(store.read(1))

        connected.set(false)
        service.clearCurrentProfile()

        assertNull(store.read(1))
        assertTrue(withTimeout(2_000) { service.observeAllItems().first { it.isEmpty() } }.isEmpty())
    }

    @Test
    fun `profile switching isolates cached snapshots and cancels stale in-flight refreshes`() = runBlocking {
        val store = newStore()
        val activeProfile = MutableStateFlow(1)
        val profile1SlowFetchStarted = CompletableDeferred<Unit>()
        val releaseProfile1SlowFetch = CompletableDeferred<Unit>()
        val blockProfile1 = AtomicBoolean(false)

        val service = createService(
            store = store,
            activeProfileId = activeProfile,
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
    fun `confirmed mutations persist to disk while failed mutations roll back memory and keep disk intact`() = runBlocking {
        val store = newStore()
        val service = createService(
            store = store,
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

    private fun syncState(watchlist: String, lists: String) = TraktSyncState(
        snapshot = TraktSyncSnapshot(
            activities = TraktSyncActivities(watchlistUpdatedAt = watchlist, listsUpdatedAt = lists)
        )
    )

    private inner class ChangedListsFixture {
        val store = newStore()
        val state = MutableStateFlow(syncState("w1", "l1"))
        val watchlistFetches = AtomicInteger(0)
        val indexFetches = AtomicInteger(0)
        val itemFetches = ConcurrentHashMap<String, Int>()
        @Volatile var watchlist = listOf(showItem("tt0000001", "Watchlist Show"))
        @Volatile var listDates = mapOf(7L to "a1", 8L to "b1")
        @Volatile var beforeWatchlist: suspend () -> Unit = {}

        fun start() = createService(
            store = store,
            syncState = state,
            watchlistShows = {
                watchlistFetches.incrementAndGet()
                val shows = watchlist
                beforeWatchlist()
                Response.success(shows)
            },
            personalLists = {
                indexFetches.incrementAndGet()
                Response.success(
                    listDates.map { (id, date) ->
                        TraktListSummaryDto(
                            name = "List $id",
                            type = "personal",
                            updatedAt = date,
                            ids = TraktListIdsDto(trakt = id, slug = "list-$id")
                        )
                    }
                )
            },
            traktApiExtra = { api ->
                coEvery {
                    api.getUserListItems(any(), any(), any(), any(), any(), any(), any(), any(), any())
                } coAnswers {
                    val listId = thirdArg<String>()
                    if (arg<String>(3) == "show") {
                        itemFetches.merge(listId, 1, Int::plus)
                        Response.success(listOf(showItem("tt000010$listId", "List Show", rank = listId.toInt())))
                    } else {
                        Response.success(emptyList())
                    }
                }
                coEvery { api.addToWatchlist(any(), any()) } returns Response.success(
                    TraktListItemsMutationResponseDto(added = TraktListMutationCountDto(shows = 1))
                )
            }
        )

        suspend fun awaitStored(watchlistDate: String, listsDate: String) = waitUntil {
            store.read(1)?.markers?.let {
                it.watchlistUpdatedAt == watchlistDate && it.listsUpdatedAt == listsDate
            } == true
        }
    }

    @Test
    fun `restart fetches nothing while the Trakt dates stay the same`() = runBlocking {
        val fixture = ChangedListsFixture()
        fixture.start()
        fixture.awaitStored("w1", "l1")

        val restarted = fixture.start()
        withTimeout(2_000) { restarted.observeAllItems().first { it.size == 3 } }
        restarted.ensureFresh()

        assertEquals(1, fixture.watchlistFetches.get())
        assertEquals(1, fixture.indexFetches.get())
        assertEquals(mapOf("7" to 1, "8" to 1), fixture.itemFetches.toMap())

        restarted.refreshNow()
        assertEquals(2, fixture.watchlistFetches.get())
        assertEquals(mapOf("7" to 2, "8" to 2), fixture.itemFetches.toMap())
    }

    @Test
    fun `a changed date fetches only what changed`() = runBlocking {
        val fixture = ChangedListsFixture()
        val service = fixture.start()
        fixture.awaitStored("w1", "l1")
        // Dates are observed separately from the first fetch, and a change made before that is missed.
        withTimeout(2_000) { fixture.state.subscriptionCount.first { it > 0 } }

        fixture.watchlist = listOf(showItem("tt0000002", "New Show"))
        fixture.state.value = syncState("w2", "l1")
        fixture.awaitStored("w2", "l1")
        assertEquals(2, fixture.watchlistFetches.get())
        assertEquals(1, fixture.indexFetches.get())

        fixture.listDates = mapOf(7L to "a1", 8L to "b2")
        fixture.state.value = syncState("w2", "l2")
        fixture.awaitStored("w2", "l2")
        assertEquals(2, fixture.watchlistFetches.get())
        assertEquals(mapOf("7" to 1, "8" to 2), fixture.itemFetches.toMap())
        assertEquals(
            setOf("tt0000002", "tt0000107", "tt0000108"),
            service.observeAllItems().first().map { it.id }.toSet()
        )
    }

    @Test
    fun `membership does not wait for a refresh and a title added meanwhile is not lost`() = runBlocking {
        val fixture = ChangedListsFixture()
        val service = fixture.start()
        fixture.awaitStored("w1", "l1")
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        fixture.beforeWatchlist = {
            started.complete(Unit)
            release.await()
        }
        val refresh = launch(Dispatchers.Default) { service.refreshNow() }
        withTimeout(2_000) { started.await() }

        val added = LibraryEntryInput(itemId = "tt0000099", itemType = "series", title = "Added", imdbId = "tt0000099")
        withTimeout(1_000) {
            assertEquals(false, service.getMembershipSnapshot(added).listMembership[TraktLibraryService.WATCHLIST_KEY])
            service.applyMembershipChanges(
                added,
                ListMembershipChanges(mapOf(TraktLibraryService.WATCHLIST_KEY to true))
            )
        }
        fixture.watchlist = fixture.watchlist + showItem("tt0000099", "Added", rank = 2)
        release.complete(Unit)
        refresh.join()

        assertEquals(3, fixture.watchlistFetches.get())
        assertTrue(service.observeAllItems().first().any { it.id == "tt0000099" })
    }
}
