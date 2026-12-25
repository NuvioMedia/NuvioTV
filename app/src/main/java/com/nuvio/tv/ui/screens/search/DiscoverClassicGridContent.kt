@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.ui.ExperimentalComposeUiApi::class
)

package com.nuvio.tv.ui.screens.search

import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.CardDepthSurface
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.ui.components.CatalogRowSection
import com.nuvio.tv.ui.components.EmptyScreenState
import com.nuvio.tv.ui.components.GridContentCard
import com.nuvio.tv.ui.components.LoadingIndicator
import com.nuvio.tv.ui.components.LocalCardDepthStyle
import com.nuvio.tv.ui.components.LocalLandscapePosterMode
import com.nuvio.tv.ui.components.PosterCardStyle
import com.nuvio.tv.ui.components.nuvioCardDepth
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import com.nuvio.tv.ui.screens.home.ClassicFocusArtwork
import com.nuvio.tv.ui.screens.home.ClassicFocusGradientBackdrop
import com.nuvio.tv.ui.screens.home.HeroBackdropState
import com.nuvio.tv.ui.screens.home.toClassicFocusArtwork
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.util.RtlKeyUtils
import com.nuvio.tv.ui.util.dpadVerticalFastScroll
import com.nuvio.tv.ui.util.localizedContentType
import com.nuvio.tv.ui.util.localizedGenreLabel

private const val CLASSIC_DISCOVER_POSTER_SCALE = 1.35f

internal fun buildDiscoverCatalogRow(
    catalog: DiscoverCatalog,
    uiState: SearchUiState
): CatalogRow = CatalogRow(
    addonId = catalog.addonId,
    addonName = catalog.addonName,
    addonBaseUrl = catalog.addonBaseUrl,
    catalogId = catalog.catalogId,
    catalogName = catalog.catalogName,
    type = ContentType.fromString(catalog.type),
    rawType = catalog.type,
    items = uiState.discoverResults,
    isLoading = uiState.discoverLoadingMore,
    hasMore = uiState.discoverHasMore || uiState.pendingDiscoverResults.isNotEmpty(),
    supportsSkip = catalog.supportsSkip || uiState.pendingDiscoverResults.isNotEmpty(),
    skipStep = catalog.skipStep
)

