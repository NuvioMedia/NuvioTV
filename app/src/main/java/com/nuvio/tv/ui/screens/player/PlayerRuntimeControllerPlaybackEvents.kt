package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.data.repository.AddonPlayerAction
import com.nuvio.tv.data.repository.AddonPlayerEventTarget
import android.net.Uri
import android.util.Log
import androidx.media3.common.Player
import androidx.media3.exoplayer.SeekParameters
import com.nuvio.tv.R
import com.nuvio.tv.core.hue.huePlaybackKey
import com.nuvio.tv.core.hue.shouldNotifyHueFirstFrame
import com.nuvio.tv.core.player.DolbyVisionConversionStats
import com.nuvio.tv.core.player.DolbyVisionMetadataFormatter
import com.nuvio.tv.core.player.DoviBridge
import com.nuvio.tv.core.player.LastPlaybackDiagnostics
import com.nuvio.tv.core.tracking.TRACKING_COMPLETION_BAR_PERCENT
import com.nuvio.tv.core.tracking.TRACKING_SCROBBLE_DIAGNOSTIC_TAG
import com.nuvio.tv.core.tracking.TrackingMediaKind
import com.nuvio.tv.core.tracking.TrackingMediaReference
import com.nuvio.tv.core.tracking.TrackingScrobbleAction
import com.nuvio.tv.core.tracking.TrackingScrobbleEvent
import com.nuvio.tv.core.tracking.buildTrackingMediaReference
import com.nuvio.tv.core.tracking.scrobbleDiagnosticIdentity
import com.nuvio.tv.data.local.InternalPlayerEngine
import com.nuvio.tv.data.local.NightMode
import com.nuvio.tv.data.mediaserver.ServerItemRef
import com.nuvio.tv.data.repository.PlaybackIssueErrorInput
import com.nuvio.tv.data.repository.PlaybackIssuePlaybackSettingsInput
import com.nuvio.tv.data.repository.PlaybackIssueReportInput
import com.nuvio.tv.data.repository.SkipInterval
import com.nuvio.tv.domain.model.HuePlaybackContext
import com.nuvio.tv.domain.model.WatchProgress
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal const val AUDIO_AMPLIFICATION_MIN_DB = 0
internal const val AUDIO_AMPLIFICATION_MAX_DB = 10
internal const val CENTER_MIX_LEVEL_MIN_DB = -10
internal const val CENTER_MIX_LEVEL_MAX_DB = 30
internal const val AUDIO_DELAY_MIN_MS = com.nuvio.tv.domain.model.AUDIO_DELAY_MIN_MS
internal const val AUDIO_DELAY_MAX_MS = com.nuvio.tv.domain.model.AUDIO_DELAY_MAX_MS
internal const val AUDIO_DELAY_STEP_MS = 25
internal const val AUDIO_DELAY_HOLD_STEP_MS = 50
internal const val AUDIO_DELAY_HOLD_FAST_STEP_MS = 100
internal const val AUDIO_DELAY_HOLD_THRESHOLD_MS = 1000L
internal const val AUDIO_DELAY_HOLD_FAST_THRESHOLD_MS = 2000L
internal const val AUDIO_DELAY_HOLD_REPEAT_INTERVAL_MS = 100L
internal const val WATCH_PROGRESS_SAVE_INTERVAL_MS = 90_000L

/**
 * Audio delay split into its sources, so the stream hint and the user's tweak on that stream
 * never end up in the per-device delay. The player always gets [totalMs].
 */
internal data class AudioDelayParts(
    /** Per-device delay (stored per route when "remember per device" is on). */
    val deviceMs: Int = 0,
    /** `behaviorHints.audioDelayMs` of the current stream. */
    val streamMs: Int = 0,
    /** User adjustment made while a stream delay is active; never persisted, dropped on stream change. */
    val sessionAdjustMs: Int = 0,
    /**
     * `behaviorHints.audioDelayLanguage` of the current stream: when set, the stream delay only
     * applies to the tracks in this language (the ones coming from the addon's audio source).
     */
    val streamLanguage: String? = null,
    /** False while the selected audio track is not in [streamLanguage] (e.g. the video's original audio). */
    val streamAudioActive: Boolean = true
) {
    private val hasActiveStreamDelay: Boolean
        get() = streamMs != 0 && streamAudioActive

    val totalMs: Int
        get() {
            val streamPartMs = if (streamAudioActive) streamMs.toLong() + sessionAdjustMs else 0L
            return (deviceMs.toLong() + streamPartMs)
                .coerceIn(AUDIO_DELAY_MIN_MS.toLong(), AUDIO_DELAY_MAX_MS.toLong())
                .toInt()
        }

    /** Content offset of the stream's audio source (hint + user's tweak), without the device delay. */
    val streamSourceOffsetMs: Int
        get() = (streamMs.toLong() + sessionAdjustMs)
            .coerceIn(AUDIO_DELAY_MIN_MS.toLong(), AUDIO_DELAY_MAX_MS.toLong())
            .toInt()

    /** Value to save for the current route, or null while a stream delay is active. */
    val persistableDeviceMs: Int?
        get() = deviceMs.takeIf { !hasActiveStreamDelay }

    /** The user picked [totalMs] in the Audio panel. */
    fun withManualTotal(totalMs: Int): AudioDelayParts {
        val clampedTotalMs = totalMs.coerceIn(AUDIO_DELAY_MIN_MS, AUDIO_DELAY_MAX_MS)
        return when {
            streamMs == 0 -> copy(deviceMs = clampedTotalMs, sessionAdjustMs = 0)
            // Original audio selected: the stream delay is not in play, so this is a device tweak.
            !streamAudioActive -> copy(deviceMs = clampedTotalMs)
            else -> copy(sessionAdjustMs = clampedTotalMs - deviceMs - streamMs)
        }
    }

    fun withStream(streamMs: Int, streamLanguage: String? = null): AudioDelayParts =
        copy(
            streamMs = streamMs.coerceIn(AUDIO_DELAY_MIN_MS, AUDIO_DELAY_MAX_MS),
            sessionAdjustMs = 0,
            streamLanguage = streamLanguage?.takeIf { it.isNotBlank() },
            streamAudioActive = true
        )

    fun withStreamAudioActive(active: Boolean): AudioDelayParts =
        copy(streamAudioActive = active || streamLanguage == null)

    fun withDevice(deviceMs: Int): AudioDelayParts =
        copy(deviceMs = deviceMs.coerceIn(AUDIO_DELAY_MIN_MS, AUDIO_DELAY_MAX_MS))
}

/** Decides which selected tracks belong to the stream's audio source (`behaviorHints.audioDelayLanguage`). */
internal object StreamDelayScope {
    /** Without a language every audio track gets the stream delay; unknown selection keeps it until tracks load. */
    fun appliesToAudio(streamLanguage: String?, selectedAudioLanguage: String?, hasSelectedAudio: Boolean): Boolean =
        streamLanguage == null ||
            !hasSelectedAudio ||
            PlayerSubtitleUtils.matchesLanguageCode(selectedAudioLanguage, streamLanguage)

    /** Only embedded tracks in the stream language are shifted; addon subtitles follow the video. */
    fun appliesToSubtitle(
        streamLanguage: String?,
        selectedInternalSubtitleLanguage: String?,
        hasSelectedInternalSubtitle: Boolean,
        addonSubtitleActive: Boolean
    ): Boolean =
        streamLanguage != null &&
            hasSelectedInternalSubtitle &&
            !addonSubtitleActive &&
            PlayerSubtitleUtils.matchesLanguageCode(selectedInternalSubtitleLanguage, streamLanguage)
}

/** Audio panel change: [delayMs] is the new total delay shown to the user. */
internal fun PlayerRuntimeController.applyAudioDelay(delayMs: Int) {
    audioDelayParts = audioDelayParts.withManualTotal(delayMs)
    applyEffectiveAudioDelay()
    audioDelayParts.persistableDeviceMs?.let { persistAudioDelayForCurrentRoute(it) }
}

/** Pushes the current total delay to the UI state and the active engine. */
internal fun PlayerRuntimeController.applyEffectiveAudioDelay() {
    val totalMs = audioDelayParts.totalMs
    audioDelayUs.set(totalMs.toLong() * 1000L)
    _exoPlayer?.getAssHandlerCompat()?.let { it.audioDelayUs = totalMs.toLong() * 1000L }
    _uiState.update { it.copy(audioDelayMs = totalMs) }
    if (isUsingMpvEngine()) {
        mpvView?.setAudioDelayMs(totalMs)
    }
    applyStreamSubtitleOffset()
}

/** A new stream was selected: swap in its delay hint and drop the tweak made on the previous one. */
internal fun PlayerRuntimeController.applyStreamAudioDelay(streamDelayMs: Int?, streamLanguage: String? = null) {
    audioDelayParts = audioDelayParts.withStream(streamDelayMs ?: 0, streamLanguage)
    syncStreamDelayWithSelectedTracks(forceApply = true)
}

/** Re-evaluates which selected tracks come from the stream's audio source and applies the delays. */
internal fun PlayerRuntimeController.syncStreamDelayWithSelectedTracks(forceApply: Boolean = false) {
    val state = _uiState.value
    val selectedAudio = state.audioTracks.getOrNull(state.selectedAudioTrackIndex)
    val audioActive = StreamDelayScope.appliesToAudio(
        streamLanguage = audioDelayParts.streamLanguage,
        selectedAudioLanguage = selectedAudio?.language,
        hasSelectedAudio = selectedAudio != null
    )
    val updatedParts = audioDelayParts.withStreamAudioActive(audioActive)
    if (forceApply || updatedParts != audioDelayParts) {
        audioDelayParts = updatedParts
        applyEffectiveAudioDelay()
    } else {
        applyStreamSubtitleOffset()
    }
}

/**
 * Embedded subtitles from the stream's audio source share its timeline, so they get the same
 * content offset. Kept apart from the user's subtitle delay, which is persisted per video.
 */
internal fun PlayerRuntimeController.applyStreamSubtitleOffset() {
    val state = _uiState.value
    val selectedSubtitle = state.subtitleTracks.getOrNull(state.selectedSubtitleTrackIndex)
    val applies = StreamDelayScope.appliesToSubtitle(
        streamLanguage = audioDelayParts.streamLanguage,
        selectedInternalSubtitleLanguage = selectedSubtitle?.language,
        hasSelectedInternalSubtitle = selectedSubtitle != null,
        addonSubtitleActive = state.selectedAddonSubtitle != null
    )
    val offsetUs = if (applies) audioDelayParts.streamSourceOffsetMs.toLong() * 1000L else 0L
    if (streamSubtitleDelayUs.getAndSet(offsetUs) == offsetUs) return
    // Update libass with combined user delay + stream offset.
    _exoPlayer?.getAssHandlerCompat()?.let {
        it.subtitleDelayUs = subtitleDelayUs.get() + offsetUs
    }
    if (isUsingMpvEngine()) {
        mpvView?.setSubtitleDelayMs(mpvSubtitleDelayMs(state.subtitleDelayMs))
    }
}

/** mpv has a single `sub-delay`: the user's subtitle delay plus the stream source offset. */
internal fun PlayerRuntimeController.mpvSubtitleDelayMs(userDelayMs: Int): Int =
    userDelayMs + (streamSubtitleDelayUs.get() / 1000L).toInt()

internal fun PlayerRuntimeController.skipActiveInterval(): Boolean {
    return skipInterval(_uiState.value.activeSkipInterval ?: return false)
}

internal fun PlayerRuntimeController.skipInterval(interval: SkipInterval): Boolean {
    if (interval.type == "post-credits") return false
    val duration = currentPlaybackDurationMs().takeIf { it > 0 } ?: Long.MAX_VALUE
    val postCredits = interval.followingPostCreditsScene(skipIntervals, currentPlaybackDurationMs())
    val targetTime = postCredits?.startTime ?: interval.endTime
    val seekMs = if (targetTime == Double.MAX_VALUE) {
        duration
    } else {
        (targetTime * 1000).toLong()
    }
    val seekParameters = if (postCredits != null || interval.type == "movie-credits") {
        SeekParameters.EXACT
    } else SeekParameters.NEXT_SYNC
    val requested = seekMs.coerceAtMost(duration)
    val target = if (isPartyControlLocked) ownSeekTarget(requested) ?: return false else requested
    seekPlaybackTo(target, seekParameters)
    scheduleProgressSyncAfterSeek()
    publishPartyPlayback(positionMs = target)
    _uiState.update { it.copy(activeSkipInterval = null, skipIntervalDismissed = true) }
    return true
}

internal fun PlayerRuntimeController.applyAudioAmplification(db: Int) {
    val clampedDb = db.coerceIn(AUDIO_AMPLIFICATION_MIN_DB, AUDIO_AMPLIFICATION_MAX_DB)
    val isAudioAmplificationAvailable = isUsingMpvEngine() || _exoPlayer != null
    val wasActive = gainAudioProcessor.isGainEnabled()
    gainAudioProcessor.setGainDb(if (isAudioAmplificationAvailable) clampedDb else AUDIO_AMPLIFICATION_MIN_DB)
    val isActiveNow = gainAudioProcessor.isGainEnabled()

    if (wasActive != isActiveNow && !isUsingMpvEngine()) {
        playbackSpeedAwareAudioSink?.notifyAudioProcessingRequirementChanged()
        _exoPlayer?.let { player ->
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().build()
        }
    }

    if (isUsingMpvEngine()) {
        mpvView?.applyAudioAmplificationDb(clampedDb)
    }
    _uiState.update {
        it.copy(
            audioAmplificationDb = clampedDb,
            isAudioAmplificationAvailable = isAudioAmplificationAvailable
        )
    }
}

internal fun PlayerRuntimeController.applyNightMode(mode: NightMode) {
    _uiState.update { it.copy(nightMode = mode) }
    if (isUsingMpvEngine()) return
    val wasActive = nightModeAudioProcessor.isNightModeEnabled()
    nightModeAudioProcessor.setMode(mode)

    if (wasActive != nightModeAudioProcessor.isNightModeEnabled()) {
        playbackSpeedAwareAudioSink?.notifyAudioProcessingRequirementChanged()
        _exoPlayer?.let { player ->
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().build()
        }
    }
}

internal fun PlayerRuntimeController.applyCenterMixLevel(db: Int) {
    val clampedDb = db.coerceIn(CENTER_MIX_LEVEL_MIN_DB, CENTER_MIX_LEVEL_MAX_DB)
    ffmpegAudioRenderer?.setCenterMixLevelDb(clampedDb)
    _uiState.update { state ->
        state.copy(centerMixLevelDb = clampedDb)
    }
}

