package com.nuvio.tv.ui.screens.player

import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import com.nuvio.tv.domain.model.Subtitle
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncSyncedSubtitle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal fun PlayerRuntimeController.filterEpisodeStreamsByAddon(addonName: String?) {
    val allStreams = _uiState.value.episodeAllStreams
    val filteredStreams = allStreams.filterByAddon(addonName)

    _uiState.update {
        it.copy(
            episodeSelectedAddonFilter = addonName,
            episodeFilteredStreams = filteredStreams
        )
    }
}

internal fun PlayerRuntimeController.showControlsTemporarily() {
    hideSeekOverlayJob?.cancel()
    _uiState.update { it.copy(showControls = true, showSeekOverlay = false) }
    scheduleHideControls()
}

internal fun PlayerRuntimeController.showSeekOverlayTemporarily() {
    hideSeekOverlayJob?.cancel()
    _uiState.update { it.copy(showSeekOverlay = true) }
    hideSeekOverlayJob = scope.launch {
        delay(1500)
        _uiState.update { it.copy(showSeekOverlay = false) }
    }
}

internal fun PlayerRuntimeController.selectAudioTrack(trackIndex: Int) {
    logSwitchTrace(
        stage = "select-audio-track",
        message = "trackIndex=$trackIndex usingMpv=${isUsingMpvEngine()} " +
            "track=${_uiState.value.audioTracks.getOrNull(trackIndex)?.let { "${it.language}/${it.name}/${it.trackId}" } ?: "none"}"
    )
    if (isUsingMpvEngine()) {
        val wasPlaying = isPlaybackCurrentlyPlaying()
        val track = _uiState.value.audioTracks.getOrNull(trackIndex)
        val trackId = track?.trackId?.toIntOrNull()
        val changed = trackId != null && mpvView?.selectAudioTrackById(trackId) == true
        if (changed) {
            keepMpvPlayingIfNeeded(wasPlaying)
        }
        return
    }

    _exoPlayer?.let { player ->
        val tracks = player.currentTracks
        var currentAudioIndex = 0
        
        tracks.groups.forEach { trackGroup ->
            if (trackGroup.type == C.TRACK_TYPE_AUDIO) {
                for (i in 0 until trackGroup.length) {
                    if (currentAudioIndex == trackIndex) {
                        val override = TrackSelectionOverride(trackGroup.mediaTrackGroup, i)
                        player.trackSelectionParameters = player.trackSelectionParameters
                            .buildUpon()
                            .setOverrideForType(override)
                            .build()
                        if (hasRenderedFirstFrame) {
                            val pos = player.currentPosition
                            if (pos > 0) player.seekTo((pos - 1).coerceAtLeast(0))
                        }
                        return
                    }
                    currentAudioIndex++
                }
            }
        }
    }
}

internal fun PlayerRuntimeController.rememberAudioSelection(trackIndex: Int) {
    val selectedTrack = _uiState.value.audioTracks.getOrNull(trackIndex) ?: return
    logSwitchTrace(
        stage = "user-remember-audio",
        message = "trackIndex=$trackIndex lang=${selectedTrack.language} name=${selectedTrack.name} id=${selectedTrack.trackId}"
    )
    val basePreference = currentTrackPreferenceForPersistence()
    clearPendingEngineSwitchTrackPreference()
    persistedTrackPreference = null
    rememberedTrackPreference =
        basePreference
            .copy(
                audio = PlayerRuntimeController.RememberedTrackSelection(
                    language = selectedTrack.language,
                    name = selectedTrack.name,
                    trackId = selectedTrack.trackId
                )
            )
    persistTrackPreference()
}

internal fun PlayerRuntimeController.applyAddonSubtitleOverride(addonTrackId: String): Boolean {
    val player = _exoPlayer ?: return false
    player.currentTracks.groups.forEach { trackGroup ->
        if (trackGroup.type != C.TRACK_TYPE_TEXT) return@forEach
        for (i in 0 until trackGroup.length) {
            val format = trackGroup.getTrackFormat(i)
            if (format.id?.contains(addonTrackId) == true || format.id == addonTrackId) {
                val override = TrackSelectionOverride(trackGroup.mediaTrackGroup, i)
                player.trackSelectionParameters = player.trackSelectionParameters
                    .buildUpon()
                    .setOverrideForType(override)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .build()
                Log.d(
                    PlayerRuntimeController.TAG,
                    "applyAddonSubtitleOverride: found id=${format.id} at group/track $i " +
                        "mime=${format.sampleMimeType} codecs=${format.codecs} label=${format.label} lang=${format.language}"
                )
                return true
            }
        }
    }
    Log.d(PlayerRuntimeController.TAG, "applyAddonSubtitleOverride: track not found yet for id=$addonTrackId")
    return false
}

