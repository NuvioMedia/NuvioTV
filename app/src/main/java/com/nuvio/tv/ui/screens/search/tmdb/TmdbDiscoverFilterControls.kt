@file:OptIn(ExperimentalTvMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)

package com.nuvio.tv.ui.screens.search.tmdb

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.TmdbDiscoverEntity
import com.nuvio.tv.domain.model.TmdbIncludeMode
import com.nuvio.tv.ui.components.LoadingIndicator
import com.nuvio.tv.ui.screens.collection.NuvioTextField
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import com.nuvio.tv.ui.theme.NuvioTheme

/* Building blocks of the TMDB Discover filter panel: collapsible sections and the chip pickers inside them. */

@Composable
internal fun Section(
    title: String,
    value: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    hint: String? = null,
    showHintWhenClosed: Boolean = false,
    focusRequester: FocusRequester? = null,
    content: @Composable () -> Unit
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
    ) {
        TmdbFilterSectionHeader(
            title = title,
            value = value,
            // Hints explain how to use a section, so they wait until it is open and keep the list short.
            hint = hint?.takeIf { expanded || showHintWhenClosed },
            expanded = expanded,
            onClick = onToggle,
            focusRequester = focusRequester
        )
        if (expanded) {
            Box(modifier = Modifier.padding(start = NuvioTheme.spacing.xs, bottom = NuvioTheme.spacing.xs)) {
                content()
            }
        }
    }
}

@Composable
internal fun ChipFlow(content: @Composable () -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md),
        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)
    ) {
        content()
    }
}

/**
 * Preset chips with a Custom chip at the end that opens [sliders] for any other value. The sliders open by
 * themselves when the current value is not one of the presets.
 */
@Composable
internal fun PresetGroup(
    title: String?,
    isCustom: Boolean,
    customLabel: String,
    chips: @Composable () -> Unit,
    sliders: @Composable (firstSliderModifier: Modifier) -> Unit
) {
    var showSliders by remember { mutableStateOf(isCustom) }
    var focusSlider by remember { mutableStateOf(false) }
    val sliderFocusRequester = remember { FocusRequester() }
    LaunchedEffect(focusSlider) {
        if (focusSlider) {
            sliderFocusRequester.requestFocusAfterFrames(1)
            focusSlider = false
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)) {
        if (title != null) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = NuvioTheme.colors.TextSecondary
            )
        }
        ChipFlow {
            chips()
            TmdbDiscoverChip(
                label = if (isCustom) customLabel else stringResource(R.string.tmdb_discover_custom),
                state = if (isCustom) TmdbChipState.ON else TmdbChipState.OFF,
                onClick = {
                    showSliders = !showSliders
                    if (showSliders) focusSlider = true
                }
            )
        }
        if (showSliders) sliders(Modifier.focusRequester(sliderFocusRequester))
    }
}

/**
 * One choice from a long list of codes, such as languages: [common] ones first, then the rest of [all] in
 * alphabetical order, a page at a time, with a box to search the whole list by name.
 */
