package com.nuvio.tv.ui.screens.collection

import com.nuvio.tv.ui.theme.NuvioTheme

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.TextStyle
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.trakt.TraktPublicListSearchResult
import com.nuvio.tv.domain.model.TmdbCollectionMediaType
import com.nuvio.tv.ui.pointer.pointerVerticalDragScroll
import com.nuvio.tv.ui.screens.settings.SettingsVerticalScrollIndicators

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun TraktSourcePickerContent(
    uiState: CollectionEditorUiState,
    isEditing: Boolean,
    onInputChange: (String) -> Unit,
    onTitleChange: (String) -> Unit,
    onMediaTypeChange: (TmdbCollectionMediaType) -> Unit,
    onMediaBothChange: (Boolean) -> Unit,
    onSortChange: (String) -> Unit,
    onSortHowChange: (String) -> Unit,
    onSearch: () -> Unit,
    onAddFromInput: () -> Unit,
    onAddResult: (TraktPublicListSearchResult) -> Unit,
    onBack: () -> Unit
) {
    val inputFocusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        requestFocusWhenReady(inputFocusRequester)
    }

    val traktListState = rememberLazyListState()
    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = traktListState,
            modifier = Modifier.fillMaxSize().pointerVerticalDragScroll(traktListState),
            contentPadding = PaddingValues(
                top = NuvioTheme.spacing.xxxl,
                start = NuvioTheme.spacing.xxxl,
                end = NuvioTheme.spacing.xxxl,
                bottom = NuvioTheme.spacing.xxxl
            ),
            verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)
        ) {
            item(key = "trakt_header") {
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(
                                if (isEditing) R.string.collections_editor_edit_trakt_source else R.string.collections_editor_trakt_sources
                            ),
                            style = MaterialTheme.typography.headlineMedium.copy(textDirection = TextDirection.Content),
                            color = NuvioTheme.colors.TextPrimary,
                        )
                        NuvioButton(
                            onClick = onBack,
                            modifier = Modifier.blockHorizontalFocus()
                        ) { Text(stringResource(R.string.collections_editor_back)) }
                    }
                    Spacer(modifier = Modifier.height(NuvioTheme.spacing.xs))
                }
            }

            uiState.traktSearchError?.takeIf { it.isNotBlank() }?.let { error ->
                item(key = "trakt_error") {
                    Text(error, color = NuvioTheme.colors.Error, style = MaterialTheme.typography.bodySmall)
                }
            }

            item {
                TraktSourceForm(
                    uiState = uiState,
                    isEditing = isEditing,
                    inputFocusRequester = inputFocusRequester,
                    onInputChange = onInputChange,
                    onTitleChange = onTitleChange,
                    onMediaTypeChange = onMediaTypeChange,
                    onMediaBothChange = onMediaBothChange,
                    onSortChange = onSortChange,
                    onSortHowChange = onSortHowChange,
                    onSearch = onSearch,
                    onAddFromInput = onAddFromInput
                )
            }
            if (uiState.traktSearchResults.isNotEmpty()) {
                item { TraktSectionTitle(stringResource(R.string.collections_editor_trakt_search_results)) }
                items(uiState.traktSearchResults) { result ->
                    TraktResultCard(result = result, onClick = { onAddResult(result) })
                }
            }
            if (uiState.traktTrendingResults.isNotEmpty()) {
                item { TraktSectionTitle(stringResource(R.string.collections_editor_trakt_trending)) }
                items(uiState.traktTrendingResults) { result ->
                    TraktResultCard(result = result, onClick = { onAddResult(result) })
                }
            }
            if (uiState.traktPopularResults.isNotEmpty()) {
                item { TraktSectionTitle(stringResource(R.string.collections_editor_trakt_popular)) }
                items(uiState.traktPopularResults) { result ->
                    TraktResultCard(result = result, onClick = { onAddResult(result) })
                }
            }
        }
        SettingsVerticalScrollIndicators(state = traktListState)
    }
}

@Composable
private fun TraktSourceForm(
    uiState: CollectionEditorUiState,
    isEditing: Boolean,
    inputFocusRequester: FocusRequester,
    onInputChange: (String) -> Unit,
    onTitleChange: (String) -> Unit,
    onMediaTypeChange: (TmdbCollectionMediaType) -> Unit,
    onMediaBothChange: (Boolean) -> Unit,
    onSortChange: (String) -> Unit,
    onSortHowChange: (String) -> Unit,
    onSearch: () -> Unit,
    onAddFromInput: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)) {
        TraktLabeledField(
            label = stringResource(R.string.collections_editor_trakt_list),
            value = uiState.traktInput,
            onValueChange = onInputChange,
            placeholder = stringResource(R.string.collection_editor_trakt_search_placeholder),
            focusRequester = inputFocusRequester
        )
        TraktLabeledField(
            label = stringResource(R.string.collections_editor_tmdb_display_title),
            value = uiState.traktTitleInput,
            onValueChange = onTitleChange,
            placeholder = stringResource(R.string.collection_editor_trakt_name_placeholder)
        )
        TraktMediaSortControls(
            mediaType = uiState.traktMediaType,
            bothSelected = uiState.traktMediaBoth,
            sortBy = uiState.traktSortBy,
            sortHow = uiState.traktSortHow,
            onMediaTypeChange = onMediaTypeChange,
            onBothChange = onMediaBothChange,
            onSortChange = onSortChange,
            onSortHowChange = onSortHowChange
        )
        val searchButtonFocusRequester = remember { FocusRequester() }
        Row(
            horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md),
            modifier = Modifier.focusEntryTarget(searchButtonFocusRequester)
        ) {
            TmdbActionButton(
                onClick = onSearch,
                primary = false,
                modifier = Modifier.focusRequester(searchButtonFocusRequester)
            ) {
                Icon(Icons.Default.Search, contentDescription = null)
                Spacer(modifier = Modifier.width(NuvioTheme.spacing.sm))
                Text(stringResource(R.string.collections_editor_tmdb_search))
            }
            TmdbActionButton(onClick = onAddFromInput, primary = true) {
                Icon(Icons.Default.Add, contentDescription = null)
                Spacer(modifier = Modifier.width(NuvioTheme.spacing.sm))
                Text(stringResource(if (isEditing) R.string.collections_editor_save_source else R.string.collections_editor_add_source))
            }
        }
    }
}

