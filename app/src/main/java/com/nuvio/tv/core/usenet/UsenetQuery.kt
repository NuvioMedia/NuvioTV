package com.nuvio.tv.core.usenet

/**
 * A free-text search of the Usenet indexers, for what no catalog lists: a sports event, a concert.
 * Its results open in the stream list under a video id that only names the query, which no addon,
 * catalog, tracker or watch history knows.
 */
object UsenetQuery {
    private const val PREFIX = "usenet-query:"

    /** The content type its stream list opens with: each result plays as a single file, like a movie. */
    const val CONTENT_TYPE = "movie"

    fun videoId(query: String): String = PREFIX + query.trim()

    /** The query [videoId] names; null for any other id. */
    fun of(videoId: String?): String? = videoId?.takeIf { it.startsWith(PREFIX) }
        ?.removePrefix(PREFIX)?.trim()?.takeIf { it.isNotEmpty() }
}
