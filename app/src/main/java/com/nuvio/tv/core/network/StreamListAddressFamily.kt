package com.nuvio.tv.core.network

import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.ConnectException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.net.Proxy
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

/**
 * Plays a link on the address family (IPv4 or IPv6) its stream list was fetched with, when the
 * link is on the same host as the addon.
 *
 * Some addons serve stream links from their own host and only accept a link from the address
 * that requested the stream list. OkHttp starts each new connection on IPv6 and also tries IPv4
 * when IPv6 has not connected within 250 ms, so a seek that reconnects after the idle connection
 * closed can leave from the other address and be refused.
 *
 * The addon client records the family of each stream list request. Playback clients connect to a
 * recorded host on that family only, with a short connect timeout. If it cannot connect, the
 * record is dropped and the request is retried right away as usual. Other hosts are not affected.
 */
internal object StreamListAddressFamily {
    private const val MAX_HOSTS = 256
    private const val RECORDED_FAMILY_CONNECT_TIMEOUT_MS = 3_000

    // Host to "the stream list came over IPv6", least recently used first.
    private val families = object : LinkedHashMap<String, Boolean>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > MAX_HOSTS
    }

    /** Network interceptor for the addon client. */
    val recorder = Interceptor { chain ->
        val request = chain.request()
        val route = chain.connection()?.route()
        if (route != null && route.proxy.type() == Proxy.Type.DIRECT && request.url.isStreamList()) {
            record(request.url.host, route.socketAddress.address)
        }
        chain.proceed(request)
    }

    /**
     * Application interceptor for playback clients. Nothing was sent when a connect fails, so the
     * retry is safe for any request.
     */
    val fallback = Interceptor { chain ->
        val request = chain.request()
        if (familyOf(request.url.host) == null) return@Interceptor chain.proceed(request)
        val clientTimeout = chain.connectTimeoutMillis()
        val timeout = if (clientTimeout == 0) {
            RECORDED_FAMILY_CONNECT_TIMEOUT_MS
        } else {
            minOf(clientTimeout, RECORDED_FAMILY_CONNECT_TIMEOUT_MS)
        }
        try {
            chain.withConnectTimeout(timeout, TimeUnit.MILLISECONDS).proceed(request)
        } catch (e: IOException) {
            if (chain.call().isCanceled() || !e.isConnectFailure()) throw e
            forget(request.url.host)
            chain.proceed(request)
        }
    }

    fun dns(delegate: Dns): Dns = Dns { hostname ->
        val addresses = delegate.lookup(hostname)
        val ipv6 = familyOf(hostname)
        if (ipv6 == null) {
            addresses
        } else {
            addresses.filter { (it is Inet6Address) == ipv6 }.ifEmpty { addresses }
        }
    }

    fun familyOf(host: String): Boolean? = synchronized(families) { families[host.lowercase()] }

    fun record(host: String, address: InetAddress?) {
        if (address == null) return
        synchronized(families) { families[host.lowercase()] = address is Inet6Address }
    }

    fun forget(host: String) {
        synchronized(families) { families.remove(host.lowercase()) }
    }

    fun clear() {
        synchronized(families) { families.clear() }
    }

    /** The addon protocol's stream resource: `.../stream/{type}/{id}.json`. */
    private fun HttpUrl.isStreamList(): Boolean {
        val segments = pathSegments
        return segments.size >= 3 &&
            segments[segments.size - 3] == "stream" &&
            segments.last().endsWith(".json")
    }

    private fun IOException.isConnectFailure(): Boolean =
        this is ConnectException ||
            this is NoRouteToHostException ||
            (this is SocketTimeoutException && message?.contains("connect", ignoreCase = true) == true)
}

/** For the addon client: records the family of each stream list request. See [StreamListAddressFamily]. */
internal fun OkHttpClient.Builder.recordStreamListAddressFamily(): OkHttpClient.Builder =
    addNetworkInterceptor(StreamListAddressFamily.recorder)

/**
 * For playback clients: resolves with [dns], and connects to a host that served a stream list on
 * the family that list used. See [StreamListAddressFamily].
 */
internal fun OkHttpClient.Builder.useStreamListAddressFamily(dns: Dns): OkHttpClient.Builder =
    dns(StreamListAddressFamily.dns(dns)).addInterceptor(StreamListAddressFamily.fallback)
