package com.nuvio.tv.data.mediaserver.mediabrowser

import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.data.mediaserver.MemoryServerPersistence
import com.nuvio.tv.data.mediaserver.ServerConnection
import com.nuvio.tv.data.mediaserver.ServerFailure
import com.nuvio.tv.data.mediaserver.ServerItemRef
import com.nuvio.tv.data.mediaserver.ServerLibrary
import com.nuvio.tv.data.mediaserver.ServerMatcher
import com.nuvio.tv.data.mediaserver.ServerMediaKind
import com.nuvio.tv.data.mediaserver.ServerRepository
import com.nuvio.tv.data.mediaserver.ServerWatchMark
import com.nuvio.tv.data.mediaserver.ServerWatched
import com.nuvio.tv.data.mediaserver.emby.EmbyProvider
import com.nuvio.tv.data.mediaserver.jellyfin.JellyfinProvider
import com.nuvio.tv.data.mediaserver.meta
import com.nuvio.tv.data.mediaserver.video
import com.nuvio.tv.domain.repository.MetaRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaBrowserWatchedTest {
    /** What the servers hold; a test changes it to move the library on. */
    private var episodes = listOf(episode("s1e1", 1, 1), episode("s1e2", 1, 2), episode("s1e3", 1, 3), episode("s2e1", 2, 1))
    private var failList: (Request) -> Boolean = { false }
    private var failureNotices = 0

    private val http = TestHttp { request ->
        when {
            request.isList -> {
                if (failList(request)) throw IOException("dropped")
                """{"Items": [${episodes.joinToString()}]}"""
            }
            request.url.encodedPath.endsWith("/Items") ->
                """{"Items": [{"Id": "show", "Type": "Series", "ProviderIds": {"Imdb": "tt1"}}], "TotalRecordCount": 1}"""
            else -> "{}"
        }
    }

    private val repository = ServerRepository(
        MemoryServerPersistence(),
        listOf(JellyfinProvider(http.client, testIdentity), EmbyProvider(http.client, testIdentity)),
        CoroutineScope(Dispatchers.Unconfined)
    )
    private val jellyfin = connect("jellyfin")
    private val matcher = ServerMatcher(
        repository,
        mockk<TmdbService> { coEvery { ensureTmdbId(any(), any(), any()) } returns null },
        mockk<MetaRepository> {
            every { getCachedMeta(any(), any()) } returns meta(
                "tt1",
                ServerMediaKind.SERIES,
                "Show",
                videos = listOf(video("tt1:1:1", 1, 1), video("tt1:1:2", 1, 2)).map { it.copy(released = "2011-04-17") }
            )
        }
    )
    private val watched = ServerWatched(repository, matcher, mockk(), CoroutineScope(Dispatchers.Default)) { failureNotices++ }

    private val Request.isList: Boolean
        get() = url.encodedPath.endsWith("/Episodes")

    private fun connect(providerId: String): ServerConnection {
        val connection = ServerConnection(
            id = "c$providerId",
            providerId = providerId,
            name = "Box",
            address = "https://$providerId.example",
            remoteServerId = "s-$providerId",
            remoteUserId = "u",
            userName = "viewer",
            credentialRef = "k$providerId",
            useCatalogMetadata = true,
            libraries = listOf(ServerLibrary("20", "Shows", ServerMediaKind.SERIES))
        )
        repository.store(connection, token = "token")
        return connection
    }

    private fun episode(id: String, season: Int, number: Int, extra: String = "") =
        """{"Id": "$id", "Type": "Episode", "ParentIndexNumber": $season, "IndexNumber": $number$extra}"""

    private fun mirror(vararg marks: Pair<Int, Int>, played: Boolean = true) = runBlocking {
        val list = marks.map { (season, episode) -> ServerWatchMark("tt1", "series", "tt1:$season:$episode", season, episode) }
        withTimeout(15_000L) { watched.mirror(list, played)!!.join() }
    }

    private fun lists(): List<String> =
        http.requests.filter { it.isList }.map { "${it.url.host.substringBefore('.')} ${it.url.queryParameter("season")}" }

    private fun writes(method: String = "POST"): Set<String> = http.requests
        .filter { it.method == method && it.url.encodedPath.contains("PlayedItems/") }
        .map { "${it.url.host.substringBefore('.')} ${it.url.pathSegments.last()}" }
        .toSet()

    @Test
    fun marksAndUnmarksWithOneListPerSeasonAndServer() {
        connect("emby")
        val expected = listOf("jellyfin", "emby").flatMap { host -> listOf("s1e1", "s1e2", "s1e3", "s2e1").map { "$host $it" } }.toSet()

        mirror(1 to 1, 1 to 2, 2 to 1, 1 to 3)
        assertEquals(listOf("jellyfin 1", "emby 1", "jellyfin 2", "emby 2"), lists())
        assertEquals(expected, writes())

        mirror(1 to 1, 1 to 2, 2 to 1, 1 to 3, played = false)
        assertEquals(8, lists().size)
        assertEquals(expected, writes("DELETE"))
        assertEquals(0, failureNotices)
    }

    @Test
    fun marksOnlyEpisodesWithExactlyOneMatch() {
        episodes = listOf(
            episode("wrong-date", 1, 1, """, "PremiereDate": "2012-01-01T00:00:00.0000000Z""""),
            episode("right-date", 1, 2, """, "PremiereDate": "2011-04-18T00:00:00.0000000Z""""),
            episode("copy-a", 1, 3),
            episode("copy-b", 1, 3),
            episode("double", 1, 4, """, "IndexNumberEnd": 5"""),
            episode("single", 1, 6, """, "IndexNumberEnd": 6"""),
            episode("missing", 1, 7, """, "LocationType": "Virtual""""),
            episode("beside-missing", 1, 8),
            episode("missing-copy", 1, 8, """, "LocationType": "Virtual""""),
            episode("special", 0, 9),
            """{"Id": "unnumbered", "Type": "Episode", "ParentIndexNumber": 1}"""
        )

        mirror(*(1..10).map { 1 to it }.toTypedArray())

        assertEquals(setOf("jellyfin right-date", "jellyfin single", "jellyfin beside-missing"), writes())
        assertEquals(0, failureNotices)
        assertEquals(1, lists().size)
    }

    @Test
    fun failedListIsAskedForAgainAndStopsTheMirror() {
        failList = { lists().size == 1 }
        mirror(1 to 1, 1 to 2, 1 to 3)
        assertEquals(2, lists().size)
        assertTrue(writes().isEmpty())
        assertEquals(1, failureNotices)

        mirror(1 to 1, 1 to 2, 1 to 3)
        assertEquals(setOf("jellyfin s1e1", "jellyfin s1e2", "jellyfin s1e3"), writes())
        assertEquals(1, failureNotices)
    }

    @Test
    fun aHeldListDoesNotHideThatTheServerIsGone() {
        failList = { lists().size > 1 }
        mirror(1 to 1, 2 to 1, 1 to 2)
        assertEquals(ServerFailure.UNREACHABLE, repository.uiState.value.failures[jellyfin.id])
        assertTrue(writes().isEmpty())
    }

    @Test
    fun listsAreNotKeptForPlaybackOrTheNextMirror() = runBlocking {
        mirror(1 to 1, 1 to 2)
        episodes = listOf(episode("replaced", 1, 1))

        val request = matcher.request("series", "tt1:1:1", 1, 1)!!
        assertEquals(listOf(ServerItemRef(jellyfin.id, "replaced")), matcher.match(jellyfin, request, forceRefresh = false))
        mirror(1 to 1)

        assertEquals(3, lists().size)
        assertTrue("jellyfin replaced" in writes())
    }
}
