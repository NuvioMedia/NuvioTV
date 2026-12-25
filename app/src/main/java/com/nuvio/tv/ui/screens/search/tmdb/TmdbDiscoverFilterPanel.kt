@file:OptIn(ExperimentalTvMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)

package com.nuvio.tv.ui.screens.search.tmdb

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.TmdbDiscoverDefaults
import com.nuvio.tv.domain.model.TmdbDiscoverFilters
import com.nuvio.tv.domain.model.TmdbDiscoverSort
import com.nuvio.tv.domain.model.TmdbDiscoverSuggestions
import com.nuvio.tv.domain.model.TmdbDiscoverTab
import com.nuvio.tv.domain.model.TmdbReleaseType
import com.nuvio.tv.domain.model.TmdbShowStatus
import com.nuvio.tv.domain.model.TmdbShowType
import com.nuvio.tv.ui.components.LoadingIndicator
import com.nuvio.tv.ui.theme.NuvioTheme
import java.time.LocalDate

private enum class FilterSection {
    SORT,
    ANIME_FORMAT,
    RATING,
    STATUS,
    GENRES,
    RUNTIME,
    NETWORKS,
    STUDIOS,
    SHOW_TYPE,
    PEOPLE,
    YEARS,
    RECENTLY_AIRED,
    LANGUAGE,
    COUNTRY,
    KEYWORDS,
    AGE_RATING,
    RELEASE_TYPE
}

/**
 * Side panel holding every TMDB Discover filter. It follows the player's episodes panel: a 520dp sheet on the
 * elevated background that slides in from the end, with collapsible rows so the list stays short on a TV.
 * Changes apply as they are made; the bottom button only closes the panel.
 */
