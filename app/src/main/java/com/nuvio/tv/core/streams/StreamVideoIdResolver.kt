package com.nuvio.tv.core.streams

import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.domain.model.Meta
import kotlinx.coroutines.withTimeoutOrNull

private const val TMDB_PREFIX = "tmdb:"
private val IMDB_ID_PATTERN = Regex("^tt\\d+$")
private const val STREAM_ID_RESOLUTION_TIMEOUT_MS = 5_000L

/**
 * The `tt...` equivalent of a TMDB-prefixed video id, keeping any `:season:episode` suffix.
 * Movies map `tmdb:123` to `tt...`; episodes map `tmdb:123:1:2` to `tt...:1:2`.
 */
internal fun tmdbVideoIdToImdb(videoId: String, imdbId: String?): String? {
    if (!videoId.startsWith(TMDB_PREFIX, ignoreCase = true)) return null
    val normalizedImdbId = imdbId?.trim()?.takeIf(IMDB_ID_PATTERN::matches) ?: return null
    val remainder = videoId.substring(TMDB_PREFIX.length)
    val tmdbNumber = remainder.substringBefore(':')
    if (tmdbNumber.isEmpty() || tmdbNumber.any { !it.isDigit() }) return null
    return normalizedImdbId + remainder.removePrefix(tmdbNumber)
}

private fun parseTmdbVideoId(videoId: String): Pair<Int, String>? {
    if (!videoId.startsWith(TMDB_PREFIX, ignoreCase = true)) return null
    val remainder = videoId.substring(TMDB_PREFIX.length)
    val tmdbNumber = remainder.substringBefore(':')
    val tmdbId = tmdbNumber.toIntOrNull() ?: return null
    return tmdbId to remainder.removePrefix(tmdbNumber)
}

internal fun sameStreamContentType(first: String, second: String): Boolean {
    fun normalize(value: String): String = when (value.trim().lowercase()) {
        "movie", "film" -> "movie"
        "series", "tv", "show", "tvshow" -> "series"
        else -> value.trim().lowercase()
    }
    return normalize(first) == normalize(second)
}

private fun contentBaseId(id: String): String {
    val trimmed = id.trim()
    if (trimmed.startsWith(TMDB_PREFIX, ignoreCase = true)) {
        val remainder = trimmed.substring(TMDB_PREFIX.length)
        val tmdbNumber = remainder.substringBefore(':')
        if (tmdbNumber.isNotEmpty()) return TMDB_PREFIX + tmdbNumber
    }
    return trimmed.substringBefore(':')
}

/**
 * The IMDb id this metadata supplies for [videoId], when the metadata describes the same title.
 * Accepts the non-standard `imdb_id` field as well as an IMDb primary id.
 */
internal fun Meta.imdbIdForStreamVideo(
    type: String,
    videoId: String,
    parentMetaId: String? = null,
): String? {
    if (!sameStreamContentType(type, apiType)) return null
    val contentIds = buildSet {
        add(contentBaseId(videoId))
        parentMetaId?.let { add(contentBaseId(it)) }
    }
    if (contentIds.none { it.equals(id, ignoreCase = true) }) return null
    return imdbId?.trim()?.takeIf(IMDB_ID_PATTERN::matches)
        ?: id.takeIf(IMDB_ID_PATTERN::matches)
}

/** The alternate IMDb-based video id for a `tmdb:`-prefixed [videoId], if the metadata has one. */
internal fun Meta.alternateStreamVideoId(
    type: String,
    videoId: String,
    parentMetaId: String? = null,
): String? = tmdbVideoIdToImdb(
    videoId = videoId,
    imdbId = imdbIdForStreamVideo(type = type, videoId = videoId, parentMetaId = parentMetaId),
)

/**
 * Synchronous alternate-id resolution from metadata and already cached TMDB mappings, for UI checks.
 */
internal fun cachedAlternateStreamVideoId(
    type: String,
    videoId: String,
    parentMetaId: String? = null,
    meta: Meta? = null,
    cachedTmdbToImdb: (tmdbId: Int, mediaType: String) -> String?,
): String? {
    val (tmdbId, _) = parseTmdbVideoId(videoId) ?: return null
    val matchingMeta = meta?.takeIf { sameStreamContentType(type, it.apiType) }
    val imdbId = matchingMeta?.imdbIdForStreamVideo(type = type, videoId = videoId, parentMetaId = parentMetaId)
        ?: cachedTmdbToImdb(tmdbId, type)
    return tmdbVideoIdToImdb(videoId = videoId, imdbId = imdbId)
}

/**
 * Resolves a `tmdb:` video id to the IMDb id compatible addons expect, using metadata id or the
 * TMDB service (cache first, then lookup). Returns null for ids without an IMDb equivalent.
 */
internal suspend fun resolveAlternateStreamVideoId(
    type: String,
    videoId: String,
    parentMetaId: String? = null,
    meta: Meta? = null,
    tmdbToImdb: suspend (tmdbId: Int, mediaType: String) -> String?,
): String? {
    val (tmdbId, _) = parseTmdbVideoId(videoId) ?: return null
    val matchingMeta = meta?.takeIf { sameStreamContentType(type, it.apiType) }
    val imdbId = matchingMeta?.imdbIdForStreamVideo(type = type, videoId = videoId, parentMetaId = parentMetaId)
        ?: withTimeoutOrNull(STREAM_ID_RESOLUTION_TIMEOUT_MS) { tmdbToImdb(tmdbId, type) }
    return tmdbVideoIdToImdb(videoId = videoId, imdbId = imdbId)
}

/** Whether this addon can serve [type] for the id or its resolved IMDb equivalent. */
internal fun Addon.supportsStreamResourceOrAlternate(
    type: String,
    videoId: String,
    alternateVideoId: String?,
): Boolean =
    supportsStreamResource(type, videoId) ||
        (alternateVideoId != null && !alternateVideoId.equals(videoId) && supportsStreamResource(type, alternateVideoId))

/**
 * The id to send to this addon's stream endpoint: the content's own id when the addon accepts it,
 * otherwise its IMDb equivalent. Null when the addon accepts neither.
 */
internal fun Addon.streamRequestVideoId(
    type: String,
    videoId: String,
    alternateVideoId: String?,
): String? = when {
    supportsStreamResource(type, videoId) -> videoId
    alternateVideoId != null && !alternateVideoId.equals(videoId) && supportsStreamResource(type, alternateVideoId) -> alternateVideoId
    else -> null
}
