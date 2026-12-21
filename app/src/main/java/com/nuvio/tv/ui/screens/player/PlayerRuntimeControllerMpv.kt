package com.nuvio.tv.ui.screens.player

import android.util.Log
import androidx.media3.exoplayer.SeekParameters
import com.nuvio.tv.data.local.InternalPlayerEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.abs

private const val MPV_RESUME_SEEK_TOLERANCE_MS = 1500L

internal fun PlayerRuntimeController.attachMpvView(view: NuvioMpvSurfaceView?) {
    if (mpvView === view) return
    mpvView = view

    if (view == null) return
    if (!isUsingMpvEngine()) return
    if (currentStreamUrl.isBlank()) return
    if (!mpvMediaLoadPrepared) return
    if (mpvInitializationInProgress) return

    runCatching {
        performPendingMpvHardRestartIfNeeded(view)
        view.applyHi10pGnextSoftwareFallback(shouldUseMpvHi10pGnextSoftwareFallback())
        view.applyHardwareDecodeMode(mpvHardwareDecodeModeSetting)
        registerMpvEventRelay(view)
        view.applyClearKeys(currentClearKeys)
        val effectiveHeaders = PlayerPlaybackNetworking.resolvePlaybackHeadersForUrl(currentStreamUrl, currentHeaders)
        currentHeaders = effectiveHeaders
        mpvLastRequestedStartPositionMs = 0L
        mpvLastRequestedStartPercent = null
        view.setMedia(currentStreamUrl, effectiveHeaders)
        view.setPlaybackSpeed(_uiState.value.playbackSpeed)
        view.applyAudioAmplificationDb(_uiState.value.audioAmplificationDb)
        view.applyAudioLanguagePreferences(mpvPreferredAudioLanguages)
        view.applySubtitleLanguagePreferences(
            preferred = _uiState.value.subtitleStyle.preferredLanguage,
            secondary = _uiState.value.subtitleStyle.secondaryPreferredLanguage
        )
        view.applySubtitleStyle(_uiState.value.effectiveSubtitleStyle, _uiState.value.effectiveAssSubtitleStyle)
        view.setSubtitleDelayMs(mpvSubtitleDelayMs(_uiState.value.subtitleDelayMs))
        view.applyBluetoothAudioRoute(currentAudioOutputRoute?.isBluetooth == true)
        view.setAudioDelayMs(_uiState.value.audioDelayMs)
        view.applyAspectMode(_uiState.value.aspectMode)
        view.setPaused(isInBackground || userPausedManually)
        applyPendingMpvSeekIfNeeded(view)
        installMpvMediaSession()
        hasRenderedFirstFrame = false
        endDetectionArmed = false
        mpvEofSeenClear = false
        exoEndOverrunHandled = false
        _uiState.update {
            it.copy(
                isBuffering = true,
                isPlaying = view.isPlayingNow(),
                showLoadingOverlay = it.loadingOverlayEnabled,
                error = null
            )
        }
        cancelPauseOverlay()
        startProgressUpdates()
        startWatchProgressSaving()
        updateMpvAvailableTracks()
        scheduleHideControls()
        emitScrobbleStart()
    }.onFailure {
        val technical = it.message?.trim()?.takeIf { message -> message.isNotEmpty() }
        val explanation = context.getString(com.nuvio.tv.R.string.player_error_mpv_surface_failed)
        val detailedError = if (technical == null || technical.equals(explanation, ignoreCase = true)) {
            explanation
        } else {
            "$explanation\n\n$technical"
        }
        if (
            maybeAutoSwitchInternalPlayerOnStartupError(
                detailedError = detailedError,
                allowEngineFailover = true
            )
        ) {
            return@onFailure
        }
        if (tryNextStream(detailedError)) return@onFailure
        cancelNextEpisodeAutoPlayOnFatalError()
        _uiState.update { state ->
            state.copy(
                error = detailedError,
                showLoadingOverlay = false,
                playbackEnded = false,
                postPlayMode = null
            )
        }
    }
}

