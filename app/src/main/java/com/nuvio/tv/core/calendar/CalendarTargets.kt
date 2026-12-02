package com.nuvio.tv.core.calendar

import com.nuvio.tv.data.mediaserver.ServerItemRef
import com.nuvio.tv.domain.model.LibraryEntry
import com.nuvio.tv.domain.model.WatchProgress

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
    limit: Int = CALENDAR_MAX_TARGETS
): List<CalendarTarget> {
    val targets = LinkedHashMap<String, CalendarTarget>()
    val recentCutoff = nowMs - CALENDAR_RECENT_PROGRESS_MS
    progress.asSequence()
        .filter { it.contentType.isEpisodic() && it.lastWatched >= recentCutoff && it.contentId.isTrackable() }
        .filterNot { isDropped(it.contentId) }
        .sortedByDescending { it.lastWatched }
        .forEach { item ->
            targets.putIfAbsent(
                item.contentId,
                CalendarTarget(item.contentId, item.contentType, item.name, item.poster, item.backdrop, item.logo)
            )
        }
    library.asSequence()
        .filter { it.type.isEpisodic() && it.id.isTrackable() }
        .filterNot { isDropped(it.id) }
        .sortedByDescending { it.listedAt }
        .forEach { entry ->
            targets.putIfAbsent(
                entry.id,
                CalendarTarget(entry.id, entry.type, entry.name, entry.poster, entry.background, entry.logo)
            )
        }
    return targets.values.take(limit)
}

private fun String.isEpisodic(): Boolean =
    equals("series", ignoreCase = true) || equals("tv", ignoreCase = true)

private fun String.isTrackable(): Boolean = isNotBlank() && !ServerItemRef.isServerId(this)
