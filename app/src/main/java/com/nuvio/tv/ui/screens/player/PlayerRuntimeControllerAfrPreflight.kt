package com.nuvio.tv.ui.screens.player

import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.nuvio.tv.core.player.FrameRateUtils
import com.nuvio.tv.data.local.FrameRateMatchingMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.update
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
    _uiState.update { it.copy(afrProbeRunning = false) }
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
    afrDisplaySwitched = false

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
    val deadlineElapsedRealtime = SystemClock.elapsedRealtime() + AFR_PREFLIGHT_TOTAL_TIMEOUT_MS

    fun remainingMs(): Long =
        (deadlineElapsedRealtime - SystemClock.elapsedRealtime()).coerceAtLeast(0L)

    try {
        val cached = FrameRateUtils.getCachedFrameRate(url, headers, filename)
        if (cached != null) {
            Log.d(PlayerRuntimeController.TAG, "AFR preflight: cache hit! Using cached FPS=${cached.snapped}")
            _uiState.update {
                it.copy(
                    detectedFrameRateRaw = cached.raw,
                    detectedFrameRate = cached.snapped,
                    detectedFrameRateSource = FrameRateSource.PROBE
                )
            }
            val prefer23976ProbeBias = cached.raw in 23.95f..23.999f
            val targetFrameRate = FrameRateUtils.displayRateFor(
                frameRate = FrameRateUtils.refineFrameRateForDisplay(
                    activity = activity,
                    detectedFps = cached.snapped,
                    prefer23976Near24 = prefer23976ProbeBias
                ),
                interlaced = cached.interlaced
            )
            val initialDisplayModeId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                withContext(Dispatchers.Main) {
                    activity.window?.decorView?.display?.mode?.modeId
                }
            } else {
                null
            }

            if (isStale()) return
            afrSwitchRequestedAtElapsed = SystemClock.elapsedRealtime()
            val result = FrameRateUtils.matchFrameRateAndWait(
                activity = activity,
                frameRate = targetFrameRate,
                videoWidth = cached.videoWidth,
                videoHeight = cached.videoHeight,
                resolutionMatchingEnabled = resolutionMatchingEnabled
            )
            if (isStale()) return

            if (result != null) {
                val switchedDisplayMode = initialDisplayModeId != null &&
                    initialDisplayModeId != result.appliedMode.modeId
                afrDisplaySwitched = switchedDisplayMode

                _uiState.update {
                    it.copy(
                        displayModeInfo = DisplayModeInfo(
                            width = result.appliedMode.physicalWidth,
                            height = result.appliedMode.physicalHeight,
                            refreshRate = result.appliedMode.refreshRate
                        ),
                        showDisplayModeInfo = true
                    )
                }
            }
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

        FrameRateUtils.cacheFrameRate(url, headers, detection, currentFilename)
        if (isStale()) return

        _uiState.update {
            it.copy(
                detectedFrameRateRaw = detection.raw,
                detectedFrameRate = detection.snapped,
                detectedFrameRateSource = FrameRateSource.PROBE
            )
        }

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
        afrSwitchRequestedAtElapsed = SystemClock.elapsedRealtime()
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
            afrDisplaySwitched = switchedDisplayMode

            _uiState.update {
                it.copy(
                    displayModeInfo = DisplayModeInfo(
                        width = result.appliedMode.physicalWidth,
                        height = result.appliedMode.physicalHeight,
                        refreshRate = result.appliedMode.refreshRate
                    ),
                    showDisplayModeInfo = true
                )
            }
        }
    } finally {
        // A switch or release already cleared the flag and a newer preflight may own it now.
        if (!isStale()) {
            withContext(NonCancellable) {
                _uiState.update { it.copy(afrProbeRunning = false) }
            }
        }
    }
}

/**
 * The preflight probe cannot always see that a stream is interlaced. When the player's own track shows it and the
 * display sits at the frame rate, switch once more to the field rate.
 */
internal fun PlayerRuntimeController.matchFieldRateForInterlacedTrack(format: androidx.media3.common.Format) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
    val state = _uiState.value
    if (state.frameRateMatchingMode == FrameRateMatchingMode.OFF || state.afrProbeRunning) return
    if (format.frameRate <= 0f || !com.nuvio.tv.core.player.VideoInterlace.isInterlaced(format)) return
    val frameRate = FrameRateUtils.snapToStandardRate(format.frameRate)
    val fieldRate = FrameRateUtils.displayRateFor(frameRate, interlaced = true)
    if (fieldRate == frameRate) return
    if (fieldRateSwitchJob?.isActive == true) return
    val activity = currentHostActivity() ?: return
    val refresh = activity.window?.decorView?.display?.mode?.refreshRate ?: return
    if (!FrameRateUtils.isFrameRateNotFieldRate(refresh, frameRate)) return
    Log.i(PlayerRuntimeController.TAG, "AFR: track is interlaced at ${frameRate}fps, display at ${refresh}Hz; switching to field rate")
    val resolutionMatching = currentPlayerSettingsForReport.resolutionMatchingEnabled
    fieldRateSwitchJob = scope.launch {
        val result = FrameRateUtils.matchFrameRateAndWait(
            activity = activity,
            frameRate = fieldRate,
            videoWidth = format.width.takeIf { it > 0 },
            videoHeight = format.height.takeIf { it > 0 },
            resolutionMatchingEnabled = resolutionMatching
        ) ?: return@launch
        _uiState.update {
            it.copy(
                displayModeInfo = DisplayModeInfo(
                    width = result.appliedMode.physicalWidth,
                    height = result.appliedMode.physicalHeight,
                    refreshRate = result.appliedMode.refreshRate
                ),
                showDisplayModeInfo = true
            )
        }
    }
}
