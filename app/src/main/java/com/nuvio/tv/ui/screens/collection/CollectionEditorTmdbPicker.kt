package com.nuvio.tv.ui.screens.collection

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics

import com.nuvio.tv.ui.theme.NuvioTheme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Border
import com.nuvio.tv.ui.pointer.Button
import androidx.tv.material3.ButtonDefaults
import com.nuvio.tv.ui.pointer.Card
import com.nuvio.tv.ui.pointer.pointerHorizontalDragScroll
import com.nuvio.tv.ui.pointer.pointerVerticalDragScroll
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Switch
import androidx.tv.material3.SwitchDefaults
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.nuvio.tv.domain.model.AddonCatalogCollectionSource
import com.nuvio.tv.domain.model.CollectionFolder
import com.nuvio.tv.domain.model.CollectionSource
import com.nuvio.tv.domain.model.FolderViewMode
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.model.TmdbCollectionFilters
import com.nuvio.tv.domain.model.TmdbCollectionMediaType
import com.nuvio.tv.domain.model.TmdbCollectionSort
import com.nuvio.tv.domain.model.TmdbCollectionSource
import com.nuvio.tv.domain.model.TmdbCollectionSourceType
import com.nuvio.tv.ui.components.LoadingIndicator
import com.nuvio.tv.ui.screens.settings.SettingsVerticalScrollIndicators
import com.nuvio.tv.R
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.TextStyle

