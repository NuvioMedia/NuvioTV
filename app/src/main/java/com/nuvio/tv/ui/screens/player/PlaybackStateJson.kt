package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.core.server.PlaybackStateSnapshot

/**
 * JSON for the LAN playback-state server, assembled from the player's own
 * state: uiState selection fields + engine-aware media info (same sources the
 * player HUD badges use).
 */
internal fun PlayerRuntimeController.playbackStateJson(): String {
    val state = _uiState.value
    val mediaInfo = playerMediaInfo()
    val selectedAudio = state.audioTracks.firstOrNull { it.isSelected }
    val selectedSubtitle = state.subtitleTracks.firstOrNull { it.isSelected }
    val addonSubtitle = if (selectedSubtitle == null) state.selectedAddonSubtitle else null
    val subtitleSource = when {
        selectedSubtitle != null &&
            selectedSubtitle.trackId?.contains(PlayerRuntimeController.ADDON_SUBTITLE_TRACK_ID_PREFIX) == true -> "addon"
        selectedSubtitle != null -> "container"
        addonSubtitle != null -> "addon"
        else -> null
    }
    return PlaybackStateSnapshot.buildJson(
        playing = state.isPlaying,
        buffering = state.isBuffering,
        engine = if (isUsingMpvEngine()) "mpv" else "exo",
        title = state.title.takeIf { it.isNotBlank() } ?: state.contentName,
        contentName = state.contentName,
        year = state.releaseYear,
        contentType = state.contentType,
        season = state.currentSeason,
        episode = state.currentEpisode,
        episodeTitle = state.currentEpisodeTitle,
        filename = currentFilename,
        streamName = state.currentStreamName,
        audioCodecLabel = selectedAudio?.codec ?: mediaInfo.audioCodec,
        audioProfiles = mediaInfo.audioProfiles,
        audioLanguage = selectedAudio?.language,
        audioChannelCount = selectedAudio?.channelCount ?: mediaInfo.audioChannels,
        subtitleLanguage = selectedSubtitle?.language ?: addonSubtitle?.lang,
        subtitleName = selectedSubtitle?.name ?: addonSubtitle?.label ?: addonSubtitle?.id,
        subtitleSource = subtitleSource,
        nowMs = System.currentTimeMillis()
    )
}
