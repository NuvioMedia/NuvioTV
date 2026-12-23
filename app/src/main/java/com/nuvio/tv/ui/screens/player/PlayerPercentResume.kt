package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.domain.model.WatchProgress

/**
 * Providers whose playback rows keep only a percentage of the title. The duration such a row carries
 * is the runtime the provider lists, not the length of the stream being played, so scaling the
 * percentage by it starts a shorter file past the point the user left, or past its end.
 */
private val percentOnlyResumeProviders = setOf(
    TrackingProviderId.MDBLIST.storageId,
    TrackingProviderId.SIMKL.storageId
)

/**
 * True for a resume that only says how far into the title the user got. The player starts it from the
 * beginning and seeks once the stream's own duration is known, the way it already resumes a row that
 * carries no duration.
 *
 * Trakt playback rows are known by their source. They carry no duration from Trakt, but get the runtime
 * from addon metadata or TMDB for Continue Watching, which is no more the stream's length than a
 * provider's runtime.
 */
internal fun WatchProgress.isPercentOnlyResume(): Boolean =
    position <= 0L &&
        (progressPercent ?: 0f) > 0f &&
        (trackingProviderId in percentOnlyResumeProviders || source == WatchProgress.SOURCE_TRAKT_PLAYBACK)
