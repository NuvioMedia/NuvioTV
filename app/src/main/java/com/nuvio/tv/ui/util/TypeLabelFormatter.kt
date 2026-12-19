package com.nuvio.tv.ui.util

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.nuvio.tv.R

fun formatAddonTypeLabel(value: String): String {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return ""
    return trimmed.replaceFirstChar { ch ->
        if (ch.isLowerCase()) ch.titlecase() else ch.toString()
    }
}

fun localizedContentType(context: Context, contentType: String?): String = when (contentType?.lowercase()?.trim()) {
    "movie" -> context.getString(R.string.type_movie)
    "series" -> context.getString(R.string.type_series)
    "tv" -> context.getString(R.string.type_tv)
    "anime" -> context.getString(R.string.type_anime)
    "channel" -> context.getString(R.string.type_channel)
    "radio" -> context.getString(R.string.type_radio)
    "music" -> context.getString(R.string.type_music)
    "podcast", "podcasts" -> context.getString(R.string.type_podcasts)
    "other" -> context.getString(R.string.type_other)
    "unknown" -> context.getString(R.string.type_unknown)
    else -> contentType?.let { formatAddonTypeLabel(it) } ?: ""
}

@Composable
fun localizedContentType(contentType: String?): String {
    val context = LocalContext.current
    return localizedContentType(context, contentType)
}
