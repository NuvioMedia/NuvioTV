package com.nuvio.tv.ui.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.text.NumberFormat
import com.nuvio.tv.R
import com.nuvio.tv.data.wetrakr.WeTrakrQuota
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.util.rememberRawSvgPainter

@Composable
internal fun WeTrakrAccountDialog(
    state: WeTrakrTrackerUiState,
    onStartConnection: () -> Unit,
    onRetryPolling: () -> Unit,
    onSync: () -> Unit,
    onDisconnect: () -> Unit,
    onDismiss: () -> Unit
) {
    val icon = rememberRawSvgPainter(R.raw.wetrakr_icon, 150.dp)
    if (state.isConnected) {
        val logo = rememberRawSvgPainter(R.raw.wetrakr_logo, 160.dp)
        ConnectedTrackingAccountDialog(TrackingDialogBrand.WETRAKR, logo, onDismiss) {
            ConnectedTrackingAccountContent(
                brand = TrackingDialogBrand.WETRAKR,
                logo = logo,
                logoContentDescription = stringResource(R.string.wetrakr_name),
                connectedLabel = weTrakrConnectedLabel(state.username ?: stringResource(R.string.wetrakr_account_fallback), state.plan),
                connectedDescription = stringResource(R.string.wetrakr_tracking_description) + "\n" +
                    stringResource(R.string.wetrakr_attribution),
                statusMessage = state.statusMessage,
                errorMessage = state.errorMessage,
                isLoading = state.isLoading || state.isSyncing,
                tokenRefreshText = weTrakrQuotaLabel(state.dailyQuota),
                onDisconnect = onDisconnect,
                onSync = onSync
            )
        }
    } else {
        NuvioDialog(onDismiss = onDismiss, title = "", width = 720.dp, titleTextAlign = TextAlign.Center, suppressFirstKeyUp = false) {
            TrackingDeviceAuthContent(
                providerName = stringResource(R.string.wetrakr_name),
                logo = icon,
                logoContentDescription = stringResource(R.string.wetrakr_name),
                logoLabel = stringResource(R.string.wetrakr_name),
                qrContentDescription = stringResource(R.string.wetrakr_qr_description),
                instruction = stringResource(R.string.wetrakr_awaiting_instruction),
                userCode = state.session?.userCode,
                displayUrl = state.session?.verificationUrl,
                qrUrl = state.session?.verificationUrlComplete,
                expiresAtEpochMs = state.session?.expiresAtEpochMs,
                isLoading = state.isLoading,
                isPolling = state.isPolling,
                credentialsConfigured = state.credentialsConfigured,
                statusMessage = state.statusMessage,
                errorMessage = state.errorMessage,
                missingCredentialsMessage = stringResource(R.string.wetrakr_missing_client),
                onStartConnection = onStartConnection,
                onRetryPolling = onRetryPolling,
                onDismiss = onDismiss
            )
        }
    }
}

@Composable
private fun weTrakrConnectedLabel(name: String, plan: String?): String {
    val planLabel = when {
        plan == null -> null
        plan.contains("vip", ignoreCase = true) -> stringResource(R.string.wetrakr_plan_vip)
        plan.contains("free", ignoreCase = true) -> stringResource(R.string.wetrakr_plan_free)
        else -> plan.replaceFirstChar { it.titlecase() }
    }
    return if (planLabel == null) {
        stringResource(R.string.wetrakr_connected_as, name)
    } else {
        stringResource(R.string.wetrakr_connected_as_plan, name, planLabel)
    }
}

@Composable
private fun weTrakrQuotaLabel(quota: WeTrakrQuota?): String? {
    quota ?: return null
    val now = System.currentTimeMillis()
    val resetAt = quota.resetAtEpochMs
    if (resetAt != null && resetAt <= now) return null
    val numbers = NumberFormat.getIntegerInstance()
    val usage = stringResource(R.string.wetrakr_daily_requests, numbers.format(quota.used), numbers.format(quota.limit))
    resetAt ?: return usage
    val minutes = ((resetAt - now) / 60_000L).coerceAtLeast(1L)
    val left = if (minutes >= 60L) {
        stringResource(R.string.wetrakr_quota_reset_hours, (minutes / 60L).toInt())
    } else {
        stringResource(R.string.wetrakr_quota_reset_minutes, minutes.toInt())
    }
    return stringResource(R.string.wetrakr_daily_requests_reset, usage, left)
}
