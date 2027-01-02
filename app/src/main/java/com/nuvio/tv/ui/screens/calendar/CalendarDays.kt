package com.nuvio.tv.ui.screens.calendar

import androidx.compose.runtime.Immutable
import com.nuvio.tv.core.calendar.isMovieType
import com.nuvio.tv.core.util.parseEpisodeReleaseInstant
import com.nuvio.tv.core.util.parseEpisodeReleaseLocalDate
import com.nuvio.tv.domain.model.CalendarEpisode
import com.nuvio.tv.domain.model.CalendarSeries
import com.nuvio.tv.ui.screens.home.ContinueWatchingItem
import com.nuvio.tv.ui.screens.home.NextUpInfo
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.TreeMap

internal const val CALENDAR_PAST_DAYS = 7L
internal const val CALENDAR_FUTURE_DAYS = 120L
internal const val CALENDAR_GRID_CELLS = 42
internal const val CALENDAR_CELL_ARTWORK = 3
private const val ISO_DATE_LENGTH = 10

@Immutable
data class CalendarDay(
    val date: LocalDate,
    val items: List<ContinueWatchingItem.NextUp>
)

@Immutable
data class CalendarMonthCell(
    val date: LocalDate,
    val inMonth: Boolean,
    val isToday: Boolean,
    val day: CalendarDay?,
    val artwork: List<String?>,
    val overflow: Int
)

internal fun buildCalendarDays(
    series: List<CalendarSeries>,
    nowMs: Long,
    zone: ZoneId,
    from: LocalDate,
    to: LocalDate,
    formatAirDate: (LocalDate) -> String
): List<CalendarDay> {
    val buckets = TreeMap<LocalDate, MutableList<ContinueWatchingItem.NextUp>>()
    val seen = HashSet<String>()
    for (entry in series) {
        for (episode in entry.episodes) {
            val (date, releasedAt) = calendarRelease(episode.released, zone) ?: continue
            if (date.isBefore(from) || date.isAfter(to)) continue
            if (!seen.add(episodeIdentity(entry, episode))) continue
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

internal fun buildMonthGrid(
    month: YearMonth,
    firstDayOfWeek: DayOfWeek,
    today: LocalDate,
    daysByDate: Map<LocalDate, CalendarDay>
): List<CalendarMonthCell> {
    val firstDay = month.atDay(1)
    val leading = (firstDay.dayOfWeek.value - firstDayOfWeek.value + 7) % 7
    val start = firstDay.minusDays(leading.toLong())
    return List(CALENDAR_GRID_CELLS) { index ->
        val date = start.plusDays(index.toLong())
        val day = daysByDate[date]
        val shows = day?.items?.distinctBy { it.info.contentId }.orEmpty()
        CalendarMonthCell(
            date = date,
            inMonth = date.year == month.year && date.month == month.month,
            isToday = date == today,
            day = day,
            artwork = shows.take(CALENDAR_CELL_ARTWORK).map { it.info.poster },
            overflow = (shows.size - CALENDAR_CELL_ARTWORK).coerceAtLeast(0)
        )
    }
}

internal val ContinueWatchingItem.NextUp.calendarKey: String
    get() = "${info.contentId}|${info.videoId}"

internal fun calendarWatchedKeys(
    days: List<CalendarDay>,
    watchedEpisodes: Map<String, Set<Pair<Int, Int>>>,
    siblings: Map<String, Set<String>>
): Set<String> {
    if (watchedEpisodes.isEmpty()) return emptySet()
    val keys = HashSet<String>()
    for (day in days) {
        for (item in day.items) {
            val episode = item.info.season to item.info.episode
            val ids = siblings[item.info.contentId].orEmpty() + item.info.contentId
            if (ids.any { watchedEpisodes[it]?.contains(episode) == true }) keys += item.calendarKey
        }
    }
    return keys
}

private fun episodeIdentity(series: CalendarSeries, episode: CalendarEpisode): String =
    "${series.name.lowercase()}|${episode.season}|${episode.episode}|${episode.released}"

internal fun calendarFocusDayIndex(days: List<CalendarDay>, today: LocalDate): Int {
    val upcoming = days.indexOfFirst { !it.date.isBefore(today) }
    return if (upcoming >= 0) upcoming else days.lastIndex.coerceAtLeast(0)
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

private fun CalendarSeries.toCalendarItem(
    episode: CalendarEpisode,
    releasedAt: Long,
    nowMs: Long,
    date: LocalDate,
    formatAirDate: (LocalDate) -> String
): ContinueWatchingItem.NextUp {
    val hasAired = releasedAt <= nowMs
    val isNewSeason = episode.episode == 1 && episode.season > 1 && !contentType.isMovieType()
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
            releaseTimestamp = releasedAt,
            isReleaseAlert = hasAired && isNewSeason,
            isNewSeasonRelease = isNewSeason,
            isPremiere = episode.episode == 1 && episode.season == 1,
            isDigitalRelease = contentType.isMovieType()
        )
    )
}
