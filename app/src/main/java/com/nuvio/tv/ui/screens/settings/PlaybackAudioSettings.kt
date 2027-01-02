@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.data.local.AVAILABLE_SUBTITLE_LANGUAGES
import com.nuvio.tv.data.local.AudioLanguageOption
import com.nuvio.tv.data.local.AudioOutputChannels
import com.nuvio.tv.data.local.DeniedCodecHandling
import com.nuvio.tv.data.local.DownmixLfeLevel
import com.nuvio.tv.data.local.NightMode
import com.nuvio.tv.data.local.PlayerPreference
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.data.local.SurroundChannelTarget
import com.nuvio.tv.data.local.SurroundFormatMode
import com.nuvio.tv.data.local.displayName
import com.nuvio.tv.ui.screens.player.Eac3TranscodingSupport
import com.nuvio.tv.ui.screens.player.PlayerTunnelAvSyncPolicy
import com.nuvio.tv.ui.theme.NuvioTheme

internal fun rememberedTunnelStallClasses(settings: PlayerSettings): Set<String> =
    settings.tunnelDeadAudioClasses + PlayerTunnelAvSyncPolicy.deadAudioClasses

internal fun tunnelStallSubtitle(
    classes: Set<String>,
    remembered: (String) -> String,
    nothingRemembered: String
): String {
    val labels = PlayerTunnelAvSyncPolicy.memoLabels(classes)
    return if (labels.isEmpty()) nothingRemembered else remembered(labels.joinToString(", "))
}

