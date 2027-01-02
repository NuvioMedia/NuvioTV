package com.nuvio.tv.core.calendar

import com.nuvio.tv.core.tracking.TrackingListStatus
import com.nuvio.tv.core.tracking.localLibraryStatusKey
import com.nuvio.tv.data.mdblist.MDBLIST_DYNAMIC_LIST_KEY_PREFIX
import com.nuvio.tv.data.mdblist.MDBLIST_EXTERNAL_LIST_KEY_PREFIX
import com.nuvio.tv.data.mdblist.MDBLIST_LIKED_LIST_KEY_PREFIX
import com.nuvio.tv.data.mdblist.MDBLIST_LIST_KEY_PREFIX
import com.nuvio.tv.data.mediaserver.ServerItemRef
import com.nuvio.tv.data.repository.TraktLibraryService
import com.nuvio.tv.data.simkl.SimklListStatus
import com.nuvio.tv.data.simkl.simklLibraryStatusDefinitions
import com.nuvio.tv.domain.model.LibraryEntry
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.model.WatchedItem

internal const val CALENDAR_MAX_TARGETS = 150
internal const val CALENDAR_RECENT_PROGRESS_MS = 90L * 24 * 3_600_000L
private const val AMBIGUOUS_SIBLING = "__ambiguous__"
private val VIDEO_SERIES_NAMESPACES = setOf("kitsu", "mal", "anilist", "anidb", "tmdb", "tvdb", "trakt", "simkl")

data class CalendarTarget(
    val contentId: String,
    val contentType: String,
    val name: String,
    val poster: String?,
    val background: String?,
    val logo: String?
)

internal fun calendarTargets(
    library: List<LibraryEntry>,
    progress: List<WatchProgress>,
    nowMs: Long,
    isDropped: (String) -> Boolean = { false },
    watched: List<WatchedItem> = emptyList(),
    seeds: List<WatchProgress> = emptyList(),
    siblings: Map<String, Set<String>> = emptyMap(),
    upcomingIds: Set<String> = emptySet(),
    limit: Int = CALENDAR_MAX_TARGETS
): List<CalendarTarget> {
    val targets = ArrayList<CalendarTarget>()
    val followedIds = HashSet<String>()
    fun follow(target: CalendarTarget) {
        val ids = siblings.validSiblingIds(target.contentId)
        if (ids.any { it in followedIds }) return
        followedIds += ids
        targets += target
    }
    val recentCutoff = nowMs - CALENDAR_RECENT_PROGRESS_MS
    val droppedInLibrary = library.asSequence().filter { it.isPausedOrDropped() }.mapTo(HashSet()) { it.id }
    fun isLeftOut(contentId: String) = isDropped(contentId) || contentId in droppedInLibrary
    val recentProgress = progress.asSequence()
        .filter { it.contentType.isEpisodic() && it.lastWatched >= recentCutoff && it.contentId.isTrackable() }
        .map { item ->
            item.lastWatched to CalendarTarget(item.contentId, item.contentType, item.name, item.poster, item.backdrop, item.logo)
        }
    val recentWatches = watched.asSequence()
        .filter { it.contentType.isEpisodic() && it.watchedAt >= recentCutoff && it.contentId.isTrackable() }
        .map { item ->
            item.watchedAt to CalendarTarget(item.contentId, item.contentType, item.title, item.poster, null, null)
        }
    (recentProgress + recentWatches)
        .filterNot { (_, target) -> isLeftOut(target.contentId) }
        .sortedByDescending { (watchedAt, _) -> watchedAt }
        .forEach { (_, target) -> follow(target) }
    val (completedLibrary, activeLibrary) = library.asSequence()
        .filter { it.type.isEpisodic() && it.id.isTrackable() && it.isFollowedList() }
        .filterNot { isDropped(it.id) || it.isPausedOrDropped() }
        .sortedWith(compareBy<LibraryEntry> { it.followRank() }.thenByDescending { it.listedAt })
        .partition { it.simklStatus() == SimklListStatus.COMPLETED }
    activeLibrary.forEach { entry ->
        follow(CalendarTarget(entry.id, entry.type, entry.name, entry.poster, entry.background, entry.logo))
    }
    seeds.asSequence()
        .filter { it.contentType.isEpisodic() && it.contentId.isTrackable() }
        .filterNot { isLeftOut(it.contentId) }
        .sortedByDescending { it.lastWatched }
        .forEach { seed ->
            follow(CalendarTarget(seed.contentId, seed.contentType, seed.name, seed.poster, seed.backdrop, seed.logo))
        }
    completedLibrary.forEach { entry ->
        follow(CalendarTarget(entry.id, entry.type, entry.name, entry.poster, entry.background, entry.logo))
    }
    val upcomingPastLimit = targets.drop(limit).filter { target ->
        siblings.validSiblingIds(target.contentId).any { it in upcomingIds }
    }
    return targets.take(limit) + upcomingPastLimit
}

