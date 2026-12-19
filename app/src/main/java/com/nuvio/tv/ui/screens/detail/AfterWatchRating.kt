package com.nuvio.tv.ui.screens.detail

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.SavedStateHandle
import com.nuvio.tv.R
import com.nuvio.tv.core.tracking.TrackingMediaReference
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.Video

/**
 * What the player finished before returning to the details page, for the page to offer a rating.
 *
 * [videoId] is the video that was played: an episode of a series, or the movie itself. It is kept
 * apart from the season and episode the page focuses on return, which after a finished episode
 * already point at the next one.
 */
data class AfterWatchRatingPrompt(val videoId: String?)

internal const val AFTER_WATCH_RATING_KEY = "afterWatchRating"
private const val AFTER_WATCH_RATING_VIDEO_KEY = "afterWatchRatingVideoId"

/** Asks the details page held by this entry to offer a rating for what was just watched. */
internal fun SavedStateHandle.requestAfterWatchRating(videoId: String?) {
    this[AFTER_WATCH_RATING_VIDEO_KEY] = videoId
    this[AFTER_WATCH_RATING_KEY] = true
}

internal fun SavedStateHandle.afterWatchRatingPrompt(): AfterWatchRatingPrompt =
    AfterWatchRatingPrompt(get(AFTER_WATCH_RATING_VIDEO_KEY))

internal fun SavedStateHandle.consumeAfterWatchRating() {
    this[AFTER_WATCH_RATING_KEY] = false
}

/** The title or episode a prompt offers for rating, and the episode it names, if any. */
internal data class AfterWatchRatingTarget(val media: TrackingMediaReference, val episode: Video?)

/**
 * What the prompt offers for rating: the episode that was played, or the title for a movie.
 *
 * Null for a series whose played video is not one of its listed episodes, so the page asks nothing
 * rather than offering the whole show in its place.
 */
internal fun Meta.afterWatchRatingTarget(prompt: AfterWatchRatingPrompt): AfterWatchRatingTarget? {
    val episode = prompt.videoId?.let { id -> videos.firstOrNull { it.id == id && it.episode != null } }
    return when {
        episode != null -> AfterWatchRatingTarget(ratingReference(episode), episode)
        type == ContentType.SERIES -> null
        else -> AfterWatchRatingTarget(ratingReference(), episode = null)
    }
}

/** "S1 E2 · Title" under the show's name in the rating dialog. */
@Composable
internal fun afterWatchEpisodeLabel(episode: Video): String? {
    val season = episode.season ?: return null
    val number = episode.episode ?: return null
    val code = stringResource(R.string.season_episode_format, season, number)
    val title = episode.title.takeIf(String::isNotBlank) ?: return code
    return stringResource(R.string.rating_episode_subtitle, code, title)
}
