package com.nuvio.tv.data.mapper

import java.time.LocalDate

private val tmdbSeasonDate = Regex("""(\d{4}-\d{2}-\d{2})T00:00:00\.(\d{3})Z""")

internal fun normalizeAddonEpisodeRelease(addonId: String?, released: String?, season: Int?): String? {
    if (addonId != "tmdb-addon" || released == null || season == null) return released
    val (day, milliseconds) = tmdbSeasonDate.matchEntire(released.trim())?.destructured ?: return released
    if (milliseconds.toInt() != season) return released
    val date = runCatching { LocalDate.parse(day) }.getOrNull() ?: return released

    // The TMDB add-on adds the season number in milliseconds to a date-only air_date.
    // Keep that calendar day and let the viewer's timezone determine when it starts.
    return date.atStartOfDay().toString()
}
