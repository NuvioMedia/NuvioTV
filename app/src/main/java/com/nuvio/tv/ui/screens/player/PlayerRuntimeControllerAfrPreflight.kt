package com.nuvio.tv.ui.screens.player

import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.Format
import com.nuvio.tv.core.player.FrameRateUtils
import com.nuvio.tv.core.player.VideoInterlace
import com.nuvio.tv.data.local.FrameRateMatchingMode
import com.nuvio.tv.data.local.InternalPlayerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext

/**
 * AFR preflight probe budgets.
 *
 * Keep user-facing wait short. Cold debrid/CDN TTFB is handled by a tiny Range warmup
 * inside the OkHttp probe (not by inflating these ceilings). NextLib/extractor only use
 * whatever remains of the total deadline after OkHttp.
 */
internal const val AFR_PREFLIGHT_OKHTTP_TIMEOUT_MS = 15_000L
internal const val AFR_PREFLIGHT_NEXTLIB_TIMEOUT_MS = 10_000L
internal const val AFR_PREFLIGHT_FALLBACK_TIMEOUT_MS = 5_000L
internal const val AFR_PREFLIGHT_TOTAL_TIMEOUT_MS = 18_000L
/** Minimum remaining time to attempt NextLib / extractor after OkHttp. */
internal const val AFR_PREFLIGHT_MIN_STAGE_MS = 2_000L

/** A stream switch or a player release: a preflight still running for the old stream stands down. */
internal fun PlayerRuntimeController.cancelAfrPreflight() {
    afrPreflightGate.cancel()
    cancelTrackRateSwitch()
    _uiState.update { it.copy(afrProbeRunning = false) }
}

internal fun PlayerRuntimeController.cancelTrackRateSwitch(keepPendingFormat: Boolean = false) {
    trackRateSwitchJob?.cancel()
    trackRateSwitchJob = null
    if (!keepPendingFormat) pendingTorrentAfrFormat = null
}

