@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.annotation.PluralsRes
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.server.UsenetSourcesConfigServer
import com.nuvio.tv.core.streams.StreamRankingPreset
import com.nuvio.tv.core.streams.StreamRankingPresets
import com.nuvio.tv.core.usenet.*
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun UsenetSourcesCard(
    configuration: UsenetSourceConfiguration,
    update: (UsenetSourceConfiguration) -> Unit,
    testIndexer: suspend (UsenetIndexer) -> Boolean,
    testProvider: suspend (UsenetProvider) -> ProviderTestResult?,
    initialFocusRequester: FocusRequester,
    tuneProvider: ((UsenetProvider) -> Unit)? = null,
    indexerStatuses: Map<String, IndexerStatus> = emptyMap(),
    /** The User-Agents an indexer without its own sends, shown in its editor. */
    globalSearchAgent: String = NUVIO_USER_AGENT,
    globalDownloadAgent: String = NUVIO_USER_AGENT,
    setUpFromPhone: ((String?) -> Unit)? = null,
    phoneSetupOpen: Boolean = false,
    expanded: Set<UsenetSettingsSection> = UsenetSettingsSection.entries.toSet(),
    onToggleSection: (UsenetSettingsSection) -> Unit = {},
    takeEntryFocus: () -> Boolean = { false }
) {
    // Composed after the sources load: take the page's entry focus if it is still where it landed meanwhile.
    LaunchedEffect(Unit) { if (takeEntryFocus()) runCatching { initialFocusRequester.requestFocus() } }
    val phoneRow = remember { FocusRequester() }
    val rankingPhoneRow = remember { FocusRequester() }
    val addProviderRow = remember { FocusRequester() }
    val addIndexerRow = remember { FocusRequester() }
    var phoneEntry by remember { mutableStateOf(phoneRow) }
    var phoneSetupShown by remember { mutableStateOf(false) }
    // The QR overlay took focus; give it back to the row that opened it, not the side menu.
    LaunchedEffect(phoneSetupOpen) {
        if (phoneSetupOpen) phoneSetupShown = true
        else if (phoneSetupShown) { phoneSetupShown = false; runCatching { phoneEntry.requestFocus() } }
    }
    // Pauses end on their own: refresh the labels when the next one ends, not only when a status changes.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(indexerStatuses, now) {
        val nextEnd = indexerStatuses.values.map { it.pausedUntil }.filter { it > now }.minOrNull() ?: return@LaunchedEffect
        delay(nextEnd - System.currentTimeMillis() + 1)
        now = System.currentTimeMillis()
    }
    var provider by remember { mutableStateOf<UsenetProvider?>(null) }
    var indexer by remember { mutableStateOf<UsenetIndexer?>(null) }
    var picker by remember { mutableStateOf<String?>(null) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf(false) }
    val sortOptions = listOf(
        SettingsPickerOption(UsenetSort.QUALITY, stringResource(R.string.usenet_sort_quality)),
        SettingsPickerOption(UsenetSort.LARGEST, stringResource(R.string.usenet_sort_largest)),
        SettingsPickerOption(UsenetSort.SMALLEST, stringResource(R.string.usenet_sort_smallest)),
        SettingsPickerOption(UsenetSort.NEWEST, stringResource(R.string.usenet_sort_newest)),
        SettingsPickerOption(UsenetSort.INDEXER, stringResource(R.string.usenet_sort_indexer))
    )
    val rankingOptions = listOf(
        SettingsPickerOption(StreamRankingPreset.ORIGINAL, stringResource(R.string.usenet_ranking_original)),
        SettingsPickerOption(StreamRankingPreset.BALANCED, stringResource(R.string.usenet_ranking_balanced)),
        SettingsPickerOption(StreamRankingPreset.BEST_QUALITY, stringResource(R.string.usenet_ranking_best)),
        SettingsPickerOption(StreamRankingPreset.SMALLER_FILES, stringResource(R.string.usenet_ranking_smaller)),
        SettingsPickerOption(StreamRankingPreset.HD_SDR, stringResource(R.string.usenet_ranking_hd_sdr))
    ) + if (configuration.ranking.custom != null) listOf(SettingsPickerOption(StreamRankingPreset.CUSTOM,
        configuration.ranking.custom.name)) else emptyList()
    val rankingDescription = when (configuration.ranking.preset) {
        StreamRankingPreset.ORIGINAL -> R.string.usenet_ranking_original_desc
        StreamRankingPreset.BALANCED -> R.string.usenet_ranking_balanced_desc
        StreamRankingPreset.BEST_QUALITY -> R.string.usenet_ranking_best_desc
        StreamRankingPreset.SMALLER_FILES -> R.string.usenet_ranking_smaller_desc
        StreamRankingPreset.HD_SDR -> R.string.usenet_ranking_hd_sdr_desc
        StreamRankingPreset.CUSTOM -> R.string.usenet_ranking_custom_desc
    }
    val languageOptions = listOf(SettingsPickerOption("", stringResource(R.string.usenet_ranking_any_language))) +
        StreamRankingPresets.languages.map { code ->
            SettingsPickerOption(code, when (code) {
                "multi" -> stringResource(R.string.usenet_ranking_multi_audio)
                "dual" -> stringResource(R.string.usenet_ranking_dual_audio)
                else -> Locale.forLanguageTag(code).getDisplayLanguage(Locale.getDefault())
            })
        }
    val unlimited = stringResource(R.string.usenet_no_limit)
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SettingsGroupCard(title = configuration.customAddonName.ifBlank { stringResource(R.string.usenet_sources_title) }) {
            SettingsToggleRow(title = stringResource(R.string.usenet_builtin_enabled),
                subtitle = stringResource(R.string.usenet_builtin_description), checked = configuration.enabled,
                onToggle = {
                    // The first switch-on in a profile explains where it connects; switching off never asks.
                    if (!configuration.enabled && !configuration.firstUseAccepted) notice = true
                    else update(configuration.copy(enabled = !configuration.enabled))
                },
                searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_BUILTIN_ENABLED),
                modifier = Modifier
                    .focusRequester(initialFocusRequester))
            if (configuration.enabled && !configuration.ready) {
                SettingsNote(stringResource(R.string.usenet_sources_needed), tone = SettingsNoteTone.Warning)
            }
            if (setUpFromPhone != null) SettingsActionRow(title = stringResource(R.string.usenet_phone_setup),
                subtitle = stringResource(R.string.usenet_phone_setup_description), onClick = { phoneEntry = phoneRow; setUpFromPhone(null) },
                searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_PHONE_SETUP),
                modifier = Modifier
                    .focusRequester(phoneRow))
            UsenetSettingsSection(UsenetSettingsSection.PROVIDERS, expanded, onToggleSection,
                description = sourcesSummary(configuration.providers.size, configuration.providers.count { it.enabled },
                    R.plurals.usenet_providers_count)) {
                configuration.providers.forEachIndexed { i, item ->
                    SettingsActionRow(title = item.name, subtitle = "${i + 1}. ${item.host}:${item.port} • ${item.connections} • " +
                        stringResource(R.string.usenet_priority_value, item.priority),
                        value = stringResource(if (item.enabled) R.string.usenet_source_enabled else R.string.usenet_source_disabled),
                        onClick = { selectedId = item.id; picker = "provider" },
                        searchBinding = SettingsSearchBinding.Unsearchable("Dynamic configured Usenet source entry"))
                }
                SettingsActionRow(title = stringResource(R.string.usenet_add_provider),
                    subtitle = stringResource(R.string.usenet_provider_priority_hint), onClick = { provider = UsenetProvider() },
                    searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_ADD_PROVIDER),
                    modifier = Modifier
                        .focusRequester(addProviderRow))
            }
            UsenetSettingsSection(UsenetSettingsSection.INDEXERS, expanded, onToggleSection,
                description = sourcesSummary(configuration.indexers.size, configuration.indexers.count { it.enabled },
                    R.plurals.usenet_indexers_count)) {
                configuration.indexers.forEachIndexed { i, item ->
                    SettingsActionRow(title = item.name, subtitle = listOfNotNull("${i + 1}. ${item.endpoint.substringBefore('?')}",
                        stringResource(R.string.usenet_priority_value, item.priority), indexerStatusLabel(indexerStatuses[item.id], now))
                        .joinToString(" • "),
                        value = stringResource(if (item.enabled) R.string.usenet_source_enabled else R.string.usenet_source_disabled),
                        onClick = { selectedId = item.id; picker = "indexer" },
                        searchBinding = SettingsSearchBinding.Unsearchable("Dynamic configured Usenet source entry"))
                }
                SettingsActionRow(title = stringResource(R.string.usenet_add_indexer),
                    subtitle = stringResource(R.string.usenet_indexer_hint), onClick = { indexer = UsenetIndexer(apiPath = DEFAULT_API_PATH) },
                    searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_ADD_INDEXER),
                    modifier = Modifier
                        .focusRequester(addIndexerRow))
                SettingsToggleRow(title = stringResource(R.string.usenet_indexer_fallback),
                    subtitle = stringResource(R.string.usenet_indexer_fallback_description), checked = configuration.indexerFallback,
                    onToggle = { update(configuration.copy(indexerFallback = !configuration.indexerFallback)) },
                    searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_INDEXER_FALLBACK))
                SettingsToggleRow(title = stringResource(R.string.usenet_hide_duplicates),
                    subtitle = stringResource(R.string.usenet_hide_duplicates_description), checked = configuration.hideDuplicates,
                    onToggle = { update(configuration.copy(hideDuplicates = !configuration.hideDuplicates)) },
                    searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_HIDE_DUPLICATES))
            }
        }
        UsenetSettingsSection(UsenetSettingsSection.SEARCH, expanded, onToggleSection) {
            SettingsActionRow(
                title = stringResource(R.string.usenet_custom_addon_name),
                subtitle = stringResource(R.string.usenet_custom_addon_name_hint),
                value = configuration.customAddonName.takeIf { it.isNotBlank() },
                onClick = { picker = "customAddonName" },
                searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_CUSTOM_ADDON_NAME)
            )
            SettingsActionRow(
                title = stringResource(R.string.usenet_addon_name_format),
                subtitle = configuration.addonNameFormat,
                onClick = { picker = "addonNameFormat" },
                searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_ADDON_NAME_FORMAT)
            )
            SettingsActionRow(title = stringResource(R.string.usenet_filters),
                subtitle = stringResource(R.string.usenet_filters_hint), onClick = { picker = "filters" },
                searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_FILTERS))
            SettingsActionRow(title = stringResource(R.string.usenet_sort_priority),
                subtitle = stringResource(R.string.usenet_sort_priority_hint), onClick = { picker = "priority" },
                searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_SORT_PRIORITY))
            if (setUpFromPhone != null) SettingsActionRow(title = stringResource(R.string.usenet_ranking_phone),
                subtitle = stringResource(R.string.usenet_ranking_phone_desc),
                onClick = { phoneEntry = rankingPhoneRow; setUpFromPhone(UsenetSourcesConfigServer.OPEN_RANKING) },
                searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_RANKING_PHONE),
                modifier = Modifier
                    .focusRequester(rankingPhoneRow))
            SettingsActionRow(title = stringResource(R.string.usenet_result_limit),
                subtitle = stringResource(R.string.usenet_result_limit_description),
                value = if (configuration.maxResults == UsenetSourceConfiguration.UNLIMITED_RESULTS) unlimited
                    else configuration.maxResults.toString(), onClick = { picker = "limit" },
                searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_RESULT_LIMIT))
            SettingsActionRow(title = stringResource(R.string.usenet_indexer_results),
                subtitle = stringResource(R.string.usenet_indexer_results_description),
                value = if (configuration.indexerResultsLimit == UsenetSourceConfiguration.AUTO_INDEXER_RESULTS)
                    stringResource(R.string.usenet_indexer_results_auto, configuration.indexerResults)
                    else configuration.indexerResultsLimit.toString(), onClick = { picker = "indexerResults" },
                searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_INDEXER_LIMIT))
            SettingsToggleRow(title = stringResource(R.string.usenet_progressive_results),
                subtitle = stringResource(R.string.usenet_progressive_results_description), checked = configuration.progressiveResults,
                onToggle = { update(configuration.copy(progressiveResults = !configuration.progressiveResults)) },
                searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_PROGRESSIVE_RESULTS))
            SettingsToggleRow(title = stringResource(R.string.usenet_available_first),
                subtitle = stringResource(R.string.usenet_available_first_description), checked = configuration.availableFirst,
                onToggle = { update(configuration.copy(availableFirst = !configuration.availableFirst)) },
                searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_AVAILABLE_FIRST))
            SettingsToggleRow(title = stringResource(R.string.usenet_stream_formatter),
                subtitle = stringResource(R.string.usenet_stream_formatter_description), checked = configuration.useStreamFormatter,
                onToggle = { update(configuration.copy(useStreamFormatter = !configuration.useStreamFormatter)) },
                searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_STREAM_FORMATTER))
            // The formatter's templates decide whether a result shows its release name.
            if (!configuration.useStreamFormatter) SettingsToggleRow(title = stringResource(R.string.usenet_show_release_names),
                subtitle = stringResource(R.string.usenet_show_release_names_description), checked = configuration.showReleaseNames,
                onToggle = { update(configuration.copy(showReleaseNames = !configuration.showReleaseNames)) },
                searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.USENET_SHOW_RELEASE_NAMES))
        }
    }
    when (picker) {
        "rankingLanguage" -> SettingsSingleChoiceDialog(title = stringResource(R.string.usenet_ranking_language), options = languageOptions,
            selectedValue = configuration.ranking.preferredLanguage,
            onOptionSelected = { update(configuration.copy(ranking = configuration.ranking.copy(preferredLanguage = it))); picker = "priority" },
            onDismiss = { picker = "priority" })
        "ranking" -> SettingsSingleChoiceDialog(title = stringResource(R.string.usenet_ranking_title), options = rankingOptions,
            selectedValue = configuration.ranking.preset,
            onOptionSelected = { update(configuration.copy(ranking = configuration.ranking.copy(preset = it))); picker = "priority" },
            onDismiss = { picker = "priority" })
        "customAddonName" -> {
            val title = stringResource(R.string.usenet_custom_addon_name)
            var name by remember { mutableStateOf(configuration.customAddonName) }
            NuvioDialog(
                title = title,
                subtitle = stringResource(R.string.usenet_custom_addon_name_hint),
                onDismiss = { picker = null }
            ) {
                SourceField(stringResource(R.string.usenet_source_name), name, { name = it })
                SettingsDialogActionRow {
                    SettingsDialogActionButton(text = stringResource(R.string.action_cancel), onClick = { picker = null })
                    SettingsDialogActionButton(text = stringResource(R.string.action_save), primary = true, onClick = {
                        update(configuration.copy(customAddonName = name.trim()))
                        picker = null
                    })
                }
            }
        }
        "addonNameFormat" -> AddonNameFormatEditor(
            format = configuration.addonNameFormat,
            exampleCustomName = configuration.indexers.firstOrNull { it.enabled }?.name
                ?: stringResource(R.string.usenet_indexer_example_custom_name),
            onDismiss = { picker = null },
            onSave = {
                update(configuration.copy(addonNameFormat = it))
                picker = null
            }
        )
        "sort" -> SettingsSingleChoiceDialog(title = stringResource(R.string.usenet_sort_results), options = sortOptions,
            selectedValue = configuration.sort, onOptionSelected = { update(configuration.copy(sort = it)); picker = "priority" },
            onDismiss = { picker = "priority" })
        "indexerResults" -> {
            val auto = stringResource(R.string.usenet_indexer_results_auto,
                configuration.copy(indexerResultsLimit = UsenetSourceConfiguration.AUTO_INDEXER_RESULTS).indexerResults)
            SettingsSingleChoiceDialog(title = stringResource(R.string.usenet_indexer_results),
                options = listOf(SettingsPickerOption(UsenetSourceConfiguration.AUTO_INDEXER_RESULTS, auto)) +
                    UsenetSourceConfiguration.INDEXER_RESULT_CHOICES.map { SettingsPickerOption(it, it.toString()) },
                selectedValue = configuration.indexerResultsLimit,
                onOptionSelected = { update(configuration.copy(indexerResultsLimit = it)); picker = null },
                onDismiss = { picker = null })
        }
        "filters" -> UsenetFiltersDialog(configuration, update, onDismiss = { picker = null }) {
            SettingsActionRow(title = stringResource(R.string.usenet_min_resolution), subtitle = null,
                value = if (configuration.minResolution == 0) unlimited else "${configuration.minResolution}p",
                onClick = { picker = "resolution" },
                searchBinding = SettingsSearchBinding.Unsearchable("Control inside Usenet filters or priority dialog"))
            SettingsActionRow(title = stringResource(R.string.usenet_max_size), subtitle = null,
                value = if (configuration.maxSizeGb == 0) unlimited else "${configuration.maxSizeGb} GB", onClick = { picker = "size" },
                searchBinding = SettingsSearchBinding.Unsearchable("Control inside Usenet filters or priority dialog"))
            SettingsActionRow(title = stringResource(R.string.usenet_max_age), subtitle = null,
                value = if (configuration.maxAgeDays == 0) unlimited else "${configuration.maxAgeDays}d", onClick = { picker = "age" },
                searchBinding = SettingsSearchBinding.Unsearchable("Control inside Usenet filters or priority dialog"))
            SettingsToggleRow(title = stringResource(R.string.usenet_exclude_low_quality), subtitle = null,
                checked = configuration.excludeLowQuality,
                onToggle = { update(configuration.copy(excludeLowQuality = !configuration.excludeLowQuality)) },
                searchBinding = SettingsSearchBinding.Unsearchable("Control inside Usenet filters or priority dialog"))
            SettingsToggleRow(title = stringResource(R.string.usenet_exclude_full_disc),
                subtitle = stringResource(R.string.usenet_exclude_full_disc_description), checked = configuration.excludeFullDisc,
                onToggle = { update(configuration.copy(excludeFullDisc = !configuration.excludeFullDisc)) },
                searchBinding = SettingsSearchBinding.Unsearchable("Control inside Usenet filters or priority dialog"))
        }
        "priority" -> UsenetSortPriorityDialog(configuration, update, onDismiss = { picker = null }) {
            SettingsActionRow(title = stringResource(R.string.usenet_ranking_title), subtitle = stringResource(rankingDescription),
                value = rankingOptions.first { it.value == configuration.ranking.preset }.title, onClick = { picker = "ranking" },
                searchBinding = SettingsSearchBinding.Unsearchable("Control inside Usenet filters or priority dialog"))
            if (configuration.ranking.preset !in listOf(StreamRankingPreset.ORIGINAL, StreamRankingPreset.CUSTOM)) {
                SettingsActionRow(title = stringResource(R.string.usenet_ranking_language),
                    subtitle = stringResource(R.string.usenet_ranking_language_hint),
                    value = languageOptions.firstOrNull { it.value == configuration.ranking.preferredLanguage }?.title,
                    onClick = { picker = "rankingLanguage" },
                    searchBinding = SettingsSearchBinding.Unsearchable("Control inside Usenet filters or priority dialog"))
            }
            if (configuration.ranking.preset == StreamRankingPreset.ORIGINAL) {
                SettingsActionRow(title = stringResource(R.string.usenet_sort_results), subtitle = null,
                    value = sortOptions.first { it.value == configuration.sort }.title, onClick = { picker = "sort" },
                    searchBinding = SettingsSearchBinding.Unsearchable("Control inside Usenet filters or priority dialog"))
            }
        }
        "resolution", "size", "age", "limit" -> {
            val key = picker
            val values = when (key) {
                "resolution" -> listOf(0, 480, 720, 1080, 2160)
                "size" -> listOf(0, 5, 10, 20, 40, 80, 120, 200)
                "age" -> listOf(0, 30, 90, 365, 1000, 3000, 5000)
                else -> listOf(UsenetSourceConfiguration.UNLIMITED_RESULTS, 10, 25, 50, 100, 200,
                    UsenetSourceConfiguration.MAX_LISTED_RESULTS)
            }
            val title = stringResource(when (key) {
                "resolution" -> R.string.usenet_min_resolution
                "size" -> R.string.usenet_max_size
                "age" -> R.string.usenet_max_age
                else -> R.string.usenet_result_limit
            })
            val selected = when (key) {
                "resolution" -> configuration.minResolution
                "size" -> configuration.maxSizeGb
                "age" -> configuration.maxAgeDays
                else -> configuration.maxResults
            }
            SettingsSingleChoiceDialog(title = title,
                options = values.map { SettingsPickerOption(it, if (it == 0) unlimited else it.toString()) },
                selectedValue = selected, onOptionSelected = {
                    update(when (key) {
                        "resolution" -> configuration.copy(minResolution = it)
                        "size" -> configuration.copy(maxSizeGb = it)
                        "age" -> configuration.copy(maxAgeDays = it)
                        else -> configuration.copy(maxResults = it)
                    }); picker = if (key == "limit") null else "filters"
                }, onDismiss = { picker = if (key == "limit") null else "filters" })
        }
        "provider", "indexer" -> {
            val isProvider = picker == "provider"
            val providerItem = configuration.providers.find { it.id == selectedId }
            val indexerItem = configuration.indexers.find { it.id == selectedId }
            val enabled = providerItem?.enabled ?: indexerItem?.enabled ?: false
            val position = if (isProvider) configuration.providers.indexOf(providerItem) else configuration.indexers.indexOf(indexerItem)
            val priorities = if (isProvider) configuration.providers.map { it.priority } else configuration.indexers.map { it.priority }
            val priority = priorities.getOrNull(position)
            NuvioDialog(title = providerItem?.name ?: indexerItem?.name.orEmpty(), onDismiss = { picker = null }) {
                SettingsActionRow(title = stringResource(R.string.usenet_source_edit), subtitle = null, onClick = {
                    if (isProvider) provider = providerItem else indexer = indexerItem
                    picker = null
                }, searchBinding = SettingsSearchBinding.Unsearchable("Per-source action inside Usenet source dialog"))
                SettingsActionRow(title = stringResource(R.string.usenet_priority), subtitle = null,
                    value = priority?.let { priorityLabel(it) }, onClick = {
                        picker = if (isProvider) "providerPriority" else "indexerPriority"
                    }, searchBinding = SettingsSearchBinding.Unsearchable("Per-source action inside Usenet source dialog"))
                if (providerItem != null && tuneProvider != null) {
                    SettingsActionRow(title = stringResource(R.string.usenet_provider_tune),
                        subtitle = stringResource(R.string.usenet_provider_tune_description), onClick = {
                            tuneProvider(providerItem)
                            picker = null
                        }, searchBinding = SettingsSearchBinding.Unsearchable("Per-source action inside Usenet source dialog"))
                }
                SettingsToggleRow(title = stringResource(R.string.usenet_source_enabled), subtitle = null, checked = enabled, onToggle = {
                    if (isProvider) update(configuration.copy(providers = configuration.providers.map {
                        if (it.id == selectedId) it.copy(enabled = !it.enabled) else it
                    })) else update(configuration.copy(indexers = configuration.indexers.map {
                        if (it.id == selectedId) it.copy(enabled = !it.enabled) else it
                    }))
                    picker = null
                }, searchBinding = SettingsSearchBinding.Unsearchable("Per-source action inside Usenet source dialog"))
                fun move(delta: Int) {
                    if (isProvider) update(configuration.copy(providers = configuration.providers.moved(position, delta)))
                    else update(configuration.copy(indexers = configuration.indexers.moved(position, delta)))
                    picker = null
                }
                // Order only matters within a priority; the list stays sorted by priority.
                if (priority != null && priorities.getOrNull(position - 1) == priority) {
                    SettingsActionRow(title = stringResource(R.string.usenet_move_up), subtitle = null, onClick = { move(-1) },
                        searchBinding = SettingsSearchBinding.Unsearchable("Per-source action inside Usenet source dialog"))
                }
                if (priority != null && priorities.getOrNull(position + 1) == priority) {
                    SettingsActionRow(title = stringResource(R.string.usenet_move_down), subtitle = null, onClick = { move(1) },
                        searchBinding = SettingsSearchBinding.Unsearchable("Per-source action inside Usenet source dialog"))
                }
                SettingsActionRow(title = stringResource(R.string.usenet_source_delete), subtitle = null, onClick = {
                    picker = if (isProvider) "deleteProvider" else "deleteIndexer"
                }, searchBinding = SettingsSearchBinding.Unsearchable("Per-source action inside Usenet source dialog"))
            }
        }
        "providerPriority", "indexerPriority" -> {
            val isProvider = picker == "providerPriority"
            val current = (if (isProvider) configuration.providers.find { it.id == selectedId }?.priority
                else configuration.indexers.find { it.id == selectedId }?.priority) ?: USENET_PRIORITIES.first
            SettingsSingleChoiceDialog(title = stringResource(R.string.usenet_priority),
                subtitle = stringResource(if (isProvider) R.string.usenet_provider_priority_hint else R.string.usenet_indexer_priority_hint),
                options = USENET_PRIORITIES.map { SettingsPickerOption(it, priorityLabel(it)) },
                selectedValue = current, onOptionSelected = { value ->
                    if (isProvider) update(configuration.copy(providers = configuration.providers.map {
                        if (it.id == selectedId) it.copy(priority = value) else it
                    })) else update(configuration.copy(indexers = configuration.indexers.map {
                        if (it.id == selectedId) it.copy(priority = value) else it
                    }))
                    picker = null
                }, onDismiss = { picker = null })
        }
        "deleteProvider", "deleteIndexer" -> NuvioDialog(title = stringResource(R.string.usenet_source_delete),
            subtitle = stringResource(R.string.usenet_delete_confirm), onDismiss = { picker = null }) {
            SettingsDialogActionRow {
                SettingsDialogActionButton(text = stringResource(R.string.action_cancel), onClick = { picker = null })
                SettingsDialogActionButton(text = stringResource(R.string.usenet_source_delete), onClick = {
                    if (picker == "deleteProvider") update(configuration.copy(providers = configuration.providers.filterNot { it.id == selectedId }))
                    else update(configuration.copy(indexers = configuration.indexers.filterNot { it.id == selectedId }))
                    picker = null
                })
            }
        }
    }
    if (notice) BuiltInUsenetNoticeDialog(onTurnOn = {
        update(configuration.copy(enabled = true, firstUseAccepted = true)); notice = false
    }, onDismiss = { notice = false })
    provider?.let { item -> ProviderEditor(item, isNew = configuration.providers.none { it.id == item.id },
        testProvider, onDismiss = { provider = null },
        onSetUpFromPhone = setUpFromPhone?.let { start -> {
            provider = null; phoneEntry = addProviderRow; start(UsenetSourcesConfigServer.ADD_PROVIDER)
        } }, onSave = {
        update(configuration.copy(providers = configuration.providers.replaceOrAdd(it) { p -> p.id }))
        provider = null
    }) }
    indexer?.let { item -> IndexerEditor(item, isNew = configuration.indexers.none { it.id == item.id },
        testIndexer, globalSearchAgent, globalDownloadAgent, onDismiss = { indexer = null },
        onSetUpFromPhone = setUpFromPhone?.let { start -> {
            indexer = null; phoneEntry = addIndexerRow; start(UsenetSourcesConfigServer.ADD_INDEXER)
        } }, onSave = {
        update(configuration.copy(indexers = configuration.indexers.replaceOrAdd(it) { p -> p.id })); indexer = null
    }) }
}

