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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.HueArea
import com.nuvio.tv.domain.model.HueBridgeStatus
import com.nuvio.tv.domain.model.HueDiscoveredBridge
import com.nuvio.tv.domain.model.HueMediaSettings
import com.nuvio.tv.domain.model.HueScene
import com.nuvio.tv.domain.model.HueScheduleMode
import com.nuvio.tv.domain.model.HueScheduleSettings
import com.nuvio.tv.domain.model.HueSettings
import com.nuvio.tv.domain.model.HueTrigger
import com.nuvio.tv.domain.model.HueTriggerAction
import com.nuvio.tv.domain.model.HueTriggerSettings
import com.nuvio.tv.data.repository.normalizeHueBridgeAddress
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import com.nuvio.tv.ui.theme.NuvioTheme
import java.util.Locale

private enum class HueTimeField {
    START,
    END,
    MORNING
}

private const val HUE_TURN_OFF_PREFIX = "turn_off:"
private const val HUE_OTHER_AREA_KEY = "__other__"
private const val HUE_NO_SELECTION = "__none__"

@Composable
fun HueSettingsContent(
    viewModel: HueSettingsViewModel = hiltViewModel(),
    initialFocusRequester: FocusRequester? = null
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var showPairDialog by rememberSaveable { mutableStateOf(false) }
    var showUnpairDialog by rememberSaveable { mutableStateOf(false) }
    var showBridgeAddressDialog by rememberSaveable { mutableStateOf(false) }
    var scheduleModePickerVisible by rememberSaveable { mutableStateOf(false) }
    var scenePickerTrigger by rememberSaveable { mutableStateOf<HueTrigger?>(null) }
    var scenePickerAreaId by rememberSaveable { mutableStateOf<String?>(null) }
    var timePickerField by rememberSaveable { mutableStateOf<HueTimeField?>(null) }

    val settings = uiState.settings
    LaunchedEffect(uiState.pairing.completed) {
        if (uiState.pairing.completed) {
            showPairDialog = false
            viewModel.onPairDialogDismissed()
        }
    }
    LaunchedEffect(uiState.isLoaded, settings.isPaired) {
        initialFocusRequester?.requestFocusAfterFrames()
    }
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
                        if (!uiState.isLoaded) {
                            SettingsActionRow(
                                title = stringResource(R.string.hue_bridge_title),
                                subtitle = stringResource(R.string.hue_bridge_loading_subtitle),
                                value = stringResource(R.string.hue_bridge_refreshing_value),
                                leadingIcon = Icons.Default.Lightbulb,
                                onClick = {},
                                modifier = Modifier
                                    .padding(top = NuvioTheme.spacing.xxs)
                                    .then(initialFocusModifier(initialFocusRequester))
                            )
                        } else if (!settings.isPaired) {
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
                                onClick = {
                                    if (bridgeStatus != HueBridgeStatus.LOADING) viewModel.refreshScenes()
                                },
                                modifier = Modifier
                                    .padding(top = NuvioTheme.spacing.xxs)
                                    .then(initialFocusModifier(initialFocusRequester))
                            )
                        }
                    }

                    if (uiState.isLoaded && settings.isPaired) {
                        item(key = "hue_bridge_address") {
                            SettingsActionRow(
                                title = stringResource(R.string.hue_bridge_update_address_title),
                                subtitle = stringResource(R.string.hue_bridge_update_address_subtitle),
                                value = settings.bridgeIp,
                                onClick = { showBridgeAddressDialog = true }
                            )
                        }
                        item(key = "hue_bridge_repair") {
                            SettingsActionRow(
                                title = stringResource(R.string.hue_bridge_repair_title),
                                subtitle = stringResource(R.string.hue_bridge_repair_subtitle),
                                onClick = {
                                    showPairDialog = true
                                    viewModel.startDiscovery()
                                }
                            )
                        }
                        item(key = "hue_section_scenes") {
                            HueSectionLabel(stringResource(R.string.hue_section_scenes))
                        }
                        HueTrigger.entries.forEach { trigger ->
                            val config = settings.trigger(trigger)
                            item(key = "hue_trigger_${trigger.storageKey}_scene") {
                                SettingsActionRow(
                                    title = hueTriggerTitle(trigger),
                                    subtitle = hueTriggerSubtitle(trigger),
                                    value = hueTriggerActionValue(
                                        config = config,
                                        scenes = uiState.scenes,
                                        areas = uiState.areas,
                                        bridgeStatus = bridgeStatus
                                    ),
                                    onClick = {
                                        scenePickerTrigger = trigger
                                        scenePickerAreaId = null
                                    }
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

                        val schedule = settings.schedule
                        item(key = "hue_section_schedule") {
                            HueSectionLabel(stringResource(R.string.hue_section_schedule))
                        }
                        item(key = "hue_schedule_mode") {
                            SettingsActionRow(
                                title = stringResource(R.string.hue_schedule_mode_title),
                                subtitle = hueScheduleModeSubtitle(schedule.mode),
                                value = hueScheduleModeTitle(schedule.mode),
                                onClick = { scheduleModePickerVisible = true }
                            )
                        }
                        when (schedule.mode) {
                            HueScheduleMode.OFF -> Unit
                            HueScheduleMode.FIXED -> {
                                item(key = "hue_schedule_start") {
                                    SettingsActionRow(
                                        title = stringResource(R.string.hue_schedule_start_title),
                                        subtitle = stringResource(R.string.hue_schedule_start_subtitle),
                                        value = formatHueClock(schedule.startMinutes),
                                        onClick = { timePickerField = HueTimeField.START }
                                    )
                                }
                                item(key = "hue_schedule_end") {
                                    SettingsActionRow(
                                        title = stringResource(R.string.hue_schedule_stop_title),
                                        subtitle = stringResource(
                                            if (schedule.startMinutes > schedule.endMinutes) {
                                                R.string.hue_schedule_stop_subtitle_overnight
                                            } else {
                                                R.string.hue_schedule_stop_subtitle
                                            }
                                        ),
                                        value = formatHueClock(schedule.endMinutes),
                                        onClick = { timePickerField = HueTimeField.END }
                                    )
                                }
                            }
                            HueScheduleMode.SUNSET -> {
                                item(key = "hue_schedule_sunset_offset") {
                                    SliderSettingsItem(
                                        title = stringResource(R.string.hue_schedule_sunset_offset_title),
                                        subtitle = stringResource(R.string.hue_schedule_sunset_offset_subtitle),
                                        value = schedule.sunsetOffsetMinutes,
                                        valueText = formatHueSunsetOffset(schedule.sunsetOffsetMinutes),
                                        minValue = HueScheduleSettings.MIN_SUNSET_OFFSET_MINUTES,
                                        maxValue = HueScheduleSettings.MAX_SUNSET_OFFSET_MINUTES,
                                        step = HueScheduleSettings.SUNSET_OFFSET_STEP_MINUTES,
                                        onValueChange = viewModel::setSunsetOffsetMinutes
                                    )
                                }
                                item(key = "hue_schedule_morning") {
                                    SettingsActionRow(
                                        title = stringResource(R.string.hue_schedule_morning_title),
                                        subtitle = stringResource(R.string.hue_schedule_morning_subtitle),
                                        value = formatHueClock(schedule.morningMinutes),
                                        onClick = { timePickerField = HueTimeField.MORNING }
                                    )
                                }
                            }
                        }
                        if (schedule.mode != HueScheduleMode.OFF) {
                            item(key = "hue_schedule_activate") {
                                SettingsToggleRow(
                                    title = stringResource(R.string.hue_schedule_activate_title),
                                    subtitle = stringResource(R.string.hue_schedule_activate_subtitle),
                                    checked = schedule.activateDuringPlayback,
                                    onToggle = {
                                        viewModel.setActivateDuringPlayback(
                                            !schedule.activateDuringPlayback
                                        )
                                    }
                                )
                            }
                            item(key = "hue_schedule_skip_when_on") {
                                SettingsToggleRow(
                                    title = stringResource(R.string.hue_schedule_skip_when_on_title),
                                    subtitle = stringResource(R.string.hue_schedule_skip_when_on_subtitle),
                                    checked = schedule.skipWindowWhenLightOn,
                                    onToggle = {
                                        viewModel.setSkipWindowWhenLightOn(
                                            !schedule.skipWindowWhenLightOn
                                        )
                                    }
                                )
                            }
                        }

                        val media = settings.media
                        item(key = "hue_section_media") {
                            HueSectionLabel(stringResource(R.string.hue_section_media))
                        }
                        item(key = "hue_media_movies") {
                            SettingsToggleRow(
                                title = stringResource(R.string.hue_media_movies_title),
                                subtitle = stringResource(R.string.hue_media_movies_subtitle),
                                checked = media.moviesEnabled,
                                onToggle = { viewModel.setMoviesEnabled(!media.moviesEnabled) }
                            )
                        }
                        item(key = "hue_media_shows") {
                            SettingsToggleRow(
                                title = stringResource(R.string.hue_media_shows_title),
                                subtitle = stringResource(R.string.hue_media_shows_subtitle),
                                checked = media.showsEnabled,
                                onToggle = { viewModel.setShowsEnabled(!media.showsEnabled) }
                            )
                        }
                        item(key = "hue_media_other") {
                            SettingsToggleRow(
                                title = stringResource(R.string.hue_media_other_title),
                                subtitle = stringResource(R.string.hue_media_other_subtitle),
                                checked = media.otherEnabled,
                                onToggle = { viewModel.setOtherMediaEnabled(!media.otherEnabled) }
                            )
                        }
                        item(key = "hue_media_min_duration") {
                            SliderSettingsItem(
                                title = stringResource(R.string.hue_media_min_duration_title),
                                subtitle = stringResource(R.string.hue_media_min_duration_subtitle),
                                value = media.minDurationMinutes,
                                valueText = hueMinDurationValue(media.minDurationMinutes),
                                minValue = 0,
                                maxValue = HueMediaSettings.MAX_MIN_DURATION_MINUTES,
                                step = HueMediaSettings.DURATION_STEP_MINUTES,
                                onValueChange = viewModel::setMinDurationMinutes
                            )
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
        val pickerAreaId = scenePickerAreaId
        if (pickerAreaId == null) {
            val knownAreaIds = uiState.areas.map { it.id }.toSet()
            val hasOtherScenes = uiState.scenes.any {
                it.areaId.isBlank() || it.areaId !in knownAreaIds
            }
            val roomLabel = stringResource(R.string.hue_area_type_room)
            val zoneLabel = stringResource(R.string.hue_area_type_zone)
            val areaOptions = uiState.areas.map { area ->
                SettingsPickerOption(
                    value = area.id,
                    title = area.name,
                    description = when (area.type.lowercase(Locale.ROOT)) {
                        "room" -> roomLabel
                        "zone" -> zoneLabel
                        else -> null
                    }
                )
            }
            val currentAreaId = when {
                !config.enabled || !config.hasTarget -> ""
                config.action == HueTriggerAction.TURN_OFF -> uiState.areas
                    .firstOrNull { it.groupedLightId == config.targetGroupId }
                    ?.id
                    .orEmpty()
                else -> uiState.scenes
                    .firstOrNull { it.id == config.sceneId }
                    ?.areaId
                    ?.takeIf { it in knownAreaIds }
                    ?: if (hasOtherScenes) HUE_OTHER_AREA_KEY else ""
            }
            val options = buildList {
                add(
                    SettingsPickerOption(
                        value = "",
                        title = offLabel,
                        description = stringResource(R.string.hue_scene_dialog_off_description)
                    )
                )
                addAll(areaOptions)
                if (hasOtherScenes) {
                    add(
                        SettingsPickerOption(
                            value = HUE_OTHER_AREA_KEY,
                            title = stringResource(R.string.hue_area_other_title),
                            description = stringResource(R.string.hue_area_other_description)
                        )
                    )
                }
            }
            SettingsSingleChoiceDialog(
                title = stringResource(R.string.hue_area_dialog_title, hueTriggerTitle(pickerTrigger)),
                subtitle = when {
                    uiState.areas.isNotEmpty() || hasOtherScenes ->
                        stringResource(R.string.hue_area_dialog_subtitle)
                    bridgeStatus == HueBridgeStatus.UNREACHABLE ||
                        bridgeStatus == HueBridgeStatus.UNAUTHORIZED ->
                        stringResource(R.string.hue_scene_dialog_subtitle_unavailable)
                    else -> stringResource(R.string.hue_scene_dialog_subtitle_no_scenes)
                },
                options = options,
                selectedValue = if (
                    config.enabled && config.hasTarget && currentAreaId.isBlank()
                ) {
                    HUE_NO_SELECTION
                } else {
                    currentAreaId
                },
                onOptionSelected = { selection ->
                    if (selection.isBlank()) {
                        viewModel.selectTriggerScene(pickerTrigger, null)
                        scenePickerTrigger = null
                        scenePickerAreaId = null
                    } else {
                        scenePickerAreaId = selection
                    }
                },
                onDismiss = {
                    scenePickerTrigger = null
                    scenePickerAreaId = null
                },
                width = 560.dp,
                maxHeight = 480.dp
            )
        } else {
            val isOtherArea = pickerAreaId == HUE_OTHER_AREA_KEY
            val area = uiState.areas.firstOrNull { it.id == pickerAreaId }
            val knownAreaIds = uiState.areas.map { it.id }.toSet()
            val areaScenes = if (isOtherArea) {
                uiState.scenes.filter { it.areaId.isBlank() || it.areaId !in knownAreaIds }
            } else {
                uiState.scenes.filter { it.areaId == pickerAreaId }
            }
            val areaName = area?.name ?: stringResource(R.string.hue_area_other_title)
            val turnOffGroupedLightId = area?.groupedLightId
            val sceneOptions = areaScenes.map { scene ->
                SettingsPickerOption(
                    value = scene.id,
                    title = scene.name,
                    description = scene.areaName.ifBlank { unknownArea }
                )
            }
            val areaOptions = buildList {
                add(
                    SettingsPickerOption(
                        value = "",
                        title = offLabel,
                        description = stringResource(R.string.hue_scene_dialog_off_description)
                    )
                )
                addAll(sceneOptions)
                if (!isOtherArea && turnOffGroupedLightId != null) {
                    add(
                        SettingsPickerOption(
                            value = HUE_TURN_OFF_PREFIX + turnOffGroupedLightId,
                            title = stringResource(R.string.hue_action_turn_off_option_title, areaName),
                            description = stringResource(R.string.hue_action_turn_off_option_description)
                        )
                    )
                }
            }
            SettingsSingleChoiceDialog(
                title = stringResource(R.string.hue_scene_dialog_title, hueTriggerTitle(pickerTrigger)),
                subtitle = stringResource(R.string.hue_scene_dialog_subtitle_for_area, areaName),
                options = areaOptions,
                selectedValue = when {
                    !config.enabled || !config.hasTarget -> ""
                    config.action == HueTriggerAction.TURN_OFF ->
                        HUE_TURN_OFF_PREFIX + config.targetGroupId.orEmpty()
                    else -> config.sceneId.orEmpty()
                },
                onOptionSelected = { selection ->
                    when {
                        selection.isBlank() -> viewModel.selectTriggerScene(pickerTrigger, null)
                        selection.startsWith(HUE_TURN_OFF_PREFIX) -> viewModel.selectTriggerTurnOff(
                            pickerTrigger,
                            selection.removePrefix(HUE_TURN_OFF_PREFIX)
                        )
                        else -> viewModel.selectTriggerScene(pickerTrigger, selection)
                    }
                    scenePickerTrigger = null
                    scenePickerAreaId = null
                },
                onDismiss = { scenePickerAreaId = null },
                width = 640.dp,
                maxHeight = 460.dp
            )
        }
    }

    if (scheduleModePickerVisible) {
        SettingsSingleChoiceDialog(
            title = stringResource(R.string.hue_schedule_mode_dialog_title),
            subtitle = stringResource(R.string.hue_schedule_mode_dialog_subtitle),
            options = HueScheduleMode.entries.map { mode ->
                SettingsPickerOption(
                    value = mode,
                    title = hueScheduleModeTitle(mode),
                    description = hueScheduleModeDescription(mode)
                )
            },
            selectedValue = settings.schedule.mode,
            onOptionSelected = { mode ->
                viewModel.setScheduleMode(mode)
                scheduleModePickerVisible = false
            },
            onDismiss = { scheduleModePickerVisible = false },
            width = 620.dp,
            maxHeight = 400.dp
        )
    }

    val pickerTimeField = timePickerField
    if (pickerTimeField != null) {
        val initialMinutes = when (pickerTimeField) {
            HueTimeField.START -> settings.schedule.startMinutes
            HueTimeField.END -> settings.schedule.endMinutes
            HueTimeField.MORNING -> settings.schedule.morningMinutes
        }
        HueTimePickerDialog(
            title = stringResource(
                when (pickerTimeField) {
                    HueTimeField.START -> R.string.hue_schedule_start_title
                    HueTimeField.END -> R.string.hue_schedule_stop_title
                    HueTimeField.MORNING -> R.string.hue_schedule_morning_title
                }
            ),
            initialMinutes = initialMinutes,
            onConfirm = { minutes ->
                when (pickerTimeField) {
                    HueTimeField.START -> viewModel.setScheduleStartMinutes(minutes)
                    HueTimeField.END -> viewModel.setScheduleEndMinutes(minutes)
                    HueTimeField.MORNING -> viewModel.setScheduleMorningMinutes(minutes)
                }
                timePickerField = null
            },
            onDismiss = { timePickerField = null }
        )
    }

    if (showBridgeAddressDialog) {
        HueBridgeAddressDialog(
            currentAddress = settings.bridgeIp,
            onSave = { address ->
                viewModel.updateBridgeAddress(address)
                showBridgeAddressDialog = false
            },
            onDismiss = { showBridgeAddressDialog = false }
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
private fun HueBridgeAddressDialog(
    currentAddress: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var address by remember(currentAddress) { mutableStateOf(currentAddress) }
    var invalid by remember(currentAddress) { mutableStateOf(false) }
    val fieldFocusRequester = remember { FocusRequester() }
    val cancelFocusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        if (address.isBlank()) cancelFocusRequester.requestFocusAfterFrames()
        else fieldFocusRequester.requestFocusAfterFrames()
    }

    NuvioDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.hue_bridge_address_dialog_title),
        subtitle = stringResource(R.string.hue_bridge_address_dialog_subtitle),
        width = 620.dp
    ) {
        SourceField(
            label = stringResource(R.string.hue_pair_manual_label),
            value = address,
            changed = {
                address = it
                invalid = false
            },
            modifier = Modifier.fillMaxWidth(),
            focusRequester = fieldFocusRequester
        )
        if (invalid) {
            Text(
                text = stringResource(R.string.hue_pair_error_invalid_address),
                style = MaterialTheme.typography.bodySmall,
                color = NuvioTheme.colors.Error
            )
        }
        SettingsDialogActionRow {
            SettingsDialogActionButton(
                text = stringResource(R.string.hue_unpair_cancel),
                onClick = onDismiss,
                modifier = Modifier.focusRequester(cancelFocusRequester)
            )
            SettingsDialogActionButton(
                text = stringResource(R.string.action_save),
                onClick = {
                    val normalized = normalizeHueBridgeAddress(address)
                    if (normalized == null) {
                        invalid = true
                    } else {
                        onSave(normalized)
                    }
                },
                primary = true,
                enabled = address.isNotBlank()
            )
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
        HueTrigger.PLAY -> R.string.hue_trigger_play
        HueTrigger.PAUSE -> R.string.hue_trigger_pause
        HueTrigger.CREDITS -> R.string.hue_trigger_credits
        HueTrigger.STOP -> R.string.hue_trigger_stop
    }
)

@Composable
private fun hueTriggerSubtitle(trigger: HueTrigger): String = stringResource(
    when (trigger) {
        HueTrigger.PLAY -> R.string.hue_trigger_play_subtitle
        HueTrigger.PAUSE -> R.string.hue_trigger_pause_subtitle
        HueTrigger.CREDITS -> R.string.hue_trigger_credits_subtitle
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
private fun hueTriggerActionValue(
    config: HueTriggerSettings,
    scenes: List<HueScene>,
    areas: List<HueArea>,
    bridgeStatus: HueBridgeStatus
): String {
    val offLabel = stringResource(R.string.hue_scene_off)
    if (!config.enabled || !config.hasTarget) return offLabel
    if (config.action == HueTriggerAction.TURN_OFF) {
        val areaName = config.targetGroupName ?: stringResource(R.string.hue_action_turn_off_group_fallback)
        val canVerifyArea = areas.isNotEmpty() || bridgeStatus == HueBridgeStatus.CONNECTED
        val isMissing = canVerifyArea && areas.none { it.groupedLightId == config.targetGroupId }
        return if (isMissing) {
            stringResource(R.string.hue_action_turn_off_unavailable, areaName)
        } else {
            stringResource(R.string.hue_action_turn_off_option_title, areaName)
        }
    }
    val canVerifyScene = scenes.isNotEmpty() || bridgeStatus == HueBridgeStatus.CONNECTED
    val isMissing = canVerifyScene && scenes.none { it.id == config.sceneId }
    return when {
        isMissing -> stringResource(
            R.string.hue_scene_unavailable,
            config.sceneName ?: config.sceneId ?: offLabel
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

@Composable
private fun HueSectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = NuvioTheme.colors.TextTertiary,
        modifier = Modifier.padding(
            start = NuvioTheme.spacing.lg,
            top = NuvioTheme.spacing.sm
        )
    )
}

@Composable
private fun hueScheduleModeTitle(mode: HueScheduleMode): String = stringResource(
    when (mode) {
        HueScheduleMode.OFF -> R.string.hue_schedule_mode_always
        HueScheduleMode.FIXED -> R.string.hue_schedule_mode_fixed
        HueScheduleMode.SUNSET -> R.string.hue_schedule_mode_sunset
    }
)

@Composable
private fun hueScheduleModeSubtitle(mode: HueScheduleMode): String = stringResource(
    when (mode) {
        HueScheduleMode.OFF -> R.string.hue_schedule_mode_subtitle_off
        HueScheduleMode.FIXED -> R.string.hue_schedule_mode_subtitle_fixed
        HueScheduleMode.SUNSET -> R.string.hue_schedule_mode_subtitle_sunset
    }
)

@Composable
private fun hueScheduleModeDescription(mode: HueScheduleMode): String = stringResource(
    when (mode) {
        HueScheduleMode.OFF -> R.string.hue_schedule_mode_desc_off
        HueScheduleMode.FIXED -> R.string.hue_schedule_mode_desc_fixed
        HueScheduleMode.SUNSET -> R.string.hue_schedule_mode_desc_sunset
    }
)

@Composable
private fun hueMinDurationValue(minutes: Int): String =
    if (minutes <= 0) {
        stringResource(R.string.hue_media_duration_off)
    } else {
        pluralStringResource(R.plurals.hue_media_minutes, minutes, minutes)
    }

private fun formatHueClock(minutes: Int): String {
    val normalized = Math.floorMod(minutes, HueScheduleSettings.MINUTES_PER_DAY)
    return "${formatHueTwoDigits(normalized / 60)}:${formatHueTwoDigits(normalized % 60)}"
}

private fun formatHueTwoDigits(value: Int): String = value.toString().padStart(2, '0')

private fun formatHueSunsetOffset(minutes: Int): String = when {
    minutes > 0 -> "+$minutes min"
    else -> "$minutes min"
}

@Composable
private fun HueTimePickerDialog(
    title: String,
    initialMinutes: Int,
    onConfirm: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    val normalized = Math.floorMod(initialMinutes, HueScheduleSettings.MINUTES_PER_DAY)
    var hour by remember(normalized) { mutableStateOf(normalized / 60) }
    var minute by remember(normalized) { mutableStateOf(normalized % 60) }
    val hourFocusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        hourFocusRequester.requestFocusAfterFrames()
    }

    NuvioDialog(
        onDismiss = onDismiss,
        title = title,
        subtitle = stringResource(R.string.hue_time_dialog_subtitle),
        width = 620.dp
    ) {
        Text(
            text = formatHueClock(hour * 60 + minute),
            style = MaterialTheme.typography.headlineSmall,
            color = NuvioTheme.colors.Primary,
            modifier = Modifier.align(androidx.compose.ui.Alignment.Start)
        )
        SliderSettingsItem(
            title = stringResource(R.string.hue_time_hour),
            value = hour,
            valueText = formatHueTwoDigits(hour),
            minValue = 0,
            maxValue = 23,
            step = 1,
            onValueChange = { hour = it },
            modifier = Modifier.focusRequester(hourFocusRequester),
            showStepper = true
        )
        SliderSettingsItem(
            title = stringResource(R.string.hue_time_minute),
            value = minute,
            valueText = formatHueTwoDigits(minute),
            minValue = 0,
            maxValue = 59,
            step = 1,
            onValueChange = { minute = it },
            showStepper = true
        )
        SettingsDialogActionRow {
            SettingsDialogActionButton(
                text = stringResource(R.string.action_cancel),
                onClick = onDismiss
            )
            SettingsDialogActionButton(
                text = stringResource(R.string.action_save),
                onClick = { onConfirm(hour * 60 + minute) },
                primary = true
            )
        }
    }
}
