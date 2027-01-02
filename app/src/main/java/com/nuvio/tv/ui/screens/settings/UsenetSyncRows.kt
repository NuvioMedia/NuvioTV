package com.nuvio.tv.ui.screens.settings

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import com.nuvio.tv.R
import com.nuvio.tv.core.sync.UsenetSyncState
import com.nuvio.tv.domain.model.ServerConfiguration
import com.nuvio.tv.ui.components.NuvioDialog

internal enum class UsenetSyncAction(@param:StringRes val label: Int, @param:StringRes val message: Int) {
    ENABLE(R.string.usenet_sync_enable, R.string.usenet_sync_consent),
    DISABLE(R.string.usenet_sync_disable, R.string.usenet_sync_disconnect),
    RETRY(R.string.action_retry, R.string.usenet_sync_error),
    KEEP_LOCAL(R.string.usenet_sync_keep_mine, R.string.usenet_sync_replace_cloud),
    USE_CLOUD(R.string.usenet_sync_use_cloud, R.string.usenet_sync_replace_local),
    DELETE_CLOUD(R.string.usenet_sync_delete, R.string.usenet_sync_delete_message)
}

@Composable
internal fun UsenetSyncRows(
    state: UsenetSyncState,
    customServer: ServerConfiguration? = null,
    onAction: (UsenetSyncAction) -> Unit
) {
    if (!state.available) return
    val toggle = remember { FocusRequester() }
    var confirmation by remember(state) { mutableStateOf<UsenetSyncAction?>(null) }
    val summary = when {
        state.busy -> R.string.usenet_sync_busy
        state.error -> R.string.usenet_sync_error
        state.conflict -> R.string.usenet_sync_conflict
        state.enabled -> R.string.usenet_sync_on
        else -> R.string.usenet_sync_off
    }
    SettingsToggleRow(
        title = stringResource(R.string.usenet_sync_title),
        subtitle = stringResource(summary),
        checked = state.enabled,
        onToggle = {
            if (!state.busy) confirmation = if (state.enabled) UsenetSyncAction.DISABLE else UsenetSyncAction.ENABLE
        },
        modifier = Modifier.focusRequester(toggle)
    )
    val actions = buildList {
        if (state.error && state.enabled) add(UsenetSyncAction.RETRY)
        if (state.conflict) {
            add(UsenetSyncAction.KEEP_LOCAL)
            add(UsenetSyncAction.USE_CLOUD)
        }
        if (state.hasCloudCopy) add(UsenetSyncAction.DELETE_CLOUD)
    }
    actions.forEach { action ->
        SettingsActionRow(
            title = stringResource(action.label),
            subtitle = stringResource(action.message),
            enabled = !state.busy,
            onClick = {
                toggle.requestFocus()
                if (action == UsenetSyncAction.RETRY) onAction(action) else confirmation = action
            }
        )
    }
    confirmation?.let { action ->
        val message = if (action == UsenetSyncAction.ENABLE && customServer != null) {
            val warning = when {
                customServer.isSecure -> ""
                customServer.isPublicHost -> stringResource(R.string.custom_server_warning_public_http)
                else -> stringResource(R.string.custom_server_warning_http)
            }
            listOf(stringResource(R.string.usenet_sync_custom_consent), warning).filter(String::isNotEmpty).joinToString("\n\n")
        } else stringResource(action.message)
        NuvioDialog(
            title = stringResource(R.string.usenet_sync_title),
            subtitle = message,
            onDismiss = { confirmation = null },
            usePlatformDefaultWidth = false
        ) {
            SettingsDialogActionRow {
                SettingsDialogActionButton(text = stringResource(R.string.action_cancel), onClick = { confirmation = null })
                SettingsDialogActionButton(
                    text = stringResource(action.label),
                    primary = true,
                    onClick = {
                        confirmation = null
                        onAction(action)
                    }
                )
            }
        }
    }
}
