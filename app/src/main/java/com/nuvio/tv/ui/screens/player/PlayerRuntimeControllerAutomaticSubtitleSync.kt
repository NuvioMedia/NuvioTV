package com.nuvio.tv.ui.screens.player

import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.extractor.ExtractorsFactory
import com.nuvio.tv.ui.screens.player.audiosync.AudioSyncFallback
import com.nuvio.tv.ui.screens.player.audiosync.AudioSyncSettings
import com.nuvio.tv.ui.screens.player.audiosync.AudioSyncTaps
import com.nuvio.tv.domain.model.Subtitle
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncAnalysisOutcome
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncCandidateScope
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncExtractorsFactory
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncLibassSubtitles
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncPreferences
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncResolvedTimeline
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncSubtitleCandidate
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncState
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncSubtitleTextRetimer
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncSyncedSubtitle
import com.nuvio.tv.ui.screens.player.autosync.AutomaticSubtitleSync
import com.nuvio.tv.ui.screens.player.autosync.EmbeddedSubtitleTimelineLoader
import com.nuvio.tv.ui.screens.player.autosync.applyAutoSyncSidecarTimeline
import com.nuvio.tv.ui.screens.player.autosync.maxAlignmentShiftMs
import com.nuvio.tv.ui.screens.player.autosync.replaceAutoSyncSidecarSubtitle
import com.nuvio.tv.ui.screens.player.autosync.searchAfterSelectedFailed
import com.nuvio.tv.ui.screens.player.autosync.toAutoSyncDetails
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/** Thin TV adapter around the feature-owned Mobile AutoSync V2 pipeline. */

/**
 * Wraps Nuvio's extractors so AutoSync can observe embedded subtitle timing (output is forwarded
 * unchanged), and starts AutoSync's embedded subtitle index download while the stream opens.
 */
internal fun PlayerRuntimeController.autoSyncExtractorsFactory(
    delegate: ExtractorsFactory,
    url: String,
    headers: Map<String, String>,
): ExtractorsFactory {
    AutoSyncPreferences.ensureLoaded(context)
    if (!AutoSyncPreferences.isEnabled(context)) return delegate
    AudioSyncFallback.initialize(context)
    val audioDelegate = if (AudioSyncSettings.fallbackEnabled.value) {
        AudioSyncTaps.wrapExtractors(delegate, url)
    } else {
        delegate
    }
    val factory = AutoSyncExtractorsFactory(delegate = audioDelegate, sourceKey = url)
    prefetchAutoSyncIndex(url, headers)
    return factory
}

/**
 * Starts the embedded subtitle index download while the stream opens, so a later AutoSync run
 * finds it cached or joins the in-flight load instead of starting when a subtitle is selected.
 */
internal fun PlayerRuntimeController.prefetchAutoSyncIndex(
    url: String,
    headers: Map<String, String>,
) {
    AutoSyncPreferences.ensureLoaded(context)
    if (!AutoSyncPreferences.isEnabled(context)) return
    EmbeddedSubtitleTimelineLoader.prefetch(scope, url, headers)
}

/** The user picked [subtitle]: check only that subtitle, never swap in another one. */
internal fun PlayerRuntimeController.runSelectedAutomaticSubtitleSync(subtitle: Subtitle) =
    maybeRunAutomaticSubtitleSync(subtitle, AutoSyncCandidateScope.SELECTED_ONLY)

internal fun PlayerRuntimeController.cancelAutomaticSubtitleSync() {
    automaticSubtitleSyncJob?.cancel()
    automaticSubtitleSyncJob = null
    AudioSyncFallback.stop(this)
}

