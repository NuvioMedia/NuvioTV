package com.nuvio.tv.ui.screens.player.autosync

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** How long a finished sync stays on the video before it fades out. */
private const val RESULT_VISIBLE_MS = 3_000L

/** Half a pulse of the running-sync dot: fading out, or back in. */
private const val DOT_PULSE_HALF_MS = 700

/** A running sync pulses twice, then dims until its result. */
private const val RUN_PULSES_MS = 4L * DOT_PULSE_HALF_MS

/**
 * Opacity of a running sync once dimmed: there if looked for, without drawing the eye. It is a floor, not a
 * fraction of the chosen transparency, so a transparent status does not fade out of sight.
 */
private const val RUN_DIMMED_ALPHA = 0.2f

/** Rides over the short gap while AutoSync switches to another subtitle and then marks it. */
private const val STATUS_GAP_GRACE_MS = 400L

/**
 * Once a sync has succeeded, a new run shows only after running this long: re-checks and switches
 * to a better subtitle finish sooner and stay quiet, while a sync lost mid-playback takes longer.
 */
private const val LATER_RUN_SHOWN_AFTER_MS = 5_000L

private fun AutoSyncState.isSuccess() = this == AutoSyncState.SYNCED || this == AutoSyncState.NOT_NEEDED

/** Token for a result on screen; a new instance restarts its time, even for the same state. */
private class ShownResult

/** What one playback has shown so far; a new video or source starts a new one. */
private class OsdSession(var lastSubtitleUrl: String?) {
    var firstState = true

    /** A sync succeeded: later runs and results stay quiet unless they bring news. */
    var succeeded = false

    /** A later run lasted long enough to be shown, so its result is shown too. */
    var laterRunShown = false

    var lastShownSuccess: Boolean? = null

    fun restart() {
        succeeded = false
        laterRunShown = false
        lastShownSuccess = null
    }
}

/**
 * AutoSync status on the video, when turned on in settings: a running sync pulses twice and then
 * dims to [RUN_DIMMED_ALPHA] (or stays at the chosen opacity if that is fainter), since a run can take
 * a while; the result shows at the chosen opacity for
 * [RESULT_VISIBLE_MS]. After the first success it stays quiet for the rest of the
 * playback ([playbackKey]), except for a run lasting [LATER_RUN_SHOWN_AFTER_MS] (sync lost
 * mid-playback) with its result, or a success after a shown failure. Picking another subtitle in
 * the subtitle panel starts over. [allowed] is false while the controls or a panel cover the
 * corner; a result that lands meanwhile gets its full time once the corner is free again.
 */
