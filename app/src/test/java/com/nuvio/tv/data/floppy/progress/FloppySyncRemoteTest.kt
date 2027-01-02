package com.nuvio.tv.data.floppy.progress

import com.nuvio.tv.data.floppy.FloppyCredentials
import com.nuvio.tv.data.floppy.FloppyHttpMethod
import com.nuvio.tv.data.floppy.FloppyTestHarness
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FloppySyncRemoteTest {
    private suspend fun signedIn() = FloppyTestHarness().also { it.signIn() }
    private fun creds() = FloppyCredentials(FloppyTestHarness.SERVER, "")

    @Test
    fun `bootstrap posts with the client token and reads the context`() = runTest {
        val h = signedIn()
        h.engine.on(
            FloppyHttpMethod.POST, "/api/v1/sync/bootstrap/", 200,
            """{"contract":2,"context":"c","generation":"g","cursors":{"watched":4,"progress":5},
               "feeds":{"watched":"/w","progress":"/p"},"snapshots":{"watched":"/sw","progress":"/sp"}}"""
        )

        val result = HttpFloppySyncRemote(h.api).bootstrap(creds())

        val sent = h.engine.requests.single()
        assertEquals(FloppyHttpMethod.POST, sent.method)
        assertEquals("/api/v1/sync/bootstrap/", sent.path)
        assertEquals("flp_access_1", sent.accessToken)
        assertEquals("c", result.context)
        assertEquals(5L, result.cursors["progress"])
    }

    @Test
    fun `a feed page sets the cursor and decodes episode identity`() = runTest {
        val h = signedIn()
        val expected = "/api/v1/sync/progress-changes/?contract=2&context=abc&cursor=5&limit=500"
        h.engine.on(
            FloppyHttpMethod.GET, expected, 200,
            """{"results":[{"sequence":9,"kind":"upsert","media_type":"episode","season_number":2,"episode_number":3,
                "position_seconds":120,"duration_seconds":2400,"completed":false,"ids":{"imdb":"tt1"},"extra":1}],
               "has_more":true,"next_cursor":9}"""
        )

        val page = HttpFloppySyncRemote(h.api).page(creds(), "/api/v1/sync/progress-changes/?contract=2&context=abc&cursor=1", cursor = 5)

        assertEquals(expected, h.engine.requests.single().path)
        val row = page.results.single()
        assertEquals(2, row.seasonNumber)
        assertEquals(3, row.episodeNumber)
        assertEquals(120L, row.positionSeconds)
        assertEquals(9L, page.nextCursor)
        assertTrue(page.hasMore)
    }

    @Test
    fun `an error body code is surfaced so the caller can bootstrap again`() = runTest {
        val h = signedIn()
        h.engine.on(FloppyHttpMethod.GET, "/api/v1/sync/changes/?contract=2&cursor=1&limit=500", 409, """{"code":"cursor_expired","detail":"x"}""")

        val error = runCatching { HttpFloppySyncRemote(h.api).page(creds(), "/api/v1/sync/changes/?contract=2", cursor = 1) }.exceptionOrNull()

        assertTrue(error is FloppySyncException)
        assertEquals(409, (error as FloppySyncException).status)
        assertTrue(error.requiresBootstrap)
    }

    @Test
    fun `clearing progress sends a DELETE with the body`() = runTest {
        val h = signedIn()
        h.engine.on(FloppyHttpMethod.DELETE, "/api/v1/playback/progress/", 200)

        HttpFloppySyncRemote(h.api).clearProgress(creds(), floppyClearProgressBody("tmdb:603", null, null)!!)

        val sent = h.engine.requests.single()
        assertEquals(FloppyHttpMethod.DELETE, sent.method)
        assertEquals("""{"media_type":"movie","ids":{"tmdb":"603"}}""", sent.json)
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
