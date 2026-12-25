@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.HueBridgeStatus
import com.nuvio.tv.domain.model.HueDiscoveredBridge
import com.nuvio.tv.domain.model.HueScene
import com.nuvio.tv.domain.model.HueSettings
import com.nuvio.tv.domain.model.HueTrigger
import com.nuvio.tv.domain.model.HueTriggerSettings
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import com.nuvio.tv.ui.theme.NuvioTheme
import java.util.Locale

@Composable
fun HueSettingsContent(
    viewModel: HueSettingsViewModel = hiltViewModel(),
    initialFocusRequester: FocusRequester? = null
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var showPairDialog by rememberSaveable { mutableStateOf(false) }
    var showUnpairDialog by rememberSaveable { mutableStateOf(false) }
    var scenePickerTrigger by remember { mutableStateOf<HueTrigger?>(null) }

    LaunchedEffect(uiState.settings.isPaired) {
        if (uiState.settings.isPaired && showPairDialog) {
            showPairDialog = false
        }
    }

    val settings = uiState.settings
    val bridgeStatus = if (
        settings.isPaired && uiState.bridgeStatus == HueBridgeStatus.UNPAIRED
    ) {
        HueBridgeStatus.LOADING
    } else {
        uiState.bridgeStatus
    }
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SettingsDetailHeader(
            title = stringResource(R.string.hue_title),
            subtitle = stringResource(R.string.hue_subtitle)
        )
        SettingsGroupCard(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            val listState = rememberLazyListState()
            Box(modifier = Modifier.fillMaxSize()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = NuvioTheme.spacing.sm),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item(key = "hue_bridge") {
                        if (!settings.isPaired) {
                            SettingsActionRow(
                                title = stringResource(R.string.hue_bridge_connect_title),
                                subtitle = stringResource(R.string.hue_bridge_connect_subtitle),
                                leadingIcon = Icons.Default.Lightbulb,
                                onClick = {
                                    showPairDialog = true
                                    viewModel.startDiscovery()
                                },
                                modifier = Modifier
                                    .padding(top = NuvioTheme.spacing.xxs)
                                    .then(initialFocusModifier(initialFocusRequester))
                            )
                        } else {
                            SettingsActionRow(
                                title = stringResource(R.string.hue_bridge_title),
                                subtitle = hueBridgeStatusText(
                                    bridgeIp = settings.bridgeIp,
                                    status = bridgeStatus,
                                    sceneCount = uiState.scenes.size
                                ),
                                value = if (bridgeStatus == HueBridgeStatus.LOADING) {
                                    stringResource(R.string.hue_bridge_refreshing_value)
                                } else {
                                    stringResource(R.string.hue_bridge_refresh_value)
                                },
                                leadingIcon = Icons.Default.Lightbulb,
                                onClick = viewModel::refreshScenes,
                                enabled = bridgeStatus != HueBridgeStatus.LOADING,
                                modifier = Modifier
                                    .padding(top = NuvioTheme.spacing.xxs)
                                    .then(initialFocusModifier(initialFocusRequester))
                            )
                        }
                    }

                    if (settings.isPaired) {
                        HueTrigger.entries.forEach { trigger ->
                            val config = settings.trigger(trigger)
                            item(key = "hue_trigger_${trigger.storageKey}_scene") {
                                SettingsActionRow(
                                    title = hueTriggerTitle(trigger),
                                    subtitle = hueTriggerSubtitle(trigger),
                                    value = hueSceneValue(
                                        config = config,
                                        scenes = uiState.scenes,
                                        bridgeStatus = bridgeStatus
                                    ),
                                    onClick = { scenePickerTrigger = trigger }
                                )
                            }
                            item(key = "hue_trigger_${trigger.storageKey}_transition") {
                                SliderSettingsItem(
                                    title = stringResource(
                                        R.string.hue_transition_title,
                                        hueTriggerTitle(trigger)
                                    ),
                                    value = config.transitionMs,
                                    valueText = hueTransitionValue(config.transitionMs),
                                    minValue = HueSettings.MIN_TRANSITION_MS,
                                    maxValue = HueSettings.MAX_TRANSITION_MS,
                                    step = HueSettings.TRANSITION_STEP_MS,
                                    onValueChange = { viewModel.setTriggerTransitionMs(trigger, it) }
                                )
                            }
                        }
                        item(key = "hue_disconnect") {
                            SettingsActionRow(
                                title = stringResource(R.string.hue_unpair_row_title),
                                subtitle = stringResource(R.string.hue_unpair_row_subtitle),
                                leadingIcon = Icons.Default.Delete,
                                onClick = { showUnpairDialog = true }
                            )
                        }
                    }
                }
                SettingsVerticalScrollIndicators(state = listState)
            }
        }
    }

    val pickerTrigger = scenePickerTrigger
    if (pickerTrigger != null) {
        val config = settings.trigger(pickerTrigger)
        val offLabel = stringResource(R.string.hue_scene_off)
        val unknownArea = stringResource(R.string.hue_scene_dialog_unknown_area)
        val options = buildList {
            add(
                SettingsPickerOption(
                    value = "",
                    title = offLabel,
                    description = stringResource(R.string.hue_scene_dialog_off_description)
                )
            )
            uiState.scenes.forEach { scene ->
                add(
                    SettingsPickerOption(
                        value = scene.id,
                        title = scene.name,
                        description = scene.areaName.ifBlank { unknownArea }
                    )
                )
            }
        }
        SettingsSingleChoiceDialog(
            title = stringResource(R.string.hue_scene_dialog_title, hueTriggerTitle(pickerTrigger)),
            subtitle = when {
                uiState.scenes.isNotEmpty() -> stringResource(R.string.hue_scene_dialog_subtitle)
                bridgeStatus == HueBridgeStatus.UNREACHABLE ||
                    bridgeStatus == HueBridgeStatus.UNAUTHORIZED ->
                    stringResource(R.string.hue_scene_dialog_subtitle_unavailable)
                else -> stringResource(R.string.hue_scene_dialog_subtitle_no_scenes)
            },
            options = options,
            selectedValue = if (config.enabled) config.sceneId.orEmpty() else "",
            onOptionSelected = { sceneId ->
                viewModel.selectTriggerScene(pickerTrigger, sceneId.takeIf { it.isNotBlank() })
                scenePickerTrigger = null
            },
            onDismiss = { scenePickerTrigger = null },
            width = 600.dp,
            maxHeight = 460.dp
        )
    }

    if (showPairDialog) {
        HuePairBridgeDialog(
            pairing = uiState.pairing,
            onPair = viewModel::startPairing,
            onCancelPairing = viewModel::cancelPairing,
            onClearError = viewModel::clearPairingError,
            onDismiss = {
                showPairDialog = false
                viewModel.onPairDialogDismissed()
            }
        )
    }

    if (showUnpairDialog) {
        val cancelFocusRequester = remember { FocusRequester() }
        LaunchedEffect(Unit) {
            cancelFocusRequester.requestFocusAfterFrames()
        }
        NuvioDialog(
            onDismiss = { showUnpairDialog = false },
            title = stringResource(R.string.hue_unpair_dialog_title),
            subtitle = stringResource(R.string.hue_unpair_dialog_subtitle),
            width = 560.dp
        ) {
            SettingsDialogActionRow {
                SettingsDialogActionButton(
                    text = stringResource(R.string.hue_unpair_cancel),
                    onClick = { showUnpairDialog = false },
                    modifier = Modifier.focusRequester(cancelFocusRequester)
                )
                SettingsDialogActionButton(
                    text = stringResource(R.string.hue_unpair_confirm),
                    onClick = {
                        showUnpairDialog = false
                        viewModel.unpair()
                    },
                    primary = true
                )
            }
        }
    }
}

