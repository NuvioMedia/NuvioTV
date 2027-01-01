package com.nuvio.tv.ui.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nuvio.tv.R
import com.nuvio.tv.core.server.UsenetPhoneBackupSession
import com.nuvio.tv.core.usenet.UsenetBackup
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.screens.ambient.LocalAmbientIdleController
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

private sealed interface PhoneBackupStep {
    object AwaitApproval : PhoneBackupStep
    data class Passphrase(val failed: Boolean = false) : PhoneBackupStep
    class Scope(val plan: UsenetBackup.Plan) : PhoneBackupStep
    class Review(val plan: UsenetBackup.Plan) : PhoneBackupStep
    data class Working(val committing: Boolean = false) : PhoneBackupStep
}

/** The paired browser requests a file operation; authorization and passphrase entry stay on TV. */
@Composable
internal fun UsenetPhoneBackupFlow(request: UsenetPhoneBackupSession.Request, model: UsenetSourcesViewModel) {
    key(request.id) {
        // A newly composed NuvioDialog cancels immediately if ambient mode is already showing.
        // Wake once per authorized request, before composing any of its dialogs (not on polling).
        val ambient = LocalAmbientIdleController.current
        var ready by remember { mutableStateOf(ambient == null) }
        LaunchedEffect(Unit) {
            ambient?.dismiss()
            ready = true
        }
        if (ready) PhoneBackupRequest(request, model)
    }
}

@Composable
private fun PhoneBackupRequest(request: UsenetPhoneBackupSession.Request, model: UsenetSourcesViewModel) {
    val scope = rememberCoroutineScope()
    val importing = request.kind == UsenetPhoneBackupSession.Kind.IMPORT
    val credentials = request.kind == UsenetPhoneBackupSession.Kind.CREDENTIALS_EXPORT
    var step by remember {
        mutableStateOf<PhoneBackupStep>(
            if (importing) PhoneBackupStep.Working()
            else if (credentials) PhoneBackupStep.Passphrase() else PhoneBackupStep.AwaitApproval
        )
    }
    val cancel = { model.cancelPhoneBackup(request) }

    fun <T> run(
        passphrase: CharArray? = null,
        committing: Boolean = false,
        retryPassphrase: Boolean = false,
        onSuccess: (T) -> Unit,
        operation: () -> T
    ) {
        step = PhoneBackupStep.Working(committing)
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val result = if (committing) withContext(Dispatchers.IO) { operation() }
                else runInterruptible(Dispatchers.IO) { operation() }
                onSuccess(result)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (retryPassphrase) step = PhoneBackupStep.Passphrase(failed = true)
                else model.failPhoneBackup(request)
            } finally {
                passphrase?.fill('\u0000')
            }
        }
    }

    fun export(passphrase: CharArray?) = run(
        passphrase = passphrase,
        onSuccess = { bytes -> model.finishPhoneExport(request, bytes) }
    ) {
        model.exportPhoneBackup(request, passphrase)
    }

    if (importing) LaunchedEffect(Unit) {
        run(onSuccess = { next: PhoneBackupStep -> step = next }) {
            if (model.isPhoneBackupEncrypted(request)) PhoneBackupStep.Passphrase()
            else PhoneBackupStep.Review(model.previewPhoneBackup(request, null))
        }
    }

    when (val current = step) {
        PhoneBackupStep.AwaitApproval -> PhoneExportApproval(
            onDismiss = cancel,
            onApprove = {
                if (step === PhoneBackupStep.AwaitApproval) export(null)
            }
        )
        is PhoneBackupStep.Passphrase -> UsenetPassphraseDialog(
            exporting = !importing,
            failed = current.failed,
            onSubmit = { phrase ->
                if (step !== current) phrase.fill('\u0000')
                else if (importing) run(
                    passphrase = phrase,
                    retryPassphrase = true,
                    onSuccess = { plan: UsenetBackup.Plan -> step = PhoneBackupStep.Scope(plan) }
                ) { model.previewPhoneBackup(request, phrase) }
                else export(phrase)
            },
            onDismiss = cancel,
            exportActionText = R.string.usenet_backup_editor_tv_prepare
        )
        is PhoneBackupStep.Scope -> UsenetBackupScopeDialog(
            importing = true,
            onChoose = { all ->
                if (step === current) {
                    if (all) step = PhoneBackupStep.Review(current.plan)
                    else run(onSuccess = { plan: UsenetBackup.Plan -> step = PhoneBackupStep.Review(plan) }) {
                        current.plan.settingsOnly()
                    }
                }
            },
            onDismiss = cancel
        )
        is PhoneBackupStep.Review -> {
            val plan = current.plan
            UsenetImportDialog(
                includesCredentials = plan.includesCredentials,
                providerCount = plan.sources.providers.size,
                indexerCount = plan.sources.indexers.size,
                allowsPrivateNetwork = plan.playback.allowPrivateNetwork && !plan.previousPlayback.allowPrivateNetwork,
                disablesPrivateNetwork = !plan.playback.allowPrivateNetwork && plan.previousPlayback.allowPrivateNetwork,
                needsActivation = plan.needsActivation,
                onConfirm = { allowPrivate ->
                    if (step === current) run(
                        committing = true,
                        onSuccess = { _: Unit -> model.finishPhoneImport(request) }
                    ) { model.restorePhoneBackup(request, plan, allowPrivate) }
                },
                onDismiss = cancel
            )
        }
        is PhoneBackupStep.Working -> {
            val cancelFocus = remember { FocusRequester() }
            NuvioDialog(
                title = stringResource(R.string.usenet_backup_working),
                onDismiss = { if (!current.committing) cancel() }
            ) {
                if (!current.committing) {
                    SettingsDialogActionRow {
                        SettingsDialogActionButton(stringResource(R.string.action_cancel), cancel,
                            modifier = Modifier.focusRequester(cancelFocus))
                    }
                    LaunchedEffect(Unit) { cancelFocus.requestFocusAfterFrames() }
                }
            }
        }
    }
}

@Composable
private fun PhoneExportApproval(onDismiss: () -> Unit, onApprove: () -> Unit) {
    val cancel = remember { FocusRequester() }
    NuvioDialog(
        title = stringResource(R.string.usenet_backup_editor_tv_title),
        subtitle = stringResource(R.string.usenet_backup_editor_tv_settings),
        onDismiss = onDismiss,
        width = 560.dp,
        usePlatformDefaultWidth = false
    ) {
        SettingsDialogActionRow {
            SettingsDialogActionButton(stringResource(R.string.action_cancel), onDismiss,
                modifier = Modifier.focusRequester(cancel))
            SettingsDialogActionButton(
                stringResource(R.string.usenet_backup_editor_tv_allow),
                onApprove,
                primary = true
            )
        }
        LaunchedEffect(Unit) { cancel.requestFocusAfterFrames() }
    }
}