@Composable
private fun TraktLabeledField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    focusRequester: FocusRequester? = null
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = NuvioTheme.colors.TextPrimary)
        NuvioTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier
                .fillMaxWidth()
                .blockHorizontalFocus(),
            placeholder = placeholder,
            focusRequester = focusRequester
        )
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun TraktMediaSortControls(
    mediaType: TmdbCollectionMediaType,
    bothSelected: Boolean,
    sortBy: String,
    sortHow: String,
    onMediaTypeChange: (TmdbCollectionMediaType) -> Unit,
    onBothChange: (Boolean) -> Unit,
    onSortChange: (String) -> Unit,
    onSortHowChange: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)) {
        val movieRequester = remember { FocusRequester() }
        val seriesRequester = remember { FocusRequester() }
        val bothRequester = remember { FocusRequester() }
        val selectedMediaRequester = when {
            bothSelected -> bothRequester
            mediaType == TmdbCollectionMediaType.TV -> seriesRequester
            else -> movieRequester
        }
        TmdbOptionRow(
            label = stringResource(R.string.library_filter_type),
            fallbackFocusRequester = selectedMediaRequester
        ) {
            TmdbChoiceButton(
                label = stringResource(R.string.type_movie),
                selected = mediaType == TmdbCollectionMediaType.MOVIE && !bothSelected,
                modifier = Modifier.focusRequester(movieRequester),
                onClick = { onMediaTypeChange(TmdbCollectionMediaType.MOVIE) }
            )
            TmdbChoiceButton(
                label = stringResource(R.string.type_series),
                selected = mediaType == TmdbCollectionMediaType.TV && !bothSelected,
                modifier = Modifier.focusRequester(seriesRequester),
                onClick = { onMediaTypeChange(TmdbCollectionMediaType.TV) }
            )
            TmdbChoiceButton(
                label = stringResource(R.string.collection_editor_choice_both),
                selected = bothSelected,
                modifier = Modifier.focusRequester(bothRequester),
                onClick = { onBothChange(true) }
            )
        }
        val sortOptions = traktSortOptions()
        val sortRequesters = remember(sortOptions.map { it.first }) {
            sortOptions.associate { it.first to FocusRequester() }
        }
        val selectedSortRequester = sortRequesters[sortBy]
            ?: sortOptions.firstOrNull()?.first?.let { sortRequesters[it] }
            ?: FocusRequester.Default
        TmdbOptionRow(
            label = stringResource(R.string.library_filter_sort),
            fallbackFocusRequester = selectedSortRequester
        ) {
            sortOptions.forEach { (value, label) ->
                TmdbChoiceButton(
                    label = label,
                    selected = sortBy == value,
                    modifier = Modifier.focusRequester(sortRequesters.getValue(value)),
                    onClick = { onSortChange(value) }
                )
            }
        }
        val ascRequester = remember { FocusRequester() }
        val descRequester = remember { FocusRequester() }
        TmdbOptionRow(
            label = stringResource(R.string.collections_editor_trakt_direction),
            fallbackFocusRequester = if (sortHow == "desc") descRequester else ascRequester
        ) {
            TmdbChoiceButton(
                label = stringResource(R.string.collections_editor_trakt_ascending),
                selected = sortHow == "asc",
                modifier = Modifier.focusRequester(ascRequester),
                onClick = { onSortHowChange("asc") }
            )
            TmdbChoiceButton(
                label = stringResource(R.string.collections_editor_trakt_descending),
                selected = sortHow == "desc",
                modifier = Modifier.focusRequester(descRequester),
                onClick = { onSortHowChange("desc") }
            )
        }
    }
}

@Composable
private fun TraktSectionTitle(title: String) {
    Text(title, style = MaterialTheme.typography.labelLarge, color = NuvioTheme.colors.TextSecondary)
}

@Composable
private fun TraktResultCard(result: TraktPublicListSearchResult, onClick: () -> Unit) {
    TmdbPickerCard(
        title = result.title,
        subtitle = result.subtitle,
        onClick = onClick
    )
}

@Composable
private fun traktSortOptions(): List<Pair<String, String>> {
    return listOf(
        "rank" to stringResource(R.string.collections_editor_sort_list_order),
        "added" to stringResource(R.string.collections_editor_sort_recently_added),
        "title" to stringResource(R.string.collections_editor_sort_title),
        "released" to stringResource(R.string.collections_editor_sort_released),
        "popularity" to stringResource(R.string.tmdb_entity_rail_popular),
        "votes" to stringResource(R.string.collections_editor_sort_votes)
    )
}
