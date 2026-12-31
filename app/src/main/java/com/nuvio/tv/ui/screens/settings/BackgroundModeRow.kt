package com.nuvio.tv.ui.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.BackgroundMode

@Composable
internal fun BackgroundModeRow(
    mode: BackgroundMode,
    onModeSelected: (BackgroundMode) -> Unit
) {
    var showDialog by rememberSaveable { mutableStateOf(false) }
    val options = listOf(
        SettingsPickerOption(
            BackgroundMode.NORMAL,
            stringResource(R.string.layout_background_mode_normal),
            stringResource(R.string.layout_background_mode_normal_desc)
        ),
        SettingsPickerOption(
            BackgroundMode.CINEMATIC,
            stringResource(R.string.layout_background_mode_cinematic),
            stringResource(R.string.layout_background_mode_cinematic_desc)
        ),
        SettingsPickerOption(
            BackgroundMode.DOMINANT_COLOR,
            stringResource(R.string.layout_background_mode_dominant_color),
            stringResource(R.string.layout_background_mode_dominant_color_desc)
        )
    )

    SettingsActionRow(
        title = stringResource(R.string.layout_background_mode),
        subtitle = stringResource(R.string.layout_background_mode_sub),
        value = options.first { it.value == mode }.title,
        onClick = { showDialog = true }
    )

    if (showDialog) {
        SettingsSingleChoiceDialog(
            title = stringResource(R.string.layout_background_mode),
            subtitle = stringResource(R.string.layout_background_mode_sub),
            options = options,
            selectedValue = mode,
            onOptionSelected = { selected ->
                onModeSelected(selected)
                showDialog = false
            },
            onDismiss = { showDialog = false },
            width = 460.dp,
            maxHeight = 380.dp
        )
    }
}
