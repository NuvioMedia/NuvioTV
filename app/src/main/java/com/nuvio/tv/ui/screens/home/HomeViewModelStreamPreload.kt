package com.nuvio.tv.ui.screens.home

import com.nuvio.tv.core.streams.StreamPreloadOrigin
import com.nuvio.tv.core.streams.StreamSourcePreloader

/**
 * The movie or episode a Continue Watching card plays, or null when it cannot be played yet
 * (an upcoming episode that has not aired).
 */
internal fun ContinueWatchingItem.streamPreloadMedia(): StreamSourcePreloader.Media? = when (this) {
    is ContinueWatchingItem.InProgress -> StreamSourcePreloader.Media(
        type = progress.contentType,
        videoId = progress.videoId,
        season = progress.season,
        episode = progress.episode
    )
    is ContinueWatchingItem.NextUp -> if (!info.hasAired) null else StreamSourcePreloader.Media(
        type = info.contentType,
        videoId = info.videoId,
        season = info.season,
        episode = info.episode
    )
}

/** Called when a Continue Watching card keeps focus; searches its sources in the background. */
fun HomeViewModel.onContinueWatchingCardFocused(item: ContinueWatchingItem) {
    if (!streamSourcePreloader.isEnabled(StreamPreloadOrigin.CONTINUE_WATCHING)) return
    streamSourcePreloader.preload(StreamPreloadOrigin.CONTINUE_WATCHING, item.streamPreloadMedia())
}
