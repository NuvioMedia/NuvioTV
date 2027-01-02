package com.nuvio.tv.ui.screens.player

import android.util.Log
import com.nuvio.tv.core.player.OpenSubtitlesHasher
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.nuvio.tv.data.local.FrameRateMatchingMode
import com.nuvio.tv.data.local.InternalPlayerEngine
import com.nuvio.tv.data.repository.SkipInterval
import com.nuvio.tv.domain.model.Subtitle
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.model.enabledAddons
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.yield

internal data class SubtitleFetchRequest(
    val type: String,
    val id: String,
    val videoId: String?
)

internal fun PlayerRuntimeController.buildSubtitleFetchRequest(): SubtitleFetchRequest? {
    val id = contentId ?: return null
    val type = contentType ?: return null
    return SubtitleFetchRequest(
        type = type.lowercase(),
        id = id,
        videoId = currentVideoId
    )
}

internal suspend fun PlayerRuntimeController.fetchAddonSubtitlesNow(
    onProgress: ((completed: Int, total: Int, addonName: String?) -> Unit)? = null,
    onSubtitlesEmitted: ((List<Subtitle>) -> Unit)? = null
): List<Subtitle> {
    val request = buildSubtitleFetchRequest() ?: return withStreamSidecarSubtitles(emptyList())
    val installedAddonOrder = addonRepository.getInstalledAddons().firstOrNull()
        ?.enabledAddons()
        ?.map { it.displayName }
        .orEmpty()
    _uiState.update { it.copy(installedSubtitleAddonOrder = installedAddonOrder) }

    // Compute hash lazily for providers that support OpenSubtitles-style matching.
    if (currentVideoHash == null && currentStreamUrl.isNotBlank()) {
        val result = OpenSubtitlesHasher.compute(currentStreamUrl, currentHeaders)
        if (result != null) {
            currentVideoHash = result.hash
            if (currentVideoSize == null) currentVideoSize = result.fileSize
            val key = streamCacheKey
            if (key != null) {
                val state = _uiState.value
                val torrentInfoHash = currentInfoHash
                if (isTorrentStream && torrentInfoHash != null) {
                    streamLinkCacheDataStore.save(
                        contentKey = key,
                        url = "",
                        streamName = state.currentStreamName ?: title,
                        headers = emptyMap(),
                        filename = currentFilename,
                        videoHash = currentVideoHash,
                        videoSize = currentVideoSize,
                        infoHash = torrentInfoHash,
                        fileIdx = currentFileIdx,
                        sources = currentTorrentSources,
                        bingeGroup = currentStreamBingeGroup,
                        contentLanguage = contentLanguage,
                        year = year,
                        addonName = currentAddonName,
                        addonLogo = currentAddonLogo,
                        streamDescription = currentStreamDescription
                    )
                } else if (currentStreamUrl.isNotBlank() && !isServerStream) {
                    streamLinkCacheDataStore.save(
                        contentKey = key,
                        url = currentStreamUrl,
                        streamName = state.currentStreamName ?: title,
                        headers = currentHeaders,
                        filename = currentFilename,
                        videoHash = currentVideoHash,
                        videoSize = currentVideoSize,
                        infoHash = state.currentStreamInfoHash,
                        fileIdx = state.currentStreamFileIdx,
                        bingeGroup = currentStreamBingeGroup,
                        contentLanguage = contentLanguage,
                        year = year,
                        clearKeys = currentClearKeys,
                        addonName = currentAddonName,
                        addonLogo = currentAddonLogo,
                        streamDescription = currentStreamDescription
                    )
                }
            }
        }
    }

    return withStreamSidecarSubtitles(
        subtitleRepository.getSubtitles(
            type = request.type,
            id = request.id,
            videoId = request.videoId,
            videoHash = currentVideoHash,
            videoSize = currentVideoSize,
            filename = currentFilename,
            onProgress = onProgress,
            onSubtitlesEmitted = { currentList ->
                onSubtitlesEmitted?.invoke(withStreamSidecarSubtitles(currentList))
            }
        )
    )
}

internal fun PlayerRuntimeController.fetchAddonSubtitles() {
    if (buildSubtitleFetchRequest() == null) {
        publishStreamSidecarSubtitlesWithoutAddonFetch()
        return
    }

    scope.launch {
        _uiState.update {
            it.copy(
                isLoadingAddonSubtitles = true,
                addonSubtitlesError = null,
                addonSubtitles = if (streamSubtitles.isNotEmpty()) {
                    filterToVisibleAddonSubtitles(streamSubtitles)
                } else {
                    it.addonSubtitles
                }
            )
        }

        try {
            val subtitles = fetchAddonSubtitlesNow(
                onSubtitlesEmitted = { currentList ->
                    com.nuvio.tv.ui.screens.player.audiosync.AudioSyncFallback.offerSubtitles(this@fetchAddonSubtitles, currentList)
                    _uiState.update { it.copy(addonSubtitles = currentList) }
                }
            )
            com.nuvio.tv.ui.screens.player.audiosync.AudioSyncFallback.offerSubtitles(this@fetchAddonSubtitles, subtitles)
            val visibleSubtitles = filterToVisibleAddonSubtitles(subtitles)
            Log.d(PlayerRuntimeController.TAG, "fetchAddonSubtitles done: ${subtitles.size} subs, visible=${visibleSubtitles.size}, persistedPref=${persistedTrackPreference?.subtitle?.javaClass?.simpleName}")
            _uiState.update {
                it.copy(
                    addonSubtitles = visibleSubtitles,
                    isLoadingAddonSubtitles = false
                )
            }
            val pendingAddon = pendingRestoredAddonSubtitle
            if (pendingAddon != null) {
                val match = visibleSubtitles.firstOrNull { it.id == pendingAddon.id }
                    ?: visibleSubtitles.firstOrNull { PlayerSubtitleUtils.matchesLanguageCode(it.lang, pendingAddon.lang) }
                if (match != null) {
                    autoSubtitleSelected = true
                    selectAddonSubtitle(match)
                    _uiState.update { it.copy(selectedAddonSubtitle = match, selectedSubtitleTrackIndex = -1) }
                    // After a player rebuild this reapplies the earlier result without analysing again.
                    runSelectedAutomaticSubtitleSync(match) // AutoSync hook
                    return@launch
                }
            }
            applyPersistedTrackPreference(
                audioTracks = _uiState.value.audioTracks,
                subtitleTracks = _uiState.value.subtitleTracks
            )
            tryAutoSelectPreferredSubtitleFromAvailableTracks()
        } catch (e: Exception) {
            _uiState.update {
                it.copy(
                    isLoadingAddonSubtitles = false,
                    addonSubtitlesError = e.message,
                    addonSubtitles = if (streamSubtitles.isNotEmpty()) {
                        filterToVisibleAddonSubtitles(streamSubtitles)
                    } else {
                        it.addonSubtitles
                    }
                )
            }
        }
    }
}

private fun PlayerRuntimeController.publishStreamSidecarSubtitlesWithoutAddonFetch() {
    if (streamSubtitles.isEmpty()) return
    _uiState.update {
        it.copy(
            addonSubtitles = filterToVisibleAddonSubtitles(streamSubtitles),
            isLoadingAddonSubtitles = false,
            addonSubtitlesError = null
        )
    }
    tryAutoSelectPreferredSubtitleFromAvailableTracks()
}

