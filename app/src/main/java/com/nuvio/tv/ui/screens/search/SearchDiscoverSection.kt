@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.ui.ExperimentalComposeUiApi::class
)

package com.nuvio.tv.ui.screens.search

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MenuDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.LocalContentFocusRequester
import com.nuvio.tv.LocalSidebarExpanded
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.FocusedPosterTrailerPlaybackTarget
import com.nuvio.tv.domain.model.HomeLayout
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.stableItemKey
import com.nuvio.tv.ui.components.EmptyScreenState
import com.nuvio.tv.ui.components.LoadingIndicator
import com.nuvio.tv.ui.components.PosterCardDefaults
import com.nuvio.tv.ui.components.PosterCardStyle
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import com.nuvio.tv.ui.screens.home.DISCOVER_HERO_TRAILER_OWNER
import com.nuvio.tv.ui.screens.home.FocusedCatalogSelection
import com.nuvio.tv.ui.screens.home.HeroCarouselRow
import com.nuvio.tv.ui.screens.home.HeroPreview
import com.nuvio.tv.ui.screens.home.HeroTitleBlock
import com.nuvio.tv.ui.screens.home.MODERN_HERO_FOCUS_DEBOUNCE_MS
import com.nuvio.tv.ui.screens.home.MODERN_HERO_MEDIA_WIDTH_FRACTION
import com.nuvio.tv.ui.screens.home.MODERN_HERO_TEXT_WIDTH_FRACTION
import com.nuvio.tv.ui.screens.home.MODERN_ROW_HEADER_MEASUREMENT_SAMPLE
import com.nuvio.tv.ui.screens.home.MODERN_ROW_TITLE_BOTTOM_SPACING
import com.nuvio.tv.ui.screens.home.ModernCarouselItem
import com.nuvio.tv.ui.screens.home.ModernHeroScene
import com.nuvio.tv.ui.screens.home.ModernHeroSceneState
import com.nuvio.tv.ui.screens.home.ModernPayload
import com.nuvio.tv.ui.screens.home.ModernRowSection
import com.nuvio.tv.ui.screens.home.buildCatalogItem
import com.nuvio.tv.ui.screens.home.extractYearText
import com.nuvio.tv.ui.screens.home.firstNonBlank
import com.nuvio.tv.ui.screens.home.isSeriesType
import com.nuvio.tv.ui.theme.NuvioMotion
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.util.StableRef
import com.nuvio.tv.ui.util.asStable
import com.nuvio.tv.ui.util.contentTextDirection
import com.nuvio.tv.ui.util.formatHeroRuntime
import com.nuvio.tv.ui.util.localizedContentType
import com.nuvio.tv.ui.util.localizedGenreLabel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal data class SearchModernMetrics(
    val useLandscapePosters: Boolean,
    val alwaysShowLandscapeClearlogo: Boolean,
    val fullScreenBackdrop: Boolean,
    val trailerPlaybackTarget: FocusedPosterTrailerPlaybackTarget,
    val effectiveAutoplayEnabled: Boolean,
    val effectiveExpandEnabled: Boolean,
    val shouldActivateFocusedPosterFlow: Boolean,
    val portraitCatalogCardWidth: Dp,
    val portraitCatalogCardHeight: Dp,
    val landscapeCatalogCardWidth: Dp,
    val landscapeCatalogCardHeight: Dp,
    val rowHorizontalPadding: Dp,
    val screenHeight: Dp,
    val rowsViewportHeight: Dp,
    val rowTitleHeight: Dp,
    val heroBackdropHeight: Dp,
    val heroMediaWidthPx: Int,
    val heroMediaHeightPx: Int,
    val heroMetadataModifier: Modifier
)

@Composable
internal fun rememberSearchModernMetrics(
    uiState: SearchUiState,
    fullScreenBackdrop: Boolean = uiState.modernHeroFullScreenBackdropEnabled
): SearchModernMetrics {
    val localDensity = LocalDensity.current
    val localConfiguration = LocalConfiguration.current
    val screenWidth = localConfiguration.screenWidthDp.dp
    val screenHeight = localConfiguration.screenHeightDp.dp

    val useLandscapePosters = uiState.modernLandscapePostersEnabled
    val alwaysShowLandscapeClearlogo = uiState.alwaysShowLandscapeClearlogo
    val trailerPlaybackTarget = uiState.focusedPosterBackdropTrailerPlaybackTarget
    val effectiveAutoplayEnabled =
        uiState.focusedPosterBackdropTrailerEnabled &&
            (useLandscapePosters || uiState.focusedPosterBackdropExpandEnabled)
    val landscapeExpandedCardMode =
        useLandscapePosters &&
            effectiveAutoplayEnabled &&
            trailerPlaybackTarget == FocusedPosterTrailerPlaybackTarget.EXPANDED_CARD
    val effectiveExpandEnabled =
        (uiState.focusedPosterBackdropExpandEnabled && !useLandscapePosters) ||
            landscapeExpandedCardMode
    val shouldActivateFocusedPosterFlow =
        effectiveExpandEnabled ||
            (effectiveAutoplayEnabled &&
                trailerPlaybackTarget != FocusedPosterTrailerPlaybackTarget.EXPANDED_CARD)

    val portraitBaseWidth = uiState.posterCardWidthDp.dp
    val portraitBaseHeight = uiState.posterCardHeightDp.dp
    val portraitCatalogCardWidth = portraitBaseWidth * 0.84f * 1.08f
    val portraitCatalogCardHeight = portraitBaseHeight * 0.84f * 1.08f
    val landscapeCatalogCardWidth = portraitBaseWidth * 1.24f * 1.34f
    val landscapeCatalogCardHeight = landscapeCatalogCardWidth / 1.77f
    val rowHorizontalPadding = 52.dp
    val rowsViewportHeightFraction = if (useLandscapePosters) 0.49f else 0.52f
    val rowsViewportHeight = remember(screenHeight, rowsViewportHeightFraction) {
        screenHeight * rowsViewportHeightFraction
    }
    val rowTitleLineHeight = MaterialTheme.typography.titleMedium.lineHeight
    val rowTitleHeight = remember(rowTitleLineHeight, localDensity) {
        with(localDensity) {
            runCatching { rowTitleLineHeight.toDp() }
                .getOrDefault(NuvioTheme.spacing.xl)
        }
    }
    val heroBackdropHeight = remember(screenHeight, rowsViewportHeight, rowTitleHeight) {
        (screenHeight - rowsViewportHeight + rowTitleHeight + 14.dp).coerceAtMost(screenHeight)
    }
    val heroMediaWidthPx = remember(screenWidth, localDensity, fullScreenBackdrop) {
        with(localDensity) {
            if (fullScreenBackdrop) screenWidth.roundToPx()
            else (screenWidth * MODERN_HERO_MEDIA_WIDTH_FRACTION).roundToPx()
        }.coerceAtLeast(1)
    }
    val heroMediaHeightPx = remember(heroBackdropHeight, screenHeight, localDensity, fullScreenBackdrop) {
        with(localDensity) {
            if (fullScreenBackdrop) screenHeight.roundToPx()
            else heroBackdropHeight.roundToPx()
        }.coerceAtLeast(1)
    }
    val heroMetadataModifier = remember(rowHorizontalPadding, rowsViewportHeight) {
        Modifier
            .padding(
                start = rowHorizontalPadding,
                end = NuvioTheme.spacing.xxxl,
                bottom = rowsViewportHeight + NuvioTheme.spacing.lg
            )
            .fillMaxWidth(MODERN_HERO_TEXT_WIDTH_FRACTION)
    }

    return SearchModernMetrics(
        useLandscapePosters = useLandscapePosters,
        alwaysShowLandscapeClearlogo = alwaysShowLandscapeClearlogo,
        fullScreenBackdrop = fullScreenBackdrop,
        trailerPlaybackTarget = trailerPlaybackTarget,
        effectiveAutoplayEnabled = effectiveAutoplayEnabled,
        effectiveExpandEnabled = effectiveExpandEnabled,
        shouldActivateFocusedPosterFlow = shouldActivateFocusedPosterFlow,
        portraitCatalogCardWidth = portraitCatalogCardWidth,
        portraitCatalogCardHeight = portraitCatalogCardHeight,
        landscapeCatalogCardWidth = landscapeCatalogCardWidth,
        landscapeCatalogCardHeight = landscapeCatalogCardHeight,
        rowHorizontalPadding = rowHorizontalPadding,
        screenHeight = screenHeight,
        rowsViewportHeight = rowsViewportHeight,
        rowTitleHeight = rowTitleHeight,
        heroBackdropHeight = heroBackdropHeight,
        heroMediaWidthPx = heroMediaWidthPx,
        heroMediaHeightPx = heroMediaHeightPx,
        heroMetadataModifier = heroMetadataModifier
    )
}

