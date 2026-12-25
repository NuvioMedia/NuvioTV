@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.player

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import com.nuvio.tv.ui.pointer.Card
import androidx.tv.material3.CardDefaults
import com.nuvio.tv.R
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncDetails
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncStatusIndicator
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncSyncedSubtitle
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncVia
import com.nuvio.tv.ui.theme.NuvioTheme
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.delay

@Composable
internal fun SubtitleSyncSidePanel(
    panel: SubtitleSyncPanelState,
    positionMs: Long,
    userDelayMs: Int,
    isOpen: Boolean,
    focusRequester: FocusRequester,
    onAction: (SubtitleSyncAction) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val status by AutoSyncSyncedSubtitle.status.collectAsState()
    val embeddedSyncedUrls by AutoSyncSyncedSubtitle.embeddedSyncedUrls.collectAsState()
    val details by AutoSyncSyncedSubtitle.details.collectAsState()
    val currentStatus = status?.takeIf { it.url == panel.subtitleUrl }
    val currentDetails = details?.takeIf { it.url == panel.subtitleUrl && it.via == currentStatus?.via }
    val actions = subtitleSyncActions(
        panel = panel,
        state = currentStatus?.state,
        via = currentStatus?.via,
        embeddedSynced = panel.subtitleUrl in embeddedSyncedUrls,
    )

    var freshSelectPressed by remember(panel) { mutableStateOf(false) }
    val trapFocus by rememberUpdatedState(isOpen)

    LaunchedEffect(panel) {
        delay(32)
        runCatching { focusRequester.requestFocus() }
    }

    Box(
        modifier = modifier
            .fillMaxHeight()
            .width(520.dp)
            .clip(RoundedCornerShape(topStart = NuvioTheme.spacing.lg, bottomStart = NuvioTheme.spacing.lg))
            .background(NuvioTheme.colors.BackgroundElevated)
            .focusProperties { onExit = { if (trapFocus) cancelFocusChange() } }
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                val isSelect = native.keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                    native.keyCode == KeyEvent.KEYCODE_ENTER ||
                    native.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                when {
                    !isSelect -> false
                    native.action == KeyEvent.ACTION_DOWN && native.repeatCount == 0 -> {
                        freshSelectPressed = true
                        false
                    }
                    else -> !freshSelectPressed
                }
            }
            .focusGroup()
    ) {
        Column(modifier = Modifier.padding(NuvioTheme.spacing.xl)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.subtitle_sync_panel_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = NuvioTheme.colors.TextPrimary
                )
                DialogButton(
                    text = stringResource(R.string.episodes_panel_close),
                    onClick = onClose,
                    isPrimary = false
                )
            }

            Spacer(modifier = Modifier.height(NuvioTheme.spacing.md))
            AutoSyncStatusIndicator(subtitleUrl = panel.subtitleUrl)
            Spacer(modifier = Modifier.height(NuvioTheme.spacing.md))
            SubtitleSyncStats(
                via = currentStatus?.via?.takeIf { panel.override != AutoSyncOverride.DISABLED },
                details = currentDetails?.takeIf { panel.override != AutoSyncOverride.DISABLED },
                positionMs = positionMs,
                userDelayMs = userDelayMs
            )
            Spacer(modifier = Modifier.height(NuvioTheme.spacing.lg))

            Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)) {
                actions.forEachIndexed { index, action ->
                    SubtitleSyncActionItem(
                        action = action,
                        modifier = if (index == 0) Modifier.focusRequester(focusRequester) else Modifier,
                        onClick = { onAction(action) }
                    )
                }
            }
        }
    }
}

@Composable
private fun SubtitleSyncActionItem(
    action: SubtitleSyncAction,
    modifier: Modifier,
    onClick: () -> Unit
) {
    val (title, description) = when (action) {
        SubtitleSyncAction.FORCE_AUDIO -> R.string.subtitle_sync_force_audio to R.string.subtitle_sync_force_audio_desc
        SubtitleSyncAction.USE_EMBEDDED -> R.string.subtitle_sync_use_embedded to R.string.subtitle_sync_use_embedded_desc
        SubtitleSyncAction.DISABLE -> R.string.subtitle_sync_disable to R.string.subtitle_sync_disable_desc
        SubtitleSyncAction.ENABLE -> R.string.subtitle_sync_enable to R.string.subtitle_sync_enable_desc
    }
    Card(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.colors(
            containerColor = NuvioTheme.colors.BackgroundCard,
            focusedContainerColor = NuvioTheme.colors.FocusBackground
        ),
        border = CardDefaults.border(
            focusedBorder = Border(
                border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                shape = RoundedCornerShape(NuvioTheme.radii.xl)
            )
        ),
        scale = CardDefaults.scale(focusedScale = 1.01f),
        shape = CardDefaults.shape(shape = RoundedCornerShape(NuvioTheme.radii.xl))
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(
                text = stringResource(title),
                style = MaterialTheme.typography.titleMedium,
                color = NuvioTheme.colors.TextPrimary
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(description),
                style = MaterialTheme.typography.bodyMedium,
                color = NuvioTheme.extendedColors.textSecondary
            )
        }
    }
}

@Composable
private fun SubtitleSyncStats(
    via: AutoSyncVia?,
    details: AutoSyncDetails?,
    positionMs: Long,
    userDelayMs: Int
) {
    val rows = buildList {
        via?.let {
            add(
                stringResource(R.string.subtitle_sync_stat_source) to stringResource(
                    if (it == AutoSyncVia.AUDIO) R.string.subtitle_sync_source_audio else R.string.subtitle_sync_source_embedded
                )
            )
        }
        details?.let { info ->
            val offsetMs = info.offsetMsAt(positionMs)
            add(
                stringResource(
                    if (info.applied) R.string.subtitle_sync_stat_offset else R.string.subtitle_sync_stat_offset_kept
                ) to formatSyncOffset(offsetMs)
            )
            val speedPercent = (info.scaleAt(positionMs) - 1.0) * 100.0
            if (abs(speedPercent) >= 0.05) {
                add(stringResource(R.string.subtitle_sync_stat_speed) to String.format(Locale.getDefault(), "%+.2f%%", speedPercent))
            }
            if (info.segments.size > 1) {
                add(stringResource(R.string.subtitle_sync_stat_segments) to info.segments.size.toString())
            }
            info.coveragePercent?.let {
                add(stringResource(R.string.subtitle_sync_stat_coverage) to "$it%")
            }
        }
        if (userDelayMs != 0) {
            add(stringResource(R.string.subtitle_sync_stat_user_delay) to formatSyncOffset(userDelayMs.toLong()))
        }
    }
    if (rows.isEmpty()) return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(NuvioTheme.radii.xl))
            .background(NuvioTheme.colors.BackgroundCard)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        rows.forEach { (label, value) ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = NuvioTheme.extendedColors.textSecondary
                )
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodyMedium,
                    color = NuvioTheme.colors.TextPrimary
                )
            }
        }
    }
}

private fun formatSyncOffset(offsetMs: Long): String =
    if (abs(offsetMs) < 1_000L) {
        String.format(Locale.getDefault(), "%+d ms", offsetMs)
    } else {
        String.format(Locale.getDefault(), "%+.2f s", offsetMs / 1_000.0)
    }
