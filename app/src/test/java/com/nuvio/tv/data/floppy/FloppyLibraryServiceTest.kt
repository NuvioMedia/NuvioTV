package com.nuvio.tv.data.floppy

import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import com.nuvio.tv.domain.model.LibraryEntryInput
import com.nuvio.tv.domain.model.LibraryListTab
import com.nuvio.tv.domain.model.ListMembershipChanges
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FloppyLibraryServiceTest {
    private val home = FloppyLibraryConnection(1, FloppyCredentials("https://floppy.example.com", "flp_a"))

    @Test
    fun `a connected profile lists its saved titles in the planning tab`() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture(home, titles(movie(603, "tt0133093", "The Matrix"), show(1396, null, "Breaking Bad")))

        val items = f.service.items.first { it.isNotEmpty() }

        assertEquals(listOf("tt0133093", "tmdb:1396"), items.map { it.id })
        assertEquals(listOf("movie", "series"), items.map { it.type })
        assertTrue(items.all { it.listKeys == setOf(FLOPPY_LIBRARY_PLANNING_KEY) && it.trackingProviderId == "floppy" })
        val tab = f.service.tabs.first().single()
        assertEquals(FLOPPY_LIBRARY_PLANNING_KEY, tab.key)
        assertEquals(LibraryListTab.Type.WATCHLIST, tab.type)
        assertFalse("Floppy must never be offered as somewhere to add a title", tab.isMembershipDestination)
        assertEquals(1, f.remote.reads)
    }

    @Test
    fun `without a connection there are no tabs, no items and no request`() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture(null, titles(movie(603, "tt0133093", "The Matrix")))

        f.service.refresh(TrackingRefreshIntent.USER_INITIATED)

        assertTrue(f.service.items.first().isEmpty())
        assertTrue(f.service.tabs.first().isEmpty())
        assertFalse(f.service.isAuthenticated.first())
        assertEquals(0, f.remote.reads)
    }

    @Test
    fun `switching profile never shows the previous profile's titles`() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture(home, titles(movie(603, "tt0133093", "The Matrix")))
        f.service.items.first { it.isNotEmpty() }
        val other = FloppyLibraryConnection(2, FloppyCredentials("https://floppy.example.com", "flp_b"))
        f.remote.next = titles(movie(11, "tt0076759", "Star Wars"))

        f.account.value = other

        val items = f.service.items.first { it.isNotEmpty() }
        assertEquals(listOf("tt0076759"), items.map { it.id })
        f.account.value = home
        f.remote.next = titles(movie(603, "tt0133093", "The Matrix"))
        assertEquals(listOf("tt0133093"), f.service.items.first { it.isNotEmpty() }.map { it.id })
    }

    @Test
    fun `a read that finishes after the profile changed is discarded`() = runTest(UnconfinedTestDispatcher()) {
        val gate = CompletableDeferred<Unit>()
        val f = fixture(home, titles(movie(603, "tt0133093", "The Matrix")), gate = gate)
        val refresh = launch { f.service.refresh(TrackingRefreshIntent.USER_INITIATED) }
        runCurrent()
        f.account.value = FloppyLibraryConnection(2, FloppyCredentials("https://floppy.example.com", "flp_b"))
        f.remote.next = FloppySavedTitlesSnapshot(emptyList(), emptyList())

        gate.complete(Unit)
        refresh.join()

        assertTrue(f.service.items.first().isEmpty())
        // Back on the first profile the server is failing, so only a wrongly kept read could show titles.
        f.remote.failure = FloppyApiException(500)
        f.account.value = home
        assertTrue("the discarded read must not reappear", f.service.items.first().isEmpty())
    }

    @Test
    fun `disconnecting clears the library at once`() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture(home, titles(movie(603, "tt0133093", "The Matrix")))
        f.service.items.first { it.isNotEmpty() }

        f.account.value = null

        assertTrue(f.service.items.first().isEmpty())
        assertTrue(f.service.tabs.first().isEmpty())
        assertFalse(f.service.isAuthenticated.first())
    }

    @Test
    fun `a failed refresh keeps the last good titles and a manual refresh reports it`() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture(home, titles(movie(603, "tt0133093", "The Matrix")))
        f.service.items.first { it.isNotEmpty() }
        f.remote.failure = FloppyApiException(500)

        val error = runCatching { f.service.refresh(TrackingRefreshIntent.USER_INITIATED) }.exceptionOrNull()

        assertEquals(500, (error as FloppyApiException).status)
        assertEquals(listOf("tt0133093"), f.service.items.first().map { it.id })
    }

    @Test
    fun `a refused token is reported as a reconnect problem`() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture(home, titles())
        f.remote.failure = FloppyApiException(403)

        val error = runCatching { f.service.refresh(TrackingRefreshIntent.USER_INITIATED) }.exceptionOrNull()

        assertTrue(error is FloppyLibraryAuthException)
        assertTrue(error!!.message!!.contains("Reconnect"))
    }

    @Test
    fun `automatic refresh is throttled but a manual refresh always reads`() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture(home, titles(movie(1, "tt1", "A")))
        f.service.refresh(TrackingRefreshIntent.AUTOMATIC)
        f.service.refresh(TrackingRefreshIntent.AUTOMATIC)
        assertEquals(1, f.remote.reads)

        f.service.refresh(TrackingRefreshIntent.USER_INITIATED)
        assertEquals(2, f.remote.reads)

        f.now += FloppyLibraryService.AUTOMATIC_INTERVAL_MS + 1
        f.service.refresh(TrackingRefreshIntent.AUTOMATIC)
        assertEquals(3, f.remote.reads)
    }

    @Test
    fun `automatic refresh does not hammer a server that is failing`() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture(home, titles())
        f.remote.failure = FloppyApiException(500)
        f.service.refresh(TrackingRefreshIntent.AUTOMATIC)
        f.service.refresh(TrackingRefreshIntent.AUTOMATIC)
        assertEquals(1, f.remote.reads)

        f.now += FloppyLibraryService.ERROR_RETRY_MS + 1
        f.service.refresh(TrackingRefreshIntent.AUTOMATIC)
        assertEquals(2, f.remote.reads)
    }

    @Test
    fun `membership matches by id and type, never by title`() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture(home, titles(movie(603, "tt0133093", "The Matrix"), show(1396, null, "Breaking Bad")))
        f.service.items.first { it.isNotEmpty() }
        val key = setOf(FLOPPY_LIBRARY_PLANNING_KEY)

        assertEquals(key, f.service.observeMembership("tt0133093", "movie").first())
        assertEquals(key, f.service.observeMembership("tmdb:603", "movie").first())
        assertEquals(key, f.service.observeMembership("tmdb:1396", "series").first())
        assertEquals(key, f.service.observeMembership("tmdb:1396", "tv").first())
        assertEquals(emptySet<String>(), f.service.observeMembership("tmdb:603", "series").first())
        assertEquals(emptySet<String>(), f.service.observeMembership("tt9999999", "movie").first())
        assertEquals(emptySet<String>(), f.service.observeMembership("The Matrix", "movie").first())
        assertTrue(f.service.getMembershipSnapshot(input("tt0133093", "movie")).listMembership.getValue(FLOPPY_LIBRARY_PLANNING_KEY))
        assertFalse(f.service.getMembershipSnapshot(input("tt0000001", "movie", title = "The Matrix")).listMembership.getValue(FLOPPY_LIBRARY_PLANNING_KEY))
    }

    @Test
    fun `saved titles are read only and an unsupported write is refused, not faked`() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture(home, titles(movie(603, "tt0133093", "The Matrix")))

        // Unchanged membership is a no-op; anything that would change it is refused.
        f.service.applyMembershipChanges(input("tt0133093", "movie"), ListMembershipChanges(mapOf(FLOPPY_LIBRARY_PLANNING_KEY to true)))
        f.service.applyMembershipChanges(input("tt0133093", "movie"), ListMembershipChanges(emptyMap()))
        for ((id, wanted) in listOf("tt0133093" to false, "tt0000001" to true)) {
            try {
                f.service.applyMembershipChanges(input(id, "movie"), ListMembershipChanges(mapOf(FLOPPY_LIBRARY_PLANNING_KEY to wanted)))
                fail("expected a read-only refusal")
            } catch (_: FloppyLibraryReadOnlyException) {
            }
        }
        assertEquals("a refused write must not reach Floppy", 1, f.remote.reads)
    }

    @Test
    fun `skipped titles are surfaced with the library`() = runTest(UnconfinedTestDispatcher()) {
        val skipped = FloppySkippedTitle(FloppySkipReason.UNSUPPORTED_SOURCE, "igdb", "game", "1942", "A Game")
        val f = fixture(home, FloppySavedTitlesSnapshot(listOf(movie(1, "tt1", "A")), listOf(skipped)))
        f.service.items.first { it.isNotEmpty() }

        assertEquals(listOf(skipped), f.service.skippedTitles.first())
        f.account.value = null
        assertTrue(f.service.skippedTitles.first().isEmpty())
    }

    @Test
    fun `the provider is the only place the library source reads authentication`() {
        // The seam: swapping sign-in means providing another FloppyLibraryAccount; this documents its shape.
        val account: FloppyLibraryAccount = FakeAccount(MutableStateFlow(home))
        assertEquals(home, account.current())
        assertNull(FakeAccount(MutableStateFlow(null)).current())
    }

    private fun TestScope.fixture(
        connection: FloppyLibraryConnection?,
        snapshot: FloppySavedTitlesSnapshot,
        gate: CompletableDeferred<Unit>? = null
    ): Fixture {
        val account = MutableStateFlow(connection)
        val remote = FakeRemote(snapshot, gate)
        val fixture = Fixture(account, remote)
        fixture.service = FloppyLibraryService(remote, FakeAccount(account), backgroundScope) { fixture.now }
        return fixture
    }

    private class Fixture(val account: MutableStateFlow<FloppyLibraryConnection?>, val remote: FakeRemote) {
        lateinit var service: FloppyLibraryService
        var now = 1_000_000L
    }

    private class FakeAccount(private val state: MutableStateFlow<FloppyLibraryConnection?>) : FloppyLibraryAccount {
        override val connection: Flow<FloppyLibraryConnection?> = state
        override fun current() = state.value
    }

    private class FakeRemote(var next: FloppySavedTitlesSnapshot, private val gate: CompletableDeferred<Unit>?) : FloppySavedTitlesRemote {
        var reads = 0
        var failure: Exception? = null

        override suspend fun readAll(credentials: FloppyCredentials): FloppySavedTitlesSnapshot {
            reads++
            val snapshot = next
            gate?.await()
            failure?.let { throw it }
            return snapshot
        }
    }

    private fun titles(vararg titles: FloppySavedTitle) = FloppySavedTitlesSnapshot(titles.toList(), emptyList())

    private fun movie(tmdb: Long, imdb: String?, name: String) =
        FloppySavedTitle(FloppySavedTitle.Kind.MOVIE, tmdb, imdb, name, null, null, null, emptyList(), 0L)

    private fun show(tmdb: Long, imdb: String?, name: String) =
        FloppySavedTitle(FloppySavedTitle.Kind.SERIES, tmdb, imdb, name, null, null, null, emptyList(), 0L)

    private fun input(id: String, type: String, title: String = "T") = LibraryEntryInput(itemId = id, itemType = type, title = title)
}
