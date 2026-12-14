package com.nuvio.tv.data.floppy.progress

import com.nuvio.tv.core.tracking.selectPreferredTrackingNextUpSeeds
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.model.WatchedItem
import java.time.Instant
import kotlinx.serialization.Serializable

/** A verified Floppy identity: an IMDb id or a TMDB id. Titles are never used to match. */
internal data class FloppyTitleId(val imdb: String?, val tmdb: Long?) {
    /** The id NuvioTV uses for the title, matching the other tracking sources. */
    val contentId: String get() = imdb ?: "tmdb:$tmdb"
    val aliases: Set<String>
        get() = buildSet {
            imdb?.let { add(it) }
            tmdb?.let { add("tmdb:$it") }
        }

    companion object {
        private val IMDB = Regex("tt[0-9]+")

        fun from(ids: Map<String, String>): FloppyTitleId? {
            val imdb = ids["imdb"]?.takeIf { IMDB.matches(it) }
            val tmdb = ids["tmdb"]?.toLongOrNull()?.takeIf { it > 0L }
            return if (imdb == null && tmdb == null) null else FloppyTitleId(imdb, tmdb)
        }
    }
}

@Serializable
internal data class FloppyProgressEntry(
    val imdb: String? = null,
    val tmdb: Long? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val itemId: Long? = null,
    val sequence: Long? = null,
    val positionSeconds: Long = 0,
    val durationSeconds: Long = 0,
    val completed: Boolean = false,
    /** Floppy sends no timestamp on progress rows, so this is when this client learned of the position. */
    val seenAtEpochMs: Long = 0
)

@Serializable
internal data class FloppyWatchedEntry(
    val imdb: String? = null,
    val tmdb: Long? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val itemId: Long? = null,
    val sequence: Long? = null,
    val revision: Long? = null,
    val watchedAtEpochMs: Long = 0
)

/** The client's copy of Floppy's progress and watched state, keyed by title and episode coordinates. */
@Serializable
internal data class FloppyMirror(
    val progress: Map<String, FloppyProgressEntry> = emptyMap(),
    val watched: Map<String, FloppyWatchedEntry> = emptyMap()
) {
    /**
     * Applies one progress row as an absolute assertion. Replays are harmless; a row older than
     * what is already held (by sequence) is ignored. Unmappable rows are skipped and counted by the caller.
     */
    fun applyProgress(row: FloppySyncRow, nowEpochMs: Long): FloppyMirror {
        val key = row.key() ?: return this
        val id = FloppyTitleId.from(row.ids) ?: return this
        val existing = progress[key]
        if (isStale(existing?.sequence, row.sequence)) return this
        if (row.kind == KIND_DELETE) return copy(progress = progress - key)
        val entry = FloppyProgressEntry(
            imdb = id.imdb, tmdb = id.tmdb, season = row.seasonNumber, episode = row.episodeNumber,
            itemId = row.itemId, sequence = row.sequence,
            positionSeconds = row.positionSeconds ?: 0, durationSeconds = row.durationSeconds ?: 0,
            completed = row.completed == true,
            seenAtEpochMs = if (existing != null && existing.samePosition(row)) existing.seenAtEpochMs else nowEpochMs
        )
        return copy(progress = progress + (key to entry))
    }

    /**
     * Applies one watched row. `watched=false` or a delete is an unwatched assertion: it removes
     * the watched flag only, and never touches a resume position or implies play history was erased.
     */
    fun applyWatched(row: FloppySyncRow): FloppyMirror {
        val key = row.key() ?: return this
        val id = FloppyTitleId.from(row.ids) ?: return this
        val existing = watched[key]
        if (existing?.revision != null && row.revision != null && row.revision < existing.revision) return this
        if (isStale(existing?.sequence, row.sequence)) return this
        if (row.kind == KIND_DELETE || row.watched == false) return copy(watched = watched - key)
        val entry = FloppyWatchedEntry(
            imdb = id.imdb, tmdb = id.tmdb, season = row.seasonNumber, episode = row.episodeNumber,
            itemId = row.itemId, sequence = row.sequence, revision = row.revision,
            watchedAtEpochMs = parseInstant(row.watchedAt) ?: existing?.watchedAtEpochMs ?: 0
        )
        return copy(watched = watched + (key to entry))
    }

    fun removeProgress(contentId: String, season: Int?, episode: Int?): FloppyMirror {
        val keys = progress.filter { (_, entry) ->
            entry.season == season && entry.episode == episode && contentId in entry.titleId().aliases
        }.keys
        return if (keys.isEmpty()) this else copy(progress = progress - keys)
    }

    private fun isStale(existing: Long?, incoming: Long?) = existing != null && incoming != null && incoming < existing

    private fun FloppyProgressEntry.samePosition(row: FloppySyncRow) =
        positionSeconds == (row.positionSeconds ?: 0) && durationSeconds == (row.durationSeconds ?: 0) &&
            completed == (row.completed == true)

    companion object {
        const val KIND_DELETE = "delete"

        /** A row is an episode only with real coordinates; movies never carry them. */
        private fun FloppySyncRow.key(): String? {
            val id = FloppyTitleId.from(ids) ?: return null
            val isMovie = mediaType == "movie"
            val season = seasonNumber
            val episode = episodeNumber
            return when {
                isMovie -> id.contentId
                season != null && season >= 0 && episode != null && episode >= 1 -> "${id.contentId}:$season:$episode"
                else -> null
            }
        }

        fun parseInstant(value: String?): Long? =
            value?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
    }
}

