package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.core.plugin.ExpiringLink
import com.nuvio.tv.core.plugin.ExpiringLinks
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.URI
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ExpiringLinkRelayTest {
    @Test
    fun `mpv gets a playlist and redirects from the loopback interface`() = runBlocking {
        withOrigin("#EXTM3U\n#EXTINF:6,\nseg.ts\n#EXT-X-ENDLIST\n") { origin, headers ->
            val link = expiringLink("$origin/film/index.m3u8")
            val relay = ExpiringLinkRelay(link, mapOf("Referer" to "https://site.test/")) {}
            relay.use {
                assertEquals("#EXTM3U\n#EXTINF:6,\n../../s/0/0/seg.ts\n#EXT-X-ENDLIST\n\n", URI(relay.url).toURL().readText())
                assertEquals("https://site.test/", headers.last())
                val segment = URI(relay.url).resolve("../../s/0/0/seg.ts").toURL().openConnection() as HttpURLConnection
                segment.instanceFollowRedirects = false
                assertEquals(302, segment.responseCode)
                assertEquals("$origin/film/seg.ts", segment.getHeaderField("Location"))
            }
            assertFailsWith<ConnectException> { URI(relay.url).toURL().readText() }
        }
    }

    @Test
    fun `a link that is not a playlist plays as it is`() = runBlocking {
        withOrigin("video") { origin, _ ->
            ExpiringLinkRelay(expiringLink("$origin/film.mp4"), emptyMap()) {}.use { relay ->
                val video = URI(relay.url).toURL().openConnection() as HttpURLConnection
                video.instanceFollowRedirects = false
                assertEquals(302, video.responseCode)
                assertEquals("$origin/film.mp4", video.getHeaderField("Location"))
            }
        }
    }

    @Test
    fun `the player keeps its relay while the source is the same`() {
        val link = expiringLink("https://a.test/film.m3u8")
        ExpiringLinks.register(link)
        val relays = ExpiringLinkRelays()
        val url = relays.playbackUrl(link.url, emptyMap())
        assertEquals(url, relays.playbackUrl(link.url, mapOf("User-Agent" to "x")))
        assertEquals("https://b.test/film.m3u8", relays.playbackUrl("https://b.test/film.m3u8", emptyMap()))
        assertFailsWith<ConnectException> { URI(url).toURL().readText() }
    }

    private fun expiringLink(url: String): ExpiringLink {
        val now = System.currentTimeMillis()
        return ExpiringLink(url, now, now + 600_000L) { null }
    }

    private suspend fun withOrigin(body: String, block: suspend (origin: String, referers: List<String?>) -> Unit) {
        val referers = mutableListOf<String?>()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                referers += request.getHeader("Referer")
                return MockResponse().setBody(body)
            }
        }
        server.start()
        try {
            block("http://127.0.0.1:${server.port}", referers)
        } finally {
            server.shutdown()
        }
    }
}
