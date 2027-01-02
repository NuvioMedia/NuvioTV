package com.nuvio.tv.data.floppy

import com.nuvio.tv.core.tracking.TRACKING_MIN_PROGRESS_MAX_PERCENT
import com.nuvio.tv.core.tracking.TRACKING_MIN_PROGRESS_MIN_PERCENT
import com.nuvio.tv.core.tracking.completionThresholdPercent
import com.nuvio.tv.core.tracking.minProgressPercent

/** Floppy's server keeps its historical 90% default when a client omits `min_progress`. */
internal const val FLOPPY_DEFAULT_WATCHED_THRESHOLD_PERCENT = 90

/** Floppy accepts `min_progress` from 50 to 100, matching its public scrobble contract. */
internal const val FLOPPY_WATCHED_THRESHOLD_MIN_PERCENT = TRACKING_MIN_PROGRESS_MIN_PERCENT
internal const val FLOPPY_WATCHED_THRESHOLD_MAX_PERCENT = TRACKING_MIN_PROGRESS_MAX_PERCENT
internal val FloppyWatchedThresholdRange: IntRange =
    FLOPPY_WATCHED_THRESHOLD_MIN_PERCENT..FLOPPY_WATCHED_THRESHOLD_MAX_PERCENT

internal fun coerceFloppyWatchedThresholdPercent(percent: Int): Int = percent.coerceIn(
    minimumValue = FLOPPY_WATCHED_THRESHOLD_MIN_PERCENT,
    maximumValue = FLOPPY_WATCHED_THRESHOLD_MAX_PERCENT,
)

/**
 * Where a playback counts as finished for Floppy, in percent.
 *
 * The credits marker wins when one is known and usable; otherwise the user's watched threshold
 * decides. The result is a whole number in Floppy's accepted 50–100 range, used both in the
 * `min_progress` query and in the client's own `completed` flag so the server and app agree.
 */
internal fun floppyCompletionThresholdPercent(
    userThresholdPercent: Int,
    contentEndPercent: Double?,
): Double = completionThresholdPercent(
    userThresholdPercent = coerceFloppyWatchedThresholdPercent(userThresholdPercent),
    contentEndPercent = contentEndPercent,
    minimumPercent = FLOPPY_WATCHED_THRESHOLD_MIN_PERCENT.toDouble(),
    fallbackPercent = FLOPPY_DEFAULT_WATCHED_THRESHOLD_PERCENT,
)

internal const val FLOPPY_MIN_PROGRESS_QUERY_KEY = "min_progress"

internal fun floppyMinProgressPercent(completionThresholdPercent: Double): Int =
    minProgressPercent(
        completionThresholdPercent = completionThresholdPercent,
        minimumPercent = FLOPPY_WATCHED_THRESHOLD_MIN_PERCENT,
        fallbackPercent = FLOPPY_DEFAULT_WATCHED_THRESHOLD_PERCENT,
    )

internal fun floppyScrobbleQuery(completionThresholdPercent: Double): Map<String, String> =
    mapOf(FLOPPY_MIN_PROGRESS_QUERY_KEY to floppyMinProgressPercent(completionThresholdPercent).toString())