internal suspend fun PlayerRuntimeController.runAfrPreflightIfEnabled(
    url: String,
    headers: Map<String, String>,
    frameRateMatchingMode: FrameRateMatchingMode,
    resolutionMatchingEnabled: Boolean,
    mimeType: String? = null,
    preflightToken: Long = afrPreflightGate.token()
) {
    fun isStale() = !afrPreflightGate.isCurrent(preflightToken)
    if (isStale()) return
    mpvDelayStartAfterAfrSwitch = false

    if (frameRateMatchingMode == FrameRateMatchingMode.OFF) {
        _uiState.update {
            it.clearFrameRateDetection().copy(afrProbeRunning = false)
        }
        return
    }

    val activity = currentHostActivity()
    if (activity == null) {
        Log.w(PlayerRuntimeController.TAG, "AFR preflight skipped: host activity unavailable")
        return
    }

    if (_uiState.value.afrProbeRunning || _uiState.value.detectedFrameRateSource != null) {
        Log.d(PlayerRuntimeController.TAG, "AFR preflight: already running or completed, skipping duplicate execution")
        return
    }

    _uiState.update {
        it.clearFrameRateDetection().copy(afrProbeRunning = true)
    }

    // Original stream headers (without Range) – used for NextLib bypass decision.
    // If these contain auth/custom headers, NextLib is skipped (MediaInfoBuilder cannot forward them).
    val streamHeaders = FrameRateUtils.streamHeadersForAfrProbe(headers)
    // Extractor fallback headers – add Connection: close for proper connection teardown.
    val probeHeaders = FrameRateUtils.extractorProbeHeaders(headers)
    val effectiveMimeType = mimeType ?: currentStreamMimeType
    val filename = currentFilename
    val cacheIdentity = afrCacheIdentity(isTorrentStream, url, filename, currentInfoHash, currentFileIdx)
    val torrent = isTorrentStream && currentInternalPlayerEngine == InternalPlayerEngine.EXOPLAYER
    val deadlineElapsedRealtime = SystemClock.elapsedRealtime() + AFR_PREFLIGHT_TOTAL_TIMEOUT_MS

    fun remainingMs(): Long =
        (deadlineElapsedRealtime - SystemClock.elapsedRealtime()).coerceAtLeast(0L)

    suspend fun matchDetection(detection: FrameRateUtils.FrameRateDetection) {
        if (isStale()) return
        _uiState.update { it.withProbeDetection(detection) }
        val prefer23976ProbeBias = detection.raw in 23.95f..23.999f
        val targetFrameRate = FrameRateUtils.displayRateFor(
            frameRate = FrameRateUtils.refineFrameRateForDisplay(
                activity = activity,
                detectedFps = detection.snapped,
                prefer23976Near24 = prefer23976ProbeBias
            ),
            interlaced = detection.interlaced
        )
        val initialDisplayModeId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            withContext(Dispatchers.Main) {
                activity.window?.decorView?.display?.mode?.modeId
            }
        } else {
            null
        }

        if (isStale()) return
        val result = FrameRateUtils.matchFrameRateAndWait(
            activity = activity,
            frameRate = targetFrameRate,
            videoWidth = detection.videoWidth,
            videoHeight = detection.videoHeight,
            resolutionMatchingEnabled = resolutionMatchingEnabled
        )
        if (isStale()) return

        if (result != null) {
            val switchedDisplayMode = initialDisplayModeId != null &&
                initialDisplayModeId != result.appliedMode.modeId
            mpvDelayStartAfterAfrSwitch = switchedDisplayMode

            _uiState.update { it.withDisplayModeResult(result) }
        }
    }

    try {
        val cached = FrameRateUtils.getCachedFrameRate(cacheIdentity.url, headers, cacheIdentity.filename)
        if (cached != null) {
            Log.d(PlayerRuntimeController.TAG, "AFR preflight: cache hit! Using cached FPS=${cached.snapped}")
            matchDetection(cached)
            return
        }

        val okHttpBudget = minOf(AFR_PREFLIGHT_OKHTTP_TIMEOUT_MS, remainingMs())
        val okHttpDetection = if (okHttpBudget >= AFR_PREFLIGHT_MIN_STAGE_MS) {
            withTimeoutOrNull(okHttpBudget) {
                withContext(Dispatchers.IO) {
                    // Blocking OkHttp calls ignore coroutine cancellation; hand the probe a
                    // signal tied to this job so timeout/cancel actually stops the downloads.
                    val probeJob = coroutineContext[Job]
                    FrameRateUtils.detectFrameRateWithOkHttpProbe(
                        context = context,
                        sourceUrl = url,
                        headers = streamHeaders,
                        mimeType = effectiveMimeType,
                        filename = filename,
                        isTorrentStream = torrent,
                        isCancelled = { probeJob?.isActive != true || isStale() }
                    )
                }
            }
        } else {
            null
        }

        if (isStale()) return
        val detection = if (okHttpDetection != null) {
            Log.d(PlayerRuntimeController.TAG, "AFR preflight: OkHttp probe succeeded! FPS=${okHttpDetection.snapped}")
            okHttpDetection
        } else {
            val nextLibBudget = minOf(AFR_PREFLIGHT_NEXTLIB_TIMEOUT_MS, remainingMs())
            val nextLibDetection = if (nextLibBudget >= AFR_PREFLIGHT_MIN_STAGE_MS) {
                withTimeoutOrNull(nextLibBudget) {
                    withContext(Dispatchers.IO) {
                        FrameRateUtils.detectFrameRateFromNextLib(
                            context = context,
                            sourceUrl = url,
                            headers = streamHeaders,
                            mimeType = effectiveMimeType,
                            filename = filename
                        )
                    }
                }
            } else {
                null
            }
            if (nextLibDetection != null) {
                nextLibDetection
            } else if (isStale()) {
                return
            } else {
                val fallbackBudget = minOf(AFR_PREFLIGHT_FALLBACK_TIMEOUT_MS, remainingMs())
                if (fallbackBudget < AFR_PREFLIGHT_MIN_STAGE_MS) {
                    Log.w(
                        PlayerRuntimeController.TAG,
                        "AFR preflight: no time left for extractor fallback (remaining=${remainingMs()}ms)"
                    )
                    null
                } else {
                    Log.w(
                        PlayerRuntimeController.TAG,
                        "AFR preflight NextLib probe failed/timed out; trying extractor fallback (${fallbackBudget}ms)"
                    )
                    withTimeoutOrNull(fallbackBudget) {
                        withContext(Dispatchers.IO) {
                            val probeJob = coroutineContext[Job]
                            FrameRateUtils.detectFrameRateFromExtractor(
                                context = context,
                                sourceUrl = url,
                                headers = probeHeaders,
                                isCancelled = { probeJob?.isActive != true || isStale() }
                            )
                        }
                    }
                }
            }
        }

        if (detection == null) {
            Log.w(
                PlayerRuntimeController.TAG,
                "AFR preflight probe timed out/failed (OkHttp + NextLib + extractor fallback)"
            )
            return
        }

        if (isStale()) return
        FrameRateUtils.cacheFrameRate(cacheIdentity.url, headers, detection, cacheIdentity.filename)
        matchDetection(detection)
    } finally {
        // A switch or release already cleared the flag and a newer preflight may own it now.
        if (!isStale()) {
            withContext(NonCancellable) {
                _uiState.update { it.copy(afrProbeRunning = false) }
            }
        }
    }
}