internal fun resolveSearchModernHeroState(
    activeCarouselItem: ModernCarouselItem?,
    enrichedPreviews: Map<String, MetaPreview>,
    enrichingItemId: String?,
    failedEnrichmentIds: Set<String>,
    heroEnrichmentEnabled: Boolean,
    showFullReleaseDate: Boolean
): Triple<String?, HeroPreview?, Boolean> {
    val activeItemId = activeCarouselItem?.metaPreview?.id
    val enrichmentActive = enrichingItemId != null && enrichingItemId == activeItemId

    val enrichedItem = activeItemId?.let { enrichedPreviews[it] }
    val enrichedHero = if (enrichedItem != null) {
        HeroPreview(
            title = enrichedItem.name,
            logo = enrichedItem.logo,
            description = enrichedItem.description,
            contentTypeText = activeCarouselItem.heroPreview.contentTypeText,
            isSeries = isSeriesType(enrichedItem.apiType),
            yearText = extractYearText(enrichedItem.type, enrichedItem.releaseInfo, enrichedItem.released, showFullReleaseDate)
                ?: activeCarouselItem.heroPreview.yearText,
            runtimeText = formatHeroRuntime(enrichedItem.runtime)
                ?: activeCarouselItem.heroPreview.runtimeText,
            imdbText = enrichedItem.imdbRating?.let { String.format(java.util.Locale.US, "%.1f", it) },
            ageRatingText = enrichedItem.ageRating,
            statusText = enrichedItem.status,
            countryText = enrichedItem.country,
            languageText = enrichedItem.language?.uppercase(),
            genres = enrichedItem.genres.take(3).asStable(),
            poster = enrichedItem.poster,
            backdrop = enrichedItem.backdropUrl,
            imageUrl = activeCarouselItem.heroPreview.imageUrl,
            mdbListRatings = enrichedItem.mdbListRatings,
            mdbListRatingOrder = enrichedItem.mdbListRatingOrder,
            frozenBackdropUrl = activeCarouselItem.heroPreview.frozenBackdropUrl,
            frozenLogoUrl = activeCarouselItem.heroPreview.frozenLogoUrl
        )
    } else null

    val resolvedHero = when {
        activeCarouselItem == null -> null
        enrichmentActive -> activeCarouselItem.heroPreview
        enrichedHero != null -> enrichedHero
        else -> activeCarouselItem.heroPreview
    }

    val enrichmentFailed = activeItemId != null && activeItemId in failedEnrichmentIds
    val effectiveEnrichmentActive = activeCarouselItem != null && (
        enrichmentActive ||
            (enrichedHero == null && activeItemId != null && heroEnrichmentEnabled && !enrichmentFailed)
        )

    val heroBackdrop = firstNonBlank(
        resolvedHero?.backdrop,
        resolvedHero?.imageUrl,
        resolvedHero?.poster
    )

    return Triple(heroBackdrop, resolvedHero, effectiveEnrichmentActive)
}

