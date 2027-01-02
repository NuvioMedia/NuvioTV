package com.nuvio.tv.data.trakt

import com.nuvio.tv.data.repository.parseContentIds
import com.nuvio.tv.domain.model.WatchProgress

internal class TraktSnapshotProjection private constructor(
    val progress: List<WatchProgress>,
    val watchedMovieIds: Set<String>,
    val watchedShowEpisodes: Map<String, Set<Pair<Int, Int>>>,
    val showIdSiblings: Map<String, Set<String>>,
    private val showPathIds: Map<String, String>,
    private val recentNextUp: List<WatchProgress>,
    private val furthestNextUp: List<WatchProgress>,
    private val showsByKey: Map<String, TraktSyncShow>,
    private val playbackByShowKey: Map<String, List<WatchProgress>>,
    private val droppedKeys: Set<String>,
    private val history: List<WatchProgress>
) {
    fun withUpdatedPlayback(snapshot: TraktSyncSnapshot): TraktSnapshotProjection {
        val playback = snapshot.playback.toPlaybackProgress()
        return TraktSnapshotProjection(
            progress = mergedProgress(history, playback.items, watchedMovieIds, watchedShowEpisodes, showIdSiblings, droppedKeys),
            watchedMovieIds = watchedMovieIds,
            watchedShowEpisodes = watchedShowEpisodes,
            showIdSiblings = showIdSiblings,
            showPathIds = showPathIds,
            recentNextUp = recentNextUp,
            furthestNextUp = furthestNextUp,
            showsByKey = showsByKey,
            playbackByShowKey = playback.byShowKey,
            droppedKeys = droppedKeys,
            history = history
        )
    }

    fun nextUp(preferFurthestEpisode: Boolean): List<WatchProgress> =
        if (preferFurthestEpisode) furthestNextUp else recentNextUp

    fun isHidden(contentId: String): Boolean {
        if (droppedKeys.isEmpty()) return false
        return contentId.trim() in droppedKeys || traktCanonicalContentId(contentId) in droppedKeys
    }

    fun traktPathId(contentId: String): String? =
        showPathIds[contentId.trim()] ?: showPathIds[traktCanonicalContentId(contentId)]

    fun isMovieWatched(contentId: String, videoId: String?): Boolean {
        val rawKey = contentId.trim()
        if (rawKey.isBlank()) return false
        if (rawKey in watchedMovieIds || traktCanonicalContentId(rawKey) in watchedMovieIds) return true
        val videoKey = videoId?.trim()?.takeIf { it.isNotBlank() && it != rawKey } ?: return false
        return traktCanonicalContentId(videoKey) in watchedMovieIds
    }

    fun episodeProgress(contentId: String): Map<Pair<Int, Int>, WatchProgress> {
        val key = traktCanonicalContentId(contentId)
        val show = showsByKey[key] ?: showsByKey[contentId.trim()]
        val result = linkedMapOf<Pair<Int, Int>, WatchProgress>()
        show?.countedEpisodes()?.forEach { episode ->
            result[episode.season to episode.number] = completedEpisodeProgress(
                contentId = key,
                show = show,
                episode = episode,
                source = WatchProgress.SOURCE_TRAKT_SHOW_PROGRESS
            )
        }
        (playbackByShowKey[key] ?: playbackByShowKey[contentId.trim()]).orEmpty()
            .sortedBy(WatchProgress::lastWatched)
            .forEach { playback ->
                val season = playback.season ?: return@forEach
                val episode = playback.episode ?: return@forEach
                result[season to episode] = playback
            }
        return result
    }

    companion object {
        val Empty = create(TraktSyncSnapshot())

        fun create(snapshot: TraktSyncSnapshot): TraktSnapshotProjection {
            val siblings = linkedMapOf<String, MutableSet<String>>()
            snapshot.watchedShows.forEach { show ->
                val keys = show.media.ids.showKeys()
                if (keys.size <= 1) return@forEach
                keys.forEach { key ->
                    val existing = siblings[key]
                    if (existing != null) {
                        existing.clear()
                        existing.add(AMBIGUOUS_SIBLING)
                    } else {
                        siblings[key] = (keys - key).toMutableSet()
                    }
                }
            }
            val ambiguous = siblings.filterValues { AMBIGUOUS_SIBLING in it }.keys

            val episodesByKey = linkedMapOf<String, MutableSet<Pair<Int, Int>>>()
            val pathIds = linkedMapOf<String, String>()
            val showsByKey = linkedMapOf<String, TraktSyncShow>()
            snapshot.watchedShows.forEach { show ->
                val keys = show.media.ids.showKeys().filter { it !in ambiguous }
                if (keys.isEmpty()) return@forEach
                val pathId = show.media.ids.slug ?: show.media.ids.trakt?.toString()
                keys.forEach { key ->
                    if (pathId != null) pathIds[key] = pathId
                    showsByKey.putIfAbsent(key, show)
                }
                val episodes = show.countedEpisodes().mapTo(linkedSetOf()) { it.season to it.number }
                if (episodes.isNotEmpty()) {
                    keys.forEach { key -> episodesByKey.getOrPut(key) { linkedSetOf() }.addAll(episodes) }
                }
            }

            val droppedKeys = snapshot.droppedShows.flatMapTo(linkedSetOf()) { it.ids.showKeys() }
            val watchedMovieIds = snapshot.watchedMovies
                .filter { it.plays > 0 }
                .flatMapTo(linkedSetOf()) { it.media.ids.movieKeys() }

            val visibleShows = snapshot.watchedShows.filterNot { show ->
                show.media.ids.showKeys().any { it in droppedKeys }
            }
            val recentNextUp = visibleShows.mapNotNull { show -> show.nextUpSeed(false, siblings) }
                .sortedByDescending(WatchProgress::lastWatched)
            val furthestNextUp = visibleShows.mapNotNull { show -> show.nextUpSeed(true, siblings) }
                .sortedByDescending(WatchProgress::lastWatched)

            val playback = snapshot.playback.toPlaybackProgress()
            val history = visibleShows.mapNotNull(TraktSyncShow::latestWatchedEpisode)

            return TraktSnapshotProjection(
                progress = mergedProgress(history, playback.items, watchedMovieIds, episodesByKey, siblings, droppedKeys),
                watchedMovieIds = watchedMovieIds,
                watchedShowEpisodes = episodesByKey,
                showIdSiblings = siblings,
                showPathIds = pathIds,
                recentNextUp = recentNextUp,
                furthestNextUp = furthestNextUp,
                showsByKey = showsByKey,
                playbackByShowKey = playback.byShowKey,
                droppedKeys = droppedKeys,
                history = history
            )
        }
    }
}

