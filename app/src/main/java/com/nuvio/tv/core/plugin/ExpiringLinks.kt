package com.nuvio.tv.core.plugin

import com.nuvio.tv.domain.model.LocalScraperResult

private const val MAX_EXPIRING_LINKS = 200

/** A link its provider said stops working at [expiresAtMs]; [renew] asks that provider alone for a new one. */
internal class ExpiringLink(
    val url: String,
    val obtainedAtMs: Long,
    val expiresAtMs: Long,
    val renew: suspend () -> ExpiringLink?,
)

/** The links with a known expiry found by the last searches, by URL. */
internal object ExpiringLinks {
    private val lock = Any()
    private val links = LinkedHashMap<String, ExpiringLink>()

    fun register(link: ExpiringLink) = synchronized(lock) {
        links.remove(link.url)
        links[link.url] = link
        while (links.size > MAX_EXPIRING_LINKS) links.remove(links.keys.first())
    }

    fun find(url: String): ExpiringLink? = synchronized(lock) { links[url] }

    /** Remembers which of the [results] of a plugin expire; [search] runs that plugin again. */
    fun registerPluginResults(results: List<LocalScraperResult>, search: suspend () -> List<LocalScraperResult>) {
        results.forEachIndexed { index, result -> result.toExpiringLink(index, search = search)?.let(::register) }
    }
}

internal fun LocalScraperResult.toExpiringLink(
    index: Int,
    now: () -> Long = System::currentTimeMillis,
    search: suspend () -> List<LocalScraperResult>,
): ExpiringLink? {
    val expiresAtMs = expiresAtMs ?: return null
    val original = this
    return ExpiringLink(url, now(), expiresAtMs) {
        search().renewalOf(original, index)?.toExpiringLink(index, now, search)
    }
}

/** The same source among the results of a new search: the one in its place, or the only one that looks like it. */
internal fun List<LocalScraperResult>.renewalOf(original: LocalScraperResult, index: Int): LocalScraperResult? {
    fun LocalScraperResult.isSameSource() =
        name == original.name && title == original.title && quality == original.quality && language == original.language
    return getOrNull(index)?.takeIf { it.isSameSource() } ?: singleOrNull { it.isSameSource() }
}
