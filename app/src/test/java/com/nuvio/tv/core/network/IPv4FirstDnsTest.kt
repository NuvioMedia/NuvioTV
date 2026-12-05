package com.nuvio.tv.core.network

import okhttp3.Dns
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetAddress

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
