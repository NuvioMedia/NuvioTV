@file:OptIn(ExperimentalTvMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalComposeUiApi::class)

package com.nuvio.tv.ui.screens.search.tmdb

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Tab
import androidx.tv.material3.TabDefaults
import androidx.tv.material3.TabRow
import androidx.tv.material3.TabRowDefaults
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.TmdbDiscoverTab
import com.nuvio.tv.ui.components.EmptyScreenState
import com.nuvio.tv.ui.components.LoadingIndicator
import com.nuvio.tv.ui.components.PosterCardStyle
import com.nuvio.tv.ui.screens.home.HeroBackdropState
import com.nuvio.tv.ui.screens.search.DiscoverGrid
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.delay

/**
 * Discover in TMDB mode: Movies / Shows / Anime tabs, a Filters button that opens the side panel, a summary of
 * the active filters and the same poster grid the addon catalog Discover uses.
 */
@Composable
internal fun TmdbDiscoverSection(
    uiState: TmdbDiscoverUiState,
    posterCardStyle: PosterCardStyle,
    watchedMovieIds: Set<String>,
    watchedSeriesIds: Set<String>,
    showBuiltInHeader: Boolean,
    firstItemFocusRequester: FocusRequester,
    focusedItemIndexProvider: () -> Int,
    shouldRestoreFocusedItem: Boolean,
    blockHeaderFocus: Boolean,
    onRestoreFocusedItemHandled: () -> Unit,
    onItemFocused: (Int) -> Unit,
    onNavigateToDetail: (String, String, String) -> Unit,
    onItemLongPress: (MetaPreview) -> Unit,
    onSelectTab: (TmdbDiscoverTab) -> Unit,
    onUpdateFilters: ((com.nuvio.tv.domain.model.TmdbDiscoverFilters) -> com.nuvio.tv.domain.model.TmdbDiscoverFilters) -> Unit,
    onResetFilters: () -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onSearchEntities: (TmdbEntityKind, String) -> Unit,
    onClearEntitySearch: () -> Unit,
    onLoadTrendingPeople: () -> Unit,
    modifier: Modifier = Modifier
) {
    var panelOpen by remember { mutableStateOf(false) }
    var gridHasFocus by remember { mutableStateOf(false) }
    val tabsFocusRequester = remember { FocusRequester() }
    val filtersButtonFocusRequester = remember { FocusRequester() }
    val panelFirstItemFocusRequester = remember { FocusRequester() }
    val panelResetFocusRequester = remember { FocusRequester() }
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    BackHandler(enabled = panelOpen) { panelOpen = false }
    BackHandler(enabled = !panelOpen && gridHasFocus) {
        runCatching { tabsFocusRequester.requestFocus() }
    }

    // Only a panel that was open hands focus back to Filters; entering Discover leaves focus alone.
    var panelWasOpened by remember { mutableStateOf(false) }

    LaunchedEffect(panelOpen) {
        if (panelOpen) {
            panelWasOpened = true
            // With filters already set, start on Reset, the likely next step; otherwise on the first row.
            val target = if (uiState.filters.activeCount() > 0) panelResetFocusRequester else panelFirstItemFocusRequester
            // Wait for the slide-in so the row exists before it takes focus.
            repeat(6) {
                delay(40)
                if (runCatching { target.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
            }
        } else if (panelWasOpened) {
            runCatching { filtersButtonFocusRequester.requestFocus() }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = NuvioTheme.spacing.xxxl),
            verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)
        ) {
            Text(
                text = stringResource(R.string.discover_title),
                style = MaterialTheme.typography.headlineMedium,
                color = if (showBuiltInHeader) NuvioTheme.colors.TextPrimary else Color.Transparent
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)
            ) {
                val tabs = TmdbDiscoverTab.entries
                SlidingTabs(
                    labels = tabs.map { it.label() },
                    selectedIndex = tabs.indexOf(uiState.tab),
                    onSelect = { index -> onSelectTab(tabs[index]) },
                    canFocus = !(blockHeaderFocus || panelOpen),
                    focusRequester = tabsFocusRequester
                )

                Spacer(modifier = Modifier.weight(1f))

                val activeCount = uiState.filters.activeCount()
                TmdbDiscoverButton(
                    label = if (activeCount > 0) {
                        stringResource(R.string.tmdb_discover_filters_button_count, activeCount)
                    } else {
                        stringResource(R.string.tmdb_discover_filters_button)
                    },
                    onClick = { panelOpen = true },
                    highlighted = activeCount > 0,
                    leadingIcon = Icons.Default.Tune,
                    focusRequester = filtersButtonFocusRequester,
                    modifier = if (blockHeaderFocus || panelOpen) Modifier.focusProperties { canFocus = false } else Modifier
                )
            }

            val pills = activeFilterLabels(uiState.filters, uiState.isTv, uiState.genres)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)
            ) {
                FlowRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm),
                    verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs),
                    maxLines = 1
                ) {
                    pills.forEach { TmdbActiveFilterPill(it) }
                }
                val mediaLabel = when (uiState.tab) {
                    TmdbDiscoverTab.ANIME -> stringResource(
                        if (uiState.isTv) R.string.tmdb_discover_anime_series_label else R.string.tmdb_discover_anime_movies_label
                    )
                    else -> uiState.tab.label()
                }
                Text(
                    text = stringResource(
                        R.string.tmdb_discover_summary,
                        mediaLabel,
                        uiState.filters.sort.label(),
                        formatCount(uiState.totalResults)
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = NuvioTheme.colors.TextSecondary,
                    maxLines = 1
                )
            }

            when {
                uiState.loading && uiState.results.isEmpty() -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 28.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        LoadingIndicator()
                    }
                }

                uiState.error != null && uiState.results.isEmpty() -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)
                    ) {
                        EmptyScreenState(
                            title = stringResource(R.string.tmdb_discover_error_title),
                            subtitle = uiState.error,
                            icon = Icons.Default.Search
                        )
                        TmdbDiscoverButton(
                            label = stringResource(R.string.tmdb_discover_retry),
                            onClick = onRetry,
                            highlighted = true
                        )
                    }
                }

                uiState.results.isEmpty() && uiState.initialized && !uiState.loading -> {
                    EmptyScreenState(
                        title = stringResource(R.string.tmdb_discover_empty_title),
                        subtitle = stringResource(R.string.tmdb_discover_empty_subtitle),
                        icon = Icons.Default.Search
                    )
                }

                else -> {
                    Box(modifier = Modifier.onFocusChanged { gridHasFocus = it.hasFocus }) {
                        DiscoverGrid(
                            items = uiState.results,
                            posterCardStyle = posterCardStyle,
                            watchedMovieIds = watchedMovieIds,
                            watchedSeriesIds = watchedSeriesIds,
                            focusResults = false,
                            firstItemFocusRequester = firstItemFocusRequester,
                            focusedItemIndexProvider = focusedItemIndexProvider,
                            shouldRestoreFocusedItem = shouldRestoreFocusedItem,
                            onRestoreFocusedItemHandled = onRestoreFocusedItemHandled,
                            onItemFocused = onItemFocused,
                            pendingCount = 0,
                            canLoadMore = uiState.hasMore,
                            isLoadingMore = uiState.loadingMore,
                            onLoadMore = onLoadMore,
                            onItemClick = { _, item ->
                                HeroBackdropState.update(item.backdropUrl)
                                onNavigateToDetail(item.id, item.apiType, "")
                            },
                            onItemLongPress = onItemLongPress,
                            filterKey = "${uiState.tab}|${uiState.filters.hashCode()}"
                        )
                    }
                }
            }
        }

        // Scrim, faded like the player's side panels.
        AnimatedVisibility(
            visible = panelOpen,
            enter = fadeIn(animationSpec = tween(120)),
            exit = fadeOut(animationSpec = tween(120))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.45f))
            )
        }

        AnimatedVisibility(
            visible = panelOpen,
            enter = slideInHorizontally(
                animationSpec = tween(220),
                initialOffsetX = { if (isRtl) -it else it }
            ),
            exit = slideOutHorizontally(
                animationSpec = tween(220),
                targetOffsetX = { if (isRtl) -it else it }
            ),
            modifier = Modifier.align(Alignment.CenterEnd)
        ) {
            TmdbDiscoverFilterPanel(
                uiState = uiState,
                visible = panelOpen,
                firstItemFocusRequester = panelFirstItemFocusRequester,
                resetFocusRequester = panelResetFocusRequester,
                onUpdate = onUpdateFilters,
                onReset = onResetFilters,
                onSearchEntities = onSearchEntities,
                onClearEntitySearch = onClearEntitySearch,
                onLoadTrendingPeople = onLoadTrendingPeople
            )
        }
    }
}

