package com.nuvio.tv.core.usenet

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request

/** A Usenet client's User-Agent at one release. [download] clients grab NZBs; the others search. */
data class UsenetClientAgent(val product: String, val version: String, val download: Boolean) {
    /** As the client writes it: "Product/version". */
    val userAgent: String get() = "$product/$version"
}

/**
 * Some indexers only answer the clients they know. These are the User-Agents those clients send,
 * kept at their latest stable release, so a value the user picks does not silently go stale. Each
 * product token is spelled as the client's own source writes it (NZBGet in lowercase).
 *
 * Versions are looked up only when the user opens the list, from each project's latest GitHub release.
 */
object UsenetClientAgents {
    private class Source(val product: String, val repo: String, val download: Boolean, val knownVersion: String)

    // Search clients first, then the download clients that grab NZBs.
    private val sources = listOf(
        Source("Prowlarr", "Prowlarr/Prowlarr", download = false, knownVersion = "3.1.0.5799"),
        Source("Sonarr", "Sonarr/Sonarr", download = false, knownVersion = "4.0.20.3014"),
        Source("Radarr", "Radarr/Radarr", download = false, knownVersion = "7.0.3.10918"),
        Source("SABnzbd", "sabnzbd/sabnzbd", download = true, knownVersion = "5.1.3"),
        Source("nzbget", "nzbgetcom/nzbget", download = true, knownVersion = "26.3")
    )

    /** The releases known when this build was made. */
    val known: List<UsenetClientAgent> = sources.map { UsenetClientAgent(it.product, it.knownVersion, it.download) }

    private const val CACHE_MS = 60 * 60 * 1000L
    private val lock = Mutex()
    @Volatile private var cached: List<UsenetClientAgent>? = null
    @Volatile private var cachedAt = 0L
    private val json = Json { ignoreUnknownKeys = true }
    private val client by lazy {
        OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).callTimeout(10, TimeUnit.SECONDS).build()
    }

    /** The latest looked-up releases, or [known] when none were looked up yet. */
    val current: List<UsenetClientAgent> get() = cached ?: known

    /**
     * Looks up each client's latest release, at most once an hour. A client whose release could not
     * be read keeps its last known version; [Lookup.complete] says whether every one was read.
     */
    suspend fun latest(): Lookup = lock.withLock {
        cached?.takeIf { System.currentTimeMillis() - cachedAt < CACHE_MS }?.let { return Lookup(it, complete = true) }
        val versions = withContext(Dispatchers.IO) {
            coroutineScope { sources.map { source -> async { runCatching { fetchVersion(source.repo) }.getOrNull() } }.awaitAll() }
        }
        val agents = sources.mapIndexed { i, source ->
            UsenetClientAgent(source.product, versions[i] ?: current[i].version, source.download)
        }
        val complete = versions.all { it != null }
        // A partial answer is shown but not kept, so the next look asks again.
        if (complete) { cached = agents; cachedAt = System.currentTimeMillis() }
        Lookup(agents, complete)
    }

    data class Lookup(val agents: List<UsenetClientAgent>, val complete: Boolean)

    private fun fetchVersion(repo: String): String? {
        val request = Request.Builder().url("https://api.github.com/repos/$repo/releases/latest")
            .header("Accept", "application/vnd.github+json").header(USER_AGENT, NUVIO_USER_AGENT).build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) null else releaseVersion(response.body?.string().orEmpty())
        }
    }

    /**
     * The version of a GitHub release document, from its tag without a leading "v". Only dotted
     * numbers (5.1.3, 4.0.20.3014) are accepted, never a rolling tag such as "testing".
     */
    internal fun releaseVersion(document: String): String? {
        val tag = runCatching { json.parseToJsonElement(document).jsonObject["tag_name"]?.jsonPrimitive?.contentOrNull }
            .getOrNull()?.trim()?.removePrefix("v") ?: return null
        return tag.takeIf { VERSION.matches(it) }
    }

    private val VERSION = Regex("\\d+(\\.\\d+){1,3}")
}
