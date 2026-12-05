package com.nuvio.tv.core.network

import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/**
 * Hosts served on one port over IPv6 and IPv4 loopback, so the server that answers tells which
 * address family a request used.
 */
class StreamListAddressFamilyTest {

    private val ipv6Server = MockWebServer()
    private val ipv4Server = MockWebServer()
    private val sockets = TestSocketFactory()

    private val dualStackDns = Dns { hostname ->
        if (hostname == ADDON_HOST || hostname == OTHER_HOST) {
            listOf(InetAddress.getByName("::1"), InetAddress.getByName("127.0.0.1"))
        } else {
            Dns.SYSTEM.lookup(hostname)
        }
    }

    private val addonClient = OkHttpClient.Builder()
        .dns(IPv4FirstDns(dualStackDns))
        .recordStreamListAddressFamily()
        .defaults()
        .build()

    private val playbackClient = OkHttpClient.Builder()
        .useStreamListAddressFamily(IPv4FirstDns(dualStackDns))
        .defaults()
        .build()

    @Before
    fun setUp() {
        StreamListAddressFamily.clear()
        val ok = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().setBody("ok")
        }
        ipv6Server.dispatcher = ok
        ipv4Server.dispatcher = ok
        val started = runCatching {
            ipv6Server.start(InetAddress.getByName("::1"), 0)
            ipv4Server.start(InetAddress.getByName("127.0.0.1"), ipv6Server.port)
        }.isSuccess
        assumeTrue("IPv6 and IPv4 loopback on one port", started)
    }

    @After
    fun tearDown() {
        runCatching { ipv6Server.shutdown() }
        runCatching { ipv4Server.shutdown() }
        StreamListAddressFamily.clear()
    }

    @Test
    fun `seek after the idle connection closed stays on the stream list's family`() {
        // OkHttp tries IPv6 first, so the stream list leaves over IPv6.
        get(addonClient, ADDON_HOST, STREAM_LIST)
        get(playbackClient, ADDON_HOST, PLAY)
        assertEquals(2, ipv6Server.requestCount)

        // The idle connection closed, and IPv6 now takes longer than the 250 ms race window.
        playbackClient.connectionPool.evictAll()
        sockets.ipv6DelayMs = 400

        get(playbackClient, ADDON_HOST, PLAY)
        assertEquals(3, ipv6Server.requestCount)
        assertEquals(0, ipv4Server.requestCount)
    }

    @Test
    fun `stream list that left over IPv4 keeps playback on IPv4`() {
        sockets.ipv6DelayMs = 400
        get(addonClient, ADDON_HOST, STREAM_LIST)
        assertEquals(1, ipv4Server.requestCount)

        sockets.ipv6DelayMs = 0
        get(playbackClient, ADDON_HOST, PLAY)
        assertEquals(2, ipv4Server.requestCount)
        assertEquals(0, ipv6Server.requestCount)
    }

    @Test
    fun `other addon requests do not change the recorded family`() {
        get(addonClient, ADDON_HOST, STREAM_LIST)
        assertEquals(1, ipv6Server.requestCount)

        addonClient.connectionPool.evictAll()
        sockets.ipv6DelayMs = 400
        get(addonClient, ADDON_HOST, CATALOG)
        assertEquals(1, ipv4Server.requestCount)

        get(playbackClient, ADDON_HOST, PLAY)
        assertEquals(2, ipv6Server.requestCount)
        assertEquals(1, ipv4Server.requestCount)
    }

    @Test
    fun `host that served no stream list connects as before`() {
        get(addonClient, ADDON_HOST, STREAM_LIST)

        sockets.ipv6DelayMs = 400
        get(playbackClient, OTHER_HOST, PLAY)
        assertEquals(1, ipv4Server.requestCount)
    }

    @Test
    fun `recorded family that stops answering falls back within the short timeout`() {
        get(addonClient, ADDON_HOST, STREAM_LIST)

        playbackClient.connectionPool.evictAll()
        sockets.ipv6BlackHole = true

        val startedAt = System.nanoTime()
        get(playbackClient, ADDON_HOST, PLAY)
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)

        assertEquals(1, ipv4Server.requestCount)
        assertTrue("fell back after ${elapsedMs} ms", elapsedMs < CLIENT_CONNECT_TIMEOUT_MS / 2)
        assertNull(StreamListAddressFamily.familyOf(ADDON_HOST))
    }

    @Test
    fun `refused connection on the recorded family is retried at once`() {
        get(addonClient, ADDON_HOST, STREAM_LIST)

        playbackClient.connectionPool.evictAll()
        ipv6Server.shutdown()

        get(playbackClient, ADDON_HOST, PLAY)
        assertEquals(1, ipv4Server.requestCount)
    }

    private fun OkHttpClient.Builder.defaults(): OkHttpClient.Builder = this
        .socketFactory(sockets)
        .connectTimeout(CLIENT_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(5, TimeUnit.SECONDS)

    private fun get(client: OkHttpClient, host: String, path: String) {
        val url = "http://$host:${ipv6Server.port}$path"
        client.newCall(Request.Builder().url(url).build()).execute().use { it.body.string() }
    }

    /** IPv6 connects can be slowed down, or dropped like on a network where IPv6 stopped routing. */
    private class TestSocketFactory : SocketFactory() {
        @Volatile var ipv6DelayMs = 0L
        @Volatile var ipv6BlackHole = false

        override fun createSocket(): Socket = object : Socket() {
            override fun connect(endpoint: SocketAddress, timeout: Int) {
                if ((endpoint as? InetSocketAddress)?.address is Inet6Address) {
                    if (ipv6BlackHole) {
                        Thread.sleep(timeout.toLong())
                        throw SocketTimeoutException("Connect timed out")
                    }
                    if (ipv6DelayMs > 0) Thread.sleep(ipv6DelayMs)
                }
                super.connect(endpoint, timeout)
            }
        }

        override fun createSocket(host: String?, port: Int): Socket = throw UnsupportedOperationException()
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
            throw UnsupportedOperationException()
        override fun createSocket(host: InetAddress?, port: Int): Socket = throw UnsupportedOperationException()
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
            throw UnsupportedOperationException()
    }

    private companion object {
        const val ADDON_HOST = "addon.test"
        const val OTHER_HOST = "cdn.test"
        const val STREAM_LIST = "/manifest-path/stream/movie/tt0000001.json"
        const val CATALOG = "/manifest-path/catalog/movie/top.json"
        const val PLAY = "/playback/file.mkv"
        const val CLIENT_CONNECT_TIMEOUT_MS = 10_000L
    }
}
