package com.nuvio.tv.ui.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nuvio.tv.R
import com.nuvio.tv.core.build.AppFeaturePolicy
import com.nuvio.tv.core.streams.STREAM_BADGE_IMPORT_LIMIT
import com.nuvio.tv.core.streams.StreamBadgePlacement
import com.nuvio.tv.domain.model.DetailImdbRatingsVisibility
import com.nuvio.tv.domain.model.EpisodeOptionsOverlayStyle

@Composable
internal fun LayoutDetailPageSection(
    uiState: LayoutSettingsUiState,
    onEvent: (LayoutSettingsEvent) -> Unit
) {
    var showOverlayStyleDialog by rememberSaveable { mutableStateOf(false) }
    var showRatingsDialog by rememberSaveable { mutableStateOf(false) }

    BackgroundModeRow(
        mode = uiState.detailBackgroundMode,
        onModeSelected = { onEvent(LayoutSettingsEvent.SetDetailBackgroundMode(it)) }
    )

    SettingsSectionLabel(text = stringResource(R.string.layout_detail_group_episodes))
    SettingsActionRow(
        title = stringResource(R.string.layout_episode_options_overlay),
        subtitle = stringResource(R.string.layout_episode_options_overlay_sub),
        value = episodeOptionsOverlayStyleLabel(uiState.episodeOptionsOverlayStyle),
        onClick = { showOverlayStyleDialog = true }
    )
    SettingsToggleRow(
        title = stringResource(R.string.random_episode_title),
        subtitle = stringResource(R.string.layout_random_episode_sub),
        checked = uiState.randomEpisodeEnabled,
        onToggle = { onEvent(LayoutSettingsEvent.SetRandomEpisodeEnabled(!uiState.randomEpisodeEnabled)) }
    )
    SettingsToggleRow(
        title = stringResource(R.string.layout_season_posters),
        subtitle = stringResource(R.string.layout_season_posters_sub),
        checked = uiState.detailSeasonPostersEnabled,
        onToggle = { onEvent(LayoutSettingsEvent.SetDetailSeasonPostersEnabled(!uiState.detailSeasonPostersEnabled)) }
    )
    SettingsToggleRow(
        title = stringResource(R.string.layout_blur_unwatched),
        subtitle = stringResource(R.string.layout_blur_unwatched_sub),
        checked = uiState.blurUnwatchedEpisodes,
        onToggle = { onEvent(LayoutSettingsEvent.SetBlurUnwatchedEpisodes(!uiState.blurUnwatchedEpisodes)) }
    )
    SettingsActionRow(
        title = stringResource(R.string.layout_episode_ratings),
        subtitle = stringResource(R.string.layout_episode_ratings_sub),
        value = episodeRatingsVisibilityLabel(uiState.detailImdbRatingsVisibility),
        onClick = { showRatingsDialog = true }
    )

    SettingsSectionLabel(text = stringResource(R.string.layout_detail_group_trailers))
    if (AppFeaturePolicy.inAppTrailerPlaybackEnabled) {
        SettingsToggleRow(
            title = stringResource(R.string.audio_autoplay_trailers),
            subtitle = stringResource(
                if (AppFeaturePolicy.youTubeTrailerPlaybackEnabled) R.string.audio_autoplay_trailers_sub
                else R.string.audio_autoplay_trailers_sub_direct_only
            ),
            checked = uiState.detailPageTrailerAutoplayEnabled,
            onToggle = {
                onEvent(LayoutSettingsEvent.SetDetailPageTrailerAutoplayEnabled(!uiState.detailPageTrailerAutoplayEnabled))
            }
        )
        if (uiState.detailPageTrailerAutoplayEnabled) {
            SettingsToggleRow(
                title = stringResource(R.string.layout_trailer_play_in_background),
                subtitle = stringResource(R.string.layout_trailer_play_in_background_sub),
                checked = uiState.detailPageTrailerPlayInBackground,
                onToggle = {
                    onEvent(LayoutSettingsEvent.SetDetailPageTrailerPlayInBackground(!uiState.detailPageTrailerPlayInBackground))
                }
            )
            if (uiState.detailPageTrailerPlayInBackground) {
                SettingsToggleRow(
                    title = stringResource(R.string.layout_trailer_pause_on_scroll),
                    subtitle = stringResource(R.string.layout_trailer_pause_on_scroll_sub),
                    checked = uiState.detailPageTrailerPauseOnScroll,
                    onToggle = {
                        onEvent(LayoutSettingsEvent.SetDetailPageTrailerPauseOnScroll(!uiState.detailPageTrailerPauseOnScroll))
                    }
                )
            }
            SliderSettingsItem(
                title = stringResource(R.string.audio_trailer_delay),
                value = uiState.detailPageTrailerAutoplayDelaySeconds,
                valueText = "${uiState.detailPageTrailerAutoplayDelaySeconds}s",
                minValue = 3,
                maxValue = 15,
                step = 1,
                onValueChange = { seconds ->
                    onEvent(LayoutSettingsEvent.SetDetailPageTrailerAutoplayDelaySeconds(seconds))
                }
            )
        }
        if (AppFeaturePolicy.youTubeTrailerPlaybackEnabled) {
            SettingsToggleRow(
                title = stringResource(R.string.layout_trailer_4k),
                subtitle = stringResource(R.string.layout_trailer_4k_sub),
                checked = uiState.trailer4kEnabled,
                onToggle = { onEvent(LayoutSettingsEvent.SetTrailer4kEnabled(!uiState.trailer4kEnabled)) }
            )
            SettingsToggleRow(
                title = stringResource(R.string.layout_trailer_subtitles),
                subtitle = stringResource(R.string.layout_trailer_subtitles_sub),
                checked = uiState.trailerSubtitlesEnabled,
                onToggle = { onEvent(LayoutSettingsEvent.SetTrailerSubtitlesEnabled(!uiState.trailerSubtitlesEnabled)) }
            )
        }
    }
    SettingsToggleRow(
        title = stringResource(R.string.layout_trailer_button),
        subtitle = stringResource(R.string.layout_trailer_button_sub),
        checked = uiState.detailPageTrailerButtonEnabled,
        onToggle = {
            onEvent(LayoutSettingsEvent.SetDetailPageTrailerButtonEnabled(!uiState.detailPageTrailerButtonEnabled))
        }
    )

    SettingsSectionLabel(text = stringResource(R.string.layout_detail_group_metadata))
    SettingsToggleRow(
        title = stringResource(R.string.layout_prefer_external_meta),
        subtitle = stringResource(R.string.layout_prefer_external_meta_sub),
        checked = uiState.preferExternalMetaAddonDetail,
        onToggle = {
            onEvent(LayoutSettingsEvent.SetPreferExternalMetaAddonDetail(!uiState.preferExternalMetaAddonDetail))
        }
    )
    SettingsToggleRow(
        title = stringResource(R.string.layout_show_full_release_date),
        subtitle = stringResource(R.string.layout_show_full_release_date_sub),
        checked = uiState.showFullReleaseDate,
        onToggle = { onEvent(LayoutSettingsEvent.SetShowFullReleaseDate(!uiState.showFullReleaseDate)) }
    )

    if (showOverlayStyleDialog) {
        EpisodeOptionsOverlayStyleDialog(
            currentStyle = uiState.episodeOptionsOverlayStyle,
            onStyleSelected = { style ->
                onEvent(LayoutSettingsEvent.SetEpisodeOptionsOverlayStyle(style))
                showOverlayStyleDialog = false
            },
            onDismiss = { showOverlayStyleDialog = false }
        )
    }
    if (showRatingsDialog) {
        EpisodeRatingsDialog(
            currentVisibility = uiState.detailImdbRatingsVisibility,
            onVisibilitySelected = { visibility ->
                onEvent(LayoutSettingsEvent.SetDetailImdbRatingsVisibility(visibility))
                showRatingsDialog = false
            },
            onDismiss = { showRatingsDialog = false }
        )
    }
}