/** How many sources a section holds and how many of them are switched on. */
@Composable
private fun sourcesSummary(count: Int, enabled: Int, @PluralsRes plural: Int): String =
    if (count == 0) stringResource(R.string.usenet_section_none)
    else stringResource(R.string.usenet_section_enabled_count, pluralStringResource(plural, count, count), enabled)

private fun <T> List<T>.moved(position: Int, delta: Int): List<T> = toMutableList().apply {
    val item = removeAt(position); add(position + delta, item)
}

/**
 * A pause wins over an older failure: it is what currently keeps the indexer out of searches.
 * Without either, what the indexer last reported left for today.
 */
@Composable
private fun indexerStatusLabel(status: IndexerStatus?, now: Long): String? {
    if (status == null) return null
    if (status.pausedUntil > now) {
        return stringResource(R.string.usenet_indexer_paused,
            DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(status.pausedUntil)))
    }
    return when (status.problem) {
        IndexerProblem.AUTH -> stringResource(R.string.usenet_indexer_problem_auth)
        IndexerProblem.UNREACHABLE -> stringResource(R.string.usenet_indexer_problem_unreachable)
        IndexerProblem.RESPONSE -> stringResource(R.string.usenet_indexer_problem_response)
        null -> {
            val resources = LocalContext.current.resources
            listOfNotNull(
                status.apiHitsLeft?.let { resources.getQuantityString(R.plurals.usenet_indexer_api_hits_left, it, it) },
                status.grabsLeft?.let { resources.getQuantityString(R.plurals.usenet_indexer_grabs_left, it, it) }
            ).takeIf { it.isNotEmpty() }?.let {
                stringResource(R.string.usenet_indexer_left_as_of, it.joinToString(", "),
                    DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(status.leftAt)))
            }
        }
    }
}

