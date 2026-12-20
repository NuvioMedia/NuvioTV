package com.nuvio.tv.core.calendar

import com.nuvio.tv.core.util.parseEpisodeReleaseInstant
import com.nuvio.tv.data.local.CalendarRetry
import com.nuvio.tv.data.local.CalendarSnapshot
import com.nuvio.tv.data.remote.supabase.CalendarRemoteSeries
import com.nuvio.tv.domain.model.CalendarSeries
import com.nuvio.tv.domain.model.EpisodeScheduleResult
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

internal const val CALENDAR_PULL_OVERLAP_SECONDS = 120L

internal fun CalendarSnapshot.withResults(
    results: List<Pair<CalendarTarget, EpisodeScheduleResult>>,
    nowMs: Long
): CalendarSnapshot {
    if (results.isEmpty()) return this
    val byId = series.associateByTo(LinkedHashMap()) { it.contentId }
    val nextPending = LinkedHashSet(pending)
    val nextRetries = HashMap(retries)
    // Movie digital releases stay on this device: the synced calendar table holds series schedules.
    for ((target, result) in results) {
        val id = target.contentId
        when (result) {
            is EpisodeScheduleResult.Found -> {
                val schedule = result.schedule
                val episodes = trimCalendarEpisodes(schedule.episodes, nowMs)
                byId[id] = CalendarSeries(
                    contentId = id,
                    contentType = target.contentType,
                    name = schedule.name ?: target.name,
                    poster = schedule.poster ?: target.poster,
                    background = schedule.background ?: target.background,
                    logo = schedule.logo ?: target.logo,
                    episodes = episodes,
                    fetchedAt = nowMs,
                    nextRefreshAt = nextCalendarRefreshAt(
                        episodes,
                        nowMs,
                        hasOlderEpisodes = episodes.isEmpty() &&
                            schedule.episodes.any { parseEpisodeReleaseInstant(it.released) != null }
                    )
                )
                if (!target.isMovie) nextPending += id
                nextRetries -= id
            }
            EpisodeScheduleResult.Missing -> {
                val existing = byId[id]
                byId[id] = CalendarSeries(
                    contentId = id,
                    contentType = target.contentType,
                    name = existing?.name ?: target.name,
                    poster = existing?.poster ?: target.poster,
                    background = existing?.background ?: target.background,
                    logo = existing?.logo ?: target.logo,
                    episodes = existing?.episodes?.let { trimCalendarEpisodes(it, nowMs) }.orEmpty(),
                    fetchedAt = nowMs,
                    nextRefreshAt = nowMs + CALENDAR_MISSING_RECHECK_MS
                )
                if (!target.isMovie) nextPending += id
                nextRetries -= id
            }
            EpisodeScheduleResult.Failed -> {
                val failures = (nextRetries[id]?.failures ?: 0) + 1
                nextRetries[id] = CalendarRetry(failures, calendarRetryAt(failures, nowMs))
            }
        }
    }
    return copy(series = byId.values.toList(), pending = nextPending, retries = nextRetries)
}

internal fun CalendarSnapshot.withRemote(rows: List<CalendarRemoteSeries>): CalendarSnapshot {
    if (rows.isEmpty()) return this
    val byId = series.associateByTo(LinkedHashMap()) { it.contentId }
    val superseded = HashSet<String>()
    for (row in rows) {
        val local = byId[row.contentId]
        if (local == null || row.fetchedAt > local.fetchedAt) {
            byId[row.contentId] = row.toCalendarSeries()
            superseded += row.contentId
        }
    }
    val newestCursor = (rows.map { it.updatedAt } + listOfNotNull(cursor))
        .maxByOrNull { parseCalendarCursor(it) ?: Instant.MIN }
    return copy(
        series = byId.values.toList(),
        cursor = newestCursor,
        pending = pending.filterTo(LinkedHashSet()) { it !in superseded }
    )
}

internal fun CalendarSnapshot.pruned(trackedIds: Set<String>, nowMs: Long): CalendarSnapshot {
    val kept = series.filter { it.contentId in trackedIds || !isCalendarStale(it, nowMs) }
    if (kept.size == series.size && retries.keys.all { it in trackedIds }) return this
    val keptIds = kept.mapTo(HashSet()) { it.contentId }
    return copy(
        series = kept,
        pending = pending.filterTo(LinkedHashSet()) { it in keptIds },
        retries = retries.filterKeys { it in trackedIds }
    )
}

internal fun calendarPullSince(cursor: String?): String? {
    val instant = cursor?.let(::parseCalendarCursor) ?: return null
    return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(
        instant.minusSeconds(CALENDAR_PULL_OVERLAP_SECONDS).atOffset(ZoneOffset.UTC)
    )
}

private fun parseCalendarCursor(value: String): Instant? =
    runCatching { OffsetDateTime.parse(value).toInstant() }.getOrNull()
        ?: runCatching { Instant.parse(value) }.getOrNull()
