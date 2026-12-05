package com.nuvio.tv.core.network

import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Connects to the servers of installed addons over IPv4 when they have it.
 *
 * Some addons serve stream links from their own server and only accept a link from the address
 * that fetched the stream list. OkHttp starts each new connection on IPv6 and also tries IPv4
 * when IPv6 has not connected within 250 ms, so a seek that reconnects after the idle connection
 * closed could leave from a different address than the stream list. The addon client and the
 * playback clients resolve an addon server to its IPv4 addresses only, so both leave from the
 * same address. A server without IPv4 keeps its IPv6 addresses. Other servers, such as the CDNs
 * that links redirect to, connect as before.
 */
object AddonServerAddresses {
    @Volatile
    private var hosts: Set<String> = emptySet()

    fun setInstalledAddonUrls(urls: Collection<String>) {
        hosts = urls.mapNotNullTo(HashSet()) { hostOf(it) }
    }

    // Not a lambda: the playstore flavor builds against OkHttp 4, where Dns is not a fun interface.
    fun dns(delegate: Dns): Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val addresses = delegate.lookup(hostname)
            return if (hostname.lowercase() in hosts) {
                addresses.filter { it is Inet4Address }.ifEmpty { addresses }
            } else {
                addresses
            }
        }
    }

    internal fun hostOf(url: String): String? {
        val trimmed = url.trim()
        val web = if (trimmed.startsWith(STREMIO_SCHEME, ignoreCase = true)) {
            "https://" + trimmed.substring(STREMIO_SCHEME.length)
        } else {
            trimmed
        }
        return web.toHttpUrlOrNull()?.host?.lowercase()
    }

    private const val STREMIO_SCHEME = "stremio://"
}
