package com.nuvio.tv.ui.screens.settings

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

internal fun formatMembershipDate(rawDate: String?, locale: Locale = Locale.getDefault()): String? {
    val value = rawDate?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val format = if ('T' in value) DateTimeFormatter.ISO_DATE_TIME else DateTimeFormatter.ISO_LOCAL_DATE
    return try {
        LocalDate.parse(value, format).format(DateTimeFormatter.ofPattern("MMM d, uuuu", locale))
    } catch (_: DateTimeParseException) {
        null
    }
}