@Composable
private fun priorityLabel(priority: Int) = when (priority) {
    USENET_PRIORITIES.first -> stringResource(R.string.usenet_priority_highest, priority)
    USENET_PRIORITIES.last -> stringResource(R.string.usenet_priority_lowest, priority)
    else -> priority.toString()
}

@Composable
private fun ProviderEditor(item: UsenetProvider, isNew: Boolean, test: suspend (UsenetProvider) -> ProviderTestResult?,
    onDismiss: () -> Unit, onSetUpFromPhone: (() -> Unit)?, onSave: (UsenetProvider) -> Unit) {
    var name by remember { mutableStateOf(item.name) }
    var host by remember { mutableStateOf(item.host) }
    var port by remember { mutableStateOf(item.port.toString()) }
    var connections by remember { mutableStateOf(item.connections.toString()) }
    var username by remember { mutableStateOf(item.username) }
    var password by remember { mutableStateOf(item.password) }
    var tls by remember { mutableStateOf(item.tls) }
    var error by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    // Keyed by the tested values, so editing any field clears a stale result.
    var tested by remember { mutableStateOf<Pair<UsenetProvider, ProviderTestResult>?>(null) }
    val scope = rememberCoroutineScope()
    fun value() = item.copy(name = name.trim(), host = host.trim(), port = port.toIntOrNull() ?: 0,
        connections = connections.toIntOrNull() ?: 0, tls = tls, username = username, password = password)
    NuvioDialog(title = stringResource(if (isNew) R.string.usenet_add_provider else R.string.usenet_edit_provider), onDismiss = onDismiss) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (isNew && onSetUpFromPhone != null) PhoneSetupRow(onSetUpFromPhone)
            SourceField(stringResource(R.string.usenet_source_name), name, { name = it })
            SourceField(stringResource(R.string.usenet_provider_host), host, { host = it })
            SourceField(stringResource(R.string.usenet_provider_port), port, { port = it }, numeric = true)
            SettingsToggleRow(title = stringResource(R.string.usenet_provider_tls), subtitle = null, checked = tls, onToggle = {
                tls = !tls
                if (port == "119" || port == "563") port = if (tls) "563" else "119"
            }, searchBinding = SettingsSearchBinding.Unsearchable("Field inside Usenet source editor dialog"))
            SourceField(stringResource(R.string.usenet_provider_username), username, { username = it })
            SourceField(stringResource(R.string.usenet_provider_password), password, { password = it }, secret = true)
            SourceField(stringResource(R.string.usenet_provider_connections), connections, { connections = it }, numeric = true)
        }
        // Outside the scrolling fields, so messages are visible next to the buttons.
        if (error) Text(stringResource(R.string.usenet_provider_invalid), color = NuvioTheme.colors.TextSecondary)
        val result = tested?.takeIf { it.first == value() }?.second
        if (testing || result != null) Text(stringResource(
            result?.messageRes(anonymous = username.isEmpty() && password.isEmpty()) ?: R.string.usenet_provider_test_running
        ), color = NuvioTheme.colors.TextSecondary)
        SettingsDialogActionRow {
            SettingsDialogActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss)
            SettingsDialogActionButton(text = stringResource(R.string.usenet_provider_test), enabled = !testing, onClick = {
                val value = value()
                scope.launch {
                    testing = true
                    tested = null
                    val outcome = test(value)
                    if (outcome == null) error = true else tested = value to outcome
                    testing = false
                }
            })
            SettingsDialogActionButton(text = stringResource(R.string.action_save), primary = true, onClick = {
                val value = value()
                if (runCatching { value.validate() }.isSuccess) onSave(value) else error = true
            })
        }
    }
}

