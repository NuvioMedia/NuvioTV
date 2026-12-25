package com.nuvio.tv.ui.screens.player

import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.extractor.ExtractorsFactory
import com.nuvio.tv.core.torrent.TorrentState
import com.nuvio.tv.domain.model.Subtitle
import com.nuvio.tv.ui.screens.player.audiosync.AudioSyncFallback
import com.nuvio.tv.ui.screens.player.audiosync.AudioSyncSettings
import com.nuvio.tv.ui.screens.player.audiosync.AudioSyncTaps
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncAnalysisOutcome
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncCandidateScope
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncExtractorsFactory
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncFinalStatus
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncLibassSubtitles
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncPreferences
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncProgressiveProposal
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncProgressiveSession
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncRetimedCue
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncState
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncSubtitleCandidate
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncSubtitleCueParser
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncSubtitleKey
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncSubtitleTextRetimer
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncSyncedSubtitle
import com.nuvio.tv.ui.screens.player.autosync.AutomaticSubtitleSync
import com.nuvio.tv.ui.screens.player.autosync.EmbeddedSubtitleTimelineLoader
import com.nuvio.tv.ui.screens.player.autosync.PreparedAutoSyncSidecar
import com.nuvio.tv.ui.screens.player.autosync.commitAutoSyncSidecar
import com.nuvio.tv.ui.screens.player.autosync.prepareAutoSyncSidecar
import com.nuvio.tv.ui.screens.player.autosync.searchAfterSelectedFailed
import com.nuvio.tv.ui.screens.player.autosync.toAutoSyncDetails
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Thin TV adapter around the feature-owned progressive AutoSync V2 pipeline. */

private const val SHARED_PROVIDER_GRACE_BUDGET_MS = 10_000L

/** Only follow renewed stream URLs when the file itself can be identified. */
internal fun PlayerRuntimeController.subtitleSyncMediaKey(): String {
    val state = _uiState.value
    val hash = currentVideoHash?.lowercase()
    val size = currentVideoSize
    val url = currentStreamUrl
    val videoId = currentVideoId
    val file = when {
        currentStreamBluray != null || discTitlePlaylists.isNotEmpty() -> "disc:${state.currentDiscTitle}:$url"
        hash != null && hash.matches(Regex("[0-9a-f]{16}")) && hash.any { it != '0' } &&
            size != null && size > 0L -> "video:$hash:$size"
        else -> torrentSyncKey(state, url)
            ?: currentFilenameHint?.trim()?.takeIf { it.isNotEmpty() && !videoId.isNullOrBlank() && !isTorrentStream }
                ?.let { "file:$it" }
            ?: "url:$url"
    }
    return "${videoId ?: contentId}:$currentSeason:$currentEpisode:$file"
}

private fun PlayerRuntimeController.torrentSyncKey(state: PlayerUiState, url: String): String? {
    val infoHash: String
    val index: Int
    if (isTorrentStream) {
        // The UI can still hold the original torrent link or an empty URL. Only trust
        // the file the engine actually selected for the current loopback route.
        val active = torrentService.state.value as? TorrentState.Streaming ?: return null
        if (active.localUrl != url) return null
        infoHash = active.infoHash
        index = active.fileIndex
    } else {
        if (state.currentStreamUrl != url) return null
        infoHash = state.currentStreamInfoHash?.lowercase() ?: return null
        index = state.currentStreamFileIdx ?: return null
    }
    if (index < 0 || infoHash.all { it == '0' } || !infoHash.matches(Regex("[0-9a-f]{40}|[0-9a-f]{64}"))) return null
    return "torrent:$infoHash:$index"
}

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

/** Invalidates any in-flight automatic sync after explicit user subtitle or delay input. */
internal fun PlayerRuntimeController.invalidateAutomaticSubtitleSyncUserIntent() {
    autoSyncUserIntentGeneration++
    cancelAutomaticSubtitleSync()
}