@Composable
private fun HuePairBridgeDialog(
    pairing: HuePairingUiState,
    onPair: (String) -> Unit,
    onCancelPairing: () -> Unit,
    onClearError: () -> Unit,
    onDismiss: () -> Unit
) {
    var manualIp by rememberSaveable { mutableStateOf("") }
    val cancelFocusRequester = remember { FocusRequester() }
    val firstBridgeFocusRequester = remember { FocusRequester() }
    val manualIpFocusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        cancelFocusRequester.requestFocusAfterFrames()
    }
    LaunchedEffect(pairing.isPairing, pairing.isDiscovering, pairing.discoveredBridges) {
        when {
            pairing.isPairing -> cancelFocusRequester.requestFocusAfterFrames()
            pairing.isDiscovering -> Unit
            pairing.discoveredBridges.isNotEmpty() -> firstBridgeFocusRequester.requestFocusAfterFrames()
            else -> manualIpFocusRequester.requestFocusAfterFrames()
        }
    }

    NuvioDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.hue_pair_title),
        subtitle = stringResource(R.string.hue_pair_subtitle),
        width = 680.dp
    ) {
        if (pairing.isPairing) {
            Text(
                text = stringResource(R.string.hue_pair_waiting_title),
                style = MaterialTheme.typography.titleMedium,
                color = NuvioTheme.colors.TextPrimary
            )
            Text(
                text = stringResource(
                    R.string.hue_pair_waiting_body,
                    pairing.pairingIp.orEmpty(),
                    pairing.secondsRemaining
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = NuvioTheme.colors.TextSecondary
            )
            SettingsDialogActionRow {
                SettingsDialogActionButton(
                    text = stringResource(R.string.hue_pair_waiting_button),
                    onClick = onCancelPairing,
                    modifier = Modifier.focusRequester(cancelFocusRequester)
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                pairing.error?.let { error ->
                    Text(
                        text = huePairingErrorText(error),
                        style = MaterialTheme.typography.bodyMedium,
                        color = NuvioTheme.colors.Error
                    )
                }
                if (pairing.isDiscovering && pairing.discoveredBridges.isEmpty()) {
                    Text(
                        text = stringResource(R.string.hue_pair_searching),
                        style = MaterialTheme.typography.bodyMedium,
                        color = NuvioTheme.colors.TextSecondary
                    )
                }
                if (pairing.discoveredBridges.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.hue_pair_found_header),
                        style = MaterialTheme.typography.labelMedium,
                        color = NuvioTheme.colors.TextTertiary
                    )
                    pairing.discoveredBridges.forEachIndexed { index, bridge ->
                        HueDiscoveredBridgeRow(
                            bridge = bridge,
                            onPair = { onPair(bridge.ipAddress) },
                            modifier = if (index == 0) {
                                Modifier.focusRequester(firstBridgeFocusRequester)
                            } else {
                                Modifier
                            }
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.hue_pair_manual_header),
                    style = MaterialTheme.typography.labelMedium,
                    color = NuvioTheme.colors.TextTertiary
                )
                SourceField(
                    label = stringResource(R.string.hue_pair_manual_label),
                    value = manualIp,
                    changed = {
                        manualIp = it
                        onClearError()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    focusRequester = manualIpFocusRequester
                )
            }
            SettingsDialogActionRow {
                SettingsDialogActionButton(
                    text = stringResource(R.string.hue_unpair_cancel),
                    onClick = onDismiss,
                    modifier = Modifier.focusRequester(cancelFocusRequester)
                )
                SettingsDialogActionButton(
                    text = stringResource(R.string.hue_pair_button),
                    onClick = { onPair(manualIp) },
                    primary = true,
                    enabled = manualIp.isNotBlank()
                )
            }
        }
    }
}

@Composable
private fun HueDiscoveredBridgeRow(
    bridge: HueDiscoveredBridge,
    onPair: () -> Unit,
    modifier: Modifier = Modifier
) {
    val title = if (bridge.id.isBlank()) {
        stringResource(R.string.hue_pair_discovered_row_title_unknown)
    } else {
        stringResource(
            R.string.hue_pair_discovered_row_title,
            bridge.id.takeLast(6).uppercase(Locale.ROOT)
        )
    }
    SettingsActionRow(
        title = title,
        subtitle = bridge.ipAddress,
        value = stringResource(R.string.hue_pair_discovered_row_value),
        onClick = onPair,
        modifier = modifier
    )
}

private fun initialFocusModifier(focusRequester: FocusRequester?): Modifier =
    if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier

@Composable
private fun hueTriggerTitle(trigger: HueTrigger): String = stringResource(
    when (trigger) {
        HueTrigger.START -> R.string.hue_trigger_start
        HueTrigger.PAUSE -> R.string.hue_trigger_pause
        HueTrigger.PLAY -> R.string.hue_trigger_play
        HueTrigger.STOP -> R.string.hue_trigger_stop
    }
)

@Composable
private fun hueTriggerSubtitle(trigger: HueTrigger): String = stringResource(
    when (trigger) {
        HueTrigger.START -> R.string.hue_trigger_start_subtitle
        HueTrigger.PAUSE -> R.string.hue_trigger_pause_subtitle
        HueTrigger.PLAY -> R.string.hue_trigger_play_subtitle
        HueTrigger.STOP -> R.string.hue_trigger_stop_subtitle
    }
)

@Composable
private fun hueTransitionValue(transitionMs: Int): String =
    if (transitionMs <= 0) {
        stringResource(R.string.hue_transition_instant)
    } else {
        stringResource(R.string.hue_transition_seconds, transitionMs / 1000f)
    }

@Composable
private fun hueSceneValue(
    config: HueTriggerSettings,
    scenes: List<HueScene>,
    bridgeStatus: HueBridgeStatus
): String {
    val offLabel = stringResource(R.string.hue_scene_off)
    if (!config.enabled || config.sceneId == null) return offLabel
    val canVerifyScene = scenes.isNotEmpty() || bridgeStatus == HueBridgeStatus.CONNECTED
    val isMissing = canVerifyScene && scenes.none { it.id == config.sceneId }
    return when {
        isMissing -> stringResource(
            R.string.hue_scene_unavailable,
            config.sceneName ?: config.sceneId
        )
        else -> config.sceneName ?: offLabel
    }
}

@Composable
private fun hueBridgeStatusText(
    bridgeIp: String,
    status: HueBridgeStatus,
    sceneCount: Int
): String = stringResource(
    when (status) {
        HueBridgeStatus.CONNECTED -> R.string.hue_bridge_status_connected
        HueBridgeStatus.LOADING -> R.string.hue_bridge_status_loading
        HueBridgeStatus.UNAUTHORIZED -> R.string.hue_bridge_status_unauthorized
        HueBridgeStatus.UNREACHABLE -> R.string.hue_bridge_status_unreachable
        HueBridgeStatus.UNPAIRED -> R.string.hue_bridge_connect_subtitle
    },
    bridgeIp,
    sceneCount
)

@Composable
private fun huePairingErrorText(error: HuePairingError): String = stringResource(
    when (error) {
        HuePairingError.INVALID_ADDRESS -> R.string.hue_pair_error_invalid_address
        HuePairingError.TIMEOUT -> R.string.hue_pair_error_timeout
        HuePairingError.BRIDGE_UNREACHABLE -> R.string.hue_pair_error_unreachable
        HuePairingError.FAILED -> R.string.hue_pair_error_failed
    }
)
