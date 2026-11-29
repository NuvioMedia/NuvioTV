package com.nuvio.tv.ui.screens.player.autosync

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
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
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay

/** How long a finished sync stays on the video before it fades out. */
private const val RESULT_VISIBLE_MS = 3_000L

/** Rides over the short gap while AutoSync switches to another subtitle and then marks it. */
private const val STATUS_GAP_GRACE_MS = 400L

/**
 * AutoSync status on the video, when turned on in settings: shown while a sync runs, then the
 * result for [RESULT_VISIBLE_MS]. [allowed] is false while the controls or a panel cover the corner;
 * a result that lands meanwhile gets its full time once the corner is free again.
 */
@Composable
internal fun AutoSyncStatusOsd(subtitleUrl: String?, allowed: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    AutoSyncPreferences.ensureLoaded(context)
    val autoSyncEnabled by AutoSyncPreferences.enabled.collectAsState()
    val osdEnabled by AutoSyncPreferences.osdEnabled.collectAsState()
    if (!autoSyncEnabled || !osdEnabled) return

    val transparency by AutoSyncPreferences.osdTransparency.collectAsState()
    val dotOnly by AutoSyncPreferences.osdDotOnly.collectAsState()
    val status by AutoSyncSyncedSubtitle.status.collectAsState()
    val state = status?.takeIf { subtitleUrl != null && it.url == subtitleUrl }?.state

    var visible by remember { mutableStateOf(false) }
    // Kept after hiding so the fade-out still has something to draw.
    var shownState by remember { mutableStateOf<AutoSyncState?>(null) }
    // A finished sync not yet on screen for its full time; the time only counts while uncovered.
    var pendingResult by remember { mutableStateOf<AutoSyncState?>(null) }
    val firstState = remember { AtomicBoolean(true) }
    LaunchedEffect(state) {
        // A result already there when this appears comes from before it: don't replay it.
        val alreadyFinished = firstState.getAndSet(false)
        when {
            state == AutoSyncState.IN_PROGRESS -> {
                pendingResult = null
                shownState = state
                visible = true
            }
            state == null -> {
                delay(STATUS_GAP_GRACE_MS)
                pendingResult = null
                visible = false
            }
            alreadyFinished -> {
                pendingResult = null
                visible = false
            }
            else -> {
                pendingResult = state
                shownState = state
                visible = true
            }
        }
    }
    LaunchedEffect(pendingResult, allowed) {
        if (pendingResult == null || !allowed) return@LaunchedEffect
        delay(RESULT_VISIBLE_MS)
        pendingResult = null
        visible = false
    }

    AnimatedVisibility(
        visible = allowed && visible,
        enter = fadeIn(animationSpec = tween(200)),
        exit = fadeOut(animationSpec = tween(400)),
        modifier = modifier.graphicsLayer { alpha = 1f - transparency / 100f },
    ) {
        val current = shownState ?: return@AnimatedVisibility
        if (dotOnly) {
            AutoSyncStatusDot(current)
        } else {
            AutoSyncStatusContent(state = current, onVideo = true)
        }
    }
}

/** The state's colour as a dot on a dark disc, pulsing while the sync runs. */
@Composable
private fun AutoSyncStatusDot(state: AutoSyncState) {
    val color = autoSyncStateVisual(state).color
    Box(
        modifier = Modifier
            .size(18.dp)
            .background(Color.Black.copy(alpha = 0.5f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (state == AutoSyncState.IN_PROGRESS) {
            val pulse = rememberInfiniteTransition(label = "autosync_osd_dot").animateFloat(
                initialValue = 1f,
                targetValue = 0.35f,
                animationSpec = infiniteRepeatable(tween(durationMillis = 700), RepeatMode.Reverse),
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
