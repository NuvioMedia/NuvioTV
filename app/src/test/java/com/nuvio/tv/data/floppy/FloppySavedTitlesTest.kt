package com.nuvio.tv.data.floppy

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FloppySavedTitlesTest {
    @Test
    fun `a TMDB movie and show are placed by id with the ids Floppy resolved`() {
        val page = parseFloppySavedTitlesPage(
            """{"pagination":{"next":null},"results":[
              ${row("movie", "603", "The Matrix", imdb = "tt0133093", image = "https://img.example/m.jpg", release = "1999-03-30T00:00:00Z", genres = """["Action","Sci-Fi"]""")},
              ${row("tv", "1396", "Breaking Bad", imdb = null, release = "2008-01-20T00:00:00Z")}
            ]}""",
            0
        )

        assertNull(page.nextOffset)
        assertTrue(page.skipped.isEmpty())
        val (movie, show) = page.titles
        assertEquals("tt0133093", movie.contentId)
        assertEquals("movie", movie.kind.libraryType)
        assertEquals(1999, movie.year)
        assertEquals(listOf("Action", "Sci-Fi"), movie.genres)
        assertEquals("https://img.example/m.jpg", movie.posterUrl)
        assertEquals("tmdb:1396", show.contentId)
        assertEquals("series", show.kind.libraryType)
        assertEquals(1396L, show.tmdbId)
    }

    @Test
    fun `titles that cannot be placed are skipped and reported, never matched by title`() {
        val page = parseFloppySavedTitlesPage(
            """{"pagination":{"next":null},"results":[
              ${row("game", "1942", "A Game", source = "igdb")},
              ${row("anime", "21", "One Piece", source = "mal")},
              ${row("season", "1396", "Season 1")},
              ${row("movie", "not-a-number", "Broken id")},
              ${row("movie", "0", "Zero id")},
              {"item": null},
              "garbage",
              ${row("movie", "603", "The Matrix")}
            ]}""",
            0
        )

        assertEquals(listOf(603L), page.titles.map { it.tmdbId })
        assertEquals(
            listOf(
                FloppySkipReason.UNSUPPORTED_SOURCE,
                FloppySkipReason.UNSUPPORTED_SOURCE,
                FloppySkipReason.UNSUPPORTED_TYPE,
                FloppySkipReason.INVALID_ID,
                FloppySkipReason.INVALID_ID,
                FloppySkipReason.MALFORMED,
                FloppySkipReason.MALFORMED
            ),
            page.skipped.map { it.reason }
        )
        assertEquals("A Game", page.skipped.first().title)
    }

    @Test
    fun `unverified imdb ids and non web images are dropped`() {
        val page = parseFloppySavedTitlesPage(
            """{"results":[${row("movie", "5", "T", imdb = "not-imdb", image = "/static/none.svg")}]}""",
            0
        )

        val title = page.titles.single()
        assertNull(title.imdbId)
        assertNull(title.posterUrl)
        assertEquals("tmdb:5", title.contentId)
    }

    @Test
    fun `the next offset comes from Floppy's next link and must move forward`() {
        val body = """{"pagination":{"offset":0,"next":"http://internal.host/api/v1/media/?limit=50&offset=50"},"results":[${row("movie", "1", "A")}]}"""
        assertEquals(50, parseFloppySavedTitlesPage(body, 0).nextOffset)

        val noOffset = """{"pagination":{"next":"http://x/api/v1/media/"},"results":[${row("movie", "1", "A")},${row("movie", "2", "B")}]}"""
        assertEquals(12, parseFloppySavedTitlesPage(noOffset, 10).nextOffset)

        assertThrows(FloppyMalformedResponseException::class.java) {
            parseFloppySavedTitlesPage("""{"pagination":{"next":"http://x/?offset=0"},"results":[${row("movie", "1", "A")}]}""", 0)
        }
        assertThrows(FloppyMalformedResponseException::class.java) {
            parseFloppySavedTitlesPage("""{"pagination":{"next":"http://x/?offset=50"},"results":[]}""", 0)
        }
    }

    @Test
    fun `a body that is not a list is an error, not an empty library`() {
        for (body in listOf("", "<html>login</html>", "[]", """{"detail":"x"}""", """{"results":"no"}""")) {
            assertThrows(body, FloppyMalformedResponseException::class.java) { parseFloppySavedTitlesPage(body, 0) }
        }
    }

    @Test
    fun `pages merge without duplicates and keep every skipped row`() {
        val one = parseFloppySavedTitlesPage("""{"results":[${row("movie", "1", "A")},${row("game", "9", "G", source = "igdb")}]}""", 0)
        val two = parseFloppySavedTitlesPage("""{"results":[${row("movie", "1", "A again")},${row("tv", "1", "Show with the same id")}]}""", 2)

        val merged = mergeFloppySavedTitlePages(listOf(one, two))

        assertEquals(listOf("movie:1" , "tv:1"), merged.titles.map { it.key })
        assertEquals("A", merged.titles.first().title)
        assertEquals(1, merged.skipped.size)
    }

    @Test
    fun `the remote reads every page from the saved address and never follows the advertised host`() = runTest {
        val h = signedIn()
        h.engine.on(FloppyHttpMethod.GET, "/api/v1/media/?status=planning&limit=50&offset=0", 200,
            """{"pagination":{"next":"http://elsewhere.invalid/api/v1/media/?status=planning&limit=50&offset=50"},"results":[${row("movie", "1", "One")}]}""")
        h.engine.on(FloppyHttpMethod.GET, "/api/v1/media/?status=planning&limit=50&offset=50", 200,
            """{"pagination":{"next":"http://elsewhere.invalid/api/v1/media/?status=planning&limit=50&offset=100"},"results":[${row("tv", "2", "Two")}]}""")
        h.engine.on(FloppyHttpMethod.GET, "/api/v1/media/?status=planning&limit=50&offset=100", 200,
            """{"pagination":{"next":null},"results":[${row("movie", "1", "One")},${row("movie", "3", "Three")}]}""")

        val snapshot = FloppyApiSavedTitlesRemote(h.api).readAll(connection())

        assertEquals(listOf("movie:1", "tv:2", "movie:3"), snapshot.titles.map { it.key })
        assertEquals(
            listOf(
                "/api/v1/media/?status=planning&limit=50&offset=0",
                "/api/v1/media/?status=planning&limit=50&offset=50",
                "/api/v1/media/?status=planning&limit=50&offset=100"
            ),
            h.engine.paths()
        )
        assertTrue(h.engine.requests.all { it.serverUrl == FloppyTestHarness.SERVER && it.accessToken == "flp_access_1" })
    }

    @Test
    fun `a server error fails the read instead of looking empty`() = runTest {
        listOf(500, 400).forEach { status ->
            val h = signedIn()
            h.engine.on(FloppyHttpMethod.GET, "/api/v1/media/?status=planning&limit=50&offset=0", status, """{"detail":"no"}""")
            val error = runCatching { FloppyApiSavedTitlesRemote(h.api).readAll(connection()) }.exceptionOrNull()
            assertEquals(status, (error as FloppyApiException).status)
        }
    }

    @Test
    fun `a failure on a later page discards the partial read`() = runTest {
        val h = signedIn()
        h.engine.on(FloppyHttpMethod.GET, "/api/v1/media/?status=planning&limit=50&offset=0", 200,
            """{"pagination":{"next":"http://x/?offset=50"},"results":[${row("movie", "1", "One")}]}""")
        h.engine.on(FloppyHttpMethod.GET, "/api/v1/media/?status=planning&limit=50&offset=50", 502)

        val result = runCatching { FloppyApiSavedTitlesRemote(h.api).readAll(connection()) }

        assertFalse(result.isSuccess)
    }

    private suspend fun signedIn(): FloppyTestHarness = FloppyTestHarness().also { it.signIn() }

    private fun connection() = FloppyLibraryConnection(1, FloppyTestHarness.SERVER)
}

internal fun row(
    type: String,
    id: String,
    title: String,
    source: String = "tmdb",
    imdb: String? = null,
    image: String? = null,
    release: String? = null,
    genres: String = "[]",
    createdAt: String = "2026-01-02T03:04:05Z"
): String = """{"created_at":"$createdAt","status":"Planning","item":{
  "source":"$source","media_type":"$type","media_id":"$id","title":"$title",
  "ids":{${imdb?.let { "\"imdb\":\"$it\"" }.orEmpty()}},
  "image":${image?.let { "\"$it\"" } ?: "null"},"card_image":${image?.let { "\"$it\"" } ?: "null"},
  "synopsis":"About $title","release_datetime":${release?.let { "\"$it\"" } ?: "null"},"genres":$genres}}"""