private fun PlayerUiState.withDisplayModeResult(result: FrameRateUtils.DisplayModeSwitchResult) = copy(
    afrModeMatched = result.confirmed,
    displayModeInfo = DisplayModeInfo(
        width = result.appliedMode.physicalWidth,
        height = result.appliedMode.physicalHeight,
        refreshRate = result.appliedMode.refreshRate
    ),
    showDisplayModeInfo = true
)

internal fun PlayerUiState.needsTorrentAfrFallback(): Boolean =
    isTorrentStream && internalPlayerEngine == InternalPlayerEngine.EXOPLAYER &&
        frameRateMatchingMode != FrameRateMatchingMode.OFF && !afrProbeRunning && !afrModeMatched

internal fun PlayerRuntimeController.retryPendingTorrentAfr() {
    val format = pendingTorrentAfrFormat ?: return
    if (_uiState.value.needsTorrentAfrFallback()) matchVideoTrackRate(format)
}

/** Keep the first usable format until the window is ready. A rebuild gets fresh track events. */
internal fun PlayerRuntimeController.matchVideoTrackRate(format: Format) {
    val state = _uiState.value
    if (state.frameRateMatchingMode == FrameRateMatchingMode.OFF || state.afrProbeRunning) return
    if (trackRateSwitchJob?.isActive == true) return
    val fallback = state.needsTorrentAfrFallback()
    if (fallback) pendingTorrentAfrFormat = format
    if (isInBackground) return

    // A failed display switch does not invalidate the probe. Exo may round 23.976
    // to 24 or omit an interlace flag that was present in the container.
    val probe = state.afrProbeDetection.takeIf { fallback }
    val interlaced = probe?.interlaced == true || VideoInterlace.isInterlaced(format)
    if (!fallback && !interlaced) return
    val raw = probe?.raw ?: format.frameRate
    val frameRate = probe?.snapped ?: FrameRateUtils.snapToStandardRate(raw)
    val activity = currentHostActivity() ?: return
    val refresh = activity.window?.decorView?.display?.mode?.refreshRate ?: return
    // After a successful probe only correct a missed interlace flag at the frame rate.
    if (!fallback && !FrameRateUtils.isFrameRateNotFieldRate(refresh, frameRate)) return
    val target = FrameRateUtils.displayRateFor(
        FrameRateUtils.refineFrameRateForDisplay(activity, frameRate, raw in 23.95f..23.999f),
        interlaced
    )
    Log.i(PlayerRuntimeController.TAG, "AFR: track=${format.frameRate}fps display=${refresh}Hz target=${target}Hz torrentFallback=$fallback")
    val resolutionMatching = currentPlayerSettingsForReport.resolutionMatchingEnabled
    val token = afrPreflightGate.token()
    trackRateSwitchJob = scope.launch {
        val result = FrameRateUtils.matchFrameRateAndWait(
            activity = activity,
            frameRate = target,
            videoWidth = probe?.videoWidth ?: format.width.takeIf { it > 0 },
            videoHeight = probe?.videoHeight ?: format.height.takeIf { it > 0 },
            resolutionMatchingEnabled = resolutionMatching
        ) ?: return@launch
        if (!isActive || isInBackground || !afrPreflightGate.isCurrent(token) || currentHostActivity() !== activity) return@launch
        if (fallback && result.confirmed) pendingTorrentAfrFormat = null
        _uiState.update { it.withDisplayModeResult(result) }
    }
}
