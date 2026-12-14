package com.nuvio.tv.ui.screens.settings

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.usenet.UsenetConfiguration
import com.nuvio.tv.core.usenet.isValidUserAgent
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.theme.NuvioTheme

@Composable
internal fun UsenetSettingsCard(
    configuration: UsenetConfiguration,
    update: (UsenetConfiguration) -> Unit,
    expanded: Boolean = true,
    onToggle: () -> Unit = {},
    initialFocusRequester: FocusRequester? = null,
    modifier: Modifier = Modifier
) {
    var picker by remember { mutableStateOf<String?>(null) }
    val automatic = stringResource(R.string.usenet_automatic)
    val profiles = listOf(
        SettingsPickerOption("low-memory", stringResource(R.string.usenet_low_memory)),
        SettingsPickerOption("balanced", stringResource(R.string.usenet_balanced)),
        SettingsPickerOption("throughput", stringResource(R.string.usenet_throughput))
    )
    val section = UsenetSettingsSection.PLAYBACK
    SettingsCollapsibleSection(title = stringResource(section.title), description = stringResource(section.description),
        icon = section.icon, expanded = expanded, onToggle = onToggle, modifier = modifier, focusRequester = initialFocusRequester) {
        SettingsToggleRow(title = stringResource(R.string.usenet_self_hosted),
            subtitle = stringResource(R.string.usenet_self_hosted_description),
            checked = configuration.allowPrivateNetwork,
            onToggle = { update(configuration.copy(allowPrivateNetwork = !configuration.allowPrivateNetwork)) },
            searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_SELF_HOSTED))
        SettingsActionRow(title = stringResource(R.string.usenet_search_user_agent),
            subtitle = stringResource(R.string.usenet_search_user_agent_description),
            value = if (configuration.searchUserAgent.isBlank()) stringResource(R.string.usenet_user_agent_default, configuration.searchAgent)
                else configuration.searchAgent,
            onClick = { picker = "searchUserAgent" },
            searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_SEARCH_UA))
        SettingsActionRow(title = stringResource(R.string.usenet_download_user_agent),
            subtitle = stringResource(R.string.usenet_download_user_agent_description),
            value = if (configuration.downloadUserAgent.isBlank()) stringResource(R.string.usenet_user_agent_default, configuration.downloadAgent)
                else configuration.downloadAgent,
            onClick = { picker = "downloadUserAgent" },
            searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_DOWNLOAD_UA))
        SettingsToggleRow(title = stringResource(R.string.usenet_fallback),
            subtitle = stringResource(R.string.usenet_fallback_description),
            checked = configuration.fallbackEnabled,
            onToggle = { update(configuration.copy(fallbackEnabled = !configuration.fallbackEnabled)) },
            searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_FALLBACK))
        SettingsActionRow(title = stringResource(R.string.usenet_fallback_max_attempts),
            subtitle = stringResource(R.string.usenet_fallback_max_attempts_description),
            value = configuration.fallbackMaxAttempts.toString(), onClick = { picker = "fallbackAttempts" },
            searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_FALLBACK_ATTEMPTS))
        SettingsToggleRow(title = stringResource(R.string.usenet_hole_filling),
            subtitle = stringResource(R.string.usenet_hole_filling_description),
            checked = configuration.holeFilling,
            onToggle = { update(configuration.copy(holeFilling = !configuration.holeFilling)) },
            searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_HOLE_FILLING))
        if (configuration.holeFilling) {
            SettingsActionRow(title = stringResource(R.string.usenet_max_missing_articles),
                subtitle = stringResource(R.string.usenet_max_missing_articles_description),
                value = configuration.maxMissingArticles.toString(), onClick = { picker = "missingArticles" },
                searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_MAX_MISSING))
            SettingsActionRow(title = stringResource(R.string.usenet_max_consecutive_missing),
                subtitle = stringResource(R.string.usenet_max_consecutive_missing_description),
                value = configuration.maxConsecutiveMissing.toString(), onClick = { picker = "consecutiveMissing" },
                searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_MAX_CONSECUTIVE))
        }
        SettingsToggleRow(title = stringResource(R.string.usenet_prefetch_results),
            subtitle = stringResource(R.string.usenet_prefetch_results_description),
            checked = configuration.prefetchResults,
            onToggle = { update(configuration.copy(prefetchResults = !configuration.prefetchResults)) },
            searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_PREFETCH))
        SettingsToggleRow(title = stringResource(R.string.usenet_cache_nzb),
            subtitle = stringResource(R.string.usenet_cache_nzb_description),
            checked = configuration.cacheNzb,
            onToggle = { update(configuration.copy(cacheNzb = !configuration.cacheNzb)) },
            searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_CACHE_NZB))
        SettingsToggleRow(title = stringResource(R.string.usenet_fast_mkv),
            subtitle = stringResource(R.string.usenet_fast_mkv_description),
            checked = configuration.fastMkvStartup,
            onToggle = { update(configuration.copy(fastMkvStartup = !configuration.fastMkvStartup)) },
            searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_FAST_MKV))
        SettingsToggleRow(title = stringResource(R.string.usenet_fast_nzb),
            subtitle = stringResource(R.string.usenet_fast_nzb_description),
            checked = configuration.fastNzbFetch,
            onToggle = { update(configuration.copy(fastNzbFetch = !configuration.fastNzbFetch)) },
            searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_FAST_NZB))
        SettingsToggleRow(title = stringResource(R.string.usenet_prewarm),
            subtitle = stringResource(R.string.usenet_prewarm_description),
            checked = configuration.prewarmOnLaunch,
            onToggle = { update(configuration.copy(prewarmOnLaunch = !configuration.prewarmOnLaunch)) },
            searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_PREWARM))
        SettingsActionRow(title = stringResource(R.string.usenet_profile),
            subtitle = stringResource(R.string.usenet_profile_description),
            value = profiles.first { it.value == configuration.profile }.title, onClick = { picker = "profile" },
            searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_PROFILE))
        SettingsActionRow(title = stringResource(R.string.usenet_read_ahead),
            subtitle = stringResource(R.string.usenet_read_ahead_description),
            value = configuration.readAhead.takeIf { it > 0 }?.toString() ?: automatic, onClick = { picker = "ahead" },
            searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_READ_AHEAD))
        SettingsActionRow(title = stringResource(R.string.usenet_connections),
            subtitle = stringResource(R.string.usenet_connections_description),
            value = configuration.maxConnections.takeIf { it > 0 }?.toString() ?: automatic, onClick = { picker = "connections" },
            searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_CONNECTIONS))
    }
    when (picker) {
        "missingArticles" -> SettingsSingleChoiceDialog(title = stringResource(R.string.usenet_max_missing_articles),
            options = (1..50).map { SettingsPickerOption(it, it.toString()) },
            selectedValue = configuration.maxMissingArticles, onOptionSelected = {
                update(configuration.copy(maxMissingArticles = it, maxConsecutiveMissing = minOf(configuration.maxConsecutiveMissing, it)))
                picker = null
            }, onDismiss = { picker = null })
        "consecutiveMissing" -> SettingsSingleChoiceDialog(title = stringResource(R.string.usenet_max_consecutive_missing),
            options = (1..minOf(10, configuration.maxMissingArticles)).map { SettingsPickerOption(it, it.toString()) },
            selectedValue = configuration.maxConsecutiveMissing, onOptionSelected = {
                update(configuration.copy(maxConsecutiveMissing = it)); picker = null
            }, onDismiss = { picker = null })
        "fallbackAttempts" -> SettingsSingleChoiceDialog(title = stringResource(R.string.usenet_fallback_max_attempts),
            options = (1..50).map { SettingsPickerOption(it, it.toString()) },
            selectedValue = configuration.fallbackMaxAttempts, onOptionSelected = { update(configuration.copy(fallbackMaxAttempts = it)); picker = null }, onDismiss = { picker = null })
        "profile" -> SettingsSingleChoiceDialog(title = stringResource(R.string.usenet_profile), options = profiles,
            selectedValue = configuration.profile, onOptionSelected = { update(configuration.copy(profile = it)); picker = null }, onDismiss = { picker = null })
        "ahead" -> SettingsSingleChoiceDialog(title = stringResource(R.string.usenet_read_ahead),
            options = listOf(0, 2, 4, 8, 16, 24, 32, 48, 64, 96, 128, 256, 512).map { SettingsPickerOption(it, if (it == 0) automatic else it.toString()) },
            selectedValue = configuration.readAhead, onOptionSelected = { update(configuration.copy(readAhead = it)); picker = null }, onDismiss = { picker = null })
        "connections" -> SettingsSingleChoiceDialog(title = stringResource(R.string.usenet_connections),
            options = listOf(0, 4, 8, 12, 16, 20, 24, 32, 40, 50, 60, 80, 100, 150, 200, 300, 500).map { SettingsPickerOption(it, if (it == 0) automatic else it.toString()) },
            selectedValue = configuration.maxConnections, onOptionSelected = { update(configuration.copy(maxConnections = it)); picker = null }, onDismiss = { picker = null })
        "searchUserAgent" -> UserAgentEditor(
            title = stringResource(R.string.usenet_search_user_agent),
            description = stringResource(R.string.usenet_search_user_agent_description),
            agent = configuration.searchAgent,
            update = { update(configuration.copy(searchUserAgent = it)) }, onDismiss = { picker = null })
        "downloadUserAgent" -> UserAgentEditor(
            title = stringResource(R.string.usenet_download_user_agent),
            description = stringResource(R.string.usenet_download_user_agent_description),
            agent = configuration.downloadAgent,
            update = { update(configuration.copy(downloadUserAgent = it)) }, onDismiss = { picker = null })
    }
}