internal fun PlayerRuntimeController.applyAddonSubtitleOverrideByLanguage(
    language: String
): Boolean {
    val player = _exoPlayer ?: return false
    player.currentTracks.groups.forEach { trackGroup ->
        if (trackGroup.type != C.TRACK_TYPE_TEXT) return@forEach
        for (i in 0 until trackGroup.length) {
            val format = trackGroup.getTrackFormat(i)
            if (format.id?.contains(PlayerRuntimeController.ADDON_SUBTITLE_TRACK_ID_PREFIX) != true) {
                continue
            }
            if (!PlayerSubtitleUtils.matchesLanguageCode(format.language, language)) {
                continue
            }
            val override = TrackSelectionOverride(trackGroup.mediaTrackGroup, i)
            player.trackSelectionParameters = player.trackSelectionParameters
                .buildUpon()
                .setOverrideForType(override)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .build()
            Log.d(
                PlayerRuntimeController.TAG,
                "applyAddonSubtitleOverrideByLanguage: found id=${format.id} lang=${format.language} at group/track $i"
            )
            return true
        }
    }
    Log.d(
        PlayerRuntimeController.TAG,
        "applyAddonSubtitleOverrideByLanguage: track not found yet for language=$language"
    )
    return false
}

internal fun PlayerRuntimeController.selectSubtitleTrack(trackIndex: Int) {
    logSwitchTrace(
        stage = "select-subtitle-track",
        message = "trackIndex=$trackIndex usingMpv=${isUsingMpvEngine()} " +
            "track=${_uiState.value.subtitleTracks.getOrNull(trackIndex)?.let { "${it.language}/${it.name}/${it.trackId}/forced=${it.isForced}" } ?: "none"}"
    )
    if (isUsingMpvEngine()) {
        Log.d(PlayerRuntimeController.TAG, "Selecting INTERNAL subtitle trackIndex=$trackIndex (mpv)")
        val shouldKeepPlaying = !userPausedManually && !_uiState.value.playbackEnded
        val track = _uiState.value.subtitleTracks.getOrNull(trackIndex)
        val trackId = track?.trackId?.toIntOrNull()
        val changed = trackId != null && mpvView?.selectSubtitleTrackById(trackId) == true
        if (changed) {
            pendingAddonSubtitleLanguage = null
            pendingAddonSubtitleTrackId = null
            pendingAudioSelectionAfterSubtitleRefresh = null
            updateMpvAvailableTracks()
            keepMpvPlayingIfNeeded(shouldKeepPlaying)
        }
        return
    }

    _exoPlayer?.let { player ->
        Log.d(PlayerRuntimeController.TAG, "Selecting INTERNAL subtitle trackIndex=$trackIndex")
        stopSidecarAddonSubtitle(clearView = true)
        val tracks = player.currentTracks
        var currentSubIndex = 0
        
        tracks.groups.forEach { trackGroup ->
            if (trackGroup.type == C.TRACK_TYPE_TEXT) {
                for (i in 0 until trackGroup.length) {
                    val format = trackGroup.getTrackFormat(i)
                    if (format.id?.contains(PlayerRuntimeController.ADDON_SUBTITLE_TRACK_ID_PREFIX) == true) continue
                    if (currentSubIndex == trackIndex) {
                        val override = TrackSelectionOverride(trackGroup.mediaTrackGroup, i)
                        player.trackSelectionParameters = player.trackSelectionParameters
                            .buildUpon()
                            .setOverrideForType(override)
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                            .build()
                        _uiState.update {
                            it.copy(
                                selectedSubtitleTrackIndex = trackIndex,
                                selectedAddonSubtitle = null
                            )
                        }
                        return
                    }
                    currentSubIndex++
                }
            }
        }
    }
}

