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
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

class AddonServerAddressesTest {

    private val ipv6 = InetAddress.getByName("2001:db8::1")
    private val ipv4 = InetAddress.getByName("192.0.2.1")
    private val dualStack = Dns { listOf(ipv6, ipv4) }

    @After
    fun tearDown() {
        AddonServerAddresses.setInstalledAddonUrls(emptyList())
    }

    @Test
    fun `addon server resolves to its IPv4 addresses`() {
        AddonServerAddresses.setInstalledAddonUrls(listOf("https://addon.example/config/manifest.json"))
        assertEquals(listOf(ipv4), AddonServerAddresses.dns(dualStack).lookup("addon.example"))
    }

    @Test
    fun `other servers resolve as before`() {
        AddonServerAddresses.setInstalledAddonUrls(listOf("https://addon.example/manifest.json"))
        assertEquals(listOf(ipv6, ipv4), AddonServerAddresses.dns(dualStack).lookup("cdn.example"))
    }

    @Test
    fun `addon server without IPv4 keeps its IPv6 addresses`() {
        AddonServerAddresses.setInstalledAddonUrls(listOf("https://addon.example/manifest.json"))
        val ipv6Only = Dns { listOf(ipv6) }
        assertEquals(listOf(ipv6), AddonServerAddresses.dns(ipv6Only).lookup("addon.example"))
    }

    @Test
    fun `installed list replaces the previous one`() {
        val dns = AddonServerAddresses.dns(dualStack)
        AddonServerAddresses.setInstalledAddonUrls(listOf("https://addon.example/manifest.json"))
        AddonServerAddresses.setInstalledAddonUrls(listOf("https://other.example/manifest.json"))
        assertEquals(listOf(ipv6, ipv4), dns.lookup("addon.example"))
        assertEquals(listOf(ipv4), dns.lookup("other.example"))
    }

    @Test
    fun `host is read from installed addon urls`() {
        assertEquals("addon.example", AddonServerAddresses.hostOf("https://Addon.Example/abc%3D/manifest.json?x=1"))
        assertEquals("addon.example", AddonServerAddresses.hostOf("stremio://addon.example/manifest.json"))
        assertEquals("addon.example", AddonServerAddresses.hostOf("  http://addon.example:7000  "))
        assertNull(AddonServerAddresses.hostOf("not a url"))
    }
}

/**
 * Servers on one port over IPv6 and IPv4 loopback, so the server that answers tells which address
 * family a request used. The clients run OkHttp's own address racing.
 */
class AddonServerAddressFamilyTest {

    private val ipv6Server = MockWebServer()
    private val ipv4Server = MockWebServer()
    private val sockets = SlowIpv6SocketFactory()

    private val loopback6 = InetAddress.getByName("::1")
    private val loopback4 = InetAddress.getByName("127.0.0.1")

    private val testDns = Dns { hostname ->
        when (hostname) {
            ADDON_HOST, CDN_HOST -> listOf(loopback6, loopback4)
            IPV6_ONLY_ADDON_HOST -> listOf(loopback6)
            else -> Dns.SYSTEM.lookup(hostname)
        }
    }

    // Like the addon client and the playback client.
    private val addonClient = client()
    private val playbackClient = client()