internal fun PlayerRuntimeController.updateAudioControlAvailability(
    audioTracks: List<TrackInfo> = _uiState.value.audioTracks,
    selectedAudioIndex: Int = _uiState.value.selectedAudioTrackIndex
) {
    val selectedTrack = audioTracks.getOrNull(selectedAudioIndex)
    val isAudioAmplificationAvailable = isUsingMpvEngine() || _exoPlayer != null
    val isCenterMixAvailable =
        ffmpegAudioRenderer?.isCenterMixActive() == true && (selectedTrack?.channelCount ?: 0) > 2
    val clampedDb = _uiState.value.audioAmplificationDb
        .coerceIn(AUDIO_AMPLIFICATION_MIN_DB, AUDIO_AMPLIFICATION_MAX_DB)
    gainAudioProcessor.setGainDb(
        if (isAudioAmplificationAvailable) clampedDb else AUDIO_AMPLIFICATION_MIN_DB
    )
    _uiState.update { state ->
        state.copy(
            isAudioAmplificationAvailable = isAudioAmplificationAvailable,
            isCenterMixAvailable = isCenterMixAvailable,
            isNightModeAvailable = _exoPlayer != null && !isUsingMpvEngine()
        )
    }
}

internal fun PlayerRuntimeController.resetPostPlayStateAfterPlaybackEnded() {
    if (!shouldResetPostPlayStateAfterPlaybackEnded(
            state = _uiState.value,
            hasInFlightNextEpisodeAutoPlay = nextEpisodeAutoPlayJob?.isActive == true
        )
    ) {
        return
    }

    // If auto-play is enabled and the user dismissed the card earlier,
    // still auto-play the next episode when playback ends naturally.
    val state = _uiState.value
    val autoPlayEligible = streamAutoPlayNextEpisodeEnabledSetting &&
        state.nextEpisode?.hasAired == true &&
        nextEpisodeVideo != null
    if (autoPlayEligible && (state.postPlayDismissedForCurrentEpisode || state.postPlayMode == null)) {
        playNextEpisode()
        return
    }

    resetPostPlayOverlayState(clearEpisode = false)
}

internal fun shouldResetPostPlayStateAfterPlaybackEnded(
    state: PlayerUiState,
    hasInFlightNextEpisodeAutoPlay: Boolean
): Boolean {
    if (state.postPlayMode?.blocksNaturalCompletion() == true) return false
    if (hasInFlightNextEpisodeAutoPlay) return false
    return true
}

/**
 * Whether an ENDED / near-end event should count as a real episode finish.
 *
 * Debrid cache-sync placeholders and unplayable source responses (e.g. RAR-only
 * torrents, "service unavailable" error clips) often report a short duration and
 * reach STATE_ENDED. Treating those as natural completion marks the episode watched
 * and chains auto-play next through an entire season. Mirror the external-player
 * guard in [com.nuvio.tv.core.player.ExternalPlaybackTracker].
 */
internal fun shouldTreatAsNaturalPlaybackCompletion(
    hasRenderedFirstFrame: Boolean,
    hasFatalError: Boolean,
    durationMs: Long
): Boolean {
    if (hasFatalError) return false
    if (!hasRenderedFirstFrame) return false
    if (isShortPlaceholderDuration(durationMs)) return false
    return true
}

/** Streams shorter than ~2:01 are treated as error/placeholder clips, not real episodes. */
internal fun isShortPlaceholderDuration(duration: Long): Boolean = duration in 1..120_999L

internal fun PlayerRuntimeController.startProgressUpdates() {
    progressJob?.cancel()
    progressJob = scope.launch {
        while (isActive) {
            if (isUsingMpvEngine()) {
                val view = mpvView
                if (view != null) {
                    val failure = view.consumePlaybackFailure()
                    if (failure != null && streamFallbackSession?.ownsPlayback(currentStreamUrl) == true) {
                        if (tryMpvFallbackUserAgentRetry()) {
                            delay(150L)
                            continue
                        }
                        if (!maybeAutoSwitchInternalPlayerOnStartupError(failure, allowEngineFailover = true) &&
                            !tryNextStream(failure)
                        ) {
                            cancelNextEpisodeAutoPlayOnFatalError()
                            _uiState.update { it.copy(error = failure, isBuffering = false, showLoadingOverlay = false) }
                        }
                        return@launch
                    }
                    val pos = view.currentPositionMs().coerceAtLeast(0L)
                    val playerDuration = view.durationMs().coerceAtLeast(0L)
                    applyPendingMpvSeekIfNeeded(
                        view = view,
                        currentPositionMs = pos,
                        durationMs = playerDuration
                    )
                    val playingNow = view.isPlayingNow()
                    subtitleCueTracker.updateText(view.currentSubtitleText())
                    val cacheBuffering = view.isPausedForCacheNow() || view.isCoreIdleNow()
                    var firstFrameReady = hasRenderedFirstFrame
                    var firstFrameJustReady = false
                        if (!firstFrameReady) {
                            firstFrameReady = view.isPositionFromRequestedMedia() &&
                                (pos > 0L || (playingNow && !cacheBuffering && playerDuration > 0L))
                            if (firstFrameReady) {
                                hasRenderedFirstFrame = true
                                firstFrameJustReady = true
                                if (mpvFallbackUserAgentRetried) {
                                    PlayerPlaybackNetworking.rememberFallbackUserAgentHost(currentStreamUrl)
                                }
                                markMpvChaptersStale()
                                recordPlayedRelease()
                                resetMpvStartupWatchdog()
                                scheduleMpvStableProgressReset()
                                val clickToFirstFrameMs = launchStartedAtElapsedMs
                                    ?.let { (android.os.SystemClock.elapsedRealtime() - it).coerceAtLeast(0L) }
                                    ?: -1L
                                val initToFirstFrameMs = (System.currentTimeMillis() - playerInitializationStartedAtMs)
                                    .coerceAtLeast(0L)
                                playbackAnalyticsDiagnostics.recordRawEventLine(
                                    "PLAYBACK_STARTUP: clickToFirstFrameMs=$clickToFirstFrameMs " +
                                        "initToFirstFrameMs=$initToFirstFrameMs playbackSpeed=${_uiState.value.playbackSpeed} " +
                                        "currentPositionMs=$pos durationMs=$playerDuration engine=MPV " +
                                        "host=${currentStreamUrl.safePlaybackEventsHost()}"
                                )
                                finishLoadingDiagnostics("mpv_first_frame_ready")
                                if (_uiState.value.postPlayDismissedForCurrentEpisode) {
                                    _uiState.update { it.copy(postPlayDismissedForCurrentEpisode = false) }
                                }
                            }
                        }
                    if (shouldNotifyHueFirstFrame(firstFrameJustReady, isInBackground) &&
                        !isShortPlaceholderStream()
                    ) {
                        huePlaybackCoordinator.onPlayerFirstFrame(
                            context = currentHuePlaybackContext()
                        )
                    }
                    maybeRunMpvStartupWatchdog(view)
                    if (playerDuration > lastKnownDuration) {
                        lastKnownDuration = playerDuration
                    }
                    val displayPosition = pendingPreviewSeekPosition ?: pos
                    val playingForWatchClock = playingNow && !cacheBuffering
                    mpvDurationGrowth = LivePlaybackUiPolicy.nextDurationGrowth(
                        previous = mpvDurationGrowth,
                        mediaKey = currentStreamUrl,
                        durationMs = playerDuration,
                        fromRequestedMedia = view.isPositionFromRequestedMedia()
                    )
                    publishPlaybackTimeline(
                        currentPosition = displayPosition,
                        duration = playerDuration,
                        bufferedPosition = (pos + (view.demuxerCacheDurationSec() * 1000.0).toLong())
                            .coerceAtLeast(displayPosition),
                        playerReportsLive = (view.isPositionFromRequestedMedia() && view.isLiveStreamNow()) || mpvDurationGrowth.grew,
                        isPlaying = playingForWatchClock
                    )
                    // Prefer the largest known duration; MPV can report a shorter one transiently.
                    // The playerDuration check stays: lastKnownDuration can still hold the previous
                    // stream's value until it resets.
                    val effectiveDuration = maxOf(playerDuration, lastKnownDuration)
                    val nearEnd = endDetectionArmed && playerDuration > 0L &&
                        pos >= (effectiveDuration - PlayerNextEpisodeRules.NEAR_END_MS)
                    val eofNow = view.isEofReached()
                    if (!eofNow) mpvEofSeenClear = true
                    val mpvEofReached = mpvEofSeenClear && eofNow
                    val naturalEnded = !view.isLiveStreamNow() && (nearEnd || mpvEofReached) && shouldTreatAsNaturalPlaybackCompletion(
                        hasRenderedFirstFrame = firstFrameReady,
                        hasFatalError = !_uiState.value.error.isNullOrBlank(),
                        durationMs = effectiveDuration
                    )
                    val wasEnded = _uiState.value.playbackEnded
                    _uiState.update { state ->
                        state.copy(
                            isPlaying = playingNow,
                            isBuffering = if (naturalEnded) false else (!firstFrameReady || cacheBuffering),
                            showLoadingOverlay = if (state.loadingOverlayEnabled) !firstFrameReady else false,
                            // Snap the loading-logo fill to 100% once playback is
                            // ready so the logo finishes filling on dismissal.
                            loadingProgress = if (firstFrameReady && state.loadingProgress != null) 1f else state.loadingProgress,
                            playbackEnded = naturalEnded
                        )
                    }
                    if (playingForWatchClock) tryShowParentalGuide()
                    // libmpv has no Media3 listener callbacks. Keep Android's active media
                    // session in sync with the state sampled by this existing progress tick.
                    refreshMpvMediaSession()
                    updateMpvTracksOnTick()
                    updateMpvChaptersOnTick()
                    recomputeChapterSkipIntervalsIfNeeded()
                    updateActiveSkipInterval(pos, playingForWatchClock)
                    if (!_playbackTimeline.value.isLive) {
                        evaluatePostPlayOverlayVisibility(
                            positionMs = pos,
                            durationMs = playerDuration
                        )
                    }
                    if (naturalEnded && !wasEnded) {
                        // Short placeholders never set naturalEnded, so they cannot mark
                        // watched or auto-advance (see #2819).
                        handleNaturalPlaybackEnded()
                    }
                }
                reportServerPlayback()
                delay(500)
                continue
            }

            _exoPlayer?.let { player ->
                val pos = player.currentPosition.coerceAtLeast(0L)
                val playerDuration = player.duration
                if (playerDuration > lastKnownDuration) {
                    lastKnownDuration = playerDuration
                }
                val displayPosition = pendingPreviewSeekPosition ?: pos
                publishPlaybackTimeline(
                    currentPosition = displayPosition,
                    duration = playerDuration.coerceAtLeast(0L),
                    bufferedPosition = player.bufferedPosition.coerceAtLeast(displayPosition),
                    playerReportsLive = player.isCurrentMediaItemLive,
                    isPlaying = player.isPlaying
                )
                playbackAnalyticsDiagnostics.recordProgressSnapshot(
                    player = player,
                    hasRenderedFirstFrame = hasRenderedFirstFrame,
                    rebufferCount = rebufferCount,
                    rebufferTotalMs = rebufferTotalMs
                )
                // Update torrent rebuffer progress from ExoPlayer's buffer state
                if (isTorrentStream && _uiState.value.isBuffering && hasRenderedFirstFrame) {
                    val bufferedAheadMs = (player.bufferedPosition - pos).coerceAtLeast(0)
                    val bufferedSec = bufferedAheadMs / 1000f
                    val statsHidden = _uiState.value.hideTorrentStats
                    val message = if (statsHidden) {
                        null
                    } else {
                        val speed = formatTorrentSpeed(context, _uiState.value.torrentDownloadSpeed)
                        val peerInfo = context.getString(
                            R.string.player_torrent_peer_info,
                            _uiState.value.torrentSeeds,
                            _uiState.value.torrentPeers
                        )
                        val bufLabel = String.format("%.0fs", bufferedSec)
                        context.getString(
                            R.string.player_torrent_buffered_status,
                            bufLabel,
                            peerInfo,
                            speed
                        )
                    }
                    val progress = (bufferedSec / 10f).coerceIn(0f, 1f)
                    _uiState.update {
                        it.copy(
                            torrentBufferingMessage = message,
                            torrentBufferingProgress = progress
                        )
                    }
                }
                recomputeChapterSkipIntervalsIfNeeded()
                updateActiveSkipInterval(pos, player.isPlaying)
                if (!_playbackTimeline.value.isLive) {
                    evaluatePostPlayOverlayVisibility(
                        positionMs = pos,
                        durationMs = playerDuration.coerceAtLeast(0L)
                    )
                }
                checkExoPlaybackOverrun(player, pos, playerDuration)

                if (player.isPlaying) {
                    val now = System.currentTimeMillis()
                    if (now - lastBufferLogTimeMs >= 10_000) {
                        lastBufferLogTimeMs = now
                        val bufAhead = (player.bufferedPosition - player.currentPosition) / 1000
                        val loading = player.isLoading
                        val runtime = Runtime.getRuntime()
                        val usedMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024)
                        val maxMb = runtime.maxMemory() / (1024 * 1024)
                        Log.d(PlayerRuntimeController.TAG, "BUFFER: ahead=${bufAhead}s, loading=$loading, heap=$usedMb/${maxMb}MB, pos=${pos / 1000}s")
                        
                        if (NuvioExoPlayerPerformanceHelper.shouldLogMemoryFootprint()) {
                            val defaultAllocator = _loadControl?.allocator as? androidx.media3.exoplayer.upstream.DefaultAllocator
                            val totalFootprintBytes = defaultAllocator?.let { allocator ->
                                runCatching { allocator.memoryFootprint.toLong() }.getOrDefault(0L)
                            } ?: 0L
                            val totalActiveBytes = defaultAllocator?.totalBytesAllocated?.toLong() ?: 0L
                            val footprintMb = totalFootprintBytes / (1024 * 1024)
                            val activeMb = totalActiveBytes / (1024 * 1024)
                            Log.d("ExoMemory", "Off-heap OS ahead: $footprintMb MB, active: $activeMb MB")
                        }
                    }
                }
            }
            reportServerPlayback()
            delay(500)
        }
    }
}

internal const val EXO_END_OVERRUN_GRACE_MS = 1_000L

/** Whether at least one audio renderer is enabled and every enabled one has ended. */
private fun exoAudioRendererEnded(player: androidx.media3.exoplayer.ExoPlayer): Boolean =
    runCatching {
        val audio = (0 until player.rendererCount)
            .filter { player.getRendererType(it) == androidx.media3.common.C.TRACK_TYPE_AUDIO }
            .map { player.getRenderer(it) }
            .filter { it.state != androidx.media3.exoplayer.Renderer.STATE_DISABLED }
        audio.isNotEmpty() && audio.all { it.isEnded }
    }.getOrDefault(false)