internal fun PlayerRuntimeController.rememberInternalSubtitleSelection(trackIndex: Int) {
    val selectedTrack = _uiState.value.subtitleTracks.getOrNull(trackIndex) ?: return
    logSwitchTrace(
        stage = "user-remember-subtitle-internal",
        message = "trackIndex=$trackIndex lang=${selectedTrack.language} name=${selectedTrack.name} " +
            "id=${selectedTrack.trackId} forced=${selectedTrack.isForced}"
    )
    val rememberedSelection = PlayerRuntimeController.RememberedSubtitleSelection.Internal(
        track = buildRememberedInternalSubtitleSelectionForEngineSwitch(
            state = _uiState.value,
            language = selectedTrack.language,
            name = selectedTrack.name,
            trackId = selectedTrack.trackId,
            isForced = selectedTrack.isForced,
            selectedUiTrackOverride = selectedTrack
        )
    )
    val basePreference = currentTrackPreferenceForPersistence()
    isUserExplicitSubtitleSelection = true
    clearPendingEngineSwitchTrackPreference()
    persistedTrackPreference = null
    subtitleDisabledByPersistedPreference = false
    subtitleAddonRestoredByPersistedPreference = false
    pendingRestoredAddonSubtitle = null
    explicitSubtitleSelectionForEngineSwitch =
        PlayerRuntimeController.ExplicitSubtitleSelectionForEngineSwitch(
            streamUrl = currentStreamUrl,
            selection = rememberedSelection
        )
    effectiveSubtitleSelectionForEngineSwitch =
        PlayerRuntimeController.ExplicitSubtitleSelectionForEngineSwitch(
            streamUrl = currentStreamUrl,
            selection = rememberedSelection
        )
    rememberedTrackPreference =
        basePreference
            .copy(subtitle = rememberedSelection)
    persistTrackPreference()
}

internal fun PlayerRuntimeController.disableSubtitles() {
    resetSubtitleAutoSyncState()
    logSwitchTrace(
        stage = "disable-subtitles",
        message = "usingMpv=${isUsingMpvEngine()} selectedSubtitleIndex=${_uiState.value.selectedSubtitleTrackIndex}"
    )
    if (isUsingMpvEngine()) {
        if (mpvView?.disableSubtitles() == true) {
            pendingAddonSubtitleLanguage = null
            pendingAddonSubtitleTrackId = null
            pendingAudioSelectionAfterSubtitleRefresh = null
            _uiState.update {
                it.copy(
                    selectedAddonSubtitle = null,
                    selectedSubtitleTrackIndex = -1
                )
            }
            updateMpvAvailableTracks()
        }
        return
    }
    stopSidecarAddonSubtitle(clearView = true)
    _exoPlayer?.let { player ->
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
    }
    _uiState.update {
        it.copy(
            selectedAddonSubtitle = null,
            selectedSubtitleTrackIndex = -1
        )
    }
}

internal enum class SubtitleTimingRefreshAction {
    NONE,
    REPAINT_SIDECAR,
    INVALIDATE_LIBASS_OVERLAY,
    BOUNCE_MEDIA3_TEXT_TRACKS,
}

internal fun resolveSubtitleTimingRefreshAction(
    isMpvEngine: Boolean,
    hasSelectedSubtitle: Boolean,
    isSidecarAddonActive: Boolean,
    isExternalLibassActive: Boolean,
): SubtitleTimingRefreshAction = when {
    isMpvEngine || !hasSelectedSubtitle -> SubtitleTimingRefreshAction.NONE
    isSidecarAddonActive -> SubtitleTimingRefreshAction.REPAINT_SIDECAR
    isExternalLibassActive -> SubtitleTimingRefreshAction.INVALIDATE_LIBASS_OVERLAY
    else -> SubtitleTimingRefreshAction.BOUNCE_MEDIA3_TEXT_TRACKS
}