internal fun PlayerRuntimeController.initializeMpvPlayer(
    url: String,
    headers: Map<String, String>,
    allowEngineFailover: Boolean = true
) {
    mpvMediaLoadPrepared = true
    prefetchAutoSyncIndex(url, headers) // AutoSync hook
    _exoPlayer?.release()
    _exoPlayer = null
    trackSelector = null
    releaseMediaSession()
    notifyAudioSessionUpdate(false)

    val view = mpvView
    if (view == null) {
        setLoadingStatus(
            phase = "mpv_waiting_surface",
            message = context.getString(com.nuvio.tv.R.string.player_loading_building),
            showOverlay = true
        )
        _uiState.update {
            it.copy(
                isBuffering = true,
                isPlaying = false,
                showLoadingOverlay = it.loadingOverlayEnabled,
                error = null
            )
        }
        return
    }

    runCatching {
        setLoadingStatus(
            phase = "mpv_starting",
            message = context.getString(com.nuvio.tv.R.string.player_loading_starting),
            showOverlay = true
        )
        performPendingMpvHardRestartIfNeeded(view)
        view.applyHi10pGnextSoftwareFallback(shouldUseMpvHi10pGnextSoftwareFallback())
        view.applyHardwareDecodeMode(mpvHardwareDecodeModeSetting)
        registerMpvEventRelay(view)
        val initialResumePosition = resolvePendingInitialResumePosition()
            .takeIf { it > 0L }
            ?: (_uiState.value.pendingSeekPosition?.coerceAtLeast(0L) ?: 0L)
        playbackAnalyticsDiagnostics.setStartupStartPosition(initialResumePosition)
        view.applyClearKeys(currentClearKeys)
        val effectiveHeaders = PlayerPlaybackNetworking.resolvePlaybackHeadersForUrl(url, headers)
        currentHeaders = effectiveHeaders
        val initialResumePercent = pendingResumeProgress
            ?.takeIf { initialResumePosition <= 0L && it.isPercentOnlyResume() }
            ?.progressPercent
        mpvLastRequestedStartPositionMs = initialResumePosition.coerceAtLeast(0L)
        mpvLastRequestedStartPercent = initialResumePercent
        view.setMedia(url, effectiveHeaders, initialResumePosition, initialResumePercent)
        playbackAnalyticsDiagnostics.recordRawEventLine(
            "PLAYER_INIT: engine=MPV host=${url.safeMpvTraceHost()} " +
                "playbackSpeed=${_uiState.value.playbackSpeed} resumePositionMs=$initialResumePosition"
        )
        if (initialResumePosition > 0L) {
            clearPendingInitialResumePosition()
            _uiState.update { it.copy(pendingSeekPosition = null) }
            updatePlaybackTimeline(currentPosition = initialResumePosition)
        }
        view.setPlaybackSpeed(_uiState.value.playbackSpeed)
        view.applyAudioAmplificationDb(_uiState.value.audioAmplificationDb)
        view.applyAudioLanguagePreferences(mpvPreferredAudioLanguages)
        view.applySubtitleLanguagePreferences(
            preferred = _uiState.value.subtitleStyle.preferredLanguage,
            secondary = _uiState.value.subtitleStyle.secondaryPreferredLanguage
        )
        view.applySubtitleStyle(_uiState.value.effectiveSubtitleStyle, _uiState.value.effectiveAssSubtitleStyle)
        view.setSubtitleDelayMs(mpvSubtitleDelayMs(_uiState.value.subtitleDelayMs))
        view.applyBluetoothAudioRoute(currentAudioOutputRoute?.isBluetooth == true)
        view.setAudioDelayMs(_uiState.value.audioDelayMs)
        view.applyAspectMode(_uiState.value.aspectMode)
        view.setPaused(isInBackground || userPausedManually)
        applyPendingMpvSeekIfNeeded(view)
        installMpvMediaSession()

        hasRenderedFirstFrame = false
        endDetectionArmed = false
        mpvEofSeenClear = false
        exoEndOverrunHandled = false
        _uiState.update {
            it.copy(
                isBuffering = true,
                isPlaying = view.isPlayingNow(),
                showLoadingOverlay = it.loadingOverlayEnabled,
                error = null,
                audioTracks = emptyList(),
                subtitleTracks = emptyList(),
                selectedAudioTrackIndex = -1,
                selectedSubtitleTrackIndex = -1,
                chapters = emptyList(),
                showChaptersPanel = false
            )
        }
        clearChapterSkipState()
        recomputeMergedSkipIntervals()
        cancelPauseOverlay()
        startProgressUpdates()
        startWatchProgressSaving()
        updateMpvAvailableTracks()
        scheduleHideControls()
        emitScrobbleStart()
    }.onFailure { error ->
        Log.e(PlayerRuntimeController.TAG, "libmpv initialize failed: ${error.message}", error)
        val technical = error.message?.trim()?.takeIf { it.isNotEmpty() }
        val explanation = context.getString(com.nuvio.tv.R.string.player_error_mpv_playback_failed)
        val detailedError = if (technical == null || technical.equals(explanation, ignoreCase = true)) {
            explanation
        } else {
            "$explanation\n\n$technical"
        }
        if (
            maybeAutoSwitchInternalPlayerOnStartupError(
                detailedError = detailedError,
                allowEngineFailover = allowEngineFailover
            )
        ) {
            return@onFailure
        }
        if (tryNextStream(detailedError)) return@onFailure
        cancelNextEpisodeAutoPlayOnFatalError()
        _uiState.update {
            it.copy(
                error = detailedError,
                showLoadingOverlay = false,
                isBuffering = false,
                playbackEnded = false,
                postPlayMode = null
            )
        }
    }
}