@Composable
private fun IndexerEditor(item: UsenetIndexer, isNew: Boolean, test: suspend (UsenetIndexer) -> Boolean,
    globalSearchAgent: String, globalDownloadAgent: String,
    onDismiss: () -> Unit, onSetUpFromPhone: (() -> Unit)?, onSave: (UsenetIndexer) -> Unit) {
    var name by remember { mutableStateOf(item.name) }
    var url by remember { mutableStateOf(item.apiUrl) }
    var path by remember { mutableStateOf(item.apiPath) }
    var key by remember { mutableStateOf(item.apiKey) }
    var fetchLimit by remember { mutableStateOf(item.fetchResultsLimit) }
    var searchAgent by remember { mutableStateOf(item.searchUserAgent) }
    var downloadAgent by remember { mutableStateOf(item.downloadUserAgent) }
    var movieCategories by remember { mutableStateOf(item.movieCategories) }
    var tvCategories by remember { mutableStateOf(item.tvCategories) }
    var timeout by remember { mutableStateOf(item.timeoutSeconds) }
    var choosingFetchLimit by remember { mutableStateOf(false) }
    var searchMode by remember { mutableStateOf(item.searchMode) }
    var advancedExpanded by remember { mutableStateOf(false) }
    var rejectConflictingIds by remember { mutableStateOf(item.rejectConflictingIds) }
    var strictTitleMatching by remember { mutableStateOf(item.strictTitleMatching) }
    var choosingMode by remember { mutableStateOf(false) }
    val modes = listOf(
        SettingsPickerOption(UsenetSearchMode.AUTO, stringResource(R.string.usenet_search_auto)),
        SettingsPickerOption(UsenetSearchMode.FORCED_QUERY, stringResource(R.string.usenet_search_forced_query)),
        SettingsPickerOption(UsenetSearchMode.BOTH, stringResource(R.string.usenet_search_both))
    )
    // The setting a nested dialog edits: "searchAgent", "downloadAgent" or "timeout".
    var editing by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<Int?>(null) }
    var testing by remember { mutableStateOf(false) }
    // Keyed by the tested values, so a result that arrives after an edit is not shown for the new values.
    var tested by remember { mutableStateOf<Pair<UsenetIndexer, Boolean>?>(null) }
    val scope = rememberCoroutineScope()
    fun value() = item.copy(name = name.trim(), apiUrl = url.trim(), apiPath = path.trim(), apiKey = key.trim(),
        fetchResultsLimit = fetchLimit, searchMode = searchMode, strictTitleMatching = strictTitleMatching,
        rejectConflictingIds = rejectConflictingIds, searchUserAgent = searchAgent.trim(), downloadUserAgent = downloadAgent.trim(),
        movieCategories = UsenetIndexer.normalizedCategories(movieCategories),
        tvCategories = UsenetIndexer.normalizedCategories(tvCategories), timeoutSeconds = timeout)
    /** The message for what [value] gets wrong, or null when it can be saved. */
    fun problem(value: UsenetIndexer): Int? = when {
        runCatching { value.validate() }.isSuccess -> null
        !UsenetIndexer.isValidCategories(value.movieCategories) || !UsenetIndexer.isValidCategories(value.tvCategories) ->
            R.string.usenet_indexer_categories_invalid
        else -> R.string.usenet_indexer_invalid
    }
    val fetchOptions = listOf(
        SettingsPickerOption(-1, stringResource(R.string.usenet_fetch_default)),
        SettingsPickerOption(0, stringResource(R.string.usenet_fetch_unlimited))
    ) + UsenetSourceConfiguration.INDEXER_RESULT_CHOICES.map { SettingsPickerOption(it, it.toString()) }
    val timeoutOptions = listOf(SettingsPickerOption(-1,
        stringResource(R.string.usenet_indexer_timeout_default, UsenetIndexer.DEFAULT_TIMEOUT_SECONDS))) +
        (UsenetIndexer.TIMEOUT_CHOICES + listOfNotNull(timeout)).distinct().sorted()
            .map { SettingsPickerOption(it, stringResource(R.string.usenet_seconds, it)) }
    if (choosingFetchLimit) {
        SettingsSingleChoiceDialog(title = stringResource(R.string.usenet_fetch_limit),
            subtitle = stringResource(R.string.usenet_fetch_limit_description), options = fetchOptions,
            selectedValue = fetchLimit ?: -1,
            onOptionSelected = { fetchLimit = it.takeUnless { value -> value == -1 }; choosingFetchLimit = false },
            onDismiss = { choosingFetchLimit = false })
        return
    }
    if (choosingMode) {
        SettingsSingleChoiceDialog(title = stringResource(R.string.usenet_search_mode),
            subtitle = stringResource(R.string.usenet_search_mode_hint), options = modes, selectedValue = searchMode,
            onOptionSelected = { searchMode = it; choosingMode = false }, onDismiss = { choosingMode = false })
        return
    }
    when (editing) {
        "searchAgent" -> {
            UserAgentEditor(title = stringResource(R.string.usenet_search_user_agent),
                description = stringResource(R.string.usenet_indexer_search_user_agent_description),
                agent = searchAgent.ifBlank { globalSearchAgent },
                resetLabel = stringResource(R.string.usenet_user_agent_use_global),
                // The global one, saved unchanged, keeps following the global setting.
                update = { searchAgent = it.takeUnless { agent -> agent == globalSearchAgent }.orEmpty() },
                onDismiss = { editing = null })
            return
        }
        "downloadAgent" -> {
            UserAgentEditor(title = stringResource(R.string.usenet_download_user_agent),
                description = stringResource(R.string.usenet_indexer_download_user_agent_description),
                agent = downloadAgent.ifBlank { globalDownloadAgent },
                resetLabel = stringResource(R.string.usenet_user_agent_use_global),
                update = { downloadAgent = it.takeUnless { agent -> agent == globalDownloadAgent }.orEmpty() },
                onDismiss = { editing = null })
            return
        }
        "timeout" -> {
            SettingsSingleChoiceDialog(title = stringResource(R.string.usenet_indexer_timeout),
                subtitle = stringResource(R.string.usenet_indexer_timeout_description), options = timeoutOptions,
                selectedValue = timeout ?: -1,
                onOptionSelected = { timeout = it.takeUnless { value -> value == -1 }; editing = null },
                onDismiss = { editing = null })
            return
        }
    }
    val searchAgentLabel = searchAgent.ifBlank { stringResource(R.string.usenet_user_agent_global, globalSearchAgent) }
    val downloadAgentLabel = downloadAgent.ifBlank { stringResource(R.string.usenet_user_agent_global, globalDownloadAgent) }
    NuvioDialog(title = stringResource(if (isNew) R.string.usenet_add_indexer else R.string.usenet_edit_indexer), subtitle = stringResource(R.string.usenet_indexer_hint), onDismiss = onDismiss) {
        // Scrolls, so the buttons below stay on screen.
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (isNew && onSetUpFromPhone != null) PhoneSetupRow(onSetUpFromPhone)
            SourceField(stringResource(R.string.usenet_source_name), name, { name = it })
            SourceField(stringResource(R.string.usenet_indexer_url), url, { url = it })
            SourceField(stringResource(R.string.usenet_indexer_api_path), path, { path = it })
            SourceField(stringResource(R.string.usenet_indexer_key), key, { key = it }, secret = true)
            SettingsActionRow(title = stringResource(R.string.usenet_fetch_limit),
                subtitle = stringResource(R.string.usenet_fetch_limit_description),
                value = fetchOptions.firstOrNull { it.value == (fetchLimit ?: -1) }?.title ?: fetchLimit.toString(),
                onClick = { choosingFetchLimit = true },
                searchBinding = SettingsSearchBinding.Unsearchable("Field inside Usenet source editor dialog"))
            SettingsActionRow(title = stringResource(R.string.usenet_search_mode), subtitle = null,
                value = modes.first { it.value == searchMode }.title, onClick = { choosingMode = true },
                searchBinding = SettingsSearchBinding.Unsearchable("Field inside Usenet source editor dialog"))
            SettingsCollapsibleSection(title = stringResource(R.string.settings_advanced),
                description = stringResource(R.string.usenet_indexer_advanced_description), expanded = advancedExpanded,
                onToggle = { advancedExpanded = !advancedExpanded }) {
                SettingsToggleRow(title = stringResource(R.string.usenet_reject_conflicting_ids),
                    subtitle = stringResource(R.string.usenet_reject_conflicting_ids_hint), checked = rejectConflictingIds,
                    onToggle = { rejectConflictingIds = !rejectConflictingIds },
                    searchBinding = SettingsSearchBinding.Unsearchable("Field inside Usenet source editor dialog"))
                SettingsToggleRow(title = stringResource(R.string.usenet_strict_title_matching),
                    subtitle = stringResource(R.string.usenet_strict_title_matching_hint), checked = strictTitleMatching,
                    onToggle = { strictTitleMatching = !strictTitleMatching },
                    searchBinding = SettingsSearchBinding.Unsearchable("Field inside Usenet source editor dialog"))
                SourceField(stringResource(R.string.usenet_indexer_movie_categories), movieCategories,
                    { movieCategories = it; error = null })
                SourceField(stringResource(R.string.usenet_indexer_tv_categories), tvCategories, { tvCategories = it; error = null })
                Text(stringResource(R.string.usenet_indexer_categories_hint, UsenetIndexer.DEFAULT_MOVIE_CATEGORIES,
                    UsenetIndexer.DEFAULT_TV_CATEGORIES), style = MaterialTheme.typography.bodySmall, color = NuvioTheme.colors.TextSecondary)
                SettingsActionRow(title = stringResource(R.string.usenet_indexer_timeout),
                    subtitle = stringResource(R.string.usenet_indexer_timeout_description),
                    value = timeoutOptions.first { it.value == (timeout ?: -1) }.title, onClick = { editing = "timeout" },
                    searchBinding = SettingsSearchBinding.Unsearchable("Field inside Usenet source editor dialog"))
                SettingsActionRow(title = stringResource(R.string.usenet_search_user_agent),
                    subtitle = stringResource(R.string.usenet_indexer_search_user_agent_description),
                    value = searchAgentLabel, onClick = { editing = "searchAgent" },
                    searchBinding = SettingsSearchBinding.Unsearchable("Field inside Usenet source editor dialog"))
                SettingsActionRow(title = stringResource(R.string.usenet_download_user_agent),
                    subtitle = stringResource(R.string.usenet_indexer_download_user_agent_description),
                    value = downloadAgentLabel, onClick = { editing = "downloadAgent" },
                    searchBinding = SettingsSearchBinding.Unsearchable("Field inside Usenet source editor dialog"))
            }
        }
        error?.let { Text(stringResource(it), color = NuvioTheme.colors.TextSecondary) }
        val result = tested?.takeIf { it.first == value() }?.second
        if (testing || result != null) Text(stringResource(when {
            testing -> R.string.usenet_test_running
            result == true -> R.string.usenet_test_success
            else -> R.string.usenet_test_failed
        }), color = NuvioTheme.colors.TextSecondary)
        SettingsDialogActionRow {
            SettingsDialogActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss)
            SettingsDialogActionButton(text = stringResource(R.string.usenet_test_indexer), enabled = !testing, onClick = {
                val value = value()
                scope.launch { testing = true; tested = null; tested = value to test(value); testing = false }
            })
            SettingsDialogActionButton(text = stringResource(R.string.action_save), primary = true, onClick = {
                val value = value()
                error = problem(value)
                // Categories are edited under Advanced: open it so the field at fault shows.
                if (error == R.string.usenet_indexer_categories_invalid) advancedExpanded = true
                if (error == null) onSave(value)
            })
        }
    }
}