@Composable
internal fun AutoSyncStatusOsd(
    subtitleUrl: String?,
    playbackKey: Any?,
    subtitlePanelOpen: Boolean,
    allowed: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    AutoSyncPreferences.ensureLoaded(context)
    val autoSyncEnabled by AutoSyncPreferences.enabled.collectAsState()
    val osdEnabled by AutoSyncPreferences.osdEnabled.collectAsState()
    if (!autoSyncEnabled || !osdEnabled) return

    val transparency by AutoSyncPreferences.osdTransparency.collectAsState()
    val dotOnly by AutoSyncPreferences.osdDotOnly.collectAsState()
    val status by AutoSyncSyncedSubtitle.status.collectAsState()
    val state = status?.takeIf { subtitleUrl != null && it.url == subtitleUrl }?.state

    val session = remember(playbackKey) { OsdSession(subtitleUrl) }
    var visible by remember { mutableStateOf(false) }
    // Kept after hiding so the fade-out still has something to draw.
    var shownState by remember { mutableStateOf<AutoSyncState?>(null) }
    // The result on screen; its time only counts while the corner is uncovered.
    var shownResult by remember { mutableStateOf<ShownResult?>(null) }
    // A running sync that has done its pulses; a result or a new run lights it up again.
    var dimmed by remember { mutableStateOf(false) }

    // Another subtitle picked in the subtitle panel is a sync the user asked for: show it again.
    SideEffect {
        if (subtitleUrl != session.lastSubtitleUrl) {
            if (subtitlePanelOpen && subtitleUrl != null) session.restart()
            session.lastSubtitleUrl = subtitleUrl
        }
    }

    LaunchedEffect(state, session) {
        val firstState = session.firstState
        session.firstState = false
        when {
            state == null -> {
                delay(STATUS_GAP_GRACE_MS)
                // A result still on screen finishes its time; only a running sync disappears.
                if (shownResult == null) visible = false
            }
            state == AutoSyncState.IN_PROGRESS -> {
                if (session.succeeded) {
                    // A result still on screen finishes its time; this run shows only if it lasts.
                    delay(LATER_RUN_SHOWN_AFTER_MS)
                    session.laterRunShown = true
                }
                // A run already on screen (another subtitle, the audio sync taking over) stays dimmed.
                if (!visible || shownState != AutoSyncState.IN_PROGRESS) dimmed = false
                shownResult = null
                shownState = state
                visible = true
            }
            firstState -> {
                // A result already there when this appears comes from before it: don't replay it.
                if (state.isSuccess()) session.succeeded = true
                visible = false
            }
            else -> {
                val success = state.isSuccess()
                val show = !session.succeeded || session.laterRunShown ||
                    (success && session.lastShownSuccess == false)
                session.laterRunShown = false
                if (success) session.succeeded = true
                if (show) {
                    session.lastShownSuccess = success
                    dimmed = false
                    shownState = state
                    shownResult = ShownResult()
                    visible = true
                }
            }
        }
    }
    LaunchedEffect(shownResult, allowed) {
        if (shownResult == null || !allowed) return@LaunchedEffect
        delay(RESULT_VISIBLE_MS)
        shownResult = null
        visible = false
    }
    // The pulses only count while the corner is uncovered, like the result's time.
    val pulsing = visible && shownState == AutoSyncState.IN_PROGRESS && !dimmed
    LaunchedEffect(pulsing, allowed) {
        if (!pulsing || !allowed) return@LaunchedEffect
        delay(RUN_PULSES_MS)
        dimmed = true
    }
    val chosenAlpha = 1f - transparency / 100f
    val shownAlpha by animateFloatAsState(
        targetValue = if (dimmed) minOf(chosenAlpha, RUN_DIMMED_ALPHA) else chosenAlpha,
        animationSpec = tween(600),
        label = "autosync_osd_run_alpha",
    )

    AnimatedVisibility(
        visible = allowed && visible,
        enter = fadeIn(animationSpec = tween(200)),
        exit = fadeOut(animationSpec = tween(400)),
        modifier = modifier.graphicsLayer { alpha = shownAlpha },
    ) {
        val current = shownState ?: return@AnimatedVisibility
        if (dotOnly) {
            AutoSyncStatusDot(current, animate = !dimmed)
        } else {
            AutoSyncStatusContent(state = current, onVideo = true, animate = !dimmed)
        }
    }
}

/**
 * The state's colour as a dot on a dark disc, pulsing while the sync runs and [animate] is on.
 * Without a label, a grey "not needed" dot reads as nothing done, so it takes the synced colour:
 * the subtitle is in sync.
 */
@Composable
private fun AutoSyncStatusDot(state: AutoSyncState, animate: Boolean) {
    val color = autoSyncStateVisual(
        if (state == AutoSyncState.NOT_NEEDED) AutoSyncState.SYNCED else state,
    ).color
    Box(
        modifier = Modifier
            .size(18.dp)
            .background(Color.Black.copy(alpha = 0.5f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (state == AutoSyncState.IN_PROGRESS && animate) {
            val pulse = rememberInfiniteTransition(label = "autosync_osd_dot").animateFloat(
                initialValue = 1f,
                targetValue = 0.35f,
                animationSpec = infiniteRepeatable(tween(durationMillis = DOT_PULSE_HALF_MS), RepeatMode.Reverse),
                label = "autosync_osd_dot_alpha",
            )
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .graphicsLayer { alpha = pulse.value }
                    .background(color, CircleShape),
            )
        } else {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .background(color, CircleShape),
            )
        }
    }
}