/**
 * ExoPlayer only reaches STATE_ENDED once every enabled renderer reports isEnded().
 * Some hardware decoders never let the video renderer read the end-of-stream
 * marker, so it never ends: audio finishes, the screen goes black and the
 * standalone clock keeps ticking past the duration forever.
 * Once audio has ended past the duration, finish naturally instead.
 */
internal fun PlayerRuntimeController.checkExoPlaybackOverrun(
    player: androidx.media3.exoplayer.ExoPlayer,
    positionMs: Long,
    durationMs: Long
) {
    if (durationMs <= 0L || player.isCurrentMediaItemLive) return
    if (player.playbackState == Player.STATE_ENDED) return
    val overrunMs = positionMs - durationMs
    if (overrunMs <= 0L) {
        if (exoEndOverrunHandled) {
            // User seeked back after a forced end; allow detection again.
            exoEndOverrunHandled = false
            _uiState.update { it.copy(playbackEnded = false) }
        }
        return
    }
    if (exoEndOverrunHandled || overrunMs < EXO_END_OVERRUN_GRACE_MS) return
    if (!endDetectionArmed || !hasRenderedFirstFrame) return
    // Audio still running past duration means the duration is wrong, not the player.
    if (!exoAudioRendererEnded(player)) return

    exoEndOverrunHandled = true
    Log.i(
        PlayerRuntimeController.TAG,
        "EXO_END_OVERRUN: forcing natural end positionMs=$positionMs durationMs=$durationMs"
    )
    val naturalEnded = shouldTreatAsNaturalPlaybackCompletion(
        hasRenderedFirstFrame = hasRenderedFirstFrame,
        hasFatalError = !_uiState.value.error.isNullOrBlank(),
        durationMs = maxOf(durationMs, lastKnownDuration)
    )
    if (!naturalEnded) return
    // Stop the runaway clock. The completion scrobble below clears the active
    // scrobble, so the pause that follows does not send a Trakt pause.
    _uiState.update { it.copy(playbackEnded = true, isBuffering = false) }
    handleNaturalPlaybackEnded()
    player.pause()
}

internal fun PlayerRuntimeController.stopProgressUpdates() {
    progressJob?.cancel()
    progressJob = null
}

internal fun PlayerRuntimeController.startWatchProgressSaving() {
    watchProgressSaveJob?.cancel()
    watchProgressSaveJob = scope.launch {
        while (isActive) {
            delay(WATCH_PROGRESS_SAVE_INTERVAL_MS)
            saveWatchProgressIfNeeded()
        }
    }
}

internal fun PlayerRuntimeController.stopWatchProgressSaving() {
    watchProgressSaveJob?.cancel()
    watchProgressSaveJob = null
}

internal fun PlayerRuntimeController.submitPlaybackIssueReport() {
    val state = _uiState.value
    if (!state.playbackIssueReportsEnabled) return
    if (state.playbackIssueReportStatus == PlaybackIssueReportStatus.Sending ||
        state.playbackIssueReportStatus == PlaybackIssueReportStatus.Sent
    ) return
    val timeline = _playbackTimeline.value
    val diagnostics = lastPlaybackDiagnosticsForReport.takeIf { it.timestampMs > 0L }
        ?: LastPlaybackDiagnostics(
            timestampMs = System.currentTimeMillis(),
            host = currentStreamUrl.reportSafeHost(),
            result = state.error?.let { "Error: $it" } ?: "Pending"
        )
    val reportError = lastPlaybackIssueError
        ?: PlaybackIssueErrorInput(
            displayMessage = state.error,
            errorCode = null,
            errorCodeName = null,
            exceptionClass = null,
            causeClass = null,
            causeMessage = null,
            httpStatus = null
        )
    val audioTrack = state.audioTracks.reportTrackLabel(state.selectedAudioTrackIndex)
    val subtitleTrack = state.subtitleTracks.reportTrackLabel(state.selectedSubtitleTrackIndex)
    val reportReason = PlayerStartupLoadingPolicy.loadingStallReportReason(
        showLoadingOverlay = state.showLoadingOverlay,
        hasRenderedFirstFrame = hasRenderedFirstFrame,
        error = state.error,
    )
    val loadingInput = buildPlaybackIssueLoadingInput(reportReason)
    val playbackAnalyticsInput = playbackAnalyticsDiagnostics.snapshot(
        player = _exoPlayer,
        hasRenderedFirstFrame = hasRenderedFirstFrame,
        rebufferCount = rebufferCount,
        rebufferTotalMs = rebufferTotalMs,
        rebufferStartedAtMs = rebufferStartedAtMs
    ).copy(startupStages = loadingInput.events)
    val input = PlaybackIssueReportInput(
        diagnostics = diagnostics,
        error = reportError,
        title = title,
        contentName = contentName,
        contentId = contentId,
        contentType = contentType,
        videoId = currentVideoId,
        season = currentSeason,
        episode = currentEpisode,
        episodeTitle = currentEpisodeTitle,
        releaseYear = year,
        streamUrl = currentStreamUrl,
        streamMimeType = currentStreamMimeType,
        streamName = state.currentStreamName,
        addonName = currentAddonName,
        videoHash = currentVideoHash,
        videoSize = currentVideoSize,
        requestHeaders = currentHeaders,
        responseHeaders = currentStreamResponseHeaders,
        playerEngine = currentInternalPlayerEngine.name,
        loading = loadingInput,
        positionMs = timeline.currentPosition.takeIf { it > 0L },
        durationMs = timeline.duration.takeIf { it > 0L },
        bufferedPositionMs = timeline.bufferedPosition.takeIf { it > 0L },
        selectedAudioTrack = audioTrack,
        selectedSubtitleTrack = subtitleTrack,
        isTorrentStream = isTorrentStream,
        playbackSettings = buildPlaybackIssuePlaybackSettingsInput(),
        playbackAnalytics = playbackAnalyticsInput
    )

    val requestVersion = playbackIssueReportRequestVersion.incrementAndGet()
    _uiState.update {
        it.copy(
            playbackIssueReportStatus = PlaybackIssueReportStatus.Sending,
            playbackIssueReportId = null,
            playbackIssueReportError = null
        )
    }
    scope.launch {
        val result = playbackIssueReportRepository.submit(input)
        _uiState.update { current ->
            if (playbackIssueReportRequestVersion.get() != requestVersion ||
                current.playbackIssueReportStatus != PlaybackIssueReportStatus.Sending
            ) {
                current
            } else {
                result.fold(
                    onSuccess = { reportId ->
                        current.copy(
                            playbackIssueReportStatus = PlaybackIssueReportStatus.Sent,
                            playbackIssueReportId = reportId,
                            playbackIssueReportError = null
                        )
                    },
                    onFailure = { error ->
                        current.copy(
                            playbackIssueReportStatus = PlaybackIssueReportStatus.Failed,
                            playbackIssueReportId = null,
                            playbackIssueReportError = error.message ?: "Unable to send report"
                        )
                    }
                )
            }
        }
    }
}

private fun PlayerRuntimeController.buildPlaybackIssuePlaybackSettingsInput(): PlaybackIssuePlaybackSettingsInput {
    val settings = currentPlayerSettingsForReport
    val state = _uiState.value
    val effectiveDecoderPriority = cachedDecoderPriority
    return PlaybackIssuePlaybackSettingsInput(
        playerPreference = settings.playerPreference.name,
        internalPlayerEngine = settings.internalPlayerEngine.name,
        resolvedInternalPlayerEngine = currentInternalPlayerEngine.name,
        autoSwitchInternalPlayerOnError = settings.autoSwitchInternalPlayerOnError,
        decoderPriority = settings.decoderPriority,
        decoderPriorityName = decoderPriorityReportName(settings.decoderPriority),
        effectiveDecoderPriority = effectiveDecoderPriority,
        effectiveDecoderPriorityName = decoderPriorityReportName(effectiveDecoderPriority),
        downmixEnabled = settings.downmixEnabled,
        audioOutputChannels = settings.audioOutputChannels.settingValue,
        maintainOriginalAudioOnDownmix = settings.maintainOriginalAudioOnDownmix,
        tunnelingEnabled = settings.tunnelingEnabled,
        tunnelingEffective = state.tunnelingEnabled,
        forceOpticalPassthrough = settings.forceOpticalPassthrough,
        skipSilence = settings.skipSilence,
        audioAmplificationDb = settings.audioAmplificationDb,
        centerMixLevelDb = settings.centerMixLevelDb,
        persistAudioAmplification = settings.persistAudioAmplification,
        rememberAudioDelayPerDevice = settings.rememberAudioDelayPerDevice,
        preferredAudioLanguage = settings.preferredAudioLanguage,
        secondaryPreferredAudioLanguage = settings.secondaryPreferredAudioLanguage,
        preferredSubtitleLanguage = settings.subtitleStyle.preferredLanguage,
        secondaryPreferredSubtitleLanguage = settings.subtitleStyle.secondaryPreferredLanguage,
        useForcedSubtitles = settings.subtitleStyle.useForcedSubtitles,
        showOnlyPreferredSubtitleLanguages = settings.subtitleStyle.showOnlyPreferredLanguages,
        useLibass = settings.useLibass,
        activePlayerUsesLibass = requestedUseLibassByUser && !isUsingMpvEngine(),
        libassRenderType = settings.libassRenderType.name,
        addonSubtitleStartupMode = "SIDECAR",
        externalPlayerForwardSubtitles = settings.externalPlayerForwardSubtitles,
        subtitleOrganizationMode = settings.subtitleOrganizationMode.name,
        loadingOverlayEnabled = settings.loadingOverlayEnabled,
        showPlayerLoadingStatus = settings.showPlayerLoadingStatus,
        playbackIssueReportsEnabled = settings.playbackIssueReportsEnabled,
        dv5ToDv81Enabled = settings.dv5ToDv81Enabled,
        dv7ToDv81PreserveMappingEnabled = settings.dv7ToDv81PreserveMappingEnabled,
        dv7HandlingMode = settings.dv7HandlingMode.name,
        dv7LibdoviModeOverride = settings.dv7LibdoviModeOverride,
        stripHdr10PlusSei = settings.stripHdr10PlusSei,
        mpvHardwareDecodeMode = settings.mpvHardwareDecodeMode.name,
        frameRateMatchingMode = settings.frameRateMatchingMode.name,
        resolutionMatchingEnabled = settings.resolutionMatchingEnabled,
        resizeMode = settings.resizeMode,
        aspectMode = state.aspectMode.name,
        bufferEngineEnabled = settings.bufferEngineEnabled,
        minBufferMs = settings.bufferSettings.minBufferMs,
        maxBufferMs = settings.bufferSettings.maxBufferMs,
        bufferForPlaybackMs = settings.bufferSettings.bufferForPlaybackMs,
        bufferForPlaybackAfterRebufferMs = settings.bufferSettings.bufferForPlaybackAfterRebufferMs,
        targetBufferSizeMb = settings.bufferSettings.targetBufferSizeMb,
        backBufferDurationMs = settings.bufferSettings.backBufferDurationMs,
        effectiveBackBufferDurationMs = effectiveBackBufferDurationMs,
        retainBackBufferFromKeyframe = settings.bufferSettings.retainBackBufferFromKeyframe,
        parallelNetworkEnabled = settings.parallelNetworkEnabled,
        bufferBudgetManaged = settings.bufferBudgetManaged,
        allowLargeTargetBuffer = settings.allowLargeTargetBuffer,
        vodCacheEnabled = settings.vodCacheEnabled,
        vodCacheSizeMode = settings.vodCacheSizeMode.name,
        vodCacheSizeMb = settings.vodCacheSizeMb,
        useParallelConnections = settings.useParallelConnections,
        parallelConnectionCount = settings.parallelConnectionCount,
        parallelChunkSizeKb = settings.parallelChunkSizeKb,
        enableHttp2 = false,
        nuvioPerformanceModeEnabled = settings.nuvioPerformanceModeEnabled,
        streamAutoPlayMode = settings.streamAutoPlayMode.name,
        streamAutoPlaySource = settings.streamAutoPlaySource.name,
        streamAutoPlayNextEpisodeEnabled = settings.streamAutoPlayNextEpisodeEnabled,
        streamAutoPlayPreferBingeGroupForNextEpisode = settings.streamAutoPlayPreferBingeGroupForNextEpisode,
        streamAutoPlayReuseBingeGroup = settings.streamAutoPlayReuseBingeGroup,
        streamAutoPlayTimeoutSeconds = settings.streamAutoPlayTimeoutSeconds,
        stillWatchingEnabled = settings.stillWatchingEnabled,
        stillWatchingEpisodeThreshold = settings.stillWatchingEpisodeThreshold,
        nextEpisodeThresholdMode = settings.nextEpisodeThresholdMode.name,
        nextEpisodeThresholdPercent = settings.nextEpisodeThresholdPercent,
        nextEpisodeThresholdMinutesBeforeEnd = settings.nextEpisodeThresholdMinutesBeforeEnd,
        streamReuseLastLinkEnabled = settings.streamReuseLastLinkEnabled,
        streamReuseLastLinkCacheHours = settings.streamReuseLastLinkCacheHours
    )
}

private fun decoderPriorityReportName(priority: Int): String =
    when (priority) {
        0 -> "DEVICE_ONLY"
        2 -> "PREFER_APP"
        else -> "PREFER_DEVICE"
    }

private fun List<TrackInfo>.reportTrackLabel(selectedIndex: Int): String? {
    val track = firstOrNull { it.index == selectedIndex } ?: getOrNull(selectedIndex) ?: return null
    return buildString {
        append(track.name)
        track.language?.takeIf { it.isNotBlank() }?.let { append(" | ").append(it) }
        track.codec?.takeIf { it.isNotBlank() }?.let { append(" | ").append(it) }
        track.channelCount?.let { append(" | ").append(it).append("ch") }
    }
}

private fun String.reportSafeHost(): String {
    return runCatching { Uri.parse(this).host ?: "unknown" }.getOrDefault("unknown")
}

internal fun PlayerRuntimeController.saveWatchProgressIfNeeded() {
    if (!hasRenderedFirstFrame) return
    // A live stream's position is no point to come back to: resuming there seeks past what the
    // stream holds and nothing plays
    if (_playbackTimeline.value.isLive) return
    val currentPosition = currentPlaybackPositionMs() ?: return
    val duration = getEffectiveDuration(currentPosition)
    // Don't save progress for very short streams (< 2:01) — these are
    // typically error/warning messages or "stream not ready" placeholders that
    // would incorrectly mark content as watched when the user exits.
    if (isShortPlaceholderDuration(duration)) return

    if (kotlin.math.abs(currentPosition - lastSavedPosition) >= saveThresholdMs) {
        lastSavedPosition = currentPosition
        saveWatchProgressInternal(currentPosition, duration, syncRemote = false)
    }
}

