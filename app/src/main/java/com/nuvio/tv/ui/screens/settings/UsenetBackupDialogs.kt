package com.nuvio.tv.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Lock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.usenet.UsenetBackupCipher
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import com.nuvio.tv.ui.theme.NuvioTheme

@Composable
internal fun UsenetBackupScopeDialog(importing: Boolean, onChoose: (Boolean) -> Unit, onDismiss: () -> Unit) {
    val safeChoice = remember { FocusRequester() }
    NuvioDialog(
        title = stringResource(if (importing) R.string.usenet_backup_import else R.string.usenet_backup_export_title),
        onDismiss = onDismiss,
        width = 560.dp,
        usePlatformDefaultWidth = false
    ) {
        Column(
            modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            SettingsActionRow(
                title = stringResource(R.string.usenet_backup_settings_only),
                subtitle = stringResource(
                    if (importing) R.string.usenet_backup_import_keep_sources
                    else R.string.usenet_backup_settings_only_description
                ),
                leadingIcon = Icons.Default.Description,
                onClick = { onChoose(false) },
                modifier = Modifier.focusRequester(safeChoice)
            )
            SettingsActionRow(
                title = stringResource(R.string.usenet_backup_include_credentials),
                subtitle = stringResource(
                    if (importing) R.string.usenet_backup_import_with_credentials
                    else R.string.usenet_backup_include_credentials_description
                ),
                leadingIcon = Icons.Default.Lock,
                onClick = { onChoose(true) }
            )
        }
        SettingsDialogActionRow {
            SettingsDialogActionButton(stringResource(R.string.action_cancel), onDismiss)
        }
        LaunchedEffect(Unit) { safeChoice.requestFocusAfterFrames() }
    }
}

@Composable
internal fun UsenetPassphraseDialog(
    exporting: Boolean,
    failed: Boolean,
    onSubmit: (CharArray) -> Unit,
    onDismiss: () -> Unit,
    @androidx.annotation.StringRes exportActionText: Int = R.string.usenet_backup_choose_location
) {
    // Deliberately never saveable: a recreated activity must not restore a passphrase.
    var passphrase by remember(exporting) { mutableStateOf("") }
    var confirmation by remember(exporting) { mutableStateOf("") }
    var validationError by remember(exporting) { mutableStateOf<Int?>(null) }
    var editedSinceFailure by remember(failed) { mutableStateOf(false) }
    val cancel = remember { FocusRequester() }
    val minLength = UsenetBackupCipher.MIN_PASSPHRASE_LENGTH
    val maxLength = UsenetBackupCipher.MAX_PASSPHRASE_LENGTH
    val dismiss = {
        passphrase = ""
        confirmation = ""
        onDismiss()
    }
    val submit = {
        validationError = when {
            passphrase.isBlank() || passphrase.length !in minLength..maxLength -> R.string.usenet_backup_passphrase_length
            exporting && confirmation != passphrase -> R.string.usenet_backup_passphrase_mismatch
            else -> null
        }
        if (validationError == null) {
            val value = passphrase.toCharArray()
            passphrase = ""
            confirmation = ""
            editedSinceFailure = false
            // The caller owns the array and clears it after use.
            onSubmit(value)
        }
    }

    NuvioDialog(
        title = stringResource(if (exporting) R.string.usenet_backup_create_passphrase else R.string.usenet_backup_enter_passphrase),
        onDismiss = dismiss,
        width = 560.dp,
        usePlatformDefaultWidth = false
    ) {
        Column(
            modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            BackupDialogText(
                if (exporting) stringResource(R.string.usenet_backup_passphrase_create_hint, minLength)
                else stringResource(R.string.usenet_backup_passphrase_enter_hint)
            )
            SourceField(
                label = stringResource(R.string.usenet_backup_passphrase),
                value = passphrase,
                changed = {
                    if (it.length <= maxLength) passphrase = it
                    validationError = null
                    editedSinceFailure = true
                },
                secret = true
            )
            if (exporting) SourceField(
                label = stringResource(R.string.usenet_backup_passphrase_confirm),
                value = confirmation,
                changed = {
                    if (it.length <= maxLength) confirmation = it
                    validationError = null
                },
                secret = true
            )
            when (val error = validationError) {
                R.string.usenet_backup_passphrase_length ->
                    BackupDialogText(stringResource(error, minLength, maxLength), warning = true)
                null -> if (failed && !editedSinceFailure) {
                    BackupDialogText(stringResource(R.string.usenet_backup_passphrase_failed), warning = true)
                }
                else -> BackupDialogText(stringResource(error), warning = true)
            }
        }
        SettingsDialogActionRow {
            SettingsDialogActionButton(
                stringResource(R.string.action_cancel), dismiss, modifier = Modifier.focusRequester(cancel)
            )
            SettingsDialogActionButton(
                stringResource(if (exporting) exportActionText else R.string.usenet_backup_unlock),
                submit,
                primary = true
            )
        }
        LaunchedEffect(Unit) { cancel.requestFocusAfterFrames() }
    }
}

@Composable
internal fun UsenetImportDialog(
    includesCredentials: Boolean,
    providerCount: Int,
    indexerCount: Int,
    allowsPrivateNetwork: Boolean,
    disablesPrivateNetwork: Boolean = false,
    needsActivation: Boolean,
    onConfirm: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val cancel = remember { FocusRequester() }
    var allowPrivate by remember { mutableStateOf(false) }
    NuvioDialog(
        title = stringResource(R.string.usenet_backup_import_title),
        onDismiss = onDismiss,
        width = 560.dp,
        usePlatformDefaultWidth = false
    ) {
        Column(
            modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            BackupDialogText(stringResource(R.string.usenet_backup_import_settings))
            BackupDialogText(
                if (includesCredentials) stringResource(
                    R.string.usenet_backup_import_credentials,
                    pluralStringResource(R.plurals.usenet_providers_count, providerCount, providerCount),
                    pluralStringResource(R.plurals.usenet_indexers_count, indexerCount, indexerCount)
                )
                else stringResource(R.string.usenet_backup_import_keep_sources)
            )
            if (allowsPrivateNetwork) {
                SettingsToggleRow(
                    title = stringResource(R.string.usenet_self_hosted),
                    subtitle = stringResource(R.string.usenet_backup_import_private_network),
                    checked = allowPrivate,
                    onToggle = { allowPrivate = !allowPrivate }
                )
            }
            if (disablesPrivateNetwork) {
                BackupDialogText(stringResource(R.string.usenet_backup_disables_private_network), warning = true)
            }
            if (needsActivation) BackupDialogText(stringResource(R.string.usenet_backup_import_needs_activation))
        }
        SettingsDialogActionRow {
            SettingsDialogActionButton(
                stringResource(R.string.action_cancel), onDismiss, modifier = Modifier.focusRequester(cancel)
            )
            SettingsDialogActionButton(stringResource(R.string.action_import), { onConfirm(allowPrivate) }, primary = true)
        }
        LaunchedEffect(Unit) { cancel.requestFocusAfterFrames() }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun BackupDialogText(text: String, warning: Boolean = false) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (warning) NuvioTheme.colors.Warning else NuvioTheme.colors.TextSecondary
    )
}
