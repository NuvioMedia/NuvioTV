package com.nuvio.tv.ui.screens.player.autosync

import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PriorityHigh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Sync
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.ui.theme.NuvioPrimitives
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class AutoSyncState { IN_PROGRESS, SYNCED, NOT_NEEDED, NO_FIT, NO_REFERENCE, FAILED }

/**
 * Where AutoSync, or the audio sync after it, stands with the add-on subtitle it last handled.
 * Cleared whenever the sidecar starts or stops a subtitle, since that renders the original timing again.
 */
internal object AutoSyncSyncedSubtitle {
    class Status(val url: String, val state: AutoSyncState)

    private val _status = MutableStateFlow<Status?>(null)
    val status: StateFlow<Status?> = _status.asStateFlow()

    fun start(subtitleUrl: String): Status =
        Status(subtitleUrl, AutoSyncState.IN_PROGRESS).also { _status.value = it }

    fun mark(subtitleUrl: String, state: AutoSyncState = AutoSyncState.SYNCED) {
        _status.value = Status(subtitleUrl, state)
    }

    fun fail(run: Status?) {
        if (run != null) _status.compareAndSet(run, Status(run.url, AutoSyncState.FAILED))
    }

    fun end(run: Status?) {
        if (run != null) _status.compareAndSet(run, null)
    }

    fun clear() {
        _status.value = null
    }
}

/** "Auto synced" chip for the selected add-on subtitle in the subtitle list; empty otherwise. */
@Composable
internal fun AutoSyncedChip(subtitleUrl: String, selected: Boolean) {
    val status by AutoSyncSyncedSubtitle.status.collectAsState()
    val synced = status?.takeIf { it.url == subtitleUrl }?.state == AutoSyncState.SYNCED
    if (!selected || !synced) return

    val contentColor = NuvioTheme.colors.OnSecondary.copy(alpha = 0.9f)
    Row(
        modifier = Modifier
            .background(NuvioTheme.colors.OnSecondary.copy(alpha = 0.14f), RoundedCornerShape(999.dp))
            .padding(horizontal = NuvioTheme.spacing.sm, vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Default.Sync,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(12.dp),
        )
        Text(
            text = stringResource(R.string.autosync_label_synced),
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
internal fun AutoSyncStatusIndicator(subtitleUrl: String?, modifier: Modifier = Modifier) {
    val status by AutoSyncSyncedSubtitle.status.collectAsState()
    val state = status?.takeIf { subtitleUrl != null && it.url == subtitleUrl }?.state ?: return
    AutoSyncStatusContent(state, modifier)
}

internal data class AutoSyncStateVisual(val icon: ImageVector, val color: Color, @StringRes val label: Int)

@Composable
internal fun autoSyncStateVisual(state: AutoSyncState): AutoSyncStateVisual {
    val colors = NuvioTheme.colors
    val (icon, color, label) = when (state) {
        AutoSyncState.SYNCED -> Triple(Icons.Default.Check, colors.Success, R.string.autosync_status_synced)
        AutoSyncState.NOT_NEEDED -> Triple(
            Icons.AutoMirrored.Filled.ArrowForward,
            colors.TextSecondary,
            R.string.autosync_status_not_needed,
        )
        AutoSyncState.IN_PROGRESS -> Triple(Icons.Default.Sync, colors.Warning, R.string.autosync_status_in_progress)
        AutoSyncState.NO_FIT -> Triple(
            Icons.Default.PriorityHigh,
            NuvioPrimitives.violet300,
            R.string.autosync_status_no_fit,
        )
        AutoSyncState.NO_REFERENCE -> Triple(
            Icons.Default.Remove,
            colors.TextSecondary,
            R.string.autosync_status_no_reference,
        )
        AutoSyncState.FAILED -> Triple(Icons.Default.Close, colors.Error, R.string.autosync_status_failed)
    }
    return AutoSyncStateVisual(icon, color, label)
}

/** Text shadow that keeps the status readable straight on the video, without a backdrop. */
private val OnVideoTextShadow = Shadow(color = Color.Black.copy(alpha = 0.85f), offset = Offset(0f, 1.5f), blurRadius = 4f)

/**
 * Status icon with the "Auto Sync Status" title and the state below it.
 * [onVideo] draws it over the playing video: brighter title and a text shadow instead of a panel.
 * [animate] off stops the running-sync icon where it is.
 */
@Composable
internal fun AutoSyncStatusContent(
    state: AutoSyncState,
    modifier: Modifier = Modifier,
    onVideo: Boolean = false,
    animate: Boolean = true,
) {
    val colors = NuvioTheme.colors
    val (icon, color, label) = autoSyncStateVisual(state)
    val shadow = if (onVideo) OnVideoTextShadow else null

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(16.dp)
                .background(color.copy(alpha = 0.18f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (state == AutoSyncState.IN_PROGRESS) {
                SpinningStatusIcon(icon, color, spinning = animate)
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = color,
                    modifier = Modifier.size(10.dp),
                )
            }
        }
        Column {
            Text(
                text = stringResource(R.string.autosync_status_title),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp, lineHeight = 12.sp, shadow = shadow),
                color = if (onVideo) Color.White.copy(alpha = 0.8f) else colors.TextTertiary,
            )
            Text(
                text = stringResource(label),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    shadow = shadow,
                ),
                color = color,
            )
        }
    }
}

@Composable
private fun SpinningStatusIcon(icon: ImageVector, tint: Color, spinning: Boolean) {
    val angle = remember { Animatable(0f) }
    // Stopping leaves the icon at its angle instead of snapping it back upright.
    LaunchedEffect(spinning) {
        if (!spinning) return@LaunchedEffect
        while (true) {
            angle.snapTo(angle.value % 360f)
            angle.animateTo(angle.value - 360f, tween(durationMillis = 1_200, easing = LinearEasing))
        }
    }
    Icon(
        imageVector = icon,
        contentDescription = null,
        tint = tint,
        modifier = Modifier
            .size(10.dp)
            .graphicsLayer { rotationZ = angle.value },
    )
}