internal fun PlayerRuntimeController.refreshActiveSubtitleTrackAfterTimingChange() {
    // MPV applies delay via setSubtitleDelayMs; live Exo delay is applied by
    // SubtitleOffsetRenderer (or AssHandler.subtitleDelayUs for external libass tracks).
    // The TEXT bounce below only exists to flush Media3 cues already on screen under the
    // previous offset. It must re-apply the active override after re-enabling TEXT -
    // otherwise the track stays selected in UI but ExoPlayer has no TEXT override and
    // subtitles disappear (issue #2710).
    val player = _exoPlayer ?: return
    val state = _uiState.value
    when (
        resolveSubtitleTimingRefreshAction(
            isMpvEngine = isUsingMpvEngine(),
            hasSelectedSubtitle = state.selectedAddonSubtitle != null || state.selectedSubtitleTrackIndex >= 0,
            isSidecarAddonActive = isSidecarAddonSubtitleActive(),
            isExternalLibassActive = isLibassExternalAddonSubtitleActive(),
        )
    ) {
        SubtitleTimingRefreshAction.NONE -> return
        SubtitleTimingRefreshAction.REPAINT_SIDECAR -> {
            // Sidecar path applies delay via position offset in the render loop — force a fresh paint.
            lastSidecarCueSignature = null
            renderSidecarCuesAtCurrentPosition()
            return
        }
        SubtitleTimingRefreshAction.INVALIDATE_LIBASS_OVERLAY -> {
            // External libass tracks apply delay via AssHandler.subtitleDelayUs; bouncing Media3
            // TEXT tracks would re-enable a previously selected embedded subtitle alongside libass.
            invalidateLibassOverlay()
            return
        }
        SubtitleTimingRefreshAction.BOUNCE_MEDIA3_TEXT_TRACKS -> Unit
    }

    // Force a renderer reset so stale cues from the old delay do not linger on screen.
    player.trackSelectionParameters = player.trackSelectionParameters
        .buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        .build()

    subtitleTimingRefreshJob?.cancel()
    subtitleTimingRefreshJob = scope.launch {
        delay(90)
        if (_exoPlayer !== player) return@launch
        val latestState = _uiState.value
        val latestAddon = latestState.selectedAddonSubtitle
        val latestInternalIndex = latestState.selectedSubtitleTrackIndex
        if (latestAddon == null && latestInternalIndex < 0) {
            return@launch
        }
        if (isSidecarAddonSubtitleActive() || isLibassExternalAddonSubtitleActive()) {
            return@launch
        }

        // Re-enable TEXT, then restore the same selection override that was active
        // before the bounce. setTrackTypeDisabled(false) alone is not enough when
        // the previous selection was applied via TrackSelectionOverride.
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .build()

        if (latestAddon != null) {
            val trackId = buildAddonSubtitleTrackId(latestAddon)
            val restored = applyAddonSubtitleOverride(trackId) ||
                applyAddonSubtitleOverrideByLanguage(
                    PlayerSubtitleUtils.normalizeLanguageCode(latestAddon.lang)
                )
            if (!restored) {
                Log.w(
                    PlayerRuntimeController.TAG,
                    "refreshActiveSubtitleTrackAfterTimingChange: failed to restore addon " +
                        "subtitle id=${latestAddon.id} lang=${latestAddon.lang}"
                )
            }
        } else {
            selectSubtitleTrack(latestInternalIndex)
        }
    }
}

internal fun PlayerRuntimeController.rememberSubtitleDisabled() {
    logSwitchTrace(
        stage = "user-remember-subtitle-disabled",
        message = "selectedSubtitleIndex=${_uiState.value.selectedSubtitleTrackIndex} addonSelected=${_uiState.value.selectedAddonSubtitle != null}"
    )
    val basePreference = currentTrackPreferenceForPersistence()
    isUserExplicitSubtitleSelection = true
    clearPendingEngineSwitchTrackPreference()
    persistedTrackPreference = null
    subtitleDisabledByPersistedPreference = false
    subtitleAddonRestoredByPersistedPreference = false
    pendingRestoredAddonSubtitle = null
    explicitSubtitleSelectionForEngineSwitch =
        PlayerRuntimeController.ExplicitSubtitleSelectionForEngineSwitch(
            streamUrl = currentStreamUrl,
            selection = PlayerRuntimeController.RememberedSubtitleSelection.Disabled
        )
    effectiveSubtitleSelectionForEngineSwitch =
        PlayerRuntimeController.ExplicitSubtitleSelectionForEngineSwitch(
            streamUrl = currentStreamUrl,
            selection = PlayerRuntimeController.RememberedSubtitleSelection.Disabled
        )
    rememberedTrackPreference =
        basePreference
            .copy(subtitle = PlayerRuntimeController.RememberedSubtitleSelection.Disabled)
    persistTrackPreference()
}

internal fun PlayerRuntimeController.buildAddonSubtitleTrackId(subtitle: Subtitle): String {
    val urlHashSuffix = subtitle.url.hashCode().toUInt().toString(16)
    return "${PlayerRuntimeController.ADDON_SUBTITLE_TRACK_ID_PREFIX}${subtitle.id}:$urlHashSuffix"
}

internal fun PlayerRuntimeController.isMpvAddonSubtitleTrackActive(
    subtitle: Subtitle
): Boolean {
    if (!isUsingMpvEngine()) return false

    val targetTrackId = buildAddonSubtitleTrackId(subtitle)
    return mpvView?.readTrackSnapshot()?.subtitleTracks?.any { track ->
        if (!track.isExternal || !track.isSelected) return@any false
        val normalizedTrackName = track.name.trim()
        normalizedTrackName.equals(targetTrackId, ignoreCase = true) ||
            normalizedTrackName.contains(targetTrackId, ignoreCase = true) ||
            targetTrackId.contains(normalizedTrackName, ignoreCase = true)
    } == true
}