internal fun PlayerRuntimeController.saveWatchProgress(naturalEnd: Boolean = false) {
    if (!hasRenderedFirstFrame) return
    if (_playbackTimeline.value.isLive) return
    val currentPosition = currentPlaybackPositionMs() ?: return
    val duration = getEffectiveDuration(currentPosition)
    if (isShortPlaceholderDuration(duration)) return
    saveWatchProgressInternal(currentPosition, duration, naturalEnd = naturalEnd)
}

internal fun PlayerRuntimeController.getEffectiveDuration(position: Long): Long {
    val playerDuration = currentPlaybackDurationMs()
    val effectiveDuration = maxOf(playerDuration, lastKnownDuration)
    if (effectiveDuration <= 0L) return 0L

    val isEnded = if (isUsingMpvEngine()) {
        position >= (effectiveDuration - 500L)
    } else {
        _exoPlayer?.playbackState == Player.STATE_ENDED || exoEndOverrunHandled
    }
    if (!isEnded && effectiveDuration < position) return 0L

    return effectiveDuration
}

internal fun PlayerRuntimeController.isShortPlaceholderStream(): Boolean {
    val liveContent = _uiState.value.isLive ||
        _playbackTimeline.value.isLive ||
        LivePlaybackUiPolicy.isLiveContentType(contentType)
    if (liveContent) return false
    if (isUsingMpvEngine()) {
        val mpv = mpvView
        if (mpv != null && runCatching { mpv.isLiveStreamNow() }.getOrDefault(false)) return false
    } else {
        if (_exoPlayer?.isCurrentMediaItemLive == true) return false
    }
    val position = currentPlaybackPositionMs() ?: return false
    return isShortPlaceholderDuration(getEffectiveDuration(position))
}

/**
 * A manual pause while still buffering before the first frame sends no tracking Pause event, but
 * the Hue pending Start must still be cleared so the next play is not swallowed as a duplicate.
 */
internal fun PlayerRuntimeController.cancelPendingHueStartBeforeFirstFrame() {
    if (hasRenderedFirstFrame) return
    val target = activeAddonPlayerEventTarget ?: return
    huePlaybackCoordinator.onPlayerPause(
        huePlaybackKey(target.type, target.videoId),
        currentHuePlaybackContext()
    )
    lastAddonPlayerAction = null
}

/**
 * Handles a natural end-of-playback event for ExoPlayer / MPV.
 *
 * Short debrid placeholders and fatal-error states must not mark the episode
 * watched or trigger auto-play next.
 */
internal fun PlayerRuntimeController.handleNaturalPlaybackEnded() {
    if (returnToFeatureAfterExtraEnded()) return
    val position = currentPlaybackPositionMs() ?: 0L
    val duration = getEffectiveDuration(position)
    val hasFatalError = !_uiState.value.error.isNullOrBlank()
    if (!shouldTreatAsNaturalPlaybackCompletion(
            hasRenderedFirstFrame = hasRenderedFirstFrame,
            hasFatalError = hasFatalError,
            durationMs = duration
        )
    ) {
        Log.i(
            PlayerRuntimeController.TAG,
            "Ignoring non-natural ENDED: firstFrame=$hasRenderedFirstFrame " +
                "error=$hasFatalError durationMs=$duration positionMs=$position"
        )
        // Prevent PlayerScreen from dispatching onPlaybackEnded / next-episode navigation.
        _uiState.update { it.copy(playbackEnded = false) }
        nextEpisodeAutoPlayJob?.cancel()
        nextEpisodeAutoPlayJob = null
        return
    }

    emitAddonPlayerEvent(AddonPlayerAction.STOP)
    emitCompletionScrobbleStop(progressPercent = 100f)
    if (contentType.equals("cloud", ignoreCase = true)) {
        saveCloudLibraryProgress(position, duration, completed = true)
    } else {
        saveWatchProgress(naturalEnd = true)
    }
    resetPostPlayStateAfterPlaybackEnded()
}

/**
 * Cancels any in-flight next-episode auto-play / still-watching prompt when a
 * fatal player error is shown. Callers should also clear [PlayerUiState.playbackEnded]
 * and [PlayerUiState.postPlayMode] in the same state update as the error message.
 */
internal fun PlayerRuntimeController.cancelNextEpisodeAutoPlayOnFatalError() {
    nextEpisodeAutoPlayJob?.cancel()
    nextEpisodeAutoPlayJob = null
    stillWatchingPromptJob?.cancel()
    stillWatchingPromptJob = null
}

internal fun PlayerRuntimeController.currentWatchProgress(
    parentContentId: String,
    parentContentType: String,
    position: Long,
    duration: Long,
    lastWatched: Long
) = WatchProgress(
    contentId = parentContentId,
    contentType = parentContentType,
    name = contentName ?: title,
    poster = poster,
    backdrop = backdrop,
    logo = logo,
    videoId = currentVideoId ?: parentContentId,
    season = currentSeason,
    episode = currentEpisode,
    episodeTitle = currentEpisodeTitle,
    position = position,
    duration = duration,
    lastWatched = lastWatched
)

/**
 * @param naturalEnd the playback reached its end, which finishes it whatever bar the progress source
 * counts from: the trackers are told 100 there too.
 */
internal fun PlayerRuntimeController.saveWatchProgressInternal(
    position: Long,
    duration: Long,
    syncRemote: Boolean = true,
    naturalEnd: Boolean = false
) {
    // Another title of the disc, an extra, is not the item's progress.
    if (isPlayingDiscExtra()) return
    if (contentType.equals("cloud", ignoreCase = true)) {
        saveCloudLibraryProgress(position, duration, completed = false)
        return
    }
    val parentContentId = contentId?.takeIf { it.isNotEmpty() } ?: return
    val parentContentType = contentType?.takeIf { it.isNotEmpty() } ?: return

    if (position < 1000) return

    val fallbackPercent = if (duration <= 0L) 5f else null

    val progress = currentWatchProgress(parentContentId, parentContentType, position, duration, System.currentTimeMillis())
        .copy(progressPercent = fallbackPercent)
    // Past the app's own bar, a progress source that counts a watch only from a higher point decides
    // whether this stop finished the item: below its bar the source keeps a pause, and marking the
    // item watched here would show it watched next to the position the source offers to resume.
    // The marker is read now, on the player's thread.
    val asksSourceBar = !naturalEnd && progress.progressPercentage >= WatchProgress.COMPLETED_THRESHOLD
    val contentEndPercent = if (asksSourceBar) currentContentEndPercent() else null

    scope.launch(kotlinx.coroutines.NonCancellable) {
        try {
            val effectiveContentId = watchProgressRepository.normalizeParentContentId(
                parentContentId = progress.contentId,
                videoId = progress.videoId,
                profileId = profileId
            )
            // The bar travels on the row, so the repository's own completion check and a later read
            // of the saved row agree with the decision made here.
            val normalizedProgress = progress.copy(
                contentId = effectiveContentId,
                completionThresholdOverride = if (asksSourceBar) {
                    watchProgressRepository.sourceCompletionThreshold(contentEndPercent)
                } else {
                    null
                }
            )
            if (normalizedProgress.isCompleted()) {
                if (!hasMarkedCurrentEpisodeCompleted) {
                    hasMarkedCurrentEpisodeCompleted = true
                    watchProgressRepository.markAsCompleted(
                        normalizedProgress,
                        profileId = profileId,
                        broadcastTrackingHistory = false
                    )
                }
                runCatching { tvRecommendationManager.onProgressRemoved(normalizedProgress.contentId) }
            } else if (!hasMarkedCurrentEpisodeCompleted) {
                // Only save in-progress when the episode has not already been
                // marked as completed during this playback session.  After
                // natural playback completion the player can report stale
                // position/duration values (e.g. duration=0 → fallbackPercent=5)
                // which would overwrite the completed entry in the mutation
                // store and push an incorrect low-progress value to remote.
                watchProgressRepository.saveProgress(
                    normalizedProgress,
                    profileId = profileId,
                    syncRemote = syncRemote
                )
                runCatching { tvRecommendationManager.updateSingleWatchNextProgram(normalizedProgress) }
            }
        } catch (error: IOException) {
            Log.w(PlayerRuntimeController.TAG, "Watch progress could not be saved", error)
        }
    }
}

private fun PlayerRuntimeController.saveCloudLibraryProgress(
    position: Long,
    duration: Long,
    completed: Boolean
) {
    if (!completed && position < 1_000L) return
    val playbackContext = cloudPlaybackContext ?: return
    val file = playbackContext.fileForVideoId(currentVideoId) ?: return
    cloudPlaybackProgressStore.save(
        item = playbackContext.item,
        file = file,
        positionMs = position,
        durationMs = duration,
        completed = completed
    )
}

internal fun PlayerRuntimeController.currentPlaybackProgressPercent(): Float {
    if (!hasRenderedFirstFrame) return 0f
    val position = currentPlaybackPositionMs() ?: return 0f
    val duration = currentPlaybackDurationMs().takeIf { it > 0 } ?: lastKnownDuration
    if (duration <= 0L) return 0f
    return ((position.toFloat() / duration.toFloat()) * 100f).coerceIn(0f, 100f)
}

internal fun PlayerRuntimeController.refreshScrobbleItem() {
    currentScrobbleItem = buildScrobbleItem()
    hasSentScrobbleStartForCurrentItem = false
    hasRequestedScrobbleStartForCurrentItem = false
    hasSentStartAboveCompletionBarForCurrentItem = false
    scrobbleStartRequestGeneration++
    hasSentCompletionScrobbleForCurrentItem = false
    hasOpenedScrobbleSessionForCurrentItem = false
    scrobbleStartProgressPercent = null
    scrobblePlaybackId = System.nanoTime()
    logScrobbleDiagnostic("item_refreshed")
}

internal fun PlayerRuntimeController.buildScrobbleItem(): TrackingMediaReference? {
    val rawContentId = contentId ?: return null
    val isServerItem = ServerItemRef.isServerId(rawContentId)
    val parentMetaId = if (isServerItem) serverImdbId(rawContentId) ?: return null else rawContentId
    val reference = buildTrackingMediaReference(
        contentType = contentType ?: "movie",
        parentMetaId = parentMetaId,
        videoId = currentVideoId.takeUnless { isServerItem },
        title = contentName ?: title,
        releaseInfo = year,
        seasonNumber = currentSeason,
        episodeNumber = currentEpisode,
        episodeTitle = currentEpisodeTitle
    )
    return reference.takeIf { media ->
        media.hasResolvableIdentity &&
            (media.kind == TrackingMediaKind.MOVIE ||
                media.kind == TrackingMediaKind.ANIME ||
                media.episode != null)
    }
}

internal fun PlayerRuntimeController.emitAddonPlayerEvent(
    action: AddonPlayerAction,
    resend: Boolean = false,
    notifyHue: Boolean = true
) {
    val positionMs = currentPlaybackPositionMs() ?: 0L
    val durationMs = currentPlaybackDurationMs().takeIf { it > 0 } ?: lastKnownDuration
    val active = activeAddonPlayerEventTarget
    if (action == AddonPlayerAction.STOP) {
        if (notifyHue) hueCreditsNotifiedKey = null
        if (active == null) {
            if (notifyHue) huePlaybackCoordinator.onPlayerStop()
            return
        }
        activeAddonPlayerEventTarget = null
        lastAddonPlayerAction = null
        addonEventDispatcher.player(active, AddonPlayerAction.STOP, positionMs, durationMs)
        if (notifyHue) {
            huePlaybackCoordinator.onPlayerStop(huePlaybackKey(active.type, active.videoId))
        }
        return
    }
    if (isShortPlaceholderStream()) return
    val type = contentType ?: return
    val videoId = currentVideoId?.takeIf { it.isNotBlank() } ?: contentId ?: return
    val target = AddonPlayerEventTarget(type = type, videoId = videoId)
    if (active != null && active != target) {
        addonEventDispatcher.player(active, AddonPlayerAction.STOP, positionMs, durationMs)
        huePlaybackCoordinator.onPlayerStop(huePlaybackKey(active.type, active.videoId))
        hueCreditsNotifiedKey = null
        activeAddonPlayerEventTarget = null
        lastAddonPlayerAction = null
    }
    if (action == AddonPlayerAction.PAUSE && activeAddonPlayerEventTarget == null) return
    if (!resend && action == lastAddonPlayerAction && activeAddonPlayerEventTarget == target) return
    activeAddonPlayerEventTarget = target
    lastAddonPlayerAction = action
    addonEventDispatcher.player(target, action, positionMs, durationMs)
    if (!resend) {
        val key = huePlaybackKey(target.type, target.videoId)
        val context = HuePlaybackContext(
            type = target.type,
            durationMs = durationMs.coerceAtLeast(0L),
            season = currentSeason,
            episode = currentEpisode
        )
        when (action) {
            AddonPlayerAction.START -> huePlaybackCoordinator.onPlayerStart(
                key = key,
                firstFrameReady = hasRenderedFirstFrame,
                context = context
            )
            AddonPlayerAction.PAUSE -> huePlaybackCoordinator.onPlayerPause(key, context)
            AddonPlayerAction.STOP -> Unit
        }
    }
}

internal fun PlayerRuntimeController.currentHuePlaybackContext(): HuePlaybackContext? {
    val type = contentType ?: return null
    val durationMs = (currentPlaybackDurationMs().takeIf { it > 0L } ?: lastKnownDuration)
        .coerceAtLeast(0L)
    return HuePlaybackContext(
        type = type,
        durationMs = durationMs,
        season = currentSeason,
        episode = currentEpisode
    )
}