internal fun PlayerRuntimeController.refreshSubtitlesForCurrentEpisode() {
    val keepDisabled = subtitleDisabledByPersistedPreference ||
        (rememberedTrackPreference?.subtitle == PlayerRuntimeController.RememberedSubtitleSelection.Disabled)
    if (!isUserExplicitSubtitleSelection && !keepDisabled) {
        rememberedTrackPreference = rememberedTrackPreference?.copy(subtitle = null)
    }
    autoSubtitleSelected = keepDisabled
    isUserExplicitSubtitleSelection = false
    subtitleDisabledByPersistedPreference = keepDisabled
    subtitleAddonRestoredByPersistedPreference = false
    pendingRestoredAddonSubtitle = null
    hasScannedTextTracksOnce = false
    pendingAddonSubtitleLanguage = null
    pendingAddonSubtitleTrackId = null
    pendingAudioSelectionAfterSubtitleRefresh = null
    resetSubtitleAutoSyncState()
    invalidateAutomaticSubtitleSyncPlayback() // AutoSync hook
    attachedAddonSubtitleKeys = emptySet()
    stopSidecarAddonSubtitle(clearView = true)
    _uiState.update {
        it.copy(
            addonSubtitles = emptyList(),
            selectedAddonSubtitle = null,
            selectedSubtitleTrackIndex = if (keepDisabled) -1 else -1,
            isLoadingAddonSubtitles = true,
            addonSubtitlesError = null
        )
    }
    fetchAddonSubtitles()
}

internal fun PlayerRuntimeController.withStreamSidecarSubtitles(addonSubtitles: List<Subtitle>): List<Subtitle> {
    if (streamSubtitles.isEmpty()) return filterToVisibleAddonSubtitles(addonSubtitles)
    return filterToVisibleAddonSubtitles(
        (streamSubtitles + addonSubtitles).distinctBy { addonSubtitleKey(it) }
    )
}

internal fun PlayerRuntimeController.filterToVisibleAddonSubtitles(
    subtitles: List<Subtitle>
): List<Subtitle> {
    val style = _uiState.value.subtitleStyle
    if (!style.filtersToPreferredLanguages) return subtitles

    val preferredTargets = when (PlayerSubtitleUtils.normalizeLanguageCode(style.preferredLanguage)) {
        "none" -> listOfNotNull(
            style.secondaryPreferredLanguage?.takeIf { it.isNotBlank() },
            if (style.useForcedSubtitles) {
                selectedAudioTrackForSubtitleMatching(_uiState.value)
                    ?.takeIf { selectedAudioMatchesResolvedPreferredAudio(it) }
                    ?.let { selectedAudioLanguageTarget(it) }
            } else {
                null
            }
        )
        else -> listOfNotNull(
            style.preferredLanguage,
            style.secondaryPreferredLanguage?.takeIf { it.isNotBlank() }
        )
    }.map { PlayerSubtitleUtils.normalizeLanguageCode(it) }
        .distinct()

    if (preferredTargets.isEmpty()) return subtitles

    return subtitles.filter { subtitle ->
        PlayerSubtitleUtils.isUnknownLanguage(subtitle.lang) ||
            preferredTargets.any { target ->
                PlayerSubtitleUtils.matchesLanguageCode(subtitle.lang, target)
            }
    }
}

internal fun PlayerRuntimeController.observeBlurUnwatchedEpisodes() {
    scope.launch {
        layoutPreferenceDataStore.blurUnwatchedEpisodes.collectLatest { enabled ->
            _uiState.update { it.copy(blurUnwatchedEpisodes = enabled) }
        }
    }
}

internal fun PlayerRuntimeController.observeEpisodeOptionsOverlayStyle() {
    scope.launch {
        layoutPreferenceDataStore.episodeOptionsOverlayStyle.collectLatest { style ->
            _uiState.update { it.copy(episodeOptionsOverlayStyle = style) }
        }
    }
}

internal fun PlayerRuntimeController.observeEpisodeWatchProgress() {
    val id = contentId ?: return
    val type = contentType ?: return
    if (!type.equals("series", true) && !type.equals("tv", true)) return
    scope.launch {
        episodeShufflePlayback.observe(profileId, id, type).collectLatest { state ->
            playbackShuffleState = state
            _uiState.update { it.copy(episodeWatchProgressMap = state.progress, watchedEpisodeKeys = state.watched) }
            recomputeNextEpisode(resetVisibility = false)
        }
    }
}