internal fun PlayerRuntimeController.releaseMpvPlayer() {
    unregisterMpvEventRelay()
    runCatching { mpvView?.releasePlayer() }
}

private fun String.safeMpvTraceHost(): String {
    return runCatching {
        android.net.Uri.parse(this).host ?: substringBefore("://").takeIf { it.isNotBlank() } ?: "unknown"
    }.getOrDefault("unknown")
}

internal fun PlayerRuntimeController.pauseForLifecycle() {
    cancelStreamFallback(showError = true)
    if (streamFallbackSession != null && debridResolveJob?.isActive == true) {
        debridResolveJob?.cancel()
        debridResolveJob = null
        _uiState.update {
            it.copy(isLoadingSourceStreams = false, isLoadingEpisodeStreams = false, showLoadingOverlay = false)
        }
    }
    // Mark we're in background so onPlayerError can defer recovery to onResume.
    isInBackground = true

    // Release the session while backgrounded so Bluetooth controls cannot resume playback.
    releaseMediaSession()

    // Mark as user-paused so autoplay logic doesn't resume playback.
    userPausedManually = true
    shouldEnforceAutoplayOnFirstReady = false
    logScrobbleDiagnostic("lifecycle_pause", "userPaused=$userPausedManually")

    if (isUsingMpvEngine()) {
        mpvView?.setPaused(true)
        emitPauseScrobbleForCurrentProgress()
        // The process may be killed while backgrounded; Exo saves on its pause, MPV has to here.
        saveWatchProgress()
        stopWatchProgressSaving()
        stopProgressUpdates()
        _uiState.update { it.copy(isPlaying = false) }
        return
    }
    _exoPlayer?.let { player ->
        // Disable automatic audio focus handling so ExoPlayer can't
        // re-acquire focus and set playWhenReady=true behind our back.
        player.setAudioAttributes(player.audioAttributes, false)
        player.playWhenReady = false
        player.pause()
    }
}

/**
 * Frees the hardware decoder once the app is no longer visible, so the next foreground app gets
 * it without a forced reclaim. Uses the same release and paused rebuild on resume as a decoder
 * that was reclaimed while in the background. Opt-in per device: on devices that never reclaim
 * the decoder it only turns a screensaver or a quick app switch into a full player rebuild.
 */