@Composable
internal fun DiscoverStatusPlaceholder(
    uiState: SearchUiState,
    selectedCatalog: DiscoverCatalog?,
    modifier: Modifier = Modifier
) {
    when {
        uiState.discoverLoading && uiState.discoverResults.isEmpty() -> {
            Box(
                modifier = modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                LoadingIndicator()
            }
        }

        uiState.discoverInitialized && selectedCatalog == null -> {
            EmptyScreenState(
                title = stringResource(R.string.discover_empty_no_catalog_title),
                subtitle = stringResource(R.string.discover_empty_no_catalog_subtitle),
                icon = Icons.Default.Search
            )
        }

        uiState.discoverInitialized && !uiState.discoverLoading && selectedCatalog != null -> {
            EmptyScreenState(
                title = stringResource(R.string.discover_empty_no_content_title),
                subtitle = stringResource(R.string.discover_empty_no_content_subtitle),
                icon = Icons.Default.Search
            )
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun DiscoverClassicContent(
    uiState: SearchUiState,
    posterCardStyle: PosterCardStyle,
    selectedCatalog: DiscoverCatalog?,
    filteredCatalogs: List<DiscoverCatalog>,
    availableTypes: List<String>,
    selectedTypeLabel: String,
    selectedCatalogLabel: String,
    selectedGenreLabel: String,
    genres: List<String>,
    expandedPicker: String?,
    onExpandedPickerChange: (String?) -> Unit,
    showBuiltInHeader: Boolean,
    watchedMovieIds: Set<String>,
    watchedSeriesIds: Set<String>,
    enrichedPreviews: State<Map<String, MetaPreview>>,
    trailerPreviewUrls: Map<String, String>,
    trailerPreviewAudioUrls: Map<String, String>,
    focusedItemIndex: Int,
    shouldRestoreFocusedItem: Boolean,
    blockFilterFocus: Boolean,
    onRestoreFocusedItemHandled: () -> Unit,
    onNavigateToDetail: (String, String, String) -> Unit,
    onDiscoverItemFocused: (Int) -> Unit,
    onItemFocus: (MetaPreview) -> Unit,
    onRequestTrailerPreview: (String, String, String?, String) -> Unit,
    onSelectType: (String) -> Unit,
    onSelectCatalog: (String) -> Unit,
    onSelectGenre: (String?) -> Unit,
    onLoadMore: () -> Unit,
    onItemLongPress: (MetaPreview, String) -> Unit,
    modifier: Modifier = Modifier
) {
    val classicPosterCardStyle = remember(posterCardStyle) {
        posterCardStyle.copy(
            width = posterCardStyle.width * CLASSIC_DISCOVER_POSTER_SCALE,
            height = posterCardStyle.height * CLASSIC_DISCOVER_POSTER_SCALE
        )
    }
    val globalLandscape = LocalLandscapePosterMode.current
    val filterFocusRequester = remember { FocusRequester() }
    val rowFocusRequester = remember { FocusRequester() }
    val rowListState = rememberLazyListState()
    var rowHasFocus by remember { mutableStateOf(false) }
    var activeItemIndex by remember { mutableIntStateOf(focusedItemIndex.coerceAtLeast(0)) }
    var focusedArtwork by remember { mutableStateOf<ClassicFocusArtwork?>(null) }
    var initialContentFocusRequested by rememberSaveable { mutableStateOf(false) }

    val filterKey = "${uiState.selectedDiscoverType}|${uiState.selectedDiscoverCatalogKey}|${uiState.selectedDiscoverGenre}"
    val catalogRow = remember(
        filterKey,
        selectedCatalog,
        uiState.discoverResults,
        uiState.discoverHasMore,
        uiState.pendingDiscoverResults,
        uiState.discoverLoadingMore
    ) {
        val catalog = selectedCatalog ?: return@remember null
        if (uiState.discoverResults.isEmpty()) return@remember null
        buildDiscoverCatalogRow(catalog, uiState)
    }

    LaunchedEffect(
        filterKey,
        catalogRow != null,
        catalogRow?.items?.size,
        uiState.discoverInitialized,
        uiState.discoverLoading,
        shouldRestoreFocusedItem,
        blockFilterFocus,
        expandedPicker
    ) {
        if (initialContentFocusRequested || shouldRestoreFocusedItem || blockFilterFocus || expandedPicker != null) {
            return@LaunchedEffect
        }
        val row = catalogRow
        if (row != null && row.items.isNotEmpty()) {
            initialContentFocusRequested = true
            rowFocusRequester.requestFocusAfterFrames(frames = 2)
        } else if (uiState.discoverInitialized && !uiState.discoverLoading) {
            initialContentFocusRequested = true
            filterFocusRequester.requestFocusAfterFrames(frames = 2)
        }
    }

    LaunchedEffect(filterKey) {
        activeItemIndex = 0
        focusedArtwork = null
        rowListState.scrollToItem(0)
    }

    LaunchedEffect(
        uiState.discoverClassicFocusGradientEnabled,
        rowHasFocus,
        activeItemIndex,
        uiState.discoverResults,
        enrichedPreviews.value,
        uiState.focusedPosterBackdropExpandEnabled,
        globalLandscape
    ) {
        if (!uiState.discoverClassicFocusGradientEnabled || !rowHasFocus) {
            focusedArtwork = null
            return@LaunchedEffect
        }
        val item = uiState.discoverResults.getOrNull(activeItemIndex) ?: return@LaunchedEffect
        if (!item.id.startsWith("__placeholder_")) {
            val enrichedItem = enrichedPreviews.value[item.id] ?: item
            focusedArtwork = enrichedItem.toClassicFocusArtwork(
                useBackdrop = uiState.focusedPosterBackdropExpandEnabled,
                useLandscape = globalLandscape
            )
        }
    }

    BackHandler(enabled = rowHasFocus && expandedPicker == null) {
        runCatching { filterFocusRequester.requestFocus() }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(NuvioTheme.colors.Background)
    ) {
        ClassicFocusGradientBackdrop(
            artworkProvider = { focusedArtwork },
            enabled = uiState.discoverClassicFocusGradientEnabled,
            modifier = Modifier.fillMaxSize()
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = if (showBuiltInHeader) NuvioTheme.spacing.lg else NuvioTheme.spacing.xl)
        ) {
            if (showBuiltInHeader) {
                Text(
                    text = stringResource(R.string.discover_title),
                    style = MaterialTheme.typography.headlineMedium,
                    color = NuvioTheme.colors.TextPrimary,
                    modifier = Modifier.padding(
                        start = NuvioTheme.spacing.xxxl,
                        end = NuvioTheme.spacing.xxxl,
                        bottom = NuvioTheme.spacing.md
                    )
                )
            }

            DiscoverSelectorBar(
                selectedType = uiState.selectedDiscoverType,
                selectedTypeLabel = selectedTypeLabel,
                availableTypes = availableTypes,
                selectedCatalogKey = uiState.selectedDiscoverCatalogKey,
                selectedCatalogLabel = selectedCatalogLabel,
                filteredCatalogs = filteredCatalogs,
                selectedGenre = uiState.selectedDiscoverGenre,
                selectedGenreLabel = selectedGenreLabel,
                genres = genres,
                expandedPicker = expandedPicker,
                onExpandedPickerChange = onExpandedPickerChange,
                onSelectType = onSelectType,
                onSelectCatalog = onSelectCatalog,
                onSelectGenre = onSelectGenre,
                filterFocusRequester = filterFocusRequester,
                downFocusRequester = if (catalogRow != null) rowFocusRequester else FocusRequester.Cancel,
                blockFilterFocus = blockFilterFocus,
                horizontalPadding = NuvioTheme.spacing.xxxl,
                maxMenuHeight = 320.dp
            )

            Spacer(modifier = Modifier.height(NuvioTheme.spacing.xl))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                if (catalogRow != null) {
                    val hasMoreToLoad = uiState.discoverHasMore || uiState.pendingDiscoverResults.isNotEmpty()
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { rowHasFocus = it.hasFocus }
                    ) {
                        CatalogRowSection(
                            catalogRow = catalogRow,
                            onItemClick = { id, type, addonBaseUrl ->
                                val clicked = uiState.discoverResults.firstOrNull { it.id == id }
                                val backdrop = enrichedPreviews.value[id]?.backdropUrl ?: clicked?.backdropUrl
                                HeroBackdropState.update(backdrop)
                                onNavigateToDetail(id, type, addonBaseUrl)
                            },
                            onSeeAll = onLoadMore,
                            showSeeAll = hasMoreToLoad && !uiState.discoverLoadingMore,
                            seeAllLabel = stringResource(R.string.discover_load_more),
                            posterCardStyle = classicPosterCardStyle,
                            showPosterLabels = uiState.posterLabelsEnabled,
                            showImdbRatings = uiState.homeImdbRatingsVisibility.showRatings,
                            showAddonName = uiState.catalogAddonNameEnabled,
                            showCatalogTypeSuffix = uiState.catalogTypeSuffixEnabled,
                            focusedPosterBackdropExpandEnabled = uiState.focusedPosterBackdropExpandEnabled,
                            focusedPosterBackdropExpandDelaySeconds = uiState.focusedPosterBackdropExpandDelaySeconds,
                            focusedPosterBackdropTrailerEnabled = uiState.focusedPosterBackdropTrailerEnabled,
                            focusedPosterBackdropTrailerMuted = uiState.focusedPosterBackdropTrailerMuted,
                            descriptionAutoScrollEnabled = uiState.heroDescriptionAutoScrollEnabled,
                            trailerPreviewUrls = trailerPreviewUrls,
                            trailerPreviewAudioUrls = trailerPreviewAudioUrls,
                            onRequestTrailerPreview = { meta ->
                                onRequestTrailerPreview(
                                    meta.id,
                                    meta.name,
                                    meta.releaseInfo,
                                    meta.apiType
                                )
                            },
                            onItemFocus = onItemFocus,
                            isItemWatched = { item ->
                                val isSeries = item.apiType.equals("series", ignoreCase = true) ||
                                    item.apiType.equals("tv", ignoreCase = true)
                                if (isSeries) item.id in watchedSeriesIds else item.id in watchedMovieIds
                            },
                            onItemLongPress = onItemLongPress,
                            enableRowFocusRestorer = true,
                            focusedItemIndex = if (shouldRestoreFocusedItem) focusedItemIndex else -1,
                            focusResetToken = filterKey,
                            onItemFocused = { index ->
                                activeItemIndex = index
                                if (shouldRestoreFocusedItem) {
                                    onRestoreFocusedItemHandled()
                                }
                                onDiscoverItemFocused(index)
                                if (hasMoreToLoad &&
                                    !uiState.discoverLoadingMore &&
                                    index >= (catalogRow.items.size - 6).coerceAtLeast(0)
                                ) {
                                    onLoadMore()
                                }
                            },
                            rowFocusRequester = rowFocusRequester,
                            upFocusRequester = filterFocusRequester,
                            listState = rowListState
                        )
                    }
                } else {
                    DiscoverStatusPlaceholder(uiState = uiState, selectedCatalog = selectedCatalog)
                }
            }
        }
    }
}