@Composable
internal fun LayoutStreamsSection(
    streamBadgeUiState: StreamBadgeSettingsUiState,
    onShowFileSizeBadgesChange: (Boolean) -> Unit,
    onShowAddonLogoChange: (Boolean) -> Unit,
    onBadgePlacementSelected: (StreamBadgePlacement) -> Unit,
    onConfigureBadges: () -> Unit,
    onShowInPlayerChange: (Boolean) -> Unit,
    onPlayerBadgeSourceSelected: (String) -> Unit,
    configureBadgesFocusRequester: FocusRequester
) {
    var showPositionDialog by rememberSaveable { mutableStateOf(false) }
    var showPlayerBadgesDialog by rememberSaveable { mutableStateOf(false) }

    SettingsSectionLabel(text = stringResource(R.string.settings_stream_badges_section))
    SettingsToggleRow(
        title = stringResource(R.string.settings_stream_size_badges_title),
        subtitle = stringResource(R.string.settings_stream_size_badges_description),
        checked = streamBadgeUiState.showFileSizeBadges,
        onToggle = { onShowFileSizeBadgesChange(!streamBadgeUiState.showFileSizeBadges) }
    )
    SettingsActionRow(
        title = stringResource(R.string.settings_stream_badge_position_title),
        subtitle = null,
        value = streamBadgePlacementLabel(streamBadgeUiState.badgePlacement),
        onClick = { showPositionDialog = true }
    )
    SettingsActionRow(
        title = stringResource(R.string.settings_stream_badge_urls_title),
        subtitle = streamBadgeRulesPreview(streamBadgeUiState),
        onClick = onConfigureBadges,
        modifier = Modifier.focusRequester(configureBadgesFocusRequester)
    )
    SettingsToggleRow(
        title = stringResource(R.string.settings_stream_badges_in_player_title),
        subtitle = stringResource(R.string.settings_stream_badges_in_player_description),
        checked = streamBadgeUiState.showInPlayer,
        enabled = streamBadgeUiState.rules.hasImport,
        onToggle = { onShowInPlayerChange(!streamBadgeUiState.showInPlayer) }
    )
    if (streamBadgeUiState.showInPlayer && streamBadgeUiState.rules.hasImport) {
        SettingsActionRow(
            title = stringResource(R.string.settings_stream_player_badges_title),
            subtitle = playerBadgesLabel(streamBadgeUiState),
            onClick = { showPlayerBadgesDialog = true }
        )
    }

    SettingsSectionLabel(text = stringResource(R.string.settings_stream_display_section))
    SettingsToggleRow(
        title = stringResource(R.string.settings_stream_addon_logo_title),
        subtitle = stringResource(R.string.settings_stream_addon_logo_description),
        checked = streamBadgeUiState.showAddonLogo,
        onToggle = { onShowAddonLogoChange(!streamBadgeUiState.showAddonLogo) }
    )

    if (showPlayerBadgesDialog) {
        PlayerBadgesDialog(
            streamBadgeUiState = streamBadgeUiState,
            onSourceSelected = { source ->
                onPlayerBadgeSourceSelected(source)
                showPlayerBadgesDialog = false
            },
            onDismiss = { showPlayerBadgesDialog = false }
        )
    }

    if (showPositionDialog) {
        StreamBadgePositionDialog(
            currentPlacement = streamBadgeUiState.badgePlacement,
            onPlacementSelected = { placement ->
                onBadgePlacementSelected(placement)
                showPositionDialog = false
            },
            onDismiss = { showPositionDialog = false }
        )
    }
}

