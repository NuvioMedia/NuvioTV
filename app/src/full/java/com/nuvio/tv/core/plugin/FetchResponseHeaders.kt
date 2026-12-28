package com.nuvio.tv.core.plugin

import okhttp3.Headers

private const val MAX_FETCH_HEADER_VALUE_CHARS = 8 * 1024
private const val FETCH_TRUNCATION_SUFFIX = "\n...[truncated]"

internal fun Headers.toPluginResponseHeaders(): Map<String, String> {
    // Most headers occur once. Only join values for names that actually repeat.
    val result = LinkedHashMap<String, String>(size)
    for (i in 0 until size) {
        val key = name(i).lowercase()
        val previous = result[key]
        val value = value(i)
        result[key] = when {
            previous == null -> truncateString(value, MAX_FETCH_HEADER_VALUE_CHARS)
            previous.length >= MAX_FETCH_HEADER_VALUE_CHARS -> truncateString(previous + ",", MAX_FETCH_HEADER_VALUE_CHARS)
            else -> truncateString("$previous,$value", MAX_FETCH_HEADER_VALUE_CHARS)
        }
    }
    return result
}

internal fun truncateString(value: String, maxChars: Int): String {
    if (value.length <= maxChars) return value
    val end = maxChars - FETCH_TRUNCATION_SUFFIX.length
    if (end <= 0) return FETCH_TRUNCATION_SUFFIX.take(maxChars)
    return value.substring(0, end) + FETCH_TRUNCATION_SUFFIX
}