internal fun PlayerRuntimeController.observeSubtitleSettings() {
    scope.launch {
        playerSettingsDataStore.playerSettings.collect { settings ->
            currentPlayerSettingsForReport = settings
            hasObservedPlayerSettings = true
            val currentState = _uiState.value
            val showOnlyPreferredLanguagesChanged =
                currentState.subtitleStyle.filtersToPreferredLanguages != settings.subtitleStyle.filtersToPreferredLanguages
            val chaptersJustEnabled = !currentState.chaptersEnabled && settings.exoChaptersEnabled
            val wasRememberingAudioDelayPerDevice = rememberAudioDelayPerDeviceEnabled
            rememberAudioDelayPerDeviceEnabled = settings.rememberAudioDelayPerDevice
            // A ClearKey HLS stream plays on ExoPlayer whatever the setting: see initializePlayer.
            val resolvedInternalPlayerEngine = if (clearKeysNeedExoPlayer) {
                InternalPlayerEngine.EXOPLAYER
            } else {
                runtimeInternalPlayerEngineOverride ?: resolvedAutoPlayerEngine ?: settings.internalPlayerEngine
            }
            val resolvedAudioAmplificationDb = when {
                !hasInitializedAudioAmplificationForSession -> {
                    hasInitializedAudioAmplificationForSession = true
                    if (settings.persistAudioAmplification) {
                        settings.audioAmplificationDb
                    } else {
                        AUDIO_AMPLIFICATION_MIN_DB
                    }
                }
                settings.persistAudioAmplification -> settings.audioAmplificationDb
                else -> currentState.audioAmplificationDb
            }
            val resolvedCenterMixLevelDb = when {
                !hasInitializedCenterMixForSession -> {
                    hasInitializedCenterMixForSession = true
                    if (settings.persistAudioAmplification) {
                        settings.centerMixLevelDb
                    } else {
                        0
                    }
                }
                settings.persistAudioAmplification -> settings.centerMixLevelDb
                else -> currentState.centerMixLevelDb
            }

            val effectiveTunnelingUi = if (
                _exoPlayer != null && resolvedInternalPlayerEngine != InternalPlayerEngine.MVP_PLAYER
            ) {
                isTunnelingActiveForCurrentPlayback
            } else {
                settings.effectiveTunnelingEnabled &&
                    !tunnelingBlockedByUsbAudio &&
                    !tunnelingDisabledStreamUrls.contains(currentStreamUrl) &&
                    !isSafeAudioModeActiveForCurrentPlayback &&
                    resolvedInternalPlayerEngine != InternalPlayerEngine.MVP_PLAYER
            }
            val effectiveAudioAmplificationDb = if (effectiveTunnelingUi) {
                AUDIO_AMPLIFICATION_MIN_DB
            } else {
                resolvedAudioAmplificationDb
            }
            val effectiveNightMode = if (effectiveTunnelingUi) {
                com.nuvio.tv.data.local.NightMode.OFF
            } else {
                settings.nightMode
            }

            _uiState.update { state ->
                val shouldShowOverlay = when {
                    !settings.loadingOverlayEnabled -> false
                    !hasRenderedFirstFrame && state.isBuffering -> true
                    else -> state.showLoadingOverlay
                }

                state.copy(
                    subtitleStyle = settings.subtitleStyle,
                    assSubtitleStyle = settings.assSubtitleStyle,
                    loadingOverlayEnabled = settings.loadingOverlayEnabled,
                    showPlayerLoadingStatus = settings.showPlayerLoadingStatus,
                    playbackIssueReportsEnabled = settings.playbackIssueReportsEnabled,
                    showLoadingOverlay = shouldShowOverlay,
                    loadingIssueReportVisible = if (settings.playbackIssueReportsEnabled) {
                        state.loadingIssueReportVisible
                    } else {
                        false
                    },
                    pauseOverlayEnabled = settings.pauseOverlayEnabled,
                    osdClockEnabled = settings.osdClockEnabled,
                    chaptersEnabled = settings.exoChaptersEnabled,
                    showChapterTitle = settings.chapterTitleEnabled,
                    // Turning chapters off hides them at once; skip intro keeps its own copy.
                    chapters = when {
                        !settings.exoChaptersEnabled -> emptyList()
                        state.chapters.isNotEmpty() -> state.chapters
                        else -> skipDetectionChapters
                    },
                    showChaptersPanel = state.showChaptersPanel && settings.exoChaptersEnabled,
                    internalPlayerEngine = resolvedInternalPlayerEngine,
                    frameRateMatchingMode = settings.frameRateMatchingMode,
                    tunnelingEnabled = effectiveTunnelingUi,
                    persistAudioAmplification = settings.persistAudioAmplification,
                    audioAmplificationDb = effectiveAudioAmplificationDb,
                    centerMixLevelDb = resolvedCenterMixLevelDb
                )
            }

            if (chaptersJustEnabled && _uiState.value.chapters.isEmpty()) {
                if (isUsingMpvEngine()) {
                    markMpvChaptersStale()
                } else if (hasRenderedFirstFrame) {
                    loadExoChapters()
                }
            }
            if (settings.subtitleStyle.usesStyledRenderer != currentState.subtitleStyle.usesStyledRenderer) {
                refreshStyledSubtitles()
            }
            if (effectiveAudioAmplificationDb != currentState.audioAmplificationDb) {
                applyAudioAmplification(effectiveAudioAmplificationDb)
            }
            if (resolvedCenterMixLevelDb != currentState.centerMixLevelDb) {
                applyCenterMixLevel(resolvedCenterMixLevelDb)
            }
            if (effectiveNightMode != currentState.nightMode) {
                applyNightMode(effectiveNightMode)
            }

            if (settings.rememberAudioDelayPerDevice && !wasRememberingAudioDelayPerDevice) {
                applyStoredAudioDelayForCurrentRouteIfEnabled()
            }

            bufferLogsEnabled = settings.enableBufferLogs
            if (settings.frameRateMatchingMode == FrameRateMatchingMode.OFF) {
                frameRateProbeJob?.cancel()
                _uiState.update {
                    it.clearFrameRateDetection().copy(afrProbeRunning = false)
                }
            }

            if (!settings.pauseOverlayEnabled) {
                cancelPauseOverlay()
            } else if (!_uiState.value.isPlaying &&
                !_uiState.value.showPauseOverlay && pauseOverlayJob == null &&
                userPausedManually && hasRenderedFirstFrame
            ) {
                schedulePauseOverlay()
            }
            streamReuseLastLinkEnabled = settings.streamReuseLastLinkEnabled
            autoSwitchInternalPlayerOnErrorEnabled = settings.autoSwitchInternalPlayerOnError
            currentInternalPlayerEngine = resolvedInternalPlayerEngine
            streamAutoPlayModeSetting = settings.streamAutoPlayMode
            streamAutoPlayFallbackActive = settings.streamAutoPlayFallbackActive
            streamAutoPlayFallbackMaxSources = settings.streamAutoPlayFallbackMaxSources
            streamAutoPlayFallbackStartupTimeoutSeconds = settings.streamAutoPlayFallbackStartupTimeoutSeconds
            streamAutoPlayNextEpisodeEnabledSetting = settings.streamAutoPlayNextEpisodeEnabled
            streamAutoPlayTimeoutSecondsSetting = settings.streamAutoPlayTimeoutSeconds
            preloadNextEpisodeSourcesSetting = settings.preloadNextEpisodeSources
            _uiState.update {
                it.copy(
                    streamAutoPlayMode = settings.streamAutoPlayMode,
                    streamAutoPlayNextEpisodeEnabled = settings.streamAutoPlayNextEpisodeEnabled,
                    streamAutoPlayPreferBingeGroupForNextEpisode = settings.streamAutoPlayPreferBingeGroupForNextEpisode
                )
            }
            streamAutoPlayPreferBingeGroupForNextEpisodeSetting =
                settings.streamAutoPlayPreferBingeGroupForNextEpisode
            nextEpisodeThresholdModeSetting = settings.nextEpisodeThresholdMode
            nextEpisodeThresholdPercentSetting = settings.nextEpisodeThresholdPercent
            nextEpisodeThresholdMinutesBeforeEndSetting = settings.nextEpisodeThresholdMinutesBeforeEnd
            stillWatchingEnabledSetting = settings.stillWatchingEnabled
            stillWatchingEpisodeThresholdSetting = settings.stillWatchingEpisodeThreshold

            // VOD cache config is gated by the "Custom Playback Buffers" master.
            // When the master is off the cache is disabled at player build time, so
            // don't push live size updates to it here either (keeps the factory from
            // carrying cache config the master has turned off).
            if (settings.bufferEngineEnabled) {
                mediaSourceFactory.vodCacheSizeMode = settings.vodCacheSizeMode
                mediaSourceFactory.vodCacheSizeMb = settings.vodCacheSizeMb
            }

            val previousMpvHardwareDecodeMode = mpvHardwareDecodeModeSetting
            mpvHardwareDecodeModeSetting = settings.mpvHardwareDecodeMode
            if (isUsingMpvEngine() && previousMpvHardwareDecodeMode != mpvHardwareDecodeModeSetting) {
                mpvView?.applyHardwareDecodeMode(mpvHardwareDecodeModeSetting)
            }

            val resolvedAudioLanguages = resolvePreferredAudioLanguages(
                preferredAudioLanguage = settings.preferredAudioLanguage,
                secondaryPreferredAudioLanguage = settings.secondaryPreferredAudioLanguage,
                deviceLanguages = resolveDeviceAudioLanguages(),
                contentOriginalLanguage = contentLanguage
            )
            if (resolvedAudioLanguages != mpvPreferredAudioLanguages) {
                mpvPreferredAudioLanguages = resolvedAudioLanguages
                if (isUsingMpvEngine()) {
                    mpvView?.applyAudioLanguagePreferences(resolvedAudioLanguages)
                    updateMpvAvailableTracks()
                }
            }

            applySubtitlePreferences(
                settings.subtitleStyle.preferredLanguage,
                settings.subtitleStyle.secondaryPreferredLanguage
            )
            val subtitlePreferenceChanged =
                lastSubtitlePreferredLanguage != settings.subtitleStyle.preferredLanguage ||
                    lastSubtitleSecondaryLanguage != settings.subtitleStyle.secondaryPreferredLanguage ||
                    lastUseForcedSubtitles != settings.subtitleStyle.useForcedSubtitles
            if (subtitlePreferenceChanged) {
                if (!subtitleDisabledByPersistedPreference && !subtitleAddonRestoredByPersistedPreference) autoSubtitleSelected = false
                lastSubtitlePreferredLanguage = settings.subtitleStyle.preferredLanguage
                lastSubtitleSecondaryLanguage = settings.subtitleStyle.secondaryPreferredLanguage
                lastUseForcedSubtitles = settings.subtitleStyle.useForcedSubtitles
                tryAutoSelectPreferredSubtitleFromAvailableTracks()
            }

            if (showOnlyPreferredLanguagesChanged) {
                if (settings.subtitleStyle.filtersToPreferredLanguages) {
                    _uiState.update { state ->
                        val visibleSubtitles = filterToVisibleAddonSubtitles(state.addonSubtitles)
                        state.copy(
                            addonSubtitles = visibleSubtitles,
                            selectedAddonSubtitle = state.selectedAddonSubtitle?.takeIf { selected ->
                                visibleSubtitles.any { it.id == selected.id }
                            }
                        )
                    }
                } else if (_uiState.value.addonSubtitles.isNotEmpty() || _uiState.value.selectedAddonSubtitle != null) {
                    fetchAddonSubtitles()
                }
            }

            val wasEnabled = skipIntroEnabled
            skipIntroEnabled = settings.skipIntroEnabled
            parentalGuideEnabled = settings.parentalGuideEnabled
            autoSkipSegmentTypes = settings.autoSkipSegmentTypes
            playerSettingsInitialized = true

            // Fetch parental guide on first settings emission (after we know
            // whether the feature is enabled). Subsequent emissions skip this.
            if (settings.parentalGuideEnabled && _uiState.value.parentalWarnings.isEmpty()) {
                fetchParentalGuide(contentId, contentType, currentSeason, currentEpisode)
            }

            if (!skipIntroEnabled) {
                if (skipIntervals.isNotEmpty() || _uiState.value.activeSkipInterval != null) {
                    skipIntervals = emptyList()
                    apiSkipIntervals = emptyList()
                    chapterSkipIntervals = emptyList()
                    skipChaptersComputedForDuration = 0L
                    skipIntroFetchedKey = null
                    autoSkippedIntervalKeys.clear()
                    _uiState.update { it.copy(activeSkipInterval = null, skipIntervalDismissed = true) }
                }
            } else {
                if (!wasEnabled || skipIntroFetchedKey == null) {
                    _uiState.update { it.copy(skipIntervalDismissed = false) }
                    fetchSkipIntervals(contentId, currentSeason, currentEpisode)
                }
            }
        }
    }
}