internal fun PlayerRuntimeController.addonSubtitleKey(subtitle: Subtitle): String {
    return "${subtitle.id}|${subtitle.url}"
}

/** Routes for [SubtitleRoutingDataSourceFactory], keyed by configuration URI. When subtitles share a URI, the first route is used. */
internal fun PlayerRuntimeController.subtitleRoutes(subtitles: List<Subtitle>): Map<String, SubtitleRoute> =
    buildMap {
        subtitles.forEach { subtitle ->
            val key = toSubtitleConfiguration(subtitle).uri.toString()
            if (key !in this) put(key, SubtitleRoute(subtitle.url, subtitle.headers))
        }
    }

internal fun PlayerRuntimeController.toSubtitleConfiguration(subtitle: Subtitle): MediaItem.SubtitleConfiguration {
    val normalizedLang = PlayerSubtitleUtils.normalizeLanguageCode(subtitle.lang)
    val subtitleMimeType = PlayerSubtitleUtils.mimeTypeFromUrl(subtitle.url)
    val addonTrackId = buildAddonSubtitleTrackId(subtitle)
    
    val baseUri = android.net.Uri.parse(subtitle.url)
    val subtitleUri = baseUri.buildUpon()
        .appendQueryParameter("nuvio_type", "subtitle")
        .build()

    return MediaItem.SubtitleConfiguration.Builder(subtitleUri)
        .setId(addonTrackId)
        .setLanguage(normalizedLang)
        .setMimeType(subtitleMimeType)
        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
        .build()
}