@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun TmdbSourcePickerContent(
    uiState: CollectionEditorUiState,
    presets: List<TmdbPresetSource>,
    isEditing: Boolean,
    onModeChange: (TmdbBuilderMode) -> Unit,
    onInputChange: (String) -> Unit,
    onTitleChange: (String) -> Unit,
    onMediaTypeChange: (TmdbCollectionMediaType) -> Unit,
    onMediaBothChange: (Boolean) -> Unit,
    onSortChange: (String) -> Unit,
    onFiltersChange: (TmdbCollectionFilters) -> Unit,
    onSearchCompanies: () -> Unit,
    onSearchCollections: () -> Unit,
    onAddSource: (TmdbCollectionSource) -> Unit,
    onAddSources: (List<TmdbCollectionSource>) -> Unit,
    onAddFromInput: () -> Unit,
    onAddDiscover: () -> Unit,
    onBack: () -> Unit
) {
    val modeFocusRequesters = remember {
        TmdbBuilderMode.values().associateWith { FocusRequester() }
    }
    val initialModeIndex = remember {
        TmdbBuilderMode.values().indexOf(uiState.tmdbBuilderMode).coerceAtLeast(0)
    }
    val modeRowState = rememberLazyListState(initialFirstVisibleItemIndex = initialModeIndex)
    val tmdbPickerListState = rememberLazyListState()
    var lastFocusedMode by remember { mutableStateOf(uiState.tmdbBuilderMode) }

    LaunchedEffect(Unit) {
        val requester = modeFocusRequesters[uiState.tmdbBuilderMode] ?: return@LaunchedEffect
        requestFocusWhenReady(requester)
    }

    LaunchedEffect(uiState.tmdbBuilderMode) {
        if (tmdbPickerListState.firstVisibleItemIndex != 0 || tmdbPickerListState.firstVisibleItemScrollOffset != 0) {
            tmdbPickerListState.scrollToItem(0)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = tmdbPickerListState,
            modifier = Modifier.fillMaxSize().pointerVerticalDragScroll(tmdbPickerListState),
            contentPadding = PaddingValues(
                top = NuvioTheme.spacing.xxxl,
                start = NuvioTheme.spacing.xxxl,
                end = NuvioTheme.spacing.xxxl,
                bottom = NuvioTheme.spacing.xxxl
            ),
            verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)
        ) {
            item(key = "tmdb_header") {
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(
                                if (isEditing) R.string.collections_editor_edit_tmdb_source else R.string.collections_editor_tmdb_sources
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

            item(key = "tmdb_modes") {
                LazyRow(
                    state = modeRowState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusEntryTarget(modeFocusRequesters[lastFocusedMode] ?: FocusRequester.Default)
                        .pointerHorizontalDragScroll(modeRowState),
                    horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm),
                    contentPadding = PaddingValues(end = NuvioTheme.spacing.lg, top = NuvioTheme.spacing.xs, bottom = NuvioTheme.spacing.xs)
                ) {
                    items(TmdbBuilderMode.values().toList()) { mode ->
                        val selected = uiState.tmdbBuilderMode == mode
                        Button(
                            onClick = { onModeChange(mode) },
                            modifier = Modifier
                                .focusRequester(modeFocusRequesters[mode]!!)
                                .semantics {
                                    role = Role.Tab
                                    this.selected = selected
                                }
                                .onFocusChanged {
                                    if (it.isFocused) lastFocusedMode = mode
                                },
                            colors = ButtonDefaults.colors(
                                containerColor = if (selected) NuvioTheme.colors.Secondary.copy(alpha = 0.3f) else NuvioTheme.colors.BackgroundCard,
                                contentColor = if (selected) NuvioTheme.colors.Secondary else NuvioTheme.colors.TextSecondary,
                                focusedContainerColor = NuvioTheme.colors.FocusBackground,
                                focusedContentColor = NuvioTheme.colors.Primary
                            ),
                            shape = ButtonDefaults.shape(RoundedCornerShape(NuvioTheme.radii.md)),
                            scale = ButtonDefaults.scale(focusedScale = 1f)
                        ) {
                            Text(tmdbModeLabel(mode))
                        }
                    }
                }
            }

            uiState.tmdbSearchError?.takeIf { it.isNotBlank() }?.let { error ->
                item(key = "tmdb_error") {
                    Text(error, color = NuvioTheme.colors.Error, style = MaterialTheme.typography.bodySmall)
                }
            }

            item {
                TmdbModeHelp(mode = uiState.tmdbBuilderMode)
            }
            when (uiState.tmdbBuilderMode) {
                TmdbBuilderMode.PRESETS -> {
                    items(presets) { preset ->
                        TmdbPickerCard(
                            title = preset.title,
                            subtitle = tmdbSourceSubtitle(preset.source),
                            onClick = { onAddSource(preset.source) }
                        )
                    }
                }
                TmdbBuilderMode.LIST,
                TmdbBuilderMode.NETWORK -> {
                    item {
                        val isNetwork = uiState.tmdbBuilderMode == TmdbBuilderMode.NETWORK
                        TmdbBasicSourceForm(
                            uiState = uiState,
                            onInputChange = onInputChange,
                            onTitleChange = onTitleChange,
                            onMediaTypeChange = onMediaTypeChange,
                            onMediaBothChange = onMediaBothChange,
                            onSortChange = onSortChange,
                            onAdd = onAddFromInput,
                            actionLabel = stringResource(
                                if (isEditing) R.string.collections_editor_save_source else R.string.collections_editor_add_source
                            ),
                            showMediaControls = false,
                            showSortControls = true,
                            showOriginalSort = !isNetwork,
                            showPopularSort = isNetwork
                        )
                    }
                }
                TmdbBuilderMode.PRODUCTION,
                TmdbBuilderMode.PERSON,
                TmdbBuilderMode.DIRECTOR -> {
                    item {
                        TmdbBasicSourceForm(
                            uiState = uiState,
                            onInputChange = onInputChange,
                            onTitleChange = onTitleChange,
                            onMediaTypeChange = onMediaTypeChange,
                            onMediaBothChange = onMediaBothChange,
                            onSortChange = onSortChange,
                            onAdd = onAddFromInput,
                            onSearch = if (uiState.tmdbBuilderMode == TmdbBuilderMode.PRODUCTION) {
                                onSearchCompanies
                            } else {
                                null
                            },
                            actionLabel = stringResource(
                                if (isEditing) R.string.collections_editor_save_source else R.string.collections_editor_add_source
                            )
                        )
                    }
                    if (uiState.tmdbBuilderMode == TmdbBuilderMode.PRODUCTION) {
                        items(uiState.tmdbCompanyResults) { result ->
                            val title = result.name ?: stringResource(R.string.collections_editor_tmdb_company_fallback, result.id)
                            val productionLabel = stringResource(R.string.collections_editor_tmdb_mode_production)
                            val moviesLabel = stringResource(R.string.type_movies)
                            val seriesLabel = stringResource(R.string.type_series_plural)
                            TmdbPickerCard(
                                title = title,
                                subtitle = listOfNotNull(productionLabel, result.originCountry).joinToString(" • "),
                                onClick = {
                                    onAddSources(
                                        tmdbSelectedMediaTypes(uiState).map { mediaType ->
                                            TmdbCollectionSource(
                                                sourceType = TmdbCollectionSourceType.COMPANY,
                                                title = tmdbTitleForMedia(
                                                    title = title,
                                                    mediaType = mediaType,
                                                    addSuffix = uiState.tmdbMediaBoth,
                                                    moviesLabel = moviesLabel,
                                                    seriesLabel = seriesLabel
                                                ),
                                                tmdbId = result.id,
                                                mediaType = mediaType,
                                                sortBy = uiState.tmdbSortBy,
                                                filters = uiState.tmdbFilters
                                            )
                                        }
                                    )
                                }
                            )
                        }
                    }
                }
                TmdbBuilderMode.COLLECTION -> {
                    item {
                        TmdbBasicSourceForm(
                            uiState = uiState,
                            onInputChange = onInputChange,
                            onTitleChange = onTitleChange,
                            onMediaTypeChange = onMediaTypeChange,
                            onMediaBothChange = onMediaBothChange,
                            onSortChange = onSortChange,
                            onAdd = onAddFromInput,
                            onSearch = onSearchCollections,
                            actionLabel = stringResource(
                                if (isEditing) R.string.collections_editor_save_source else R.string.collections_editor_add_source
                            ),
                            showMediaControls = false,
                            showSortControls = true,
                            showOriginalSort = true,
                            showPopularSort = false
                        )
                    }
                    items(uiState.tmdbCollectionResults) { result ->
                        val title = result.name
                            ?: stringResource(R.string.collections_editor_tmdb_collection_fallback, result.id)
                        TmdbPickerCard(
                            title = title,
                            subtitle = stringResource(R.string.collections_editor_tmdb_collection),
                            onClick = {
                                onAddSource(
                                    TmdbCollectionSource(
                                        sourceType = TmdbCollectionSourceType.COLLECTION,
                                        title = title,
                                        tmdbId = result.id,
                                        mediaType = TmdbCollectionMediaType.MOVIE,
                                        sortBy = uiState.tmdbSortBy
                                    )
                                )
                            }
                        )
                    }
                }
                TmdbBuilderMode.DISCOVER -> {
                    item {
                        TmdbDiscoverForm(
                            uiState = uiState,
                            onTitleChange = onTitleChange,
                            onMediaTypeChange = onMediaTypeChange,
                            onMediaBothChange = onMediaBothChange,
                            onSortChange = onSortChange,
                            onFiltersChange = onFiltersChange,
                            onAdd = onAddDiscover,
                            actionLabel = stringResource(
                                if (isEditing) R.string.collections_editor_save_source else R.string.collections_editor_add_source
                            )
                        )
                    }
                }
            }
        }
        SettingsVerticalScrollIndicators(state = tmdbPickerListState)
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun TmdbBasicSourceForm(
    uiState: CollectionEditorUiState,
    onInputChange: (String) -> Unit,
    onTitleChange: (String) -> Unit,
    onMediaTypeChange: (TmdbCollectionMediaType) -> Unit,
    onMediaBothChange: (Boolean) -> Unit,
    onSortChange: (String) -> Unit,
    onAdd: () -> Unit,
    onSearch: (() -> Unit)? = null,
    actionLabel: String,
    showMediaControls: Boolean = true,
    showSortControls: Boolean = true,
    showOriginalSort: Boolean = false,
    showPopularSort: Boolean = true
) {
    Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)) {
        TmdbLabeledField(
            label = when (uiState.tmdbBuilderMode) {
                TmdbBuilderMode.LIST -> stringResource(R.string.collections_editor_tmdb_public_list)
                TmdbBuilderMode.NETWORK -> stringResource(R.string.collections_editor_tmdb_network_id)
                TmdbBuilderMode.COLLECTION -> stringResource(R.string.collections_editor_tmdb_collection_id)
                TmdbBuilderMode.PRODUCTION -> stringResource(R.string.collections_editor_tmdb_company_search)
                TmdbBuilderMode.PERSON,
                TmdbBuilderMode.DIRECTOR -> stringResource(R.string.collections_editor_tmdb_person_id)
                else -> stringResource(R.string.collections_editor_tmdb_id_or_url)
            },
            value = uiState.tmdbInput,
            onValueChange = onInputChange,
            placeholder = when (uiState.tmdbBuilderMode) {
                TmdbBuilderMode.LIST -> "https://www.themoviedb.org/list/8504994 or 8504994"
                TmdbBuilderMode.NETWORK -> stringResource(R.string.collections_editor_tmdb_network_placeholder_example)
                TmdbBuilderMode.COLLECTION -> stringResource(R.string.collections_editor_tmdb_collection_placeholder_example)
                TmdbBuilderMode.PRODUCTION -> stringResource(R.string.collections_editor_tmdb_company_placeholder_example)
                TmdbBuilderMode.PERSON,
                TmdbBuilderMode.DIRECTOR -> stringResource(R.string.collections_editor_tmdb_person_placeholder)
                else -> stringResource(R.string.collections_editor_tmdb_id_or_url)
            },
            helper = when (uiState.tmdbBuilderMode) {
                TmdbBuilderMode.PRODUCTION -> stringResource(R.string.collections_editor_tmdb_search_helper)
                TmdbBuilderMode.COLLECTION -> stringResource(R.string.collections_editor_tmdb_collection_helper)
                TmdbBuilderMode.NETWORK -> stringResource(R.string.collections_editor_tmdb_network_helper)
                TmdbBuilderMode.LIST -> stringResource(R.string.collections_editor_tmdb_list_helper)
                TmdbBuilderMode.PERSON,
                TmdbBuilderMode.DIRECTOR -> stringResource(R.string.collections_editor_tmdb_person_helper)
                else -> ""
            }
        )
        TmdbLabeledField(
            label = stringResource(R.string.collections_editor_tmdb_display_title),
            value = uiState.tmdbTitleInput,
            onValueChange = onTitleChange,
            placeholder = when (uiState.tmdbBuilderMode) {
                TmdbBuilderMode.PERSON -> stringResource(R.string.collections_editor_tmdb_person_title_placeholder)
                TmdbBuilderMode.DIRECTOR -> stringResource(R.string.collections_editor_tmdb_director_title_placeholder)
                else -> stringResource(R.string.collections_editor_tmdb_movie_title_placeholder)
            },
            helper = stringResource(R.string.collections_editor_tmdb_title_helper)
        )
        if (showMediaControls || showSortControls) {
            TmdbMediaSortControls(
                mediaType = uiState.tmdbMediaType,
                bothSelected = uiState.tmdbMediaBoth,
                sortBy = uiState.tmdbSortBy,
                onMediaTypeChange = onMediaTypeChange,
                onBothChange = onMediaBothChange,
                onSortChange = onSortChange,
                showMediaControls = showMediaControls,
                showSortControls = showSortControls,
                showOriginalSort = showOriginalSort,
                showPopularSort = showPopularSort
            )
        }
        TmdbActionButtons(onSearch = onSearch, onAdd = onAdd, addLabel = actionLabel)
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun TmdbDiscoverForm(
    uiState: CollectionEditorUiState,
    onTitleChange: (String) -> Unit,
    onMediaTypeChange: (TmdbCollectionMediaType) -> Unit,
    onMediaBothChange: (Boolean) -> Unit,
    onSortChange: (String) -> Unit,
    onFiltersChange: (TmdbCollectionFilters) -> Unit,
    onAdd: () -> Unit,
    actionLabel: String
) {
    val filters = uiState.tmdbFilters
    Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)) {
        TmdbLabeledField(
            label = stringResource(R.string.collections_editor_tmdb_display_title),
            value = uiState.tmdbTitleInput,
            onValueChange = onTitleChange,
            placeholder = stringResource(R.string.collections_editor_tmdb_tv_title_placeholder),
            helper = stringResource(R.string.collections_editor_tmdb_title_helper)
        )
        TmdbMediaSortControls(
            mediaType = uiState.tmdbMediaType,
            bothSelected = uiState.tmdbMediaBoth,
            sortBy = uiState.tmdbSortBy,
            onMediaTypeChange = onMediaTypeChange,
            onBothChange = onMediaBothChange,
            onSortChange = onSortChange
        )
        TmdbQuickChips(
            label = stringResource(R.string.collections_editor_tmdb_quick_genres),
            chips = tmdbGenreQuickChips(uiState.tmdbMediaType),
            onSelect = { onFiltersChange(filters.copy(withGenres = it)) }
        )
        TmdbFilterField(
            label = stringResource(R.string.collections_editor_tmdb_genres),
            helper = stringResource(R.string.collections_editor_tmdb_genres_helper),
            placeholder = stringResource(
                if (uiState.tmdbMediaType == TmdbCollectionMediaType.MOVIE) {
                    R.string.collections_editor_tmdb_genres_movie_placeholder
                } else {
                    R.string.collections_editor_tmdb_genres_tv_placeholder
                }
            ),
            value = filters.withGenres
        ) {
            onFiltersChange(filters.copy(withGenres = it.ifBlank { null }))
        }
        TmdbFilterField(
            label = stringResource(R.string.collections_editor_tmdb_without_genres),
            helper = stringResource(R.string.collections_editor_tmdb_without_genres_helper),
            placeholder = stringResource(R.string.collections_editor_tmdb_without_genres_placeholder),
            value = filters.withoutGenres
        ) {
            onFiltersChange(filters.copy(withoutGenres = it.ifBlank { null }))
        }
        TmdbFilterField(
            label = stringResource(R.string.collections_editor_tmdb_date_from),
            helper = stringResource(R.string.collections_editor_tmdb_date_helper),
            placeholder = stringResource(R.string.collections_editor_tmdb_date_from_placeholder),
            value = filters.releaseDateGte
        ) {
            onFiltersChange(filters.copy(releaseDateGte = it.ifBlank { null }))
        }
        TmdbFilterField(
            label = stringResource(R.string.collections_editor_tmdb_date_to),
            helper = stringResource(R.string.collections_editor_tmdb_date_helper),
            placeholder = stringResource(R.string.collections_editor_tmdb_date_to_placeholder),
            value = filters.releaseDateLte
        ) {
            onFiltersChange(filters.copy(releaseDateLte = it.ifBlank { null }))
        }
        TmdbFilterField(
            label = stringResource(R.string.collections_editor_tmdb_rating_min),
            helper = stringResource(R.string.collections_editor_tmdb_rating_helper),
            placeholder = stringResource(R.string.collections_editor_tmdb_rating_min_placeholder),
            value = filters.voteAverageGte?.toString()
        ) {
            onFiltersChange(filters.copy(voteAverageGte = it.toDoubleOrNull()))
        }
        TmdbFilterField(
            label = stringResource(R.string.collections_editor_tmdb_rating_max),
            helper = stringResource(R.string.collections_editor_tmdb_rating_helper),
            placeholder = stringResource(R.string.collections_editor_tmdb_rating_max_placeholder),
            value = filters.voteAverageLte?.toString()
        ) {
            onFiltersChange(filters.copy(voteAverageLte = it.toDoubleOrNull()))
        }
        TmdbFilterField(
            label = stringResource(R.string.collections_editor_tmdb_votes_min),
            helper = stringResource(R.string.collections_editor_tmdb_votes_helper),
            placeholder = stringResource(R.string.collections_editor_tmdb_votes_min_placeholder),
            value = filters.voteCountGte?.toString()
        ) {
            onFiltersChange(filters.copy(voteCountGte = it.toIntOrNull()))
        }
        TmdbQuickChips(
            label = stringResource(R.string.collections_editor_tmdb_quick_languages),
            chips = listOf(
                stringResource(R.string.collections_editor_language_english) to "en",
                stringResource(R.string.collections_editor_language_korean) to "ko",
                stringResource(R.string.collections_editor_language_japanese) to "ja",
                stringResource(R.string.collections_editor_language_hindi) to "hi",
                stringResource(R.string.collections_editor_language_spanish) to "es"
            ),
            onSelect = { onFiltersChange(filters.copy(withOriginalLanguage = it)) }
        )
        TmdbFilterField(
            label = stringResource(R.string.collections_editor_tmdb_language),
            helper = stringResource(R.string.collections_editor_tmdb_language_helper),
            placeholder = stringResource(R.string.collections_editor_tmdb_language_placeholder),
            value = filters.withOriginalLanguage
        ) {
            onFiltersChange(filters.copy(withOriginalLanguage = it.ifBlank { null }))
        }
        TmdbQuickChips(
            label = stringResource(R.string.collections_editor_tmdb_quick_countries),
            chips = listOf(
                stringResource(R.string.collections_editor_country_us) to "US",
                stringResource(R.string.collections_editor_country_korea) to "KR",
                stringResource(R.string.collections_editor_country_japan) to "JP",
                stringResource(R.string.collections_editor_country_india) to "IN",
                stringResource(R.string.collections_editor_country_uk) to "GB"
            ),
            onSelect = { onFiltersChange(filters.copy(withOriginCountry = it)) }
        )
        TmdbFilterField(
            label = stringResource(R.string.collections_editor_tmdb_country),
            helper = stringResource(R.string.collections_editor_tmdb_country_helper),
            placeholder = stringResource(R.string.collections_editor_tmdb_country_placeholder),
            value = filters.withOriginCountry
        ) {
            onFiltersChange(filters.copy(withOriginCountry = it.ifBlank { null }))
        }
        TmdbQuickChips(
            label = stringResource(R.string.collections_editor_tmdb_quick_keywords),
            chips = listOf(
                stringResource(R.string.collections_editor_keyword_superhero) to "9715",
                stringResource(R.string.collections_editor_keyword_based_on_novel) to "818",
                stringResource(R.string.collections_editor_keyword_time_travel) to "4379",
                stringResource(R.string.collections_editor_keyword_space) to "9882"
            ),
            onSelect = { onFiltersChange(filters.copy(withKeywords = it)) }
        )
        TmdbFilterField(
            label = stringResource(R.string.collections_editor_tmdb_keywords),
            helper = stringResource(R.string.collections_editor_tmdb_keywords_helper),
            placeholder = stringResource(R.string.collections_editor_tmdb_keywords_placeholder),
            value = filters.withKeywords
        ) {
            onFiltersChange(filters.copy(withKeywords = it.ifBlank { null }))
        }
        TmdbFilterField(
            label = stringResource(R.string.collections_editor_tmdb_without_keywords),
            helper = stringResource(R.string.collections_editor_tmdb_without_keywords_helper),
            placeholder = stringResource(R.string.collections_editor_tmdb_without_keywords_placeholder),
            value = filters.withoutKeywords
        ) {
            onFiltersChange(filters.copy(withoutKeywords = it.ifBlank { null }))
        }
        TmdbQuickChips(
            label = stringResource(R.string.collections_editor_tmdb_quick_companies),
            chips = listOf("Marvel" to "420", "Disney" to "2", "Pixar" to "3", "Lucasfilm" to "1", "Warner Bros." to "174"),
            onSelect = { onFiltersChange(filters.copy(withCompanies = it)) }
        )
        TmdbFilterField(
            label = stringResource(R.string.collections_editor_tmdb_companies),
            helper = stringResource(R.string.collections_editor_tmdb_companies_helper),
            placeholder = stringResource(R.string.collections_editor_tmdb_companies_placeholder),
            value = filters.withCompanies
        ) {
            onFiltersChange(filters.copy(withCompanies = it.ifBlank { null }))
        }
        TmdbFilterField(
            label = stringResource(R.string.collections_editor_tmdb_without_companies),
            helper = stringResource(R.string.collections_editor_tmdb_without_companies_helper),
            placeholder = stringResource(R.string.collections_editor_tmdb_without_companies_placeholder),
            value = filters.withoutCompanies
        ) {
            onFiltersChange(filters.copy(withoutCompanies = it.ifBlank { null }))
        }
        TmdbQuickChips(
            label = stringResource(R.string.collections_editor_tmdb_quick_networks),
            chips = listOf("Netflix" to "213", "HBO" to "49", "Disney+" to "2739", "Prime Video" to "1024", "Hulu" to "453"),
            onSelect = { onFiltersChange(filters.copy(withNetworks = it)) }
        )
        TmdbFilterField(
            label = stringResource(R.string.collections_editor_tmdb_networks),
            helper = stringResource(R.string.collections_editor_tmdb_networks_helper),
            placeholder = stringResource(R.string.collections_editor_tmdb_networks_placeholder),
            value = filters.withNetworks
        ) {
            onFiltersChange(filters.copy(withNetworks = it.ifBlank { null }))
        }
        TmdbFilterField(
            label = stringResource(R.string.collections_editor_tmdb_year),
            helper = stringResource(R.string.collections_editor_tmdb_year_helper),
            placeholder = stringResource(R.string.collections_editor_tmdb_year_placeholder),
            value = filters.year?.toString()
        ) {
            onFiltersChange(filters.copy(year = it.toIntOrNull()))
        }
        TmdbQuickChips(
            label = stringResource(R.string.collections_editor_tmdb_quick_watch_providers),
            chips = listOf(
                "Netflix" to "8",
                "Prime Video" to "119",
                "Disney+" to "337",
                "Apple TV+" to "350",
                "Hulu" to "15"
            ),
            onSelect = { onFiltersChange(filters.copy(withWatchProviders = it)) }
        )
        TmdbFilterField(
            label = stringResource(R.string.collections_editor_tmdb_watch_providers),
            helper = stringResource(R.string.collections_editor_tmdb_watch_providers_helper),
            placeholder = stringResource(R.string.collections_editor_tmdb_watch_providers_placeholder),
            value = filters.withWatchProviders
        ) {
            onFiltersChange(filters.copy(withWatchProviders = it.ifBlank { null }))
        }
        TmdbFilterField(
            label = stringResource(R.string.collections_editor_tmdb_without_watch_providers),
            helper = stringResource(R.string.collections_editor_tmdb_without_watch_providers_helper),
            placeholder = stringResource(R.string.collections_editor_tmdb_without_watch_providers_placeholder),
            value = filters.withoutWatchProviders
        ) {
            onFiltersChange(filters.copy(withoutWatchProviders = it.ifBlank { null }))
        }
        TmdbQuickChips(
            label = stringResource(R.string.collections_editor_tmdb_quick_watch_regions),
            chips = listOf(
                stringResource(R.string.collections_editor_country_us) to "US",
                stringResource(R.string.collections_editor_country_uk) to "GB",
                "Canada" to "CA",
                "Australia" to "AU",
                "Germany" to "DE"
            ),
            onSelect = { onFiltersChange(filters.copy(watchRegion = it)) }
        )
        TmdbFilterField(
            label = stringResource(R.string.collections_editor_tmdb_watch_region),
            helper = stringResource(R.string.collections_editor_tmdb_watch_region_helper),
            placeholder = "US",
            value = filters.watchRegion
        ) {
            onFiltersChange(filters.copy(watchRegion = it.ifBlank { null }))
        }
        TmdbActionButtons(onSearch = null, onAdd = onAdd, addLabel = actionLabel)
    }
}