@Composable
private fun AddonNameFormatEditor(
    format: String,
    exampleCustomName: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit
) {
    var draft by remember { mutableStateOf(format) }
    var choosingVariable by remember { mutableStateOf(false) }
    if (choosingVariable) {
        val options = UsenetIndexerVariable.entries.map { variable ->
            SettingsPickerOption(
                value = variable.token,
                title = variable.token,
                description = stringResource(variable.descriptionRes)
            )
        }
        SettingsSingleChoiceDialog(
            title = stringResource(R.string.usenet_addon_name_insert_variable),
            options = options,
            selectedValue = "",
            onOptionSelected = { token ->
                draft = "${draft.trimEnd()} $token".trimStart()
                choosingVariable = false
            },
            onDismiss = { choosingVariable = false }
        )
        return
    }
    val example = usenetIndexerPreviewMetadata(stringResource(R.string.usenet_indexer_example_tagline))
    NuvioDialog(
        title = stringResource(R.string.usenet_addon_name_format),
        subtitle = stringResource(R.string.usenet_addon_name_format_hint),
        onDismiss = onDismiss
    ) {
        SourceField(stringResource(R.string.usenet_addon_name_template), draft, { draft = it })
        Text(
            text = stringResource(R.string.usenet_addon_name_preview, formatUsenetAddonName(draft, exampleCustomName, example)),
            style = MaterialTheme.typography.bodyMedium,
            color = NuvioTheme.colors.TextSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        SettingsDialogActionRow {
            SettingsDialogActionButton(
                text = stringResource(R.string.usenet_addon_name_insert_variable),
                onClick = { choosingVariable = true }
            )
            SettingsDialogActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss)
            SettingsDialogActionButton(text = stringResource(R.string.action_save), primary = true, onClick = {
                onSave(normalizeUsenetAddonNameFormat(draft))
            })
        }
    }
}