@Composable
internal fun PlaybackAudioSection(
    settings: PlayerSettings,
    onUpdate: PlaybackSettingsUpdate,
    onOpenDialog: (PlaybackDialog) -> Unit
) {
    val enabled = settings.playerPreference != PlayerPreference.EXTERNAL
    val isExoEngine = settings.usesExoPlayerEngine

    val selectedPassthroughOutput = when {
        settings.forceOpticalPassthrough && settings.decoderPriority != 0 -> PassthroughOutputMode.OPTICAL_AC3
        settings.forceAudioPassthrough && settings.decoderPriority != 2 -> PassthroughOutputMode.FORCE_PASSTHROUGH
        settings.useSystemPassthrough -> PassthroughOutputMode.ANDROID_SYSTEM
        else -> PassthroughOutputMode.NUVIO_IEC_MAT
    }

    SettingsSectionLabel(text = stringResource(R.string.audio_section_language))
    SettingsActionRow(
        title = stringResource(R.string.audio_preferred_lang),
        subtitle = null,
        value = audioLanguageLabel(settings.preferredAudioLanguage),
        enabled = enabled,
        onClick = { onOpenDialog(PlaybackDialog.AUDIO_LANGUAGE) }
    )
    SettingsActionRow(
        title = stringResource(R.string.sub_secondary_lang),
        subtitle = null,
        value = secondaryAudioLanguageLabel(settings.secondaryPreferredAudioLanguage),
        enabled = enabled,
        onClick = { onOpenDialog(PlaybackDialog.SECONDARY_AUDIO_LANGUAGE) }
    )
    if (isExoEngine) {
        SettingsSectionLabel(text = stringResource(R.string.audio_surround_header))
        SettingsNote(text = stringResource(R.string.audio_advanced_warning), tone = SettingsNoteTone.Warning)

        SurroundPassthroughOutputRow(
            selectedMode = selectedPassthroughOutput,
            enabled = enabled,
            forcePassthroughEnabled = enabled && settings.decoderPriority != 2,
            opticalEnabled = enabled && settings.decoderPriority != 0,
            onSelect = { mode ->
                when (mode) {
                    PassthroughOutputMode.NUVIO_IEC_MAT -> onUpdate { setNuvioIecPassthrough() }
                    PassthroughOutputMode.OPTICAL_AC3 -> onUpdate { setForceOpticalPassthrough(true) }
                    PassthroughOutputMode.ANDROID_SYSTEM -> onUpdate { setUseSystemPassthrough(true) }
                    PassthroughOutputMode.FORCE_PASSTHROUGH -> onUpdate { setForceAudioPassthrough(true) }
                }
            }
        )

        SettingsActionRow(
            title = stringResource(R.string.audio_surround_format_mode),
            subtitle = null,
            value = surroundFormatModeLabel(settings.surroundFormatMode),
            enabled = enabled,
            onClick = { onOpenDialog(PlaybackDialog.SURROUND_FORMAT_MODE) }
        )

        if (settings.surroundFormatMode == SurroundFormatMode.MANUAL) {
            val switchesEnabled = enabled && settings.decoderPriority != 0
            val deviceOnly = settings.decoderPriority == 0
            SurroundPassthroughFormatsRow(
                settings = settings,
                enabled = switchesEnabled,
                deviceOnly = deviceOnly,
                onUpdate = onUpdate
            )
            SurroundBlockedOutputRow(
                selectedHandling = settings.deniedCodecHandling.availableOutput(),
                enabled = switchesEnabled,
                onSelect = { handling -> onUpdate { setDeniedCodecHandling(handling) } }
            )
        }

        SettingsSectionLabel(text = stringResource(R.string.audio_section_decoding))

        SettingsActionRow(
            title = stringResource(R.string.audio_decoder_priority),
            subtitle = null,
            value = decoderPriorityLabel(settings.decoderPriority),
            enabled = enabled,
            onClick = { onOpenDialog(PlaybackDialog.DECODER_PRIORITY) }
        )
        SurroundChannelTargetRow(
            selectedTarget = settings.surroundChannelTarget,
            enabled = enabled && settings.decoderPriority != 0,
            onSelect = { target -> onUpdate { setSurroundChannelTarget(target) } }
        )

        SettingsToggleRow(
            title = stringResource(R.string.audio_enable_downmix_title),
            subtitle = stringResource(R.string.audio_enable_downmix_subtitle),
            checked = settings.effectiveDownmixEnabled,
            onToggle = { onUpdate { setDownmixEnabled(!settings.effectiveDownmixEnabled) } },
            enabled = enabled && settings.isPreferAppDecoder
        )
        if (settings.effectiveDownmixEnabled) {
            SettingsActionRow(
                title = stringResource(R.string.audio_number_of_channels),
                subtitle = null,
                value = settings.audioOutputChannels.displayLabel,
                enabled = enabled,
                onClick = { onOpenDialog(PlaybackDialog.AUDIO_OUTPUT_CHANNELS) }
            )
            SettingsToggleRow(
                title = stringResource(R.string.audio_maintain_original_audio_on_downmix_title),
                subtitle = stringResource(R.string.audio_maintain_original_audio_on_downmix_subtitle),
                checked = settings.maintainOriginalAudioOnDownmix,
                onToggle = { onUpdate { setMaintainOriginalAudioOnDownmix(!settings.maintainOriginalAudioOnDownmix) } },
                enabled = enabled
            )
        }
        SettingsActionRow(
            title = stringResource(R.string.audio_downmix_lfe_level),
            subtitle = stringResource(R.string.audio_downmix_lfe_level_sub),
            value = downmixLfeLevelLabel(settings.downmixLfeLevel),
            enabled = enabled && !settings.audioOutputChannels.hasLfe,
            onClick = { onOpenDialog(PlaybackDialog.DOWNMIX_LFE_LEVEL) }
        )
    }

    SettingsSectionLabel(text = stringResource(R.string.audio_section_sound))
    if (isExoEngine) {
        val tunneled = settings.effectiveTunnelingEnabled
        SettingsToggleRow(
            title = stringResource(R.string.audio_skip_silence),
            subtitle = stringResource(R.string.audio_skip_silence_sub),
            checked = settings.effectiveSkipSilence,
            onToggle = { onUpdate { setSkipSilence(!settings.effectiveSkipSilence) } },
            enabled = enabled && settings.isPreferAppDecoder
        )
        SettingsActionRow(
            title = stringResource(R.string.audio_night_mode),
            subtitle = if (tunneled) {
                stringResource(R.string.audio_unavailable_tunneled)
            } else {
                stringResource(R.string.audio_night_mode_sub)
            },
            value = nightModeLabel(settings.effectiveNightMode),
            enabled = enabled && !tunneled,
            onClick = { onOpenDialog(PlaybackDialog.NIGHT_MODE) }
        )
    }
    val audioDelayDisabledByTunneling = isExoEngine && settings.effectiveTunnelingEnabled
    SettingsToggleRow(
        title = stringResource(R.string.audio_remember_delay_per_device),
        subtitle = stringResource(R.string.audio_remember_delay_per_device_sub),
        checked = settings.rememberAudioDelayPerDevice && !audioDelayDisabledByTunneling,
        onToggle = { onUpdate { setRememberAudioDelayPerDevice(!settings.rememberAudioDelayPerDevice) } },
        enabled = enabled && !audioDelayDisabledByTunneling
    )

    if (isExoEngine) {
        SettingsSectionLabel(text = stringResource(R.string.audio_section_tunneling))
        SettingsNote(text = stringResource(R.string.audio_tunneling_note))

        SettingsToggleRow(
            title = stringResource(R.string.audio_tunneled),
            subtitle = stringResource(R.string.audio_tunneled_sub),
            checked = settings.effectiveTunnelingEnabled,
            onToggle = { onUpdate { setTunnelingEnabled(!settings.effectiveTunnelingEnabled) } },
            enabled = enabled && settings.isTunnelingCompatible
        )
        if (settings.effectiveTunnelingEnabled) {
            SettingsToggleRow(
                title = stringResource(R.string.audio_tunnel_lossless_title),
                subtitle = stringResource(R.string.audio_tunnel_lossless_sub),
                checked = settings.tunnelLosslessAudio,
                onToggle = { onUpdate { setTunnelLosslessAudio(!settings.tunnelLosslessAudio) } },
                enabled = enabled
            )
        }

        SettingsSectionLabel(text = stringResource(R.string.audio_section_troubleshooting))

        SettingsActionRow(
            title = stringResource(R.string.audio_surround_reset_iec_probe),
            subtitle = stringResource(R.string.audio_surround_reset_iec_probe_sub),
            value = null,
            enabled = enabled && selectedPassthroughOutput == PassthroughOutputMode.NUVIO_IEC_MAT,
            onClick = { onUpdate { resetIecPassthroughProbe() } }
        )

        var stallMemoCleared by remember { mutableStateOf(false) }
        val stallClasses = if (stallMemoCleared) {
            settings.tunnelDeadAudioClasses
        } else {
            rememberedTunnelStallClasses(settings)
        }
        val context = LocalContext.current
        val tunnelStallsForgotten = stringResource(R.string.audio_forget_tunnel_stalls_done)
        SettingsActionRow(
            title = stringResource(R.string.audio_forget_tunnel_stalls_title),
            subtitle = tunnelStallSubtitle(
                stallClasses,
                remembered = { formats -> context.getString(R.string.audio_forget_tunnel_stalls_sub, formats) },
                nothingRemembered = stringResource(R.string.audio_forget_tunnel_stalls_none)
            ),
            value = null,
            enabled = enabled && stallClasses.isNotEmpty(),
            onClick = {
                stallMemoCleared = true
                onUpdate {
                    forgetTunnelStalls()
                    android.widget.Toast.makeText(
                        context,
                        tunnelStallsForgotten,
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            }
        )
    }
}

@Composable
internal fun audioLanguageLabel(code: String): String = when (code) {
    AudioLanguageOption.DEFAULT -> stringResource(R.string.audio_lang_default)
    AudioLanguageOption.DEVICE -> stringResource(R.string.audio_lang_device)
    AudioLanguageOption.ORIGINAL -> stringResource(R.string.audio_lang_original)
    else -> AVAILABLE_SUBTITLE_LANGUAGES.find { it.code == code }?.displayName ?: code
}

@Composable
private fun secondaryAudioLanguageLabel(code: String?): String = when {
    code == null -> stringResource(R.string.sub_not_set)
    code.equals(AudioLanguageOption.ORIGINAL, ignoreCase = true) -> stringResource(R.string.audio_lang_original)
    else -> AVAILABLE_SUBTITLE_LANGUAGES.find { it.code == code }?.displayName ?: code
}

@Composable
internal fun decoderPriorityLabel(priority: Int): String = when (priority) {
    0 -> stringResource(R.string.audio_decoder_device_only)
    2 -> stringResource(R.string.audio_decoder_prefer_app)
    else -> stringResource(R.string.audio_decoder_prefer_device)
}

@Composable
private fun surroundFormatModeLabel(mode: SurroundFormatMode): String = when (mode) {
    SurroundFormatMode.AUTO -> stringResource(R.string.audio_surround_mode_auto)
    SurroundFormatMode.MANUAL -> stringResource(R.string.audio_surround_mode_manual)
}

@Composable
private fun surroundChannelTargetLabel(target: SurroundChannelTarget): String = when (target) {
    SurroundChannelTarget.AUTO -> stringResource(R.string.audio_surround_channel_auto)
    SurroundChannelTarget.CH_2_0 -> stringResource(R.string.audio_surround_channel_2_0)
    SurroundChannelTarget.CH_5_1 -> stringResource(R.string.audio_surround_channel_5_1)
    SurroundChannelTarget.CH_7_1 -> stringResource(R.string.audio_surround_channel_7_1)
}

@Composable
private fun downmixLfeLevelLabel(level: DownmixLfeLevel): String = when (level) {
    DownmixLfeLevel.OFF -> stringResource(R.string.audio_downmix_lfe_level_off)
    DownmixLfeLevel.HALF -> stringResource(R.string.audio_downmix_lfe_level_half)
    DownmixLfeLevel.FULL -> stringResource(R.string.audio_downmix_lfe_level_full)
}

@Composable
private fun nightModeLabel(mode: NightMode): String = when (mode) {
    NightMode.OFF -> stringResource(R.string.audio_night_mode_off)
    NightMode.LIGHT -> stringResource(R.string.audio_night_mode_light)
    NightMode.MEDIUM -> stringResource(R.string.audio_night_mode_medium)
    NightMode.STRONG -> stringResource(R.string.audio_night_mode_strong)
}

@Composable
internal fun AudioSettingsDialogs(
    dialog: PlaybackDialog?,
    settings: PlayerSettings,
    onUpdate: PlaybackSettingsUpdate,
    onDismiss: () -> Unit
) {
    when (dialog) {
        PlaybackDialog.AUDIO_LANGUAGE -> AudioLanguageSelectionDialog(
            selectedLanguage = settings.preferredAudioLanguage,
            onLanguageSelected = { language ->
                onUpdate { setPreferredAudioLanguage(language) }
                onDismiss()
            },
            onDismiss = onDismiss
        )
        PlaybackDialog.SECONDARY_AUDIO_LANGUAGE -> LanguageSelectionDialog(
            title = stringResource(R.string.sub_secondary_lang),
            selectedLanguage = settings.secondaryPreferredAudioLanguage,
            showNoneOption = true,
            extraOptions = listOf(
                AudioLanguageOption.ORIGINAL to stringResource(R.string.audio_lang_original)
            ),
            onLanguageSelected = { language ->
                onUpdate { setSecondaryPreferredAudioLanguage(language) }
                onDismiss()
            },
            onDismiss = onDismiss
        )
        PlaybackDialog.AUDIO_OUTPUT_CHANNELS -> AudioOutputChannelsDialog(
            selectedChannels = settings.audioOutputChannels,
            onChannelsSelected = { channels ->
                onUpdate { setAudioOutputChannels(channels) }
                onDismiss()
            },
            onDismiss = onDismiss
        )
        PlaybackDialog.DOWNMIX_LFE_LEVEL -> SettingsSingleChoiceDialog(
            title = stringResource(R.string.audio_downmix_lfe_level),
            subtitle = stringResource(R.string.audio_downmix_lfe_level_desc),
            options = DownmixLfeLevel.entries.map { SettingsPickerOption(it, downmixLfeLevelLabel(it)) },
            selectedValue = settings.downmixLfeLevel,
            onOptionSelected = { level ->
                onUpdate { setDownmixLfeLevel(level) }
                onDismiss()
            },
            onDismiss = onDismiss,
            width = 420.dp,
            maxHeight = 320.dp
        )
        PlaybackDialog.NIGHT_MODE -> NightModeDialog(
            selectedMode = settings.nightMode,
            onModeSelected = { mode ->
                onUpdate { setNightMode(mode) }
                onDismiss()
            },
            onDismiss = onDismiss
        )
        PlaybackDialog.DECODER_PRIORITY -> DecoderPriorityDialog(
            selectedPriority = settings.decoderPriority,
            onPrioritySelected = { priority ->
                onUpdate { setDecoderPriority(priority) }
                onDismiss()
            },
            onDismiss = onDismiss
        )
        PlaybackDialog.SURROUND_FORMAT_MODE -> SurroundFormatModeDialog(
            selectedMode = settings.surroundFormatMode,
            onModeSelected = { mode ->
                onUpdate { setSurroundFormatMode(mode) }
                onDismiss()
            },
            onDismiss = onDismiss
        )
        else -> Unit
    }
}

@Composable
private fun AudioOutputChannelsDialog(
    selectedChannels: AudioOutputChannels,
    onChannelsSelected: (AudioOutputChannels) -> Unit,
    onDismiss: () -> Unit
) {
    SettingsSingleChoiceDialog(
        title = stringResource(R.string.audio_number_of_channels),
        subtitle = stringResource(R.string.audio_number_of_channels_desc),
        options = AudioOutputChannels.entries.map { SettingsPickerOption(it, it.displayLabel) },
        selectedValue = selectedChannels,
        onOptionSelected = onChannelsSelected,
        onDismiss = onDismiss,
        width = 420.dp,
        maxHeight = 420.dp
    )
}

@Composable
private fun NightModeDialog(
    selectedMode: NightMode,
    onModeSelected: (NightMode) -> Unit,
    onDismiss: () -> Unit
) {
    val options = listOf(
        SettingsPickerOption(NightMode.OFF, stringResource(R.string.audio_night_mode_off)),
        SettingsPickerOption(
            NightMode.LIGHT,
            stringResource(R.string.audio_night_mode_light),
            stringResource(R.string.audio_night_mode_light_desc)
        ),
        SettingsPickerOption(
            NightMode.MEDIUM,
            stringResource(R.string.audio_night_mode_medium),
            stringResource(R.string.audio_night_mode_medium_desc)
        ),
        SettingsPickerOption(
            NightMode.STRONG,
            stringResource(R.string.audio_night_mode_strong),
            stringResource(R.string.audio_night_mode_strong_desc)
        )
    )

    SettingsSingleChoiceDialog(
        title = stringResource(R.string.audio_night_mode),
        subtitle = stringResource(R.string.audio_night_mode_desc),
        options = options,
        selectedValue = selectedMode,
        onOptionSelected = onModeSelected,
        onDismiss = onDismiss,
        width = 420.dp,
        maxHeight = 320.dp
    )
}

@Composable
private fun AudioLanguageSelectionDialog(
    selectedLanguage: String,
    onLanguageSelected: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val specialOptions = listOf(
        AudioLanguageOption.DEFAULT to stringResource(R.string.audio_lang_default),
        AudioLanguageOption.DEVICE to stringResource(R.string.audio_lang_device),
        AudioLanguageOption.ORIGINAL to stringResource(R.string.audio_lang_original)
    )
    val originalHint = stringResource(R.string.audio_lang_original_hint)
    val allOptions = specialOptions.map { (code, name) ->
        SettingsPickerOption(
            value = code,
            title = name,
            description = if (code == AudioLanguageOption.ORIGINAL) originalHint else null
        )
    } + AVAILABLE_SUBTITLE_LANGUAGES.sortedBy { it.displayName.lowercase() }.map {
        SettingsPickerOption(
            value = it.code,
            title = it.displayName,
            trailing = it.code.uppercase()
        )
    }

    SettingsSingleChoiceDialog(
        title = stringResource(R.string.audio_preferred_lang),
        options = allOptions,
        selectedValue = selectedLanguage,
        onOptionSelected = onLanguageSelected,
        onDismiss = onDismiss,
        width = 400.dp,
        maxHeight = 320.dp
    )
}

@Composable
internal fun DecoderPriorityDialog(
    selectedPriority: Int,
    onPrioritySelected: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    val options = listOf(
        SettingsPickerOption(0, stringResource(R.string.audio_decoder_device_only), stringResource(R.string.audio_decoder_device_only_desc)),
        SettingsPickerOption(1, stringResource(R.string.audio_decoder_prefer_device), stringResource(R.string.audio_decoder_prefer_device_desc)),
        SettingsPickerOption(2, stringResource(R.string.audio_decoder_prefer_app), stringResource(R.string.audio_decoder_prefer_app_desc))
    )

    SettingsSingleChoiceDialog(
        title = stringResource(R.string.audio_decoder_priority),
        subtitle = stringResource(R.string.audio_decoder_controls),
        options = options,
        selectedValue = selectedPriority,
        onOptionSelected = onPrioritySelected,
        onDismiss = onDismiss,
        width = 420.dp,
        maxHeight = 320.dp
    )
}

@Composable
private fun SurroundFormatModeDialog(
    selectedMode: SurroundFormatMode,
    onModeSelected: (SurroundFormatMode) -> Unit,
    onDismiss: () -> Unit
) {
    val options = listOf(
        SettingsPickerOption(
            SurroundFormatMode.AUTO,
            stringResource(R.string.audio_surround_mode_auto),
            stringResource(R.string.audio_surround_mode_auto_desc)
        ),
        SettingsPickerOption(
            SurroundFormatMode.MANUAL,
            stringResource(R.string.audio_surround_mode_manual),
            stringResource(R.string.audio_surround_mode_manual_desc)
        )
    )

    SettingsSingleChoiceDialog(
        title = stringResource(R.string.audio_surround_format_mode),
        subtitle = stringResource(R.string.audio_surround_format_dialog_subtitle),
        options = options,
        selectedValue = selectedMode,
        onOptionSelected = onModeSelected,
        onDismiss = onDismiss,
        width = 460.dp,
        maxHeight = 320.dp
    )
}

private data class SurroundCodecCardItem(
    val key: String,
    val title: String,
    val tag: String,
    val active: Boolean,
    val activeStatusRes: Int = R.string.audio_surround_status_passthrough,
    val onToggle: () -> Unit
)

@Composable
private fun SurroundOptionBlockHeader(
    title: String,
    subtitle: String?,
    enabled: Boolean
) {
    val contentAlpha = if (enabled) 1f else 0.4f
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = SettingsRowContentInset,
                end = SettingsRowContentInset,
                top = NuvioTheme.spacing.sm,
                bottom = NuvioTheme.spacing.xxs
            ),
        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xxs)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color = NuvioTheme.colors.TextPrimary.copy(alpha = contentAlpha),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = NuvioTheme.colors.TextSecondary.copy(alpha = contentAlpha),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SurroundPassthroughFormatsRow(
    settings: PlayerSettings,
    enabled: Boolean,
    deviceOnly: Boolean,
    onUpdate: PlaybackSettingsUpdate
) {
    val items = listOf(
        SurroundCodecCardItem(
            key = "ac3",
            title = stringResource(R.string.audio_surround_codec_ac3_short),
            tag = stringResource(R.string.audio_surround_codec_ac3_tag),
            active = settings.allowAc3Passthrough || deviceOnly,
            onToggle = { onUpdate { setAllowAc3Passthrough(!settings.allowAc3Passthrough) } }
        ),
        SurroundCodecCardItem(
            key = "eac3",
            title = stringResource(R.string.audio_surround_codec_eac3_short),
            tag = stringResource(R.string.audio_surround_codec_eac3_tag),
            active = settings.allowEac3Passthrough || deviceOnly,
            onToggle = { onUpdate { setAllowEac3Passthrough(!settings.allowEac3Passthrough) } }
        ),
        SurroundCodecCardItem(
            key = "truehd",
            title = stringResource(R.string.audio_surround_codec_truehd_short),
            tag = stringResource(R.string.audio_surround_codec_truehd_tag),
            active = settings.allowTruehdPassthrough || deviceOnly,
            onToggle = { onUpdate { setAllowTruehdPassthrough(!settings.allowTruehdPassthrough) } }
        ),
        SurroundCodecCardItem(
            key = "dts",
            title = stringResource(R.string.audio_surround_codec_dts_short),
            tag = stringResource(R.string.audio_surround_codec_dts_tag),
            active = settings.allowDtsPassthrough || deviceOnly,
            onToggle = { onUpdate { setAllowDtsPassthrough(!settings.allowDtsPassthrough) } }
        ),
        SurroundCodecCardItem(
            key = "dtshd",
            title = stringResource(R.string.audio_surround_codec_dtshd_short),
            tag = stringResource(R.string.audio_surround_codec_dtshd_tag),
            active = settings.allowDtshdPassthrough || deviceOnly,
            onToggle = { onUpdate { setAllowDtshdPassthrough(!settings.allowDtshdPassthrough) } }
        ),
        SurroundCodecCardItem(
            key = "aac_mc",
            title = stringResource(R.string.audio_surround_codec_aac_short),
            tag = stringResource(R.string.audio_surround_codec_aac_tag),
            active = settings.allowAacMultichannel || deviceOnly,
            activeStatusRes = R.string.audio_surround_status_pcm,
            onToggle = { onUpdate { setAllowAacMultichannel(!settings.allowAacMultichannel) } }
        ),
        SurroundCodecCardItem(
            key = "flac_mc",
            title = stringResource(R.string.audio_surround_codec_flac_short),
            tag = stringResource(R.string.audio_surround_codec_flac_tag),
            active = settings.allowFlacMultichannel || deviceOnly,
            activeStatusRes = R.string.audio_surround_status_pcm,
            onToggle = { onUpdate { setAllowFlacMultichannel(!settings.allowFlacMultichannel) } }
        ),
        SurroundCodecCardItem(
            key = "opus_mc",
            title = stringResource(R.string.audio_surround_codec_opus_short),
            tag = stringResource(R.string.audio_surround_codec_opus_tag),
            active = settings.allowOpusMultichannel || deviceOnly,
            activeStatusRes = R.string.audio_surround_status_pcm,
            onToggle = { onUpdate { setAllowOpusMultichannel(!settings.allowOpusMultichannel) } }
        )
    )
    val rowState = rememberLazyListState()
    val itemFocusRequesters = remember(items.size) { List(items.size) { FocusRequester() } }
    var lastFocusedIndex by remember { mutableIntStateOf(0) }
    val restoreFocusRequester = itemFocusRequesters[lastFocusedIndex.coerceIn(0, items.lastIndex)]

    Column(modifier = Modifier.fillMaxWidth()) {
        SurroundOptionBlockHeader(
            title = stringResource(R.string.audio_surround_passthrough_formats),
            subtitle = stringResource(R.string.audio_surround_passthrough_formats_sub),
            enabled = enabled
        )
        Box(modifier = Modifier.fillMaxWidth()) {
            LazyRow(
                state = rowState,
                modifier = Modifier
                    .fillMaxWidth()
                    .settingsOptionRow(restoreFocusRequester),
                contentPadding = PaddingValues(
                    horizontal = SettingsRowContentInset,
                    vertical = NuvioTheme.spacing.xs
                ),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                itemsIndexed(items = items, key = { _, item -> item.key }) { index, item ->
                    SurroundCodecCard(
                        item = item,
                        enabled = enabled,
                        onFocused = { lastFocusedIndex = index },
                        modifier = Modifier.focusRequester(itemFocusRequesters[index])
                    )
                }
            }
            SettingsHorizontalScrollIndicators(state = rowState)
        }
    }
}

@Composable
private fun SurroundCodecCard(
    item: SurroundCodecCardItem,
    enabled: Boolean,
    onFocused: () -> Unit,
    modifier: Modifier = Modifier
) {
    var isFocused by remember { mutableStateOf(false) }
    val contentAlpha = if (enabled) 1f else 0.4f
    val cardShape = RoundedCornerShape(18.dp)

    Card(
        onClick = { if (enabled) item.onToggle() },
        modifier = modifier
            .width(138.dp)
            .focusProperties { canFocus = enabled }
            .onFocusChanged { state ->
                val nowFocused = state.isFocused
                if (isFocused != nowFocused) {
                    isFocused = nowFocused
                    if (nowFocused) onFocused()
                }
            }
            .semantics {
                if (!enabled) disabled()
                role = Role.Switch
                toggleableState = if (item.active) ToggleableState.On else ToggleableState.Off
            },
        colors = CardDefaults.colors(
            containerColor = NuvioTheme.colors.Background,
            focusedContainerColor = NuvioTheme.colors.FocusBackground
        ),
        border = CardDefaults.border(
            border = if (item.active) Border(
                border = NuvioTheme.focusRing.border(
                    width = NuvioTheme.spacing.hairline,
                    alpha = 0.75f * contentAlpha
                ),
                shape = cardShape
            ) else Border.None,
            focusedBorder = Border(
                border = NuvioTheme.focusRing.border(
                    width = NuvioTheme.spacing.xxs,
                    alpha = contentAlpha
                ),
                shape = cardShape
            )
        ),
        shape = CardDefaults.shape(cardShape),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = NuvioTheme.spacing.md, vertical = NuvioTheme.spacing.md)
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.labelLarge,
                color = (if (isFocused || item.active) NuvioTheme.colors.TextPrimary else NuvioTheme.colors.TextSecondary)
                    .copy(alpha = contentAlpha),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(NuvioTheme.spacing.xxs))

            Text(
                text = item.tag,
                style = MaterialTheme.typography.bodySmall,
                color = NuvioTheme.colors.TextTertiary.copy(alpha = contentAlpha),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(NuvioTheme.spacing.sm))

            Text(
                text = stringResource(
                    if (item.active) item.activeStatusRes
                    else R.string.audio_surround_status_blocked
                ),
                style = NuvioTheme.textStyles.badge,
                fontWeight = FontWeight.Bold,
                color = (if (item.active) NuvioTheme.colors.Secondary else NuvioTheme.colors.Error)
                    .copy(alpha = contentAlpha),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SurroundBlockedOutputRow(
    selectedHandling: DeniedCodecHandling,
    enabled: Boolean,
    onSelect: (DeniedCodecHandling) -> Unit
) {
    val options = remember(Eac3TranscodingSupport.available) {
        DeniedCodecHandling.entries.filter {
            it != DeniedCodecHandling.TRANSCODE_EAC3 || Eac3TranscodingSupport.available
        }
    }
    val firstFocusRequester = remember { FocusRequester() }

    Column(modifier = Modifier.fillMaxWidth()) {
        SurroundOptionBlockHeader(
            title = stringResource(R.string.audio_transcoding_handling),
            subtitle = stringResource(R.string.audio_transcoding_handling_dialog_sub),
            enabled = enabled
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .padding(horizontal = SettingsRowContentInset, vertical = NuvioTheme.spacing.xs)
                .settingsOptionRow(firstFocusRequester),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            options.forEachIndexed { index, handling ->
                val (title, subtitle) = when (handling) {
                    DeniedCodecHandling.DECODE_PCM -> stringResource(R.string.audio_transcoding_pcm_title) to
                        stringResource(R.string.audio_transcoding_pcm_desc)
                    DeniedCodecHandling.TRANSCODE_AC3 -> stringResource(R.string.audio_transcoding_ac3_title) to
                        stringResource(R.string.audio_transcoding_ac3_desc)
                    DeniedCodecHandling.TRANSCODE_EAC3 -> stringResource(R.string.audio_transcoding_eac3_title) to
                        stringResource(R.string.audio_transcoding_eac3_desc)
                }
                SurroundChoiceCard(
                    title = title,
                    subtitle = subtitle,
                    isSelected = handling == selectedHandling,
                    enabled = enabled,
                    onClick = { onSelect(handling) },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .then(if (index == 0) Modifier.focusRequester(firstFocusRequester) else Modifier)
                )
            }
        }
    }
}

@Composable
private fun SurroundChannelTargetRow(
    selectedTarget: SurroundChannelTarget,
    enabled: Boolean,
    onSelect: (SurroundChannelTarget) -> Unit
) {
    val firstFocusRequester = remember { FocusRequester() }

    Column(modifier = Modifier.fillMaxWidth()) {
        SurroundOptionBlockHeader(
            title = stringResource(R.string.audio_surround_channel_target),
            subtitle = stringResource(R.string.audio_surround_channel_target_dialog_subtitle),
            enabled = enabled
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .padding(horizontal = SettingsRowContentInset, vertical = NuvioTheme.spacing.xs)
                .settingsOptionRow(firstFocusRequester),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            SurroundChannelTarget.entries.forEachIndexed { index, target ->
                SurroundChoiceCard(
                    title = surroundChannelTargetLabel(target),
                    subtitle = null,
                    isSelected = target == selectedTarget,
                    enabled = enabled,
                    onClick = { onSelect(target) },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .then(if (index == 0) Modifier.focusRequester(firstFocusRequester) else Modifier)
                )
            }
        }
    }
}

private enum class PassthroughOutputMode {
    NUVIO_IEC_MAT,
    OPTICAL_AC3,
    ANDROID_SYSTEM,
    FORCE_PASSTHROUGH
}

@Composable
private fun SurroundPassthroughOutputRow(
    selectedMode: PassthroughOutputMode,
    enabled: Boolean,
    forcePassthroughEnabled: Boolean,
    opticalEnabled: Boolean,
    onSelect: (PassthroughOutputMode) -> Unit
) {
    val modes = PassthroughOutputMode.entries
    val rowState = rememberLazyListState()
    val itemFocusRequesters = remember(modes.size) { List(modes.size) { FocusRequester() } }
    var lastFocusedIndex by remember { mutableIntStateOf(modes.indexOf(selectedMode).coerceAtLeast(0)) }
    val restoreFocusRequester = itemFocusRequesters[lastFocusedIndex.coerceIn(0, modes.lastIndex)]

    Column(modifier = Modifier.fillMaxWidth()) {
        SurroundOptionBlockHeader(
            title = stringResource(R.string.audio_passthrough_output_title),
            subtitle = stringResource(R.string.audio_passthrough_output_sub),
            enabled = enabled
        )
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val cardWidth = ((maxWidth - SettingsRowContentInset * 2 - 20.dp) / 3f).coerceAtLeast(160.dp)
            LazyRow(
                state = rowState,
                modifier = Modifier
                    .fillMaxWidth()
                    .settingsOptionRow(restoreFocusRequester),
                contentPadding = PaddingValues(
                    horizontal = SettingsRowContentInset,
                    vertical = NuvioTheme.spacing.xs
                ),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                itemsIndexed(items = modes, key = { _, mode -> mode.name }) { index, mode ->
                    val (title, subtitle, cardEnabled) = when (mode) {
                        PassthroughOutputMode.NUVIO_IEC_MAT -> Triple(
                            stringResource(R.string.audio_passthrough_output_nuvio_title),
                            stringResource(R.string.audio_passthrough_output_nuvio_desc),
                            enabled
                        )
                        PassthroughOutputMode.OPTICAL_AC3 -> Triple(
                            stringResource(R.string.audio_passthrough_output_optical_title),
                            stringResource(R.string.audio_passthrough_output_optical_desc),
                            opticalEnabled
                        )
                        PassthroughOutputMode.ANDROID_SYSTEM -> Triple(
                            stringResource(R.string.audio_passthrough_output_android_title),
                            stringResource(R.string.audio_passthrough_output_android_desc),
                            enabled
                        )
                        PassthroughOutputMode.FORCE_PASSTHROUGH -> Triple(
                            stringResource(R.string.audio_passthrough_output_force_title),
                            stringResource(R.string.audio_passthrough_output_force_desc),
                            forcePassthroughEnabled
                        )
                    }
                    SurroundChoiceCard(
                        title = title,
                        subtitle = subtitle,
                        isSelected = mode == selectedMode,
                        enabled = cardEnabled,
                        onFocused = { lastFocusedIndex = index },
                        onClick = { onSelect(mode) },
                        modifier = Modifier
                            .width(cardWidth)
                            .focusRequester(itemFocusRequesters[index])
                    )
                }
            }
            SettingsHorizontalScrollIndicators(state = rowState)
        }
    }
}

@Composable
private fun SurroundChoiceCard(
    title: String,
    subtitle: String?,
    isSelected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onFocused: (() -> Unit)? = null
) {
    var isFocused by remember { mutableStateOf(false) }
    val contentAlpha = if (enabled) 1f else 0.4f
    val cardShape = RoundedCornerShape(18.dp)

    Card(
        onClick = { if (enabled) onClick() },
        modifier = modifier
            .focusProperties { canFocus = enabled }
            .onFocusChanged { state ->
                val nowFocused = state.isFocused
                if (isFocused != nowFocused) {
                    isFocused = nowFocused
                    if (nowFocused) onFocused?.invoke()
                }
            }
            .semantics {
                if (!enabled) disabled()
                role = Role.RadioButton
                this.selected = isSelected
            },
        colors = CardDefaults.colors(
            containerColor = NuvioTheme.colors.Background,
            focusedContainerColor = NuvioTheme.colors.FocusBackground
        ),
        border = CardDefaults.border(
            border = if (isSelected) Border(
                border = NuvioTheme.focusRing.border(
                    width = NuvioTheme.spacing.hairline,
                    alpha = 0.75f * contentAlpha
                ),
                shape = cardShape
            ) else Border.None,
            focusedBorder = Border(
                border = NuvioTheme.focusRing.border(
                    width = NuvioTheme.spacing.xxs,
                    alpha = contentAlpha
                ),
                shape = cardShape
            )
        ),
        shape = CardDefaults.shape(cardShape),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = NuvioTheme.spacing.md, vertical = NuvioTheme.spacing.md)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = (if (isFocused || isSelected) NuvioTheme.colors.TextPrimary else NuvioTheme.colors.TextSecondary)
                    .copy(alpha = contentAlpha),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(NuvioTheme.spacing.xxs))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = NuvioTheme.colors.TextTertiary.copy(alpha = contentAlpha),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

private fun DeniedCodecHandling.availableOutput(): DeniedCodecHandling =
    if (this == DeniedCodecHandling.TRANSCODE_EAC3 && !Eac3TranscodingSupport.available) {
        DeniedCodecHandling.DECODE_PCM
    } else {
        this
    }
