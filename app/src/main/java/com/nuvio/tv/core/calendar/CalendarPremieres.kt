package com.nuvio.tv.core.calendar

import com.nuvio.tv.core.util.parseEpisodeReleaseInstant
import com.nuvio.tv.data.mediaserver.ServerItemRef
import com.nuvio.tv.domain.model.CalendarEpisode
import com.nuvio.tv.domain.model.CalendarSeries
import com.nuvio.tv.domain.model.LibraryEntry

private const val PREMIERE_DAY_MS = 24 * 3_600_000L
internal const val PREMIERE_LEAD_MS = 7 * PREMIERE_DAY_MS
internal const val PREMIERE_WINDOW_MS = 7 * PREMIERE_DAY_MS
internal const val CALENDAR_MAX_PREMIERE_CANDIDATES = 50

private val YEAR_PATTERN = Regex("\\d{4}")

internal fun calendarPremiereCandidates(
    library: List<LibraryEntry>,
    progressContentIds: Set<String>,
    progressSeriesIds: Set<String>,
    watchedEpisodes: Map<String, Set<Pair<Int, Int>>>,
    siblings: Map<String, Set<String>>,
    isDropped: (String) -> Boolean,
    currentYear: Int,
    limit: Int = CALENDAR_MAX_PREMIERE_CANDIDATES
): List<CalendarTarget> = library.asSequence()
    .filter { entry ->
        (entry.type.equals("series", ignoreCase = true) || entry.type.equals("tv", ignoreCase = true)) &&
            entry.id.isNotBlank() &&
            !ServerItemRef.isServerId(entry.id) &&
            entry.isFollowedList()
    }
    .filter { entry -> releaseStartYear(entry.releaseInfo)?.let { it >= currentYear - 1 } ?: true }
    .filterNot { entry ->
        entry.id in progressSeriesIds || siblings.validSiblingIds(entry.id).any { id ->
            id in progressContentIds || watchedEpisodes[id].orEmpty().isNotEmpty()
        }
    }
    .filterNot { entry -> isDropped(entry.id) || entry.isPausedOrDropped() }
    .distinctBy { it.id }
    .sortedByDescending { it.listedAt }
    .take(limit)
    .map { entry -> CalendarTarget(entry.id, entry.type, entry.name, entry.poster, entry.background, entry.logo) }
    .toList()

internal fun releaseStartYear(releaseInfo: String?): Int? =
    releaseInfo?.let { YEAR_PATTERN.find(it)?.value?.toIntOrNull() }

internal fun CalendarSeries.premiereEpisode(): CalendarEpisode? =
    episodes.firstOrNull { it.season == 1 && it.episode == 1 }

internal fun needsPremiereCheck(series: CalendarSeries?, nowMs: Long): Boolean {
    if (series == null || series.episodes.isEmpty()) return true
    val premiere = series.premiereEpisode() ?: return false
    val releasedAt = parseEpisodeReleaseInstant(premiere.released)?.toEpochMilli() ?: return true
    return releasedAt > nowMs - PREMIERE_WINDOW_MS
}
