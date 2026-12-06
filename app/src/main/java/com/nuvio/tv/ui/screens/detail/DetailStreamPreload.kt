package com.nuvio.tv.ui.screens.detail

import com.nuvio.tv.core.streams.StreamSourcePreloader

/**
 * The movie or episode the hero Play/Resume button opens, resolved the same way as the button,
 * so a background search warms the session the stream screen observes.
 */
internal fun MetaDetailsUiState.streamPreloadMedia(): StreamSourcePreloader.Media? {
    val meta = meta ?: return null
    val video = resolveHeroPlaybackVideo(meta, nextToWatch, episodesForSeason)
    if (video != null) {
        return StreamSourcePreloader.Media(meta.apiType, video.id, video.season, video.episode)
    }
    return if (meta.apiType.equals("movie", ignoreCase = true)) {
        StreamSourcePreloader.Media(meta.apiType, meta.id, null, null)
    } else {
        null
    }
}
