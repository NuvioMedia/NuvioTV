package com.nuvio.tv.data.floppy

import java.io.IOException
import java.time.OffsetDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * A title the user saved in Floppy (an entry with status Planning) that NuvioTV can place.
 * Placement is by TMDB id only. Floppy never matches by title and neither does this client.
 */
data class FloppySavedTitle(
    val kind: Kind,
    val tmdbId: Long,
    val imdbId: String?,
    val title: String,
    val posterUrl: String?,
    val description: String?,
    val year: Int?,
    val genres: List<String>,
    val savedAtEpochMs: Long
) {
    enum class Kind(val libraryType: String, val wireValue: String) {
        MOVIE("movie", "movie"),
        SERIES("series", "tv")
    }

    /** The id NuvioTV catalogs use for this title: IMDb when Floppy has resolved it, else TMDB. */
    val contentId: String get() = imdbId ?: "tmdb:$tmdbId"

    /** Identity inside Floppy: a TMDB id is only unique within its media type. */
    val key: String get() = "${kind.wireValue}:$tmdbId"
}

enum class FloppySkipReason {
    /** Not a TMDB-sourced title (games, books, music, MAL anime, ...). */
    UNSUPPORTED_SOURCE,

    /** TMDB-sourced but not a movie or a TV show (a season, an episode, anime). */
    UNSUPPORTED_TYPE,

    /** A movie or show whose `media_id` is not a usable TMDB id. */
    INVALID_ID,

    /** The row did not have the documented shape. */
    MALFORMED
}

/** A saved title that was read but not placed. Surfaced for diagnostics, never matched by title. */
data class FloppySkippedTitle(
    val reason: FloppySkipReason,
    val source: String?,
    val mediaType: String?,
    val mediaId: String?,
    val title: String?
)

data class FloppySavedTitlesPage(
    val titles: List<FloppySavedTitle>,
    val skipped: List<FloppySkippedTitle>,
    /** Offset of the next page, or null when Floppy says there is none. */
    val nextOffset: Int?
)

/** The whole saved-title read: every page, de-duplicated. */
data class FloppySavedTitlesSnapshot(
    val titles: List<FloppySavedTitle>,
    val skipped: List<FloppySkippedTitle>
)

/** Floppy answered 2xx but not with the documented list shape. */
class FloppyMalformedResponseException(message: String) : IOException(message)

private val IMDB_ID = Regex("tt[0-9]+")

/**
 * Parses one page of `GET /api/v1/media/?status=planning`. See "Library source" in the Floppy
 * client guide. [requestedOffset] is the offset that was asked for; it guards against a server that
 * reports a next page without moving forward.
 */
fun parseFloppySavedTitlesPage(body: String, requestedOffset: Int): FloppySavedTitlesPage {
    val root = try {
        Json.parseToJsonElement(body) as? JsonObject
    } catch (_: Exception) {
        null
    } ?: throw FloppyMalformedResponseException("Floppy saved titles were not a JSON object")
    val rows = root["results"] as? JsonArray
        ?: throw FloppyMalformedResponseException("Floppy saved titles had no results list")
    val pagination = root["pagination"] as? JsonObject

    val titles = mutableListOf<FloppySavedTitle>()
    val skipped = mutableListOf<FloppySkippedTitle>()
    rows.forEach { row ->
        when (val outcome = placeFloppyRow(row)) {
            is RowOutcome.Placed -> titles += outcome.title
            is RowOutcome.Skipped -> skipped += outcome.title
        }
    }

    val nextUrl = pagination?.get("next")?.stringOrNull()
    val nextOffset = if (nextUrl == null) {
        null
    } else {
        // The next URL is only read for its offset. It is never requested as given: a server behind a
        // reverse proxy may report an internal host, and the token must only go to the saved address.
        val advertised = nextUrl.toHttpUrlOrNull()?.queryParameter("offset")?.toIntOrNull()
        val offset = advertised ?: (requestedOffset + rows.size)
        if (rows.isEmpty() || offset <= requestedOffset) {
            throw FloppyMalformedResponseException("Floppy reported another page without moving forward")
        }
        offset
    }
    return FloppySavedTitlesPage(titles, skipped, nextOffset)
}

private sealed interface RowOutcome {
    data class Placed(val title: FloppySavedTitle) : RowOutcome
    data class Skipped(val title: FloppySkippedTitle) : RowOutcome
}

private fun placeFloppyRow(row: JsonElement): RowOutcome {
    val item = (row as? JsonObject)?.get("item") as? JsonObject
        ?: return RowOutcome.Skipped(FloppySkippedTitle(FloppySkipReason.MALFORMED, null, null, null, null))
    val source = item.string("source")
    val mediaType = item.string("media_type")
    val mediaId = item.string("media_id")
    val name = item.string("title")
    fun skip(reason: FloppySkipReason) =
        RowOutcome.Skipped(FloppySkippedTitle(reason, source, mediaType, mediaId, name))

    if (source == null || mediaType == null) return skip(FloppySkipReason.MALFORMED)
    if (!source.equals("tmdb", ignoreCase = true)) return skip(FloppySkipReason.UNSUPPORTED_SOURCE)
    val kind = when (mediaType.lowercase()) {
        "movie" -> FloppySavedTitle.Kind.MOVIE
        "tv" -> FloppySavedTitle.Kind.SERIES
        else -> return skip(FloppySkipReason.UNSUPPORTED_TYPE)
    }
    val tmdbId = mediaId?.toLongOrNull()?.takeIf { it > 0L } ?: return skip(FloppySkipReason.INVALID_ID)

    val ids = item["ids"] as? JsonObject
    val imdb = ids?.string("imdb")?.takeIf { IMDB_ID.matches(it) }
    val image = (item.string("card_image") ?: item.string("image"))
        ?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
    return RowOutcome.Placed(
        FloppySavedTitle(
            kind = kind,
            tmdbId = tmdbId,
            imdbId = imdb,
            title = name?.takeIf { it.isNotBlank() } ?: (imdb ?: "tmdb:$tmdbId"),
            posterUrl = image,
            description = item.string("synopsis")?.takeIf { it.isNotBlank() },
            year = item.string("release_datetime")?.take(4)?.toIntOrNull()?.takeIf { it in 1800..2200 },
            genres = (item["genres"] as? JsonArray).orEmpty().mapNotNull { it.stringOrNull()?.trim()?.takeIf(String::isNotEmpty) },
            savedAtEpochMs = (row as JsonObject).string("created_at")?.let(::parseInstantMillis) ?: 0L
        )
    )
}

private fun JsonObject.string(key: String): String? = this[key]?.stringOrNull()

private fun JsonElement.stringOrNull(): String? = (this as? JsonPrimitive)?.contentOrNull

private fun parseInstantMillis(value: String): Long? =
    runCatching { OffsetDateTime.parse(value).toInstant().toEpochMilli() }.getOrNull()

/** Keeps the first row for each title and the skipped rows from every page. */
internal fun mergeFloppySavedTitlePages(pages: List<FloppySavedTitlesPage>): FloppySavedTitlesSnapshot {
    val titles = LinkedHashMap<String, FloppySavedTitle>()
    pages.forEach { page -> page.titles.forEach { titles.putIfAbsent(it.key, it) } }
    return FloppySavedTitlesSnapshot(titles.values.toList(), pages.flatMap { it.skipped })
}