internal fun PlayerRuntimeController.emitScrobbleStart() {
    emitAddonPlayerEvent(AddonPlayerAction.START)
    logScrobbleDiagnostic("start_evaluated")
    if (isShortPlaceholderStream()) {
        logScrobbleDiagnostic("start_skipped", "reason=short_placeholder")
        return
    }
    if (isPlayingDiscExtra()) {
        logScrobbleDiagnostic("start_skipped", "reason=disc_extra")
        return
    }
    if (hasRequestedScrobbleStartForCurrentItem) {
        logScrobbleDiagnostic("start_skipped", "reason=already_requested")
        return
    }

    /*
     * A playback that resumes above the completion bar gets its start too, so the trackers that show
     * the user as watching can report it. That start opens nothing here (see
     * `emitScrobbleStartAboveCompletionBar`), as a sessionless report only the trackers that keep a
     * watching state of their own take. A tracker that records a watch on a stop would otherwise see
     * the same viewing both start and finish.
     */
    val currentProgress = currentPlaybackProgressPercent()
    if (currentProgress.toDouble() >= TRACKING_COMPLETION_BAR_PERCENT) {
        emitScrobbleStartAboveCompletionBar(currentProgress)
        return
    }
    // Under the bar again (a fresh playback, or one seeked back): the session below owns the item,
    // and a start already sent above the bar does not stand in its way.
    hasSentStartAboveCompletionBarForCurrentItem = false
    hasOpenedScrobbleSessionForCurrentItem = true
    scrobbleStartProgressPercent = currentProgress.toDouble()
    // A new stretch of playback starts here. A completion stop sent before it does not stand for
    // this one, so the stop that ends it may be reported again.
    // A completion stop the previous stretch reported does not belong to the session this start
    // opens: a new id keeps the tracker's collapse rule from dropping the stop that ends it.
    if (hasSentCompletionScrobbleForCurrentItem) {
        scrobblePlaybackId = System.nanoTime()
    }
    hasSentCompletionScrobbleForCurrentItem = false

    hasRequestedScrobbleStartForCurrentItem = true
    val requestGeneration = ++scrobbleStartRequestGeneration
    logScrobbleDiagnostic("start_queued", "requestGeneration=$requestGeneration")
    scope.launch {
        // Wait for the episode mapping to finish (with its own timeout) so that
        // the scrobble start is sent with the correct season/episode number.
        traktMappingJob?.join()
        currentScrobbleItem = buildScrobbleItem()
        val item = currentScrobbleItem
        if (item == null) {
            logScrobbleDiagnostic("start_cancelled", "reason=no_scrobble_item requestGeneration=$requestGeneration")
            return@launch
        }
        if (requestGeneration != scrobbleStartRequestGeneration || !hasRequestedScrobbleStartForCurrentItem) {
            logScrobbleDiagnostic("start_cancelled", "reason=stale_before_dispatch requestGeneration=$requestGeneration")
            return@launch
        }
        val progressPercent = currentPlaybackProgressPercent()
        logScrobbleDiagnostic("start_dispatching", "requestGeneration=$requestGeneration progress=$progressPercent")
        val failures = trackingScrobbleCoordinator.scrobble(
            action = TrackingScrobbleAction.START,
            event = TrackingScrobbleEvent(
                item,
                progressPercent.toDouble(),
                hasPlaybackSession = true,
                playbackId = scrobblePlaybackId
            )
        )
        logScrobbleDiagnostic(
            "start_dispatched",
            "requestGeneration=$requestGeneration failures=${failures.map { it.providerId.storageId }}"
        )
        if (requestGeneration != scrobbleStartRequestGeneration || !hasRequestedScrobbleStartForCurrentItem) {
            logScrobbleDiagnostic("start_not_recorded", "reason=stale_after_dispatch requestGeneration=$requestGeneration")
            return@launch
        }
        hasSentScrobbleStartForCurrentItem = true
        logScrobbleDiagnostic("start_recorded", "requestGeneration=$requestGeneration")
    }
}

/*
 * The start of a playback that begins above the completion bar.
 *
 * The trackers that keep a "watching now" state of their own want to hear about the playback
 * whatever position it starts from, so the start goes out here instead of being dropped. It opens
 * nothing locally: it never arms the pause and stop policy, which is what keeps every other event
 * exactly as it is for a playback that was already past the bar. It is marked sessionless, so only
 * the trackers that keep a watching state of their own take it.
 *
 * One start per playback stretch: the pause that ends it clears the mark, so the resume after the
 * pause reports the watching state again, and a seek back under the bar hands the item to the path
 * above.
 */
internal fun PlayerRuntimeController.emitScrobbleStartAboveCompletionBar(progressPercent: Float) {
    if (!shouldSendStartAboveCompletionBar(hasSentStartAboveCompletionBarForCurrentItem, progressPercent)) {
        logScrobbleDiagnostic("start_skipped", "reason=above_completion_already_sent progress=$progressPercent")
        return
    }
    hasSentStartAboveCompletionBarForCurrentItem = true
    scrobbleStartProgressPercent = progressPercent.toDouble()
    // The resume opens a new stretch of the same playback, so its stop may report the finish even
    // when an idle stop below the bar already latched one.
    hasSentCompletionScrobbleForCurrentItem = false
    logScrobbleDiagnostic("start_queued", "reason=above_completion progress=$progressPercent")
    scope.launch {
        // The episode mapping decides the season and episode number a start is sent with, the same
        // as on the way below the bar.
        traktMappingJob?.join()
        currentScrobbleItem = buildScrobbleItem()
        val item = currentScrobbleItem
        if (item == null) {
            hasSentStartAboveCompletionBarForCurrentItem = false
            logScrobbleDiagnostic("start_cancelled", "reason=above_completion_no_scrobble_item")
            return@launch
        }
        val failures = trackingScrobbleCoordinator.scrobble(
            action = TrackingScrobbleAction.START,
            event = TrackingScrobbleEvent(
                item,
                currentPlaybackProgressPercent().toDouble(),
                sessionless = true,
                playbackId = scrobblePlaybackId
            )
        )
        logScrobbleDiagnostic(
            "start_dispatched",
            "reason=above_completion failures=${failures.map { failure -> failure.providerId.storageId }}"
        )
    }
}

internal fun PlayerRuntimeController.emitScrobbleStop(progressPercent: Float? = null) {
    logScrobbleDiagnostic("stop_evaluated", "providedProgress=${progressPercent ?: "none"}")
    if (isShortPlaceholderStream()) {
        logScrobbleDiagnostic("stop_skipped", "reason=short_placeholder")
        return
    }
    if (isPlayingDiscExtra()) {
        logScrobbleDiagnostic("stop_skipped", "reason=disc_extra")
        return
    }
    val item = currentScrobbleItem
    if (item == null) {
        logScrobbleDiagnostic("stop_skipped", "reason=no_scrobble_item")
        return
    }

    val percent = progressPercent ?: currentPlaybackProgressPercent()
    if (!shouldSendStopScrobble(
            hasActiveScrobble = hasRequestedScrobbleStartForCurrentItem,
            hasStartAboveCompletionBar = hasSentStartAboveCompletionBarForCurrentItem,
            progressPercent = percent
        )
    ) {
        logScrobbleDiagnostic(
            "stop_skipped",
            "reason=policy active=$hasRequestedScrobbleStartForCurrentItem " +
                "aboveBar=$hasSentStartAboveCompletionBarForCurrentItem progress=$percent"
        )
        return
    }

    // A playback that never had a session of its own finishes a viewing the trackers counted already,
    // so only the ones that take sessionless reports hear its stop (see `isSessionlessStop`).
    val sessionless = isSessionlessStop(
        hasOpenedSession = hasOpenedScrobbleSessionForCurrentItem,
        hasActiveScrobble = hasRequestedScrobbleStartForCurrentItem,
        hasStartAboveCompletionBar = hasSentStartAboveCompletionBarForCurrentItem,
        progressPercent = percent
    )

    logScrobbleDiagnostic("stop_queued", "progress=$percent sessionless=$sessionless")
    scope.launch(kotlinx.coroutines.NonCancellable) {
        logScrobbleDiagnostic("stop_dispatching", "progress=$percent sessionless=$sessionless")
        val failures = trackingScrobbleCoordinator.scrobble(
            action = TrackingScrobbleAction.STOP,
            event = TrackingScrobbleEvent(
                item,
                percent.toDouble(),
                contentEndPercent = currentContentEndPercent(),
                sessionless = sessionless,
                hasPlaybackSession = hasOpenedScrobbleSessionForCurrentItem,
                startProgressPercent = scrobbleStartProgressPercent,
                playbackId = scrobblePlaybackId
            )
        )
        logScrobbleDiagnostic("stop_dispatched", "progress=$percent failures=${failures.map { it.providerId.storageId }}")
    }
    scrobbleStartRequestGeneration++
    hasRequestedScrobbleStartForCurrentItem = false
    hasSentScrobbleStartForCurrentItem = false
    hasSentStartAboveCompletionBarForCurrentItem = false
    logScrobbleDiagnostic("stop_state_reset", "progress=$percent")
}

internal fun PlayerRuntimeController.emitScrobblePause(progressPercent: Float? = null) {
    logScrobbleDiagnostic("pause_evaluated", "providedProgress=${progressPercent ?: "none"}")
    if (isShortPlaceholderStream()) {
        logScrobbleDiagnostic("pause_skipped", "reason=short_placeholder")
        return
    }
    if (isPlayingDiscExtra()) {
        logScrobbleDiagnostic("pause_skipped", "reason=disc_extra")
        return
    }
    val item = currentScrobbleItem
    if (item == null) {
        logScrobbleDiagnostic("pause_skipped", "reason=no_scrobble_item")
        return
    }

    val percent = progressPercent ?: currentPlaybackProgressPercent()
    if (!shouldSendPauseScrobble(
            hasActiveScrobble = hasRequestedScrobbleStartForCurrentItem,
            hasStartAboveCompletionBar = hasSentStartAboveCompletionBarForCurrentItem,
            progressPercent = percent
        )
    ) {
        logScrobbleDiagnostic(
            "pause_skipped",
            "reason=policy active=$hasRequestedScrobbleStartForCurrentItem " +
                "aboveBar=$hasSentStartAboveCompletionBarForCurrentItem progress=$percent"
        )
        return
    }
    // A pause for a playback no session owns: the tracker that took its start above the bar hears
    // where the user paused; the ones that would read the pause as a finished watch never see it.
    val sessionless = !hasRequestedScrobbleStartForCurrentItem &&
        hasSentStartAboveCompletionBarForCurrentItem
    logScrobbleDiagnostic("pause_queued", "progress=$percent sessionless=$sessionless")
    scope.launch(kotlinx.coroutines.NonCancellable) {
        logScrobbleDiagnostic("pause_dispatching", "progress=$percent sessionless=$sessionless")
        val failures = trackingScrobbleCoordinator.scrobble(
            action = TrackingScrobbleAction.PAUSE,
            event = TrackingScrobbleEvent(
                item,
                percent.toDouble(),
                contentEndPercent = currentContentEndPercent(),
                sessionless = sessionless,
                hasPlaybackSession = hasOpenedScrobbleSessionForCurrentItem,
                startProgressPercent = scrobbleStartProgressPercent,
                playbackId = scrobblePlaybackId
            )
        )
        logScrobbleDiagnostic("pause_dispatched", "progress=$percent failures=${failures.map { it.providerId.storageId }}")
    }
    scrobbleStartRequestGeneration++
    hasRequestedScrobbleStartForCurrentItem = false
    hasSentScrobbleStartForCurrentItem = false
    // The resume after this pause reports the watching state again: the start above the bar is no
    // longer standing for the playback, so the next one is sent.
    hasSentStartAboveCompletionBarForCurrentItem = false
    logScrobbleDiagnostic("pause_state_reset", "progress=$percent")
}

internal fun PlayerRuntimeController.emitCompletionScrobbleStop(progressPercent: Float) {
    if (progressPercent < TRACKING_COMPLETION_BAR_PERCENT || hasSentCompletionScrobbleForCurrentItem) return
    hasSentCompletionScrobbleForCurrentItem = true
    emitScrobbleStop(progressPercent = progressPercent)
}

internal fun PlayerRuntimeController.emitStopScrobbleForCurrentProgress(
    notifyHueStop: Boolean = true
) {
    emitAddonPlayerEvent(AddonPlayerAction.STOP, notifyHue = notifyHueStop)
    val progressPercent = currentPlaybackProgressPercent()
    if (!shouldSendStopScrobble(
            hasActiveScrobble = hasRequestedScrobbleStartForCurrentItem,
            hasStartAboveCompletionBar = hasSentStartAboveCompletionBarForCurrentItem,
            progressPercent = progressPercent
        )
    ) {
        logScrobbleDiagnostic(
            "stop_current_skipped",
            "reason=policy active=$hasRequestedScrobbleStartForCurrentItem " +
                "aboveBar=$hasSentStartAboveCompletionBarForCurrentItem progress=$progressPercent"
        )
        return
    }
    if (progressPercent < TRACKING_COMPLETION_BAR_PERCENT) {
        emitScrobbleStop(progressPercent = progressPercent)
        return
    }
    emitCompletionScrobbleStop(progressPercent = progressPercent)
}

internal fun PlayerRuntimeController.emitBackgroundStopScrobble() {
    emitCompletionScrobbleStop(progressPercent = currentPlaybackProgressPercent())
}

internal fun PlayerRuntimeController.emitPauseScrobbleForCurrentProgress() {
    emitAddonPlayerEvent(AddonPlayerAction.PAUSE)
    emitScrobblePause(progressPercent = currentPlaybackProgressPercent())
}

internal fun PlayerRuntimeController.emitSeekScrobbleRestart(progressPercent: Float) {
    if (progressPercent < 1f || progressPercent >= TRACKING_COMPLETION_BAR_PERCENT) return
    if (isShortPlaceholderStream()) return
    val item = currentScrobbleItem ?: return
    if (!hasRequestedScrobbleStartForCurrentItem) return
    scope.launch {
        trackingScrobbleCoordinator.scrobbleSeek(
            action = TrackingScrobbleAction.STOP,
            event = TrackingScrobbleEvent(
                item,
                progressPercent.toDouble(),
                contentEndPercent = currentContentEndPercent(),
                hasPlaybackSession = hasOpenedScrobbleSessionForCurrentItem,
                playbackId = scrobblePlaybackId
            )
        )
        if (isPlaybackCurrentlyPlaying()) {
            trackingScrobbleCoordinator.scrobbleSeek(
                action = TrackingScrobbleAction.START,
                event = TrackingScrobbleEvent(
                    item,
                    currentPlaybackProgressPercent().toDouble(),
                    contentEndPercent = currentContentEndPercent(),
                    hasPlaybackSession = hasOpenedScrobbleSessionForCurrentItem,
                    playbackId = scrobblePlaybackId
                )
            )
        }
    }
}

internal fun PlayerRuntimeController.flushPlaybackSnapshotForSwitchOrExit(
    notifyHueStop: Boolean = true
) {
    logScrobbleDiagnostic("flush_switch_or_exit")
    emitStopScrobbleForCurrentProgress(notifyHueStop = notifyHueStop)
    saveWatchProgress()
}