@Composable
private fun TmdbFilterField(
    label: String,
    helper: String,
    placeholder: String,
    value: String?,
    onValueChange: (String) -> Unit
) {
    TmdbLabeledField(
        label = label,
        value = value.orEmpty(),
        onValueChange = onValueChange,
        placeholder = placeholder,
        helper = helper
    )
}

@Composable
private fun TmdbLabeledField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    helper: String
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = NuvioTheme.colors.TextPrimary)
        NuvioTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier
                .fillMaxWidth()
                .blockHorizontalFocus(),
            placeholder = placeholder
        )
        if (helper.isNotBlank()) {
            Text(helper, style = MaterialTheme.typography.bodySmall, color = NuvioTheme.colors.TextTertiary)
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun TmdbActionButtons(
    onSearch: (() -> Unit)?,
    onAdd: () -> Unit,
    addLabel: String
) {
    val primaryActionFocusRequester = remember { FocusRequester() }
    Row(
        horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md),
        modifier = Modifier.focusEntryTarget(primaryActionFocusRequester)
    ) {
        onSearch?.let {
            TmdbActionButton(
                onClick = it,
                primary = false,
                modifier = Modifier.focusRequester(primaryActionFocusRequester)
            ) {
                Icon(Icons.Default.Search, contentDescription = null)
                Spacer(modifier = Modifier.width(NuvioTheme.spacing.sm))
                Text(stringResource(R.string.collections_editor_tmdb_search))
            }
        }
        TmdbActionButton(
            onClick = onAdd,
            primary = true,
            modifier = if (onSearch == null) Modifier.focusRequester(primaryActionFocusRequester) else Modifier
        ) {
            Icon(Icons.Default.Add, contentDescription = null)
            Spacer(modifier = Modifier.width(NuvioTheme.spacing.sm))
            Text(addLabel)
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun TmdbActionButton(
    onClick: () -> Unit,
    primary: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Button(
        onClick = onClick,
        modifier = modifier,
        colors = ButtonDefaults.colors(
            containerColor = if (primary) NuvioTheme.colors.Secondary else NuvioTheme.colors.BackgroundCard,
            contentColor = if (primary) NuvioTheme.colors.OnSecondary else NuvioTheme.colors.TextSecondary,
            focusedContainerColor = if (primary) NuvioTheme.colors.SecondaryVariant else NuvioTheme.colors.FocusBackground,
            focusedContentColor = if (primary) NuvioTheme.colors.OnSecondaryVariant else NuvioTheme.colors.Primary
        ),
        border = ButtonDefaults.border(
            focusedBorder = Border(
                border = if (primary) {
                    BorderStroke(NuvioTheme.spacing.xxs, NuvioTheme.colors.SecondaryVariant)
                } else {
                    NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs)
                },
                shape = RoundedCornerShape(NuvioTheme.radii.md)
            )
        ),
        shape = ButtonDefaults.shape(RoundedCornerShape(NuvioTheme.radii.md)),
        scale = ButtonDefaults.scale(focusedScale = 1f)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            content()
        }
    }
}

@Composable
private fun TmdbModeHelp(mode: TmdbBuilderMode) {
    val text = when (mode) {
        TmdbBuilderMode.PRESETS -> stringResource(R.string.collections_editor_tmdb_help_presets)
        TmdbBuilderMode.LIST -> stringResource(R.string.collections_editor_tmdb_help_list)
        TmdbBuilderMode.PRODUCTION -> stringResource(R.string.collections_editor_tmdb_help_production)
        TmdbBuilderMode.NETWORK -> stringResource(R.string.collections_editor_tmdb_help_network)
        TmdbBuilderMode.COLLECTION -> stringResource(R.string.collections_editor_tmdb_help_collection)
        TmdbBuilderMode.PERSON -> stringResource(R.string.collections_editor_tmdb_help_person)
        TmdbBuilderMode.DIRECTOR -> stringResource(R.string.collections_editor_tmdb_help_director)
        TmdbBuilderMode.DISCOVER -> stringResource(R.string.collections_editor_tmdb_help_discover)
    }
    Text(text, style = MaterialTheme.typography.bodySmall, color = NuvioTheme.colors.TextSecondary)
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun TmdbQuickChips(
    label: String,
    chips: List<Pair<String, String>>,
    onSelect: (String) -> Unit
) {
    val firstChipFocusRequester = remember { FocusRequester() }
    val rowState = rememberLazyListState()
    Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = NuvioTheme.colors.TextSecondary)
        LazyRow(
            state = rowState,
            modifier = Modifier
                .fillMaxWidth()
                .focusEntryTarget(firstChipFocusRequester)
                .pointerHorizontalDragScroll(rowState),
            horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm),
            contentPadding = PaddingValues(horizontal = NuvioTheme.spacing.sm, vertical = NuvioTheme.spacing.xs)
        ) {
            itemsIndexed(chips) { index, (chipLabel, value) ->
                TmdbChoiceButton(
                    label = chipLabel,
                    selected = false,
                    modifier = if (index == 0) Modifier.focusRequester(firstChipFocusRequester) else Modifier,
                    onClick = { onSelect(value) }
                )
            }
        }
    }
}

