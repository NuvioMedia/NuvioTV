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
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.TimeUnit

class IPv4FirstDnsTest {

    private val ipv6 = InetAddress.getByAddress("host", ByteArray(16).also { it[15] = 1 })
    private val ipv4 = InetAddress.getByAddress("host", byteArrayOf(192.toByte(), 0, 2, 1))
    private val secondIpv6 = InetAddress.getByAddress("host", ByteArray(16).also { it[15] = 2 })

    // An object rather than a lambda: the playstore flavor builds against OkHttp 4, where Dns is not a fun interface.
    private fun dns(vararg addresses: InetAddress) = IPv4FirstDns(object : Dns {
        override fun lookup(hostname: String): List<InetAddress> = addresses.toList()
    })

    @After
    fun resetSetting() {
        IPv4FirstDns.ipv4Only = false
    }

    @Test
    fun `default keeps every address with IPv4 first`() {
        assertEquals(listOf(ipv4, ipv6, secondIpv6), dns(ipv6, ipv4, secondIpv6).lookup("host"))
    }

    @Test
    fun `IPv4 only drops IPv6 addresses`() {
        IPv4FirstDns.ipv4Only = true

        assertEquals(listOf(ipv4), dns(ipv6, ipv4, secondIpv6).lookup("host"))
    }

    @Test
    fun `IPv4 only keeps an IPv6-only host reachable`() {
        IPv4FirstDns.ipv4Only = true

        assertEquals(listOf(ipv6, secondIpv6), dns(ipv6, secondIpv6).lookup("host"))
    }
}

/**
 * Verifies IPv4FirstDns against OkHttp's own fast fallback on dual-stack loopback servers
 * bound to the same port over ::1 and 127.0.0.1.
 */
class IPv4FirstDnsOkHttpTest {

    private val ipv6Server = MockWebServer()
    private val ipv4Server = MockWebServer()
    private val loopback6 = InetAddress.getByName("::1")
    private val loopback4 = InetAddress.getByName("127.0.0.1")

    private val testDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> = when (hostname) {
            DUAL_STACK_HOST -> listOf(loopback6, loopback4)
            IPV6_ONLY_HOST -> listOf(loopback6)
            else -> Dns.SYSTEM.lookup(hostname)
        }
    }

    private val client = OkHttpClient.Builder()
        .dns(IPv4FirstDns(testDns))
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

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
    }

    @After
    fun tearDown() {
        IPv4FirstDns.ipv4Only = false
        runCatching { ipv6Server.shutdown() }
        runCatching { ipv4Server.shutdown() }
    }

    @Test
    fun `default lets OkHttp fast fallback connect over IPv6`() {
        IPv4FirstDns.ipv4Only = false

        get(DUAL_STACK_HOST)

        assertEquals(1, ipv6Server.requestCount)
        assertEquals(0, ipv4Server.requestCount)
    }

    @Test
    fun `IPv4 only forces OkHttp onto IPv4 despite fast fallback`() {
        IPv4FirstDns.ipv4Only = true

        get(DUAL_STACK_HOST)

        assertEquals(1, ipv4Server.requestCount)
        assertEquals(0, ipv6Server.requestCount)
    }

    @Test
    fun `IPv4 only still connects to an IPv6-only host`() {
        IPv4FirstDns.ipv4Only = true

        get(IPV6_ONLY_HOST)

        assertEquals(1, ipv6Server.requestCount)
        assertEquals(0, ipv4Server.requestCount)
    }

    @Test
    fun `a pooled connection keeps its family until the pool is evicted`() {
        get(DUAL_STACK_HOST)
        IPv4FirstDns.ipv4Only = true

        get(DUAL_STACK_HOST)
        assertEquals(2, ipv6Server.requestCount)

        client.connectionPool.evictAll()
        get(DUAL_STACK_HOST)
        assertEquals(1, ipv4Server.requestCount)
    }

    private fun get(host: String) {
        val request = Request.Builder().url("http://$host:${ipv6Server.port}/test").build()
        client.newCall(request).execute().use { it.body.string() }
    }

    private companion object {
        const val DUAL_STACK_HOST = "dual-stack.test"
        const val IPV6_ONLY_HOST = "ipv6-only.test"
    }
}