internal fun PlayerRuntimeController.selectAddonSubtitle(subtitle: Subtitle, forceReload: Boolean = false) {
    logSwitchTrace(
        stage = "select-addon-subtitle",
        message = "usingMpv=${isUsingMpvEngine()} addonId=${subtitle.id} addonLang=${subtitle.lang} addonName=${subtitle.addonName}"
    )
    if (isUsingMpvEngine()) {
        val currentlySelected = _uiState.value.selectedAddonSubtitle
        if (
            !forceReload &&
            currentlySelected?.id == subtitle.id &&
            currentlySelected.url == subtitle.url &&
            isMpvAddonSubtitleTrackActive(subtitle)
        ) {
            return
        }
        Log.d(PlayerRuntimeController.TAG, "Selecting ADDON subtitle lang=${subtitle.lang} id=${subtitle.id} (mpv)")
        val wasPlaying = isPlaybackCurrentlyPlaying()
        val normalizedLang = PlayerSubtitleUtils.normalizeLanguageCode(subtitle.lang)
        val trackTitle = buildAddonSubtitleTrackId(subtitle)
        AutoSyncSyncedSubtitle.clear() // AutoSync hook
        mpvAddonSubtitleSelectionJob = scope.launch {
            val localPath = if (com.nuvio.tv.core.usenet.UsenetSidecar.isSubtitleUrl(subtitle.url)) subtitle.url else try {
                val decodedBody = downloadSubtitleBody(subtitle.url, subtitle.lang, subtitle.headers)
                val sanitized = SubtitleMojibakeSanitizer.sanitize(decodedBody).toString()
                val cacheDir = java.io.File(context.cacheDir, "subtitles").also { it.mkdirs() }
                val ext = if (subtitle.url.contains(".vtt", ignoreCase = true)) "vtt" else "srt"
                val file = java.io.File(cacheDir, "mpv_${subtitle.id.hashCode()}.$ext")
                file.writeText(sanitized, Charsets.UTF_8)
                file.absolutePath
            } catch (e: com.nuvio.tv.core.player.SubtitleArchiveException) {
                // mpv cannot open the archive either, so falling back to the URL would only fail again.
                Log.w(PlayerRuntimeController.TAG, "Subtitle archive unusable for MPV: ${e.message}")
                return@launch
            } catch (e: Exception) {
                Log.w(PlayerRuntimeController.TAG, "Failed to cache normalized subtitle for MPV, falling back to URL", e)
                subtitle.url
            }

            val added = mpvView?.addAndSelectExternalSubtitle(
                url = localPath,
                title = trackTitle,
                language = normalizedLang
            ) == true
            if (!added) return@launch

            pendingAddonSubtitleLanguage = null
            pendingAddonSubtitleTrackId = null
            pendingAudioSelectionAfterSubtitleRefresh = null
            _uiState.update {
                it.copy(
                    selectedAddonSubtitle = subtitle,
                    selectedSubtitleTrackIndex = -1
                )
            }
            updateMpvAvailableTracks()
            keepMpvPlayingIfNeeded(wasPlaying)
        }
        return
    }

    _exoPlayer?.let { player ->
        val currentlySelected = _uiState.value.selectedAddonSubtitle
        if (currentlySelected?.id == subtitle.id && currentlySelected.url == subtitle.url) {
            // Re-assert sidecar paint if the same track is already selected via hot path.
            if (isSidecarAddonSubtitleActive()) {
                lastSidecarCueSignature = null
                renderSidecarCuesAtCurrentPosition()
            } else if (
                isLibassExternalAddonSubtitleActive() &&
                player.getAssHandlerCompat()?.hasExternalTrack() != true &&
                libassAddonSubtitleJob?.isActive != true
            ) {
                // Retry an external libass ASS download that failed earlier.
                startLibassAddonSubtitle(subtitle)
            }
            return@let
        }
        resetSubtitleAutoSyncState()
        val normalizedLang = PlayerSubtitleUtils.normalizeLanguageCode(subtitle.lang)
        val inferredMime = PlayerSubtitleUtils.mimeTypeFromUrl(subtitle.url)
        Log.d(
            PlayerRuntimeController.TAG,
            "Selecting ADDON subtitle addon=${subtitle.addonName} lang=${subtitle.lang} normalizedLang=$normalizedLang " +
                "id=${subtitle.id} inferredMime=$inferredMime " +
                "url=${subtitle.url}"
        )

        // Prefer sidecar hot-attach so progressive/VOD buffer is not wiped (fast-startup path)
        // and subtitles pass through SubtitleCharsetDetector, SubtitleMojibakeSanitizer, and RTL formatting.
        // ASS/SSA with libass intentionally fall through to media reload (full Ass pipeline).
        if (canAttachAddonSubtitleViaSidecar(subtitle)) {
            Log.d(
                PlayerRuntimeController.TAG,
                "Selecting ADDON subtitle via sidecar (buffer preserved) addon=${subtitle.addonName} " +
                    "id=${subtitle.id} mime=$inferredMime"
            )
            disableSubtitles()
            pendingAddonSubtitleLanguage = null
            pendingAddonSubtitleTrackId = null
            pendingAudioSelectionAfterSubtitleRefresh = null
            _uiState.update {
                it.copy(
                    selectedAddonSubtitle = subtitle,
                    selectedSubtitleTrackIndex = -1
                )
            }
            startSidecarAddonSubtitle(subtitle)
            return@let
        }

        val addonTrackId = buildAddonSubtitleTrackId(subtitle)
        val preAttachedByStartup = attachedAddonSubtitleKeys.contains(addonSubtitleKey(subtitle))
        val appliedWithoutReload = applyAddonSubtitleOverride(addonTrackId) ||
            (preAttachedByStartup && applyAddonSubtitleOverrideByLanguage(normalizedLang))

        if (appliedWithoutReload) {
            Log.d(
                PlayerRuntimeController.TAG,
                "Switching ADDON subtitle without media reload addon=${subtitle.addonName} id=${subtitle.id} " +
                    "trackId=$addonTrackId"
            )
            stopSidecarAddonSubtitle(clearView = true)
            pendingAddonSubtitleLanguage = null
            pendingAddonSubtitleTrackId = null
            pendingAudioSelectionAfterSubtitleRefresh = null

            _uiState.update {
                it.copy(
                    selectedAddonSubtitle = subtitle,
                    selectedSubtitleTrackIndex = -1
                )
            }
            return@let
        }

        if (canAttachAddonSubtitleViaLibass(subtitle)) {
            Log.d(
                PlayerRuntimeController.TAG,
                "Selecting ASS/SSA addon via libass external track (buffer preserved) " +
                    "addon=${subtitle.addonName} id=${subtitle.id}"
            )
            disableSubtitles()
            pendingAddonSubtitleLanguage = null
            pendingAddonSubtitleTrackId = null
            pendingAudioSelectionAfterSubtitleRefresh = null
            _uiState.update {
                it.copy(
                    selectedAddonSubtitle = subtitle,
                    selectedSubtitleTrackIndex = -1
                )
            }
            startLibassAddonSubtitle(subtitle)
            return@let
        }

        if (inferredMime == androidx.media3.common.MimeTypes.TEXT_SSA &&
            (requestedUseLibassByUser || activePlayerUsesLibass)
        ) {
            Log.d(
                PlayerRuntimeController.TAG,
                "Selecting ASS/SSA addon via media reload (libass path preserved) " +
                    "addon=${subtitle.addonName} id=${subtitle.id} " +
                    "requestedLibass=$requestedUseLibassByUser activeLibass=$activePlayerUsesLibass"
            )
        }

        attachAddonSubtitleViaMediaReload(subtitle)
    }
}

