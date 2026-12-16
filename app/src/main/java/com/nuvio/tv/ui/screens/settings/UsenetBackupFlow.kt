@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.settings

import android.content.ContentResolver
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.QrCode
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nuvio.tv.R
import com.nuvio.tv.core.qr.QrCodeGenerator
import com.nuvio.tv.core.server.DeviceIpAddress
import com.nuvio.tv.core.server.UsenetBackupServer
import com.nuvio.tv.core.usenet.UsenetBackup
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.screens.addon.QrCodeOverlay
import com.nuvio.tv.ui.screens.ambient.LocalAmbientIdleController
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

@Composable
internal fun UsenetBackupActions(
    exportFocus: FocusRequester,
    importFocus: FocusRequester,
    onExport: () -> Unit,
    onImport: () -> Unit
) {
    SettingsGroupCard(title = stringResource(R.string.usenet_backup_title)) {
        SettingsActionRow(
            title = stringResource(R.string.usenet_backup_export_title),
            subtitle = stringResource(R.string.usenet_backup_export_hint),
            leadingIcon = Icons.Default.FileUpload,
            modifier = Modifier.focusRequester(exportFocus),
            onClick = onExport
        )
        SettingsActionRow(
            title = stringResource(R.string.usenet_backup_import),
            subtitle = stringResource(R.string.usenet_backup_import_hint),
            leadingIcon = Icons.Default.FileDownload,
            modifier = Modifier.focusRequester(importFocus),
            onClick = onImport
        )
    }
}

private sealed interface Step {
    object Export : Step
    class Passphrase(val file: ByteArray? = null, val failed: Boolean = false) : Step
    class Destination(val download: ByteArray?, val suggestPhone: Boolean = false) : Step
    class Phone(val download: ByteArray?) : Step
    class ImportScope(val plan: UsenetBackup.Plan) : Step
    class Review(val plan: UsenetBackup.Plan) : Step
    class Message(val text: Int) : Step
    class Busy(val cancellable: Boolean) : Step
}

/** Scoped to one visit and one profile. Never persist files, passphrases or previews in saved state. */
@Composable
internal fun UsenetBackupFlow(
    exporting: Boolean,
    profileId: Int,
    model: UsenetSourcesViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf<Step>(if (exporting) Step.Export else Step.Destination(null)) }

    fun run(
        failure: Step,
        passphrase: CharArray? = null,
        committing: Boolean = false,
        operation: () -> Step
    ) {
        if (step is Step.Busy) {
            passphrase?.fill('\u0000')
            return
        }
        step = Step.Busy(cancellable = !committing)
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            step = try {
                if (committing) withContext(Dispatchers.IO) { operation() }
                else runInterruptible(Dispatchers.IO) { operation() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Parsing, provider and crypto exceptions can contain private details.
                failure
            } finally {
                passphrase?.fill('\u0000')
            }
        }
    }

    fun export(passphrase: CharArray?) = run(Step.Message(R.string.usenet_backup_export_error), passphrase) {
        Step.Destination(model.exportBackup(profileId, passphrase))
    }

    fun inspect(bytes: ByteArray): Step =
        if (UsenetBackup.isEncrypted(bytes)) Step.Passphrase(bytes)
        else Step.Review(model.previewBackup(profileId, bytes, null))

    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val bytes = (step as? Step.Destination)?.download ?: return@rememberLauncherForActivityResult
        // A TV picker stub returns the same null result as Back in a real picker. Keep the
        // prepared file for a phone transfer, but let users retry a working picker too.
        if (uri == null) step = Step.Destination(bytes, suggestPhone = true)
        else run(Step.Message(R.string.usenet_backup_write_error)) {
            requireDocument(uri)
            requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            Step.Message(R.string.usenet_backup_exported)
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val destination = step as? Step.Destination ?: return@rememberLauncherForActivityResult
        if (destination.download != null) return@rememberLauncherForActivityResult
        if (uri == null) step = Step.Destination(null, suggestPhone = true)
        else run(Step.Message(R.string.usenet_backup_read_error)) {
            requireDocument(uri)
            inspect(requireNotNull(context.contentResolver.openInputStream(uri)).use(UsenetBackup::read))
        }
    }

    when (val current = step) {
        Step.Export -> UsenetBackupScopeDialog(
            importing = false,
            onChoose = { if (it) step = Step.Passphrase() else export(null) },
            onDismiss = onDismiss
        )
        is Step.Passphrase -> UsenetPassphraseDialog(
            exporting = current.file == null,
            failed = current.failed,
            onSubmit = { phrase ->
                val file = current.file
                if (file == null) export(phrase)
                else run(Step.Passphrase(file, failed = true), phrase) {
                    Step.ImportScope(model.previewBackup(profileId, file, phrase))
                }
            },
            onDismiss = onDismiss
        )
        is Step.Destination -> TransferDestinationDialog(
            exporting = current.download != null,
            suggestPhone = current.suggestPhone,
            onFile = {
                try {
                    if (current.download != null) create.launch("nuvio-usenet.json")
                    else open.launch(arrayOf("application/json", "application/octet-stream", "text/plain"))
                } catch (_: Exception) {
                    // Android TV devices may ship without DocumentsUI.
                    step = Step.Destination(current.download, suggestPhone = true)
                }
            },
            onPhone = { step = Step.Phone(current.download) },
            onDismiss = onDismiss
        )
        is Step.Phone -> PhoneTransfer(
            download = current.download,
            onUpload = { bytes -> run(Step.Message(R.string.usenet_backup_read_error)) { inspect(bytes) } },
            onMessage = { step = Step.Message(it) },
            onDismiss = onDismiss
        )
        is Step.ImportScope -> UsenetBackupScopeDialog(
            importing = true,
            onChoose = { all ->
                if (all) step = Step.Review(current.plan)
                else run(Step.Message(R.string.usenet_backup_read_error)) { Step.Review(current.plan.settingsOnly()) }
            },
            onDismiss = onDismiss
        )
        is Step.Review -> {
            val plan = current.plan
            UsenetImportDialog(
                includesCredentials = plan.includesCredentials,
                providerCount = plan.sources.providers.size,
                indexerCount = plan.sources.indexers.size,
                allowsPrivateNetwork = plan.playback.allowPrivateNetwork && !plan.previousPlayback.allowPrivateNetwork,
                disablesPrivateNetwork = !plan.playback.allowPrivateNetwork && plan.previousPlayback.allowPrivateNetwork,
                needsActivation = plan.needsActivation,
                onConfirm = { allowPrivate ->
                    run(Step.Message(R.string.usenet_backup_restore_error), committing = true) {
                        model.restoreBackup(profileId, plan, allowPrivate)
                        Step.Message(R.string.usenet_backup_imported)
                    }
                },
                onDismiss = onDismiss
            )
        }
        is Step.Message -> NuvioDialog(
            title = stringResource(R.string.usenet_backup_title),
            subtitle = stringResource(current.text),
            onDismiss = onDismiss
        ) {
            SettingsDialogActionRow {
                SettingsDialogActionButton(stringResource(R.string.action_close), onDismiss, primary = true)
            }
        }
        is Step.Busy -> NuvioDialog(
            title = stringResource(R.string.usenet_backup_working),
            onDismiss = { if (current.cancellable) onDismiss() }
        ) {
            if (current.cancellable) SettingsDialogActionRow {
                SettingsDialogActionButton(stringResource(R.string.action_cancel), onDismiss)
            }
        }
    }
}