internal fun FloppyProgressEntry.titleId() = FloppyTitleId(imdb, tmdb)
internal fun FloppyWatchedEntry.titleId() = FloppyTitleId(imdb, tmdb)

/** Read-only view of a mirror in the shapes NuvioTV's Continue Watching and watched state use. */
internal class FloppyProgressProjection(mirror: FloppyMirror) {
    val progress: List<WatchProgress> = mirror.progress.values
        .filter { !it.completed && it.positionSeconds > 0 && it.durationSeconds > 0 }
        .map { entry ->
            val id = entry.titleId()
            val percent = (entry.positionSeconds.toFloat() / entry.durationSeconds.toFloat() * 100f).coerceIn(0f, 100f)
            watchProgress(id, entry.season, entry.episode, entry.itemId, percent,
                entry.positionSeconds * 1000L, entry.durationSeconds * 1000L, entry.seenAtEpochMs,
                WatchProgress.SOURCE_REMOTE_PLAYBACK)
        }
        .sortedByDescending(WatchProgress::lastWatched)

    val watchedItems: List<WatchedItem> = mirror.watched.values.map { entry ->
        val id = entry.titleId()
        WatchedItem(
            contentId = id.contentId,
            contentType = if (entry.season == null) "movie" else "series",
            title = id.contentId,
            season = entry.season,
            episode = entry.episode,
            watchedAt = entry.watchedAtEpochMs,
            trackingProviderId = PROVIDER,
            trackingProviderItemId = entry.itemId?.let { "floppy:$it" }
        )
    }.sortedByDescending(WatchedItem::watchedAt)

    val watchedMovieIds: Set<String> = mirror.watched.values.filter { it.season == null }
        .flatMapTo(linkedSetOf()) { it.titleId().aliases }

    val watchedShowEpisodes: Map<String, Set<Pair<Int, Int>>> = mirror.watched.values
        .filter { it.season != null && it.episode != null }
        .flatMap { entry -> entry.titleId().aliases.map { it to (entry.season!! to entry.episode!!) } }
        .groupBy({ it.first }, { it.second })
        .mapValues { it.value.toSet() }

    /** imdb and tmdb forms of the same show, so a lookup by either finds the other's episodes. */
    val showIdSiblings: Map<String, Set<String>> = (mirror.watched.values.filter { it.season != null }
        .map { it.titleId().aliases } + mirror.progress.values.filter { it.season != null }.map { it.titleId().aliases })
        .flatMap { aliases -> aliases.map { it to aliases } }.toMap()

    private val episodeProgressById: Map<String, Map<Pair<Int, Int>, WatchProgress>> = progress
        .filter { it.season != null && it.episode != null }
        .flatMap { item -> (showIdSiblings[item.contentId] ?: setOf(item.contentId)).map { it to item } }
        .groupBy({ it.first }, { it.second })
        .mapValues { (_, items) -> items.associateBy { it.season!! to it.episode!! } }

    private val seeds: List<WatchProgress> = mirror.watched.values
        .filter { (it.season ?: 0) > 0 && it.episode != null }
        .map { entry ->
            watchProgress(entry.titleId(), entry.season, entry.episode, entry.itemId, 100f, 0, 0,
                entry.watchedAtEpochMs, WatchProgress.SOURCE_REMOTE_HISTORY)
        }

    fun nextUp(preferFurthest: Boolean): List<WatchProgress> = selectPreferredTrackingNextUpSeeds(seeds, preferFurthest)

    fun episodeProgress(contentId: String): Map<Pair<Int, Int>, WatchProgress> =
        episodeProgressById[contentId].orEmpty()

    fun isWatched(contentId: String, season: Int?, episode: Int?): Boolean =
        if (season != null && episode != null) season to episode in watchedShowEpisodes[contentId].orEmpty()
        else contentId in watchedMovieIds

    private fun watchProgress(
        id: FloppyTitleId, season: Int?, episode: Int?, itemId: Long?, percent: Float,
        positionMs: Long, durationMs: Long, lastWatched: Long, source: String
    ) = WatchProgress(
        contentId = id.contentId,
        contentType = if (season == null) "movie" else "series",
        name = id.contentId,
        poster = null,
        backdrop = null,
        logo = null,
        videoId = if (season == null) id.contentId else "${id.contentId}:$season:$episode",
        season = season,
        episode = episode,
        episodeTitle = null,
        position = positionMs,
        duration = durationMs,
        lastWatched = lastWatched,
        progressPercent = percent,
        source = source,
        trackingProviderId = PROVIDER,
        trackingProviderItemId = itemId?.let { "floppy:$it" },
        // Floppy sends only unfinished rows here; a completed watch arrives through watched state.
        // Never let a local percentage bar finish an open provider position on its own.
        isProviderPlaybackPosition = true
    )

    companion object {
        const val PROVIDER = "floppy"
        val Empty = FloppyProgressProjection(FloppyMirror())
    }
}