@Composable
internal fun DiscoverGridContent(
    uiState: SearchUiState,
    posterCardStyle: PosterCardStyle,
    selectedCatalog: DiscoverCatalog?,
    filteredCatalogs: List<DiscoverCatalog>,
    availableTypes: List<String>,
    selectedTypeLabel: String,
    selectedCatalogLabel: String,
    selectedGenreLabel: String,
    genres: List<String>,
    expandedPicker: String?,
    onExpandedPickerChange: (String?) -> Unit,
    showBuiltInHeader: Boolean,
    watchedMovieIds: Set<String>,
    watchedSeriesIds: Set<String>,
    focusedItemIndex: Int,
    shouldRestoreFocusedItem: Boolean,
    blockFilterFocus: Boolean,
    onRestoreFocusedItemHandled: () -> Unit,
    onNavigateToDetail: (String, String, String) -> Unit,
    onDiscoverItemFocused: (Int) -> Unit,
    onItemFocus: (MetaPreview) -> Unit,
    onSelectType: (String) -> Unit,
    onSelectCatalog: (String) -> Unit,
    onSelectGenre: (String?) -> Unit,
    onLoadMore: () -> Unit,
    onItemLongPress: (MetaPreview, String) -> Unit,
    modifier: Modifier = Modifier
) {
    val localContext = LocalContext.current
    val filterFocusRequester = remember { FocusRequester() }
    val firstGridItemFocusRequester = remember { FocusRequester() }
    var gridHasFocus by remember { mutableStateOf(false) }
    var initialContentFocusRequested by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(
        uiState.discoverResults.size,
        uiState.discoverInitialized,
        uiState.discoverLoading,
        shouldRestoreFocusedItem,
        blockFilterFocus,
        expandedPicker
    ) {
        if (initialContentFocusRequested || shouldRestoreFocusedItem || blockFilterFocus || expandedPicker != null) {
            return@LaunchedEffect
        }
        if (uiState.discoverResults.isNotEmpty()) {
            initialContentFocusRequested = true
            firstGridItemFocusRequester.requestFocusAfterFrames(frames = 2)
        } else if (uiState.discoverInitialized && !uiState.discoverLoading) {
            initialContentFocusRequested = true
            filterFocusRequester.requestFocusAfterFrames(frames = 2)
        }
    }

    BackHandler(enabled = gridHasFocus && expandedPicker == null) {
        runCatching { filterFocusRequester.requestFocus() }
    }

    val filterKey = "${uiState.selectedDiscoverType}|${uiState.selectedDiscoverCatalogKey}|${uiState.selectedDiscoverGenre}"

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(NuvioTheme.colors.Background)
            .padding(top = if (showBuiltInHeader) NuvioTheme.spacing.lg else NuvioTheme.spacing.xl)
    ) {
        if (showBuiltInHeader) {
            Text(
                text = stringResource(R.string.discover_title),
                style = MaterialTheme.typography.headlineMedium,
                color = NuvioTheme.colors.TextPrimary,
                modifier = Modifier.padding(
                    start = NuvioTheme.spacing.xxxl,
                    end = NuvioTheme.spacing.xxxl,
                    bottom = NuvioTheme.spacing.md
                )
            )
        }

        DiscoverSelectorBar(
            selectedType = uiState.selectedDiscoverType,
            selectedTypeLabel = selectedTypeLabel,
            availableTypes = availableTypes,
            selectedCatalogKey = uiState.selectedDiscoverCatalogKey,
            selectedCatalogLabel = selectedCatalogLabel,
            filteredCatalogs = filteredCatalogs,
            selectedGenre = uiState.selectedDiscoverGenre,
            selectedGenreLabel = selectedGenreLabel,
            genres = genres,
            expandedPicker = expandedPicker,
            onExpandedPickerChange = onExpandedPickerChange,
            onSelectType = onSelectType,
            onSelectCatalog = onSelectCatalog,
            onSelectGenre = onSelectGenre,
            filterFocusRequester = filterFocusRequester,
            downFocusRequester = if (uiState.discoverResults.isNotEmpty()) firstGridItemFocusRequester else FocusRequester.Cancel,
            blockFilterFocus = blockFilterFocus,
            horizontalPadding = NuvioTheme.spacing.xxxl,
            maxMenuHeight = 320.dp
        )

        selectedCatalog?.let { catalog ->
            val metadataSegments = buildList {
                add(catalog.addonName)
                if (uiState.catalogTypeSuffixEnabled) {
                    localizedContentType(localContext, catalog.type)
                        .takeIf { it.isNotEmpty() }
                        ?.let(::add)
                }
                uiState.selectedDiscoverGenre?.let { add(localizedGenreLabel(it)) }
            }
            Text(
                text = metadataSegments.joinToString(" • "),
                style = MaterialTheme.typography.bodySmall,
                color = NuvioTheme.colors.TextSecondary,
                modifier = Modifier.padding(
                    start = NuvioTheme.spacing.xxxl,
                    end = NuvioTheme.spacing.xxxl,
                    top = NuvioTheme.spacing.sm
                )
            )
        }

        Spacer(modifier = Modifier.height(NuvioTheme.spacing.md))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clipToBounds()
                .onFocusChanged { gridHasFocus = it.hasFocus }
        ) {
            if (uiState.discoverResults.isNotEmpty()) {
                DiscoverGrid(
                    items = uiState.discoverResults,
                    posterCardStyle = posterCardStyle,
                    showLabels = uiState.posterLabelsEnabled,
                    watchedMovieIds = watchedMovieIds,
                    watchedSeriesIds = watchedSeriesIds,
                    firstItemFocusRequester = firstGridItemFocusRequester,
                    focusedItemIndex = focusedItemIndex,
                    shouldRestoreFocusedItem = shouldRestoreFocusedItem,
                    onRestoreFocusedItemHandled = onRestoreFocusedItemHandled,
                    onItemFocused = { index ->
                        onDiscoverItemFocused(index)
                        uiState.discoverResults.getOrNull(index)?.let(onItemFocus)
                    },
                    pendingCount = uiState.pendingDiscoverResults.size,
                    canLoadMore = uiState.discoverHasMore,
                    isLoadingMore = uiState.discoverLoadingMore,
                    onLoadMore = onLoadMore,
                    onItemClick = { _, item ->
                        HeroBackdropState.update(item.backdropUrl)
                        onNavigateToDetail(
                            item.id,
                            item.apiType,
                            selectedCatalog?.addonBaseUrl.orEmpty()
                        )
                    },
                    onItemLongPress = { item ->
                        onItemLongPress(item, selectedCatalog?.addonBaseUrl.orEmpty())
                    },
                    filterKey = filterKey
                )
            } else {
                DiscoverStatusPlaceholder(uiState = uiState, selectedCatalog = selectedCatalog)
            }
        }
    }
}