internal fun PlayerRuntimeController.releaseForBackground() {
    if (!releaseDecoderOnBackground || isUsingMpvEngine() || pendingBackgroundCrashRecovery) return
    val player = _exoPlayer ?: return
    if (currentStreamUrl.isEmpty()) return
    backgroundCrashSavedPositionMs = if (_uiState.value.isLive) 0L else player.currentPosition.coerceAtLeast(0L)
    // Pausing while buffering fires no isPlaying change, so neither the pause save nor the pause
    // scrobble ran; do both while the player still reports a position.
    saveWatchProgress()
    emitPauseScrobbleForCurrentProgress()
    pendingBackgroundCrashRecovery = true
    errorRetryJob?.cancel()
    releasePlayer(flushPlaybackState = false)
}

/** True when a player ON_STOP means the app left the foreground, not an in-app navigation or exit. */
internal fun isAppBackgroundStop(
    isFinishing: Boolean,
    isChangingConfigurations: Boolean,
    hostState: androidx.lifecycle.Lifecycle.State
): Boolean = !isFinishing &&
    !isChangingConfigurations &&
    !hostState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)

internal fun PlayerRuntimeController.resumeForLifecycle() {
    isInBackground = false

    // If the codec crashed while in background, the player was released to free
    // resources. Rebuild it now with the saved position so the user comes back
    // to a clean, paused player ready to play.
    if (pendingBackgroundCrashRecovery) {
        pendingBackgroundCrashRecovery = false
        val savedPosition = backgroundCrashSavedPositionMs
        backgroundCrashSavedPositionMs = 0L
        if (savedPosition > 0L) {
            _uiState.update { it.copy(pendingSeekPosition = savedPosition) }
        }
        if (currentStreamUrl.isNotEmpty()) {
            reinitializeCurrentStream(startPaused = true)
        }
        return
    }

    if (isUsingMpvEngine()) {
        installMpvMediaSession()
        return
    }

    val player = _exoPlayer
    if (player != null) {
        // Restore automatic audio focus handling that was disabled in pauseForLifecycle().
        player.setAudioAttributes(player.audioAttributes, true)

        // Re-create the MediaSession so media controls work in the foreground.
        if (currentMediaSession == null) runCatching { installExoMediaSession(player) }
            .onFailure { it.printStackTrace() }
    }
}

/** Makes the next progress tick re-read the mpv track list. Safe to call from any thread. */
internal fun PlayerRuntimeController.markMpvTracksStale() {
    mpvTrackRefreshGate.markStale()
}

/** Makes the next progress tick re-read mpv chapters. Safe to call from any thread. */
internal fun PlayerRuntimeController.markMpvChaptersStale() {
    mpvChapterRefreshGate.markStale()
}

/**
 * Progress-tick entry point. Reading the track list costs about a dozen synchronous mpv property
 * reads per track on the main thread, so the tick only re-reads it after mpv reports a
 * track-list change. The track decisions still run on every tick, on the tracks already known:
 * some of them wait on things that are not track-list changes, such as the first frame or
 * add-on subtitles arriving one add-on at a time.
 */
internal fun PlayerRuntimeController.updateMpvTracksOnTick() {
    updateMpvHdrVideoState()
    if (mpvTrackRefreshGate.isStale) {
        updateMpvAvailableTracks()
        return
    }
    if (!isUsingMpvEngine() || mpvTrackRefreshInProgress || mpvView == null) return
    val state = _uiState.value
    markMpvTextTracksScannedIfReady(hasInternalSubtitleTracks = state.subtitleTracks.isNotEmpty())
    maybeRestorePendingAudioSelectionAfterSubtitleRefresh(state.audioTracks)
    applyPersistedTrackPreference(
        audioTracks = state.audioTracks,
        subtitleTracks = state.subtitleTracks
    )
    tryAutoSelectPreferredSubtitleFromAvailableTracks()
}