internal fun PlayerRuntimeController.logScrobbleDiagnostic(
    stage: String,
    detail: String = ""
) {
    val item = currentScrobbleItem?.scrobbleDiagnosticIdentity() ?: "media=none"
    Log.d(
        TRACKING_SCROBBLE_DIAGNOSTIC_TAG,
        "player stage=$stage engine=$currentInternalPlayerEngine uiPlaying=${_uiState.value.isPlaying} " +
            "requested=$hasRequestedScrobbleStartForCurrentItem sent=$hasSentScrobbleStartForCurrentItem " +
            "generation=$scrobbleStartRequestGeneration $item $detail".trim()
    )
}

internal fun PlayerRuntimeController.scheduleProgressSyncAfterSeek() {
    seekProgressSyncJob?.cancel()
    seekProgressSyncJob = scope.launch {
        delay(seekProgressSyncDebounceMs)
        saveWatchProgress()
        lastAddonPlayerAction?.let { action -> emitAddonPlayerEvent(action, resend = true) }

        val progressPercent = currentPlaybackProgressPercent()
        emitSeekScrobbleRestart(progressPercent = progressPercent)
    }
}

fun PlayerRuntimeController.scheduleHideControls() {
    hideControlsJob?.cancel()
    hideControlsJob = scope.launch {
        delay(3000)
        if (_uiState.value.isPlaying && !_uiState.value.showAudioOverlay &&
            !_uiState.value.showSubtitleOverlay && !_uiState.value.showSubtitleStylePanel &&
            !_uiState.value.showSpeedDialog && !_uiState.value.showMoreDialog &&
            !_uiState.value.showDiscTitlesDialog &&
            !_uiState.value.showSubtitleDelayOverlay &&
            !_uiState.value.showSubtitleTimingDialog &&
            !_uiState.value.showEpisodesPanel && !_uiState.value.showSourcesPanel &&
            !_uiState.value.showChaptersPanel &&
            !_uiState.value.showPartyPanel &&
            !_uiState.value.showStreamInfoOverlay) {
            _uiState.update { it.copy(showControls = false) }
        }
    }
}

internal fun PlayerRuntimeController.showSubtitleDelayOverlay() {
    hideControlsJob?.cancel()
    _uiState.update {
        it.copy(
            showControls = false,
            showSubtitleDelayOverlay = true,
            showAudioOverlay = false,
            showSubtitleOverlay = false,
            showSubtitleStylePanel = false,
            showSubtitleTimingDialog = false,
            showSpeedDialog = false
        )
    }
    scheduleHideSubtitleDelayOverlay()
}

internal fun PlayerRuntimeController.hideSubtitleDelayOverlay() {
    hideSubtitleDelayOverlayJob?.cancel()
    hideSubtitleDelayOverlayJob = null
    _uiState.update { it.copy(showSubtitleDelayOverlay = false) }
}

internal fun PlayerRuntimeController.adjustSubtitleDelay(deltaMs: Int) {
    adjustSubtitleDelay(deltaMs = deltaMs, showOverlay = true)
}

internal fun PlayerRuntimeController.adjustSubtitleDelay(deltaMs: Int, showOverlay: Boolean) {
    setSubtitleDelayMs(targetMs = _uiState.value.subtitleDelayMs + deltaMs, showOverlay = showOverlay)
}

internal fun PlayerRuntimeController.resetSubtitleDelay(showOverlay: Boolean = true) {
    setSubtitleDelayMs(targetMs = 0, showOverlay = showOverlay)
}

internal fun PlayerRuntimeController.setSubtitleDelayMs(targetMs: Int, showOverlay: Boolean = true) {
    val newDelayMs = targetMs.coerceIn(
        minimumValue = SUBTITLE_DELAY_MIN_MS,
        maximumValue = SUBTITLE_DELAY_MAX_MS
    )
    val currentState = _uiState.value
    val keepInlineInSubtitleOverlay = showOverlay && currentState.showSubtitleOverlay

    subtitleDelayUs.set(newDelayMs.toLong() * 1000L)
    // Propagate to libass so overlay and video effect paths also shift.
    _exoPlayer?.getAssHandlerCompat()?.let {
        it.subtitleDelayUs = newDelayMs.toLong() * 1000L + streamSubtitleDelayUs.get()
    }
    if (isUsingMpvEngine()) {
        mpvView?.setSubtitleDelayMs(mpvSubtitleDelayMs(newDelayMs))
    }
    if (showOverlay) {
        _uiState.update {
            it.copy(
                subtitleDelayMs = newDelayMs,
                showControls = if (keepInlineInSubtitleOverlay) it.showControls else false,
                showSubtitleDelayOverlay = if (keepInlineInSubtitleOverlay) false else true
            )
        }
    } else {
        hideSubtitleDelayOverlayJob?.cancel()
        _uiState.update {
            it.copy(
                subtitleDelayMs = newDelayMs,
                showSubtitleDelayOverlay = false
            )
        }
    }

    refreshActiveSubtitleTrackAfterTimingChange()
    // Remember the delay so it survives to the next session (issue #1063).
    persistTrackPreference()

    if (!showOverlay || keepInlineInSubtitleOverlay) {
        hideSubtitleDelayOverlayJob?.cancel()
        hideSubtitleDelayOverlayJob = null
    } else {
        scheduleHideSubtitleDelayOverlay()
    }
}

internal fun PlayerRuntimeController.scheduleHideSubtitleDelayOverlay() {
    hideSubtitleDelayOverlayJob?.cancel()
    hideSubtitleDelayOverlayJob = scope.launch {
        delay(SUBTITLE_DELAY_OVERLAY_TIMEOUT_MS)
        _uiState.update { it.copy(showSubtitleDelayOverlay = false) }
    }
}

internal fun PlayerRuntimeController.schedulePauseOverlay() {
    pauseOverlayJob?.cancel()

    if (!_uiState.value.pauseOverlayEnabled || !hasRenderedFirstFrame || !userPausedManually) {
        _uiState.update { it.copy(showPauseOverlay = false) }
        return
    }

    _uiState.update { it.copy(showPauseOverlay = false) }
    pauseOverlayJob = scope.launch {
        delay(pauseOverlayDelayMs)
        val s = _uiState.value
        val anyPanelOpen = s.showSubtitleOverlay || s.showSubtitleStylePanel ||
            s.showSpeedDialog || s.showMoreDialog || s.showDiscTitlesDialog || s.showEpisodesPanel ||
            s.showSourcesPanel || s.showChaptersPanel || s.showAudioOverlay || s.showStreamInfoOverlay ||
            s.showSubtitleTimingDialog || s.showSubtitleDelayOverlay || s.showPartyPanel
        if (!s.isPlaying && s.pauseOverlayEnabled && s.error == null && !anyPanelOpen) {
            _uiState.update { it.copy(showPauseOverlay = true, showControls = false) }
        }
    }
}

internal fun PlayerRuntimeController.cancelPauseOverlay() {
    pauseOverlayJob?.cancel()
    pauseOverlayJob = null
    _uiState.update { it.copy(showPauseOverlay = false) }
}

fun PlayerRuntimeController.onUserInteraction() {
    if (_uiState.value.showPauseOverlay) {
        cancelPauseOverlay()
        showControlsTemporarily()
    } else if (pauseOverlayJob != null && !_uiState.value.isPlaying && userPausedManually) {
        schedulePauseOverlay()
    }
}

fun PlayerRuntimeController.hideControls() {
    hideControlsJob?.cancel()
    _uiState.update { it.copy(showControls = false, showSeekOverlay = false, showMoreDialog = false) }
}

internal fun Player.isBufferingWithPlayIntent(): Boolean =
    playbackState == Player.STATE_BUFFERING && playWhenReady

