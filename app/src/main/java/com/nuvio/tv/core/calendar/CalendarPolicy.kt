package com.nuvio.tv.core.calendar

import com.nuvio.tv.core.util.parseEpisodeReleaseInstant
import com.nuvio.tv.domain.model.CalendarEpisode
import com.nuvio.tv.domain.model.CalendarSeries

private const val HOUR_MS = 3_600_000L
private const val DAY_MS = 24 * HOUR_MS

internal const val CALENDAR_MAX_EPISODES = 60
internal const val CALENDAR_PAST_WINDOW_MS = 45 * DAY_MS
internal const val CALENDAR_STALE_MS = 60 * DAY_MS
internal const val CALENDAR_AFTER_AIR_MS = 3 * HOUR_MS
internal const val CALENDAR_MAX_WAIT_MS = 7 * DAY_MS
internal const val CALENDAR_AIRING_RECHECK_MS = 2 * DAY_MS
internal const val CALENDAR_RECENT_AIR_MS = 14 * DAY_MS
internal const val CALENDAR_IDLE_RECHECK_MS = 14 * DAY_MS
internal const val CALENDAR_MISSING_RECHECK_MS = 7 * DAY_MS
private const val FIRST_RETRY_MS = 30 * 60_000L
private const val MAX_RETRY_MS = DAY_MS

internal fun trimCalendarEpisodes(episodes: List<CalendarEpisode>, nowMs: Long): List<CalendarEpisode> {
    val cutoff = nowMs - CALENDAR_PAST_WINDOW_MS
    val seen = HashSet<Long>()
    return episodes.asSequence()
        .mapNotNull { episode ->
            val releasedAt = parseEpisodeReleaseInstant(episode.released)?.toEpochMilli() ?: return@mapNotNull null
            if (releasedAt < cutoff) null else releasedAt to episode
        }
        .sortedBy { it.first }
        .filter { (_, episode) -> seen.add(episode.season.toLong() shl 32 or episode.episode.toLong()) }
        .take(CALENDAR_MAX_EPISODES)
        .map { it.second }
        .toList()
}

internal fun nextCalendarRefreshAt(episodes: List<CalendarEpisode>, nowMs: Long): Long {
    var upcoming = Long.MAX_VALUE
    var latestAired = Long.MIN_VALUE
    for (episode in episodes) {
        val releasedAt = parseEpisodeReleaseInstant(episode.released)?.toEpochMilli() ?: continue
        if (releasedAt > nowMs) {
            if (releasedAt < upcoming) upcoming = releasedAt
        } else if (releasedAt > latestAired) {
            latestAired = releasedAt
        }
    }
    return when {
        upcoming != Long.MAX_VALUE -> minOf(upcoming + CALENDAR_AFTER_AIR_MS, nowMs + CALENDAR_MAX_WAIT_MS)
        latestAired >= nowMs - CALENDAR_RECENT_AIR_MS -> nowMs + CALENDAR_AIRING_RECHECK_MS
        latestAired != Long.MIN_VALUE -> nowMs + CALENDAR_MAX_WAIT_MS
        else -> nowMs + CALENDAR_IDLE_RECHECK_MS
    }
}

internal fun calendarRetryAt(failures: Int, nowMs: Long): Long {
    val shift = (failures - 1).coerceIn(0, 6)
    return nowMs + (FIRST_RETRY_MS shl shift).coerceAtMost(MAX_RETRY_MS)
}

internal fun isCalendarDue(series: CalendarSeries?, retryAt: Long?, nowMs: Long): Boolean {
    if (retryAt != null && retryAt > nowMs) return false
    return series == null || series.nextRefreshAt <= nowMs
}

internal fun isCalendarStale(series: CalendarSeries, nowMs: Long): Boolean =
    series.fetchedAt < nowMs - CALENDAR_STALE_MS