/**
 * Legacy path: re-prepare media with sidecar [MediaItem.SubtitleConfiguration] tracks.
 * Wipes ExoPlayer's in-memory buffer — used only when the hot sidecar path cannot handle the format.
 */
internal fun PlayerRuntimeController.attachAddonSubtitleViaMediaReload(subtitle: Subtitle) {
    val player = _exoPlayer ?: return
    stopSidecarAddonSubtitle(clearView = true)
    val normalizedLang = PlayerSubtitleUtils.normalizeLanguageCode(subtitle.lang)
    val addonTrackId = buildAddonSubtitleTrackId(subtitle)
    pendingAddonSubtitleLanguage = normalizedLang
    pendingAddonSubtitleTrackId = addonTrackId
    pendingAudioSelectionAfterSubtitleRefresh =
        captureCurrentAudioSelectionForSubtitleRefresh(player)
    val subtitleConfigurations = (_uiState.value.addonSubtitles + subtitle)
        .distinctBy { "${it.id}|${it.url}" }
        .map(::toSubtitleConfiguration)
    Log.d(
        PlayerRuntimeController.TAG,
        "Selecting ADDON subtitle with media refresh addon=${subtitle.addonName} id=${subtitle.id} " +
            "attachedConfigs=${subtitleConfigurations.size}"
    )
    attachedAddonSubtitleKeys = (_uiState.value.addonSubtitles + subtitle)
        .distinctBy { addonSubtitleKey(it) }
        .map(::addonSubtitleKey)
        .toSet()

    val currentPosition = player.currentPosition
    val playWhenReady = player.playWhenReady

    player.setMediaSource(
        mediaSourceFactory.createMediaSource(
            context = context,
            url = currentStreamUrl,
            headers = currentHeaders,
            subtitleConfigurations = subtitleConfigurations,
            subtitleRoutes = subtitleRoutes(_uiState.value.addonSubtitles + subtitle),
            filename = currentFilename,
            responseHeaders = currentStreamResponseHeaders,
            mimeTypeOverride = currentStreamMimeType,
            audioDelayUsProvider = audioDelayUs::get,
            cacheKey = currentStreamCacheKey,
            bluray = currentStreamBluray,
            clearKeys = currentClearKeys
        ),
        currentPosition
    )
    player.prepare()
    player.playWhenReady = playWhenReady

    player.trackSelectionParameters = player.trackSelectionParameters
        .buildUpon()
        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
        .setPreferredTextLanguage(normalizedLang)
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
        .build()

    _uiState.update {
        it.copy(
            selectedAddonSubtitle = subtitle,
            selectedSubtitleTrackIndex = -1
        )
    }
}


internal fun PlayerRuntimeController.rememberAddonSubtitleSelection(subtitle: Subtitle) {
    logSwitchTrace(
        stage = "user-remember-subtitle-addon",
        message = "addonId=${subtitle.id} addonLang=${subtitle.lang} addonName=${subtitle.addonName}"
    )
    val rememberedSelection = PlayerRuntimeController.RememberedSubtitleSelection.Addon(
        id = subtitle.id,
        url = subtitle.url,
        language = PlayerSubtitleUtils.normalizeLanguageCode(subtitle.lang),
        addonName = subtitle.addonName
    )
    val basePreference = currentTrackPreferenceForPersistence()
    isUserExplicitSubtitleSelection = true
    clearPendingEngineSwitchTrackPreference()
    persistedTrackPreference = null
    subtitleDisabledByPersistedPreference = false
    subtitleAddonRestoredByPersistedPreference = false
    pendingRestoredAddonSubtitle = null
    explicitSubtitleSelectionForEngineSwitch =
        PlayerRuntimeController.ExplicitSubtitleSelectionForEngineSwitch(
            streamUrl = currentStreamUrl,
            selection = rememberedSelection
        )
    effectiveSubtitleSelectionForEngineSwitch =
        PlayerRuntimeController.ExplicitSubtitleSelectionForEngineSwitch(
            streamUrl = currentStreamUrl,
            selection = rememberedSelection
        )
    rememberedTrackPreference =
        basePreference
            .copy(subtitle = rememberedSelection)
    persistTrackPreference()
}

