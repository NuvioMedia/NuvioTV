package com.nuvio.tv.ui.util

import android.content.Context
import android.text.format.DateFormat
import com.nuvio.tv.R
import com.nuvio.tv.core.util.isEpisodeReleaseAired
import com.nuvio.tv.core.util.parseEpisodeReleaseLocalDate
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

internal fun parseEpisodeReleaseDate(raw: String?): LocalDate? {
    return parseEpisodeReleaseLocalDate(raw)
}

internal fun formatEpisodeAirDateLabel(releaseDate: LocalDate): String {
    val todayLocal = LocalDate.now(ZoneId.systemDefault())
    val locale = Locale.getDefault()
    val skeleton = if (releaseDate.year == todayLocal.year) "dMMM" else "dMMMy"
    val pattern = DateFormat.getBestDateTimePattern(locale, skeleton)
    return DateTimeFormatter.ofPattern(pattern, locale).format(releaseDate)
}

internal fun computeAirDateBadgeText(
    context: Context,
    releasedIso: String?,
    airDateLabel: String?,
    isDigitalRelease: Boolean = false
): String? {
    // A movie's digital release comes out rather than airs.
    val dateRes = if (isDigitalRelease) R.string.calendar_out_date else R.string.cw_airs_date
    if (releasedIso.isNullOrBlank()) {
        return airDateLabel?.let { context.getString(dateRes, it) }
    }
    if (isEpisodeReleaseAired(releasedIso) == true) return null

    val releaseDate = parseEpisodeReleaseDate(releasedIso) ?: return null
    val today = LocalDate.now(ZoneId.systemDefault())
    val daysUntil = ChronoUnit.DAYS.between(today, releaseDate)

    return when {
        daysUntil < 0 -> null
        daysUntil == 0L -> context.getString(if (isDigitalRelease) R.string.calendar_out_today else R.string.cw_airs_today)
        daysUntil == 1L -> context.getString(
            if (isDigitalRelease) R.string.calendar_out_tomorrow else R.string.cw_airs_tomorrow
        )
        daysUntil in 2..7 -> context.resources.getQuantityString(
            if (isDigitalRelease) R.plurals.calendar_out_in_days else R.plurals.cw_airs_in_days,
            daysUntil.toInt(),
            daysUntil.toInt()
        )
        else -> airDateLabel?.let { context.getString(dateRes, it) }
    }
}

internal fun computePremiereBadgeText(
    context: Context,
    releasedIso: String?,
    airDateLabel: String?
): String? {
    if (releasedIso.isNullOrBlank()) {
        return airDateLabel?.let { context.getString(R.string.cw_premiere_date, it) }
    }
    if (isEpisodeReleaseAired(releasedIso) == true) return context.getString(R.string.cw_premiere)

    val releaseDate = parseEpisodeReleaseDate(releasedIso) ?: return null
    val today = LocalDate.now(ZoneId.systemDefault())
    val daysUntil = ChronoUnit.DAYS.between(today, releaseDate)

    return when {
        daysUntil < 0 -> context.getString(R.string.cw_premiere)
        daysUntil == 0L -> context.getString(R.string.cw_premiere_today)
        daysUntil == 1L -> context.getString(R.string.cw_premiere_tomorrow)
        daysUntil in 2..7 -> context.resources.getQuantityString(
            R.plurals.cw_premiere_in_days,
            daysUntil.toInt(),
            daysUntil.toInt()
        )
        else -> airDateLabel?.let { context.getString(R.string.cw_premiere_date, it) }
    }
}

/**
 * Short version of [computeAirDateBadgeText] for compact card styles (wide/poster).
 * Returns "Today", "Tomorrow", "In X Days" instead of "Airs Today", etc.
 */
internal fun computeAirDateBadgeTextShort(
    context: Context,
    releasedIso: String?,
    airDateLabel: String?
): String? {
    if (releasedIso.isNullOrBlank()) {
        return airDateLabel?.let { context.getString(R.string.cw_airs_date_short, it) }
    }
    if (isEpisodeReleaseAired(releasedIso) == true) return null

    val releaseDate = parseEpisodeReleaseDate(releasedIso) ?: return null
    val today = LocalDate.now(ZoneId.systemDefault())
    val daysUntil = ChronoUnit.DAYS.between(today, releaseDate)

    return when {
        daysUntil < 0 -> null
        daysUntil == 0L -> context.getString(R.string.cw_airs_today_short)
        daysUntil == 1L -> context.getString(R.string.cw_airs_tomorrow_short)
        daysUntil in 2..7 -> context.resources.getQuantityString(
            R.plurals.cw_airs_in_days_short,
            daysUntil.toInt(),
            daysUntil.toInt()
        )
        else -> airDateLabel?.let { context.getString(R.string.cw_airs_date_short, it) }
    }
}