@Composable
private fun DiscoverGrid(
    items: List<MetaPreview>,
    posterCardStyle: PosterCardStyle,
    showLabels: Boolean,
    watchedMovieIds: Set<String> = emptySet(),
    watchedSeriesIds: Set<String> = emptySet(),
    firstItemFocusRequester: FocusRequester,
    focusedItemIndex: Int,
    shouldRestoreFocusedItem: Boolean,
    onRestoreFocusedItemHandled: () -> Unit,
    onItemFocused: (Int) -> Unit,
    pendingCount: Int,
    canLoadMore: Boolean,
    isLoadingMore: Boolean,
    onLoadMore: () -> Unit,
    onItemClick: (Int, MetaPreview) -> Unit,
    onItemLongPress: (MetaPreview) -> Unit = {},
    filterKey: String = ""
) {
    val restoreFocusRequester = remember { FocusRequester() }
    val gridState = rememberLazyGridState()
    var pendingFocusOnNewItemIndex by remember { mutableStateOf<Int?>(null) }

    var previousFilterKey by remember { mutableStateOf(filterKey) }
    LaunchedEffect(filterKey) {
        if (filterKey != previousFilterKey) {
            gridState.scrollToItem(0, 0)
            previousFilterKey = filterKey
        }
    }

    var localRestoreFocusedItemIndex by remember { mutableStateOf(-1) }
    var localShouldRestoreFocusedItem by remember { mutableStateOf(false) }
    val effectiveFocusedItemIndex = if (localShouldRestoreFocusedItem) {
        localRestoreFocusedItemIndex
    } else {
        focusedItemIndex
    }
    val effectiveShouldRestoreFocusedItem = shouldRestoreFocusedItem || localShouldRestoreFocusedItem
    val actionType = when {
        pendingCount > 0 -> DiscoverGridAction.ShowMore
        isLoadingMore -> DiscoverGridAction.Loading
        canLoadMore -> DiscoverGridAction.LoadMore
        else -> DiscoverGridAction.None
    }
    val totalCells = items.size + if (actionType != DiscoverGridAction.None) 1 else 0
    val hasActionCell = actionType != DiscoverGridAction.None

    val globalLandscape = LocalLandscapePosterMode.current
    val adaptiveStyle = remember(posterCardStyle) {
        val cardWidth = posterCardStyle.width
        posterCardStyle.copy(
            width = cardWidth,
            height = cardWidth * 1.5f
        )
    }

    LaunchedEffect(effectiveShouldRestoreFocusedItem, effectiveFocusedItemIndex, totalCells) {
        if (!effectiveShouldRestoreFocusedItem) return@LaunchedEffect
        if (effectiveFocusedItemIndex !in 0 until totalCells) {
            if (localShouldRestoreFocusedItem) {
                localShouldRestoreFocusedItem = false
                localRestoreFocusedItemIndex = -1
            } else {
                onRestoreFocusedItemHandled()
            }
            return@LaunchedEffect
        }
        runCatching { restoreFocusRequester.requestFocus() }
        repeat(2) { withFrameNanos { } }
        runCatching { restoreFocusRequester.requestFocus() }
        if (localShouldRestoreFocusedItem) {
            localShouldRestoreFocusedItem = false
            localRestoreFocusedItemIndex = -1
        } else {
            onRestoreFocusedItemHandled()
        }
    }

    LaunchedEffect(items.size, pendingFocusOnNewItemIndex) {
        val targetIndex = pendingFocusOnNewItemIndex ?: return@LaunchedEffect
        if (items.size <= targetIndex) return@LaunchedEffect
        pendingFocusOnNewItemIndex = null
        localRestoreFocusedItemIndex = targetIndex
        localShouldRestoreFocusedItem = true
    }

    val shouldAutoLoad = canLoadMore && !isLoadingMore && items.isNotEmpty()
    LaunchedEffect(gridState.firstVisibleItemIndex, items.size, shouldAutoLoad) {
        if (!shouldAutoLoad) return@LaunchedEffect
        val lastVisible = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: return@LaunchedEffect
        if (lastVisible >= items.size - 6) {
            onLoadMore()
        }
    }

    val itemFocusRequesters = remember { mutableMapOf<Int, FocusRequester>() }
    val focusedItemRequester = remember(focusedItemIndex) {
        itemFocusRequesters.getOrPut(focusedItemIndex) { FocusRequester() }
    }
    var fastScrollStartColumn by remember { mutableStateOf<Int?>(null) }

    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Adaptive(
            minSize = if (globalLandscape) posterCardStyle.height else adaptiveStyle.width
        ),
        modifier = Modifier
            .fillMaxSize()
            .focusRestorer { focusedItemRequester }
            .dpadVerticalFastScroll(
                scrollableState = gridState,
                onFastScrollingChanged = { active ->
                    if (active) {
                        fastScrollStartColumn = gridState.layoutInfo
                            .visibleItemsInfo
                            .firstOrNull { it.index == focusedItemIndex }
                            ?.column
                    }
                },
                resolveVerticalLanding = { sign ->
                    val contentVisible = gridState.layoutInfo.visibleItemsInfo
                        .filter { it.index < items.size }
                    if (contentVisible.isEmpty()) {
                        null
                    } else {
                        val col = fastScrollStartColumn
                        val sameColumn = if (col != null) {
                            contentVisible.filter { it.column == col }
                        } else {
                            emptyList()
                        }
                        val target = when {
                            sameColumn.isNotEmpty() && sign > 0 -> sameColumn.last()
                            sameColumn.isNotEmpty() && sign < 0 -> sameColumn.first()
                            sign > 0 -> contentVisible.last()
                            else -> contentVisible.first()
                        }
                        val requester = itemFocusRequesters[target.index]
                        runCatching { requester?.requestFocus() }
                        null
                    }
                }
            ),
        contentPadding = PaddingValues(
            start = NuvioTheme.spacing.xxxl,
            end = NuvioTheme.spacing.xxxl,
            top = NuvioTheme.spacing.xs,
            bottom = NuvioTheme.spacing.xxl
        ),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.lg)
    ) {
        itemsIndexed(
            items = items,
            key = { index, item -> item.id.ifEmpty { "discover_$index" } },
            contentType = { _, _ -> "content_card" }
        ) { index, item ->
            val itemFocusReq = remember(index) { itemFocusRequesters.getOrPut(index) { FocusRequester() } }
            val focusReq = when {
                effectiveShouldRestoreFocusedItem && index == effectiveFocusedItemIndex -> restoreFocusRequester
                index == 0 -> firstItemFocusRequester
                else -> itemFocusReq
            }
            GridContentCard(
                item = item,
                onClick = { onItemClick(index, item) },
                onLongPress = { onItemLongPress(item) },
                posterCardStyle = adaptiveStyle,
                showLabel = showLabels,
                isWatched = run {
                    val isSeries = item.apiType.equals("series", ignoreCase = true) ||
                        item.apiType.equals("tv", ignoreCase = true)
                    if (isSeries) item.id in watchedSeriesIds else item.id in watchedMovieIds
                },
                modifier = Modifier
                    .padding(top = 3.dp)
                    .width(adaptiveStyle.width),
                focusRequester = focusReq,
                onFocused = { onItemFocused(index) }
            )
        }

        if (hasActionCell) {
            item(
                key = "discover_action",
                contentType = "action_card"
            ) {
                val actionIndex = items.size
                val focusReq = when {
                    effectiveShouldRestoreFocusedItem && actionIndex == effectiveFocusedItemIndex -> restoreFocusRequester
                    items.isEmpty() -> firstItemFocusRequester
                    else -> null
                }
                DiscoverActionCard(
                    actionType = actionType,
                    posterCardStyle = adaptiveStyle,
                    modifier = Modifier
                        .padding(top = 3.dp)
                        .width(adaptiveStyle.width),
                    focusRequester = focusReq,
                    onFocused = { onItemFocused(actionIndex) },
                    onClick = {
                        when (actionType) {
                            DiscoverGridAction.ShowMore,
                            DiscoverGridAction.LoadMore -> {
                                pendingFocusOnNewItemIndex = items.size
                                onLoadMore()
                            }
                            DiscoverGridAction.Loading,
                            DiscoverGridAction.None -> Unit
                        }
                    }
                )
            }
        }
    }
}

