package com.nuvio.tv.ui.screens.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nuvio.tv.R
import com.nuvio.tv.core.usenet.UsenetFilterRules
import com.nuvio.tv.core.usenet.UsenetCriterion
import com.nuvio.tv.core.usenet.UsenetSourceConfiguration
import androidx.compose.ui.platform.LocalContext
import com.nuvio.tv.core.usenet.options
import com.nuvio.tv.core.usenet.titleRes
import com.nuvio.tv.ui.components.NuvioDialog

private enum class FilterField(val title: Int, val hint: Int) {
    REQUIRED(R.string.usenet_filter_required, R.string.usenet_filter_required_hint),
    EXCLUDED(R.string.usenet_filter_excluded, R.string.usenet_filter_excluded_hint),
    INCLUDED(R.string.usenet_filter_included, R.string.usenet_filter_included_hint),
    PREFERRED(R.string.usenet_filter_preferred, R.string.usenet_filter_preferred_hint);

    fun values(rules: UsenetFilterRules) = when (this) {
        REQUIRED -> rules.required
        EXCLUDED -> rules.excluded
        INCLUDED -> rules.included
        PREFERRED -> rules.preferred
    }

    fun update(rules: UsenetFilterRules, values: List<String>) = when (this) {
        REQUIRED -> rules.copy(required = values)
        EXCLUDED -> rules.copy(excluded = values)
        INCLUDED -> rules.copy(included = values)
        PREFERRED -> rules.copy(preferred = values)
    }
}

@Composable
internal fun UsenetFiltersDialog(config: UsenetSourceConfiguration, update: (UsenetSourceConfiguration) -> Unit,
    onDismiss: () -> Unit, limits: @Composable () -> Unit) {
    var category by remember { mutableStateOf<UsenetCriterion?>(null) }
    val key = category
    if (key != null) {
        val context = LocalContext.current
        val options = remember(key, config.indexers, context) { key.options(config, context::getString).map { SettingsPickerOption(it.value, it.title) } }
        FilterCategoryDialog(key, options, config.rules(key), { update(config.withRules(key, it)) }, { category = null })
        return
    }
    NuvioDialog(title = stringResource(R.string.usenet_filters), onDismiss = onDismiss) {
        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
            for (item in UsenetCriterion.entries.filter { it.categorical }) {
                when (item) {
                    UsenetCriterion.RESOLUTION -> SettingsSectionLabel(stringResource(R.string.usenet_filter_quality))
                    UsenetCriterion.AUDIO_LANGUAGE -> SettingsSectionLabel(stringResource(R.string.usenet_filter_languages))
                    UsenetCriterion.INDEXER -> SettingsSectionLabel(stringResource(R.string.usenet_filter_source))
                    else -> Unit
                }
                val rules = config.rules(item)
                val count = listOf(rules.required, rules.excluded, rules.included, rules.preferred).count { it.isNotEmpty() }
                SettingsActionRow(title = stringResource(item.titleRes), subtitle = null,
                    value = if (count == 0) null else stringResource(R.string.usenet_filter_configured, count),
                    enabled = item != UsenetCriterion.INDEXER || config.indexers.isNotEmpty(), onClick = { category = item },
                    searchBinding = SettingsSearchBinding.Unsearchable("Control inside Usenet filter or sort dialog"))
            }
            SettingsSectionLabel(stringResource(R.string.usenet_filter_limits))
            limits()
        }
    }
}

@Composable
private fun FilterCategoryDialog(key: UsenetCriterion, options: List<SettingsPickerOption<String>>,
    rules: UsenetFilterRules, onUpdate: (UsenetFilterRules) -> Unit, onDismiss: () -> Unit) {
    val title = stringResource(key.titleRes)
    val names = options.associate { it.value to it.title }
    var editing by remember { mutableStateOf<FilterField?>(null) }
    var ordering by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf<String?>(null) }
    fun hint(field: FilterField) = if (key.language && field == FilterField.EXCLUDED) R.string.usenet_languages_excluded_hint else field.hint
    val field = editing
    val language = moving
    when {
        field != null -> SettingsMultiChoiceDialog(
            title = stringResource(field.title), subtitle = stringResource(hint(field)), options = options,
            selectedValues = field.values(rules), preserveSelectionOrder = field == FilterField.PREFERRED,
            onValuesSelected = { onUpdate(field.update(rules, it)); editing = null },
            onDismiss = { editing = null }
        )
        language != null -> PositionDialog(names[language] ?: language, rules.preferred.map { names[it] ?: it },
            rules.preferred.indexOf(language), { position ->
                val reordered = move(rules.preferred, language, position)
                onUpdate(rules.copy(preferred = reordered))
                moving = null
                ordering = reordered.isNotEmpty()
            }, { moving = null })
        ordering -> SettingsSingleChoiceDialog(
            title = stringResource(R.string.usenet_language_order),
            options = rules.preferred.mapIndexed { index, code -> SettingsPickerOption(code, "${index + 1}. ${names[code] ?: code}") },
            selectedValue = rules.preferred.firstOrNull().orEmpty(),
            onOptionSelected = { moving = it }, onDismiss = { ordering = false }
        )
        else -> NuvioDialog(title = title, onDismiss = onDismiss) {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                for (entry in FilterField.entries) {
                    val values = entry.values(rules)
                    SettingsActionRow(title = stringResource(entry.title), subtitle = stringResource(hint(entry)),
                        value = values.joinToString(", ") { names[it] ?: it }.ifEmpty { stringResource(R.string.action_none) },
                        onClick = { editing = entry },
                        searchBinding = SettingsSearchBinding.Unsearchable("Control inside Usenet filter or sort dialog"))
                }
                SettingsActionRow(title = stringResource(R.string.usenet_language_order), subtitle = null,
                    enabled = rules.preferred.isNotEmpty(), onClick = { ordering = true },
                    searchBinding = SettingsSearchBinding.Unsearchable("Control inside Usenet filter or sort dialog"))
            }
        }
    }
}