    @Before
    fun setUp() {
        val ok = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().setBody("ok")
        }
        ipv6Server.dispatcher = ok
        ipv4Server.dispatcher = ok
        val started = runCatching {
            ipv6Server.start(loopback6, 0)
            ipv4Server.start(loopback4, ipv6Server.port)
        }.isSuccess
        assumeTrue("IPv6 and IPv4 loopback on one port", started)
        AddonServerAddresses.closeIdleConnectionsOnNewServer(addonClient.connectionPool)
        AddonServerAddresses.closeIdleConnectionsOnNewServer(playbackClient.connectionPool)
        AddonServerAddresses.setInstalledAddonUrls(
            listOf(
                "https://$ADDON_HOST/config/manifest.json",
                "https://$IPV6_ONLY_ADDON_HOST/manifest.json"
            )
        )
    }

    @After
    fun tearDown() {
        runCatching { ipv6Server.shutdown() }
        runCatching { ipv4Server.shutdown() }
        AddonServerAddresses.setInstalledAddonUrls(emptyList())
    }

    @Test
    fun `stream list and a seek after the idle connection closed both use IPv4`() {
        get(addonClient, ADDON_HOST, STREAM_LIST)
        get(playbackClient, ADDON_HOST, PLAY)

        // The idle connection closed, and IPv6 now answers slower than OkHttp's 250 ms race window.
        playbackClient.connectionPool.evictAll()
        sockets.ipv6DelayMs = SLOW_IPV6_MS
        get(playbackClient, ADDON_HOST, PLAY)

        assertEquals(3, ipv4Server.requestCount)
        assertEquals(0, ipv6Server.requestCount)
    }

    @Test
    fun `server that is not an addon still uses IPv6`() {
        get(playbackClient, CDN_HOST, PLAY)
        assertEquals(1, ipv6Server.requestCount)
        assertEquals(0, ipv4Server.requestCount)
    }

    @Test
    fun `addon server without IPv4 still connects`() {
        get(addonClient, IPV6_ONLY_ADDON_HOST, STREAM_LIST)
        get(playbackClient, IPV6_ONLY_ADDON_HOST, PLAY)
        assertEquals(2, ipv6Server.requestCount)
    }

    @Test
    fun `connection opened while installing an addon is not reused for its stream list`() {
        AddonServerAddresses.setInstalledAddonUrls(emptyList())
        // The manifest is fetched before the addon is saved, so it races and leaves over IPv6.
        get(addonClient, ADDON_HOST, MANIFEST)
        assertEquals(1, ipv6Server.requestCount)

        AddonServerAddresses.addInstalledAddonUrl("https://$ADDON_HOST/config")
        get(addonClient, ADDON_HOST, STREAM_LIST)
        get(playbackClient, ADDON_HOST, PLAY)

        assertEquals(1, ipv6Server.requestCount)
        assertEquals(2, ipv4Server.requestCount)
    }

    @Test
    fun `connections from before a profile switch are not reused for the new addons`() {
        AddonServerAddresses.setInstalledAddonUrls(emptyList())
        get(addonClient, ADDON_HOST, CATALOG)
        get(playbackClient, ADDON_HOST, PLAY)
        assertEquals(2, ipv6Server.requestCount)

        AddonServerAddresses.setInstalledAddonUrls(listOf("https://$ADDON_HOST/config/manifest.json"))
        get(addonClient, ADDON_HOST, STREAM_LIST)
        get(playbackClient, ADDON_HOST, PLAY)

        assertEquals(2, ipv6Server.requestCount)
        assertEquals(2, ipv4Server.requestCount)
    }

    private fun client(): OkHttpClient = OkHttpClient.Builder()
        .dns(AddonServerAddresses.dns(IPv4FirstDns(testDns)))
        .socketFactory(sockets)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    private fun get(client: OkHttpClient, host: String, path: String) {
        val url = "http://$host:${ipv6Server.port}$path"
        client.newCall(Request.Builder().url(url).build()).execute().use { it.body.string() }
    }

    /** Delays IPv6 connects, as on a network where IPv6 is slow to answer. */
    private class SlowIpv6SocketFactory : SocketFactory() {
        @Volatile var ipv6DelayMs = 0L

        override fun createSocket(): Socket = object : Socket() {
            override fun connect(endpoint: SocketAddress, timeout: Int) {
                if ((endpoint as? InetSocketAddress)?.address is Inet6Address && ipv6DelayMs > 0) {
                    Thread.sleep(ipv6DelayMs)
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
        const val IPV6_ONLY_ADDON_HOST = "ipv6-addon.test"
        const val CDN_HOST = "cdn.test"
        const val MANIFEST = "/config/manifest.json"
        const val CATALOG = "/config/catalog/movie/top.json"
        const val STREAM_LIST = "/config/stream/movie/tt0000001.json"
        const val PLAY = "/playback/file.mkv"
        const val SLOW_IPV6_MS = 2_000L
    }
}