@Composable
private fun PhoneSetupRow(onClick: () -> Unit) = SettingsActionRow(title = stringResource(R.string.usenet_phone_setup),
    subtitle = stringResource(R.string.usenet_phone_setup_description), onClick = onClick,
    searchBinding = SettingsSearchBinding.Unsearchable("Phone setup action inside Usenet source dialog"))

@Composable
internal fun SourceField(label: String, value: String, changed: (String) -> Unit,
    secret: Boolean = false, numeric: Boolean = false) {
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = NuvioTheme.colors.TextSecondary)
        Card(onClick = { focus.requestFocus() }, modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.colors(containerColor = NuvioTheme.colors.Background,
                focusedContainerColor = NuvioTheme.colors.BackgroundElevated), scale = CardDefaults.scale(focusedScale = 1f)) {
            BasicTextField(value = value, onValueChange = changed, singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(12.dp).focusRequester(focus).testTag(label)
                    // A focused text field keeps the D-pad; without this a remote cannot reach the next field.
                    .onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (event.key) {
                            Key.DirectionDown -> focusManager.moveFocus(FocusDirection.Down)
                            Key.DirectionUp -> focusManager.moveFocus(FocusDirection.Up)
                            else -> false
                        }
                    },
                visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(keyboardType = when {
                    secret -> KeyboardType.Password
                    numeric -> KeyboardType.Number
                    else -> KeyboardType.Text
                }, imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = NuvioTheme.colors.TextPrimary,
                    textDirection = TextDirection.Content
                ),
                cursorBrush = SolidColor(NuvioTheme.colors.Primary))
        }
    }
}