private class PlaybackProgress(
    val items: List<WatchProgress>,
    val byShowKey: Map<String, List<WatchProgress>>
)

private fun List<TraktSyncPlayback>.toPlaybackProgress(): PlaybackProgress {
    val byShowKey = linkedMapOf<String, MutableList<WatchProgress>>()
    forEach { item ->
        val show = item.show ?: return@forEach
        val progress = item.toWatchProgress() ?: return@forEach
        show.ids.showKeys().forEach { key -> byShowKey.getOrPut(key) { mutableListOf() } += progress }
    }
    return PlaybackProgress(mapNotNull(TraktSyncPlayback::toWatchProgress), byShowKey)
}

private fun mergedProgress(
    history: List<WatchProgress>,
    playback: List<WatchProgress>,
    watchedMovieIds: Set<String>,
    episodesByKey: Map<String, Set<Pair<Int, Int>>>,
    siblings: Map<String, Set<String>>,
    droppedKeys: Set<String>
): List<WatchProgress> = mergeProgress(history, playback)
    .filterNot { item ->
        item.source == WatchProgress.SOURCE_TRAKT_PLAYBACK &&
            item.isKnownWatchedPlayback(watchedMovieIds, episodesByKey, siblings)
    }
    .filterNot { item -> item.contentId in droppedKeys }
    .sortedByDescending(WatchProgress::lastWatched)

