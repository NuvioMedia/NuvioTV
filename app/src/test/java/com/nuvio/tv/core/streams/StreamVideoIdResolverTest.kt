package com.nuvio.tv.core.streams

import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.domain.model.AddonResource
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.PosterShape
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamVideoIdResolverTest {
    @Test
    fun `tmdb movie and episode video ids map to their imdb form`() {
        assertEquals("tt123", tmdbVideoIdToImdb("tmdb:456", "tt123"))
        assertEquals("tt123:2:4", tmdbVideoIdToImdb("tmdb:456:2:4", " tt123 "))
    }

    @Test
    fun `non tmdb or malformed ids do not map`() {
        assertNull(tmdbVideoIdToImdb("tt123", "tt123"))
        assertNull(tmdbVideoIdToImdb("mal:123", "tt123"))
        assertNull(tmdbVideoIdToImdb("tmdb:abc", "tt123"))
        assertNull(tmdbVideoIdToImdb("tmdb:456", "imdb-123"))
        assertNull(tmdbVideoIdToImdb("tmdb:456", null))
    }

    @Test
    fun `metadata supplies the imdb id only for the title it describes`() {
        val movie = meta(id = "tmdb:456", type = ContentType.MOVIE, imdbId = "tt123")
        assertEquals("tt123", movie.alternateStreamVideoId("movie", "tmdb:456", parentMetaId = "tmdb:456"))
        assertNull(movie.imdbIdForStreamVideo("series", "tmdb:456:2:4"))
        assertNull(movie.alternateStreamVideoId("movie", "tmdb:999", parentMetaId = "tmdb:999"))

        val series = meta(id = "tmdb:456", type = ContentType.SERIES, imdbId = "tt123")
        assertEquals("tt123:2:4", series.alternateStreamVideoId("series", "tmdb:456:2:4"))
    }

    @Test
    fun `metadata or cached tmdb mapping resolves the alternate id`() = runBlocking {
        val movie = meta(id = "tmdb:456", type = ContentType.MOVIE, imdbId = "tt123")
        assertEquals(
            "tt123",
            cachedAlternateStreamVideoId("movie", "tmdb:456", meta = movie, cachedTmdbToImdb = { _, _ -> null })
        )
        assertEquals(
            "tt777:1:2",
            resolveAlternateStreamVideoId(
                type = "series",
                videoId = "tmdb:456:1:2",
                parentMetaId = "tmdb:456",
                meta = null,
                tmdbToImdb = { tmdbId, mediaType ->
                    assertEquals(456, tmdbId)
                    assertEquals("series", mediaType)
                    "tt777"
                }
            )
        )
        assertNull(
            resolveAlternateStreamVideoId("movie", "tt123", tmdbToImdb = { _, _ -> "tt999" })
        )
        assertNull(
            cachedAlternateStreamVideoId("movie", "tmdb:456", meta = null, cachedTmdbToImdb = { _, _ -> null })
        )
    }

    @Test
    fun `each addon receives the id its manifest accepts`() {
        val imdbOnly = addon(prefixes = listOf("tt"))
        val tmdbOnly = addon(prefixes = listOf("tmdb:"))
        val both = addon(prefixes = listOf("tmdb:", "tt"))
        val unrestricted = addon(prefixes = emptyList())

        assertEquals("tt123", imdbOnly.streamRequestVideoId("movie", "tmdb:456", "tt123"))
        assertEquals("tmdb:456", tmdbOnly.streamRequestVideoId("movie", "tmdb:456", "tt123"))
        assertEquals("tmdb:456", both.streamRequestVideoId("movie", "tmdb:456", "tt123"))
        assertEquals("tmdb:456", unrestricted.streamRequestVideoId("movie", "tmdb:456", "tt123"))
        assertNull(addon(prefixes = listOf("kitsu:")).streamRequestVideoId("movie", "tmdb:456", "tt123"))
        assertNull(imdbOnly.streamRequestVideoId("movie", "tmdb:456", null))
    }

    @Test
    fun `playback availability accepts an addon that serves the alternate id`() {
        val addon = addon(prefixes = listOf("tt"))
        assertFalse(PlaybackAvailability(addons = listOf(addon)).canStream("movie", "tmdb:456"))
        assertTrue(
            PlaybackAvailability(addons = listOf(addon)).canStream(
                "movie",
                "tmdb:456",
                alternateVideoId = "tt123"
            )
        )
        assertTrue(
            PlaybackAvailability(
                addons = listOf(addon),
                cachedTmdbImdb = { tmdbId, mediaType ->
                    assertEquals(456, tmdbId)
                    assertEquals("movie", mediaType)
                    "tt123"
                }
            ).canStream("movie", "tmdb:456")
        )
    }

    private fun meta(id: String, type: ContentType, imdbId: String?) = Meta(
        id = id,
        type = type,
        name = "Test",
        poster = null,
        posterShape = PosterShape.POSTER,
        background = null,
        logo = null,
        description = null,
        releaseInfo = null,
        imdbRating = null,
        genres = emptyList(),
        runtime = null,
        director = emptyList(),
        cast = emptyList(),
        videos = emptyList(),
        country = null,
        awards = null,
        language = null,
        links = emptyList(),
        imdbId = imdbId
    )

    private fun addon(prefixes: List<String>) = Addon(
        id = "test",
        name = "Test",
        version = "1.0.0",
        description = null,
        logo = null,
        baseUrl = "https://example.com",
        catalogs = emptyList(),
        types = emptyList(),
        resources = listOf(AddonResource("stream", listOf("movie", "series"), prefixes))
    )
}