internal fun PlayerRuntimeController.updateMpvChaptersOnTick() {
    if (!isUsingMpvEngine()) return
    val view = mpvView ?: return
    if (!mpvChapterRefreshGate.isStale) return
    refreshMpvChapters(view)
}

/** mpv only reports the video transfer once it has decoded video params, so this is re-read each tick. */
private fun PlayerRuntimeController.updateMpvHdrVideoState() {
    if (!isUsingMpvEngine()) return
    val isHdrVideo = mpvView?.readVideoIsHdr() ?: return
    if (_uiState.value.isHdrVideo != isHdrVideo) {
        _uiState.update { it.copy(isHdrVideo = isHdrVideo) }
    }
}

/** A file without embedded subtitles only counts as text-scanned once the first frame is up. */
private fun PlayerRuntimeController.markMpvTextTracksScannedIfReady(hasInternalSubtitleTracks: Boolean) {
    if (hasInternalSubtitleTracks || hasRenderedFirstFrame) {
        hasScannedTextTracksOnce = true
    }
}

internal fun PlayerRuntimeController.updateMpvAvailableTracks() {
    if (!isUsingMpvEngine()) return
    if (mpvTrackRefreshInProgress) return
    val view = mpvView ?: return
    val streamUrlAtRefresh = currentStreamUrl
    mpvTrackRefreshGate.onRefreshStarted()
    mpvTrackRefreshInProgress = true
    mpvTrackRefreshJob = scope.launch {
        try {
            val snapshot = view.readTrackSnapshot()
            if (!isUsingMpvEngine() || mpvView !== view || currentStreamUrl != streamUrlAtRefresh) return@launch
            applyMpvTrackSnapshot(snapshot)
            refreshMpvChapters(view)
            tryAutoSelectPreferredSubtitleFromAvailableTracks()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            Log.w(PlayerRuntimeController.TAG, "Failed to refresh MPV track snapshot: ${error.message}")
        } finally {
            mpvTrackRefreshInProgress = false
        }
    }
}