/** Invalidates any in-flight automatic sync on stream/episode change, player rebuild or disposal. */
internal fun PlayerRuntimeController.invalidateAutomaticSubtitleSyncPlayback() {
    autoSyncPlaybackGeneration++
    autoSyncUserIntentGeneration++
    activeMpvAutoSyncTrackId = null
    activeLibassAutoSyncTrackId = null
    cancelAutomaticSubtitleSync()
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
        invalidateAutomaticSubtitleSyncUserIntent()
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
        runLibassAutomaticSubtitleSync(selectedSubtitle, candidateScope, forceAudio)
        return
    }

    if (!canAttachAddonSubtitleViaSidecar(selectedSubtitle)) {
        return
    }

    automaticSubtitleSyncJob?.cancel()
    AudioSyncFallback.stop(this)

    val runId = ++autoSyncRunIdCounter
    val playbackGenAtStart = autoSyncPlaybackGeneration
    val intentGenAtStart = autoSyncUserIntentGeneration
    val sourceUrlAtStart = currentStreamUrl
    val sourceHeadersAtStart = currentHeaders.toMap()
    val selectedUrl = selectedSubtitle.url
    val selectedHeaders = selectedSubtitle.headers.orEmpty()
    val originalKey = AutoSyncSubtitleKey.of(selectedUrl, selectedHeaders)
    val candidatesAtStart = (_uiState.value.addonSubtitles + selectedSubtitle)
        .distinctBy { it.toSubtitleKey() }
    val candidateByKey = candidatesAtStart.associateBy { it.toSubtitleKey() }
    val toleranceMs = AutoSyncPreferences.syncToleranceMs.value
    val sharedCandidateDeadlineMs = SystemClock.elapsedRealtime() + SHARED_PROVIDER_GRACE_BUDGET_MS

    // One download feeds both the sidecar renderer and the analysis. It completes with null
    // on failure or cancellation so neither side can wait on it forever. If AutoSync is
    // cancelled (e.g. user adjusts delay) before the download completes, the sidecar falls
    // back to downloading directly instead of clearing the subtitle.
    val selectedBodyDeferred = CompletableDeferred<String?>()
    val autoSyncCancelled = AtomicBoolean(false)
    val started = startSidecarAddonSubtitle(
        subtitle = selectedSubtitle,
        rawBodyLoader = {
            val shared = selectedBodyDeferred.await()
            when {
                shared != null -> shared
                autoSyncCancelled.get() -> downloadSubtitleBody(
                    url = selectedSubtitle.url,
                    languageHint = selectedSubtitle.lang,
                    headers = selectedSubtitle.headers,
                )
                else -> throw IllegalStateException("Subtitle body unavailable")
            }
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
    val ui = AutoSyncRunUi(
        controller = this,
        selectedSubtitle = selectedSubtitle,
        originalKey = originalKey,
        candidateByKey = candidateByKey,
        mediaKey = subtitleSyncMediaKey(),
        audioFallback = audioFallback,
        initialStatusRun = statusRun,
    )

    automaticSubtitleSyncJob = scope.launch {
        // Original selection's on-screen timing, so the first switch can wait for a dialogue gap.
        var originalVisibleCues: List<AutoSyncRetimedCue>? = null
        launch {
            val body = try {
                AutomaticSubtitleSync.downloadSubtitleBody(
                    url = selectedUrl,
                    headers = selectedHeaders,
                    languageHint = selectedSubtitle.lang,
                    episode = playingSubtitleEpisode(),
                )
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                Log.w(PlayerRuntimeController.TAG, "AUTO_SYNC_V2 subtitle download failed: ${error.message}")
                null
            }
            selectedBodyDeferred.complete(body)
            if (body != null) {
                originalVisibleCues = withContext(AutomaticSubtitleSync.autoSyncDispatcher) {
                    runCatching {
                        AutoSyncSubtitleCueParser.parse(body, selectedUrl)
                            .map { AutoSyncRetimedCue(it.startTimeMs, it.endTimeMs, it.startTimeMs, it.endTimeMs) }
                            .sortedBy { it.startTimeMs }
                    }.getOrNull()
                }
            }
        }

        lateinit var session: AutoSyncProgressiveSession<PreparedAutoSyncSidecar>

        fun isOwnerValid(): Boolean =
            autoSyncPlaybackGeneration == playbackGenAtStart &&
                autoSyncUserIntentGeneration == intentGenAtStart &&
                currentStreamUrl == sourceUrlAtStart &&
                _exoPlayer === player &&
                !isUsingMpvEngine() &&
                _uiState.value.selectedAddonSubtitle?.toSubtitleKey() == session.expectedActiveKey

        session = AutoSyncProgressiveSession(
            runId = runId,
            originalKey = originalKey,
            syncToleranceMs = toleranceMs,
            clockMs = { SystemClock.elapsedRealtime() },
            delayFn = { ms -> delay(ms) },
            isOwnerValid = ::isOwnerValid,
            currentPlaybackPositionMs = { player.currentPosition.coerceAtLeast(0L) },
            isPlaybackPaused = { !player.isPlaying },
            originalCuesProvider = { originalVisibleCues },
            prepare = { proposal ->
                prepareAutoSyncSidecar(
                    sidecar = this@maybeRunAutomaticSubtitleSync,
                    url = proposal.subtitleUrl,
                    headers = proposal.subtitleHeaders,
                    rawBody = proposal.subtitleBody,
                    useLibass = useLibass,
                    timeline = proposal.timeline,
                )
            },
            commit = { proposal, prepared, expectedKey ->
                if (!isOwnerValid()) return@AutoSyncProgressiveSession false
                if (ui.resolveSubtitle(proposal) == null) return@AutoSyncProgressiveSession false
                val expectedGen = currentSidecarGenerationFor(expectedKey.url)
                commitAutoSyncSidecar(
                    sidecar = this@maybeRunAutomaticSubtitleSync,
                    expectedCurrentUrl = expectedKey.url,
                    expectedGeneration = expectedGen,
                    prepared = prepared,
                )
            },
            onApplied = { proposal, keptOriginal -> ui.onApplied(proposal, keptOriginal) },
        )
        session.start(this)

        var audioTookOver = false
        try {
            Log.d(
                PlayerRuntimeController.TAG,
                "AUTO_SYNC_V2 start run=$runId scope=${candidateScope.name} " +
                    "lang=${selectedSubtitle.lang} candidates=${candidatesAtStart.size}",
            )
            var analysisOutcome: AutoSyncAnalysisOutcome? = null
            suspend fun search(withAlternatives: Boolean) = AutomaticSubtitleSync.findTimelineRetime(
                sourceKey = sourceUrlAtStart,
                mediaKey = ui.mediaKey,
                resuming = autoSyncResumeSourceUrl == sourceUrlAtStart,
                episode = playingSubtitleEpisode(),
                sourceHeaders = sourceHeadersAtStart,
                selectedSubtitleUrl = selectedUrl,
                selectedSubtitleHeaders = selectedHeaders,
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
                alternativesLoading = { _uiState.value.isLoadingAddonSubtitles },
                onReferenceReady = {},
                onAnalysisOutcome = { outcome -> analysisOutcome = outcome },
                runId = runId,
                onProposal = session::offer,
                cacheOnReturn = false,
                sharedCandidateDeadlineMs = sharedCandidateDeadlineMs,
            )

            val initialResolved = if (forceAudio) {
                null
            } else {
                search(withAlternatives = candidateScope == AutoSyncCandidateScope.STARTUP_SEARCH)
            }
            if (
                initialResolved == null &&
                !forceAudio &&
                session.currentApplied == null &&
                isOwnerValid() &&
                candidateScope.searchAfterSelectedFailed(analysisOutcome)
            ) {
                Log.d(
                    PlayerRuntimeController.TAG,
                    "AUTO_SYNC_V2 restored subtitle did not fit (outcome=$analysisOutcome), searching alternatives",
                )
                search(withAlternatives = true)
            }

            val summary = session.finishAndDrain(
                finalProposal = null,
                terminalOutcome = analysisOutcome,
            )
            if (!summary.ownerStillValid || !isOwnerValid()) return@launch

            val finalApplied = summary.applied
            if (finalApplied == null) {
                if (activeSidecarSubtitleKey == null) {
                    startSidecarAddonSubtitle(selectedSubtitle)
                }
                audioTookOver = analysisOutcome != AutoSyncAnalysisOutcome.SUBTITLE_UNAVAILABLE &&
                    audioFallback?.takeOver(selectedUrl) == true
                if (!audioTookOver) {
                    audioFallback?.disarm()
                    ui.markStatusIfChanged(selectedUrl, summary.finalStatus.toAutoSyncState())
                }
                return@launch
            }

            audioFallback?.disarm()
            ui.onFinished(finalApplied, summary.finalStatus.toAutoSyncState())
            Log.d(
                PlayerRuntimeController.TAG,
                "AUTO_SYNC_V2 finish run=$runId status=${summary.finalStatus} " +
                    "switches=${summary.metrics.switchCount} failed=${summary.metrics.failedUpgrades} " +
                    "firstMs=${summary.metrics.timeToFirstAppliedMs} finalMs=${summary.metrics.timeToFinalAppliedMs}",
            )
        } catch (cancel: CancellationException) {
            autoSyncCancelled.set(true)
            session.cancel()
            throw cancel
        } catch (error: Throwable) {
            session.cancel()
            Log.w(PlayerRuntimeController.TAG, "AUTO_SYNC_V2 failed: ${error.message}")
            val applied = session.currentApplied
            if (isOwnerValid()) {
                if (applied == null) {
                    audioFallback?.disarm()
                    if (activeSidecarSubtitleKey == null) {
                        startSidecarAddonSubtitle(selectedSubtitle)
                    }
                    ui.markStatusIfChanged(selectedUrl, AutoSyncState.FAILED)
                } else if (applied.partial) {
                    ui.markStatusIfChanged(applied.subtitleUrl, AutoSyncState.PARTIAL)
                }
            }
        } finally {
            if (!audioTookOver && isActive) audioFallback?.disarm()
        }
    }.also { job ->
        job.invokeOnCompletion { cause ->
            if (cause is CancellationException) autoSyncCancelled.set(true)
            selectedBodyDeferred.complete(null)
            ui.endActiveInProgress()
        }
    }
}

/**
 * mpv path. mpv exposes no embedded subtitle timing while it plays, so only the container's own
 * subtitle index can serve as the reference. Improvements are prepared as content-keyed files
 * off the main thread and swapped via [NuvioMpvSurfaceView.replaceExternalSubtitle] without
 * piling up duplicate external tracks or altering play/pause state.
 */
private fun PlayerRuntimeController.runMpvAutomaticSubtitleSync(
    selectedSubtitle: Subtitle,
    candidateScope: AutoSyncCandidateScope,
    forceAudio: Boolean,
) {
    automaticSubtitleSyncJob?.cancel()
    AudioSyncFallback.stop(this)

    val runId = ++autoSyncRunIdCounter
    val playbackGenAtStart = autoSyncPlaybackGeneration
    val intentGenAtStart = autoSyncUserIntentGeneration
    val sourceUrlAtStart = currentStreamUrl
    val sourceHeadersAtStart = currentHeaders.toMap()
    val selectedUrl = selectedSubtitle.url
    val selectedHeaders = selectedSubtitle.headers.orEmpty()
    val originalKey = AutoSyncSubtitleKey.of(selectedUrl, selectedHeaders)
    val candidatesAtStart = (_uiState.value.addonSubtitles + selectedSubtitle)
        .distinctBy { it.toSubtitleKey() }
    val candidateByKey = candidatesAtStart.associateBy { it.toSubtitleKey() }
    val toleranceMs = AutoSyncPreferences.syncToleranceMs.value
    val sharedCandidateDeadlineMs = SystemClock.elapsedRealtime() + SHARED_PROVIDER_GRACE_BUDGET_MS

    val audioFallback = AudioSyncFallback.of(this)
    audioFallback?.arm()
    val statusRun = AutoSyncSyncedSubtitle.start(selectedUrl)
    val selectionJob = mpvAddonSubtitleSelectionJob
    val ui = AutoSyncRunUi(
        controller = this,
        selectedSubtitle = selectedSubtitle,
        originalKey = originalKey,
        candidateByKey = candidateByKey,
        mediaKey = subtitleSyncMediaKey(),
        audioFallback = audioFallback,
        initialStatusRun = statusRun,
    )

    automaticSubtitleSyncJob = scope.launch {
        lateinit var session: AutoSyncProgressiveSession<Pair<Subtitle, String>>

        fun isOwnerValid(requireSelectionSettled: Boolean = false): Boolean {
            if (
                autoSyncPlaybackGeneration != playbackGenAtStart ||
                autoSyncUserIntentGeneration != intentGenAtStart ||
                currentStreamUrl != sourceUrlAtStart ||
                !isUsingMpvEngine()
            ) {
                return false
            }
            val currentSelectionKey = _uiState.value.selectedAddonSubtitle?.toSubtitleKey()
            if (currentSelectionKey == session.expectedActiveKey) return true
            // On mpv, selectAddonSubtitle() downloads the subtitle asynchronously before updating
            // selectedAddonSubtitle; allow ownership while that initial selection job is in flight.
            return !requireSelectionSettled &&
                selectionJob?.isActive == true &&
                session.currentApplied == null
        }

        session = AutoSyncProgressiveSession(
            runId = runId,
            originalKey = originalKey,
            syncToleranceMs = toleranceMs,
            clockMs = { SystemClock.elapsedRealtime() },
            delayFn = { ms -> delay(ms) },
            isOwnerValid = { isOwnerValid(requireSelectionSettled = false) },
            currentPlaybackPositionMs = { mpvView?.currentPositionMs()?.coerceAtLeast(0L) ?: 0L },
            isPlaybackPaused = { !isPlaybackCurrentlyPlaying() },
            prepare = { proposal ->
                val chosen = ui.resolveSubtitle(proposal) ?: return@AutoSyncProgressiveSession null
                val path = writeMpvAutoSyncedSubtitle(chosen, proposal)
                    ?: return@AutoSyncProgressiveSession null
                chosen to path
            },
            commit = { _, prepared, _ ->
                // Let the plain original selection finish first so it cannot overwrite the synced copy.
                selectionJob?.join()
                if (!isOwnerValid(requireSelectionSettled = true)) return@AutoSyncProgressiveSession false
                val (chosen, path) = prepared
                val view = mpvView ?: return@AutoSyncProgressiveSession false
                val wasPlaying = isPlaybackCurrentlyPlaying()
                val previousTrackId = activeMpvAutoSyncTrackId
                val newTrackId = view.replaceExternalSubtitle(
                    path = path,
                    title = buildAddonSubtitleTrackId(chosen),
                    language = PlayerSubtitleUtils.normalizeLanguageCode(chosen.lang),
                    replaceTrackId = previousTrackId,
                ) ?: return@AutoSyncProgressiveSession false
                activeMpvAutoSyncTrackId = newTrackId
                keepMpvPlayingIfNeeded(wasPlaying)
                updateMpvAvailableTracks()
                true
            },
            onApplied = { proposal, keptOriginal -> ui.onApplied(proposal, keptOriginal) },
        )
        session.start(this)

        var audioTookOver = false
        try {
            Log.d(
                PlayerRuntimeController.TAG,
                "AUTO_SYNC_V2 mpv start run=$runId scope=${candidateScope.name} " +
                    "lang=${selectedSubtitle.lang} candidates=${candidatesAtStart.size}",
            )
            var analysisOutcome: AutoSyncAnalysisOutcome? = null
            suspend fun search(withAlternatives: Boolean) = AutomaticSubtitleSync.findTimelineRetime(
                sourceKey = sourceUrlAtStart,
                mediaKey = ui.mediaKey,
                resuming = autoSyncResumeSourceUrl == sourceUrlAtStart,
                episode = playingSubtitleEpisode(),
                sourceHeaders = sourceHeadersAtStart,
                selectedSubtitleUrl = selectedUrl,
                selectedSubtitleHeaders = selectedHeaders,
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
                alternativesLoading = { _uiState.value.isLoadingAddonSubtitles },
                onAnalysisOutcome = { outcome -> analysisOutcome = outcome },
                allowLiveReference = false,
                runId = runId,
                onProposal = session::offer,
                cacheOnReturn = false,
                sharedCandidateDeadlineMs = sharedCandidateDeadlineMs,
            )

            val initialResolved = if (forceAudio) {
                null
            } else {
                search(withAlternatives = candidateScope == AutoSyncCandidateScope.STARTUP_SEARCH)
            }
            if (
                initialResolved == null &&
                !forceAudio &&
                session.currentApplied == null &&
                isOwnerValid() &&
                candidateScope.searchAfterSelectedFailed(analysisOutcome)
            ) {
                Log.d(
                    PlayerRuntimeController.TAG,
                    "AUTO_SYNC_V2 mpv restored subtitle did not fit (outcome=$analysisOutcome), searching alternatives",
                )
                search(withAlternatives = true)
            }

            selectionJob?.join()
            val summary = session.finishAndDrain(
                finalProposal = null,
                terminalOutcome = analysisOutcome,
            )
            if (!summary.ownerStillValid || !isOwnerValid(requireSelectionSettled = true)) return@launch

            val finalApplied = summary.applied
            if (finalApplied == null) {
                Log.d(PlayerRuntimeController.TAG, "AUTO_SYNC_V2 mpv no match outcome=$analysisOutcome")
                audioTookOver = analysisOutcome != AutoSyncAnalysisOutcome.SUBTITLE_UNAVAILABLE &&
                    audioFallback?.takeOver(selectedUrl) == true
                if (!audioTookOver) {
                    ui.markStatusIfChanged(selectedUrl, summary.finalStatus.toAutoSyncState())
                }
                return@launch
            }

            audioFallback?.disarm()
            ui.onFinished(finalApplied, summary.finalStatus.toAutoSyncState())
            Log.d(
                PlayerRuntimeController.TAG,
                "AUTO_SYNC_V2 mpv finish run=$runId status=${summary.finalStatus} " +
                    "switches=${summary.metrics.switchCount} failed=${summary.metrics.failedUpgrades}",
            )
        } catch (cancel: CancellationException) {
            session.cancel()
            throw cancel
        } catch (error: Throwable) {
            session.cancel()
            Log.w(PlayerRuntimeController.TAG, "AUTO_SYNC_V2 mpv failed: ${error.message}")
            val applied = session.currentApplied
            if (isOwnerValid()) {
                if (applied == null) {
                    ui.markStatusIfChanged(selectedUrl, AutoSyncState.FAILED)
                } else if (applied.partial) {
                    ui.markStatusIfChanged(applied.subtitleUrl, AutoSyncState.PARTIAL)
                }
            }
        } finally {
            if (!audioTookOver && isActive) audioFallback?.disarm()
        }
    }.also { job ->
        job.invokeOnCompletion { ui.endActiveInProgress() }
    }
}

internal fun PlayerRuntimeController.isLibassAddonSubtitle(subtitle: Subtitle): Boolean =
    PlayerSubtitleUtils.mimeTypeFromUrl(subtitle.url) == MimeTypes.TEXT_SSA &&
        _exoPlayer?.getAssHandlerCompat() != null

private sealed class PreparedLibassCommit {
    data class Ass(val subtitle: Subtitle, val retimedText: String) : PreparedLibassCommit()
    data class SidecarFallback(val subtitle: Subtitle, val sidecar: PreparedAutoSyncSidecar) : PreparedLibassCommit()
}

/**
 * ExoPlayer path for ASS/SSA add-on subtitles drawn by libass.
 * Preserves ASS styles, signs and edit mapping without reloading the media source.
 * Cross-format fallbacks (SRT/VTT sidecar) are prepared completely off-thread before
 * disabling the active libass text track, keeping the working subtitle visible on failure.
 */
private fun PlayerRuntimeController.runLibassAutomaticSubtitleSync(
    selectedSubtitle: Subtitle,
    candidateScope: AutoSyncCandidateScope,
    forceAudio: Boolean,
) {
    automaticSubtitleSyncJob?.cancel()
    val player = _exoPlayer ?: return

    val runId = ++autoSyncRunIdCounter
    val playbackGenAtStart = autoSyncPlaybackGeneration
    val intentGenAtStart = autoSyncUserIntentGeneration
    val sourceUrlAtStart = currentStreamUrl
    val sourceHeadersAtStart = currentHeaders.toMap()
    val selectedUrl = selectedSubtitle.url
    val selectedHeaders = selectedSubtitle.headers.orEmpty()
    val originalKey = AutoSyncSubtitleKey.of(selectedUrl, selectedHeaders)
    fun Subtitle.isAss() = PlayerSubtitleUtils.mimeTypeFromUrl(url) == MimeTypes.TEXT_SSA
    val candidatesAtStart = (_uiState.value.addonSubtitles + selectedSubtitle)
        .distinctBy { it.toSubtitleKey() }
    val candidateByKey = candidatesAtStart.associateBy { it.toSubtitleKey() }
    val toleranceMs = AutoSyncPreferences.syncToleranceMs.value
    val sharedCandidateDeadlineMs = SystemClock.elapsedRealtime() + SHARED_PROVIDER_GRACE_BUDGET_MS
    val statusRun = AutoSyncSyncedSubtitle.start(selectedUrl)
    val ui = AutoSyncRunUi(
        controller = this,
        selectedSubtitle = selectedSubtitle,
        originalKey = originalKey,
        candidateByKey = candidateByKey,
        mediaKey = subtitleSyncMediaKey(),
        audioFallback = null,
        initialStatusRun = statusRun,
    )

    automaticSubtitleSyncJob = scope.launch {
        var activeLibassTrackId = buildAddonSubtitleTrackId(selectedSubtitle)
        activeLibassAutoSyncTrackId = activeLibassTrackId
        var switchedToSidecar = false
        lateinit var session: AutoSyncProgressiveSession<PreparedLibassCommit>

        fun isOwnerValid(): Boolean =
            autoSyncPlaybackGeneration == playbackGenAtStart &&
                autoSyncUserIntentGeneration == intentGenAtStart &&
                currentStreamUrl == sourceUrlAtStart &&
                _exoPlayer === player &&
                !isUsingMpvEngine() &&
                _uiState.value.selectedAddonSubtitle?.toSubtitleKey() == session.expectedActiveKey

        session = AutoSyncProgressiveSession(
            runId = runId,
            originalKey = originalKey,
            syncToleranceMs = toleranceMs,
            clockMs = { SystemClock.elapsedRealtime() },
            delayFn = { ms -> delay(ms) },
            isOwnerValid = ::isOwnerValid,
            currentPlaybackPositionMs = { player.currentPosition.coerceAtLeast(0L) },
            isPlaybackPaused = { !player.isPlaying },
            prepare = { proposal ->
                val chosen = ui.resolveSubtitle(proposal) ?: return@AutoSyncProgressiveSession null
                if (chosen.isAss()) {
                    val body = proposal.subtitleBody
                        ?: downloadSubtitleBody(chosen.url, chosen.lang, chosen.headers)
                    val retimed = withContext(AutomaticSubtitleSync.autoSyncDispatcher) {
                        AutoSyncSubtitleTextRetimer.retime(
                            body = SubtitleMojibakeSanitizer.sanitize(body).toString(),
                            timeline = proposal.timeline,
                        )
                    } ?: return@AutoSyncProgressiveSession null
                    PreparedLibassCommit.Ass(chosen, retimed)
                } else {
                    val preparedSidecar = prepareAutoSyncSidecar(
                        sidecar = this@runLibassAutomaticSubtitleSync,
                        url = proposal.subtitleUrl,
                        headers = proposal.subtitleHeaders,
                        rawBody = proposal.subtitleBody,
                        useLibass = false,
                        timeline = proposal.timeline,
                    ) ?: return@AutoSyncProgressiveSession null
                    PreparedLibassCommit.SidecarFallback(chosen, preparedSidecar)
                }
            },
            commit = { _, prepared, expectedKey ->
                if (!isOwnerValid()) return@AutoSyncProgressiveSession false
                when (prepared) {
                    is PreparedLibassCommit.Ass -> {
                        val assHandler = player.getAssHandlerCompat()
                            ?: return@AutoSyncProgressiveSession false
                        val targetTrackId = buildAddonSubtitleTrackId(prepared.subtitle)
                        val useExternalTrack = activeLibassExternalSubtitleKey != null
                        if (switchedToSidecar) {
                            if (canAttachAddonSubtitleViaLibass(prepared.subtitle)) {
                                val committed = AutoSyncLibassSubtitles.apply(
                                    assHandler = assHandler,
                                    trackId = targetTrackId,
                                    retimedText = prepared.retimedText,
                                    preferExternalTrack = true,
                                    shouldCommit = {
                                        isOwnerValid() && activeSidecarSubtitleKey == expectedKey.url
                                    },
                                    onCommitted = {
                                        cancelLibassAddonSubtitleLoad()
                                        activeLibassExternalSubtitleKey = prepared.subtitle.url
                                    },
                                )
                                if (!committed) return@AutoSyncProgressiveSession false
                                if (!isOwnerValid()) {
                                    // onCommitted cleared the load job, so a job here means a newer
                                    // selection started its own load of this subtitle: keep it.
                                    if (activeLibassExternalSubtitleKey == prepared.subtitle.url &&
                                        libassAddonSubtitleJob == null
                                    ) {
                                        stopLibassAddonSubtitle()
                                    }
                                    return@AutoSyncProgressiveSession false
                                }
                                if (activeLibassExternalSubtitleKey != prepared.subtitle.url) {
                                    return@AutoSyncProgressiveSession false
                                }
                                stopSidecarAddonSubtitle(
                                    clearView = true,
                                    clearAutoSync = false,
                                    clearLibassExternalTrack = false,
                                )
                                invalidateLibassOverlay()
                                activeLibassTrackId = targetTrackId
                                activeLibassAutoSyncTrackId = targetTrackId
                                switchedToSidecar = false
                                true
                            } else {
                                // Cross-format sidecar -> ASS: only switch back if the ASS track is
                                // already attached in ExoPlayer so we never force a media reload.
                                AutoSyncLibassSubtitles.remember(assHandler, targetTrackId, prepared.retimedText)
                                val overrideApplied = applyAddonSubtitleOverride(targetTrackId)
                                if (!overrideApplied) {
                                    Log.d(
                                        PlayerRuntimeController.TAG,
                                        "AUTO_SYNC_V2 libass skipping unattached ASS upgrade to avoid media reload",
                                    )
                                    return@AutoSyncProgressiveSession false
                                }
                                val committed = AutoSyncLibassSubtitles.apply(
                                    assHandler = assHandler,
                                    trackId = targetTrackId,
                                    retimedText = prepared.retimedText,
                                    shouldCommit = ::isOwnerValid,
                                )
                                if (!committed) return@AutoSyncProgressiveSession false
                                if (!isOwnerValid()) {
                                    // Cancelled right after the write: like the external-track
                                    // branch, keep the sidecar and turn the ASS off again, unless a
                                    // newer selection already replaced the sidecar.
                                    if (_exoPlayer === player && activeSidecarSubtitleKey == expectedKey.url) {
                                        player.trackSelectionParameters = player.trackSelectionParameters
                                            .buildUpon()
                                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                            .build()
                                    }
                                    return@AutoSyncProgressiveSession false
                                }
                                stopSidecarAddonSubtitle(clearView = true, clearAutoSync = false)
                                invalidateLibassOverlay()
                                activeLibassTrackId = targetTrackId
                                activeLibassAutoSyncTrackId = targetTrackId
                                switchedToSidecar = false
                                true
                            }
                        } else if (useExternalTrack) {
                            // Cancel any in-flight raw external ASS download inside the AssHandler
                            // monitor only once the retimed track commits, so a failed or rejected
                            // commit never discards the original load.
                            val committed = AutoSyncLibassSubtitles.apply(
                                assHandler = assHandler,
                                trackId = targetTrackId,
                                retimedText = prepared.retimedText,
                                preferExternalTrack = true,
                                shouldCommit = {
                                    isOwnerValid() && activeLibassExternalSubtitleKey != null
                                },
                                onCommitted = {
                                    cancelLibassAddonSubtitleLoad()
                                    activeLibassExternalSubtitleKey = prepared.subtitle.url
                                },
                            )
                            if (!committed) return@AutoSyncProgressiveSession false
                            if (!isOwnerValid()) {
                                val selected = _uiState.value.selectedAddonSubtitle
                                if (activeLibassExternalSubtitleKey == prepared.subtitle.url &&
                                    libassAddonSubtitleJob == null &&
                                    selected?.url != prepared.subtitle.url
                                ) {
                                    stopLibassAddonSubtitle()
                                    if (selected != null && canAttachAddonSubtitleViaLibass(selected)) {
                                        startLibassAddonSubtitle(selected)
                                    }
                                }
                                return@AutoSyncProgressiveSession false
                            }
                            if (activeLibassExternalSubtitleKey != prepared.subtitle.url) {
                                return@AutoSyncProgressiveSession false
                            }
                            invalidateLibassOverlay()
                            activeLibassTrackId = targetTrackId
                            activeLibassAutoSyncTrackId = targetTrackId
                            true
                        } else if (targetTrackId == activeLibassTrackId) {
                            val committed = AutoSyncLibassSubtitles.apply(
                                assHandler = assHandler,
                                trackId = targetTrackId,
                                retimedText = prepared.retimedText,
                                preRegister = true,
                                shouldCommit = ::isOwnerValid,
                            )
                            if (!committed) return@AutoSyncProgressiveSession false
                            // A cancel can land right after the write. The copy stays on screen,
                            // but the run must not report it: onApplied would reset the delay or
                            // the selection that cancelled it.
                            if (!isOwnerValid()) return@AutoSyncProgressiveSession false
                            invalidateLibassOverlay()
                            activeLibassAutoSyncTrackId = targetTrackId
                            true
                        } else {
                            // Pre-register retimed copy so plain loading cannot overwrite it.
                            AutoSyncLibassSubtitles.remember(assHandler, targetTrackId, prepared.retimedText)
                            if (applyAddonSubtitleOverride(targetTrackId)) {
                                val committed = AutoSyncLibassSubtitles.apply(
                                    assHandler = assHandler,
                                    trackId = targetTrackId,
                                    retimedText = prepared.retimedText,
                                    shouldCommit = ::isOwnerValid,
                                )
                                if (!committed || !isOwnerValid()) return@AutoSyncProgressiveSession false
                                invalidateLibassOverlay()
                                activeLibassTrackId = targetTrackId
                                activeLibassAutoSyncTrackId = targetTrackId
                            } else {
                                // Replace the active libass track buffer in-place so ASS styles
                                // remain intact without reloading ExoPlayer's MediaSource.
                                val committed = AutoSyncLibassSubtitles.apply(
                                    assHandler = assHandler,
                                    trackId = activeLibassTrackId,
                                    retimedText = prepared.retimedText,
                                    preRegister = true,
                                    shouldCommit = ::isOwnerValid,
                                )
                                if (!committed || !isOwnerValid()) return@AutoSyncProgressiveSession false
                                invalidateLibassOverlay()
                                activeLibassAutoSyncTrackId = activeLibassTrackId
                            }
                            true
                        }
                    }

                    is PreparedLibassCommit.SidecarFallback -> {
                        if (switchedToSidecar) {
                            val expectedGen = currentSidecarGenerationFor(expectedKey.url)
                            commitAutoSyncSidecar(
                                sidecar = this@runLibassAutomaticSubtitleSync,
                                expectedCurrentUrl = expectedKey.url,
                                expectedGeneration = expectedGen,
                                prepared = prepared.sidecar,
                            )
                        } else {
                            // Prepare is already done; commit sidecar first and then mute libass
                            // (both external tracks and Media3 text tracks) without clearing
                            // AutoSync state or wiping playback.
                            val startedSidecar = startPreparedSidecarSubtitle(
                                newUrl = prepared.sidecar.url,
                                cues = prepared.sidecar.retimedCues,
                                originalCues = prepared.sidecar.originalCues,
                            )
                            if (!startedSidecar) return@AutoSyncProgressiveSession false
                            stopLibassAddonSubtitle()
                            player.trackSelectionParameters = player.trackSelectionParameters
                                .buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                .build()
                            pendingAddonSubtitleLanguage = null
                            pendingAddonSubtitleTrackId = null
                            pendingAudioSelectionAfterSubtitleRefresh = null
                            switchedToSidecar = true
                            true
                        }
                    }
                }
            },
            onApplied = { proposal, keptOriginal -> ui.onApplied(proposal, keptOriginal) },
        )
        session.start(this)

        try {
            Log.d(
                PlayerRuntimeController.TAG,
                "AUTO_SYNC_V2 libass start run=$runId scope=${candidateScope.name} " +
                    "lang=${selectedSubtitle.lang} candidates=${candidatesAtStart.size}",
            )
            var analysisOutcome: AutoSyncAnalysisOutcome? = null
            var startupSearch = candidateScope == AutoSyncCandidateScope.STARTUP_SEARCH
            suspend fun search(ass: Boolean) = AutomaticSubtitleSync.findTimelineRetime(
                sourceKey = sourceUrlAtStart,
                mediaKey = ui.mediaKey,
                resuming = autoSyncResumeSourceUrl == sourceUrlAtStart,
                episode = playingSubtitleEpisode(),
                sourceHeaders = sourceHeadersAtStart,
                selectedSubtitleUrl = selectedUrl,
                selectedSubtitleHeaders = selectedHeaders,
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
                alternativesLoading = { _uiState.value.isLoadingAddonSubtitles },
                onAnalysisOutcome = { outcome -> analysisOutcome = outcome },
                runId = runId,
                onProposal = session::offer,
                cacheOnReturn = false,
                sharedCandidateDeadlineMs = sharedCandidateDeadlineMs,
            )

            var resolved = if (forceAudio) null else search(ass = true)
            if (
                resolved == null &&
                !forceAudio &&
                session.currentApplied == null &&
                isOwnerValid() &&
                candidateScope.searchAfterSelectedFailed(analysisOutcome)
            ) {
                Log.d(
                    PlayerRuntimeController.TAG,
                    "AUTO_SYNC_V2 libass restored subtitle did not fit (outcome=$analysisOutcome), searching alternatives",
                )
                startupSearch = true
                resolved = search(ass = true)
            }
            // No verified full-length ASS/SSA fit: try other formats reusing the shared deadline.
            if (
                (resolved == null || resolved.partial) &&
                !forceAudio &&
                startupSearch &&
                isOwnerValid() &&
                analysisOutcome != AutoSyncAnalysisOutcome.NO_SUBTITLE_TRACKS &&
                analysisOutcome != AutoSyncAnalysisOutcome.NO_USABLE_REFERENCE &&
                _uiState.value.addonSubtitles.any { !it.isAss() }
            ) {
                search(ass = false)
            }

            val summary = session.finishAndDrain(
                finalProposal = null,
                terminalOutcome = analysisOutcome,
            )
            if (!summary.ownerStillValid || !isOwnerValid()) return@launch

            val finalApplied = summary.applied
            if (finalApplied == null) {
                Log.d(PlayerRuntimeController.TAG, "AUTO_SYNC_V2 libass no match outcome=$analysisOutcome")
                ui.markStatusIfChanged(selectedUrl, summary.finalStatus.toAutoSyncState())
                return@launch
            }

            ui.onFinished(finalApplied, summary.finalStatus.toAutoSyncState())
            Log.d(
                PlayerRuntimeController.TAG,
                "AUTO_SYNC_V2 libass finish run=$runId status=${summary.finalStatus} " +
                    "switches=${summary.metrics.switchCount} failed=${summary.metrics.failedUpgrades}",
            )
        } catch (cancel: CancellationException) {
            session.cancel()
            throw cancel
        } catch (error: Throwable) {
            session.cancel()
            Log.w(PlayerRuntimeController.TAG, "AUTO_SYNC_V2 libass failed: ${error.message}")
            val applied = session.currentApplied
            if (isOwnerValid()) {
                if (applied == null) {
                    ui.markStatusIfChanged(selectedUrl, AutoSyncState.FAILED)
                } else if (applied.partial) {
                    ui.markStatusIfChanged(applied.subtitleUrl, AutoSyncState.PARTIAL)
                }
            }
        }
    }.also { job ->
        job.invokeOnCompletion { ui.endActiveInProgress() }
    }
}

/**
 * Writes [subtitle] with the AutoSync timeline applied next to the plain mpv subtitle cache, and
 * returns its path, or null when its format cannot be retimed. Always retimes from the original
 * downloaded body (never from a previously retimed copy).
 */
private suspend fun PlayerRuntimeController.writeMpvAutoSyncedSubtitle(
    subtitle: Subtitle,
    proposal: AutoSyncProgressiveProposal,
): String? {
    val body = proposal.subtitleBody
        ?: downloadSubtitleBody(subtitle.url, subtitle.lang, subtitle.headers)
    val retimed = withContext(AutomaticSubtitleSync.autoSyncDispatcher) {
        AutoSyncSubtitleTextRetimer.retime(
            body = SubtitleMojibakeSanitizer.sanitize(body).toString(),
            timeline = proposal.timeline,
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

/**
 * Bookkeeping shared by the sidecar, mpv and libass paths: finding the add-on subtitle a
 * proposal names, deduplicated status marks, and the UI update once a switch is on screen.
 */
private class AutoSyncRunUi(
    private val controller: PlayerRuntimeController,
    private val selectedSubtitle: Subtitle,
    private val originalKey: AutoSyncSubtitleKey,
    private val candidateByKey: Map<AutoSyncSubtitleKey, Subtitle>,
    val mediaKey: String,
    private val audioFallback: AudioSyncFallback?,
    initialStatusRun: AutoSyncSyncedSubtitle.Status,
) {
    private var lastMarkedState: Pair<String, AutoSyncState>? =
        selectedSubtitle.url to AutoSyncState.IN_PROGRESS
    @Volatile
    private var activeInProgressRun: AutoSyncSyncedSubtitle.Status? = initialStatusRun
    private var delayResetDone = false

    fun resolveSubtitle(proposal: AutoSyncProgressiveProposal): Subtitle? =
        candidateByKey[proposal.candidateKey]
            ?: controller._uiState.value.addonSubtitles.firstOrNull { it.toSubtitleKey() == proposal.candidateKey }
            ?: selectedSubtitle.takeIf { it.toSubtitleKey() == proposal.candidateKey }
            ?: controller._uiState.value.addonSubtitles.firstOrNull { it.url == proposal.subtitleUrl }
            ?: selectedSubtitle.takeIf { it.url == proposal.subtitleUrl }

    fun markStatusIfChanged(url: String, state: AutoSyncState) {
        val next = url to state
        if (lastMarkedState != next) {
            lastMarkedState = next
            val marked = AutoSyncSyncedSubtitle.mark(url, state)
            activeInProgressRun = if (state == AutoSyncState.IN_PROGRESS) marked else null
        }
    }

    fun endActiveInProgress() {
        AutoSyncSyncedSubtitle.end(activeInProgressRun)
        activeInProgressRun = null
    }

    fun onApplied(proposal: AutoSyncProgressiveProposal, keptOriginal: Boolean) {
        // Pre-existing behavior: a fresh (non-reused) result clears the delay once.
        // User delay input invalidates the run, so this never overrides an adjustment
        // made after the run started.
        if (!delayResetDone && !proposal.reused) {
            delayResetDone = true
            controller.setSubtitleDelayMs(targetMs = 0, showOverlay = false)
        }
        audioFallback?.disarm()
        AutomaticSubtitleSync.recordAppliedTimeline(mediaKey, proposal)
        val chosen = resolveSubtitle(proposal)
        if (chosen != null && controller._uiState.value.selectedAddonSubtitle?.toSubtitleKey() != proposal.candidateKey) {
            controller._uiState.update {
                it.copy(
                    selectedAddonSubtitle = chosen,
                    selectedSubtitleTrackIndex = -1,
                )
            }
        }
        AutoSyncSyncedSubtitle.publish(
            proposal.timeline.toAutoSyncDetails(proposal.subtitleUrl, applied = !keptOriginal),
        )
        when {
            keptOriginal -> markStatusIfChanged(proposal.subtitleUrl, AutoSyncState.NOT_NEEDED)
            !proposal.partial -> markStatusIfChanged(proposal.subtitleUrl, AutoSyncState.SYNCED)
            else -> markStatusIfChanged(proposal.subtitleUrl, AutoSyncState.IN_PROGRESS)
        }
    }

    /** Remembers a subtitle that replaced the user's pick and shows the run's final status. */
    fun onFinished(finalApplied: AutoSyncProgressiveProposal, state: AutoSyncState) {
        val finalSubtitle = resolveSubtitle(finalApplied)
        if (finalSubtitle != null && finalApplied.candidateKey != originalKey) {
            controller.rememberAddonSubtitleSelection(finalSubtitle)
        }
        markStatusIfChanged(finalApplied.subtitleUrl, state)
    }
}

private fun Subtitle.toSubtitleKey(): AutoSyncSubtitleKey =
    AutoSyncSubtitleKey.of(url, headers.orEmpty())

private fun Subtitle.toAutoSyncCandidate() = AutoSyncSubtitleCandidate(
    url = url,
    language = lang,
    name = addonName.ifBlank { id },
    headers = headers.orEmpty(),
)

private fun AutoSyncFinalStatus.toAutoSyncState(): AutoSyncState =
    when (this) {
        AutoSyncFinalStatus.SYNCED -> AutoSyncState.SYNCED
        AutoSyncFinalStatus.PARTIAL -> AutoSyncState.PARTIAL
        AutoSyncFinalStatus.NOT_NEEDED -> AutoSyncState.NOT_NEEDED
        AutoSyncFinalStatus.NO_FIT -> AutoSyncState.NO_FIT
        AutoSyncFinalStatus.NO_REFERENCE -> AutoSyncState.NO_REFERENCE
        AutoSyncFinalStatus.FAILED -> AutoSyncState.FAILED
    }