internal fun PlayerRuntimeController.loadSavedProgressFor(season: Int?, episode: Int?) {
    val isCloudLibraryPlayback = contentType.equals("cloud", ignoreCase = true)
    val progressContentId = contentId
    if (!isCloudLibraryPlayback && progressContentId == null) return

    scope.launch {
        pendingResumeProgress = null
        val local = if (isCloudLibraryPlayback) {
            loadCloudLibraryResumeProgress()
        } else if (season != null && episode != null) {
            watchProgressRepository.getEpisodeProgress(
                progressContentId!!,
                season,
                episode,
                profileId
            ).firstOrNull()
        } else {
            watchProgressRepository.getProgress(progressContentId!!, profileId).firstOrNull()
        }
        val progress = newerServerProgress(local)

        progress?.let { saved ->

            if (saved.isInProgress()) {
                pendingResumeProgress = saved
                if (isUsingMpvEngine()) {
                    _uiState.update { it.copy(pendingSeekPosition = null) }
                    mpvView?.let { view ->
                        applyPendingMpvSeekIfNeeded(view)
                    }
                } else {
                    _exoPlayer?.let { player ->
                        if (player.playbackState == Player.STATE_READY) {
                            tryApplyPendingResumeProgress(player)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Suspend variant of [loadSavedProgressFor] that completes the DB read inline
 * instead of launching a fire-and-forget coroutine.
 *
 * This MUST be called **before** [initializePlayer] inside [preparePlaybackBeforeStart]
 * so that [pendingResumeProgress] is guaranteed to be set by the time ExoPlayer's
 * `STATE_READY` callback fires.  The fire-and-forget version races against the
 * player lifecycle and can lose the resume position entirely.
 */
internal suspend fun PlayerRuntimeController.loadSavedProgressSuspend(season: Int?, episode: Int?) {
    val isCloudLibraryPlayback = contentType.equals("cloud", ignoreCase = true)
    val progressContentId = contentId
    if (!isCloudLibraryPlayback && progressContentId == null) return

    pendingResumeProgress = null
    val local = if (isCloudLibraryPlayback) {
        loadCloudLibraryResumeProgress()
    } else if (season != null && episode != null) {
        watchProgressRepository.getEpisodeProgress(
            progressContentId!!,
            season,
            episode,
            profileId
        ).firstOrNull()
    } else {
        watchProgressRepository.getProgress(progressContentId!!, profileId).firstOrNull()
    }
    val progress = newerServerProgress(local)

    progress?.let { saved ->
        if (saved.isInProgress()) {
            pendingResumeProgress = saved
            Log.d(
                PlayerRuntimeController.TAG,
                "loadSavedProgressSuspend: set pendingResumeProgress " +
                    "position=${saved.position} duration=${saved.duration} " +
                    "percent=${saved.progressPercent} S${season}E${episode}"
            )
        }
    }
}

private fun PlayerRuntimeController.loadCloudLibraryResumeProgress(): WatchProgress? {
    val playbackContext = cloudPlaybackContext ?: return null
    val file = playbackContext.fileForVideoId(currentVideoId) ?: return null
    val saved = cloudPlaybackProgressStore.load(playbackContext.item, file) ?: return null
    if (!saved.isInProgress) return null

    return WatchProgress(
        contentId = playbackContext.item.stableKey,
        contentType = "cloud",
        name = playbackContext.item.name,
        poster = null,
        backdrop = null,
        logo = null,
        videoId = playbackContext.videoId(file),
        season = 1,
        episode = playbackContext.episodeNumber(file),
        episodeTitle = file.name,
        position = saved.positionMs,
        duration = saved.durationMs,
        lastWatched = saved.updatedAtMs,
        progressPercent = if (saved.durationMs <= 0L) 5f else null
    )
}

internal fun PlayerRuntimeController.fetchSkipIntervals(id: String?, season: Int?, episode: Int?) {
    if (!skipIntroEnabled) return
    if (id.isNullOrBlank()) return

    // Prefer videoId over contentId - videoId carries the season/episode-specific ID
    val effectiveId = currentVideoId?.takeIf { it.isNotBlank() } ?: id

    if (contentType.equals("movie", ignoreCase = true)) {
        val key = "movie:$id:$effectiveId"
        if (skipIntroFetchedKey == key) return
        skipIntroFetchedKey = key
        scope.launch {
            val api = withTimeoutOrNull(15_000L) {
                skipIntroRepository.getMovieSkipIntervals(id, effectiveId)
            } ?: emptyList()
            setApiSkipIntervals(api)
        }
        return
    }

    val metaImdbId = contentType?.let { type ->
        metaRepository.getCachedMeta(type, id)?.imdbId
            ?: metaRepository.getCachedMeta(type, effectiveId.substringBefore(':'))?.imdbId
    }?.takeIf { it.startsWith("tt") }

    // MAL ID format: "mal:57658:1" (malId:episode)
    if (effectiveId.startsWith("mal:")) {
        val parts = effectiveId.split(":")
        val malId = parts.getOrNull(1) ?: return
        val malEpisode = parts.getOrNull(2)?.toIntOrNull() ?: episode ?: return
        val key = "mal:$malId:$malEpisode"
        if (skipIntroFetchedKey == key) return
        skipIntroFetchedKey = key
        val imdbId = id?.takeIf { it.startsWith("tt") } ?: metaImdbId
        scope.launch {
            val api = withTimeoutOrNull(15_000L) {
                skipIntroRepository.getSkipIntervalsForMal(malId, malEpisode, imdbId = imdbId, imdbSeason = season, imdbEpisode = episode)
            } ?: emptyList()
            setApiSkipIntervals(api)
        }
        return
    }

    // Kitsu ID format: "kitsu:12345:1" (kitsuId:episode)
    if (effectiveId.startsWith("kitsu:")) {
        val parts = effectiveId.split(":")
        val kitsuId = parts.getOrNull(1) ?: return
        val kitsuEpisode = parts.getOrNull(2)?.toIntOrNull() ?: episode ?: return
        val key = "kitsu:$kitsuId:$kitsuEpisode"
        if (skipIntroFetchedKey == key) return
        skipIntroFetchedKey = key
        val imdbId = id?.takeIf { it.startsWith("tt") } ?: metaImdbId
        scope.launch {
            val api = withTimeoutOrNull(15_000L) {
                skipIntroRepository.getSkipIntervalsForKitsu(kitsuId, kitsuEpisode, imdbId = imdbId, imdbSeason = season, imdbEpisode = episode)
            } ?: emptyList()
            setApiSkipIntervals(api)
        }
        return
    }

    val imdbId = effectiveId.split(":").firstOrNull()?.takeIf { it.startsWith("tt") } ?: return
    if (season == null || episode == null) return

    val key = "$imdbId:$season:$episode"
    if (skipIntroFetchedKey == key) return
    skipIntroFetchedKey = key

    scope.launch {
        val api = withTimeoutOrNull(15_000L) {
            skipIntroRepository.getSkipIntervals(imdbId, season, episode)
        } ?: emptyList()
        setApiSkipIntervals(api)
    }
}

/** Store API results and recompute the merged skipIntervals. */
private fun PlayerRuntimeController.setApiSkipIntervals(api: List<SkipInterval>) {
    apiSkipIntervals = api
    recomputeMergedSkipIntervals()
}

/** Recompute the merged skipIntervals from chapters (priority) + API (gap-fill). */
internal fun PlayerRuntimeController.recomputeMergedSkipIntervals() {
    val isMovie = contentType.equals("movie", ignoreCase = true)
    val merged = mergeSkipIntervals(apiSkipIntervals, chapterSkipIntervals, isMovie = isMovie)
    if (merged == skipIntervals) return
    skipIntervals = merged
}

internal fun PlayerRuntimeController.tryApplyPendingResumeProgress(player: Player) {
    val saved = pendingResumeProgress ?: return
    if (!player.isCurrentMediaItemSeekable) {
        pendingResumeProgress = null
        _uiState.update { it.copy(pendingSeekPosition = null) }
        releaseHeldPercentResumeFrame()
        return
    }
    val duration = player.duration
    val target = when {
        duration > 0L -> saved.resolveResumePosition(duration)
        saved.position > 0L -> saved.position
        // The stream reports no duration, so the provider's runtime is the only estimate left.
        saved.isPercentOnlyResume() -> saved.resolveResumePosition(saved.duration)
        else -> 0L
    }

    if (target > 0L) {
        player.seekTo(target)
    }
    _uiState.update { it.copy(pendingSeekPosition = null) }
    pendingResumeProgress = null
    if (target <= 0L) releaseHeldPercentResumeFrame()
}

private fun PlayerRuntimeController.releaseHeldPercentResumeFrame() {
    val release = heldPercentResumeFrameRelease ?: return
    heldPercentResumeFrameRelease = null
    release()
}

internal fun PlayerRuntimeController.resolvePendingInitialResumePosition(): Long {
    val saved = pendingResumeProgress ?: return 0L
    val target = when {
        // Placed on the stream's own duration once the player knows it.
        saved.isPercentOnlyResume() -> 0L
        saved.duration > 0L -> saved.resolveResumePosition(saved.duration)
        saved.position > 0L -> saved.position
        else -> 0L
    }
    if (target <= 0L && saved.progressPercent == null) {
        clearPendingInitialResumePosition()
    }
    return target.coerceAtLeast(0L)
}

internal fun PlayerRuntimeController.clearPendingInitialResumePosition() {
    pendingResumeProgress = null
    _uiState.update { it.copy(pendingSeekPosition = null) }
}

@androidx.annotation.OptIn(UnstableApi::class)
@OptIn(UnstableApi::class)
internal fun PlayerRuntimeController.retryCurrentStreamFromStartAfter416() {
    if (hasRetriedCurrentStreamAfter416) return
    hasRetriedCurrentStreamAfter416 = true
    pendingResumeProgress = null
    scheduleDeferredPlayerReinitialize(fromPositionMs = 0L, clearResumeProgress = true)
}

@androidx.annotation.OptIn(UnstableApi::class)
@OptIn(UnstableApi::class)
internal fun PlayerRuntimeController.retryCurrentStreamAfterTimeout(fromPositionMs: Long) {
    if (timeoutRecoveryAttempts >= PlayerRuntimeController.MAX_TIMEOUT_RECOVERY_ATTEMPTS) return
    timeoutRecoveryAttempts += 1
    scheduleDeferredPlayerReinitialize(fromPositionMs = fromPositionMs)
}

@androidx.annotation.OptIn(UnstableApi::class)
@OptIn(UnstableApi::class)
internal fun PlayerRuntimeController.retryCurrentStreamAfterUnexpectedNpe(fromPositionMs: Long) {
    scheduleDeferredPlayerReinitialize(fromPositionMs = fromPositionMs)
}

internal fun PlayerRuntimeController.retryCurrentStreamAfterMediaPeriodHolderCrash(fromPositionMs: Long) {
    scheduleDeferredPlayerReinitialize(fromPositionMs = fromPositionMs)
}

internal fun PlayerRuntimeController.retryCurrentStreamWithSafeAudioFallback(fromPositionMs: Long) {
    scheduleDeferredPlayerReinitialize(fromPositionMs = fromPositionMs)
}

internal fun PlayerRuntimeController.retryCurrentStreamWithAudioDisabled(fromPositionMs: Long) {
    scheduleDeferredPlayerReinitialize(fromPositionMs = fromPositionMs)
}

internal fun PlayerRuntimeController.retryCurrentStreamWithDolbyVisionFallback(fromPositionMs: Long) {
    scheduleDeferredPlayerReinitialize(fromPositionMs = fromPositionMs, clearResumeProgress = true)
}

internal fun PlayerRuntimeController.retryCurrentStreamWithDv7Mode1Fallback(fromPositionMs: Long) {
    scheduleDeferredPlayerReinitialize(fromPositionMs = fromPositionMs, clearResumeProgress = true)
}

internal fun PlayerRuntimeController.retryCurrentStreamWithVc1TrackSelectionBypass(fromPositionMs: Long) {
    scheduleDeferredPlayerReinitialize(fromPositionMs = fromPositionMs)
}

internal fun PlayerRuntimeController.retryCurrentStreamWithoutTunneling(fromPositionMs: Long) {
    scheduleDeferredPlayerReinitialize(fromPositionMs = fromPositionMs)
}

internal fun PlayerRuntimeController.retryCurrentStreamAfterFullBufferStall(fromPositionMs: Long, durationMs: Long) {
    if (fromPositionMs > 0L) {
        pendingResumeProgress = currentWatchProgress(
            parentContentId = contentId.orEmpty(),
            parentContentType = contentType.orEmpty(),
            position = fromPositionMs,
            duration = durationMs,
            lastWatched = System.currentTimeMillis()
        )
    }
    scheduleDeferredPlayerReinitialize(fromPositionMs = fromPositionMs, startPaused = userPausedManually)
}

internal fun PlayerRuntimeController.cancelFirstFrameWatchdog() {
    firstFrameWatchdogJob?.cancel()
    firstFrameWatchdogJob = null
}

internal fun PlayerRuntimeController.cancelTunnelAvSyncWatchdog() {
    tunnelAvSyncWatchdogJob?.cancel()
    tunnelAvSyncWatchdogJob = null
}

internal fun PlayerRuntimeController.cancelStallWatchdog() {
    stallWatchdogJob?.cancel()
    stallWatchdogJob = null
}

/** Tiny skip past the buffered edge to force Media3 to cancel the in-flight Range request. */
private val STALL_WATCHDOG_SKIP_PAST_BUFFERED_MS = PlayerStallWatchdogPolicy.SKIP_PAST_BUFFERED_MS

/**
 * Re-seeks past the buffered edge when bufferedPosition stops advancing during buffering, or
 * rebuilds the player in place when the buffer is full and playback still does not start.
 */
internal fun PlayerRuntimeController.maybeScheduleStallWatchdog(isInitialLoad: Boolean = false) {
    if (stallWatchdogJob?.isActive == true) return
    val player = _exoPlayer ?: return
    if (player.playbackState != Player.STATE_BUFFERING) return

    stallWatchdogJob = scope.launch {
        var lastBufferedPosition = player.bufferedPosition
        var lastAdvanceAtMs = System.currentTimeMillis()

        while (isActive) {
            delay(PlayerRuntimeController.STALL_WATCHDOG_POLL_INTERVAL_MS)
            val livePlayer = _exoPlayer ?: return@launch
            if (livePlayer.playbackState != Player.STATE_BUFFERING) {
                // Buffering resolved on its own.
                return@launch
            }

            val nowMs = System.currentTimeMillis()
            val bufferedNow = livePlayer.bufferedPosition
            if (bufferedNow > lastBufferedPosition) {
                // Real progress — reset the stall timer.
                lastBufferedPosition = bufferedNow
                lastAdvanceAtMs = nowMs
                continue
            }

            val stalledForMs = nowMs - lastAdvanceAtMs
            when (
                val decision = PlayerStallWatchdogPolicy.evaluate(
                    PlayerStallWatchdogPolicy.Input(
                        bufferedPositionMs = bufferedNow,
                        playheadMs = livePlayer.currentPosition,
                        durationMs = livePlayer.duration,
                        stalledForMs = stalledForMs,
                        isInBackground = isInBackground,
                        isLoading = livePlayer.isLoading,
                        isInitialLoad = isInitialLoad,
                        lastRebuildPositionMs = stallRebuildPositionMs
                            .takeIf { stallRebuildStreamUrl == currentStreamUrl },
                    )
                )
            ) {
                PlayerStallWatchdogPolicy.Decision.ResetTimer -> {
                    // Don't self-seek while backgrounded (e.g. if the surface was destroyed before
                    // the video codec existed); restart the stall timer on return.
                    lastBufferedPosition = bufferedNow
                    lastAdvanceAtMs = nowMs
                }
                PlayerStallWatchdogPolicy.Decision.KeepWaiting -> Unit
                PlayerStallWatchdogPolicy.Decision.SkipUnknownDuration -> {
                    Log.w(
                        PlayerRuntimeController.TAG,
                        "STALL_WATCHDOG: bufferedPosition stuck at $bufferedNow for ${stalledForMs}ms " +
                            "during STATE_BUFFERING (playhead=${livePlayer.currentPosition.coerceAtLeast(0L)}); " +
                            "skipping self-seek because duration is unknown"
                    )
                    return@launch
                }
                PlayerStallWatchdogPolicy.Decision.SkipBufferedNotAhead -> {
                    Log.w(
                        PlayerRuntimeController.TAG,
                        "STALL_WATCHDOG: bufferedPosition stuck at $bufferedNow for ${stalledForMs}ms " +
                            "during STATE_BUFFERING (playhead=${livePlayer.currentPosition.coerceAtLeast(0L)}); " +
                            "skipping self-seek because buffered position is not ahead"
                    )
                    return@launch
                }
                PlayerStallWatchdogPolicy.Decision.SkipTargetNotForward -> {
                    Log.w(
                        PlayerRuntimeController.TAG,
                        "STALL_WATCHDOG: bufferedPosition stuck at $bufferedNow for ${stalledForMs}ms " +
                            "during STATE_BUFFERING (playhead=${livePlayer.currentPosition.coerceAtLeast(0L)}); " +
                            "skipping self-seek because target is not forward"
                    )
                    return@launch
                }
                is PlayerStallWatchdogPolicy.Decision.SeekPastBufferedEdge -> {
                    Log.w(
                        PlayerRuntimeController.TAG,
                        "STALL_WATCHDOG: bufferedPosition stuck at $bufferedNow for ${stalledForMs}ms " +
                            "during STATE_BUFFERING (playhead=${livePlayer.currentPosition.coerceAtLeast(0L)}); " +
                            "seeking past buffered edge to ${decision.targetMs} to break stuck request"
                    )
                    livePlayer.seekTo(decision.targetMs)
                    return@launch
                }
                is PlayerStallWatchdogPolicy.Decision.RebuildPlayer -> {
                    Log.w(
                        PlayerRuntimeController.TAG,
                        "STALL_WATCHDOG: buffer full at $bufferedNow but still STATE_BUFFERING after ${stalledForMs}ms " +
                            "(playhead=${decision.positionMs}, decoder=$currentVideoDecoderName); rebuilding the player"
                    )
                    stallRebuildStreamUrl = currentStreamUrl
                    stallRebuildPositionMs = decision.positionMs
                    retryCurrentStreamAfterFullBufferStall(decision.positionMs, livePlayer.duration)
                    return@launch
                }
                PlayerStallWatchdogPolicy.Decision.SkipAlreadyRebuilt -> {
                    Log.w(
                        PlayerRuntimeController.TAG,
                        "STALL_WATCHDOG: buffer full at $bufferedNow but still STATE_BUFFERING after ${stalledForMs}ms " +
                            "(decoder=$currentVideoDecoderName); already rebuilt here, leaving the player alone"
                    )
                    return@launch
                }
            }
        }
    }
}

internal fun PlayerRuntimeController.maybeScheduleFirstFrameWatchdog() {
    if (hasRenderedFirstFrame || !currentStreamHasVideoTrack) return
    val player = _exoPlayer ?: return
    if (player.playbackState != Player.STATE_READY) return
    if (firstFrameWatchdogJob?.isActive == true) return

    firstFrameWatchdogJob = scope.launch {
        delay(PlayerRuntimeController.FIRST_FRAME_TIMEOUT_MS)

        val livePlayer = _exoPlayer ?: return@launch
        if (hasRenderedFirstFrame) return@launch
        if (livePlayer.playbackState != Player.STATE_READY) return@launch

        if (PlayerFirstFrameWatchdogPolicy.evaluate(
                PlayerFirstFrameWatchdogPolicy.Input(
                    hasRenderedFirstFrame = hasRenderedFirstFrame,
                    currentStreamHasVideoTrack = currentStreamHasVideoTrack,
                    playbackState = livePlayer.playbackState,
                    playWhenReady = livePlayer.playWhenReady,
                    userPausedManually = userPausedManually,
                )
            ) == PlayerFirstFrameWatchdogPolicy.RecoveryAction.ForcePlayWhenReady
        ) {
            livePlayer.playWhenReady = true
            livePlayer.play()
            return@launch
        }
        if (!livePlayer.playWhenReady) return@launch

        val currentPosition = livePlayer.currentPosition
        when (
            PlayerFirstFrameCodecRecoveryPolicy.evaluateAfterWatchdogTimeout(
                PlayerFirstFrameCodecRecoveryPolicy.Input(
                    playWhenReady = livePlayer.playWhenReady,
                    isManualDv81Mode2Active = isManualDv81Mode2ActiveForCurrentPlayback,
                    dv7Mode1AlreadyForced = dv7Mode1ForcedStreamUrls.contains(currentStreamUrl),
                    currentVideoTrackIsLikelyVc1 = currentVideoTrackIsLikelyVc1,
                )
            )
        ) {
            PlayerFirstFrameCodecRecoveryPolicy.RecoveryAction.RetryDv7Mode1 -> {
                dv7Mode1ForcedStreamUrls.add(currentStreamUrl)
                retryCurrentStreamWithDv7Mode1Fallback(currentPosition)
            }
            PlayerFirstFrameCodecRecoveryPolicy.RecoveryAction.FailVc1Unsupported -> {
                val exoError = livePlayer.playerError ?: return@launch
                handleVc1PlaybackFailure(errorMessage = exoError.toDisplayMessage(context))
            }
            PlayerFirstFrameCodecRecoveryPolicy.RecoveryAction.None -> Unit
        }
    }
}

internal fun PlayerRuntimeController.maybeScheduleTunnelAvSyncWatchdog() {
    if (!isTunnelingActiveForCurrentPlayback) return
    if (_exoPlayer?.isTunnelingEnabled != true) return
    if (!currentStreamHasVideoTrack) return
    if (tunnelingDisabledStreamUrls.contains(currentStreamUrl)) return
    if (tunnelAvSyncWatchdogJob?.isActive == true) return

    tunnelAvSyncWatchdogJob = scope.launch {
        var lastPositionMs: Long? = null
        var stalledMs = 0L
        var readyMs = 0L
        var firstReadyPositionMs: Long? = null
        var pendingDeadClockMemo: Pair<String, String>? = null
        while (isActive) {
            delay(PlayerRuntimeController.TUNNEL_AV_SYNC_CHECK_MS)
            val livePlayer = _exoPlayer ?: return@launch
            val positionMs = livePlayer.currentPosition
            if (firstReadyPositionMs == null && livePlayer.playbackState == Player.STATE_READY) {
                firstReadyPositionMs = positionMs
            }
            val result = PlayerTunnelAvSyncPolicy.evaluate(
                PlayerTunnelAvSyncPolicy.Input(
                    isTunnelingActive = isTunnelingActiveForCurrentPlayback,
                    isTunnelingApplied = livePlayer.isTunnelingEnabled,
                    hasVideoTrack = currentStreamHasVideoTrack,
                    isReady = livePlayer.playbackState == Player.STATE_READY,
                    playWhenReady = livePlayer.playWhenReady,
                    userPausedManually = userPausedManually,
                    positionMs = positionMs,
                    bufferedPositionMs = livePlayer.bufferedPosition,
                    lastPositionMs = lastPositionMs,
                    stalledMs = stalledMs,
                    intervalMs = PlayerRuntimeController.TUNNEL_AV_SYNC_CHECK_MS,
                    stallThresholdMs = PlayerRuntimeController.TUNNEL_AV_SYNC_STALL_MS,
                    renderedOutputBufferCount = livePlayer.videoDecoderCounters?.renderedOutputBufferCount,
                    readyMs = readyMs,
                    noFrameThresholdMs = PlayerRuntimeController.TUNNEL_AV_SYNC_NO_FRAME_MS,
                    tunnelingAlreadyDisarmed = tunnelingDisabledStreamUrls.contains(currentStreamUrl),
                )
            )
            lastPositionMs = positionMs
            stalledMs = result.stalledMs
            readyMs = result.readyMs
            when (result.decision) {
                PlayerTunnelAvSyncPolicy.Decision.Stop -> return@launch
                PlayerTunnelAvSyncPolicy.Decision.None -> Unit
                PlayerTunnelAvSyncPolicy.Decision.DisableTunnelingAndRebuild -> {
                    val audioClass = playbackSpeedAwareAudioSink?.currentTunnelAudioClass
                    val audioLabel = audioClass ?: "unknown"
                    if (result.reason == PlayerTunnelAvSyncPolicy.Reason.PositionFrozen) {
                        if (audioClass != null) {
                            PlayerTunnelAvSyncPolicy.deadAudioClasses.add(audioClass)
                            val signature = tunnelDeadClockSignature
                            if (signature != null && positionMs == firstReadyPositionMs) {
                                pendingDeadClockMemo = audioClass to signature
                            }
                        }
                        Log.w(
                            PlayerRuntimeController.TAG,
                            "TUNNEL_AV_SYNC: position frozen at ${positionMs}ms for ${stalledMs}ms under " +
                                "tunnelling (audio=$audioLabel); disabling tunnelling for this stream"
                        )
                        queuePlaybackRawEventLine(
                            "tunnel_av_sync_disable_tunneling stalledMs=$stalledMs positionMs=$positionMs " +
                                "audioClass=$audioLabel reason=position-frozen"
                        )
                    } else {
                        Log.w(
                            PlayerRuntimeController.TAG,
                            "TUNNEL_AV_SYNC: no tunnelled video frame rendered after ${readyMs}ms at " +
                                "position ${positionMs}ms (audio=$audioLabel); disabling tunnelling for this stream"
                        )
                        queuePlaybackRawEventLine(
                            "tunnel_av_sync_disable_tunneling readyMs=$readyMs positionMs=$positionMs " +
                                "audioClass=$audioLabel reason=no-rendered-frames"
                        )
                    }
                    tunnelingDisabledStreamUrls.add(currentStreamUrl)
                    val rebuiltFrom = livePlayer
                    retryCurrentStreamWithoutTunneling(positionMs)
                    pendingDeadClockMemo?.let { (memoClass, signature) ->
                        persistDeadClockMemoWhenRebuildPlays(memoClass, signature, currentStreamUrl, rebuiltFrom)
                    }
                    return@launch
                }
            }
        }
    }
}

private fun PlayerRuntimeController.persistDeadClockMemoWhenRebuildPlays(
    audioClass: String,
    signature: String,
    streamUrl: String,
    rebuiltFrom: Player
) {
    scope.launch {
        var firstPositionMs: Long? = null
        repeat(PlayerTunnelAvSyncPolicy.MEMO_CONFIRM_SAMPLES) {
            delay(PlayerRuntimeController.TUNNEL_AV_SYNC_CHECK_MS)
            if (isReleasingPlayer || currentStreamUrl != streamUrl) return@launch
            val player = _exoPlayer ?: return@repeat
            if (player === rebuiltFrom || player.playbackState != Player.STATE_READY) return@repeat
            val positionMs = player.currentPosition
            val first = firstPositionMs
            if (first == null) {
                firstPositionMs = positionMs
                return@repeat
            }
            if (positionMs > first) {
                playerSettingsDataStore.recordTunnelDeadAudioClass(audioClass, signature)
                Log.i(
                    PlayerRuntimeController.TAG,
                    "TUNNEL_AV_SYNC: dead-clock memo persisted class=$audioClass (untunnelled rebuild playing)"
                )
                return@launch
            }
        }
        Log.i(
            PlayerRuntimeController.TAG,
            "TUNNEL_AV_SYNC: dead-clock memo not persisted class=$audioClass (untunnelled rebuild did not play)"
        )
    }
}

internal fun PlayerRuntimeController.handleVc1PlaybackFailure(errorMessage: String? = null) {
    val displayMessage = errorMessage?.takeIf { it.isNotBlank() }
        ?: _exoPlayer?.playerError?.toDisplayMessage(context)
        ?: return
    if (returnToFeatureAfterExtraFailure(displayMessage)) return
    if (tryNextStream(displayMessage)) return
    cancelFirstFrameWatchdog()
    cancelTunnelAvSyncWatchdog()
    cancelStallWatchdog()
    cancelStableProgressReset()
    errorRetryJob?.cancel()
    errorRetryJob = null
    releasePlayer(flushPlaybackState = false)
    // An auto-selected source tries the next matching one before showing the VC-1 error.
    if (tryFallbackToNextSourceAfterError(displayMessage)) return
    cancelNextEpisodeAutoPlayOnFatalError()
    _uiState.update {
        it.copy(
            error = displayMessage,
            showSwitchToMpvErrorAction = !clearKeysNeedExoPlayer,
            isPlaying = false,
            showControls = false,
            isBuffering = false,
            showLoadingOverlay = false,
            showPauseOverlay = false,
            loadingIssueReportVisible = false,
            loadingIssueElapsedMs = 0L,
            playbackEnded = false,
            postPlayMode = null
        )
    }
}

internal fun PlayerRuntimeController.scheduleDeferredPlayerReinitialize(
    fromPositionMs: Long,
    clearResumeProgress: Boolean = false,
    startPaused: Boolean = false
) {
    val streamUrl = currentStreamUrl
    cancelFirstFrameWatchdog()
    cancelTunnelAvSyncWatchdog()
    cancelStallWatchdog()
    if (clearResumeProgress) {
        pendingResumeProgress = null
    }
    _uiState.update {
        it.copy(
            pendingSeekPosition = if (fromPositionMs > 0L) fromPositionMs else null,
            error = null,
            showLoadingOverlay = it.loadingOverlayEnabled
        )
    }
    scope.launch {
        yield()
        if (currentStreamUrl != streamUrl) return@launch
        runCatching {
            releasePlayer(flushPlaybackState = true, keepTorrentStream = true)
            reinitializeCurrentStream(startPaused = startPaused)
        }.onFailure { e ->
            _uiState.update {
                it.copy(
                    error = e.toDisplayMessage(context),
                    showLoadingOverlay = false,
                    showPauseOverlay = false
                )
            }
        }
    }
}

internal fun PlayerRuntimeController.observePlayerStatsHud() {
    scope.launch {
        combine(
            deviceLocalPlayerPreferences.playerStatsHudButtonEnabled,
            deviceLocalPlayerPreferences.playerStatsHudActive
        ) { buttonAvailable, active ->
            val isHudEnabled = buttonAvailable && active
            buttonAvailable to isHudEnabled
        }.distinctUntilChanged()
            .collect { (buttonAvailable, isHudEnabled) ->
                _uiState.update {
                    it.copy(
                        playerStatsHudButtonAvailable = buttonAvailable,
                        playerStatsHudEnabled = isHudEnabled
                    )
                }
            }
    }
}

internal fun PlayerRuntimeController.observeDeviceLocalAspectMode() {
    scope.launch {
        deviceLocalPlayerPreferences.aspectMode
            .distinctUntilChanged()
            .collect { mode ->
                val currentState = _uiState.value
                if (currentState.aspectMode != mode) {
                    Log.d(
                        PlayerRuntimeController.TAG,
                        "Aspect mode restored from device-local prefs: ${currentState.aspectMode} -> $mode"
                    )
                    _uiState.update { it.copy(aspectMode = mode) }
                }
            }
    }
}

internal fun PlayerRuntimeController.observeDeviceLocalTransparentLetterbox() {
    scope.launch {
        deviceLocalPlayerPreferences.transparentLetterbox
            .distinctUntilChanged()
            .collect { enabled ->
                _uiState.update { it.copy(transparentLetterbox = enabled) }
            }
    }
}

internal fun PlayerRuntimeController.observeDeviceLocalTunneledSurfaceFill() {
    scope.launch {
        deviceLocalPlayerPreferences.tunneledSurfaceFill
            .distinctUntilChanged()
            .collect { fill ->
                if (_uiState.value.tunneledSurfaceFill != fill) {
                    Log.d(
                        PlayerRuntimeController.TAG,
                        "Tunneled surface fill restored from device-local prefs: $fill"
                    )
                    _uiState.update { it.copy(tunneledSurfaceFill = fill) }
                }
            }
    }
}

internal fun PlayerRuntimeController.observeDeviceLocalReleaseDecoderOnBackground() {
    scope.launch {
        deviceLocalPlayerPreferences.releaseDecoderOnBackground
            .distinctUntilChanged()
            .collect { enabled -> releaseDecoderOnBackground = enabled }
    }
}