private fun PlayerRuntimeController.applyMpvTrackSnapshot(snapshot: MpvTrackSnapshot) {
    val switchPending = pendingEngineSwitchTrackPreference
        ?.takeIf { it.streamUrl == currentStreamUrl && it.sourceEngine == InternalPlayerEngine.EXOPLAYER }
    logSwitchTrace(
        stage = "mpv-snapshot-read",
        message = "switchPending=${switchPending != null} audioCount=${snapshot.audioTracks.size} " +
            "subtitleCount=${snapshot.subtitleTracks.size} " +
            "selectedAudioId=${snapshot.audioTracks.firstOrNull { it.isSelected }?.id} " +
            "selectedSubtitleId=${snapshot.subtitleTracks.firstOrNull { it.isSelected }?.id}"
    )

    val audioTracks = snapshot.audioTracks
        .mapIndexed { index, track ->
            val codecSuffix = buildList {
                track.codec?.takeIf { it.isNotBlank() }?.let { add(it) }
                track.channelCount?.takeIf { it > 0 }?.let { add("${it}ch") }
            }.joinToString(" ")
            val displayName = if (codecSuffix.isBlank()) {
                track.name
            } else {
                "${track.name} ($codecSuffix)"
            }
            TrackInfo(
                index = index,
                name = displayName,
                language = track.language,
                trackId = track.id.toString(),
                codec = track.codec,
                channelCount = track.channelCount,
                isSelected = track.isSelected
            )
        }

    val internalSubtitleTracks = snapshot.subtitleTracks
        .filterNot { it.isExternal }
        .mapIndexed { index, track ->
            TrackInfo(
                index = index,
                name = track.name,
                language = track.language,
                trackId = track.id.toString(),
                codec = track.codec,
                isForced = track.isForced,
                isSelected = track.isSelected
            )
        }

    val selectedAudioIndex = audioTracks.indexOfFirst { it.isSelected }
    val selectedSubtitleIndex = internalSubtitleTracks.indexOfFirst { it.isSelected }
    val selectedExternalSubtitleTrack = snapshot.subtitleTracks.firstOrNull { it.isExternal && it.isSelected }
    val selectedExternalSubtitle = selectedExternalSubtitleTrack != null
    logSwitchTrace(
        stage = "mpv-snapshot-mapped",
        message = "selectedAudioIndex=$selectedAudioIndex selectedSubtitleIndex=$selectedSubtitleIndex " +
            "selectedExternalSubtitle=${selectedExternalSubtitleTrack?.id ?: "none"} " +
            "mappedInternalSubtitleCount=${internalSubtitleTracks.size}"
    )

    markMpvTextTracksScannedIfReady(hasInternalSubtitleTracks = internalSubtitleTracks.isNotEmpty())
    maybeRestorePendingAudioSelectionAfterSubtitleRefresh(audioTracks)

    _uiState.update { state ->
        val selectedAddonFromMpvTrack = selectedExternalSubtitleTrack?.let { track ->
            state.addonSubtitles.firstOrNull { subtitle ->
                buildAddonSubtitleTrackId(subtitle).equals(track.name, ignoreCase = true)
            }
        }

        val addonSelection = when {
            selectedAddonFromMpvTrack != null -> selectedAddonFromMpvTrack
            selectedExternalSubtitle -> null
            selectedSubtitleIndex >= 0 -> null
            else -> state.selectedAddonSubtitle
        }
        val normalizedSelectedSubtitleIndex = if (selectedExternalSubtitle) {
            -1
        } else {
            selectedSubtitleIndex
        }

        if (
            state.audioTracks == audioTracks &&
            state.subtitleTracks == internalSubtitleTracks &&
            state.selectedAudioTrackIndex == selectedAudioIndex &&
            state.selectedSubtitleTrackIndex == normalizedSelectedSubtitleIndex &&
            state.selectedAddonSubtitle == addonSelection
        ) {
            state
        } else {
            state.copy(
                audioTracks = audioTracks,
                subtitleTracks = internalSubtitleTracks,
                selectedAudioTrackIndex = selectedAudioIndex,
                selectedSubtitleTrackIndex = normalizedSelectedSubtitleIndex,
                selectedAddonSubtitle = addonSelection
            )
        }
    }
    applyPersistedTrackPreference(
        audioTracks = audioTracks,
        subtitleTracks = internalSubtitleTracks
    )
    logSwitchTrace(
        stage = "mpv-snapshot-after-restore",
        message = "uiAudioIndex=${_uiState.value.selectedAudioTrackIndex} " +
            "uiSubtitleIndex=${_uiState.value.selectedSubtitleTrackIndex} " +
            "uiAddonSelected=${_uiState.value.selectedAddonSubtitle?.let { "${it.lang}/${it.addonName}/${it.id}" } ?: "none"}"
    )
}

private fun PlayerRuntimeController.performPendingMpvHardRestartIfNeeded(view: NuvioMpvSurfaceView): Boolean {
    if (!pendingMpvHardRestartOnNextAttach) return false
    pendingMpvHardRestartOnNextAttach = false
    runCatching {
        Log.d(PlayerRuntimeController.TAG, "Applying MPV hard restart for startup engine failover")
        view.releasePlayer()
    }.onFailure {
        Log.w(PlayerRuntimeController.TAG, "MPV hard restart release failed: ${it.message}")
    }
    return true
}

