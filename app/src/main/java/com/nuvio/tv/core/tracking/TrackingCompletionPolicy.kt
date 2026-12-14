package com.nuvio.tv.core.tracking

/** The bounds scrobble APIs accept for `min_progress`. */
internal const val TRACKING_MIN_PROGRESS_MIN_PERCENT = 50
internal const val TRACKING_MIN_PROGRESS_MAX_PERCENT = 100

/**
 * Where a playback counts as finished for a provider, in percent.
 *
 * A content-end marker (for example IntroDB's credits point) takes priority whenever the provider
 * can use it, because that is where the content really ends. Otherwise the user's threshold decides,
 * never below the provider's minimum. A marker below that minimum is ignored in favour of the user
 * threshold.
 */
internal fun resolvedCompletionPercent(
    userThresholdPercent: Double,
    contentEndPercent: Double?,
    minimumPercent: Double = TRACKING_COMPLETION_BAR_PERCENT,
): Double {
    val userThreshold = userThresholdPercent
        .takeIf { value -> value.isFinite() }
        ?.coerceAtLeast(minimumPercent)
        ?: minimumPercent
    val marker = contentEndPercent?.takeIf { value -> value.isFinite() } ?: return userThreshold
    if (marker < minimumPercent) return userThreshold
    return marker
}

/**
 * A completion threshold as the whole-number `min_progress` a scrobble endpoint reads, floored and
 * clamped to the range it accepts. Both the request and the client's own completion comparison use
 * this number so the server and the app cannot disagree over a fraction of a percent.
 */
internal fun minProgressPercent(
    completionThresholdPercent: Double,
    minimumPercent: Int = TRACKING_MIN_PROGRESS_MIN_PERCENT,
    fallbackPercent: Int = minimumPercent,
): Int = completionThresholdPercent
    .takeIf { value -> value.isFinite() }
    ?.toInt()
    ?.coerceIn(minimumPercent, TRACKING_MIN_PROGRESS_MAX_PERCENT)
    ?: fallbackPercent

/** Where a provider counts a playback as watched, as the whole-number threshold it is sent. */
internal fun completionThresholdPercent(
    userThresholdPercent: Int,
    contentEndPercent: Double?,
    minimumPercent: Double = TRACKING_MIN_PROGRESS_MIN_PERCENT.toDouble(),
    fallbackPercent: Int = minimumPercent.toInt(),
): Double = minProgressPercent(
    resolvedCompletionPercent(
        userThresholdPercent = userThresholdPercent.toDouble(),
        contentEndPercent = contentEndPercent,
        minimumPercent = minimumPercent,
    ),
    minimumPercent = minimumPercent.toInt(),
    fallbackPercent = fallbackPercent,
).toDouble()