@Composable
internal fun ChoiceListSection(
    title: String,
    common: List<String>,
    all: List<String>,
    selected: String?,
    label: (String) -> String,
    expanded: Boolean,
    onToggle: () -> Unit,
    onSelect: (String?) -> Unit
) {
    Section(
        title = title,
        value = selected?.let(label) ?: stringResource(R.string.tmdb_discover_any),
        expanded = expanded,
        onToggle = onToggle
    ) {
        val anyKey = ""
        val ordered = remember(common, all) {
            listOf(anyKey) + common + (all - common.toSet()).sortedBy { label(it).lowercase() }
        }
        var query by remember { mutableStateOf("") }
        fun chipLabel(code: String) = if (code == anyKey) null else label(code)

        Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)) {
            PagedChips(
                items = ordered,
                key = { it },
                isPicked = { it == (selected ?: anyKey) }
            ) { code, chipModifier ->
                TmdbDiscoverChip(
                    label = chipLabel(code) ?: stringResource(R.string.tmdb_discover_any),
                    state = if (code == (selected ?: anyKey)) TmdbChipState.ON else TmdbChipState.OFF,
                    modifier = chipModifier,
                    onClick = { onSelect(code.takeIf { it != anyKey }) }
                )
            }

            NuvioTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = stringResource(R.string.tmdb_discover_search_more_placeholder)
            )

            val search = query.trim()
            if (search.length >= 2) {
                val matches = remember(search, ordered) {
                    ordered.filter { code ->
                        code != anyKey && (label(code).contains(search, ignoreCase = true) || code.equals(search, ignoreCase = true))
                    }.take(SuggestionPageSize)
                }
                if (matches.isEmpty()) {
                    Text(
                        text = stringResource(R.string.tmdb_discover_search_no_results),
                        style = MaterialTheme.typography.bodySmall,
                        color = NuvioTheme.colors.TextTertiary
                    )
                } else {
                    ChipFlow {
                        matches.forEach { code ->
                            TmdbDiscoverChip(
                                label = label(code),
                                state = if (code == selected) TmdbChipState.ON else TmdbChipState.OFF,
                                onClick = { onSelect(code) }
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Picker for TMDB companies, people and keywords. Ready-made [suggestions] come first, in pages, and are
 * marked where they stand, so the cursor never loses its place: pressing one cycles include, exclude (when
 * allowed) and off. Picks found through search show above them; the search box is always there.
 */
@Composable
internal fun EntitySection(
    title: String,
    hint: String,
    selected: List<TmdbDiscoverEntity>,
    allowExclude: Boolean,
    expanded: Boolean,
    suggestions: List<TmdbDiscoverEntity> = emptyList(),
    showPhotos: Boolean = false,
    onToggle: () -> Unit,
    uiState: TmdbDiscoverUiState,
    onQueryChange: (String) -> Unit,
    onSelectedChange: (List<TmdbDiscoverEntity>) -> Unit
) {
    val headerFocusRequester = remember { FocusRequester() }
    var refocusHeader by remember { mutableStateOf(false) }

    LaunchedEffect(refocusHeader) {
        if (refocusHeader) {
            headerFocusRequester.requestFocusAfterFrames(1)
            refocusHeader = false
        }
    }

    fun avatarOf(entity: TmdbDiscoverEntity): TmdbChipAvatar? =
        if (showPhotos) TmdbChipAvatar(entity.name, entity.imagePath) else null

    fun stateOf(entity: TmdbDiscoverEntity): TmdbChipState =
        when (selected.firstOrNull { it.id == entity.id }?.mode) {
            TmdbIncludeMode.INCLUDE -> TmdbChipState.ON
            TmdbIncludeMode.EXCLUDE -> TmdbChipState.EXCLUDED
            null -> TmdbChipState.OFF
        }

    fun cycle(entity: TmdbDiscoverEntity) {
        val current = selected.firstOrNull { it.id == entity.id }
        val next = when {
            current == null -> selected + entity.copy(mode = TmdbIncludeMode.INCLUDE)
            allowExclude && current.mode == TmdbIncludeMode.INCLUDE ->
                selected.map { if (it.id == entity.id) it.copy(mode = TmdbIncludeMode.EXCLUDE) else it }
            else -> selected.filterNot { it.id == entity.id }
        }
        onSelectedChange(next)
    }

    Section(
        title = title,
        value = selected.joinToString(", ") { it.displayLabel().substringBefore(" · ") }
            .ifEmpty { stringResource(R.string.tmdb_discover_any) },
        hint = hint,
        expanded = expanded,
        onToggle = onToggle,
        focusRequester = headerFocusRequester
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)) {
            val suggestionIds = suggestions.map { it.id }.toSet()
            val otherPicks = selected.filterNot { it.id in suggestionIds }
            if (otherPicks.isNotEmpty()) {
                ChipFlow {
                    otherPicks.forEach { entity ->
                        TmdbDiscoverChip(
                            label = entity.name,
                            state = stateOf(entity),
                            avatar = avatarOf(entity),
                            onClick = {
                                // Its last press removes the chip, so hand focus back to the header.
                                val removes = !allowExclude || entity.mode == TmdbIncludeMode.EXCLUDE
                                cycle(entity)
                                if (removes) refocusHeader = true
                            }
                        )
                    }
                }
            }

            if (suggestions.isNotEmpty()) {
                PagedChips(
                    items = suggestions,
                    key = { it.id },
                    isPicked = { entity -> selected.any { it.id == entity.id } }
                ) { entity, chipModifier ->
                    TmdbDiscoverChip(
                        label = entity.name,
                        state = stateOf(entity),
                        modifier = chipModifier,
                        avatar = avatarOf(entity),
                        onClick = { cycle(entity) }
                    )
                }
            }

            NuvioTextField(
                value = uiState.entitySearchQuery,
                onValueChange = onQueryChange,
                modifier = Modifier.fillMaxWidth(),
                placeholder = stringResource(
                    if (suggestions.isNotEmpty()) R.string.tmdb_discover_search_more_placeholder
                    else R.string.tmdb_discover_search_placeholder
                )
            )

            when {
                uiState.entitySearchLoading -> Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    LoadingIndicator()
                }
                uiState.entitySearchQuery.trim().length >= 2 && uiState.entitySearchResults.isEmpty() -> Text(
                    text = stringResource(R.string.tmdb_discover_search_no_results),
                    style = MaterialTheme.typography.bodySmall,
                    color = NuvioTheme.colors.TextTertiary
                )
                uiState.entitySearchResults.isNotEmpty() -> ChipFlow {
                    // Results stay put and show their state, so picking one keeps the cursor on it.
                    uiState.entitySearchResults.forEach { entity ->
                        TmdbDiscoverChip(
                            label = entity.name,
                            state = stateOf(entity),
                            avatar = avatarOf(entity),
                            onClick = { cycle(entity) }
                        )
                    }
                }
            }
        }
    }
}

/**
 * Chips shown a page at a time: [SuggestionPageSize] at first, then a Show more chip adds the next page and
 * moves the cursor to its first new chip. Picked items go first, in the order they had when the list opened,
 * so nothing jumps around while the user is pressing chips.
 */
@Composable
internal fun <T> PagedChips(
    items: List<T>,
    key: (T) -> Any,
    isPicked: (T) -> Boolean,
    chip: @Composable (item: T, modifier: Modifier) -> Unit
) {
    val ids = items.map(key)
    val ordered = remember(ids) {
        val (picked, rest) = items.partition(isPicked)
        picked + rest
    }
    var visibleCount by remember(ids) { mutableIntStateOf(SuggestionPageSize) }
    var focusIndex by remember(ids) { mutableStateOf<Int?>(null) }
    val firstNewFocusRequester = remember { FocusRequester() }

    LaunchedEffect(focusIndex) {
        if (focusIndex != null) {
            firstNewFocusRequester.requestFocusAfterFrames(1)
        }
    }

    val hasMore = ordered.size > visibleCount
    val showMoreFocusRequester = remember { FocusRequester() }
    Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)) {
        // The D-pad moves by position, so from a chip on the right Down would skip the Show more chip on the
        // left and land on whatever is wide below it. Leaving the chips downwards always goes to Show more.
        Box(
            modifier = Modifier
                .focusProperties {
                    onExit = {
                        if (hasMore && requestedFocusDirection == FocusDirection.Down) {
                            runCatching { showMoreFocusRequester.requestFocus() }
                        }
                    }
                }
                .focusGroup()
        ) {
            ChipFlow {
                ordered.take(visibleCount).forEachIndexed { index, item ->
                    chip(item, if (index == focusIndex) Modifier.focusRequester(firstNewFocusRequester) else Modifier)
                }
            }
        }
        if (hasMore) {
            TmdbDiscoverButton(
                label = stringResource(R.string.tmdb_discover_show_more),
                leadingIcon = Icons.Default.Add,
                focusRequester = showMoreFocusRequester,
                onClick = {
                    focusIndex = visibleCount
                    visibleCount += SuggestionPageSize
                }
            )
        }
    }
}

/** How many suggestion chips show before, and with each press of, Show more. */
internal const val SuggestionPageSize = 12