/** Edits a User-Agent as free text; [resetLabel] names the button that clears it. */
@Composable
internal fun UserAgentEditor(title: String, description: String, agent: String,
    update: (String) -> Unit, onDismiss: () -> Unit,
    resetLabel: String = stringResource(R.string.usenet_user_agent_reset)) {
    // Opens with the User-Agent being sent, so Nuvio's default can be read and edited.
    var value by remember(title) { mutableStateOf(agent) }
    var error by remember(title) { mutableStateOf(false) }
    // Blank, or Nuvio's own unchanged, keeps the automatic one that follows app updates.
    fun save(agent: String) { update(agent.trim()); onDismiss() }
    NuvioDialog(title = title, subtitle = description, onDismiss = onDismiss) {
        SourceField(stringResource(R.string.usenet_user_agent), value, { value = it; error = false })
        if (error) Text(stringResource(R.string.usenet_user_agent_invalid), color = NuvioTheme.colors.TextSecondary)
        SettingsDialogActionRow {
            SettingsDialogActionButton(text = resetLabel, onClick = { save("") })
            SettingsDialogActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss)
            SettingsDialogActionButton(text = stringResource(R.string.action_save), primary = true, onClick = {
                if (isValidUserAgent(value.trim())) save(value) else error = true
            })
        }
    }
}