internal const val AMBIGUOUS_SIBLING = "__ambiguous__"

internal fun traktCanonicalContentId(contentId: String): String {
    val parsed = parseContentIds(contentId)
    return parsed.imdb?.takeIf(String::isNotBlank)
        ?: parsed.tmdb?.let { "tmdb:$it" }
        ?: parsed.trakt?.let { "trakt:$it" }
        ?: contentId.trim()
}

internal fun TraktSyncIds.contentId(): String =
    imdb?.takeIf(String::isNotBlank)
        ?: tmdb?.let { "tmdb:$it" }
        ?: trakt?.let { "trakt:$it" }
        ?: ""

internal fun TraktSyncIds.showKeys(): List<String> = buildList {
    imdb?.takeIf(String::isNotBlank)?.let(::add)
    tmdb?.let { add("tmdb:$it") }
    trakt?.let { add("trakt:$it") }
}

private fun TraktSyncIds.movieKeys(): List<String> = buildList {
    addAll(showKeys())
    slug?.takeIf(String::isNotBlank)?.let(::add)
}

internal fun traktProgressKey(progress: WatchProgress): String =
    if (progress.season != null && progress.episode != null) {
        "${progress.contentId}_s${progress.season}e${progress.episode}"
    } else {
        progress.contentId
    }

private fun mergeProgress(
    history: List<WatchProgress>,
    playback: List<WatchProgress>
): List<WatchProgress> {
    val merged = linkedMapOf<String, WatchProgress>()
    history.sortedByDescending(WatchProgress::lastWatched).forEach { item ->
        merged[traktProgressKey(item)] = item
    }
    playback.sortedByDescending(WatchProgress::lastWatched).forEach { item ->
        val key = traktProgressKey(item)
        val existing = merged[key]
        if (existing == null || (item.isInProgress() && item.lastWatched >= existing.lastWatched - 1_000L)) {
            merged[key] = item
        }
    }
    val historyKeys = history.filter { it.season != null && it.episode != null }
        .mapTo(hashSetOf(), ::traktProgressKey)
    merged.entries.removeAll { (key, item) ->
        item.source == WatchProgress.SOURCE_TRAKT_PLAYBACK &&
            !item.isInProgress() &&
            item.season != null &&
            item.episode != null &&
            key in historyKeys
    }
    return merged.values.toList()
}

private fun WatchProgress.isKnownWatchedPlayback(
    watchedMovies: Set<String>,
    watchedEpisodes: Map<String, Set<Pair<Int, Int>>>,
    siblings: Map<String, Set<String>>
): Boolean {
    if (isInProgress()) return false
    val keys = lookupKeys(siblings)
    if (contentType.equals("movie", ignoreCase = true)) return keys.any { it in watchedMovies }
    if (!contentType.equals("series", ignoreCase = true) && !contentType.equals("tv", ignoreCase = true)) {
        return false
    }
    val episodeKey = (season ?: return false) to (episode ?: return false)
    return keys.any { key -> watchedEpisodes[key]?.contains(episodeKey) == true }
}

private fun WatchProgress.lookupKeys(siblings: Map<String, Set<String>>): Set<String> {
    val direct = linkedSetOf<String>()
    contentId.trim().takeIf(String::isNotBlank)?.let { id ->
        direct += id
        direct += traktCanonicalContentId(id)
    }
    if (contentType.equals("movie", ignoreCase = true)) {
        traktMovieId?.let { direct += "trakt:$it" }
        videoId.trim().takeIf(String::isNotBlank)?.let { id ->
            direct += id
            direct += traktCanonicalContentId(id)
        }
    } else {
        traktShowId?.let { direct += "trakt:$it" }
    }
    val expanded = linkedSetOf<String>()
    direct.forEach { key ->
        expanded += key
        val keySiblings = siblings[key].orEmpty()
        if (AMBIGUOUS_SIBLING !in keySiblings) expanded += keySiblings
    }
    return expanded.filterTo(linkedSetOf(), String::isNotBlank)
}

