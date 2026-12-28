package com.nuvio.tv.core.plugin

import com.google.gson.JsonParser
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.zip.DeflaterOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PluginBinaryFetchTest {
    @Test
    fun `binary request and response preserve exact bytes`() {
        val bytes = byteArrayOf(0x00, 0x01, 0x7f, 0x80.toByte(), 0xff.toByte())
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(Buffer().write(bytes)))

            val response = fetch(
                url = server.url("/binary").toString(),
                bodyKind = "base64",
                body = Base64.getEncoder().encodeToString(bytes)
            )

            assertArrayEquals(bytes, server.takeRequest().body.readByteArray())
            assertArrayEquals(bytes, response[2] as ByteArray)
        }
    }

    @Test
    fun `text request remains UTF8 encoded`() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("ok"))

            val response = fetch(
                url = server.url("/text").toString(),
                bodyKind = "text",
                body = "café"
            )

            assertArrayEquals(
                "café".toByteArray(Charsets.UTF_8),
                server.takeRequest().body.readByteArray()
            )
            assertEquals("ok", response[1])
            assertNull(response[2])
        }
    }

    @Test
    fun largeUtf8HtmlIsNotCopiedIntoJsonOrBinaryPayload() {
        val html = "<div>İstanbul 🌐 \"&\"</div>\n".repeat(12_000)
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setChunkedBody(html, 4096))
            val response = fetch(server.url("/page").toString(), "none", "")
            val meta = JsonParser.parseString(response[0] as String).asJsonObject
            assertEquals(setOf("ok", "status", "statusText", "url", "headers", "truncated"), meta.keySet())
            assertEquals(false, meta.get("truncated").asBoolean)
            assertEquals(html, response[1])
            assertNull(response[2])
        }
    }

    @Test
    fun htmlKeepsUtf8ContentAcrossTheUsualResponseBoundary() {
        val html = "a".repeat(1024 * 1024 - 1) + "🌐</body></html>"
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type", "text/html; charset=UTF-8").setBody(html))
            val response = fetch(server.url("/page").toString(), "none", "")
            assertEquals(false, JsonParser.parseString(response[0] as String).asJsonObject["truncated"].asBoolean)
            assertEquals(html, response[1])
            assertNull(response[2])
        }
    }

    @Test
    fun chunkedHtmlStillHasAHardLimitAndPreservesIncompleteUtf8Bytes() {
        val text = "a".repeat(1536 * 1024 - 1)
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type", "text/html")
                .setChunkedBody(text + "🌐", 8192))
            val response = fetch(server.url("/page").toString(), "none", "")
            assertEquals(true, JsonParser.parseString(response[0] as String).asJsonObject["truncated"].asBoolean)
            assertEquals(text + '\uFFFD', response[1])
            assertArrayEquals(text.toByteArray() + 0xf0.toByte(), response[2] as ByteArray)
        }
    }

    @Test
    fun compressedHtmlLimitAppliesAfterDecompression() {
        val text = "a".repeat(1536 * 1024)
        val compressed = Buffer()
        DeflaterOutputStream(compressed.outputStream()).use { it.write((text + "extra").toByteArray()) }
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type", "text/html")
                .setHeader("Content-Encoding", "deflate").setBody(compressed))
            val response = fetch(server.url("/page").toString(), "none", "")
            assertEquals(true, JsonParser.parseString(response[0] as String).asJsonObject["truncated"].asBoolean)
            assertEquals(text, response[1])
            assertNull(response[2])
        }
    }

    @Test
    fun nonUtf8BodyKeepsTheOriginalBytesAlongsideItsDecodedText() {
        val bytes = byteArrayOf(0x63, 0x61, 0x66, 0xe9.toByte())
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type", "text/plain; charset=iso-8859-1")
                .setBody(Buffer().write(bytes)))
            val response = fetch(server.url("/latin-1").toString(), "none", "")
            assertEquals("café", response[1])
            assertArrayEquals(bytes, response[2] as ByteArray)
        }
    }

    @Test
    fun responseLimitDistinguishesExactFitFromTruncation() {
        val text = "a".repeat(1024 * 1024)
        MockWebServer().use { server ->
            for (suffix in listOf("", "b")) {
                server.enqueue(MockResponse().setBody(text + suffix))
                val response = fetch(server.url("/limit").toString(), "none", "")
                val meta = JsonParser.parseString(response[0] as String).asJsonObject
                assertEquals(suffix.isNotEmpty(), meta.get("truncated").asBoolean)
                assertEquals(text, response[1])
            }
        }
    }

    @Test
    fun headReturnsMetadataWithoutDownloadingTheResource() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Length", "524288"))
            val url = server.url("/metadata").toString()
            val response = PluginRuntime().performNativeFetch(
                url, "HEAD", "{}", "none", "", true, mutableSetOf(),
                System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            )
            assertEquals("HEAD", server.takeRequest(5, TimeUnit.SECONDS)?.method)
            val meta = JsonParser.parseString(response[0] as String).asJsonObject
            assertEquals(200, meta.get("status").asInt)
            assertEquals("524288", meta.getAsJsonObject("headers").get("content-length").asString)
            assertEquals("", response[1])
        }
    }

    @Test
    fun expiredProviderCannotStartAnotherRequest() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("unexpected"))
            val response = fetch(server.url("/expired").toString(), "none", "", System.nanoTime())
            assertEquals(0, server.requestCount)
            val meta = JsonParser.parseString(response[0] as String).asJsonObject
            assertEquals(0, meta.get("status").asInt)
            assertEquals("Plugin request deadline exceeded", meta.get("statusText").asString)
        }
    }

    @Test
    fun cancellingSuspendedFetchCancelsTheCallAndReleasesTracking() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val url = server.url("/slow").toString()
            val calls = java.util.concurrent.ConcurrentHashMap.newKeySet<Call>()
            val waiter = launch(Dispatchers.IO) {
                PluginRuntime().performNativeFetch(
                    url, "GET", "{}", "none", "", true, calls,
                    System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
                )
            }
            org.junit.Assert.assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            val call = calls.single()
            waiter.cancelAndJoin()
            org.junit.Assert.assertTrue(call.isCanceled())
            org.junit.Assert.assertTrue(calls.isEmpty())
        }
    }

    private fun fetch(
        url: String,
        bodyKind: String,
        body: String,
        deadline: Long = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
    ) = runBlocking {
        PluginRuntime().performNativeFetch(
            url, "POST", """{"Content-Type":"application/octet-stream"}""",
            bodyKind, body, true, mutableSetOf(), deadline
        )
    }
}
