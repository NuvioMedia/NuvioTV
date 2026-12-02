package com.nuvio.tv.core.calendar

import com.nuvio.tv.data.mediaserver.ServerItemRef
import com.nuvio.tv.data.simkl.SimklListStatus
import com.nuvio.tv.data.simkl.simklLibraryStatusDefinitions
import com.nuvio.tv.domain.model.LibraryEntry
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.model.WatchedItem

internal const val CALENDAR_MAX_TARGETS = 150
internal const val CALENDAR_RECENT_PROGRESS_MS = 90L * 24 * 3_600_000L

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
    limit: Int = CALENDAR_MAX_TARGETS
): List<CalendarTarget> {
    val targets = LinkedHashMap<String, CalendarTarget>()
    val recentCutoff = nowMs - CALENDAR_RECENT_PROGRESS_MS
    val droppedInLibrary = library.asSequence().filter { it.isPausedOrDropped() }.mapTo(HashSet()) { it.id }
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
        .filterNot { (_, target) -> isDropped(target.contentId) || target.contentId in droppedInLibrary }
        .sortedByDescending { (watchedAt, _) -> watchedAt }
        .forEach { (_, target) -> targets.putIfAbsent(target.contentId, target) }
    library.asSequence()
        .filter { it.type.isEpisodic() && it.id.isTrackable() }
        .filterNot { isDropped(it.id) || it.isPausedOrDropped() }
        .sortedWith(compareBy<LibraryEntry> { it.followRank() }.thenByDescending { it.listedAt })
        .forEach { entry ->
            targets.putIfAbsent(
                entry.id,
                CalendarTarget(entry.id, entry.type, entry.name, entry.poster, entry.background, entry.logo)
            )
        }
    return targets.values.take(limit)
}

private val simklStatusByListKey = simklLibraryStatusDefinitions.associate { it.key to it.status }

private fun LibraryEntry.simklStatus(): SimklListStatus? = listKeys.firstNotNullOfOrNull(simklStatusByListKey::get)

internal fun LibraryEntry.isPausedOrDropped(): Boolean =
    simklStatus() == SimklListStatus.DROPPED || simklStatus() == SimklListStatus.ON_HOLD

private fun LibraryEntry.followRank(): Int = when (simklStatus()) {
    SimklListStatus.WATCHING -> 0
    null -> 1
    SimklListStatus.PLAN_TO_WATCH -> 2
    else -> 3
}

private fun String.isEpisodic(): Boolean =
    equals("series", ignoreCase = true) || equals("tv", ignoreCase = true)

private fun String.isTrackable(): Boolean = isNotBlank() && !ServerItemRef.isServerId(this)