private fun TraktSyncShow.nextUpSeed(
    useFurthestEpisode: Boolean,
    siblings: Map<String, Set<String>>
): WatchProgress? {
    val contentId = media.ids.contentId().takeIf(String::isNotBlank) ?: return null
    val comparator = if (useFurthestEpisode) {
        compareBy<TraktSyncEpisode>({ it.season }, { it.number }, { it.lastWatchedAtMs ?: 0L })
    } else {
        compareBy<TraktSyncEpisode>({ it.lastWatchedAtMs ?: 0L }, { it.season }, { it.number })
    }
    val episode = countedEpisodes().maxWithOrNull(comparator) ?: return null
    val seedContentId = if (contentId.startsWith("tt")) {
        siblings[contentId]
            ?.takeIf { AMBIGUOUS_SIBLING in it }
            ?.let { media.ids.tmdb?.let { tmdb -> "tmdb:$tmdb" } }
            ?: contentId
    } else {
        contentId
    }
    return completedEpisodeProgress(
        contentId = seedContentId,
        show = this,
        episode = episode,
        source = WatchProgress.SOURCE_TRAKT_SHOW_PROGRESS
    )
}

private fun TraktSyncShow.latestWatchedEpisode(): WatchProgress? {
    val contentId = media.ids.contentId().takeIf(String::isNotBlank) ?: return null
    val episode = countedEpisodes()
        .maxWithOrNull(compareBy({ it.lastWatchedAtMs ?: 0L }, { it.season }, { it.number }))
        ?: return null
    return completedEpisodeProgress(
        contentId = contentId,
        show = this,
        episode = episode,
        source = WatchProgress.SOURCE_TRAKT_HISTORY
    )
}

private fun completedEpisodeProgress(
    contentId: String,
    show: TraktSyncShow,
    episode: TraktSyncEpisode,
    source: String
): WatchProgress = WatchProgress(
    contentId = contentId,
    contentType = "series",
    name = show.media.title ?: contentId,
    poster = null,
    backdrop = null,
    logo = null,
    videoId = "$contentId:${episode.season}:${episode.number}",
    season = episode.season,
    episode = episode.number,
    episodeTitle = null,
    position = 1L,
    duration = 1L,
    lastWatched = episode.lastWatchedAtMs ?: show.lastWatchedAtMs ?: 0L,
    progressPercent = 100f,
    source = source,
    traktShowId = show.media.ids.trakt
)

private fun TraktSyncPlayback.toWatchProgress(): WatchProgress? {
    movie?.let { media ->
        val contentId = media.ids.contentId().takeIf(String::isNotBlank) ?: return null
        return WatchProgress(
            contentId = contentId,
            contentType = "movie",
            name = media.title ?: contentId,
            poster = null,
            backdrop = null,
            logo = null,
            videoId = contentId,
            season = null,
            episode = null,
            episodeTitle = null,
            position = 0L,
            duration = 0L,
            lastWatched = pausedAtMs,
            progressPercent = progress,
            source = WatchProgress.SOURCE_TRAKT_PLAYBACK,
            traktPlaybackId = id,
            traktMovieId = media.ids.trakt
        )
    }
    val media = show ?: return null
    val episode = episode ?: return null
    val contentId = media.ids.contentId().takeIf(String::isNotBlank) ?: return null
    return WatchProgress(
        contentId = contentId,
        contentType = "series",
        name = media.title ?: contentId,
        poster = null,
        backdrop = null,
        logo = null,
        videoId = "$contentId:${episode.season}:${episode.number}",
        season = episode.season,
        episode = episode.number,
        episodeTitle = episode.title,
        position = 0L,
        duration = 0L,
        lastWatched = pausedAtMs,
        progressPercent = progress,
        source = WatchProgress.SOURCE_TRAKT_PLAYBACK,
        traktPlaybackId = id,
        traktShowId = media.ids.trakt,
        traktEpisodeId = episode.traktId
    )
}