@Composable
private fun episodeRatingsVisibilityLabel(visibility: DetailImdbRatingsVisibility): String =
    when (visibility) {
        DetailImdbRatingsVisibility.SHOW_ALL -> stringResource(R.string.layout_ratings_show)
        DetailImdbRatingsVisibility.HIDE_UNWATCHED_EPISODES -> stringResource(R.string.layout_ratings_hide_unwatched)
        DetailImdbRatingsVisibility.HIDE_EPISODES,
        DetailImdbRatingsVisibility.HIDE_ALL -> stringResource(R.string.layout_ratings_hide)
    }

@Composable
private fun episodeOptionsOverlayStyleLabel(style: EpisodeOptionsOverlayStyle): String =
    when (style) {
        EpisodeOptionsOverlayStyle.NONE -> stringResource(R.string.layout_episode_options_overlay_none)
        EpisodeOptionsOverlayStyle.ARTWORK -> stringResource(R.string.layout_episode_options_overlay_artwork)
        EpisodeOptionsOverlayStyle.BLUR -> stringResource(R.string.layout_episode_options_overlay_blur)
    }

@Composable
private fun streamBadgePlacementLabel(placement: StreamBadgePlacement): String =
    when (placement) {
        StreamBadgePlacement.TOP -> stringResource(R.string.settings_stream_badge_position_top)
        StreamBadgePlacement.BOTTOM -> stringResource(R.string.settings_stream_badge_position_bottom)
    }

@Composable
private fun playerBadgesLabel(uiState: StreamBadgeSettingsUiState): String =
    uiState.rules.imports.firstOrNull { it.sourceUrl.equals(uiState.playerBadgeSource, ignoreCase = true) }?.sourceUrl
        ?: stringResource(R.string.settings_stream_player_badges_same)