private sealed class DiscoverGridAction {
    object None : DiscoverGridAction()
    object ShowMore : DiscoverGridAction()
    object LoadMore : DiscoverGridAction()
    object Loading : DiscoverGridAction()
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun DiscoverActionCard(
    actionType: DiscoverGridAction,
    posterCardStyle: PosterCardStyle,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    onFocused: () -> Unit = {},
    onClick: () -> Unit
) {
    val cardShape = RoundedCornerShape(posterCardStyle.cornerRadius)
    val title = when (actionType) {
        DiscoverGridAction.ShowMore,
        DiscoverGridAction.LoadMore -> stringResource(R.string.discover_load_more)
        DiscoverGridAction.Loading -> stringResource(R.string.discover_loading)
        DiscoverGridAction.None -> ""
    }
    val cardDepthStyle = LocalCardDepthStyle.current
    val globalLandscape = LocalLandscapePosterMode.current
    val endKey = RtlKeyUtils.endDpadKey(LocalLayoutDirection.current == LayoutDirection.Rtl)

    Column(
        modifier = modifier.then(
            if (globalLandscape) Modifier.fillMaxWidth() else Modifier.width(posterCardStyle.width)
        )
    ) {
        Card(
            onClick = onClick,
            modifier = Modifier
                .then(
                    if (globalLandscape) Modifier.fillMaxWidth().aspectRatio(PosterShape.LANDSCAPE.aspectRatio())
                    else Modifier.width(posterCardStyle.width).height(posterCardStyle.height)
                )
                .focusProperties { canFocus = actionType != DiscoverGridAction.Loading }
                .onPreviewKeyEvent { event ->
                    actionType != DiscoverGridAction.None &&
                        event.nativeKeyEvent.action == AndroidKeyEvent.ACTION_DOWN &&
                        event.nativeKeyEvent.keyCode == endKey
                }
                .onFocusChanged { state -> if (state.isFocused) onFocused() }
                .then(
                    if (focusRequester != null) Modifier.focusRequester(focusRequester)
                    else Modifier
                ),
            shape = CardDefaults.shape(shape = cardShape),
            colors = CardDefaults.colors(
                containerColor = NuvioTheme.colors.BackgroundCard,
                focusedContainerColor = NuvioTheme.colors.FocusBackground
            ),
            border = CardDefaults.border(
                focusedBorder = Border(
                    border = NuvioTheme.focusRing.border(posterCardStyle.focusedBorderWidth),
                    shape = cardShape
                )
            ),
            scale = CardDefaults.scale(focusedScale = posterCardStyle.focusedScale)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(cardShape)
                    .nuvioCardDepth(
                        shape = cardShape,
                        surface = CardDepthSurface.POSTERS,
                        style = cardDepthStyle
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (actionType == DiscoverGridAction.Loading) {
                    LoadingIndicator()
                } else {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = null,
                            modifier = Modifier.size(NuvioTheme.spacing.xxl),
                            tint = NuvioTheme.colors.TextSecondary
                        )
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleSmall,
                            color = NuvioTheme.colors.TextSecondary
                        )
                    }
                }
            }
        }
    }
}