private fun requireDocument(uri: Uri) {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT && !uri.authority.isNullOrBlank())
}

@Composable
private fun TransferDestinationDialog(
    exporting: Boolean,
    suggestPhone: Boolean,
    onFile: () -> Unit,
    onPhone: () -> Unit,
    onDismiss: () -> Unit
) {
    val focus = remember { FocusRequester() }
    NuvioDialog(
        title = stringResource(if (exporting) R.string.usenet_backup_save_to else R.string.usenet_backup_open_from),
        subtitle = if (suggestPhone) stringResource(R.string.usenet_backup_no_picker) else null,
        onDismiss = onDismiss,
        width = 560.dp,
        usePlatformDefaultWidth = false
    ) {
        SettingsActionRow(
            title = stringResource(R.string.usenet_backup_files),
            subtitle = stringResource(R.string.usenet_backup_files_hint),
            leadingIcon = Icons.Default.FolderOpen,
            onClick = onFile,
            modifier = if (!suggestPhone) Modifier.focusRequester(focus) else Modifier
        )
        SettingsActionRow(
            title = stringResource(R.string.usenet_backup_phone),
            subtitle = stringResource(R.string.usenet_backup_phone_hint),
            leadingIcon = Icons.Default.QrCode,
            onClick = onPhone,
            modifier = if (suggestPhone) Modifier.focusRequester(focus) else Modifier
        )
        SettingsDialogActionRow {
            SettingsDialogActionButton(stringResource(R.string.action_cancel), onDismiss)
        }
        LaunchedEffect(suggestPhone) { focus.requestFocusAfterFrames() }
    }
}

@Composable
private fun PhoneTransfer(
    download: ByteArray?,
    onUpload: (ByteArray) -> Unit,
    onMessage: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val ambient = LocalAmbientIdleController.current
    val scope = rememberCoroutineScope()
    var qr by remember { mutableStateOf<Bitmap?>(null) }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) onDismiss()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(Unit) {
        // Let the HTTP response finish before dismissing the QR screen and closing its socket.
        fun complete(action: () -> Unit) {
            scope.launch {
                delay(750)
                // Ambient mode may have started while the phone was choosing the file.
                ambient?.dismiss()
                action()
            }
        }
        val server = UsenetBackupServer(
            download, { context.getString(it) },
            onUpload = { bytes -> complete { onUpload(bytes) } },
            onDownload = { complete { onMessage(R.string.usenet_backup_sent) } }
        )
        try {
            qr = withContext(Dispatchers.IO) {
                val ip = requireNotNull(DeviceIpAddress.get(context))
                server.start(4_000, true)
                QrCodeGenerator.generate("http://$ip:" + server.listeningPort + "/#" + server.token)
            }
            delay(3 * 60_000L)
            onMessage(R.string.usenet_backup_expired)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            onMessage(R.string.usenet_backup_phone_error)
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { server.stop() }
        }
    }
    // A separate window keeps remote focus out of the settings behind the QR code.
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        QrCodeOverlay(
            qrBitmap = qr,
            serverUrl = null,
            instruction = stringResource(if (download == null) R.string.usenet_backup_scan_upload else R.string.usenet_backup_scan_download),
            status = stringResource(R.string.usenet_backup_once),
            onClose = onDismiss
        )
    }
}
