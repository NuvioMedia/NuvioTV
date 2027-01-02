package com.nuvio.tv.ui.screens.player

import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class ProxyHeadersProtocolTest {

    private val baseInterceptors = PlayerPlaybackNetworking.createHttpClient().interceptors.size

    @Before
    fun setUp() {
        PlayerPlaybackNetworking.clearHttp2HostsForTest()
    }

    @After
    fun tearDown() {
        PlayerPlaybackNetworking.clearHttp2HostsForTest()
    }

    private fun isHttp2ClientCall(chain: Interceptor.Chain): Boolean {
        val call = chain.call()
        val client = call.javaClass.getMethod("getClient").invoke(call) as OkHttpClient
        return Protocol.HTTP_2 in client.protocols
    }

    private fun stubClient(
        attempts: MutableList<Boolean>,
        onRequest: (request: Request, http2Allowed: Boolean) -> Int
    ): OkHttpClient = OkHttpClient.Builder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .addInterceptor { chain ->
            val http2 = isHttp2ClientCall(chain)
            attempts += http2
            val code = onRequest(chain.request(), http2)
            Response.Builder()
                .request(chain.request())
                .protocol(if (http2) Protocol.HTTP_2 else Protocol.HTTP_1_1)
                .code(code)
                .message(if (code == 200) "OK" else "HTTP $code")
                .body("ok".toResponseBody("application/octet-stream".toMediaType()))
                .build()
        }
        .build()

    private fun moveStubToEnd(client: OkHttpClient): OkHttpClient =
        client.newBuilder().apply {
            val stub = interceptors().removeAt(0)
            interceptors().add(stub)
        }.build()

    @Test
    fun `clients without proxy headers stay on http 1_1 with no retry interceptor`() {
        val client = PlayerPlaybackNetworking.createHttpClient()
        assertEquals(listOf(Protocol.HTTP_1_1), client.protocols)
        assertEquals(baseInterceptors, client.interceptors.size)
    }

    @Test
    fun `a range only header does not add the http 2 retry`() {
        val client = PlayerPlaybackNetworking.createHttpClient(mapOf("Range" to "bytes=0-"))
        assertEquals(listOf(Protocol.HTTP_1_1), client.protocols)
        assertEquals(baseInterceptors, client.interceptors.size)
    }

    @Test
    fun `clients with proxy headers stay on http 1_1 and add exactly one retry interceptor`() {
        val client = PlayerPlaybackNetworking.createHttpClient(mapOf("Referer" to "https://example.com/"))
        assertEquals(listOf(Protocol.HTTP_1_1), client.protocols)
        assertEquals(baseInterceptors + 1, client.interceptors.size)
    }

    @Test
    fun `withHttp2On403Fallback keeps http 1_1 primary protocol and adds retry interceptor`() {
        val base = PlayerPlaybackNetworking.playbackHttpClient
        val wrapped = PlayerPlaybackNetworking.withHttp2On403Fallback(base)
        assertEquals(listOf(Protocol.HTTP_1_1), wrapped.protocols)
        assertEquals(base.interceptors.size + 1, wrapped.interceptors.size)
    }

    @Test
    fun `withHttp2On426Fallback retries https 426 over http 2 and caches host`() {
        val attempts = mutableListOf<Boolean>()
        val client = moveStubToEnd(
            PlayerPlaybackNetworking.withHttp2On426Fallback(
                stubClient(attempts) { _, http2 -> if (http2) 200 else 426 }
            )
        )

        val req = Request.Builder().url("https://h2-only.example.test/video.mp4").build()
        client.newCall(req).execute().use { resp ->
            assertEquals(200, resp.code)
            assertEquals(Protocol.HTTP_2, resp.protocol)
        }
        assertEquals(listOf(false, true), attempts)

        // Second request skips HTTP/1.1 and goes straight to HTTP/2
        client.newCall(req).execute().use { resp ->
            assertEquals(200, resp.code)
            assertEquals(Protocol.HTTP_2, resp.protocol)
        }
        assertEquals(listOf(false, true, true), attempts)
    }

    @Test
    fun `withHttp2On426Fallback does not retry 403 over http 2`() {
        val attempts = mutableListOf<Boolean>()
        val client = moveStubToEnd(
            PlayerPlaybackNetworking.withHttp2On426Fallback(
                stubClient(attempts) { _, http2 -> if (http2) 200 else 403 }
            )
        )

        val req = Request.Builder().url("https://rejects-403.example.test/video.mp4").build()
        client.newCall(req).execute().use { resp ->
            assertEquals(403, resp.code)
        }
        assertEquals(listOf(false), attempts)
    }

    @Test
    fun `withHttp2On403Fallback retries both 403 and 426 over http 2`() {
        val attempts = mutableListOf<Boolean>()
        val client = moveStubToEnd(
            PlayerPlaybackNetworking.withHttp2On403Fallback(
                stubClient(attempts) { _, http2 -> if (http2) 200 else 426 }
            )
        )

        val req = Request.Builder().url("https://proxy-h2-426.example.test/video.mp4").build()
        client.newCall(req).execute().use { resp ->
            assertEquals(200, resp.code)
            assertEquals(Protocol.HTTP_2, resp.protocol)
        }
        assertEquals(listOf(false, true), attempts)
    }

    @Test
    fun `failed http 2 retry on 426 returns original 426 without double retry or caching`() {
        val attempts = mutableListOf<Boolean>()
        val base = PlayerPlaybackNetworking.withHttp2On426Fallback(
            stubClient(attempts) { _, _ -> 426 }
        )
        // Layer a caller fallback on top (mirroring createHttpClient(proxyHeaders) over playbackHttpClient)
        val layered = moveStubToEnd(PlayerPlaybackNetworking.withHttp2On403Fallback(base))

        val req = Request.Builder().url("https://still-426.example.test/video.mp4").build()
        layered.newCall(req).execute().use { resp ->
            assertEquals(426, resp.code)
        }
        // Only 1 HTTP/1.1 attempt + 1 HTTP/2 retry (no duplicate retry from inner interceptor)
        assertEquals(listOf(false, true), attempts)

        // Host was not cached as HTTP/2, so next call still tries HTTP/1.1 first
        layered.newCall(req).execute().use { resp ->
            assertEquals(426, resp.code)
        }
        assertEquals(listOf(false, true, false, true), attempts)
    }

    @Test
    fun `cleartext http 426 is never retried over http 2`() {
        val attempts = mutableListOf<Boolean>()
        val client = moveStubToEnd(
            PlayerPlaybackNetworking.withHttp2On426Fallback(
                stubClient(attempts) { _, http2 -> if (http2) 200 else 426 }
            )
        )

        val req = Request.Builder().url("http://cleartext.example.test/video.mp4").build()
        client.newCall(req).execute().use { resp ->
            assertEquals(426, resp.code)
        }
        assertEquals(listOf(false), attempts)
    }
}