internal fun PlayerRuntimeController.maybeRunAutomaticSubtitleSync(
    selectedSubtitle: Subtitle,
    candidateScope: AutoSyncCandidateScope = AutoSyncCandidateScope.STARTUP_SEARCH,
) {
    AutoSyncPreferences.ensureLoaded(context)
    if (!AutoSyncPreferences.isEnabled(context)) return
    if (selectedSubtitle.lang.isBlank()) return
    if (!currentStreamUrl.startsWith("http://", ignoreCase = true) &&
        !currentStreamUrl.startsWith("https://", ignoreCase = true)
    ) {
        return
    }
    val override = autoSyncOverrides[selectedSubtitle.url]
    if (override == AutoSyncOverride.DISABLED) {
        cancelAutomaticSubtitleSync()
        AutoSyncSyncedSubtitle.mark(selectedSubtitle.url, AutoSyncState.DISABLED)
        return
    }
    val forceAudio = override == AutoSyncOverride.AUDIO
    if (
        candidateScope == AutoSyncCandidateScope.STARTUP_SEARCH &&
        !AutoSyncPreferences.claimStartupRun(hashCode(), currentStreamUrl)
    ) {
        return
    }
    if (isUsingMpvEngine()) {
        runMpvAutomaticSubtitleSync(selectedSubtitle, candidateScope, forceAudio)
        return
    }

    val player = _exoPlayer ?: return
    val useLibass = requestedUseLibassByUser || activePlayerUsesLibass

    // ASS/SSA stays on libass's own path so its styling is kept; the result is applied there.
    if (useLibass && isLibassAddonSubtitle(selectedSubtitle)) {
        runLibassAutomaticSubtitleSync(selectedSubtitle, candidateScope)
        return
    }

    if (!canAttachAddonSubtitleViaSidecar(selectedSubtitle)) {
        return
    }

    automaticSubtitleSyncJob?.cancel()
    AudioSyncFallback.stop(this)

    val sourceUrlAtStart = currentStreamUrl
    val sourceHeadersAtStart = currentHeaders.toMap()
    val selectedUrl = selectedSubtitle.url
    val candidatesAtStart = (_uiState.value.addonSubtitles + selectedSubtitle)
        .distinctBy { it.url }
    val candidateByUrl = candidatesAtStart.associateBy { it.url }

    // One download feeds both the sidecar renderer and the analysis. It completes with null
    // on failure or cancellation so neither side can wait on it forever.
    val selectedBodyDeferred = CompletableDeferred<String?>()
    val started = startSidecarAddonSubtitle(
        subtitle = selectedSubtitle,
        rawBodyLoader = {
            selectedBodyDeferred.await()
                ?: throw IllegalStateException("Subtitle body unavailable")
        },
    )
    if (!started) {
        return
    }

    player.trackSelectionParameters = player.trackSelectionParameters
        .buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        .build()

    val audioFallback = AudioSyncFallback.of(this)
    audioFallback?.arm()
    val statusRun = AutoSyncSyncedSubtitle.start(selectedUrl)

    automaticSubtitleSyncJob = scope.launch {
        launch {
            val body = try {
                AutomaticSubtitleSync.downloadSubtitleBody(
                    url = selectedUrl,
                    headers = selectedSubtitle.headers.orEmpty(),
                    languageHint = selectedSubtitle.lang,
                    episode = playingSubtitleEpisode(),
                )
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                Log.w(PlayerRuntimeController.TAG, "AUTO_SYNC_V2 subtitle download failed", error)
                null
            }
            selectedBodyDeferred.complete(body)
        }
        // The user can switch to a built-in track, turn subtitles off or open another stream while
        // this runs; the fallbacks below must then leave their choice alone.
        fun stillRelevant(): Boolean =
            currentStreamUrl == sourceUrlAtStart &&
                _uiState.value.selectedAddonSubtitle?.url == selectedUrl

        try {
            Log.d(
                PlayerRuntimeController.TAG,
                "AUTO_SYNC_V2 start scope=${candidateScope.name} " +
                    "lang=${selectedSubtitle.lang} candidates=${candidatesAtStart.size}",
            )
            var analysisOutcome: AutoSyncAnalysisOutcome? = null
            suspend fun search(withAlternatives: Boolean) = AutomaticSubtitleSync.findTimelineRetime(
                sourceKey = sourceUrlAtStart,
                episode = playingSubtitleEpisode(),
                sourceHeaders = sourceHeadersAtStart,
                selectedSubtitleUrl = selectedUrl,
                selectedSubtitleHeaders = selectedSubtitle.headers.orEmpty(),
                selectedSubtitleBodyDeferred = selectedBodyDeferred,
                preferredLanguage = selectedSubtitle.lang,
                alternativeSubtitles = if (withAlternatives) {
                    candidatesAtStart.map { it.toAutoSyncCandidate() }
                } else {
                    emptyList()
                },
                alternativeSubtitlesProvider = if (withAlternatives) {
                    { _uiState.value.addonSubtitles.map { it.toAutoSyncCandidate() } }
                } else {
                    null
                },
                onReferenceReady = {},
                onAnalysisOutcome = { outcome -> analysisOutcome = outcome },
            )
            var resolved = if (forceAudio) {
                null
            } else {
                search(withAlternatives = candidateScope == AutoSyncCandidateScope.STARTUP_SEARCH)
            }
            if (
                resolved == null && !forceAudio && stillRelevant() &&
                candidateScope.searchAfterSelectedFailed(analysisOutcome)
            ) {
                Log.d(
                    PlayerRuntimeController.TAG,
                    "AUTO_SYNC_V2 restored subtitle did not fit (outcome=$analysisOutcome), searching alternatives",
                )
                resolved = search(withAlternatives = true)
            }

            if (resolved == null) {
                if (!stillRelevant()) return@launch
                if (activeSidecarSubtitleKey == null) {
                    startSidecarAddonSubtitle(selectedSubtitle)
                }
                val audioTakesOver = analysisOutcome != AutoSyncAnalysisOutcome.SUBTITLE_UNAVAILABLE &&
                    audioFallback?.takeOver(selectedUrl) == true
                if (!audioTakesOver) {
                    audioFallback?.disarm()
                    AutoSyncSyncedSubtitle.mark(selectedUrl, analysisOutcome.failureState())
                }
                return@launch
            }

            audioFallback?.disarm()
            if (currentStreamUrl != sourceUrlAtStart) return@launch
            val activeSubtitleUrl = _uiState.value.selectedAddonSubtitle?.url
            if (activeSubtitleUrl != selectedUrl && activeSubtitleUrl != resolved.subtitleUrl) {
                return@launch
            }

            val chosenSubtitle = candidateByUrl[resolved.subtitleUrl]
                ?: _uiState.value.addonSubtitles.firstOrNull { it.url == resolved.subtitleUrl }
                ?: selectedSubtitle.takeIf { it.url == resolved.subtitleUrl }
                ?: return@launch

            // A confident match whose whole-film correction is within the user's tolerance keeps
            // the selected subtitle's original timing instead of retiming it.
            val toleranceMs = AutoSyncPreferences.syncToleranceMs.value
            val withinToleranceMs = toleranceMs.takeIf {
                it > 0 &&
                    resolved.subtitleUrl == selectedUrl &&
                    resolved.timeline.maxAlignmentShiftMs() <= it
            }
            val applied = when {
                withinToleranceMs != null -> activeSidecarSubtitleKey == selectedUrl
                resolved.subtitleUrl == selectedUrl -> {
                    applyAutoSyncSidecarTimeline(
                        sidecar = this@maybeRunAutomaticSubtitleSync,
                        url = selectedUrl,
                        timeline = resolved.timeline,
                    )
                }
                activeSidecarSubtitleKey == null &&
                    startSidecarAddonSubtitle(
                        subtitle = chosenSubtitle,
                        rawBodyLoader = resolved.subtitleBody?.let { body ->
                            suspend { body }
                        },
                    ) -> {
                    applyAutoSyncSidecarTimeline(
                        sidecar = this@maybeRunAutomaticSubtitleSync,
                        url = resolved.subtitleUrl,
                        timeline = resolved.timeline,
                    )
                }
                else -> {
                    replaceAutoSyncSidecarSubtitle(
                        sidecar = this@maybeRunAutomaticSubtitleSync,
                        expectedCurrentUrl = selectedUrl,
                        url = resolved.subtitleUrl,
                        headers = resolved.subtitleHeaders,
                        rawBody = resolved.subtitleBody,
                        useLibass = useLibass,
                        timeline = resolved.timeline,
                    )
                }
            }

            if (!applied) {
                if (!stillRelevant()) return@launch
                if (activeSidecarSubtitleKey == null) {
                    startSidecarAddonSubtitle(selectedSubtitle)
                }
                AutoSyncSyncedSubtitle.mark(selectedUrl, AutoSyncState.FAILED)
                return@launch
            }

            if (chosenSubtitle.url != selectedUrl) {
                _uiState.update {
                    it.copy(
                        selectedAddonSubtitle = chosenSubtitle,
                        selectedSubtitleTrackIndex = -1,
                    )
                }
                rememberAddonSubtitleSelection(chosenSubtitle)
            }
            if (!resolved.reused) setSubtitleDelayMs(targetMs = 0, showOverlay = false)
            AutoSyncSyncedSubtitle.publish(
                resolved.timeline.toAutoSyncDetails(chosenSubtitle.url, applied = withinToleranceMs == null),
            )
            AutoSyncSyncedSubtitle.mark(
                chosenSubtitle.url,
                if (withinToleranceMs != null) AutoSyncState.NOT_NEEDED else AutoSyncState.SYNCED,
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            audioFallback?.disarm()
            Log.w(PlayerRuntimeController.TAG, "AUTO_SYNC_V2 failed", error)
            if (!stillRelevant()) return@launch
            if (activeSidecarSubtitleKey == null) {
                startSidecarAddonSubtitle(selectedSubtitle)
            }
            AutoSyncSyncedSubtitle.mark(selectedUrl, AutoSyncState.FAILED)
        }
    }.also { job ->
        job.invokeOnCompletion {
            selectedBodyDeferred.complete(null)
            AutoSyncSyncedSubtitle.end(statusRun)
        }
    }
}

/**
 * mpv path. mpv exposes no embedded subtitle timing while it plays, so only the container's own
 * subtitle index can serve as the reference. The result is applied by loading a copy of the
 * subtitle whose timestamps are rewritten, which mpv shows in place of the original track.
 */
private fun PlayerRuntimeController.runMpvAutomaticSubtitleSync(
    selectedSubtitle: Subtitle,
    candidateScope: AutoSyncCandidateScope,
    forceAudio: Boolean,
) {
    automaticSubtitleSyncJob?.cancel()

    val sourceUrlAtStart = currentStreamUrl
    val sourceHeadersAtStart = currentHeaders.toMap()
    val selectedUrl = selectedSubtitle.url
    val candidatesAtStart = (_uiState.value.addonSubtitles + selectedSubtitle)
        .distinctBy { it.url }
    val candidateByUrl = candidatesAtStart.associateBy { it.url }

    AudioSyncFallback.stop(this)
    // Audio sync fallback: on mpv it hears the film through sampled spots only.
    val audioFallback = AudioSyncFallback.of(this)
    audioFallback?.arm()
    val statusRun = AutoSyncSyncedSubtitle.start(selectedUrl)

    automaticSubtitleSyncJob = scope.launch {
        fun streamUnchanged(): Boolean =
            currentStreamUrl == sourceUrlAtStart && isUsingMpvEngine()

        // Every way out of this run disarms the fallback, unless it took over the subtitle. A
        // cancelled run leaves it alone: the run that replaced it has armed it again.
        var audioTookOver = false
        try {
            Log.d(
                PlayerRuntimeController.TAG,
                "AUTO_SYNC_V2 mpv start scope=${candidateScope.name} " +
                    "lang=${selectedSubtitle.lang} candidates=${candidatesAtStart.size}",
            )
            var analysisOutcome: AutoSyncAnalysisOutcome? = null
            suspend fun search(withAlternatives: Boolean) = AutomaticSubtitleSync.findTimelineRetime(
                sourceKey = sourceUrlAtStart,
                episode = playingSubtitleEpisode(),
                sourceHeaders = sourceHeadersAtStart,
                selectedSubtitleUrl = selectedUrl,
                selectedSubtitleHeaders = selectedSubtitle.headers.orEmpty(),
                preferredLanguage = selectedSubtitle.lang,
                alternativeSubtitles = if (withAlternatives) {
                    candidatesAtStart.map { it.toAutoSyncCandidate() }
                } else {
                    emptyList()
                },
                alternativeSubtitlesProvider = if (withAlternatives) {
                    { _uiState.value.addonSubtitles.map { it.toAutoSyncCandidate() } }
                } else {
                    null
                },
                onAnalysisOutcome = { outcome -> analysisOutcome = outcome },
                allowLiveReference = false,
            )
            var resolved = if (forceAudio) {
                null
            } else {
                search(withAlternatives = candidateScope == AutoSyncCandidateScope.STARTUP_SEARCH)
            }
            if (
                resolved == null && !forceAudio && streamUnchanged() &&
                _uiState.value.selectedAddonSubtitle?.url == selectedUrl &&
                candidateScope.searchAfterSelectedFailed(analysisOutcome)
            ) {
                Log.d(
                    PlayerRuntimeController.TAG,
                    "AUTO_SYNC_V2 mpv restored subtitle did not fit (outcome=$analysisOutcome), searching alternatives",
                )
                resolved = search(withAlternatives = true)
            }

            // The plain selection loads the original file; let it land so it cannot replace
            // the synced copy afterwards.
            mpvAddonSubtitleSelectionJob?.join()
            if (!streamUnchanged()) return@launch
            val activeSubtitleUrl = _uiState.value.selectedAddonSubtitle?.url
            if (resolved == null) {
                Log.d(PlayerRuntimeController.TAG, "AUTO_SYNC_V2 mpv no match outcome=$analysisOutcome")
                if (activeSubtitleUrl == selectedUrl) {
                    audioTookOver = analysisOutcome != AutoSyncAnalysisOutcome.SUBTITLE_UNAVAILABLE &&
                        audioFallback?.takeOver(selectedUrl) == true
                    if (!audioTookOver) {
                        AutoSyncSyncedSubtitle.mark(selectedUrl, analysisOutcome.failureState())
                    }
                }
                return@launch
            }
            if (activeSubtitleUrl != selectedUrl && activeSubtitleUrl != resolved.subtitleUrl) {
                return@launch
            }

            val chosenSubtitle = candidateByUrl[resolved.subtitleUrl]
                ?: _uiState.value.addonSubtitles.firstOrNull { it.url == resolved.subtitleUrl }
                ?: return@launch

            // A confident match whose whole-film correction is within the user's tolerance keeps
            // the selected subtitle's original timing instead of retiming it.
            val toleranceMs = AutoSyncPreferences.syncToleranceMs.value
            val withinTolerance = toleranceMs > 0 &&
                resolved.subtitleUrl == selectedUrl &&
                resolved.timeline.maxAlignmentShiftMs() <= toleranceMs
            if (!withinTolerance) {
                val path = writeMpvAutoSyncedSubtitle(chosenSubtitle, resolved)
                if (!streamUnchanged() || _uiState.value.selectedAddonSubtitle?.url != activeSubtitleUrl) {
                    return@launch
                }
                val wasPlaying = isPlaybackCurrentlyPlaying()
                val added = path != null && mpvView?.addAndSelectExternalSubtitle(
                    url = path,
                    title = buildAddonSubtitleTrackId(chosenSubtitle),
                    language = PlayerSubtitleUtils.normalizeLanguageCode(chosenSubtitle.lang),
                ) == true
                if (!added) {
                    if (activeSubtitleUrl == selectedUrl) {
                        AutoSyncSyncedSubtitle.mark(selectedUrl, AutoSyncState.FAILED)
                    }
                    return@launch
                }
                keepMpvPlayingIfNeeded(wasPlaying)
            }

            if (chosenSubtitle.url != selectedUrl) {
                _uiState.update {
                    it.copy(
                        selectedAddonSubtitle = chosenSubtitle,
                        selectedSubtitleTrackIndex = -1,
                    )
                }
                rememberAddonSubtitleSelection(chosenSubtitle)
            }
            if (!withinTolerance) updateMpvAvailableTracks()
            if (!resolved.reused) setSubtitleDelayMs(targetMs = 0, showOverlay = false)
            AutoSyncSyncedSubtitle.publish(
                resolved.timeline.toAutoSyncDetails(chosenSubtitle.url, applied = !withinTolerance),
            )
            AutoSyncSyncedSubtitle.mark(
                chosenSubtitle.url,
                if (withinTolerance) AutoSyncState.NOT_NEEDED else AutoSyncState.SYNCED,
            )
            Log.d(
                PlayerRuntimeController.TAG,
                "AUTO_SYNC_V2 mpv applied id=${chosenSubtitle.id} " +
                    "switched=${chosenSubtitle.url != selectedUrl} keptTiming=$withinTolerance " +
                    "source=${resolved.timeline.alignmentSource} " +
                    "scale=${resolved.timeline.alignmentScale} " +
                    "interceptMs=${resolved.timeline.alignmentInterceptMs.toLong()}",
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            Log.w(PlayerRuntimeController.TAG, "AUTO_SYNC_V2 mpv failed", error)
            if (streamUnchanged() && _uiState.value.selectedAddonSubtitle?.url == selectedUrl) {
                AutoSyncSyncedSubtitle.mark(selectedUrl, AutoSyncState.FAILED)
            }
        } finally {
            if (!audioTookOver && isActive) audioFallback?.disarm()
        }
    }.also { job ->
        job.invokeOnCompletion { AutoSyncSyncedSubtitle.end(statusRun) }
    }
}

internal fun PlayerRuntimeController.isLibassAddonSubtitle(subtitle: Subtitle): Boolean =
    PlayerSubtitleUtils.mimeTypeFromUrl(subtitle.url) == MimeTypes.TEXT_SSA &&
        _exoPlayer?.getAssHandlerCompat() != null

/**
 * ExoPlayer path for ASS/SSA add-on subtitles drawn by libass. The analysis is the same as for the
 * sidecar renderer, while libass keeps showing the original. A confident result is applied by
 * loading a copy of the subtitle whose timestamps are rewritten into libass's track for it
 * ([AutoSyncLibassSubtitles]), so styling is kept and the media source is not reloaded.
 *
 * The startup search tries ASS/SSA candidates first, so the styling is kept whenever one fits.
 * Only when none does are the other formats tried, and a fitting SRT/VTT is shown by the sidecar
 * renderer: a synced subtitle without styling beats a styled one that is out of sync.
 */
private fun PlayerRuntimeController.runLibassAutomaticSubtitleSync(
    selectedSubtitle: Subtitle,
    candidateScope: AutoSyncCandidateScope,
) {
    automaticSubtitleSyncJob?.cancel()
    val player = _exoPlayer ?: return

    val sourceUrlAtStart = currentStreamUrl
    val sourceHeadersAtStart = currentHeaders.toMap()
    val selectedUrl = selectedSubtitle.url
    fun Subtitle.isAss() = PlayerSubtitleUtils.mimeTypeFromUrl(url) == MimeTypes.TEXT_SSA
    val candidatesAtStart = (_uiState.value.addonSubtitles + selectedSubtitle)
        .distinctBy { it.url }
    val candidateByUrl = candidatesAtStart.associateBy { it.url }
    val statusRun = AutoSyncSyncedSubtitle.start(selectedUrl)

    automaticSubtitleSyncJob = scope.launch {
        fun streamUnchanged(): Boolean =
            currentStreamUrl == sourceUrlAtStart && _exoPlayer === player && !isUsingMpvEngine()

        fun stillRelevant(): Boolean =
            streamUnchanged() && _uiState.value.selectedAddonSubtitle?.url == selectedUrl

        try {
            Log.d(
                PlayerRuntimeController.TAG,
                "AUTO_SYNC_V2 libass start scope=${candidateScope.name} " +
                    "lang=${selectedSubtitle.lang} candidates=${candidatesAtStart.size}",
            )
            var analysisOutcome: AutoSyncAnalysisOutcome? = null
            var startupSearch = candidateScope == AutoSyncCandidateScope.STARTUP_SEARCH
            suspend fun search(ass: Boolean) = AutomaticSubtitleSync.findTimelineRetime(
                sourceKey = sourceUrlAtStart,
                episode = playingSubtitleEpisode(),
                sourceHeaders = sourceHeadersAtStart,
                selectedSubtitleUrl = selectedUrl,
                selectedSubtitleHeaders = selectedSubtitle.headers.orEmpty(),
                preferredLanguage = selectedSubtitle.lang,
                alternativeSubtitles = if (startupSearch) {
                    candidatesAtStart.filter { it.isAss() == ass }.map { it.toAutoSyncCandidate() }
                } else {
                    emptyList()
                },
                alternativeSubtitlesProvider = if (startupSearch) {
                    {
                        _uiState.value.addonSubtitles
                            .filter { it.isAss() == ass }
                            .map { it.toAutoSyncCandidate() }
                    }
                } else {
                    null
                },
                onAnalysisOutcome = { outcome -> analysisOutcome = outcome },
            )
            var resolved = search(ass = true)
            if (
                resolved == null && stillRelevant() &&
                candidateScope.searchAfterSelectedFailed(analysisOutcome)
            ) {
                Log.d(
                    PlayerRuntimeController.TAG,
                    "AUTO_SYNC_V2 libass restored subtitle did not fit (outcome=$analysisOutcome), searching alternatives",
                )
                startupSearch = true
                resolved = search(ass = true)
            }
            // No ASS/SSA fits: try the other formats, unless the video has nothing to compare with.
            if (
                resolved == null && startupSearch && streamUnchanged() &&
                analysisOutcome != AutoSyncAnalysisOutcome.NO_SUBTITLE_TRACKS &&
                analysisOutcome != AutoSyncAnalysisOutcome.NO_USABLE_REFERENCE &&
                _uiState.value.addonSubtitles.any { !it.isAss() }
            ) {
                resolved = search(ass = false)
            }

            if (!streamUnchanged()) return@launch
            val activeSubtitleUrl = _uiState.value.selectedAddonSubtitle?.url
            if (resolved == null) {
                Log.d(PlayerRuntimeController.TAG, "AUTO_SYNC_V2 libass no match outcome=$analysisOutcome")
                if (activeSubtitleUrl == selectedUrl) {
                    AutoSyncSyncedSubtitle.mark(selectedUrl, analysisOutcome.failureState())
                }
                return@launch
            }
            if (activeSubtitleUrl != selectedUrl && activeSubtitleUrl != resolved.subtitleUrl) {
                return@launch
            }

            val chosenSubtitle = candidateByUrl[resolved.subtitleUrl]
                ?: _uiState.value.addonSubtitles.firstOrNull { it.url == resolved.subtitleUrl }
                ?: return@launch

            // A confident match whose whole-film correction is within the user's tolerance keeps
            // the selected subtitle's original timing instead of retiming it.
            val toleranceMs = AutoSyncPreferences.syncToleranceMs.value
            val withinTolerance = toleranceMs > 0 &&
                resolved.subtitleUrl == selectedUrl &&
                resolved.timeline.maxAlignmentShiftMs() <= toleranceMs
            val applied = withinTolerance || applyLibassAutoSyncResult(
                player = player,
                selectedSubtitle = selectedSubtitle,
                chosenSubtitle = chosenSubtitle,
                resolved = resolved,
                stillApplicable = {
                    streamUnchanged() &&
                        _uiState.value.selectedAddonSubtitle?.url.let {
                            it == selectedUrl || it == chosenSubtitle.url
                        }
                },
            )
            if (!applied) {
                if (stillRelevant()) AutoSyncSyncedSubtitle.mark(selectedUrl, AutoSyncState.FAILED)
                return@launch
            }

            if (chosenSubtitle.url != selectedUrl) {
                _uiState.update {
                    it.copy(
                        selectedAddonSubtitle = chosenSubtitle,
                        selectedSubtitleTrackIndex = -1,
                    )
                }
                rememberAddonSubtitleSelection(chosenSubtitle)
            }
            if (!resolved.reused) setSubtitleDelayMs(targetMs = 0, showOverlay = false)
            AutoSyncSyncedSubtitle.publish(
                resolved.timeline.toAutoSyncDetails(chosenSubtitle.url, applied = !withinTolerance),
            )
            AutoSyncSyncedSubtitle.mark(
                chosenSubtitle.url,
                if (withinTolerance) AutoSyncState.NOT_NEEDED else AutoSyncState.SYNCED,
            )
            Log.d(
                PlayerRuntimeController.TAG,
                "AUTO_SYNC_V2 libass applied id=${chosenSubtitle.id} " +
                    "switched=${chosenSubtitle.url != selectedUrl} keptTiming=$withinTolerance " +
                    "source=${resolved.timeline.alignmentSource} " +
                    "scale=${resolved.timeline.alignmentScale} " +
                    "interceptMs=${resolved.timeline.alignmentInterceptMs.toLong()}",
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            Log.w(PlayerRuntimeController.TAG, "AUTO_SYNC_V2 libass failed", error)
            if (stillRelevant()) AutoSyncSyncedSubtitle.mark(selectedUrl, AutoSyncState.FAILED)
        }
    }.also { job ->
        job.invokeOnCompletion { AutoSyncSyncedSubtitle.end(statusRun) }
    }
}

/**
 * Applies [resolved] for the libass path. An ASS/SSA result is retimed as text and loaded into
 * libass's track, after Nuvio's own switch when AutoSync picked another ASS file. An SRT/VTT result
 * (no ASS/SSA fitted) is shown by the sidecar renderer and retimed there; if that fails, the
 * selected ASS subtitle is put back, so the viewer is never left without a subtitle.
 */
private suspend fun PlayerRuntimeController.applyLibassAutoSyncResult(
    player: ExoPlayer,
    selectedSubtitle: Subtitle,
    chosenSubtitle: Subtitle,
    resolved: AutoSyncResolvedTimeline,
    stillApplicable: () -> Boolean,
): Boolean {
    val selectedUrl = selectedSubtitle.url
    if (PlayerSubtitleUtils.mimeTypeFromUrl(chosenSubtitle.url) != MimeTypes.TEXT_SSA) {
        if (!canAttachAddonSubtitleViaSidecar(chosenSubtitle) || !stillApplicable()) return false
        disableSubtitles()
        pendingAddonSubtitleLanguage = null
        pendingAddonSubtitleTrackId = null
        pendingAudioSelectionAfterSubtitleRefresh = null
        val applied = startSidecarAddonSubtitle(
            subtitle = chosenSubtitle,
            rawBodyLoader = resolved.subtitleBody?.let { body -> suspend { body } },
        ) && applyAutoSyncSidecarTimeline(
            sidecar = this,
            url = chosenSubtitle.url,
            timeline = resolved.timeline,
        )
        if (!applied) {
            stopSidecarAddonSubtitle()
            selectAddonSubtitle(selectedSubtitle)
        }
        return applied
    }

    val assHandler = player.getAssHandlerCompat() ?: return false
    val body = resolved.subtitleBody
        ?: downloadSubtitleBody(chosenSubtitle.url, chosenSubtitle.lang, chosenSubtitle.headers)
    val retimed = withContext(AutomaticSubtitleSync.autoSyncDispatcher) {
        AutoSyncSubtitleTextRetimer.retime(
            body = SubtitleMojibakeSanitizer.sanitize(body).toString(),
            timeline = resolved.timeline,
        )
    } ?: return false
    if (!stillApplicable()) return false
    if (chosenSubtitle.url != selectedUrl) selectAddonSubtitle(chosenSubtitle)
    AutoSyncLibassSubtitles.apply(
        assHandler = assHandler,
        trackId = buildAddonSubtitleTrackId(chosenSubtitle),
        retimedText = retimed,
    )
    return true
}

/**
 * Writes [subtitle] with the AutoSync timeline applied next to the plain mpv subtitle cache, and
 * returns its path, or null when its format cannot be retimed. The name follows the content, so
 * mpv's `cached` sub-add reuses the track when the same result is applied again.
 */
private suspend fun PlayerRuntimeController.writeMpvAutoSyncedSubtitle(
    subtitle: Subtitle,
    resolved: AutoSyncResolvedTimeline,
): String? {
    val body = resolved.subtitleBody
        ?: downloadSubtitleBody(subtitle.url, subtitle.lang, subtitle.headers)
    val retimed = withContext(AutomaticSubtitleSync.autoSyncDispatcher) {
        AutoSyncSubtitleTextRetimer.retime(
            body = SubtitleMojibakeSanitizer.sanitize(body).toString(),
            timeline = resolved.timeline,
        )
    } ?: return null
    return withContext(Dispatchers.IO) {
        val cacheDir = File(context.cacheDir, "subtitles").also { it.mkdirs() }
        val prefix = "mpv_autosync_${Integer.toHexString(subtitle.id.hashCode())}_"
        val extension = when {
            retimed.trimStart().startsWith("WEBVTT") -> "vtt"
            retimed.contains("[Events]", ignoreCase = true) -> "ass"
            else -> "srt"
        }
        val file = File(cacheDir, "$prefix${Integer.toHexString(retimed.hashCode())}.$extension")
        cacheDir.listFiles { candidate -> candidate.name.startsWith(prefix) && candidate != file }
            ?.forEach { it.delete() }
        file.writeText(retimed, Charsets.UTF_8)
        file.absolutePath
    }
}

private fun Subtitle.toAutoSyncCandidate() = AutoSyncSubtitleCandidate(
    url = url,
    language = lang,
    name = addonName.ifBlank { id },
)

private fun AutoSyncAnalysisOutcome?.failureState(): AutoSyncState =
    when (this) {
        AutoSyncAnalysisOutcome.NO_FIT -> AutoSyncState.NO_FIT
        AutoSyncAnalysisOutcome.NO_SUBTITLE_TRACKS,
        AutoSyncAnalysisOutcome.NO_USABLE_REFERENCE,
        -> AutoSyncState.NO_REFERENCE
        AutoSyncAnalysisOutcome.SUBTITLE_UNAVAILABLE,
        AutoSyncAnalysisOutcome.INCONCLUSIVE,
        null,
        -> AutoSyncState.FAILED
    }