private fun <T> move(values: List<T>, item: T, position: Int): List<T> = values.toMutableList().apply {
    remove(item)
    if (position >= 0) add(position, item)
}

@Composable
private fun PositionDialog(name: String, labels: List<String>, current: Int, onMove: (Int) -> Unit, onDismiss: () -> Unit) {
    SettingsSingleChoiceDialog(title = stringResource(R.string.usenet_language_position, name),
        options = labels.mapIndexed { index, label -> SettingsPickerOption(index, "${index + 1}. $label") } +
            SettingsPickerOption(-1, stringResource(R.string.cw_action_remove)),
        selectedValue = current, onOptionSelected = onMove, onDismiss = onDismiss)
}

@Composable
internal fun UsenetSortPriorityDialog(config: UsenetSourceConfiguration, update: (UsenetSourceConfiguration) -> Unit,
    onDismiss: () -> Unit, fallback: @Composable () -> Unit) {
    val order = config.effectivePriority
    var choosing by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf<UsenetCriterion?>(null) }
    val key = moving
    when {
        choosing -> SettingsMultiChoiceDialog(title = stringResource(R.string.usenet_sort_criteria),
            subtitle = stringResource(R.string.usenet_sort_criteria_hint),
            options = UsenetCriterion.entries.filter { !it.categorical || config.rules(it).preferred.isNotEmpty() || it in order }
                .map { SettingsPickerOption(it, stringResource(it.titleRes)) },
            selectedValues = order, preserveSelectionOrder = true,
            onValuesSelected = { update(config.copy(sortPriority = it)); choosing = false }, onDismiss = { choosing = false })
        key != null -> PositionDialog(stringResource(key.titleRes), order.map { stringResource(it.titleRes) }, order.indexOf(key),
            { position -> update(config.copy(sortPriority = move(order, key, position))); moving = null }, { moving = null })
        else -> NuvioDialog(title = stringResource(R.string.usenet_sort_priority), onDismiss = onDismiss) {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                SettingsActionRow(title = stringResource(R.string.usenet_sort_criteria),
                    subtitle = stringResource(R.string.usenet_sort_criteria_hint), onClick = { choosing = true },
                    searchBinding = SettingsSearchBinding.Unsearchable("Control inside Usenet filter or sort dialog"))
                for ((index, item) in order.withIndex()) {
                    SettingsActionRow(title = "${index + 1}. ${stringResource(item.titleRes)}", subtitle = null,
                        onClick = { moving = item },
                        searchBinding = SettingsSearchBinding.Unsearchable("Control inside Usenet filter or sort dialog"))
                }
                if (UsenetCriterion.SIZE in order) SettingsToggleRow(title = stringResource(R.string.usenet_sort_smallest),
                    subtitle = null, checked = config.smallestFirst, onToggle = { update(config.copy(smallestFirst = !config.smallestFirst)) },
                    searchBinding = SettingsSearchBinding.Unsearchable("Control inside Usenet filter or sort dialog"))
                if (UsenetCriterion.AGE in order) SettingsToggleRow(title = stringResource(R.string.usenet_sort_oldest),
                    subtitle = null, checked = config.oldestFirst, onToggle = { update(config.copy(oldestFirst = !config.oldestFirst)) },
                    searchBinding = SettingsSearchBinding.Unsearchable("Control inside Usenet filter or sort dialog"))
                SettingsSectionLabel(stringResource(R.string.usenet_sort_ties))
                fallback()
            }
        }
    }
}
