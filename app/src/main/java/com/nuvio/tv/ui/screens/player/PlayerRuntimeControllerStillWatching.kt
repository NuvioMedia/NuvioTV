package com.nuvio.tv.ui.screens.player

import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val STILL_WATCHING_COUNTDOWN_SECONDS = 30 * 60
private const val STILL_WATCHING_COUNTDOWN_TICK_MS = 1_000L

internal fun shouldEnterStillWatchingPrompt(
    stillWatchingEnabled: Boolean,
    autoPlayNextEpisodeEnabled: Boolean,
    nextEpisodeHasAired: Boolean,
    consecutiveAutoPlayCount: Int,
    threshold: Int,
): Boolean = stillWatchingEnabled &&
    autoPlayNextEpisodeEnabled &&
    nextEpisodeHasAired &&
    consecutiveAutoPlayCount >= threshold

internal fun PlayerRuntimeController.enterStillWatchingPromptMode() {
    val nextInfo = _uiState.value.nextEpisode ?: return
    if (_uiState.value.postPlayMode is PostPlayMode.StillWatching && stillWatchingPromptJob?.isActive == true) {
        return
    }
    pauseForStillWatchingPrompt()
    stillWatchingPromptJob?.cancel()
    _uiState.update {
        it.copy(
            postPlayMode = PostPlayMode.StillWatching(
                nextEpisode = nextInfo,
                countdownSec = STILL_WATCHING_COUNTDOWN_SECONDS,
            ),
            showControls = false,
        )
    }
    val job = scope.launch {
        try {
            for (remaining in (STILL_WATCHING_COUNTDOWN_SECONDS - 1) downTo 0) {
                delay(STILL_WATCHING_COUNTDOWN_TICK_MS)
                _uiState.update { state ->
                    val current = state.postPlayMode as? PostPlayMode.StillWatching
                        ?: return@update state
                    state.copy(postPlayMode = current.copy(countdownSec = remaining))
                }
            }
            if (_uiState.value.postPlayMode is PostPlayMode.StillWatching) {
                onStillWatchingTimedOut()
            }
        } finally {
            if (stillWatchingPromptJob === coroutineContext.job) {
                stillWatchingPromptJob = null
            }
        }
    }
    stillWatchingPromptJob = job
}

internal fun PlayerRuntimeController.onStillWatchingContinue() {
    stillWatchingPromptJob?.cancel()
    stillWatchingPromptJob = null
    stillWatchingAnsweredVideoId = currentVideoId
    saveWatchProgress()
    consecutiveAutoPlayCount = 0
    _uiState.update { it.copy(postPlayMode = null) }
    playNextEpisode(userInitiated = true)
}

internal fun PlayerRuntimeController.onDismissStillWatchingPrompt() {
    stillWatchingAnsweredVideoId = currentVideoId
    exitFromStillWatching()
}

internal fun PlayerRuntimeController.exitFromStillWatching() {
    consecutiveAutoPlayCount = 0
    resetPostPlayOverlayState(clearEpisode = true)
    _uiState.update { it.copy(pendingExitReason = PlayerExitReason.StillWatchingPrompt) }
}

/**
 * True while this episode may still end in an unanswered "Still watching?" prompt. It must not be
 * recorded as watched until the viewer shows they are there.
 */
internal fun PlayerRuntimeController.holdsCompletionForStillWatching(): Boolean {
    if (stillWatchingAnsweredVideoId == currentVideoId) return false
    val next = _uiState.value.nextEpisode ?: return false
    return shouldEnterStillWatchingPrompt(
        stillWatchingEnabled = stillWatchingEnabledSetting,
        autoPlayNextEpisodeEnabled = streamAutoPlayNextEpisodeEnabledSetting,
        nextEpisodeHasAired = next.hasAired,
        consecutiveAutoPlayCount = consecutiveAutoPlayCount,
        threshold = stillWatchingEpisodeThresholdSetting
    )
}

/** Nobody answered: keep the episode half watched, so Continue Watching resumes from its middle. */
private fun PlayerRuntimeController.onStillWatchingTimedOut() {
    val duration = maxOf(currentPlaybackDurationMs(), lastKnownDuration)
    if (duration > 0L) {
        emitScrobbleStop(progressPercent = 50f)
        saveWatchProgressInternal(position = duration / 2, duration = duration)
        serverPlayback.stopAt(reportedServerUrl ?: currentStreamUrl, duration / 2)
        // Everything saved from here on, the release included, would report the end again.
        stillWatchingTimedOut = true
    }
    exitFromStillWatching()
}
