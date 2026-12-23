package com.nuvio.tv.data.wetrakr

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WeTrakrLibrarySectionsTest {
    private class StatusRemote(
        val lists: Map<Pair<WeTrakrListStatus, WeTrakrItemType>, List<WeTrakrStatusItem>> = emptyMap()
    ) : WeTrakrSyncRemote {
        var activities = WeTrakrActivities(mapOf("all" to "2026-12-01T10:00:00.000Z"))
        val calls = mutableListOf<String>()
        override suspend fun activities() = activities
        override suspend fun watched(type: WeTrakrItemType, since: String?) = emptyList<WeTrakrWatchedRecord>()
        override suspend fun playback(type: WeTrakrItemType) = emptyList<WeTrakrPlayback>()
        override suspend fun watchlist(type: WeTrakrItemType) = emptyList<WeTrakrWatchlistItem>()
        override suspend fun statuses(status: WeTrakrListStatus, type: WeTrakrItemType): List<WeTrakrStatusItem> {
            calls += "${status.apiValue}:$type"
            return lists[status to type].orEmpty()
        }
    }

    private fun show(imdb: String) = WeTrakrMedia(WeTrakrIds(imdb = imdb), title = imdb)

    @Test
    fun `status lists decode the next episode of a watching show`() {
        val body = """
            [{"id":7,"title":"Show","ids":{"imdb":"tt7"},"poster_path":"/p.jpg",
              "next_watching_episode":{"season_number":2,"number":5,"title":"Pilot Two"}},
             {"id":8,"title":"Other","ids":{"imdb":"tt8"}},
             {"id":9,"title":"No ids","ids":{}}]
        """.trimIndent()

        val items = decodeWeTrakrStatusItems(body, WeTrakrItemType.SHOW, WeTrakrListStatus.WATCHING, firstRank = 100)

        assertEquals(2, items.size)
        assertEquals(2, items[0].nextSeason)
        assertEquals(5, items[0].nextEpisode)
        assertEquals("Pilot Two", items[0].nextEpisodeTitle)
        assertEquals(100, items[0].rank)
        assertNull(items[1].nextEpisode)
        assertEquals(101, items[1].rank)
    }

    @Test
    fun `first sync reads every status list and unchanged activities read none`() = runTest {
        val remote = StatusRemote(
            mapOf(
                (WeTrakrListStatus.HOLD to WeTrakrItemType.SHOW) to listOf(
                    WeTrakrStatusItem(WeTrakrItemType.SHOW, show("tt1"), WeTrakrListStatus.HOLD)
                )
            )
        )

        val snapshot = WeTrakrSyncEngine(remote) { 1L }.synchronize(WeTrakrSyncSnapshot(1))

        assertEquals(
            listOf(
                "watching:SHOW", "waiting:SHOW", "watched:SHOW", "hold:SHOW", "dropped:SHOW",
                "watched:MOVIE", "dropped:MOVIE"
            ),
            remote.calls
        )
        assertEquals(listOf(WeTrakrListStatus.HOLD), snapshot.statuses.map { it.status })

        remote.calls.clear()
        val next = WeTrakrSyncEngine(remote) { 2L }.synchronize(snapshot)

        assertEquals(emptyList<String>(), remote.calls)
        assertEquals(snapshot.statuses, next.statuses)
    }

    @Test
    fun `a show change rereads only the show lists`() = runTest {
        val remote = StatusRemote()
        val snapshot = WeTrakrSyncEngine(remote) { 1L }.synchronize(WeTrakrSyncSnapshot(1))
        remote.calls.clear()
        remote.activities = WeTrakrActivities(
            remote.activities.values + ("shows.last_tracking_hold_at" to "2026-12-02T10:00:00.000Z")
        )

        WeTrakrSyncEngine(remote) { 2L }.synchronize(snapshot)

        assertEquals(
            listOf("watching:SHOW", "waiting:SHOW", "watched:SHOW", "hold:SHOW", "dropped:SHOW"),
            remote.calls
        )
    }

    @Test
    fun `library entries merge sections and list next episodes`() {
        val entries = weTrakrLibraryEntries(
            watchlist = listOf(WeTrakrWatchlistItem(WeTrakrItemType.MOVIE, weTrakrMovie("tt9"), "2026-12-01T10:00:00.000Z")),
            statuses = listOf(
                WeTrakrStatusItem(
                    WeTrakrItemType.SHOW, show("tt1"), WeTrakrListStatus.WATCHING,
                    nextSeason = 1, nextEpisode = 3, nextEpisodeTitle = "Three"
                ),
                WeTrakrStatusItem(WeTrakrItemType.SHOW, show("tt2"), WeTrakrListStatus.WATCHING),
                WeTrakrStatusItem(WeTrakrItemType.MOVIE, weTrakrMovie("tt5"), WeTrakrListStatus.DROPPED)
            )
        ).associateBy { it.id }

        assertEquals(setOf(WETRAKR_WATCHLIST_KEY), entries.getValue("tt9").listKeys)
        assertEquals(setOf("wetrakr:status:watching", WETRAKR_NEXT_EPISODES_KEY), entries.getValue("tt1").listKeys)
        assertEquals("S01E03 • Three", entries.getValue("tt1").description)
        assertEquals(setOf("wetrakr:status:watching"), entries.getValue("tt2").listKeys)
        assertEquals(setOf("wetrakr:status:dropped"), entries.getValue("tt5").listKeys)
    }

    @Test
    fun `membership and current section follow the synced status`() {
        val snapshot = WeTrakrSyncSnapshot(
            accountId = 1,
            watchlist = listOf(WeTrakrWatchlistItem(WeTrakrItemType.SHOW, show("tt3"))),
            statuses = listOf(
                WeTrakrStatusItem(WeTrakrItemType.SHOW, show("tt1"), WeTrakrListStatus.WAITING),
                WeTrakrStatusItem(WeTrakrItemType.SHOW, show("tt2"), WeTrakrListStatus.WATCHING, nextSeason = 1, nextEpisode = 2)
            )
        )

        assertEquals(setOf("wetrakr:status:waiting"), weTrakrMembershipKeys(snapshot, WeTrakrItemType.SHOW) { it.imdb == "tt1" })
        assertEquals(
            setOf("wetrakr:status:watching", WETRAKR_NEXT_EPISODES_KEY),
            weTrakrMembershipKeys(snapshot, WeTrakrItemType.SHOW) { it.imdb == "tt2" }
        )
        assertEquals(
            WETRAKR_WATCHLIST_KEY,
            weTrakrCurrentSection(snapshot, WeTrakrTarget(WeTrakrItemType.SHOW, show("tt3")))?.key
        )
        val waiting = weTrakrCurrentSection(snapshot, WeTrakrTarget(WeTrakrItemType.SHOW, show("tt1")))
        assertEquals("wetrakr:status:waiting", waiting?.key)
        assertTrue(waiting?.isMembershipDestination == false)
    }

    @Test
    fun `the library badge covers every id and leaves dropped titles out`() {
        val lookup = weTrakrMembershipLookup(
            WeTrakrSyncSnapshot(
                accountId = 1,
                watchlist = listOf(WeTrakrWatchlistItem(WeTrakrItemType.MOVIE, weTrakrMovie("tt9"))),
                statuses = listOf(
                    WeTrakrStatusItem(
                        WeTrakrItemType.SHOW, WeTrakrMedia(WeTrakrIds(imdb = "tt1", tmdb = 11)), WeTrakrListStatus.WATCHING
                    ),
                    WeTrakrStatusItem(WeTrakrItemType.SHOW, show("tt2"), WeTrakrListStatus.DROPPED)
                )
            )
        )

        assertTrue(lookup.contains("tt9", "movie"))
        assertTrue(lookup.contains("tmdb:11", "series"))
        assertFalse(lookup.contains("tt2", "series"))
        assertFalse(lookup.contains("tt1", "movie"))
        assertFalse(weTrakrMembershipLookup(null).contains("tt9", "movie"))
    }

    @Test
    fun `only watched and waiting titles block the library button`() {
        assertTrue(weTrakrHasWatchHistoryStatus(mapOf("wetrakr:status:watched" to true)))
        assertTrue(weTrakrHasWatchHistoryStatus(mapOf("wetrakr:status:waiting" to true)))
        assertFalse(weTrakrHasWatchHistoryStatus(mapOf("wetrakr:status:watching" to true, "wetrakr:status:watched" to false)))
    }
}