@Composable
private fun tmdbGenreQuickChips(mediaType: TmdbCollectionMediaType): List<Pair<String, String>> {
    return when (mediaType) {
        TmdbCollectionMediaType.MOVIE -> listOf(
            stringResource(R.string.collections_editor_tmdb_genre_action) to "28",
            stringResource(R.string.collections_editor_tmdb_genre_adventure) to "12",
            stringResource(R.string.collections_editor_tmdb_genre_animation) to "16",
            stringResource(R.string.collections_editor_tmdb_genre_comedy) to "35",
            stringResource(R.string.collections_editor_tmdb_genre_horror) to "27",
            stringResource(R.string.collections_editor_tmdb_genre_scifi) to "878"
        )
        TmdbCollectionMediaType.TV -> listOf(
            stringResource(R.string.collections_editor_tmdb_genre_drama) to "18",
            stringResource(R.string.collections_editor_tmdb_genre_comedy) to "35",
            stringResource(R.string.collections_editor_tmdb_genre_animation) to "16",
            stringResource(R.string.collections_editor_tmdb_genre_crime) to "80",
            stringResource(R.string.collections_editor_tmdb_genre_scifi) to "10765",
            stringResource(R.string.collections_editor_tmdb_genre_reality) to "10764"
        )
    }
}