/**
 * The tab row Nuvio uses in collection folders, except that moving left/right only moves the cursor and OK
 * picks the tab. The white pill marks the focused tab while the row has focus; the picked tab keeps bold,
 * bright text.
 */
@Composable
private fun SlidingTabs(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    canFocus: Boolean,
    focusRequester: FocusRequester? = null
) {
    val ownRequester = remember { FocusRequester() }
    val restoreRequester = focusRequester ?: ownRequester
    var focusedIndex by remember { mutableIntStateOf(selectedIndex) }
    TabRow(
        selectedTabIndex = selectedIndex,
        // Coming in from anywhere (the Filters button, the grid) lands on the selected tab, not the nearest one.
        modifier = Modifier
            .focusProperties { onEnter = { runCatching { restoreRequester.requestFocus() } } }
            .focusGroup(),
        // The white pill marks the focused tab and is only drawn while the row has focus, so when the cursor
        // leaves nothing slides back to the selected tab, which is marked by its bold, bright text instead.
        indicator = { tabPositions, doesTabRowHaveFocus ->
            if (doesTabRowHaveFocus) {
                tabPositions.getOrNull(focusedIndex)?.let { position ->
                    TabRowDefaults.PillIndicator(
                        currentTabPosition = position,
                        doesTabRowHaveFocus = true
                    )
                }
            }
        }
    ) {
        labels.forEachIndexed { index, label ->
            val isSelected = index == selectedIndex
            Tab(
                selected = isSelected,
                onFocus = { focusedIndex = index },
                onClick = { onSelect(index) },
                colors = TabDefaults.pillIndicatorTabColors(
                    contentColor = NuvioTheme.colors.TextPrimary.copy(alpha = 0.55f),
                    selectedContentColor = NuvioTheme.colors.TextPrimary
                ),
                modifier = Modifier
                    .then(if (isSelected) Modifier.focusRequester(restoreRequester) else Modifier)
                    .then(if (canFocus) Modifier else Modifier.focusProperties { this.canFocus = false })
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge
                        .copy(fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal),
                    modifier = Modifier.padding(
                        horizontal = NuvioTheme.spacing.lg,
                        vertical = NuvioTheme.spacing.sm
                    )
                )
            }
        }
    }
}