fun PlayerRuntimeController.onEvent(
    event: PlayerEvent,
    showPlaybackControls: Boolean = true,
) {
    if (showPlaybackControls && event != PlayerEvent.OnParentalGuideHide) {
        onUserInteraction()
    }
    when (event) {
        PlayerEvent.OnPlayPause, is PlayerEvent.OnSetPlaybackPaused -> {
            val partyControlsLocked = isPartyControlLocked
            val usingMpv = isUsingMpvEngine()
            val player = _exoPlayer
            val bufferingWithPlayIntent = player?.isBufferingWithPlayIntent() == true
            val canPause = when {
                partyControlsLocked -> hasActivePlayIntent()
                usingMpv -> isPlaybackCurrentlyPlaying()
                else -> player?.isPlaying == true || bufferingWithPlayIntent
            }
            if (event is PlayerEvent.OnSetPlaybackPaused && event.paused != canPause) return

            if (partyControlsLocked) {
                toggleOwnPlayback()
                return
            }
            if (usingMpv) {
                if (canPause) {
                    userPausedManually = true
                    setPlaybackPaused(true)
                    stopProgressUpdates()
                    stopWatchProgressSaving()
                    emitPauseScrobbleForCurrentProgress()
                    // Same as Exo's pause: a paused player left alone can be killed by the system.
                    saveWatchProgress()
                    schedulePauseOverlay()
                } else {
                    userPausedManually = false
                    cancelPauseOverlay()
                    setPlaybackPaused(false)
                    startProgressUpdates()
                    startWatchProgressSaving()
                    scheduleHideControls()
                    emitScrobbleStart()
                }
                publishPartyPlayback(paused = canPause)
            } else if (player != null) {
                if (canPause) {
                    userPausedManually = true
                    player.pause()
                    cancelPendingHueStartBeforeFirstFrame()
                    if (bufferingWithPlayIntent && hasRenderedFirstFrame) {
                        emitPauseScrobbleForCurrentProgress()
                        saveWatchProgress()
                    }
                    schedulePauseOverlay()
                } else {
                    userPausedManually = false
                    cancelPauseOverlay()
                    player.play()
                }
                publishPartyPlayback(paused = !player.playWhenReady)
            }
            if (showPlaybackControls) showControlsTemporarily()
        }
        PlayerEvent.OnSeekForward -> {
            if (_playbackTimeline.value.isLive) return
            onEvent(PlayerEvent.OnSeekBy(deltaMs = PlayerScrubRates.STEP_SHORT_MS))
        }
        PlayerEvent.OnSeekBackward -> {
            if (_playbackTimeline.value.isLive) return
            onEvent(PlayerEvent.OnSeekBy(deltaMs = -PlayerScrubRates.STEP_SHORT_MS))
        }
        is PlayerEvent.OnSeekBy -> {
            if (_playbackTimeline.value.isLive) return
            pendingPreviewSeekPosition = null
            val current = currentPlaybackPositionMs() ?: 0L
            val maxDuration = currentPlaybackDurationMs().takeIf { it >= 0 } ?: Long.MAX_VALUE
            val requested = (current + event.deltaMs)
                .coerceAtLeast(0L)
                .coerceAtMost(maxDuration)
            val target = if (isPartyControlLocked) ownSeekTarget(requested) ?: return else requested
            val seekParameters = if (event.deltaMs < 0L) {
                SeekParameters.PREVIOUS_SYNC
            } else {
                SeekParameters.NEXT_SYNC
            }
            seekPlaybackTo(target, seekParameters)
            updatePlaybackTimeline(currentPosition = target)
            scheduleProgressSyncAfterSeek()
            publishPartyPlayback(positionMs = target)
            if (_uiState.value.showControls) {
                showControlsTemporarily()
            } else {
                showSeekOverlayTemporarily()
            }
        }
        is PlayerEvent.OnPreviewSeekBy -> {
            if (_playbackTimeline.value.isLive) return
            val maxDuration = currentPlaybackDurationMs().takeIf { it >= 0 } ?: Long.MAX_VALUE
            val basePosition = pendingPreviewSeekPosition ?: currentPlaybackPositionMs()?.coerceAtLeast(0L) ?: 0L
            val target = (basePosition + event.deltaMs)
                .coerceAtLeast(0L)
                .coerceAtMost(maxDuration)
            pendingPreviewSeekPosition = target
            updatePlaybackTimeline(currentPosition = target)
            if (_uiState.value.showControls) {
                showControlsTemporarily()
            } else {
                showSeekOverlayTemporarily()
            }
        }
        PlayerEvent.OnCommitPreviewSeek -> {
            if (_playbackTimeline.value.isLive) return
            val requested = pendingPreviewSeekPosition
            if (requested != null) {
                val target = if (isPartyControlLocked) ownSeekTarget(requested) else requested
                if (target == null) {
                    pendingPreviewSeekPosition = null
                    updatePlaybackTimeline(currentPosition = currentPlaybackPositionMs() ?: 0L)
                    return
                }
                seekPlaybackTo(target, SeekParameters.CLOSEST_SYNC)
                updatePlaybackTimeline(currentPosition = target)
                pendingPreviewSeekPosition = null
                scheduleProgressSyncAfterSeek()
                publishPartyPlayback(positionMs = target)
                if (_uiState.value.showControls) {
                    showControlsTemporarily()
                } else {
                    showSeekOverlayTemporarily()
                }
            }
        }
        is PlayerEvent.OnSeekTo -> {
            if (_playbackTimeline.value.isLive) return
            pendingPreviewSeekPosition = null
            val target = if (isPartyControlLocked) ownSeekTarget(event.position) ?: return else event.position
            seekPlaybackTo(target, SeekParameters.CLOSEST_SYNC)
            updatePlaybackTimeline(currentPosition = target)
            scheduleProgressSyncAfterSeek()
            publishPartyPlayback(positionMs = target)
            if (showPlaybackControls) {
                if (_uiState.value.showControls) {
                    showControlsTemporarily()
                } else {
                    showSeekOverlayTemporarily()
                }
            }
        }
        is PlayerEvent.OnSkipChapter -> {
            val chapters = _uiState.value.chapters
            if (chapters.isEmpty() || _playbackTimeline.value.isLive) return
            val position = pendingPreviewSeekPosition ?: currentPlaybackPositionMs() ?: return
            val target = if (event.forward) {
                PlayerChapters.nextStartMs(chapters, position)
            } else {
                PlayerChapters.previousStartMs(chapters, position)
            } ?: return
            seekToChapter(target)
        }
        PlayerEvent.OnShowChaptersPanel -> showChaptersPanel()
        PlayerEvent.OnDismissChaptersPanel -> dismissChaptersPanel()
        is PlayerEvent.OnSelectChapter -> {
            val chapter = _uiState.value.chapters.getOrNull(event.index) ?: return
            _uiState.update { it.copy(showChaptersPanel = false) }
            seekToChapter(chapter.startMs)
        }
        is PlayerEvent.OnSelectAudioTrack -> {
            logSwitchTrace(
                stage = "event-select-audio",
                message = "index=${event.index}"
            )
            if (_uiState.value.serverAudioTracks.isNotEmpty()) {
                selectServerAudio(event.index)
            } else {
                rememberAudioSelection(event.index)
                selectAudioTrack(event.index)
            }
            _uiState.update {
                it.copy(
                    showAudioOverlay = false,
                    showSubtitleDelayOverlay = false,
                    showSubtitleTimingDialog = false
                )
            }
        }
        is PlayerEvent.OnSetAudioDelayMs -> {
            applyAudioDelay(event.delayMs)
        }
        is PlayerEvent.OnSetAudioAmplificationDb -> {
            val clampedDb = event.db.coerceIn(AUDIO_AMPLIFICATION_MIN_DB, AUDIO_AMPLIFICATION_MAX_DB)
            applyAudioAmplification(clampedDb)
            if (_uiState.value.persistAudioAmplification) {
                scope.launch {
                    playerSettingsDataStore.setAudioAmplificationDb(clampedDb)
                }
            }
        }
        is PlayerEvent.OnSetPersistAudioAmplification -> {
            val currentDb = _uiState.value.audioAmplificationDb
            val currentCenterMixDb = _uiState.value.centerMixLevelDb
            _uiState.update { it.copy(persistAudioAmplification = event.enabled) }
            scope.launch {
                playerSettingsDataStore.setPersistAudioAmplification(
                    enabled = event.enabled,
                    dbToPersist = if (event.enabled) currentDb else null,
                    centerMixDbToPersist = if (event.enabled) currentCenterMixDb else null
                )
            }
        }
        is PlayerEvent.OnSetNightMode -> {
            applyNightMode(event.mode)
            scope.launch {
                playerSettingsDataStore.setNightMode(event.mode)
            }
        }
        is PlayerEvent.OnSetCenterMixLevelDb -> {
            val clampedDb = event.db.coerceIn(CENTER_MIX_LEVEL_MIN_DB, CENTER_MIX_LEVEL_MAX_DB)
            applyCenterMixLevel(clampedDb)
            if (_uiState.value.persistAudioAmplification) {
                scope.launch {
                    playerSettingsDataStore.setCenterMixLevelDb(clampedDb)
                }
            }
        }
        is PlayerEvent.OnSelectSubtitleTrack -> {
            logSwitchTrace(
                stage = "event-select-subtitle-internal",
                message = "index=${event.index}"
            )
            selectInternalSubtitleByUser(event.index)
            _uiState.update {
                it.copy(
                    showSubtitleOverlay = true,
                    showSubtitleStylePanel = false,
                    showSubtitleTimingDialog = false,
                    showSubtitleDelayOverlay = false,
                    showControls = true,
                    selectedAddonSubtitle = null
                )
            }
        }
        PlayerEvent.OnDisableSubtitles -> {
            logSwitchTrace(
                stage = "event-disable-subtitles",
                message = "selectedSubtitleIndex=${_uiState.value.selectedSubtitleTrackIndex}"
            )
            disableSubtitlesByUser()
            _uiState.update {
                it.copy(
                    showSubtitleOverlay = true,
                    showSubtitleStylePanel = false,
                    showSubtitleTimingDialog = false,
                    showSubtitleDelayOverlay = false,
                    showControls = true,
                    selectedAddonSubtitle = null,
                    selectedSubtitleTrackIndex = -1
                )
            }
        }
        is PlayerEvent.OnSelectAddonSubtitle -> {
            logSwitchTrace(
                stage = "event-select-subtitle-addon",
                message = "addonId=${event.subtitle.id} addonLang=${event.subtitle.lang} addonName=${event.subtitle.addonName}"
            )
            selectAddonSubtitleByUser(event.subtitle)
            _uiState.update {
                it.copy(
                    showSubtitleOverlay = true,
                    showSubtitleStylePanel = false,
                    showSubtitleTimingDialog = false,
                    showSubtitleDelayOverlay = false,
                    showControls = true
                )
            }
        }
        is PlayerEvent.OnSetPlaybackSpeed -> {
            if (partyBlocksControl()) return
            partyRateNudge = null
            if (isUsingMpvEngine()) {
                setPlaybackSpeedInternal(event.speed)
            } else {
                _exoPlayer?.let { player ->
                    player.setPlaybackSpeed(event.speed)
                    player.trackSelectionParameters = player.trackSelectionParameters
                        .buildUpon()
                        .build()
                }
            }
            _uiState.update {
                it.copy(
                    playbackSpeed = event.speed,
                    showSpeedDialog = false,
                    showSubtitleTimingDialog = false,
                    showSubtitleDelayOverlay = false
                )
            }
            contentId?.takeIf { it.isNotBlank() }?.let { id ->
                scope.launch { trackPreferenceDataStore.savePlaybackSpeed(id, event.speed) }
            }
            publishPartyPlayback(rate = event.speed)
        }
        PlayerEvent.OnToggleControls -> {
            if (_uiState.value.showSubtitleTimingDialog) {
                dismissSubtitleTimingDialog()
            }
            if (_uiState.value.showSubtitleDelayOverlay) {
                hideSubtitleDelayOverlay()
            }
            val shouldShowControls = !_uiState.value.showControls
            _uiState.update {
                it.copy(
                    showControls = shouldShowControls,
                    showSeekOverlay = false,
                    showMoreDialog = if (shouldShowControls) it.showMoreDialog else false
                )
            }
            if (shouldShowControls) {
                scheduleHideControls()
            }
        }
        PlayerEvent.OnShowAudioOverlay -> {
            _uiState.update {
                it.copy(
                    showAudioOverlay = true,
                    showSubtitleOverlay = false,
                    showSubtitleStylePanel = false,
                    showMoreDialog = false,
                    showSubtitleTimingDialog = false,
                    showSubtitleDelayOverlay = false,
                    showControls = true
                )
            }
        }
        PlayerEvent.OnToggleSubtitles -> toggleSubtitlesFromControls()
        PlayerEvent.OnOpenSubtitleSyncPanel -> openSubtitleSyncPanel()
        PlayerEvent.OnDismissSubtitleSyncPanel -> _uiState.update { it.copy(subtitleSyncPanel = null) }
        is PlayerEvent.OnApplySubtitleSyncAction -> applySubtitleSyncAction(event.action)
        PlayerEvent.OnShowSubtitleOverlay -> {
            _uiState.update {
                it.copy(
                    subtitleSyncPanel = null,
                    showSubtitleOverlay = true,
                    showAudioOverlay = false,
                    showSubtitleStylePanel = false,
                    showMoreDialog = false,
                    showSubtitleTimingDialog = false,
                    showSubtitleDelayOverlay = false,
                    showControls = true
                )
            }
        }
        PlayerEvent.OnOpenSubtitleStylePanel -> {
            _uiState.update {
                it.copy(
                    showSubtitleOverlay = false,
                    showSubtitleStylePanel = true,
                    showMoreDialog = false,
                    showSubtitleTimingDialog = false,
                    showSubtitleDelayOverlay = false,
                    showControls = true
                )
            }
        }
        PlayerEvent.OnDismissSubtitleStylePanel -> {
            _uiState.update { it.copy(showSubtitleStylePanel = false) }
            scheduleHideControls()
        }
        PlayerEvent.OnShowSubtitleTimingDialog -> {
            showSubtitleTimingDialog()
        }
        PlayerEvent.OnDismissSubtitleTimingDialog -> {
            dismissSubtitleTimingDialog()
        }
        PlayerEvent.OnCaptureSubtitleAutoSyncTime -> {
            captureSubtitleAutoSyncTime()
        }
        is PlayerEvent.OnApplySubtitleAutoSyncCue -> {
            invalidateAutomaticSubtitleSyncUserIntent() // AutoSync hook
            applySubtitleAutoSyncCue(event.cueStartTimeMs)
        }
        PlayerEvent.OnReloadSubtitleAutoSyncCues -> {
            reloadSubtitleAutoSyncCues()
        }
        PlayerEvent.OnShowSubtitleDelayOverlay -> {
            showSubtitleDelayOverlay()
        }
        PlayerEvent.OnHideSubtitleDelayOverlay -> {
            hideSubtitleDelayOverlay()
        }
        is PlayerEvent.OnAdjustSubtitleDelay -> {
            invalidateAutomaticSubtitleSyncUserIntent() // AutoSync hook
            adjustSubtitleDelay(event.deltaMs, event.showOverlay)
        }
        is PlayerEvent.OnResetSubtitleDelay -> {
            invalidateAutomaticSubtitleSyncUserIntent() // AutoSync hook
            resetSubtitleDelay(event.showOverlay)
        }
        PlayerEvent.OnShowSpeedDialog -> {
            val state = _uiState.value
            if (state.tunnelingEnabled) {
                _uiState.update {
                    it.copy(
                        showAspectRatioIndicator = true,
                        aspectRatioIndicatorText = context.getString(R.string.player_aspect_tunneling_unavailable)
                    )
                }
                hideAspectRatioIndicatorJob?.cancel()
                hideAspectRatioIndicatorJob = scope.launch {
                    delay(1500)
                    _uiState.update { it.copy(showAspectRatioIndicator = false) }
                }
                return
            }
            _uiState.update {
                it.copy(
                    showSpeedDialog = true,
                    showAudioOverlay = false,
                    showSubtitleOverlay = false,
                    showSubtitleStylePanel = false,
                    showMoreDialog = false,
                    showSubtitleTimingDialog = false,
                    showSubtitleDelayOverlay = false,
                    showControls = true
                )
            }
        }
        PlayerEvent.OnShowMoreDialog -> {
            _uiState.update {
                it.copy(
                    showMoreDialog = true,
                    showAudioOverlay = false,
                    showSubtitleOverlay = false,
                    showSubtitleStylePanel = false,
                    showSubtitleTimingDialog = false,
                    showSubtitleDelayOverlay = false,
                    showSpeedDialog = false,
                    showControls = true
                )
            }
        }
        PlayerEvent.OnDismissMoreDialog -> {
            _uiState.update { it.copy(showMoreDialog = false) }
            scheduleHideControls()
        }
        PlayerEvent.OnShowEpisodesPanel -> {
            showEpisodesPanel()
        }
        PlayerEvent.OnDismissEpisodesPanel -> {
            dismissEpisodesPanel()
        }
        PlayerEvent.OnBackFromEpisodeStreams -> {
            _uiState.update {
                it.copy(
                    showEpisodeStreams = false,
                    isLoadingEpisodeStreams = false
                )
            }
        }
        is PlayerEvent.OnEpisodeSeasonSelected -> {
            selectEpisodesSeason(event.season)
        }
        is PlayerEvent.OnEpisodeSelected -> {
            loadStreamsForEpisode(
                video = event.video,
                forceRefresh = false,
                manualSelection = event.manualSelection
            )
        }
        PlayerEvent.OnReloadEpisodeStreams -> {
            reloadEpisodeStreams()
        }
        is PlayerEvent.OnEpisodeAddonFilterSelected -> {
            filterEpisodeStreamsByAddon(event.addonName)
        }
        is PlayerEvent.OnEpisodeStreamSelected -> {
            switchToEpisodeStream(event.stream)
        }
        PlayerEvent.OnShowSourcesPanel -> {
            showSourcesPanel()
        }
        PlayerEvent.OnDismissSourcesPanel -> {
            dismissSourcesPanel()
        }
        PlayerEvent.OnShowPartyPanel -> {
            showPartyPanel()
        }
        PlayerEvent.OnDismissPartyPanel -> {
            dismissPartyPanel()
        }
        PlayerEvent.OnReloadSourceStreams -> {
            loadSourceStreams(forceRefresh = true)
        }
        is PlayerEvent.OnSourceAddonFilterSelected -> {
            filterSourceStreamsByAddon(event.addonName)
        }
        is PlayerEvent.OnSourceStreamSelected -> {
            beginStreamFallbackSession(event.stream, _uiState.value.sourceFilteredStreams.ifEmpty { _uiState.value.sourceAllStreams })
            switchToSourceStream(event.stream)
        }
        PlayerEvent.OnDismissTransientOverlay -> {
            _uiState.update {
                it.copy(
                    showAudioOverlay = false,
                    showSubtitleOverlay = false,
                    subtitleSyncPanel = null,
                    showSubtitleStylePanel = false,
                    showSubtitleTimingDialog = false,
                    showSpeedDialog = false,
                    showDiscTitlesDialog = false,
                    showSubtitleDelayOverlay = false,
                    showMoreDialog = false
                )
            }
            scheduleHideControls()
        }
        PlayerEvent.OnShowDiscTitles -> {
            _uiState.update {
                it.copy(
                    showDiscTitlesDialog = true,
                    showMoreDialog = false,
                    showControls = true
                )
            }
            loadDiscTitleLanguages()
        }
        is PlayerEvent.OnSelectDiscTitle -> selectDiscTitle(event.name)
        PlayerEvent.OnRetry -> {
            cancelStreamFallback()
            hasRenderedFirstFrame = false
            endDetectionArmed = false
            mpvEofSeenClear = false
            exoEndOverrunHandled = false
            hasRetriedCurrentStreamAfter416 = false
            playbackIssueReportRequestVersion.incrementAndGet()
            resetErrorRetryState()
            lastPlaybackIssueError = null
            clearPendingEngineSwitchTrackPreference()
            resetPostPlayOverlayState(clearEpisode = false)
            _uiState.update { state ->
                state.copy(
                    error = null,
                    playbackIssueReportStatus = PlaybackIssueReportStatus.Idle,
                    playbackIssueReportId = null,
                    playbackIssueReportError = null,
                    loadingIssueReportVisible = false,
                    loadingIssueElapsedMs = 0L,
                    showLoadingOverlay = state.loadingOverlayEnabled,
                    showSubtitleTimingDialog = false,
                    showSubtitleDelayOverlay = false
                )
            }
            if (isTorrentStream && currentInfoHash != null) {
                releasePlayer(flushPlaybackState = true, notifyHueStop = false)
                stopTorrentStream()
                launchTorrentSourceStream(
                    stream = com.nuvio.tv.domain.model.Stream(
                        name = _uiState.value.currentStreamName,
                        title = null,
                        description = null,
                        url = null,
                        ytId = null,
                        infoHash = currentInfoHash,
                        fileIdx = currentFileIdx,
                        externalUrl = null,
                        behaviorHints = null,
                        addonName = currentAddonName ?: "",
                        addonLogo = currentAddonLogo
                    ),
                    infoHash = currentInfoHash!!,
                    loadSavedProgress = true
                )
            } else {
                releasePlayer(flushPlaybackState = true, notifyHueStop = false)
                reinitializeCurrentStream()
            }
        }
        PlayerEvent.OnReportPlaybackIssue -> {
            submitPlaybackIssueReport()
        }
        PlayerEvent.OnParentalGuideHide -> {
            _uiState.update { it.copy(showParentalGuide = false) }
        }
        PlayerEvent.OnToggleTorrentStats -> {
            _uiState.update { it.copy(showTorrentStats = !it.showTorrentStats) }
        }
        is PlayerEvent.OnShowDisplayModeInfo -> {
            _uiState.update {
                it.copy(
                    displayModeInfo = event.info,
                    showDisplayModeInfo = true
                )
            }
        }
        PlayerEvent.OnHideDisplayModeInfo -> {
            _uiState.update { it.copy(showDisplayModeInfo = false) }
        }
        PlayerEvent.OnDismissPauseOverlay -> {
            cancelPauseOverlay()
        }
        PlayerEvent.OnSkipIntro -> {
            skipActiveInterval()
        }
        PlayerEvent.OnDismissSkipIntro -> {
            _uiState.update { it.copy(skipIntervalDismissed = true) }
        }
        PlayerEvent.OnPlayNextEpisode -> {
            playNextEpisode(userInitiated = true)
        }
        PlayerEvent.OnDismissNextEpisodeCard -> {
            nextEpisodeAutoPlayJob?.cancel()
            nextEpisodeAutoPlayJob = null
            _uiState.update {
                it.copy(
                    postPlayMode = null,
                    postPlayDismissedForCurrentEpisode = true,
                )
            }
        }
        PlayerEvent.OnStillWatchingContinue -> onStillWatchingContinue()
        PlayerEvent.OnDismissStillWatchingPrompt -> onDismissStillWatchingPrompt()
        is PlayerEvent.OnSetSubtitleSize -> {
            val ass = _uiState.value.isAssSubtitleStyleActive
            scope.launch { playerSettingsDataStore.setSubtitleSize(event.size, ass = ass) }
        }
        is PlayerEvent.OnSetSubtitleHdrBrightness -> {
            scope.launch { playerSettingsDataStore.setSubtitleHdrBrightness(event.brightness) }
        }
        is PlayerEvent.OnSetSubtitleTextColor -> {
            val editingHdr = _uiState.value.isEditingHdrSubtitleStyle
            val ass = _uiState.value.isAssSubtitleStyleActive
            scope.launch {
                if (editingHdr) {
                    playerSettingsDataStore.setSubtitleHdrTextColor(event.color)
                } else {
                    playerSettingsDataStore.setSubtitleTextColor(event.color, ass = ass)
                }
            }
        }
        is PlayerEvent.OnSetSubtitleBold -> {
            val ass = _uiState.value.isAssSubtitleStyleActive
            scope.launch { playerSettingsDataStore.setSubtitleBold(event.bold, ass = ass) }
        }
        is PlayerEvent.OnSetSubtitleOutlineEnabled -> {
            val ass = _uiState.value.isAssSubtitleStyleActive
            scope.launch { playerSettingsDataStore.setSubtitleOutlineEnabled(event.enabled, ass = ass) }
        }
        is PlayerEvent.OnSetSubtitleOutlineColor -> {
            val ass = _uiState.value.isAssSubtitleStyleActive
            scope.launch { playerSettingsDataStore.setSubtitleOutlineColor(event.color, ass = ass) }
        }
        is PlayerEvent.OnSetSubtitleVerticalOffset -> {
            val ass = _uiState.value.isAssSubtitleStyleActive
            scope.launch { playerSettingsDataStore.setSubtitleVerticalOffset(event.offset, ass = ass) }
        }
        is PlayerEvent.OnSetSubtitleFont -> {
            val ass = _uiState.value.isAssSubtitleStyleActive
            scope.launch { playerSettingsDataStore.setSubtitleFontId(event.fontId, ass = ass) }
        }
        is PlayerEvent.OnSetSubtitleBackgroundColor -> {
            val ass = _uiState.value.isAssSubtitleStyleActive
            scope.launch { playerSettingsDataStore.setSubtitleBackgroundColor(event.color, ass = ass) }
        }
        is PlayerEvent.OnSetSubtitleBackgroundRadius -> {
            val ass = _uiState.value.isAssSubtitleStyleActive
            scope.launch { playerSettingsDataStore.setSubtitleBackgroundRadius(event.radius, ass = ass) }
        }
        is PlayerEvent.OnSetSubtitleShadowEnabled -> {
            val ass = _uiState.value.isAssSubtitleStyleActive
            scope.launch { playerSettingsDataStore.setSubtitleShadowEnabled(event.enabled, ass = ass) }
        }
        is PlayerEvent.OnSetSubtitleShadowOpacity -> {
            val ass = _uiState.value.isAssSubtitleStyleActive
            scope.launch { playerSettingsDataStore.setSubtitleShadowOpacity(event.opacity, ass = ass) }
        }
        is PlayerEvent.OnSetSubtitleShadowSize -> {
            val ass = _uiState.value.isAssSubtitleStyleActive
            scope.launch { playerSettingsDataStore.setSubtitleShadowSize(event.size, ass = ass) }
        }
        is PlayerEvent.OnSetSubtitleCustomizeAss -> {
            scope.launch { playerSettingsDataStore.setSubtitleCustomizeAss(event.enabled) }
        }
        PlayerEvent.OnResetSubtitleDefaults -> {
            val editingHdr = _uiState.value.isEditingHdrSubtitleStyle
            val ass = _uiState.value.isAssSubtitleStyleActive
            scope.launch {
                if (ass) {
                    playerSettingsDataStore.resetAssSubtitleAppearance()
                } else {
                    playerSettingsDataStore.resetSubtitleAppearance(resetHdrText = editingHdr)
                }
            }
        }
        PlayerEvent.OnToggleAspectRatio -> {
            val state = _uiState.value
            if (state.tunnelingEnabled) {
                val fill = !state.tunneledSurfaceFill
                val label = PlayerDisplayModeUtils.resizeModeLabel(
                    PlayerDisplayModeUtils.exoSurfaceResizeMode(
                        tunnelingEnabled = true,
                        tunneledSurfaceFill = fill
                    ),
                    context
                )
                Log.d(
                    PlayerRuntimeController.TAG,
                    "Tunneled surface resize toggled: fill=$fill ($label)"
                )
                _uiState.update {
                    it.copy(
                        tunneledSurfaceFill = fill,
                        showAspectRatioIndicator = true,
                        aspectRatioIndicatorText = label
                    )
                }
                scope.launch {
                    deviceLocalPlayerPreferences.setTunneledSurfaceFill(fill)
                }
                hideAspectRatioIndicatorJob?.cancel()
                hideAspectRatioIndicatorJob = scope.launch {
                    delay(1500)
                    _uiState.update { it.copy(showAspectRatioIndicator = false) }
                }
                return
            }
            val newMode = nextAspectMode(state.aspectMode)
            val label = aspectModeLabel(newMode, context::getString)
            Log.d(PlayerRuntimeController.TAG, "Aspect mode toggled by user: ${state.aspectMode} -> $newMode ($label)")
            _uiState.update {
                it.copy(
                    aspectMode = newMode,
                    showAspectRatioIndicator = true,
                    aspectRatioIndicatorText = label
                )
            }
            scope.launch {
                Log.d(PlayerRuntimeController.TAG, "Persisting aspect mode: $newMode")
                deviceLocalPlayerPreferences.setAspectMode(newMode)
            }
            hideAspectRatioIndicatorJob?.cancel()
            hideAspectRatioIndicatorJob = scope.launch {
                delay(1500)
                _uiState.update { it.copy(showAspectRatioIndicator = false) }
            }
        }
        PlayerEvent.OnSwitchInternalPlayerEngine -> {
            logSwitchTrace(
                stage = "event-switch-engine",
                message = "requestedByUser=true"
            )
            switchInternalPlayerEngineManually()
        }
        PlayerEvent.OnSwitchToMpvPlayer -> {
            logSwitchTrace(
                stage = "event-switch-to-mpv",
                message = "requestedByUser=true"
            )
            switchToInternalPlayerEngine(InternalPlayerEngine.MVP_PLAYER, reason = "user-error-dialog-switch-to-mpv")
        }
        PlayerEvent.OnPlayWithoutAudio -> {
            _uiState.update {
                it.copy(
                    canPlayWithoutAudio = false,
                    error = null,
                    isBuffering = true,
                    showLoadingOverlay = true,
                    showPauseOverlay = false
                )
            }
            pendingAudioPcmFallbackRebuild = true
            audioDisabledForcedStreamUrls.add(currentStreamUrl)
            retryCurrentStreamWithAudioDisabled(
                _exoPlayer?.currentPosition ?: _playbackTimeline.value.currentPosition
            )
        }
        PlayerEvent.OnShowStreamInfo -> {
            val info = buildStreamInfoData()
            _uiState.update {
                it.copy(
                    showStreamInfoOverlay = true,
                    streamInfoData = info,
                    showControls = true
                )
            }
        }
        PlayerEvent.OnDismissStreamInfo -> {
            _uiState.update { it.copy(showStreamInfoOverlay = false) }
        }
        PlayerEvent.OnTogglePlayerStatsHud -> {
            val currentState = _uiState.value
            if (currentState.playerStatsHudButtonAvailable) {
                val newActive = !currentState.playerStatsHudEnabled
                scope.launch {
                    deviceLocalPlayerPreferences.setPlayerStatsHudActive(newActive)
                }
            }
        }
    }
}

