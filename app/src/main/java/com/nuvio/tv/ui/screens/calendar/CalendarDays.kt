package com.nuvio.tv.ui.screens.calendar

import androidx.compose.runtime.Immutable
import com.nuvio.tv.core.util.parseEpisodeReleaseInstant
import com.nuvio.tv.core.util.parseEpisodeReleaseLocalDate
import com.nuvio.tv.domain.model.CalendarEpisode
import com.nuvio.tv.domain.model.CalendarSeries
import com.nuvio.tv.ui.screens.home.ContinueWatchingItem
import com.nuvio.tv.ui.screens.home.NextUpInfo
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.TreeMap

internal const val CALENDAR_PAST_DAYS = 7L
internal const val CALENDAR_FUTURE_DAYS = 120L
private const val ISO_DATE_LENGTH = 10

@Immutable
data class CalendarDay(
    val date: LocalDate,
    val items: List<ContinueWatchingItem.NextUp>
)

internal fun buildCalendarDays(
    series: List<CalendarSeries>,
    nowMs: Long,
    zone: ZoneId,
    today: LocalDate,
    formatAirDate: (LocalDate) -> String
): List<CalendarDay> {
    val firstDay = today.minusDays(CALENDAR_PAST_DAYS)
    val lastDay = today.plusDays(CALENDAR_FUTURE_DAYS)
    val buckets = TreeMap<LocalDate, MutableList<ContinueWatchingItem.NextUp>>()
    for (entry in series) {
        for (episode in entry.episodes) {
            val (date, releasedAt) = calendarRelease(episode.released, zone) ?: continue
            if (date.isBefore(firstDay) || date.isAfter(lastDay)) continue
            buckets.getOrPut(date) { ArrayList() } += entry.toCalendarItem(episode, releasedAt, nowMs, date, formatAirDate)
        }
    }
    return buckets.map { (date, items) ->
        CalendarDay(
            date = date,
            items = items.sortedWith(
                compareBy<ContinueWatchingItem.NextUp> { it.info.sortTimestamp }
                    .thenBy { it.info.name.lowercase() }
                    .thenBy { it.info.season }
                    .thenBy { it.info.episode }
            )
        )
    }
}

private fun calendarRelease(raw: String, zone: ZoneId): Pair<LocalDate, Long>? {
    if (raw.length == ISO_DATE_LENGTH) {
        val date = runCatching { LocalDate.parse(raw) }.getOrNull()
        if (date != null) return date to date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    }
    val instant = runCatching { Instant.parse(raw) }.getOrNull()
    if (instant != null) return instant.atZone(zone).toLocalDate() to instant.toEpochMilli()
    val date = parseEpisodeReleaseLocalDate(raw, zone) ?: return null
    val releasedAt = parseEpisodeReleaseInstant(raw, zone)?.toEpochMilli() ?: return null
    return date to releasedAt
}

internal fun calendarFocusDayIndex(days: List<CalendarDay>, today: LocalDate): Int {
    val upcoming = days.indexOfFirst { !it.date.isBefore(today) }
    return if (upcoming >= 0) upcoming else days.lastIndex.coerceAtLeast(0)
}

private fun CalendarSeries.toCalendarItem(
    episode: CalendarEpisode,
    releasedAt: Long,
    nowMs: Long,
    date: LocalDate,
    formatAirDate: (LocalDate) -> String
): ContinueWatchingItem.NextUp {
    val hasAired = releasedAt <= nowMs
    return ContinueWatchingItem.NextUp(
        NextUpInfo(
            contentId = contentId,
            contentType = contentType,
            name = name,
            poster = poster,
            backdrop = background,
            logo = logo,
            videoId = episode.videoId,
            season = episode.season,
            episode = episode.episode,
            episodeTitle = episode.title,
            thumbnail = episode.thumbnail,
            released = episode.released,
            hasAired = hasAired,
            airDateLabel = if (hasAired) null else formatAirDate(date),
            lastWatched = 0L,
            sortTimestamp = releasedAt,
            releaseTimestamp = releasedAt
        )
    )
}