private fun PlayerRuntimeController.currentTrackPreferenceForPersistence(): PlayerRuntimeController.TrackPreference {
    // A restored selection is cleared from persistedTrackPreference once applied, so a later
    // save (e.g. AutoSync resetting the delay) must fall back to the loaded snapshot instead,
    // or it would overwrite the stored subtitle with nothing.
    return rememberedTrackPreference
        ?: loadedTrackPreference
        ?: persistedTrackPreference
        ?: PlayerRuntimeController.TrackPreference()
}

internal fun PlayerRuntimeController.persistTrackPreference() {
    if (isIncognito) return
    val id = contentId ?: return
    // Use the currently-effective preference (remembered OR previously persisted)
    // so that a delay-only change does not wipe a previously-saved track selection.
    // For the resume-from-CW case, rememberedTrackPreference is null for the fresh
    // session, and falling through to persistedTrackPreference preserves the user's
    // earlier audio/subtitle choices. See issue #1063.
    val pref = currentTrackPreferenceForPersistence()
    val audio = pref.audio
    val subtitle = pref.subtitle
    val persisted = com.nuvio.tv.data.local.PersistedTrackPreference(
        subtitleType = when (subtitle) {
            is PlayerRuntimeController.RememberedSubtitleSelection.Internal -> "INTERNAL"
            is PlayerRuntimeController.RememberedSubtitleSelection.Addon -> "ADDON"
            PlayerRuntimeController.RememberedSubtitleSelection.Disabled -> "DISABLED"
            null -> null
        },
        subtitleLanguage = when (subtitle) {
            is PlayerRuntimeController.RememberedSubtitleSelection.Internal -> subtitle.track.language
            is PlayerRuntimeController.RememberedSubtitleSelection.Addon -> subtitle.language
            else -> null
        },
        subtitleName = (subtitle as? PlayerRuntimeController.RememberedSubtitleSelection.Internal)?.track?.name,
        subtitleTrackId = (subtitle as? PlayerRuntimeController.RememberedSubtitleSelection.Internal)?.track?.trackId,
        subtitleIsForced = (subtitle as? PlayerRuntimeController.RememberedSubtitleSelection.Internal)?.track?.isForcedHint,
        addonSubtitleId = (subtitle as? PlayerRuntimeController.RememberedSubtitleSelection.Addon)?.id,
        addonSubtitleUrl = (subtitle as? PlayerRuntimeController.RememberedSubtitleSelection.Addon)?.url,
        addonSubtitleAddonName = (subtitle as? PlayerRuntimeController.RememberedSubtitleSelection.Addon)?.addonName,
        audioLanguage = audio?.language,
        audioName = audio?.name,
        audioTrackId = audio?.trackId
    )
    scope.launch { trackPreferenceDataStore.save(id, persisted) }
    // Subtitle delay is keyed per-videoId (not per-contentId) because a delay
    // calibrated against one episode release rarely applies to the next
    // episode. Scoping it to the exact video prevents cross-episode leakage.
    // See issue #1063 discussion.
    val vid = currentVideoId?.takeIf { it.isNotBlank() }
    if (vid != null) {
        val currentDelayMs = _uiState.value.subtitleDelayMs
        scope.launch {
            trackPreferenceDataStore.saveSubtitleDelayMs(vid, currentDelayMs.takeIf { it != 0 })
        }
    }
}

internal fun PlayerRuntimeController.captureCurrentAudioSelectionForSubtitleRefresh(
    player: Player
): PlayerRuntimeController.PendingAudioSelection? {
    val state = _uiState.value
    state.audioTracks.getOrNull(state.selectedAudioTrackIndex)?.let { selected ->
        return PlayerRuntimeController.PendingAudioSelection(
            language = selected.language,
            name = selected.name,
            streamUrl = currentStreamUrl
        )
    }

    player.currentTracks.groups.forEach { trackGroup ->
        if (trackGroup.type != C.TRACK_TYPE_AUDIO) return@forEach
        for (i in 0 until trackGroup.length) {
            if (trackGroup.isTrackSelected(i)) {
                val format = trackGroup.getTrackFormat(i)
                return PlayerRuntimeController.PendingAudioSelection(
                    language = format.language,
                    name = format.label ?: format.language,
                    streamUrl = currentStreamUrl
                )
            }
        }
    }
    return null
}