internal fun PlayerRuntimeController.applyPendingMpvSeekIfNeeded(
    view: NuvioMpvSurfaceView,
    currentPositionMs: Long = view.currentPositionMs().coerceAtLeast(0L),
    durationMs: Long = view.durationMs().coerceAtLeast(0L)
) {
    if (!isUsingMpvEngine()) return
    if (delayMpvResumeSeekUntilVideoTrack) {
        if (!view.hasVideoTrackSelectedNow()) return
        delayMpvResumeSeekUntilVideoTrack = false
    }

    val state = _uiState.value
    val savedResume = pendingResumeProgress
    val queuedPosition = state.pendingSeekPosition ?: savedResume?.position
    if (queuedPosition == null) return
    if (queuedPosition <= 0L && savedResume == null) {
        _uiState.update { it.copy(pendingSeekPosition = null) }
        pendingResumeProgress = null
        return
    }

    if (savedResume != null && mpvLastRequestedStartPercent != null &&
        savedResume.isPercentOnlyResume() && !hasRenderedFirstFrame
    ) {
        return
    }

    val target = when {
        savedResume != null && durationMs > 0L -> {
            savedResume.resolveResumePosition(durationMs).coerceAtLeast(0L)
        }
        savedResume != null -> {
            val requiresDurationForPercentResume = savedResume.progressPercent != null &&
                (savedResume.duration <= 0L || savedResume.isPercentOnlyResume())
            if (requiresDurationForPercentResume) {
                return
            }
            savedResume.position.coerceAtLeast(0L)
        }
        else -> queuedPosition.coerceAtLeast(0L)
    }

    if (target <= 0L) {
        _uiState.update { it.copy(pendingSeekPosition = null) }
        pendingResumeProgress = null
        return
    }

    val isAlreadyAtTarget = currentPositionMs >= target ||
        abs(currentPositionMs - target) <= MPV_RESUME_SEEK_TOLERANCE_MS
    if (isAlreadyAtTarget) {
        if (state.pendingSeekPosition != null || savedResume != null) {
            _uiState.update { it.copy(pendingSeekPosition = null) }
            pendingResumeProgress = null
        }
        return
    }

    val canSeekNow = durationMs > 0L || currentPositionMs > 0L || hasRenderedFirstFrame
    if (!canSeekNow) return

    view.seekToMs(target)
    view.setSubtitleDelayMs(mpvSubtitleDelayMs(state.subtitleDelayMs))
    view.setAudioDelayMs(state.audioDelayMs)
    if (state.pendingSeekPosition != target) {
        _uiState.update { it.copy(pendingSeekPosition = target) }
    }
}

internal fun PlayerRuntimeController.isUsingMpvEngine(): Boolean {
    return currentInternalPlayerEngine == InternalPlayerEngine.MVP_PLAYER
}

internal fun PlayerRuntimeController.currentPlaybackPositionMs(): Long? {
    return if (isUsingMpvEngine()) {
        mpvView?.currentPositionMs()
    } else {
        _exoPlayer?.currentPosition
    }
}

internal fun PlayerRuntimeController.currentPlaybackDurationMs(): Long {
    return if (isUsingMpvEngine()) {
        mpvView?.durationMs() ?: 0L
    } else {
        _exoPlayer?.duration ?: 0L
    }
}

internal fun PlayerRuntimeController.isPlaybackCurrentlyPlaying(): Boolean {
    return if (isUsingMpvEngine()) {
        mpvView?.isPlayingNow() == true
    } else {
        _exoPlayer?.isPlaying == true
    }
}

/**
 * Play intent survives transient states: ExoPlayer reports isPlaying=false while buffering,
 * but pausing on a route change then would strand playback stopped once buffering ends.
 */
internal fun PlayerRuntimeController.hasActivePlayIntent(): Boolean {
    return if (isUsingMpvEngine()) {
        mpvView?.isPlayingNow() == true
    } else {
        _exoPlayer?.playWhenReady == true
    }
}

/**
 * [exact] makes the mpv seek exact even when the file was loaded with `hr-seek=no`, where a plain
 * seek lands on a keyframe; ExoPlayer takes its precision from [seekParameters] alone.
 */
