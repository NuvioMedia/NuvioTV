package com.nuvio.tv.core.network

import okhttp3.Dns
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Custom DNS that reorders resolved addresses to place IPv4 (Inet4Address)
 * before IPv6 (Inet6Address). This avoids 60s timeout delays on networks
 * with broken IPv6 routing (issue #651).
 *
 * When [ipv4Only] is on, only the IPv4 addresses are returned, so clients that
 * race address families (OkHttp 5 fast fallback) still connect over IPv4.
 * A host without an IPv4 address keeps all its addresses.
 */
class IPv4FirstDns(private val delegate: Dns = Dns.SYSTEM) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = delegate.lookup(hostname)
        if (ipv4Only) {
            return addresses.filter { it is Inet4Address }.ifEmpty { addresses }
        }
        return addresses.sortedBy { if (it is Inet4Address) 0 else 1 }
    }

    companion object {
        /** The device's "Use IPv4 only" setting: read at startup and updated when it changes. */
        @Volatile
        var ipv4Only: Boolean = false
    }
}