@Composable
internal fun TmdbDiscoverFilterPanel(
    uiState: TmdbDiscoverUiState,
    visible: Boolean,
    firstItemFocusRequester: FocusRequester,
    resetFocusRequester: FocusRequester,
    onUpdate: ((TmdbDiscoverFilters) -> TmdbDiscoverFilters) -> Unit,
    onReset: () -> Unit,
    onSearchEntities: (TmdbEntityKind, String) -> Unit,
    onClearEntitySearch: () -> Unit,
    onLoadTrendingPeople: () -> Unit,
    modifier: Modifier = Modifier
) {
    val filters = uiState.filters
    val isTv = uiState.isTv
    val isAnime = uiState.tab == TmdbDiscoverTab.ANIME
    var expanded by rememberSaveable { mutableStateOf<FilterSection?>(null) }
    val trapFocus by rememberUpdatedState(visible)
    val listState = rememberLazyListState()

    LaunchedEffect(expanded) {
        onClearEntitySearch()
        // Only fetched when someone opens Cast & crew on a Movies list (not needed for anime films).
        if (expanded == FilterSection.PEOPLE && uiState.tab != TmdbDiscoverTab.ANIME) onLoadTrendingPeople()
        // Slide the opened section to the top, so its options have the room below it. Each row's key is its
        // section's name in lower case.
        val opened = expanded ?: return@LaunchedEffect
        withFrameNanos { }
        val key = opened.name.lowercase()
        val index = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.index
            ?: return@LaunchedEffect
        listState.animateScrollToItem(index)
    }

    // Nuvio's lists keep the focused item near a fixed point, which here would scroll the panel on every step
    // into a section's chips. The panel only scrolls when the focused item would leave the screen.
    val defaultBringIntoViewSpec = LocalBringIntoViewSpec.current
    val panelBringIntoViewSpec = remember(defaultBringIntoViewSpec) {
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        object : BringIntoViewSpec {
            override val scrollAnimationSpec: AnimationSpec<Float> = defaultBringIntoViewSpec.scrollAnimationSpec
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = when {
                offset >= 0f && offset + size <= containerSize -> 0f
                offset < 0f || size > containerSize -> offset
                else -> offset + size - containerSize
            }
        }
    }

    fun toggle(section: FilterSection) {
        expanded = if (expanded == section) null else section
    }

    Box(
        modifier = modifier
            .fillMaxHeight()
            .width(520.dp)
            .clip(RoundedCornerShape(topStart = NuvioTheme.spacing.lg, bottomStart = NuvioTheme.spacing.lg))
            .background(NuvioTheme.colors.BackgroundElevated)
            // Keep the D-pad inside the sheet while it is open, like the player's side panels.
            .focusProperties {
                onExit = {
                    if (trapFocus && requestedFocusDirection in DpadDirections) cancelFocusChange()
                }
            }
            .focusGroup()
    ) {
        Column(modifier = Modifier.padding(NuvioTheme.spacing.xl)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.tmdb_discover_panel_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = NuvioTheme.colors.TextPrimary
                    )
                    Text(
                        text = if (uiState.loading) {
                            stringResource(R.string.tmdb_discover_updating)
                        } else {
                            stringResource(R.string.tmdb_discover_results_count, formatCount(uiState.totalResults))
                        } + " · " + stringResource(R.string.tmdb_discover_back_to_close),
                        style = MaterialTheme.typography.bodySmall,
                        color = NuvioTheme.colors.TextTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(NuvioTheme.spacing.md))
                TmdbDiscoverButton(
                    label = stringResource(R.string.tmdb_discover_reset),
                    onClick = onReset,
                    enabled = filters.activeCount() > 0,
                    focusRequester = resetFocusRequester
                )
            }

            Spacer(modifier = Modifier.height(NuvioTheme.spacing.lg))

            CompositionLocalProvider(LocalBringIntoViewSpec provides panelBringIntoViewSpec) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(vertical = NuvioTheme.spacing.xs)
            ) {
                item(key = "sort") {
                    Section(
                        title = stringResource(R.string.tmdb_discover_sort_title),
                        value = filters.sort.label(),
                        expanded = expanded == FilterSection.SORT,
                        onToggle = { toggle(FilterSection.SORT) },
                        focusRequester = firstItemFocusRequester
                    ) {
                        ChipFlow {
                            TmdbDiscoverSort.entries.forEach { sort ->
                                TmdbDiscoverChip(
                                    label = sort.label(),
                                    state = if (filters.sort == sort) TmdbChipState.ON else TmdbChipState.OFF,
                                    onClick = { onUpdate { it.copy(sort = sort) } }
                                )
                            }
                        }
                    }
                }

                if (isAnime) {
                    item(key = "anime_format") {
                        Section(
                            title = stringResource(R.string.tmdb_discover_anime_format),
                            value = stringResource(
                                if (filters.animeMovies) R.string.tmdb_discover_tab_movies
                                else R.string.tmdb_discover_anime_series
                            ),
                            hint = stringResource(R.string.tmdb_discover_anime_note),
                            expanded = expanded == FilterSection.ANIME_FORMAT,
                            onToggle = { toggle(FilterSection.ANIME_FORMAT) }
                        ) {
                            ChipFlow {
                                TmdbDiscoverChip(
                                    label = stringResource(R.string.tmdb_discover_anime_series),
                                    state = if (!filters.animeMovies) TmdbChipState.ON else TmdbChipState.OFF,
                                    onClick = { onUpdate { it.copy(animeMovies = false) } }
                                )
                                TmdbDiscoverChip(
                                    label = stringResource(R.string.tmdb_discover_tab_movies),
                                    state = if (filters.animeMovies) TmdbChipState.ON else TmdbChipState.OFF,
                                    onClick = { onUpdate { it.copy(animeMovies = true) } }
                                )
                            }
                        }
                    }
                }

                item(key = "rating") {
                    val ratingValue = buildList {
                        if (filters.minRatingTenths > 0) add(ratingValueText(filters.minRatingTenths))
                        if (filters.minVotes > 0) add(stringResource(R.string.tmdb_discover_votes_min_value, formatCount(filters.minVotes)))
                    }.joinToString(" · ").ifEmpty { stringResource(R.string.tmdb_discover_any) }
                    Section(
                        title = stringResource(R.string.tmdb_discover_rating_title),
                        value = ratingValue,
                        expanded = expanded == FilterSection.RATING,
                        onToggle = { toggle(FilterSection.RATING) }
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)) {
                            PresetGroup(
                                title = stringResource(R.string.tmdb_discover_min_rating),
                                isCustom = filters.minRatingTenths !in RatingPresets,
                                customLabel = ratingValueText(filters.minRatingTenths),
                                chips = {
                                    RatingPresets.forEach { tenths ->
                                        TmdbDiscoverChip(
                                            label = ratingValueText(tenths),
                                            state = if (filters.minRatingTenths == tenths) TmdbChipState.ON else TmdbChipState.OFF,
                                            onClick = { onUpdate { it.copy(minRatingTenths = tenths) } }
                                        )
                                    }
                                }
                            ) { sliderModifier ->
                                TmdbCompactSlider(
                                    title = stringResource(R.string.tmdb_discover_min_rating),
                                    values = RatingSliderSteps,
                                    selected = filters.minRatingTenths,
                                    valueText = ratingValueText(filters.minRatingTenths),
                                    onValueChange = { value -> onUpdate { it.copy(minRatingTenths = value) } },
                                    modifier = sliderModifier
                                )
                            }
                            PresetGroup(
                                title = stringResource(R.string.tmdb_discover_min_votes),
                                isCustom = filters.minVotes !in VotePresets,
                                customLabel = votesText(filters.minVotes),
                                chips = {
                                    VotePresets.forEach { votes ->
                                        TmdbDiscoverChip(
                                            label = votesText(votes),
                                            state = if (filters.minVotes == votes) TmdbChipState.ON else TmdbChipState.OFF,
                                            onClick = { onUpdate { it.copy(minVotes = votes) } }
                                        )
                                    }
                                }
                            ) { sliderModifier ->
                                TmdbCompactSlider(
                                    title = stringResource(R.string.tmdb_discover_min_votes),
                                    values = VoteSliderSteps,
                                    selected = filters.minVotes,
                                    valueText = votesText(filters.minVotes),
                                    onValueChange = { value -> onUpdate { it.copy(minVotes = value) } },
                                    modifier = sliderModifier
                                )
                            }
                        }
                    }
                }

                if (isTv) {
                    item(key = "status") {
                        Section(
                            title = stringResource(R.string.tmdb_discover_status_title),
                            value = filters.statuses.sortedBy { it.tmdbValue }.map { it.label() }
                                .joinToString(", ").ifEmpty { stringResource(R.string.tmdb_discover_any) },
                            expanded = expanded == FilterSection.STATUS,
                            onToggle = { toggle(FilterSection.STATUS) }
                        ) {
                            ChipFlow {
                                TmdbShowStatus.entries.forEach { status ->
                                    TmdbDiscoverChip(
                                        label = status.label(),
                                        state = if (status in filters.statuses) TmdbChipState.ON else TmdbChipState.OFF,
                                        onClick = { onUpdate { it.copy(statuses = it.statuses.toggled(status)) } }
                                    )
                                }
                            }
                        }
                    }
                }

                item(key = "genres") {
                    val genreNames = uiState.genres.toMap()
                    val included = filters.includedGenres.mapNotNull { genreNames[it] }
                    val excluded = filters.excludedGenres.mapNotNull { genreNames[it] }
                    val value = buildList {
                        if (included.isNotEmpty()) add(included.joinToString(if (filters.matchAllGenres || isAnime) " + " else " / "))
                        if (excluded.isNotEmpty()) add(excluded.joinToString(", ") { "✕ $it" })
                    }.joinToString(" · ").ifEmpty { stringResource(R.string.tmdb_discover_any) }
                    Section(
                        title = stringResource(R.string.tmdb_discover_genres_title),
                        value = value,
                        hint = stringResource(R.string.tmdb_discover_genres_hint),
                        expanded = expanded == FilterSection.GENRES,
                        onToggle = { toggle(FilterSection.GENRES) }
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)) {
                            if (!isAnime) {
                                ChipFlow {
                                    TmdbDiscoverChip(
                                        label = stringResource(R.string.tmdb_discover_genres_match_all),
                                        state = if (filters.matchAllGenres) TmdbChipState.ON else TmdbChipState.OFF,
                                        onClick = { onUpdate { it.copy(matchAllGenres = true) } }
                                    )
                                    TmdbDiscoverChip(
                                        label = stringResource(R.string.tmdb_discover_genres_match_any),
                                        state = if (!filters.matchAllGenres) TmdbChipState.ON else TmdbChipState.OFF,
                                        onClick = { onUpdate { it.copy(matchAllGenres = false) } }
                                    )
                                }
                            }
                            if (uiState.genres.isEmpty()) {
                                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                    LoadingIndicator()
                                }
                            } else {
                                ChipFlow {
                                    uiState.genres
                                        .filterNot { isAnime && it.first == TmdbDiscoverDefaults.ANIMATION_GENRE_ID }
                                        .forEach { (id, name) ->
                                            val state = when (id) {
                                                in filters.includedGenres -> TmdbChipState.ON
                                                in filters.excludedGenres -> TmdbChipState.EXCLUDED
                                                else -> TmdbChipState.OFF
                                            }
                                            TmdbDiscoverChip(
                                                label = name,
                                                state = state,
                                                onClick = { onUpdate { it.cycleGenre(id) } }
                                            )
                                        }
                                }
                            }
                        }
                    }
                }

                item(key = "runtime") {
                    Section(
                        title = stringResource(R.string.tmdb_discover_runtime_title),
                        value = runtimeRangeText(filters.runtimeMin, filters.runtimeMax),
                        hint = if (isTv) stringResource(R.string.tmdb_discover_runtime_per_episode) else null,
                        // "Per episode" explains the value shown on the closed row, so it stays visible.
                        showHintWhenClosed = true,
                        expanded = expanded == FilterSection.RUNTIME,
                        onToggle = { toggle(FilterSection.RUNTIME) }
                    ) {
                        val presets = if (isTv) EpisodeRuntimePresets else MovieRuntimePresets
                        val anyText = stringResource(R.string.tmdb_discover_any)
                        PresetGroup(
                            title = null,
                            isCustom = (filters.runtimeMin to filters.runtimeMax) !in presets,
                            customLabel = runtimeRangeText(filters.runtimeMin, filters.runtimeMax),
                            chips = {
                                presets.forEach { (min, max) ->
                                    TmdbDiscoverChip(
                                        label = runtimeRangeText(min, max),
                                        state = if (filters.runtimeMin == min && filters.runtimeMax == max) TmdbChipState.ON
                                        else TmdbChipState.OFF,
                                        onClick = { onUpdate { it.copy(runtimeMin = min, runtimeMax = max) } }
                                    )
                                }
                            }
                        ) { sliderModifier ->
                            Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)) {
                                TmdbCompactSlider(
                                    title = stringResource(R.string.tmdb_discover_runtime_min),
                                    values = RuntimeMinSteps,
                                    selected = filters.runtimeMin ?: 0,
                                    valueText = filters.runtimeMin?.let { stringResource(R.string.tmdb_discover_minutes, it) } ?: anyText,
                                    onValueChange = { value ->
                                        onUpdate {
                                            val min = value.takeIf { v -> v > 0 }
                                            val max = it.runtimeMax?.takeIf { m -> min == null || m >= min }
                                            it.copy(runtimeMin = min, runtimeMax = max)
                                        }
                                    },
                                    modifier = sliderModifier
                                )
                                TmdbCompactSlider(
                                    title = stringResource(R.string.tmdb_discover_runtime_max),
                                    values = RuntimeMaxSteps,
                                    selected = filters.runtimeMax ?: 0,
                                    valueText = filters.runtimeMax?.let { stringResource(R.string.tmdb_discover_minutes, it) } ?: anyText,
                                    onValueChange = { value ->
                                        onUpdate {
                                            val max = value.takeIf { v -> v > 0 }
                                            val min = it.runtimeMin?.takeIf { m -> max == null || m <= max }
                                            it.copy(runtimeMin = min, runtimeMax = max)
                                        }
                                    }
                                )
                            }
                        }
                    }
                }

                if (isTv) {
                    item(key = "networks") {
                        Section(
                            title = stringResource(R.string.tmdb_discover_networks_title),
                            value = filters.networks.joinToString(", ") { it.name }
                                .ifEmpty { stringResource(R.string.tmdb_discover_any) },
                            expanded = expanded == FilterSection.NETWORKS,
                            onToggle = { toggle(FilterSection.NETWORKS) }
                        ) {
                            val networks = if (uiState.tab == TmdbDiscoverTab.ANIME) {
                                TmdbDiscoverSuggestions.ANIME_NETWORKS
                            } else {
                                TmdbDiscoverSuggestions.SHOW_NETWORKS
                            }
                            PagedChips(
                                items = networks,
                                key = { it.id },
                                isPicked = { network -> filters.networks.any { it.id == network.id } }
                            ) { network, chipModifier ->
                                val selected = filters.networks.any { it.id == network.id }
                                TmdbDiscoverChip(
                                    label = network.name,
                                    state = if (selected) TmdbChipState.ON else TmdbChipState.OFF,
                                    modifier = chipModifier,
                                    onClick = {
                                        onUpdate {
                                            it.copy(
                                                networks = if (selected) it.networks.filterNot { n -> n.id == network.id }
                                                else it.networks + network
                                            )
                                        }
                                    }
                                )
                            }
                        }
                    }
                }

                item(key = "studios") {
                    EntitySection(
                        title = stringResource(R.string.tmdb_discover_studios_title),
                        hint = stringResource(R.string.tmdb_discover_studios_hint),
                        selected = filters.companies,
                        suggestions = when {
                            uiState.tab == TmdbDiscoverTab.ANIME -> TmdbDiscoverSuggestions.ANIME_STUDIOS
                            isTv -> TmdbDiscoverSuggestions.SHOW_STUDIOS
                            else -> TmdbDiscoverSuggestions.MOVIE_STUDIOS
                        },
                        allowExclude = true,
                        expanded = expanded == FilterSection.STUDIOS,
                        onToggle = { toggle(FilterSection.STUDIOS) },
                        uiState = uiState,
                        onQueryChange = { onSearchEntities(TmdbEntityKind.COMPANY, it) },
                        onSelectedChange = { list -> onUpdate { it.copy(companies = list) } }
                    )
                }

                if (isTv) {
                    item(key = "show_type") {
                        Section(
                            title = stringResource(R.string.tmdb_discover_show_type_title),
                            value = filters.showTypes.sortedBy { it.tmdbValue }.map { it.label() }
                                .joinToString(", ").ifEmpty { stringResource(R.string.tmdb_discover_any) },
                            expanded = expanded == FilterSection.SHOW_TYPE,
                            onToggle = { toggle(FilterSection.SHOW_TYPE) }
                        ) {
                            ChipFlow {
                                TmdbShowType.entries.forEach { type ->
                                    TmdbDiscoverChip(
                                        label = type.label(),
                                        state = if (type in filters.showTypes) TmdbChipState.ON else TmdbChipState.OFF,
                                        onClick = { onUpdate { it.copy(showTypes = it.showTypes.toggled(type)) } }
                                    )
                                }
                            }
                        }
                    }
                } else {
                    item(key = "people") {
                        EntitySection(
                            title = stringResource(R.string.tmdb_discover_people_title),
                            hint = stringResource(R.string.tmdb_discover_people_hint),
                            selected = filters.people,
                            suggestions = if (uiState.tab == TmdbDiscoverTab.ANIME) {
                                TmdbDiscoverSuggestions.ANIME_PEOPLE
                            } else {
                                uiState.trendingPeople
                            },
                            showPhotos = true,
                            allowExclude = false,
                            expanded = expanded == FilterSection.PEOPLE,
                            onToggle = { toggle(FilterSection.PEOPLE) },
                            uiState = uiState,
                            onQueryChange = { onSearchEntities(TmdbEntityKind.PERSON, it) },
                            onSelectedChange = { list -> onUpdate { it.copy(people = list) } }
                        )
                    }
                }

                item(key = "years") {
                    val currentYear = LocalDate.now().year
                    Section(
                        title = stringResource(
                            if (isTv) R.string.tmdb_discover_years_title_tv else R.string.tmdb_discover_years_title
                        ),
                        value = yearRangeText(filters.yearFrom, filters.yearTo),
                        expanded = expanded == FilterSection.YEARS,
                        onToggle = { toggle(FilterSection.YEARS) }
                    ) {
                        val presets = remember(currentYear) { yearPresets(currentYear) }
                        val fromSteps = remember(currentYear) { listOf(0) + yearSteps(currentYear) }
                        val toSteps = remember(currentYear) { yearSteps(currentYear) + 0 }
                        PresetGroup(
                            title = null,
                            isCustom = (filters.yearFrom to filters.yearTo) !in presets,
                            customLabel = yearRangeText(filters.yearFrom, filters.yearTo),
                            chips = {
                                presets.forEach { (presetFrom, presetTo) ->
                                    TmdbDiscoverChip(
                                        label = when {
                                            presetFrom == null && presetTo == null -> stringResource(R.string.tmdb_discover_any)
                                            presetFrom == null -> stringResource(R.string.tmdb_discover_year_before, (presetTo ?: 0) + 1)
                                            else -> stringResource(R.string.tmdb_discover_decade, presetFrom)
                                        },
                                        state = if (filters.yearFrom == presetFrom && filters.yearTo == presetTo) TmdbChipState.ON
                                        else TmdbChipState.OFF,
                                        onClick = { onUpdate { it.copy(yearFrom = presetFrom, yearTo = presetTo) } }
                                    )
                                }
                            }
                        ) { sliderModifier ->
                            Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)) {
                                TmdbCompactSlider(
                                    title = stringResource(R.string.tmdb_discover_year_from),
                                    values = fromSteps,
                                    selected = filters.yearFrom ?: 0,
                                    valueText = filters.yearFrom?.toString() ?: stringResource(R.string.tmdb_discover_any),
                                    onValueChange = { value ->
                                        onUpdate {
                                            val from = value.takeIf { v -> v > 0 }
                                            val to = it.yearTo?.takeIf { t -> from == null || t >= from }
                                            it.copy(yearFrom = from, yearTo = to)
                                        }
                                    },
                                    modifier = sliderModifier
                                )
                                TmdbCompactSlider(
                                    title = stringResource(R.string.tmdb_discover_year_to),
                                    values = toSteps,
                                    selected = filters.yearTo ?: 0,
                                    valueText = filters.yearTo?.toString() ?: stringResource(R.string.tmdb_discover_year_now),
                                    onValueChange = { value ->
                                        onUpdate {
                                            val to = value.takeIf { v -> v > 0 }
                                            val from = it.yearFrom?.takeIf { f -> to == null || f <= to }
                                            it.copy(yearFrom = from, yearTo = to)
                                        }
                                    }
                                )
                            }
                        }
                    }
                }

                if (isTv) {
                    item(key = "recently_aired") {
                        Section(
                            title = stringResource(R.string.tmdb_discover_recently_aired_title),
                            value = filters.airedWithinDays?.let { stringResource(R.string.tmdb_discover_aired_days, it) }
                                ?: stringResource(R.string.tmdb_discover_any),
                            expanded = expanded == FilterSection.RECENTLY_AIRED,
                            onToggle = { toggle(FilterSection.RECENTLY_AIRED) }
                        ) {
                            ChipFlow {
                                TmdbDiscoverChip(
                                    label = stringResource(R.string.tmdb_discover_any),
                                    state = if (filters.airedWithinDays == null) TmdbChipState.ON else TmdbChipState.OFF,
                                    onClick = { onUpdate { it.copy(airedWithinDays = null) } }
                                )
                                TmdbDiscoverDefaults.AIRED_WITHIN_DAYS.forEach { days ->
                                    TmdbDiscoverChip(
                                        label = stringResource(R.string.tmdb_discover_aired_days, days),
                                        state = if (filters.airedWithinDays == days) TmdbChipState.ON else TmdbChipState.OFF,
                                        onClick = { onUpdate { it.copy(airedWithinDays = days) } }
                                    )
                                }
                            }
                        }
                    }
                }

                if (!isAnime) {
                    item(key = "language") {
                        ChoiceListSection(
                            title = stringResource(R.string.tmdb_discover_language_title),
                            common = TmdbDiscoverSuggestions.LANGUAGES,
                            all = TmdbDiscoverSuggestions.ALL_LANGUAGES,
                            selected = filters.originalLanguage,
                            label = ::languageLabel,
                            expanded = expanded == FilterSection.LANGUAGE,
                            onToggle = { toggle(FilterSection.LANGUAGE) },
                            onSelect = { code -> onUpdate { it.copy(originalLanguage = code) } }
                        )
                    }
                }

                // Anime is Japanese-language by definition and almost all of it comes from Japan.
                if (!isAnime) {
                    item(key = "country") {
                        ChoiceListSection(
                            title = stringResource(R.string.tmdb_discover_country_title),
                            common = TmdbDiscoverSuggestions.COUNTRIES,
                            all = TmdbDiscoverSuggestions.ALL_COUNTRIES,
                            selected = filters.originCountry,
                            label = ::countryLabel,
                            expanded = expanded == FilterSection.COUNTRY,
                            onToggle = { toggle(FilterSection.COUNTRY) },
                            onSelect = { code -> onUpdate { it.copy(originCountry = code) } }
                        )
                    }
                }

                item(key = "keywords") {
                    EntitySection(
                        title = stringResource(R.string.tmdb_discover_keywords_title),
                        hint = stringResource(R.string.tmdb_discover_keywords_hint),
                        selected = filters.keywords,
                        suggestions = when {
                            uiState.tab == TmdbDiscoverTab.ANIME -> TmdbDiscoverSuggestions.ANIME_THEMES
                            isTv -> TmdbDiscoverSuggestions.SHOW_THEMES
                            else -> TmdbDiscoverSuggestions.MOVIE_THEMES
                        },
                        allowExclude = true,
                        expanded = expanded == FilterSection.KEYWORDS,
                        onToggle = { toggle(FilterSection.KEYWORDS) },
                        uiState = uiState,
                        onQueryChange = { onSearchEntities(TmdbEntityKind.KEYWORD, it) },
                        onSelectedChange = { list -> onUpdate { it.copy(keywords = list) } }
                    )
                }

                if (!isTv) {
                    item(key = "age_rating") {
                        Section(
                            title = stringResource(R.string.tmdb_discover_age_rating_title),
                            value = TmdbDiscoverDefaults.US_CERTIFICATIONS.filter { it in filters.certifications }
                                .joinToString(", ").ifEmpty { stringResource(R.string.tmdb_discover_any) },
                            expanded = expanded == FilterSection.AGE_RATING,
                            onToggle = { toggle(FilterSection.AGE_RATING) }
                        ) {
                            ChipFlow {
                                TmdbDiscoverDefaults.US_CERTIFICATIONS.forEach { cert ->
                                    TmdbDiscoverChip(
                                        label = cert,
                                        state = if (cert in filters.certifications) TmdbChipState.ON else TmdbChipState.OFF,
                                        onClick = { onUpdate { it.copy(certifications = it.certifications.toggled(cert)) } }
                                    )
                                }
                            }
                        }
                    }

                    item(key = "release_type") {
                        Section(
                            title = stringResource(R.string.tmdb_discover_release_type_title),
                            value = filters.releaseTypes.sortedBy { it.tmdbValue }.map { it.label() }
                                .joinToString(", ").ifEmpty { stringResource(R.string.tmdb_discover_any) },
                            expanded = expanded == FilterSection.RELEASE_TYPE,
                            onToggle = { toggle(FilterSection.RELEASE_TYPE) }
                        ) {
                            ChipFlow {
                                TmdbReleaseType.entries.forEach { type ->
                                    TmdbDiscoverChip(
                                        label = type.label(),
                                        state = if (type in filters.releaseTypes) TmdbChipState.ON else TmdbChipState.OFF,
                                        onClick = { onUpdate { it.copy(releaseTypes = it.releaseTypes.toggled(type)) } }
                                    )
                                }
                            }
                        }
                    }
                }
            }
            }
        }
    }
}