internal fun PlayerRuntimeController.seekPlaybackTo(
    positionMs: Long,
    seekParameters: SeekParameters = SeekParameters.CLOSEST_SYNC,
    exact: Boolean = false
) {
    if (isUsingMpvEngine()) {
        mpvView?.let { view ->
            if (exact) view.seekToMsExact(positionMs) else view.seekToMs(positionMs)
            // Keep subtitle/audio delay sticky during FF/RW seeks.
            view.setSubtitleDelayMs(mpvSubtitleDelayMs(_uiState.value.subtitleDelayMs))
            view.setAudioDelayMs(_uiState.value.audioDelayMs)
        }
        refreshMpvMediaSession()
    } else {
        _exoPlayer?.let { player ->
            if (NuvioExoPlayerPerformanceHelper.enabled) {
                val currentPos = player.currentPosition
                val isForwardSeek = positionMs >= currentPos
                val inBuffer = isForwardSeek && NuvioExoPlayerPerformanceHelper.isSeekInBuffer(player, positionMs)
                if (inBuffer) {
                    suppressBufferingUiForSeek = true
                    scheduleSeekSuppressTimeout()
                } else {
                    // Out of buffer or backward seek: show spinner immediately
                    seekBufferingUiDeferred = false
                    suppressBufferingUiForSeek = false
                    seekBufferingUiJob?.cancel()
                    _uiState.update { it.copy(isBuffering = true) }
                }
                NuvioExoPlayerPerformanceHelper.buildScrubbingParams()?.let { params ->
                    isScrubbingModeActive = true
                    player.setScrubbingModeParameters(params)
                }
            }
            player.setSeekParameters(seekParameters)
            player.seekTo(positionMs)
            // SeekParameters is persistent player state. Restore the default so the raw
            // player.seekTo() calls (audio track change nudge, error recovery, resume,
            // stall watchdog) don't inherit this seek's mode: a stale NEXT_SYNC turns the
            // 1 ms nudge after an audio track change into a jump to the next keyframe.
            // ExoPlayer handles set/seek/reset in order on the playback thread, so the
            // seek above still uses [seekParameters].
            player.setSeekParameters(SeekParameters.DEFAULT)
        }
    }
}

internal fun PlayerRuntimeController.setPlaybackSpeedInternal(speed: Float) {
    if (isUsingMpvEngine()) {
        mpvView?.setPlaybackSpeed(speed)
    } else {
        _exoPlayer?.setPlaybackSpeed(speed)
    }
}

internal fun PlayerRuntimeController.setPlaybackPaused(paused: Boolean) {
    if (isUsingMpvEngine()) {
        mpvView?.setPaused(paused)
        _uiState.update { it.copy(isPlaying = !paused) }
        refreshMpvMediaSession()
    } else {
        _exoPlayer?.let { player ->
            if (paused) player.pause() else player.play()
        }
    }
}

internal fun PlayerRuntimeController.pauseForStillWatchingPrompt() {
    setPlaybackPaused(true)
    if (isUsingMpvEngine()) {
        stopProgressUpdates()
        stopWatchProgressSaving()
        emitPauseScrobbleForCurrentProgress()
    }
}

internal fun PlayerRuntimeController.keepMpvPlayingIfNeeded(wasPlaying: Boolean) {
    if (!wasPlaying || !isUsingMpvEngine()) return
    scope.launch {
        // If track switch forces a pause, nudge playback back only when needed.
        repeat(6) {
            if (!isUsingMpvEngine()) return@launch
            val view = mpvView ?: return@launch
            val pausedByCache = view.isPausedForCacheNow()
            val coreIdle = view.isCoreIdleNow()
            if (view.isPlayingNow() && !pausedByCache && !coreIdle) {
                _uiState.update { state ->
                    if (state.isPlaying) state else state.copy(isPlaying = true, isBuffering = false)
                }
                return@launch
            }
            view.setPaused(false)
            _uiState.update { it.copy(isPlaying = true, isBuffering = false) }
            delay(120L)
        }
    }
}

/**
 * After an in-buffer seek, automatically clear the buffering-UI suppression
 * flag after a short timeout so normal buffering states resume if the seek
 * takes longer than expected.
 */
internal fun PlayerRuntimeController.scheduleSeekSuppressTimeout() {
    scope.launch {
        delay(NuvioExoPlayerPerformanceHelper.SEEK_SUPPRESS_TIMEOUT_MS)
        suppressBufferingUiForSeek = false
    }
}