@Composable
internal fun rememberSearchPosterCardStyle(
    widthDp: Int,
    cornerRadiusDp: Int
): PosterCardStyle = remember(widthDp, cornerRadiusDp) {
    val computedHeightDp = (widthDp * 1.5f).roundToInt()
    PosterCardStyle(
        width = widthDp.dp,
        height = computedHeightDp.dp,
        cornerRadius = cornerRadiusDp.dp,
        focusedBorderWidth = PosterCardDefaults.Style.focusedBorderWidth,
        focusedScale = PosterCardDefaults.Style.focusedScale
    )
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun DiscoverSection(
    uiState: SearchUiState,
    watchedMovieIds: Set<String> = emptySet(),
    watchedSeriesIds: Set<String> = emptySet(),
    enrichingItemId: State<String?>,
    enrichedPreviews: State<Map<String, MetaPreview>>,
    failedEnrichmentIds: State<Set<String>>,
    trailerPreviewUrls: Map<String, String> = emptyMap(),
    trailerPreviewAudioUrls: Map<String, String> = emptyMap(),
    showBuiltInHeader: Boolean = true,
    focusedItemIndex: Int,
    shouldRestoreFocusedItem: Boolean,
    blockFilterFocus: Boolean = false,
    onRestoreFocusedItemHandled: () -> Unit,
    onNavigateToDetail: (String, String, String) -> Unit,
    onDiscoverItemFocused: (Int) -> Unit,
    onItemFocus: (MetaPreview) -> Unit,
    onPreloadAdjacentItem: (MetaPreview) -> Unit,
    onRequestTrailerPreview: (String, String, String?, String) -> Unit,
    onSelectType: (String) -> Unit,
    onSelectCatalog: (String) -> Unit,
    onSelectGenre: (String?) -> Unit,
    onLoadMore: () -> Unit,
    onItemLongPress: (MetaPreview, String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier
) {
    val selectedCatalog = uiState.discoverCatalogs.firstOrNull { it.key == uiState.selectedDiscoverCatalogKey }
    val filteredCatalogs = uiState.discoverCatalogs.filter { it.type == uiState.selectedDiscoverType }
    val genres = selectedCatalog?.genres.orEmpty()
    val hasGenres = genres.isNotEmpty()
    var expandedPicker by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(hasGenres) {
        if (!hasGenres && expandedPicker == "genre") {
            expandedPicker = null
        }
    }

    val localContext = LocalContext.current
    val availableTypes = remember(uiState.discoverCatalogs) {
        uiState.discoverCatalogs.map { it.type }.distinct()
    }
    val selectedTypeLabel = localizedContentType(localContext, uiState.selectedDiscoverType)
    val selectedCatalogLabel = selectedCatalog?.catalogName ?: stringResource(R.string.discover_select_catalog)
    val selectedGenreLabel = uiState.selectedDiscoverGenre?.let { localizedGenreLabel(it) }
        ?: stringResource(R.string.discover_genre_default)
    val posterCardStyle = rememberSearchPosterCardStyle(
        widthDp = uiState.posterCardWidthDp,
        cornerRadiusDp = uiState.posterCardCornerRadiusDp
    )

    when (uiState.discoverLayout) {
        HomeLayout.CLASSIC -> DiscoverClassicContent(
            uiState = uiState,
            posterCardStyle = posterCardStyle,
            selectedCatalog = selectedCatalog,
            filteredCatalogs = filteredCatalogs,
            availableTypes = availableTypes,
            selectedTypeLabel = selectedTypeLabel,
            selectedCatalogLabel = selectedCatalogLabel,
            selectedGenreLabel = selectedGenreLabel,
            genres = genres,
            expandedPicker = expandedPicker,
            onExpandedPickerChange = { expandedPicker = it },
            showBuiltInHeader = showBuiltInHeader,
            watchedMovieIds = watchedMovieIds,
            watchedSeriesIds = watchedSeriesIds,
            enrichedPreviews = enrichedPreviews,
            trailerPreviewUrls = trailerPreviewUrls,
            trailerPreviewAudioUrls = trailerPreviewAudioUrls,
            focusedItemIndex = focusedItemIndex,
            shouldRestoreFocusedItem = shouldRestoreFocusedItem,
            blockFilterFocus = blockFilterFocus,
            onRestoreFocusedItemHandled = onRestoreFocusedItemHandled,
            onNavigateToDetail = onNavigateToDetail,
            onDiscoverItemFocused = onDiscoverItemFocused,
            onItemFocus = onItemFocus,
            onRequestTrailerPreview = onRequestTrailerPreview,
            onSelectType = onSelectType,
            onSelectCatalog = onSelectCatalog,
            onSelectGenre = onSelectGenre,
            onLoadMore = onLoadMore,
            onItemLongPress = onItemLongPress,
            modifier = modifier
        )

        HomeLayout.GRID -> DiscoverGridContent(
            uiState = uiState,
            posterCardStyle = posterCardStyle,
            selectedCatalog = selectedCatalog,
            filteredCatalogs = filteredCatalogs,
            availableTypes = availableTypes,
            selectedTypeLabel = selectedTypeLabel,
            selectedCatalogLabel = selectedCatalogLabel,
            selectedGenreLabel = selectedGenreLabel,
            genres = genres,
            expandedPicker = expandedPicker,
            onExpandedPickerChange = { expandedPicker = it },
            showBuiltInHeader = showBuiltInHeader,
            watchedMovieIds = watchedMovieIds,
            watchedSeriesIds = watchedSeriesIds,
            focusedItemIndex = focusedItemIndex,
            shouldRestoreFocusedItem = shouldRestoreFocusedItem,
            blockFilterFocus = blockFilterFocus,
            onRestoreFocusedItemHandled = onRestoreFocusedItemHandled,
            onNavigateToDetail = onNavigateToDetail,
            onDiscoverItemFocused = onDiscoverItemFocused,
            onItemFocus = onItemFocus,
            onSelectType = onSelectType,
            onSelectCatalog = onSelectCatalog,
            onSelectGenre = onSelectGenre,
            onLoadMore = onLoadMore,
            onItemLongPress = onItemLongPress,
            modifier = modifier
        )

        HomeLayout.MODERN -> DiscoverModernContent(
            uiState = uiState,
            selectedCatalog = selectedCatalog,
            filteredCatalogs = filteredCatalogs,
            availableTypes = availableTypes,
            selectedTypeLabel = selectedTypeLabel,
            selectedCatalogLabel = selectedCatalogLabel,
            selectedGenreLabel = selectedGenreLabel,
            genres = genres,
            expandedPicker = expandedPicker,
            onExpandedPickerChange = { expandedPicker = it },
            watchedMovieIds = watchedMovieIds,
            watchedSeriesIds = watchedSeriesIds,
            enrichingItemId = enrichingItemId,
            enrichedPreviews = enrichedPreviews,
            failedEnrichmentIds = failedEnrichmentIds,
            trailerPreviewUrls = trailerPreviewUrls,
            trailerPreviewAudioUrls = trailerPreviewAudioUrls,
            showBuiltInHeader = showBuiltInHeader,
            focusedItemIndex = focusedItemIndex,
            shouldRestoreFocusedItem = shouldRestoreFocusedItem,
            blockFilterFocus = blockFilterFocus,
            onRestoreFocusedItemHandled = onRestoreFocusedItemHandled,
            onNavigateToDetail = onNavigateToDetail,
            onDiscoverItemFocused = onDiscoverItemFocused,
            onItemFocus = onItemFocus,
            onPreloadAdjacentItem = onPreloadAdjacentItem,
            onRequestTrailerPreview = onRequestTrailerPreview,
            onSelectType = onSelectType,
            onSelectCatalog = onSelectCatalog,
            onSelectGenre = onSelectGenre,
            onLoadMore = onLoadMore,
            onItemLongPress = onItemLongPress,
            modifier = modifier
        )
    }
}

@Composable
private fun DiscoverModernContent(
    uiState: SearchUiState,
    selectedCatalog: DiscoverCatalog?,
    filteredCatalogs: List<DiscoverCatalog>,
    availableTypes: List<String>,
    selectedTypeLabel: String,
    selectedCatalogLabel: String,
    selectedGenreLabel: String,
    genres: List<String>,
    expandedPicker: String?,
    onExpandedPickerChange: (String?) -> Unit,
    watchedMovieIds: Set<String> = emptySet(),
    watchedSeriesIds: Set<String> = emptySet(),
    enrichingItemId: State<String?>,
    enrichedPreviews: State<Map<String, MetaPreview>>,
    failedEnrichmentIds: State<Set<String>>,
    trailerPreviewUrls: Map<String, String> = emptyMap(),
    trailerPreviewAudioUrls: Map<String, String> = emptyMap(),
    showBuiltInHeader: Boolean = true,
    focusedItemIndex: Int,
    shouldRestoreFocusedItem: Boolean,
    blockFilterFocus: Boolean = false,
    onRestoreFocusedItemHandled: () -> Unit,
    onNavigateToDetail: (String, String, String) -> Unit,
    onDiscoverItemFocused: (Int) -> Unit,
    onItemFocus: (MetaPreview) -> Unit,
    onPreloadAdjacentItem: (MetaPreview) -> Unit,
    onRequestTrailerPreview: (String, String, String?, String) -> Unit,
    onSelectType: (String) -> Unit,
    onSelectCatalog: (String) -> Unit,
    onSelectGenre: (String?) -> Unit,
    onLoadMore: () -> Unit,
    onItemLongPress: (MetaPreview, String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier
) {
    val filterFocusRequester = remember { FocusRequester() }
    val rowFocusRequester = remember { FocusRequester() }
    val contentFocusRequester = LocalContentFocusRequester.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val sidebarExpanded = LocalSidebarExpanded.current
    val isSidebarExpanded = remember(sidebarExpanded) { derivedStateOf { sidebarExpanded } }
    val defaultBringIntoViewSpec = LocalBringIntoViewSpec.current
    val coroutineScope = rememberCoroutineScope()

    val localDensity = LocalDensity.current
    val localConfiguration = LocalConfiguration.current
    val screenWidth = localConfiguration.screenWidthDp.dp
    val screenHeight = localConfiguration.screenHeightDp.dp

    val metrics = rememberSearchModernMetrics(
        uiState = uiState,
        fullScreenBackdrop = uiState.discoverModernHeroFullScreenBackdropEnabled
    )
    val useLandscapePosters = metrics.useLandscapePosters
    val alwaysShowLandscapeClearlogo = metrics.alwaysShowLandscapeClearlogo
    val fullScreenBackdrop = metrics.fullScreenBackdrop
    val trailerPlaybackTarget = metrics.trailerPlaybackTarget
    val effectiveAutoplayEnabled = metrics.effectiveAutoplayEnabled
    val effectiveExpandEnabled = metrics.effectiveExpandEnabled
    val shouldActivateFocusedPosterFlow = metrics.shouldActivateFocusedPosterFlow
    val portraitCatalogCardWidth = metrics.portraitCatalogCardWidth
    val portraitCatalogCardHeight = metrics.portraitCatalogCardHeight
    val landscapeCatalogCardWidth = metrics.landscapeCatalogCardWidth
    val landscapeCatalogCardHeight = metrics.landscapeCatalogCardHeight
    val rowHorizontalPadding = metrics.rowHorizontalPadding
    val rowsViewportHeight = metrics.rowsViewportHeight

    val filterKey = "${uiState.selectedDiscoverType}|${uiState.selectedDiscoverCatalogKey}|${uiState.selectedDiscoverGenre}"
    val rowKey = "discover_$filterKey"

    val strTypeMovie = stringResource(R.string.type_movie)
    val strTypeSeries = stringResource(R.string.type_series)

    val cachedCarouselItems = remember { mutableMapOf<String, ModernCarouselItem>() }
    val carouselRow = remember(
        rowKey,
        selectedCatalog,
        uiState.discoverResults,
        uiState.discoverHasMore,
        uiState.pendingDiscoverResults,
        uiState.discoverLoadingMore,
        useLandscapePosters,
        uiState.catalogTypeSuffixEnabled,
        uiState.showFullReleaseDate,
        uiState.homeImdbRatingsVisibility,
        strTypeMovie,
        strTypeSeries
    ) {
        val catalog = selectedCatalog ?: return@remember null
        if (uiState.discoverResults.isEmpty()) return@remember null
        val catalogRow = buildDiscoverCatalogRow(catalog, uiState)
        val occurrences = mutableMapOf<String, Int>()
        val mappedItems = catalogRow.items.map { item ->
            val occurrence = occurrences.getOrDefault(item.id, 0)
            occurrences[item.id] = occurrence + 1
            val cacheKey = "${rowKey}::${item.id}_$occurrence"
            val built = buildCatalogItem(
                item = item,
                row = catalogRow,
                useLandscapePosters = useLandscapePosters,
                occurrence = occurrence,
                strTypeMovie = strTypeMovie,
                strTypeSeries = strTypeSeries,
                showFullReleaseDate = uiState.showFullReleaseDate,
                showImdbRatings = uiState.homeImdbRatingsVisibility.showRatings,
                previousCachedItem = cachedCarouselItems[cacheKey]
            ).copy(key = catalogRow.stableItemKey(item, occurrence))
            cachedCarouselItems[cacheKey] = built
            built
        }
        HeroCarouselRow(
            key = rowKey,
            title = catalog.catalogName,
            globalRowIndex = 0,
            items = mappedItems.asStable(),
            catalogId = catalog.catalogId,
            addonId = catalog.addonId,
            apiType = catalog.type,
            supportsSkip = catalogRow.supportsSkip,
            hasMore = catalogRow.hasMore,
            isLoading = catalogRow.isLoading
        )
    }

    LaunchedEffect(rowKey) {
        cachedCarouselItems.keys.retainAll { it.startsWith("$rowKey::") }
    }

    val focusedItemByRow = remember { mutableStateMapOf<String, Int>() }
    val rowListStates = remember { mutableStateMapOf<String, LazyListState>() }
    val loadMoreRequestedTotals = remember { mutableStateMapOf<String, Int>() }
    val itemFocusRequesters = remember { mutableMapOf<Int, FocusRequester>() }
    val stableFocusedItemByRow = remember { StableRef<MutableMap<String, Int>>(focusedItemByRow) }
    val stableRowListStates = remember { StableRef<MutableMap<String, LazyListState>>(rowListStates) }
    val stableLoadMoreRequestedTotals = remember { StableRef<MutableMap<String, Int>>(loadMoreRequestedTotals) }
    val stableItemFocusRequesters = remember { StableRef<MutableMap<Int, FocusRequester>>(itemFocusRequesters) }

    val posterRowHasFocus = remember { mutableStateOf(false) }
    val activeRowKey = remember { mutableStateOf<String?>(null) }
    val activeItemIndex = remember { mutableIntStateOf(0) }
    val pendingRowFocusKey = remember { mutableStateOf<String?>(null) }
    val pendingRowFocusIndex = remember { mutableStateOf<Int?>(null) }
    val pendingRowFocusNonce = remember { mutableIntStateOf(0) }
    val lastHeroNavigationAtMs = remember { mutableLongStateOf(0L) }
    val lastNavGapMs = remember { mutableLongStateOf(Long.MAX_VALUE) }
    val heroFocusSettleDelayMs = remember { mutableLongStateOf(MODERN_HERO_FOCUS_DEBOUNCE_MS) }
    val focusedCatalogSelection = remember { mutableStateOf<FocusedCatalogSelection?>(null) }
    val expandedCatalogFocusKey = remember { mutableStateOf<String?>(null) }
    val expansionInteractionNonce = remember { mutableIntStateOf(0) }
    val isRapidHorizontalNav = remember { mutableStateOf(false) }
    var lastRequestedTrailerFocusKey by remember { mutableStateOf<String?>(null) }
    var endedHeroTrailerFocusKey by remember { mutableStateOf<String?>(null) }
    var selectorsHaveFocus by remember { mutableStateOf(false) }
    var lastFocusedAreaIsRow by rememberSaveable { mutableStateOf(true) }
    var initialContentFocusRequested by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(rowKey) {
        rowListStates.keys.retainAll(setOf(rowKey))
        loadMoreRequestedTotals.keys.retainAll(setOf(rowKey))
        focusedItemByRow.keys.retainAll(setOf(rowKey))
        itemFocusRequesters.clear()
        activeItemIndex.intValue = 0
        focusedCatalogSelection.value = null
        expandedCatalogFocusKey.value = null
        lastRequestedTrailerFocusKey = null
        endedHeroTrailerFocusKey = null
    }

    LaunchedEffect(
        carouselRow?.key,
        carouselRow?.items?.list?.size,
        uiState.discoverInitialized,
        uiState.discoverLoading,
        shouldRestoreFocusedItem,
        blockFilterFocus
    ) {
        if (initialContentFocusRequested || shouldRestoreFocusedItem || blockFilterFocus) return@LaunchedEffect
        if (selectorsHaveFocus || expandedPicker != null) {
            initialContentFocusRequested = true
            return@LaunchedEffect
        }
        val row = carouselRow
        if (row != null && row.items.list.isNotEmpty()) {
            initialContentFocusRequested = true
            focusedItemByRow[row.key] = 0
            activeRowKey.value = row.key
            activeItemIndex.intValue = 0
            pendingRowFocusKey.value = row.key
            pendingRowFocusIndex.value = 0
            pendingRowFocusNonce.intValue++
        } else if (uiState.discoverInitialized && !uiState.discoverLoading) {
            initialContentFocusRequested = true
            filterFocusRequester.requestFocusAfterFrames(frames = 2)
        }
    }

    LaunchedEffect(shouldRestoreFocusedItem, carouselRow?.items?.list?.size) {
        if (!shouldRestoreFocusedItem) return@LaunchedEffect
        val row = carouselRow
        if (row == null) {
            // Nothing to restore yet; once loading settles, stop blocking the filter chips.
            if (uiState.discoverInitialized && !uiState.discoverLoading) {
                onRestoreFocusedItemHandled()
            }
            return@LaunchedEffect
        }
        val items = row.items.list
        if (items.isEmpty()) {
            onRestoreFocusedItemHandled()
            return@LaunchedEffect
        }
        val targetIndex = focusedItemIndex.coerceIn(0, items.lastIndex)
        focusedItemByRow[row.key] = targetIndex
        activeItemIndex.intValue = targetIndex
        pendingRowFocusKey.value = row.key
        pendingRowFocusIndex.value = targetIndex
        pendingRowFocusNonce.intValue++
        // The row may already hold focus on targetIndex, so no new focus event (and therefore no
        // onPendingRowFocusCleared) would fire. Never leave the filters blocked forever.
        delay(500)
        onRestoreFocusedItemHandled()
    }

    val shouldInterceptBack = remember {
        derivedStateOf {
            if (!posterRowHasFocus.value || carouselRow == null) return@derivedStateOf false
            val currentIdx = focusedItemByRow[rowKey] ?: activeItemIndex.intValue
            currentIdx > 0
        }
    }
    val displayedItemState = remember(carouselRow) {
        derivedStateOf {
            val row = carouselRow ?: return@derivedStateOf null
            val idx = if (posterRowHasFocus.value) {
                activeItemIndex.intValue
            } else {
                focusedItemByRow[row.key] ?: 0
            }
            val clamped = idx.coerceIn(0, (row.items.list.size - 1).coerceAtLeast(0))
            row.items.list.getOrNull(clamped)
        }
    }

    val latestOnRestoreFocusedItemHandled = rememberUpdatedState(onRestoreFocusedItemHandled)
    val latestOnDiscoverItemFocused = rememberUpdatedState(onDiscoverItemFocused)
    val latestOnLoadMore = rememberUpdatedState(onLoadMore)

    DiscoverIsolatedReadScope {
        BackHandler(enabled = shouldInterceptBack.value) {
            focusedItemByRow[rowKey] = 0
            activeItemIndex.intValue = 0
            pendingRowFocusKey.value = rowKey
            pendingRowFocusIndex.value = 0
            pendingRowFocusNonce.intValue++
            coroutineScope.launch {
                rowListStates[rowKey]?.scrollToItem(0, 0)
            }
        }

        // Clear expansion & trailer as soon as focus leaves the poster row or a dropdown/sidebar opens.
        LaunchedEffect(
            posterRowHasFocus.value,
            focusedCatalogSelection.value?.focusKey,
            expansionInteractionNonce.intValue,
            shouldActivateFocusedPosterFlow,
            trailerPlaybackTarget,
            uiState.focusedPosterBackdropExpandDelaySeconds,
            isSidebarExpanded.value,
            expandedPicker
        ) {
            expandedCatalogFocusKey.value = null
            endedHeroTrailerFocusKey = null
            if (!posterRowHasFocus.value) return@LaunchedEffect
            if (!shouldActivateFocusedPosterFlow) return@LaunchedEffect
            if (isSidebarExpanded.value || expandedPicker != null) return@LaunchedEffect
            val selection = focusedCatalogSelection.value ?: return@LaunchedEffect
            if (selection.payload !is ModernPayload.Catalog) return@LaunchedEffect
            val expansionDelayMs = (uiState.focusedPosterBackdropExpandDelaySeconds.coerceAtLeast(0) * 1000L).coerceAtLeast(150L)
            delay(expansionDelayMs)
            if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@LaunchedEffect
            if (posterRowHasFocus.value &&
                shouldActivateFocusedPosterFlow &&
                !isSidebarExpanded.value &&
                expandedPicker == null &&
                focusedCatalogSelection.value?.focusKey == selection.focusKey
            ) {
                expandedCatalogFocusKey.value = selection.focusKey
            }
        }

        LaunchedEffect(
            posterRowHasFocus.value,
            focusedCatalogSelection.value?.focusKey,
            effectiveAutoplayEnabled,
            isSidebarExpanded.value,
            expandedPicker
        ) {
            if (!posterRowHasFocus.value || !effectiveAutoplayEnabled || isSidebarExpanded.value || expandedPicker != null) {
                lastRequestedTrailerFocusKey = null
                return@LaunchedEffect
            }
            val selection = focusedCatalogSelection.value ?: run {
                lastRequestedTrailerFocusKey = null
                return@LaunchedEffect
            }
            val payload = selection.payload as? ModernPayload.Catalog ?: run {
                lastRequestedTrailerFocusKey = null
                return@LaunchedEffect
            }
            if (selection.focusKey == lastRequestedTrailerFocusKey) return@LaunchedEffect
            delay(150)
            if (!posterRowHasFocus.value || focusedCatalogSelection.value?.focusKey != selection.focusKey) return@LaunchedEffect
            onRequestTrailerPreview(
                payload.itemId,
                payload.trailerTitle,
                payload.trailerReleaseInfo,
                payload.trailerApiType
            )
            lastRequestedTrailerFocusKey = selection.focusKey
        }

        LaunchedEffect(activeItemIndex.intValue, carouselRow?.key) {
            if (!posterRowHasFocus.value) return@LaunchedEffect
            if (lastNavGapMs.longValue in 1..300) {
                isRapidHorizontalNav.value = true
            }
            delay(heroFocusSettleDelayMs.longValue)
            isRapidHorizontalNav.value = false
        }

        // Keep item 0 (or last viewed item) enriched while the user browses the selectors.
        LaunchedEffect(displayedItemState.value?.metaPreview?.id, posterRowHasFocus.value, filterKey) {
            if (posterRowHasFocus.value) return@LaunchedEffect
            val preview = displayedItemState.value?.metaPreview ?: return@LaunchedEffect
            onItemFocus(preview)
        }
    }

    val resolvedHeroState = remember(
        displayedItemState,
        enrichedPreviews,
        enrichingItemId,
        failedEnrichmentIds,
        uiState.heroEnrichmentEnabled
    ) {
        derivedStateOf {
            resolveSearchModernHeroState(
                activeCarouselItem = displayedItemState.value,
                enrichedPreviews = enrichedPreviews.value,
                enrichingItemId = enrichingItemId.value,
                failedEnrichmentIds = failedEnrichmentIds.value,
                heroEnrichmentEnabled = uiState.heroEnrichmentEnabled,
                showFullReleaseDate = uiState.showFullReleaseDate
            )
        }
    }

    val expandedFocusedSelectionState = remember {
        derivedStateOf {
            if (!posterRowHasFocus.value) null
            else focusedCatalogSelection.value
                ?.takeIf { it.focusKey == expandedCatalogFocusKey.value }
                ?.takeIf { it.payload is ModernPayload.Catalog }
        }
    }

    val heroTrailerUrlsState = remember(trailerPreviewUrls, trailerPreviewAudioUrls) {
        derivedStateOf {
            val selection = expandedFocusedSelectionState.value
                ?.takeIf { it.focusKey != endedHeroTrailerFocusKey }
            val itemId = (selection?.payload as? ModernPayload.Catalog)?.itemId
            val url = itemId?.let { trailerPreviewUrls[it] }
            val audioUrl = itemId?.let { trailerPreviewAudioUrls[it] }
            url to audioUrl
        }
    }

    val shouldPlayHeroTrailerState = remember(
        posterRowHasFocus,
        effectiveAutoplayEnabled,
        trailerPlaybackTarget,
        heroTrailerUrlsState,
        isSidebarExpanded,
        isRapidHorizontalNav,
        expandedPicker
    ) {
        derivedStateOf {
            posterRowHasFocus.value &&
                effectiveAutoplayEnabled &&
                !isSidebarExpanded.value &&
                expandedPicker == null &&
                !isRapidHorizontalNav.value &&
                trailerPlaybackTarget != FocusedPosterTrailerPlaybackTarget.EXPANDED_CARD &&
                !heroTrailerUrlsState.value.first.isNullOrBlank()
        }
    }

    var heroTrailerFirstFrameRendered by remember { mutableStateOf(false) }
    DiscoverIsolatedReadScope {
        LaunchedEffect(heroTrailerUrlsState.value.first) {
            heroTrailerFirstFrameRendered = false
        }
    }

    val liveHeroSceneState = remember(
        resolvedHeroState,
        shouldPlayHeroTrailerState,
        heroTrailerUrlsState,
        uiState.focusedPosterBackdropTrailerMuted,
        fullScreenBackdrop
    ) {
        derivedStateOf {
            val (heroBackdrop, resolvedHero, enrichmentActive) = resolvedHeroState.value
            val (trailerUrl, trailerAudioUrl) = heroTrailerUrlsState.value
            val preview = if (enrichmentActive) null else resolvedHero
            ModernHeroSceneState(
                heroBackdrop = heroBackdrop,
                preview = preview,
                enrichmentActive = enrichmentActive,
                shouldPlayTrailer = shouldPlayHeroTrailerState.value,
                trailerFirstFrameRendered = heroTrailerFirstFrameRendered,
                trailerUrl = trailerUrl,
                trailerAudioUrl = trailerAudioUrl,
                trailerPlaybackKey = trailerUrl,
                trailerMuted = uiState.focusedPosterBackdropTrailerMuted,
                fullScreenBackdrop = fullScreenBackdrop
            )
        }
    }

    val stableHeroSceneStateRef = remember { mutableStateOf<ModernHeroSceneState?>(null) }
    val currentLiveHeroSceneStateHolder = remember {
        mutableStateOf(Snapshot.withoutReadObservation { liveHeroSceneState.value })
    }
    val isRapidHorizontalNavHolder = remember {
        mutableStateOf(Snapshot.withoutReadObservation { isRapidHorizontalNav.value })
    }

    DiscoverIsolatedReadScope {
        val latestLive = liveHeroSceneState.value
        val rapidNav = isRapidHorizontalNav.value
        currentLiveHeroSceneStateHolder.value = latestLive
        isRapidHorizontalNavHolder.value = rapidNav
        if (!rapidNav && !latestLive.enrichmentActive) {
            val hasNewPreview = latestLive.preview?.title?.isNotBlank() == true &&
                stableHeroSceneStateRef.value?.preview != latestLive.preview
            val hasNewBackdrop = latestLive.heroBackdrop != null &&
                stableHeroSceneStateRef.value?.heroBackdrop != latestLive.heroBackdrop
            if (hasNewPreview || hasNewBackdrop) {
                stableHeroSceneStateRef.value = latestLive
            }
        } else if (latestLive.preview == null && carouselRow == null) {
            stableHeroSceneStateRef.value = latestLive
        }
    }

    val heroSceneStateLambda = remember {
        {
            val currentLive = currentLiveHeroSceneStateHolder.value
            val isRapidNav = isRapidHorizontalNavHolder.value
            val stable = stableHeroSceneStateRef.value
            when {
                isRapidNav && stable != null -> stable
                else -> currentLive
            }
        }
    }

    val rowTitleHeight = metrics.rowTitleHeight
    val heroBackdropHeight = metrics.heroBackdropHeight
    val heroMediaWidthPx = metrics.heroMediaWidthPx
    val heroMediaHeightPx = metrics.heroMediaHeightPx
    val isFullScreenState = remember(fullScreenBackdrop) { derivedStateOf { fullScreenBackdrop } }
    val isFullScreenLambda = remember { { isFullScreenState.value } }

    Box(modifier = modifier.fillMaxSize()) {
        val heroMediaModifier = remember(heroBackdropHeight, screenHeight, fullScreenBackdrop) {
            if (fullScreenBackdrop) {
                Modifier.align(Alignment.TopStart).fillMaxWidth().height(screenHeight)
            } else {
                Modifier.align(Alignment.TopEnd).offset(x = NuvioTheme.spacing.huge).fillMaxWidth(MODERN_HERO_MEDIA_WIDTH_FRACTION).height(heroBackdropHeight)
            }
        }

        val onHeroTrailerEnded = remember { { endedHeroTrailerFocusKey = expandedCatalogFocusKey.value } }
        val onHeroFirstFrameRendered = remember { { heroTrailerFirstFrameRendered = true } }

        ModernHeroScene(
            state = heroSceneStateLambda,
            isFullScreen = isFullScreenLambda,
            bgColor = NuvioTheme.colors.Background,
            modifier = heroMediaModifier,
            requestWidthPx = heroMediaWidthPx,
            requestHeightPx = heroMediaHeightPx,
            onTrailerEnded = onHeroTrailerEnded,
            onFirstFrameRendered = onHeroFirstFrameRendered,
            trailerOwner = DISCOVER_HERO_TRAILER_OWNER,
            seedBackdropFromSharedState = false
        )

        if (showBuiltInHeader && carouselRow == null && !uiState.discoverLoading) {
            Text(
                text = stringResource(R.string.discover_title),
                style = MaterialTheme.typography.headlineMedium,
                color = NuvioTheme.colors.TextPrimary,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = rowHorizontalPadding, top = NuvioTheme.spacing.lg)
            )
        }

        val heroMetadataModifier = remember(metrics.heroMetadataModifier) {
            Modifier.align(Alignment.BottomStart).then(metrics.heroMetadataModifier)
        }

        key(filterKey) {
            HeroTitleBlock(
                previewProvider = {
                    if (carouselRow == null) null
                    else {
                        val state = heroSceneStateLambda()
                        if (isRapidHorizontalNav.value || state.enrichmentActive) null
                        else state.preview
                    }
                },
                enrichmentActive = {
                    when {
                        carouselRow == null -> false
                        isRapidHorizontalNav.value -> false
                        else -> heroSceneStateLambda().enrichmentActive
                    }
                },
                portraitMode = !useLandscapePosters,
                showImdbRatings = uiState.homeImdbRatingsVisibility.showRatings,
                mdbListShowOnHero = uiState.mdbListShowOnHero,
                mdbListRatingOrder = uiState.mdbListRatingOrder,
                descriptionAutoScrollEnabled = uiState.heroDescriptionAutoScrollEnabled,
                modifier = heroMetadataModifier
            )
        }

        // Bottom viewport mirrors Modern Home's lower region: compact filter pills replace the row title,
        // followed by a single ModernRowSection right underneath.
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .height(rowsViewportHeight)
                .focusRequester(contentFocusRequester)
                .focusRestorer {
                    if (lastFocusedAreaIsRow && carouselRow != null) rowFocusRequester
                    else filterFocusRequester
                }
                .focusGroup()
        ) {
            val downTarget = if (carouselRow != null) rowFocusRequester else FocusRequester.Cancel
            // Keep menus within the bottom space below the pills (accounting for Material3's 48dp window margin)
            // so taller lists like Genre never flip upward over the hero.
            val maxMenuHeight = remember(rowsViewportHeight) {
                (rowsViewportHeight - 84.dp).coerceIn(120.dp, 240.dp)
            }

            val headerReferenceStyle = MaterialTheme.typography.titleMedium.let { style ->
                remember(style) { style.copy(fontWeight = FontWeight.SemiBold) }
            }
            val bottomGapPx = with(localDensity) { MODERN_ROW_TITLE_BOTTOM_SPACING.roundToPx() }
            // Keep the header slot's total layout height identical to Home's row title + 14.dp gap
            // so enlarging the pills never shifts the hero above or the posters below.
            Layout(
                modifier = Modifier.fillMaxWidth(),
                content = {
                    Text(
                        text = MODERN_ROW_HEADER_MEASUREMENT_SAMPLE,
                        style = headerReferenceStyle,
                        maxLines = 1,
                        modifier = Modifier
                            .padding(bottom = MODERN_ROW_TITLE_BOTTOM_SPACING)
                            .clearAndSetSemantics {}
                            .drawWithContent {}
                    )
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
                        downFocusRequester = downTarget,
                        blockFilterFocus = blockFilterFocus,
                        horizontalPadding = rowHorizontalPadding,
                        maxMenuHeight = maxMenuHeight,
                        onSelectorsFocusChanged = { hasFocus ->
                            selectorsHaveFocus = hasFocus
                            if (hasFocus) lastFocusedAreaIsRow = false
                        }
                    )
                }
            ) { measurables, constraints ->
                val refPlaceable = measurables[0].measure(constraints.copy(minHeight = 0))
                val pillsPlaceable = measurables[1].measure(constraints.copy(minHeight = 0))
                val slotHeight = refPlaceable.height
                val titleBandHeight = (slotHeight - bottomGapPx).coerceAtLeast(0)
                val pillsY = (titleBandHeight - pillsPlaceable.height) / 2
                layout(constraints.maxWidth, slotHeight) {
                    pillsPlaceable.placeRelative(0, pillsY)
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                if (carouselRow != null) {
                    val isActiveRowLambda = remember(rowKey) {
                        { posterRowHasFocus.value }
                    }
                    val enrichedCardArtStore = remember {
                        com.nuvio.tv.ui.screens.home.EnrichedCardArtStore(
                            androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation { enrichedPreviews.value }
                        )
                    }
                    val targetFocusStore = remember { com.nuvio.tv.ui.screens.home.TargetFocusStore() }
                    LaunchedEffect(enrichedPreviews) {
                        androidx.compose.runtime.snapshotFlow { enrichedPreviews.value }
                            .collect { map -> enrichedCardArtStore.publish(map) }
                    }
                    LaunchedEffect(targetFocusStore) {
                        androidx.compose.runtime.snapshotFlow {
                            val activeKey = activeRowKey.value
                            val activeSlot = if (activeKey != null) {
                                com.nuvio.tv.ui.screens.home.TargetFocusStore.slotKey(activeKey, activeItemIndex.intValue)
                            } else null
                            val pendingKey = pendingRowFocusKey.value
                            val pendingSlot = if (pendingKey != null) {
                                com.nuvio.tv.ui.screens.home.TargetFocusStore.slotKey(pendingKey, pendingRowFocusIndex.value ?: 0)
                            } else null
                            activeSlot to pendingSlot
                        }.collect { (activeSlot, pendingSlot) ->
                            targetFocusStore.updateTargets(activeSlot, pendingSlot)
                        }
                    }
                    val stableExpandedTrailerUrl = remember(heroTrailerUrlsState) { { heroTrailerUrlsState.value.first } }
                    val stableExpandedTrailerAudioUrl = remember(heroTrailerUrlsState) { { heroTrailerUrlsState.value.second } }
                    val isCatalogItemWatched = remember(watchedMovieIds, watchedSeriesIds) {
                        { item: MetaPreview ->
                            val isSeries = item.apiType.equals("series", ignoreCase = true) ||
                                item.apiType.equals("tv", ignoreCase = true)
                            if (isSeries) item.id in watchedSeriesIds else item.id in watchedMovieIds
                        }
                    }
                    val isVerticalRowsScrollingState = remember { mutableStateOf(false) }

                    val onPendingRowFocusClearedLambda = remember {
                        {
                            pendingRowFocusKey.value = null
                            pendingRowFocusIndex.value = null
                            latestOnRestoreFocusedItemHandled.value()
                        }
                    }
                    val onRowItemFocusedLambda = remember {
                        { focusedKey: String, index: Int, _: Boolean ->
                            val now = System.currentTimeMillis()
                            val timeSinceLast = now - lastHeroNavigationAtMs.longValue
                            if (activeRowKey.value != focusedKey || activeItemIndex.intValue != index) {
                                lastNavGapMs.longValue = if (lastHeroNavigationAtMs.longValue == 0L) Long.MAX_VALUE else timeSinceLast
                                heroFocusSettleDelayMs.longValue =
                                    if (lastHeroNavigationAtMs.longValue != 0L && timeSinceLast in 1 until 130L) 400L
                                    else MODERN_HERO_FOCUS_DEBOUNCE_MS
                                lastHeroNavigationAtMs.longValue = now
                            }
                            activeRowKey.value = focusedKey
                            activeItemIndex.intValue = index
                            focusedItemByRow[focusedKey] = index
                            latestOnDiscoverItemFocused.value(index)
                        }
                    }
                    val onContinueWatchingClickLambda = remember { { _: com.nuvio.tv.ui.screens.home.ContinueWatchingItem -> } }
                    val onContinueWatchingOptionsLambda = remember { { _: com.nuvio.tv.ui.screens.home.ContinueWatchingItem -> } }
                    val onCatalogSelectionFocusedLambda = remember {
                        { selection: FocusedCatalogSelection ->
                            if (posterRowHasFocus.value && focusedCatalogSelection.value != selection) {
                                focusedCatalogSelection.value = selection
                            }
                        }
                    }
                    val onNavigateToFolderDetailLambda = remember { { _: String, _: String -> } }
                    val onLoadMoreCatalogLambda = remember { { _: String, _: String, _: String -> latestOnLoadMore.value() } }
                    val onBackdropInteractionLambda = remember { { expansionInteractionNonce.intValue++; Unit } }
                    val onExpandedCatalogFocusKeyChangeLambda = remember { { key: String? -> expandedCatalogFocusKey.value = key } }

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .onFocusChanged { state ->
                                val hasFocus = state.hasFocus
                                posterRowHasFocus.value = hasFocus
                                if (hasFocus) lastFocusedAreaIsRow = true
                                activeRowKey.value = if (hasFocus) rowKey else null
                                if (!hasFocus) {
                                    focusedCatalogSelection.value = null
                                    expandedCatalogFocusKey.value = null
                                }
                            }
                    ) {
                        ModernRowSection(
                            row = carouselRow,
                            isActiveRow = isActiveRowLambda,
                            rowFocusRequester = rowFocusRequester,
                            isVerticalRowsScrollingState = isVerticalRowsScrollingState,
                            rowTitleBottom = 0.dp,
                            defaultBringIntoViewSpec = defaultBringIntoViewSpec,
                            focusStateCatalogRowScrollIndex = 0,
                            focusStateCatalogRowScrollAnchor = null,
                            focusedItemByRow = stableFocusedItemByRow,
                            rowListStates = stableRowListStates,
                            loadMoreRequestedTotals = stableLoadMoreRequestedTotals,
                            pendingRowFocusKey = pendingRowFocusKey,
                            pendingRowFocusIndex = pendingRowFocusIndex,
                            pendingRowFocusNonce = pendingRowFocusNonce,
                            onPendingRowFocusCleared = onPendingRowFocusClearedLambda,
                            onRowItemFocused = onRowItemFocusedLambda,
                            useLandscapePosters = useLandscapePosters,
                            alwaysShowLandscapeClearlogo = alwaysShowLandscapeClearlogo,
                            showLabels = uiState.modernPosterLabelsEnabled,
                            posterCardCornerRadius = uiState.posterCardCornerRadiusDp.dp,
                            focusedPosterBackdropTrailerMuted = uiState.focusedPosterBackdropTrailerMuted,
                            effectiveExpandEnabled = effectiveExpandEnabled,
                            effectiveAutoplayEnabled = effectiveAutoplayEnabled,
                            trailerPlaybackTarget = trailerPlaybackTarget,
                            expandedCatalogFocusKey = expandedCatalogFocusKey,
                            expandedTrailerPreviewUrl = stableExpandedTrailerUrl,
                            expandedTrailerPreviewAudioUrl = stableExpandedTrailerAudioUrl,
                            portraitCatalogCardWidth = portraitCatalogCardWidth,
                            portraitCatalogCardHeight = portraitCatalogCardHeight,
                            landscapeCatalogCardWidth = landscapeCatalogCardWidth,
                            landscapeCatalogCardHeight = landscapeCatalogCardHeight,
                            continueWatchingCardWidth = portraitCatalogCardWidth,
                            continueWatchingCardHeight = portraitCatalogCardHeight,
                            blurUnwatchedEpisodes = false,
                            useEpisodeThumbnails = false,
                            continueWatchingCardStyle = com.nuvio.tv.domain.model.ContinueWatchingCardStyle.CARD,
                            continueWatchingCornerRadius = uiState.posterCardCornerRadiusDp.dp,
                            onContinueWatchingClick = onContinueWatchingClickLambda,
                            onContinueWatchingOptions = onContinueWatchingOptionsLambda,
                            isCatalogItemWatched = isCatalogItemWatched,
                            onCatalogItemLongPress = onItemLongPress,
                            onItemFocus = onItemFocus,
                            onPreloadAdjacentItem = onPreloadAdjacentItem,
                            enrichedCardArtStore = enrichedCardArtStore,
                            targetFocusStore = targetFocusStore,
                            onCatalogSelectionFocused = onCatalogSelectionFocusedLambda,
                            onNavigateToDetail = onNavigateToDetail,
                            onNavigateToFolderDetail = onNavigateToFolderDetailLambda,
                            onLoadMoreCatalog = onLoadMoreCatalogLambda,
                            onBackdropInteraction = onBackdropInteractionLambda,
                            onExpandedCatalogFocusKeyChange = onExpandedCatalogFocusKeyChangeLambda,
                            sharedPlaceholderShimmerOffsetState = null,
                            itemFocusRequesters = stableItemFocusRequesters,
                            showRowTitle = false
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
internal fun DiscoverSelectorBar(
    selectedType: String,
    selectedTypeLabel: String,
    availableTypes: List<String>,
    selectedCatalogKey: String?,
    selectedCatalogLabel: String,
    filteredCatalogs: List<DiscoverCatalog>,
    selectedGenre: String?,
    selectedGenreLabel: String,
    genres: List<String>,
    expandedPicker: String?,
    onExpandedPickerChange: (String?) -> Unit,
    onSelectType: (String) -> Unit,
    onSelectCatalog: (String) -> Unit,
    onSelectGenre: (String?) -> Unit,
    filterFocusRequester: FocusRequester,
    downFocusRequester: FocusRequester,
    blockFilterFocus: Boolean,
    horizontalPadding: Dp,
    maxMenuHeight: Dp,
    modifier: Modifier = Modifier,
    onSelectorsFocusChanged: (Boolean) -> Unit = {}
) {
    val localContext = LocalContext.current
    val localDensity = LocalDensity.current
    var selectorsHaveFocus by remember { mutableStateOf(false) }
    var lastSelectorsFocused by remember { mutableStateOf(false) }
    LaunchedEffect(selectorsHaveFocus) {
        lastSelectorsFocused = selectorsHaveFocus
    }
    var pillBarCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var focusedPillBounds by remember { mutableStateOf<Rect?>(null) }
    val updateFocusedPillBounds: (LayoutCoordinates) -> Unit = { pillCoords ->
        val container = pillBarCoordinates
        if (container != null && container.isAttached && pillCoords.isAttached) {
            focusedPillBounds = container.localBoundingBoxOf(pillCoords, clipBounds = false)
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .onGloballyPositioned { pillBarCoordinates = it },
        contentAlignment = Alignment.CenterStart
    ) {
        Row(
            modifier = Modifier
                .padding(horizontal = horizontalPadding)
                .onFocusChanged { state ->
                    selectorsHaveFocus = state.hasFocus
                    onSelectorsFocusChanged(state.hasFocus)
                }
                .focusRestorer(filterFocusRequester)
                .focusGroup(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            DiscoverDropdownPicker(
                cardModifier = Modifier
                    .focusRequester(filterFocusRequester)
                    .focusProperties { down = downFocusRequester },
                accessibilityLabel = stringResource(R.string.discover_filter_type),
                value = selectedTypeLabel,
                selectedValue = selectedType,
                expanded = expandedPicker == "type",
                options = availableTypes.map { type ->
                    DiscoverOption(localizedContentType(localContext, type), type)
                },
                maxChipWidth = 190.dp,
                maxMenuHeight = maxMenuHeight,
                onExpandedChange = { shouldExpand ->
                    onExpandedPickerChange(if (shouldExpand) "type" else null)
                },
                onSelect = { option ->
                    onSelectType(option.value)
                    onExpandedPickerChange(null)
                },
                onFocusedBoundsChanged = updateFocusedPillBounds,
                blockFocus = blockFilterFocus
            )

            DiscoverDropdownPicker(
                cardModifier = Modifier.focusProperties { down = downFocusRequester },
                accessibilityLabel = stringResource(R.string.discover_filter_catalog),
                value = selectedCatalogLabel,
                selectedValue = selectedCatalogKey,
                expanded = expandedPicker == "catalog",
                options = filteredCatalogs.map {
                    DiscoverOption("${it.catalogName} · ${it.addonName}", it.key)
                },
                maxChipWidth = 300.dp,
                maxMenuHeight = maxMenuHeight,
                onExpandedChange = { shouldExpand ->
                    onExpandedPickerChange(if (shouldExpand) "catalog" else null)
                },
                onSelect = { option ->
                    onSelectCatalog(option.value)
                    onExpandedPickerChange(null)
                },
                onFocusedBoundsChanged = updateFocusedPillBounds,
                blockFocus = blockFilterFocus
            )

            if (genres.isNotEmpty()) {
                DiscoverDropdownPicker(
                    cardModifier = Modifier.focusProperties { down = downFocusRequester },
                    accessibilityLabel = stringResource(R.string.discover_filter_genre),
                    value = selectedGenreLabel,
                    selectedValue = selectedGenre ?: "__default__",
                    expanded = expandedPicker == "genre",
                    options = buildList {
                        add(DiscoverOption(stringResource(R.string.discover_genre_default), "__default__"))
                        addAll(genres.map { DiscoverOption(localizedGenreLabel(it), it) })
                    },
                    maxChipWidth = 230.dp,
                    maxMenuHeight = maxMenuHeight,
                    onExpandedChange = { shouldExpand ->
                        onExpandedPickerChange(if (shouldExpand) "genre" else null)
                    },
                    onSelect = { option ->
                        onSelectGenre(option.value.takeUnless { it == "__default__" })
                        onExpandedPickerChange(null)
                    },
                    onFocusedBoundsChanged = updateFocusedPillBounds,
                    blockFocus = blockFilterFocus
                )
            }
        }

        focusedPillBounds?.let { bounds ->
            val shouldGlide = selectorsHaveFocus && lastSelectorsFocused
            val boundsSpec = if (shouldGlide) {
                tween<Float>(durationMillis = 220, easing = FastOutSlowInEasing)
            } else {
                snap()
            }
            val ringLeft by animateFloatAsState(bounds.left, boundsSpec, label = "discoverPillRingLeft")
            val ringTop by animateFloatAsState(bounds.top, boundsSpec, label = "discoverPillRingTop")
            val ringWidth by animateFloatAsState(bounds.width, boundsSpec, label = "discoverPillRingWidth")
            val ringHeight by animateFloatAsState(bounds.height, boundsSpec, label = "discoverPillRingHeight")
            val ringAlpha by animateFloatAsState(
                targetValue = if (selectorsHaveFocus) 1f else 0f,
                animationSpec = tween(durationMillis = NuvioMotion.tokens.durations.quick),
                label = "discoverPillRingAlpha"
            )
            if (ringAlpha > 0f) {
                val ringShape = remember { RoundedCornerShape(20.dp) }
                Box(
                    modifier = Modifier
                        .align(AbsoluteAlignment.TopLeft)
                        .absoluteOffset { IntOffset(ringLeft.roundToInt(), ringTop.roundToInt()) }
                        .size(
                            width = with(localDensity) { ringWidth.toDp() },
                            height = with(localDensity) { ringHeight.toDp() }
                        )
                        .graphicsLayer { alpha = ringAlpha }
                        .border(
                            border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                            shape = ringShape
                        )
                )
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun DiscoverDropdownPicker(
    modifier: Modifier = Modifier,
    cardModifier: Modifier = Modifier,
    accessibilityLabel: String,
    value: String,
    selectedValue: String?,
    expanded: Boolean,
    options: List<DiscoverOption>,
    maxChipWidth: androidx.compose.ui.unit.Dp,
    maxMenuHeight: androidx.compose.ui.unit.Dp,
    onExpandedChange: (Boolean) -> Unit,
    onSelect: (DiscoverOption) -> Unit,
    onFocusedBoundsChanged: (LayoutCoordinates) -> Unit,
    blockFocus: Boolean = false
) {
    var isFocused by remember { mutableStateOf(false) }
    var pillCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var focusedOptionValue by remember(expanded) {
        mutableStateOf(if (expanded) selectedValue else null)
    }
    val selectedItemFocusRequester = remember { FocusRequester() }
    val selectedBringIntoViewRequester = remember { BringIntoViewRequester() }
    val chipShape = remember { RoundedCornerShape(20.dp) }

    LaunchedEffect(expanded, selectedValue) {
        if (!expanded || selectedValue == null) return@LaunchedEffect
        var focused = selectedItemFocusRequester.requestFocusAfterFrames(frames = 3)
        var attempt = 0
        while (!focused && attempt < 6) {
            delay(32)
            focused = runCatching { selectedItemFocusRequester.requestFocus() }.getOrDefault(false)
            attempt++
        }
        if (!focused) return@LaunchedEffect
        runCatching { selectedBringIntoViewRequester.bringIntoView() }
        delay(48)
        if (runCatching { selectedItemFocusRequester.requestFocus() }.getOrDefault(false)) {
            runCatching { selectedBringIntoViewRequester.bringIntoView() }
        }
    }

    Box(modifier = modifier) {
        Card(
            onClick = { onExpandedChange(!expanded) },
            modifier = cardModifier
                .widthIn(max = maxChipWidth)
                .onGloballyPositioned { coords ->
                    pillCoordinates = coords
                    if (isFocused && coords.isAttached) {
                        onFocusedBoundsChanged(coords)
                    }
                }
                .onFocusChanged { state ->
                    isFocused = state.isFocused
                    if (state.isFocused) {
                        pillCoordinates?.takeIf { it.isAttached }?.let(onFocusedBoundsChanged)
                    }
                }
                .then(
                    if (blockFocus) Modifier.focusProperties { canFocus = false }
                    else Modifier
                ),
            shape = CardDefaults.shape(shape = chipShape),
            colors = CardDefaults.colors(
                containerColor = NuvioTheme.colors.BackgroundCard.copy(alpha = 0.72f),
                focusedContainerColor = NuvioTheme.colors.FocusBackground
            ),
            border = CardDefaults.border(
                border = Border(
                    border = BorderStroke(NuvioTheme.spacing.hairline, NuvioTheme.colors.Border.copy(alpha = 0.45f)),
                    shape = chipShape
                ),
                focusedBorder = Border(
                    border = BorderStroke(NuvioTheme.spacing.hairline, Color.Transparent),
                    shape = chipShape
                )
            ),
            scale = CardDefaults.scale(
                focusedScale = 1.0f,
                pressedScale = 1.0f
            )
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 15.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = value,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontWeight = FontWeight.Medium,
                        textDirection = value.contentTextDirection()
                    ),
                    color = NuvioTheme.colors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Icon(
                    imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = if (expanded) stringResource(R.string.cd_collapse, accessibilityLabel) else stringResource(R.string.cd_expand, accessibilityLabel),
                    modifier = Modifier.size(18.dp),
                    tint = if (isFocused) NuvioTheme.colors.FocusRing else NuvioTheme.colors.TextSecondary
                )
            }
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = {
                focusedOptionValue = null
                onExpandedChange(false)
            },
            offset = DpOffset(0.dp, 4.dp),
            modifier = Modifier
                .widthIn(min = 210.dp, max = 320.dp)
                .heightIn(max = maxMenuHeight),
            shape = RoundedCornerShape(14.dp),
            containerColor = NuvioTheme.colors.BackgroundCard,
            tonalElevation = NuvioTheme.spacing.none,
            shadowElevation = NuvioTheme.spacing.sm,
            border = BorderStroke(NuvioTheme.spacing.hairline, NuvioTheme.colors.Border)
        ) {
            options.forEach { option ->
                val isSelected = option.value == selectedValue
                val isOptionFocused = option.value == focusedOptionValue
                val itemTextColor = if (isOptionFocused) NuvioTheme.colors.OnSecondary else NuvioTheme.colors.TextPrimary
                val itemBackgroundColor = when {
                    isOptionFocused -> NuvioTheme.colors.Secondary
                    isSelected -> NuvioTheme.colors.FocusBackground
                    else -> Color.Transparent
                }

                DropdownMenuItem(
                    modifier = Modifier
                        .then(
                            if (isSelected) {
                                Modifier
                                    .focusRequester(selectedItemFocusRequester)
                                    .bringIntoViewRequester(selectedBringIntoViewRequester)
                            } else {
                                Modifier
                            }
                        )
                        .padding(horizontal = 6.dp, vertical = NuvioTheme.spacing.xxs)
                        .background(
                            color = itemBackgroundColor,
                            shape = RoundedCornerShape(10.dp)
                        )
                        .onFocusChanged { state ->
                            val hasFocus = state.isFocused || state.hasFocus
                            focusedOptionValue = when {
                                hasFocus -> option.value
                                focusedOptionValue == option.value -> null
                                else -> focusedOptionValue
                            }
                        },
                    text = {
                        Text(
                            text = option.label,
                            color = itemTextColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                textDirection = option.label.contentTextDirection()
                            )
                        )
                    },
                    onClick = { onSelect(option) },
                    colors = MenuDefaults.itemColors(
                        textColor = itemTextColor,
                        disabledTextColor = NuvioTheme.colors.TextDisabled
                    )
                )
            }
        }
    }
}

private data class DiscoverOption(
    val label: String,
    val value: String
)

@Composable
private fun DiscoverIsolatedReadScope(content: @Composable () -> Unit) {
    content()
}
