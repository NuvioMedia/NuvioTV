package com.nuvio.tv.data.floppy.progress

import com.nuvio.tv.data.floppy.FloppyCredentials
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FloppySyncRemoteTest {
    private fun remote() = HttpFloppySyncRemote(OkHttpClient(), "9.9.9")
    private fun credentials(server: MockWebServer) = FloppyCredentials(server.url("/").toString().trimEnd('/'), "flp_secret")

    @Test
    fun `bootstrap posts with the bearer token and reads the context`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(
                """{"contract":2,"context":"c","generation":"g","cursors":{"watched":4,"progress":5},
                   "feeds":{"watched":"/w","progress":"/p"},"snapshots":{"watched":"/sw","progress":"/sp"}}"""
            ))

            val result = remote().bootstrap(credentials(server))

            val sent = server.takeRequest()
            assertEquals("POST", sent.method)
            assertEquals("/api/v1/sync/bootstrap/", sent.path)
            assertEquals("Bearer flp_secret", sent.getHeader("Authorization"))
            assertEquals("c", result.context)
            assertEquals(5L, result.cursors["progress"])
        }
    }

    @Test
    fun `a feed page sets the cursor and decodes episode identity`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(
                """{"results":[{"sequence":9,"kind":"upsert","media_type":"episode","season_number":2,"episode_number":3,
                    "position_seconds":120,"duration_seconds":2400,"completed":false,"ids":{"imdb":"tt1"},"extra":1}],
                   "has_more":true,"next_cursor":9}"""
            ))

            val page = remote().page(credentials(server), "/api/v1/sync/progress-changes/?contract=2&context=abc&cursor=1", cursor = 5)

            val path = server.takeRequest().path.orEmpty()
            assertTrue(path, "cursor=5" in path && "cursor=1" !in path && "context=abc" in path && "limit=500" in path)
            val row = page.results.single()
            assertEquals(2, row.seasonNumber)
            assertEquals(3, row.episodeNumber)
            assertEquals(120L, row.positionSeconds)
            assertEquals(9L, page.nextCursor)
            assertTrue(page.hasMore)
        }
    }

    @Test
    fun `an error body code is surfaced so the caller can bootstrap again`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(409).setBody("""{"code":"cursor_expired","detail":"x"}"""))

            val error = assertThrows(FloppySyncException::class.java) {
                kotlinx.coroutines.runBlocking { remote().page(credentials(server), "/api/v1/sync/changes/?contract=2", cursor = 1) }
            }

            assertEquals(409, error.status)
            assertTrue(error.requiresBootstrap)
        }
    }

    @Test
    fun `server returned urls stay on the connected host and keep a proxy prefix`() {
        assertEquals("https://f.example/floppy/api/v1/x?a=1",
            resolveFloppyUrl("https://f.example/floppy", "/api/v1/x?a=1").toString())
        assertEquals("https://f.example/floppy/api/v1/x",
            resolveFloppyUrl("https://f.example/floppy", "/floppy/api/v1/x").toString())
        assertEquals("https://f.example/api/v1/x", resolveFloppyUrl("https://f.example", "https://f.example/api/v1/x").toString())
        assertThrows(IllegalArgumentException::class.java) { resolveFloppyUrl("https://f.example", "https://evil.example/api") }
        assertThrows(IllegalArgumentException::class.java) { resolveFloppyUrl("https://f.example", "//evil.example/api") }
        assertThrows(IllegalArgumentException::class.java) { resolveFloppyUrl("https://f.example", "api/v1") }
    }

    @Test
    fun `clear progress bodies need a verified id and carry episode coordinates`() {
        assertNull(floppyClearProgressBody("tvdb:1", null, null))
        assertEquals("""{"media_type":"movie","ids":{"tmdb":"603"}}""", floppyClearProgressBody("tmdb:603", null, null).toString())
        assertTrue(floppyClearProgressBody("tt1", 1, 2).toString().contains("\"episode_number\":2"))
    }
}