internal fun PlayerRuntimeController.buildStreamInfoData(): StreamInfoData {
    val state = _uiState.value
    val selectedAudio = state.audioTracks.firstOrNull { it.isSelected }
    val selectedSubtitle = state.subtitleTracks.firstOrNull { it.isSelected }
    val addonSub = state.selectedAddonSubtitle

    val activeVideoFormat = _exoPlayer?.videoFormat
    val matchedFormat = _exoPlayer?.currentTracks?.groups
        ?.firstOrNull { it.type == androidx.media3.common.C.TRACK_TYPE_VIDEO && it.isSelected }
        ?.let { group ->
            (0 until group.length)
                .map { group.getTrackFormat(it) }
                .firstOrNull { it.id == activeVideoFormat?.id || (it.bitrate > 0 && it.bitrate == activeVideoFormat?.bitrate) }
        }

    val videoWidth = matchedFormat?.width?.takeIf { it > 0 } ?: activeVideoFormat?.width?.takeIf { it > 0 } ?: currentVideoWidth
    val videoHeight = matchedFormat?.height?.takeIf { it > 0 } ?: activeVideoFormat?.height?.takeIf { it > 0 } ?: currentVideoHeight
    val videoBitrate = activeVideoFormat?.bitrate?.takeIf { it > 0 } ?: currentVideoBitrate
    val videoCodec = activeVideoFormat?.let { format ->
        CustomDefaultTrackNameProvider.resolveCodecName(format.sampleMimeType, format.codecs)
    } ?: currentVideoCodec
    val videoDolbyVisionInfo = if (currentInternalPlayerEngine == InternalPlayerEngine.EXOPLAYER) {
        val effectiveMime = activeVideoFormat?.sampleMimeType ?: currentVideoTrackMimeType
        val effectiveCodecs = activeVideoFormat?.codecs ?: currentVideoTrackCodecs
        val effectiveColorTransfer =
            activeVideoFormat?.colorInfo?.colorTransfer ?: currentVideoTrackColorTransfer
        DolbyVisionMetadataFormatter.formatStreamInfoLabel(
            rpuMetadata = DolbyVisionConversionStats.getLastRpuMetadata(),
            sourceProfile = DolbyVisionConversionStats.getLastSourceProfile(),
            blSignalCompatibilityId = DolbyVisionConversionStats.getLastBlSignalCompatibilityId(),
            activeVideoMimeType = effectiveMime,
            activeVideoCodecs = effectiveCodecs,
            colorTransfer = effectiveColorTransfer,
            convertedToDv81 = DoviBridge.getConversionSuccessCount() > 0L ||
                DolbyVisionConversionStats.getCodecStringRewriteCount() > 0L,
            playingBaseLayerFallback = isMapDv7ToHevcActiveForCurrentPlayback,
            conversionMode = DolbyVisionConversionStats.getLastSelectedConversionMode(),
            activeVideoDecoderName = currentVideoDecoderName
        )
    } else {
        null
    }

    return StreamInfoData(
        addonName = currentAddonName,
        addonLogo = currentAddonLogo,
        streamName = state.currentStreamName,
        streamDescription = currentStreamDescription,
        filename = currentFilename,
        fileSize = currentVideoSize,
        videoCodec = videoCodec,
        videoDolbyVisionInfo = videoDolbyVisionInfo,
        videoWidth = videoWidth,
        videoHeight = videoHeight,
        videoFrameRate = state.detectedFrameRate.takeIf { it > 0f },
        videoBitrate = videoBitrate,
        fileBitrate = PlayerBitrateEstimator.fileBitrateBps(
            currentVideoSize,
            playbackTimeline.value.duration
        ),
        audioCodec = selectedAudio?.codec,
        audioChannels = selectedAudio?.channelCount?.let {
            CustomDefaultTrackNameProvider.getChannelLayoutName(it)
        },
        audioSampleRate = selectedAudio?.sampleRate,
        audioLanguage = selectedAudio?.language,
        subtitleName = selectedSubtitle?.name ?: addonSub?.lang,
        subtitleCodec = selectedSubtitle?.codec,
        subtitleLanguage = selectedSubtitle?.language ?: addonSub?.lang,
        subtitleSource = when {
            addonSub != null -> context.getString(R.string.stream_info_subtitle_source_addon)
            selectedSubtitle != null -> context.getString(R.string.stream_info_subtitle_source_embedded)
            else -> null
        },
        playerEngine = when (currentInternalPlayerEngine) {
            com.nuvio.tv.data.local.InternalPlayerEngine.EXOPLAYER -> context.getString(R.string.playback_engine_exoplayer)
            com.nuvio.tv.data.local.InternalPlayerEngine.MVP_PLAYER -> context.getString(R.string.playback_engine_mvplayer)
            com.nuvio.tv.data.local.InternalPlayerEngine.AUTO -> null
        },
        serverPlayback = serverPlaybackSummary()
    )
}

private fun String.safePlaybackEventsHost(): String {
    return runCatching {
        Uri.parse(this).host ?: substringBefore("://").takeIf { it.isNotBlank() } ?: "unknown"
    }.getOrDefault("unknown")
}

private fun formatTorrentSpeed(context: android.content.Context, bytesPerSec: Long): String {
    return when {
        bytesPerSec >= 1_048_576 -> context.getString(R.string.unit_speed_mb_s, String.format("%.1f", bytesPerSec / 1_048_576.0))
        bytesPerSec >= 1_024 -> context.getString(R.string.unit_speed_kb_s, String.format("%.0f", bytesPerSec / 1_024.0))
        else -> context.getString(R.string.unit_speed_b_s, bytesPerSec)
    }
}