private fun tmdbSelectedMediaTypes(uiState: CollectionEditorUiState): List<TmdbCollectionMediaType> {
    return if (uiState.tmdbMediaBoth) {
        listOf(TmdbCollectionMediaType.MOVIE, TmdbCollectionMediaType.TV)
    } else {
        listOf(uiState.tmdbMediaType)
    }
}

private fun tmdbTitleForMedia(
    title: String,
    mediaType: TmdbCollectionMediaType,
    addSuffix: Boolean,
    moviesLabel: String,
    seriesLabel: String
): String {
    if (!addSuffix) return title
    val suffix = when (mediaType) {
        TmdbCollectionMediaType.MOVIE -> moviesLabel
        TmdbCollectionMediaType.TV -> seriesLabel
    }
    return "$title $suffix"
}

@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun TmdbMediaSortControls(
    mediaType: TmdbCollectionMediaType,
    bothSelected: Boolean,
    sortBy: String,
    onMediaTypeChange: (TmdbCollectionMediaType) -> Unit,
    onBothChange: (Boolean) -> Unit,
    onSortChange: (String) -> Unit,
    showMediaControls: Boolean = true,
    showSortControls: Boolean = true,
    showOriginalSort: Boolean = false,
    showPopularSort: Boolean = true
) {
    Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)) {
        if (showMediaControls) {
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
        }
        if (showSortControls) {
            val sorts = buildList {
                if (showOriginalSort) add(TmdbCollectionSort.ORIGINAL.value to stringResource(R.string.collections_editor_sort_original))
                if (showPopularSort) add(TmdbCollectionSort.POPULAR_DESC.value to stringResource(R.string.tmdb_entity_rail_popular))
                add(TmdbCollectionSort.VOTE_AVERAGE_DESC.value to stringResource(R.string.tmdb_entity_rail_top_rated))
                add(TmdbCollectionSort.VOTE_COUNT_DESC.value to stringResource(R.string.tmdb_entity_rail_most_voted))
                add(
                    if (mediaType == TmdbCollectionMediaType.TV && !bothSelected) {
                        TmdbCollectionSort.FIRST_AIR_DATE_DESC.value to stringResource(R.string.tmdb_entity_rail_recent)
                    } else {
                        TmdbCollectionSort.RELEASE_DATE_DESC.value to stringResource(R.string.tmdb_entity_rail_recent)
                    }
                )
            }
            val sortRequesters = remember(sorts.map { it.first }) {
                sorts.associate { it.first to FocusRequester() }
            }
            val selectedSortRequester = sortRequesters[sortBy]
                ?: sorts.firstOrNull()?.first?.let { sortRequesters[it] }
                ?: FocusRequester.Default
            TmdbOptionRow(
                label = stringResource(R.string.library_filter_sort),
                fallbackFocusRequester = selectedSortRequester
            ) {
                sorts.forEach { (value, label) ->
                    TmdbChoiceButton(
                        label = label,
                        selected = sortBy == value,
                        modifier = Modifier.focusRequester(sortRequesters.getValue(value)),
                        onClick = { onSortChange(value) }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TmdbOptionRow(
    label: String,
    fallbackFocusRequester: FocusRequester = FocusRequester.Default,
    content: @Composable () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = NuvioTheme.colors.TextSecondary
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm),
            modifier = Modifier.focusEntryTarget(fallbackFocusRequester)
        ) {
            content()
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun TmdbChoiceButton(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.semantics {
            role = Role.RadioButton
            this.selected = selected
        },
        colors = ButtonDefaults.colors(
            containerColor = if (selected) NuvioTheme.colors.Secondary.copy(alpha = 0.3f) else NuvioTheme.colors.BackgroundCard,
            contentColor = if (selected) NuvioTheme.colors.Secondary else NuvioTheme.colors.TextSecondary,
            focusedContainerColor = NuvioTheme.colors.FocusBackground,
            focusedContentColor = NuvioTheme.colors.Primary
        ),
        shape = ButtonDefaults.shape(RoundedCornerShape(NuvioTheme.radii.md)),
        scale = ButtonDefaults.scale(focusedScale = 1f)
    ) {
        Text(label)
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun TmdbPickerCard(title: String, subtitle: String, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .blockHorizontalFocus(),
        colors = CardDefaults.colors(
            containerColor = NuvioTheme.colors.BackgroundCard,
            focusedContainerColor = NuvioTheme.colors.FocusBackground
        ),
        border = CardDefaults.border(
            focusedBorder = Border(
                border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                shape = RoundedCornerShape(NuvioTheme.radii.md)
            )
        ),
        shape = CardDefaults.shape(RoundedCornerShape(NuvioTheme.radii.md)),
        scale = CardDefaults.scale(focusedScale = 1f)
    ) {
        Column(modifier = Modifier.padding(NuvioTheme.spacing.lg), verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = NuvioTheme.colors.TextPrimary)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = NuvioTheme.colors.TextTertiary)
        }
    }
}

@Composable
private fun tmdbModeLabel(mode: TmdbBuilderMode): String {
    return when (mode) {
        TmdbBuilderMode.PRESETS -> stringResource(R.string.collections_editor_tmdb_mode_presets)
        TmdbBuilderMode.LIST -> stringResource(R.string.collections_editor_tmdb_mode_public_list)
        TmdbBuilderMode.PRODUCTION -> stringResource(R.string.collections_editor_tmdb_mode_production)
        TmdbBuilderMode.NETWORK -> stringResource(R.string.collections_editor_tmdb_mode_network)
        TmdbBuilderMode.COLLECTION -> stringResource(R.string.collections_editor_tmdb_collection)
        TmdbBuilderMode.PERSON -> stringResource(R.string.collections_editor_tmdb_mode_person)
        TmdbBuilderMode.DIRECTOR -> stringResource(R.string.collections_editor_tmdb_mode_director)
        TmdbBuilderMode.DISCOVER -> stringResource(R.string.collections_editor_tmdb_mode_custom)
    }
}