/** Any, this decade, the four before it, then everything older, as (first year, last year); null is open. */
private fun yearPresets(currentYear: Int): List<Pair<Int?, Int?>> = buildList {
    add(null to null)
    var decade = currentYear / 10 * 10
    add(decade to null)
    repeat(4) {
        decade -= 10
        add(decade to decade + 9)
    }
    add(null to decade - 1)
}

/** Years the Custom sliders stop at: every decade before 1950, then every year (hold Left or Right to move fast). */
private fun yearSteps(currentYear: Int): List<Int> = buildList {
    var year = TmdbDiscoverDefaults.FIRST_YEAR
    while (year < 1950) {
        add(year)
        year += 10
    }
    for (y in 1950..currentYear + 1) add(y)
}

private val DpadDirections = setOf(FocusDirection.Left, FocusDirection.Right, FocusDirection.Up, FocusDirection.Down)

/** Minimum rating in tenths; 0 means any. */
private val RatingPresets = listOf(0, 60, 70, 80)

private val VotePresets = listOf(0, 100, 1_000, 10_000)

/** Every value the Custom sliders can reach. */
private val RatingSliderSteps = listOf(0) + (10..95 step 5)
private val VoteSliderSteps = listOf(0, 10, 25, 50, 100, 250, 500, 1_000, 2_500, 5_000, 10_000, 25_000)
private val RuntimeMinSteps = listOf(0, 15, 20, 30, 45, 60, 75, 90, 105, 120, 150, 180)
/** Longest runtime, with "any" (0) at the far end. */
private val RuntimeMaxSteps = RuntimeMinSteps.drop(1) + 0

/** Runtime ranges in minutes as (shortest, longest); null means no bound. */
private val MovieRuntimePresets = listOf<Pair<Int?, Int?>>(null to null, null to 90, 90 to 120, 120 to null)
private val EpisodeRuntimePresets = listOf<Pair<Int?, Int?>>(null to null, null to 30, 30 to 60, 60 to null)

private fun <T> Set<T>.toggled(value: T): Set<T> = if (value in this) this - value else this + value

/** Off -> include -> exclude -> off. */
private fun TmdbDiscoverFilters.cycleGenre(id: Int): TmdbDiscoverFilters = when (id) {
    in includedGenres -> copy(includedGenres = includedGenres - id, excludedGenres = excludedGenres + id)
    in excludedGenres -> copy(excludedGenres = excludedGenres - id)
    else -> copy(includedGenres = includedGenres + id)
}