internal fun Map<String, Set<String>>.validSiblingIds(id: String): Set<String> {
    val known = this[id] ?: return setOf(id)
    if (AMBIGUOUS_SIBLING in known) return setOf(id)
    return known.filterTo(HashSet()) { sibling -> this[sibling]?.contains(AMBIGUOUS_SIBLING) != true } + id
}

internal fun videoSeriesId(videoId: String): String? {
    val first = videoId.indexOf(':')
    if (first <= 0) return null
    if (videoId.startsWith("tt") && first > 2 && (2 until first).all { videoId[it].isDigit() }) {
        return videoId.substring(0, first)
    }
    val second = videoId.indexOf(':', first + 1)
    if (second <= first + 1) return null
    if (VIDEO_SERIES_NAMESPACES.none { it.length == first && videoId.regionMatches(0, it, 0, first, ignoreCase = true) }) {
        return null
    }
    return videoId.substring(0, second)
}

private val readOnlyMdbListPrefixes = listOf(
    MDBLIST_DYNAMIC_LIST_KEY_PREFIX,
    MDBLIST_EXTERNAL_LIST_KEY_PREFIX,
    MDBLIST_LIKED_LIST_KEY_PREFIX
)

private val personalListPrefixes = listOf(TraktLibraryService.PERSONAL_KEY_PREFIX, MDBLIST_LIST_KEY_PREFIX)

internal fun LibraryEntry.isFollowedList(includePersonalLists: Boolean = true): Boolean =
    listKeys.isEmpty() || listKeys.any { key ->
        readOnlyMdbListPrefixes.none { key.startsWith(it) } &&
            (includePersonalLists || personalListPrefixes.none { key.startsWith(it) })
    }

private val simklStatusByListKey = simklLibraryStatusDefinitions.associate { it.key to it.status }

private fun LibraryEntry.simklStatus(): SimklListStatus? = listKeys.firstNotNullOfOrNull(simklStatusByListKey::get)

private val pausedOrDroppedLocalKeys = setOf(
    localLibraryStatusKey(TrackingListStatus.DROPPED),
    localLibraryStatusKey(TrackingListStatus.ON_HOLD)
)

internal fun LibraryEntry.isPausedOrDropped(): Boolean =
    simklStatus() == SimklListStatus.DROPPED || simklStatus() == SimklListStatus.ON_HOLD ||
        listKeys.any { it in pausedOrDroppedLocalKeys }

private fun LibraryEntry.followRank(): Int = when (simklStatus()) {
    SimklListStatus.WATCHING -> 0
    null -> 1
    SimklListStatus.PLAN_TO_WATCH -> 2
    else -> 3
}

private fun String.isEpisodic(): Boolean =
    equals("series", ignoreCase = true) || equals("tv", ignoreCase = true)

private fun String.isTrackable(): Boolean = isNotBlank() && !ServerItemRef.isServerId(this)