@Composable
private fun PlayerBadgesDialog(
    streamBadgeUiState: StreamBadgeSettingsUiState,
    onSourceSelected: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val imports = streamBadgeUiState.rules.normalized().imports
    val selected = imports.firstOrNull {
        it.sourceUrl.equals(streamBadgeUiState.playerBadgeSource, ignoreCase = true)
    }?.sourceUrl.orEmpty()
    val options = listOf(
        SettingsPickerOption("", stringResource(R.string.settings_stream_player_badges_same))
    ) + imports.map { SettingsPickerOption(it.sourceUrl, it.sourceUrl) }

    SettingsSingleChoiceDialog(
        title = stringResource(R.string.settings_stream_player_badges_title),
        subtitle = stringResource(R.string.settings_stream_player_badges_description),
        options = options,
        selectedValue = selected,
        onOptionSelected = onSourceSelected,
        onDismiss = onDismiss,
        width = 640.dp
    )
}

@Composable
private fun streamBadgeRulesPreview(uiState: StreamBadgeSettingsUiState): String {
    val rules = uiState.rules.normalized()
    return if (rules.hasImport) {
        stringResource(
            R.string.settings_fusion_badges_summary,
            rules.imports.size,
            STREAM_BADGE_IMPORT_LIMIT,
            rules.enabledFilterCount
        )
    } else {
        stringResource(R.string.settings_fusion_badges_empty)
    }
}

@Composable
private fun StreamBadgePositionDialog(
    currentPlacement: StreamBadgePlacement,
    onPlacementSelected: (StreamBadgePlacement) -> Unit,
    onDismiss: () -> Unit
) {
    val options = listOf(
        SettingsPickerOption(
            StreamBadgePlacement.BOTTOM,
            stringResource(R.string.settings_stream_badge_position_bottom)
        ),
        SettingsPickerOption(
            StreamBadgePlacement.TOP,
            stringResource(R.string.settings_stream_badge_position_top)
        )
    )

    SettingsSingleChoiceDialog(
        title = stringResource(R.string.settings_stream_badge_position_dialog_title),
        subtitle = stringResource(R.string.settings_stream_badge_position_dialog_description),
        options = options,
        selectedValue = currentPlacement,
        onOptionSelected = onPlacementSelected,
        onDismiss = onDismiss,
        width = 420.dp,
        maxHeight = 260.dp
    )
}

@Composable
private fun EpisodeRatingsDialog(
    currentVisibility: DetailImdbRatingsVisibility,
    onVisibilitySelected: (DetailImdbRatingsVisibility) -> Unit,
    onDismiss: () -> Unit
) {
    val options = listOf(
        SettingsPickerOption(
            DetailImdbRatingsVisibility.SHOW_ALL,
            stringResource(R.string.layout_ratings_show)
        ),
        SettingsPickerOption(
            DetailImdbRatingsVisibility.HIDE_EPISODES,
            stringResource(R.string.layout_ratings_hide)
        ),
        SettingsPickerOption(
            DetailImdbRatingsVisibility.HIDE_UNWATCHED_EPISODES,
            stringResource(R.string.layout_ratings_hide_unwatched)
        )
    )

    SettingsSingleChoiceDialog(
        title = stringResource(R.string.layout_episode_ratings),
        subtitle = stringResource(R.string.layout_episode_ratings_sub),
        options = options,
        selectedValue = currentVisibility,
        onOptionSelected = onVisibilitySelected,
        onDismiss = onDismiss,
        width = 420.dp,
        maxHeight = 340.dp
    )
}

@Composable
private fun EpisodeOptionsOverlayStyleDialog(
    currentStyle: EpisodeOptionsOverlayStyle,
    onStyleSelected: (EpisodeOptionsOverlayStyle) -> Unit,
    onDismiss: () -> Unit
) {
    val options = listOf(
        SettingsPickerOption(
            EpisodeOptionsOverlayStyle.BLUR,
            stringResource(R.string.layout_episode_options_overlay_blur),
            stringResource(R.string.layout_episode_options_overlay_blur_desc)
        ),
        SettingsPickerOption(
            EpisodeOptionsOverlayStyle.ARTWORK,
            stringResource(R.string.layout_episode_options_overlay_artwork),
            stringResource(R.string.layout_episode_options_overlay_artwork_desc)
        ),
        SettingsPickerOption(
            EpisodeOptionsOverlayStyle.NONE,
            stringResource(R.string.layout_episode_options_overlay_none),
            stringResource(R.string.layout_episode_options_overlay_none_desc)
        )
    )

    SettingsSingleChoiceDialog(
        title = stringResource(R.string.layout_episode_options_overlay),
        subtitle = stringResource(R.string.layout_episode_options_overlay_sub),
        options = options,
        selectedValue = currentStyle,
        onOptionSelected = onStyleSelected,
        onDismiss = onDismiss,
        width = 460.dp,
        maxHeight = 380.dp
    )
}
