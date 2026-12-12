package com.nuvio.tv.ui.screens.search

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import com.nuvio.tv.LocalSidebarExpanded
import com.nuvio.tv.R
import com.nuvio.tv.core.player.LocalBackgroundTrailerController
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.FocusedPosterTrailerPlaybackTarget
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PLACEHOLDER_IMAGE_URL
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.model.stableItemKeys
import com.nuvio.tv.domain.model.stableKey
import com.nuvio.tv.ui.components.CatalogRowSection
import com.nuvio.tv.ui.components.GridContentCard
import com.nuvio.tv.ui.components.LocalLandscapePosterMode
import com.nuvio.tv.ui.components.PosterCardStyle
import com.nuvio.tv.ui.screens.home.ClassicFocusArtwork
import com.nuvio.tv.ui.screens.home.ClassicFocusGradientBackdrop
import com.nuvio.tv.ui.screens.home.FocusedCatalogSelection
import com.nuvio.tv.ui.screens.home.HeroBackdropState
import com.nuvio.tv.ui.screens.home.HeroCarouselRow
import com.nuvio.tv.ui.screens.home.HeroTitleBlock
import com.nuvio.tv.ui.screens.home.MODERN_HERO_FOCUS_DEBOUNCE_MS
import com.nuvio.tv.ui.screens.home.MODERN_HERO_MEDIA_WIDTH_FRACTION
import com.nuvio.tv.ui.screens.home.ModernCarouselRowBuildCache
import com.nuvio.tv.ui.screens.home.rememberModernRowHeaderFocusInsetPx
import com.nuvio.tv.ui.screens.home.ModernHomePresentationInput
import com.nuvio.tv.ui.screens.home.ModernHomeRowsList
import com.nuvio.tv.ui.screens.home.ModernHeroScene
import com.nuvio.tv.ui.screens.home.ModernHeroSceneState
import com.nuvio.tv.ui.screens.home.ModernPayload
import com.nuvio.tv.ui.screens.home.HomeScreenFocusState
import com.nuvio.tv.ui.screens.home.SEARCH_HERO_TRAILER_OWNER
import com.nuvio.tv.ui.screens.home.SectionDivider
import com.nuvio.tv.ui.screens.home.SeeAllGridCard
import com.nuvio.tv.ui.screens.home.StickyCategoryHeader
import com.nuvio.tv.ui.screens.home.buildModernHomePresentation
import com.nuvio.tv.ui.screens.home.toClassicFocusArtwork
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.util.StableRef
import com.nuvio.tv.ui.util.asStable
import com.nuvio.tv.ui.util.dpadRepeatThrottle
import com.nuvio.tv.ui.util.localizedContentType
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

private const val CLASSIC_SEARCH_POSTER_SCALE = 1.35f

internal fun searchSkeletonCatalogRows(count: Int, keyPrefix: String = "search_skeleton"): List<CatalogRow> =
    List(count) { index ->
        CatalogRow(
            addonId = "__skeleton",
            addonName = "",
            addonBaseUrl = "",
            catalogId = "${keyPrefix}_$index",
            catalogName = "",
            type = ContentType.MOVIE,
            items = List(8) { i ->
                MetaPreview(
                    id = "__placeholder_${keyPrefix}_${index}_$i",
                    type = ContentType.MOVIE,
                    name = " ",
                    poster = PLACEHOLDER_IMAGE_URL,
                    posterShape = PosterShape.POSTER,
                    background = null,
                    logo = null,
                    description = null,
                    releaseInfo = " ",
                    imdbRating = null,
                    genres = emptyList()
                )
            },
            isLoading = true
        )
    }

@OptIn(ExperimentalFoundationApi::class, ExperimentalTvMaterial3Api::class)
@Composable
internal fun ModernSearchResults(
    uiState: SearchUiState,
    effectiveCatalogRows: List<CatalogRow>,
    watchedMovieIds: Set<String>,
    watchedSeriesIds: Set<String>,
    enrichingItemId: State<String?>,
    enrichedPreviews: State<Map<String, MetaPreview>>,
    failedEnrichmentIds: State<Set<String>>,
    trailerPreviewUrls: Map<String, String>,
    trailerPreviewAudioUrls: Map<String, String>,
    inputRowHasFocus: Boolean,
    backToFieldLatched: Boolean,
    focusResults: Boolean,
    focusResultsNonce: Int = 0,
    onFocusResultsHandled: () -> Unit,
    onBackToFieldLatchedChange: (Boolean) -> Unit,
    lastInputFocusRequester: FocusRequester,
    keyboardController: SoftwareKeyboardController?,
    restoringSearchFocus: State<Boolean>,
    savedFocusRowKey: String?,
    savedFocusItemIndex: Int,
    savedRowScrollPositions: Map<String, Pair<Int, Int>>,
    savedVerticalRowScrollIndex: Int,
    savedVerticalRowScrollOffset: Int,
    onSearchFocusRestored: () -> Unit,
    onNavigateToDetailWithSave: (
        itemId: String,
        itemType: String,
        addonBaseUrl: String,
        rowKey: String,
        itemIndex: Int,
        rowScrollPositions: Map<String, Pair<Int, Int>>,
        verticalScrollIndex: Int,
        verticalScrollOffset: Int
    ) -> Unit,
    onItemFocus: (MetaPreview) -> Unit,
    onPreloadAdjacentItem: (MetaPreview) -> Unit,
    onRequestTrailerPreview: (String, String, String?, String) -> Unit,
    onLoadMoreCatalog: (String, String, String) -> Unit,
    onItemLongPress: (rowKey: String, item: MetaPreview, addonBaseUrl: String) -> Unit,
    onActivePositionChanged: (rowKey: String?, itemIndex: Int, rowScrollPositions: Map<String, Pair<Int, Int>>, verticalIndex: Int, verticalOffset: Int) -> Unit,
    searchBarRevealed: Boolean,
    onSearchBarRevealedChanged: (Boolean) -> Unit
) {
    val metrics = rememberSearchModernMetrics(
        uiState = uiState,
        fullScreenBackdrop = uiState.searchModernHeroFullScreenBackdropEnabled
    )
    val context = LocalContext.current
    val density = LocalDensity.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val defaultBringIntoViewSpec = LocalBringIntoViewSpec.current
    val isSidebarExpanded = rememberUpdatedState(LocalSidebarExpanded.current)
    val coroutineScope = rememberCoroutineScope()
    val backgroundTrailerController = LocalBackgroundTrailerController.current
    val rootBackgroundColor = NuvioTheme.colors.Background

    val presentationCache = remember { ModernCarouselRowBuildCache() }
    val localeTag = context.resources.configuration.locales[0]?.toLanguageTag().orEmpty()
    val presentation = remember(
        effectiveCatalogRows,
        metrics.useLandscapePosters,
        uiState.catalogTypeSuffixEnabled,
        uiState.showFullReleaseDate,
        uiState.homeImdbRatingsVisibility,
        localeTag
    ) {
        val raw = buildModernHomePresentation(
            input = ModernHomePresentationInput(
                homeRows = emptyList(),
                catalogRows = effectiveCatalogRows,
                continueWatchingItems = emptyList(),
                upcomingItems = emptyList(),
                useLandscapePosters = metrics.useLandscapePosters,
                showCatalogTypeSuffix = uiState.catalogTypeSuffixEnabled,
                showFullReleaseDate = uiState.showFullReleaseDate,
                showImdbRatings = uiState.homeImdbRatingsVisibility.showRatings,
                localeTag = localeTag
            ),
            cache = presentationCache,
            context = context
        )
        val duplicateTitles = raw.rows.list.groupingBy { it.title }.eachCount()
        val addonByRowKey = effectiveCatalogRows.associate { it.stableKey() to it.addonName }
        val resolvedRows = raw.rows.list.map { row ->
            val addonName = addonByRowKey[row.key]
            val isDuplicate = (duplicateTitles[row.title] ?: 0) > 1
            if (isDuplicate && !addonName.isNullOrBlank() && !row.title.contains(addonName, ignoreCase = true)) {
                row.copy(title = "${row.title} · $addonName")
            } else {
                row
            }
        }
        if (resolvedRows == raw.rows.list) raw
        else raw.copy(
            rows = resolvedRows.asStable(),
            lookups = com.nuvio.tv.ui.screens.home.buildCarouselRowLookups(resolvedRows)
        )
    }

    val verticalRowListState = remember(uiState.submittedQuery) {
        LazyListState(
            firstVisibleItemIndex = if (restoringSearchFocus.value) savedVerticalRowScrollIndex else 0,
            firstVisibleItemScrollOffset = if (restoringSearchFocus.value) savedVerticalRowScrollOffset else 0
        )
    }
    val focusedItemByRow = remember { mutableStateMapOf<String, Int>() }
    val rowListStates = remember { mutableStateMapOf<String, LazyListState>() }
    val loadMoreRequestedTotals = remember { mutableStateMapOf<String, Int>() }
    val stableFocusedItemByRow = remember { StableRef<MutableMap<String, Int>>(focusedItemByRow) }
    val stableRowListStates = remember { StableRef<MutableMap<String, LazyListState>>(rowListStates) }
    val stableLoadMoreRequestedTotals = remember { StableRef<MutableMap<String, Int>>(loadMoreRequestedTotals) }

    val activeRowKey = remember { mutableStateOf<String?>(null) }
    var resumeRowKey by remember { mutableStateOf<String?>(null) }
    val activeItemIndex = remember { mutableIntStateOf(0) }
    val isFastScrolling = remember { mutableStateOf(false) }
    val isVerticalRowsScrollingState = remember(verticalRowListState) {
        derivedStateOf { verticalRowListState.isScrollInProgress }
    }
    val resultsContentFocusRequester = remember { FocusRequester() }
    val pendingRowFocusKey = remember { mutableStateOf<String?>(null) }
    val pendingRowFocusIndex = remember { mutableStateOf<Int?>(null) }
    val pendingRowFocusNonce = remember { mutableIntStateOf(0) }
    val lastHeroNavigationAtMs = remember { mutableLongStateOf(0L) }
    val lastNavGapMs = remember { mutableLongStateOf(Long.MAX_VALUE) }
    val heroFocusSettleDelayMs = remember { mutableLongStateOf(MODERN_HERO_FOCUS_DEBOUNCE_MS) }
    val lastFocusedContinueWatchingIndex = remember { mutableIntStateOf(-1) }
    val focusedCatalogSelection = remember { mutableStateOf<FocusedCatalogSelection?>(null) }
    val focusedHeroMediaNonce = remember { mutableIntStateOf(0) }
    val expandedCatalogFocusKey = remember { mutableStateOf<String?>(null) }
    val expansionInteractionNonce = remember { mutableIntStateOf(0) }
    val isRapidHorizontalNav = remember { mutableStateOf(false) }
    var lastRequestedTrailerFocusKey by remember { mutableStateOf<String?>(null) }
    var endedHeroTrailerFocusKey by remember { mutableStateOf<String?>(null) }
    var resultsHaveFocus by remember { mutableStateOf(false) }
    var focusInputNonce by remember { mutableIntStateOf(0) }
    var hideKeyboardOnInputFocus by remember { mutableStateOf(false) }
    var restoringDoneForVisit by remember { mutableStateOf(false) }

    val revealAndFocusInput: (Boolean) -> Unit = { hideKeyboard ->
        resumeRowKey = activeRowKey.value ?: resumeRowKey
        // Drop active row highlight while in input bar so DPAD_DOWN flips isTargetItem back to true.
        activeRowKey.value = null
        hideKeyboardOnInputFocus = hideKeyboard
        onSearchBarRevealedChanged(true)
        focusInputNonce++
    }

    LaunchedEffect(focusInputNonce) {
        if (focusInputNonce <= 0) return@LaunchedEffect
        repeat(2) { withFrameNanos { } }
        runCatching { lastInputFocusRequester.requestFocus() }
        if (hideKeyboardOnInputFocus) {
            keyboardController?.hide()
            hideKeyboardOnInputFocus = false
        }
    }

    val validRowKeys = remember(presentation.rows) {
        presentation.rows.list.mapTo(mutableSetOf()) { it.key }
    }
    LaunchedEffect(validRowKeys) {
        rowListStates.keys.retainAll(validRowKeys)
        loadMoreRequestedTotals.keys.retainAll(validRowKeys)
        focusedItemByRow.keys.retainAll(validRowKeys)
    }

    var lastQueryReset by remember { mutableStateOf(uiState.query) }
    LaunchedEffect(uiState.query) {
        if (uiState.query == lastQueryReset) return@LaunchedEffect
        lastQueryReset = uiState.query
        focusedItemByRow.clear()
        rowListStates.values.toList().forEach { it.scrollToItem(0) }
        verticalRowListState.scrollToItem(0, 0)
        activeRowKey.value = null
        resumeRowKey = null
        activeItemIndex.intValue = 0
        focusedCatalogSelection.value = null
        expandedCatalogFocusKey.value = null
        lastRequestedTrailerFocusKey = null
        endedHeroTrailerFocusKey = null
        onSearchBarRevealedChanged(true)
        resultsHaveFocus = false
        onActivePositionChanged(null, 0, emptyMap(), 0, 0)
    }

    // Focus target/first row on explicit submit / voice search / DPAD_DOWN from input bar.
    LaunchedEffect(focusResultsNonce, presentation.rows) {
        if (!focusResults) return@LaunchedEffect
        val firstRow = presentation.rows.list.firstOrNull { row ->
            row.items.list.any { (it.payload as? ModernPayload.Catalog)?.itemId?.startsWith("__placeholder_") != true }
        } ?: return@LaunchedEffect
        val targetRow = resumeRowKey
            ?.let { presentation.lookups.rowByKey.map[it] }
            ?.takeIf { row ->
                row.items.list.any { (it.payload as? ModernPayload.Catalog)?.itemId?.startsWith("__placeholder_") != true }
            }
            ?: firstRow
        val targetRowIdx = presentation.rows.list.indexOfFirst { it.key == targetRow.key }.coerceAtLeast(0)
        val preferredIndex = focusedItemByRow[targetRow.key] ?: 0
        val firstRealIndex = targetRow.items.list.indexOfFirst {
            (it.payload as? ModernPayload.Catalog)?.itemId?.startsWith("__placeholder_") != true
        }.coerceAtLeast(0)
        val targetIndex = preferredIndex
            .takeIf { idx ->
                targetRow.items.list.getOrNull(idx)?.let {
                    (it.payload as? ModernPayload.Catalog)?.itemId?.startsWith("__placeholder_") != true
                } == true
            }
            ?: firstRealIndex
        if (verticalRowListState.layoutInfo.visibleItemsInfo.none { it.index == targetRowIdx }) {
            verticalRowListState.scrollToItem(targetRowIdx, 0)
        }
        activeRowKey.value = targetRow.key
        activeItemIndex.intValue = targetIndex
        focusedItemByRow[targetRow.key] = targetIndex
        pendingRowFocusKey.value = targetRow.key
        pendingRowFocusIndex.value = targetIndex
        pendingRowFocusNonce.intValue++
        var attempts = 0
        while (!resultsHaveFocus && attempts < 8) {
            withFrameNanos { }
            if (!resultsHaveFocus) {
                runCatching { resultsContentFocusRequester.requestFocus() }
            }
            attempts++
        }
        onFocusResultsHandled()
    }

    // Restore saved card focus after returning from DetailScreen.
    LaunchedEffect(restoringSearchFocus.value, presentation.rows) {
        if (!restoringSearchFocus.value || restoringDoneForVisit) return@LaunchedEffect
        val savedKey = savedFocusRowKey ?: return@LaunchedEffect
        val targetRow = presentation.lookups.rowByKey.map[savedKey] ?: return@LaunchedEffect
        val targetIndex = savedFocusItemIndex.coerceIn(0, (targetRow.items.list.size - 1).coerceAtLeast(0))
        restoringDoneForVisit = true
        onSearchBarRevealedChanged(false)
        focusedItemByRow[targetRow.key] = targetIndex
        activeRowKey.value = targetRow.key
        activeItemIndex.intValue = targetIndex
        pendingRowFocusKey.value = targetRow.key
        pendingRowFocusIndex.value = targetIndex
        pendingRowFocusNonce.intValue++
    }

    SearchResultsIsolatedReadScope {
        BackHandler(enabled = !searchBarRevealed && resultsHaveFocus && !inputRowHasFocus && !backToFieldLatched) {
            val currentRowKey = activeRowKey.value
            val currentIdx = currentRowKey?.let { focusedItemByRow[it] } ?: activeItemIndex.intValue
            if (currentIdx > 0 && currentRowKey != null) {
                focusedItemByRow[currentRowKey] = 0
                activeItemIndex.intValue = 0
                pendingRowFocusKey.value = currentRowKey
                pendingRowFocusIndex.value = 0
                pendingRowFocusNonce.intValue++
                coroutineScope.launch {
                    rowListStates[currentRowKey]?.scrollToItem(0, 0)
                }
            } else {
                expandedCatalogFocusKey.value = null
                onBackToFieldLatchedChange(true)
                revealAndFocusInput(true)
            }
        }
    }

    val focusState = remember(savedRowScrollPositions, savedVerticalRowScrollIndex, savedVerticalRowScrollOffset, savedFocusRowKey, savedFocusItemIndex, restoringSearchFocus.value) {
        HomeScreenFocusState(
            verticalScrollIndex = if (restoringSearchFocus.value) savedVerticalRowScrollIndex else 0,
            verticalScrollOffset = if (restoringSearchFocus.value) savedVerticalRowScrollOffset else 0,
            focusedRowKey = if (restoringSearchFocus.value) savedFocusRowKey else null,
            focusedItemIndex = if (restoringSearchFocus.value) savedFocusItemIndex else 0,
            catalogRowScrollStates = savedRowScrollPositions.mapValues { it.value.first }
        )
    }

    val topInsetPx = rememberModernRowHeaderFocusInsetPx()
    val verticalRowBringIntoViewSpec = remember(topInsetPx, defaultBringIntoViewSpec, verticalRowListState) {
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        object : BringIntoViewSpec {
            override val scrollAnimationSpec: AnimationSpec<Float> = defaultBringIntoViewSpec.scrollAnimationSpec
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
                val distance = offset - topInsetPx
                if (abs(distance) < 1f) return 0f
                if (distance < 0f && !verticalRowListState.canScrollBackward) return 0f
                return distance
            }
        }
    }

    SearchResultsIsolatedReadScope {
        LaunchedEffect(
            resultsHaveFocus,
            searchBarRevealed,
            focusedCatalogSelection.value?.focusKey,
            expansionInteractionNonce.intValue,
            metrics.shouldActivateFocusedPosterFlow,
            metrics.trailerPlaybackTarget,
            uiState.focusedPosterBackdropExpandDelaySeconds,
            isSidebarExpanded.value
        ) {
            expandedCatalogFocusKey.value = null
            endedHeroTrailerFocusKey = null
            if (!resultsHaveFocus || searchBarRevealed || !metrics.shouldActivateFocusedPosterFlow || isSidebarExpanded.value) {
                return@LaunchedEffect
            }
            val selection = focusedCatalogSelection.value ?: return@LaunchedEffect
            if (selection.payload !is ModernPayload.Catalog) return@LaunchedEffect
            if (selection.payload.itemId.startsWith("__placeholder_")) return@LaunchedEffect
            val expansionDelayMs = (uiState.focusedPosterBackdropExpandDelaySeconds.coerceAtLeast(0) * 1000L).coerceAtLeast(150L)
            delay(expansionDelayMs)
            if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@LaunchedEffect
            if (resultsHaveFocus &&
                !searchBarRevealed &&
                metrics.shouldActivateFocusedPosterFlow &&
                !isSidebarExpanded.value &&
                focusedCatalogSelection.value?.focusKey == selection.focusKey
            ) {
                expandedCatalogFocusKey.value = selection.focusKey
            }
        }

        LaunchedEffect(
            resultsHaveFocus,
            searchBarRevealed,
            focusedCatalogSelection.value?.focusKey,
            metrics.effectiveAutoplayEnabled,
            isSidebarExpanded.value
        ) {
            if (!resultsHaveFocus || searchBarRevealed || !metrics.effectiveAutoplayEnabled || isSidebarExpanded.value) {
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
            if (payload.itemId.startsWith("__placeholder_") || selection.focusKey == lastRequestedTrailerFocusKey) {
                return@LaunchedEffect
            }
            delay(150)
            if (!resultsHaveFocus || searchBarRevealed || focusedCatalogSelection.value?.focusKey != selection.focusKey) {
                return@LaunchedEffect
            }
            onRequestTrailerPreview(
                payload.itemId,
                payload.trailerTitle,
                payload.trailerReleaseInfo,
                payload.trailerApiType
            )
            lastRequestedTrailerFocusKey = selection.focusKey
        }
    }

    val currentPresentationState = rememberUpdatedState(presentation)
    val currentEnrichedPreviewsState = rememberUpdatedState(enrichedPreviews.value)
    val currentEnrichingItemIdState = rememberUpdatedState(enrichingItemId.value)
    val currentFailedEnrichmentIdsState = rememberUpdatedState(failedEnrichmentIds.value)
    val currentHeroEnrichmentEnabledState = rememberUpdatedState(uiState.searchHeroEnrichmentEnabled)
    val currentShowFullReleaseDateState = rememberUpdatedState(uiState.showFullReleaseDate)
    val currentTrailerPreviewUrlsState = rememberUpdatedState(trailerPreviewUrls)
    val currentTrailerPreviewAudioUrlsState = rememberUpdatedState(trailerPreviewAudioUrls)
    val currentTrailerMutedState = rememberUpdatedState(uiState.focusedPosterBackdropTrailerMuted)
    val currentFullScreenBackdropState = rememberUpdatedState(metrics.fullScreenBackdrop)
    val currentEffectiveAutoplayEnabledState = rememberUpdatedState(metrics.effectiveAutoplayEnabled)
    val currentTrailerPlaybackTargetState = rememberUpdatedState(metrics.trailerPlaybackTarget)
    val currentSearchBarRevealedState = rememberUpdatedState(searchBarRevealed)

    // Pre-enrich the first real search item so Hero renders immediately on DPAD_DOWN.
    val firstCatalogItem = presentation.rows.list
        .asSequence()
        .flatMap { it.items.list.asSequence() }
        .mapNotNull { it.metaPreview }
        .firstOrNull { !it.id.startsWith("__placeholder_") }
    SearchResultsIsolatedReadScope {
        LaunchedEffect(firstCatalogItem?.id, uiState.isSearching, resultsHaveFocus) {
            if (resultsHaveFocus || uiState.isSearching) return@LaunchedEffect
            val item = firstCatalogItem ?: return@LaunchedEffect
            onItemFocus(item)
        }
    }

    val displayedItemState = remember {
        derivedStateOf {
            val rowKey = activeRowKey.value ?: return@derivedStateOf null
            val row = currentPresentationState.value.lookups.rowByKey.map[rowKey] ?: return@derivedStateOf null
            val idx = activeItemIndex.intValue.coerceIn(0, (row.items.list.size - 1).coerceAtLeast(0))
            val item = row.items.list.getOrNull(idx) ?: return@derivedStateOf null
            if ((item.payload as? ModernPayload.Catalog)?.itemId?.startsWith("__placeholder_") == true) {
                null
            } else {
                item
            }
        }
    }

    SearchResultsIsolatedReadScope {
        LaunchedEffect(activeItemIndex.intValue, activeRowKey.value, resultsHaveFocus, searchBarRevealed) {
            if (!resultsHaveFocus || searchBarRevealed) {
                isRapidHorizontalNav.value = false
                return@LaunchedEffect
            }
            if (lastNavGapMs.longValue in 1..300) {
                isRapidHorizontalNav.value = true
            }
            delay(heroFocusSettleDelayMs.longValue)
            isRapidHorizontalNav.value = false
        }
    }

    val resolvedHeroState = remember {
        derivedStateOf {
            resolveSearchModernHeroState(
                activeCarouselItem = displayedItemState.value,
                enrichedPreviews = currentEnrichedPreviewsState.value,
                enrichingItemId = currentEnrichingItemIdState.value,
                failedEnrichmentIds = currentFailedEnrichmentIdsState.value,
                heroEnrichmentEnabled = currentHeroEnrichmentEnabledState.value,
                showFullReleaseDate = currentShowFullReleaseDateState.value
            )
        }
    }

    val expandedFocusedSelectionState = remember {
        derivedStateOf {
            if (!resultsHaveFocus || currentSearchBarRevealedState.value) null
            else focusedCatalogSelection.value
                ?.takeIf { it.focusKey == expandedCatalogFocusKey.value }
                ?.takeIf { it.payload is ModernPayload.Catalog }
        }
    }

    val heroTrailerUrlsState = remember {
        derivedStateOf {
            val selection = expandedFocusedSelectionState.value
                ?.takeIf { it.focusKey != endedHeroTrailerFocusKey }
            val itemId = (selection?.payload as? ModernPayload.Catalog)?.itemId
            val url = itemId?.let { currentTrailerPreviewUrlsState.value[it] }
            val audioUrl = itemId?.let { currentTrailerPreviewAudioUrlsState.value[it] }
            url to audioUrl
        }
    }

    val shouldPlayHeroTrailerState = remember {
        derivedStateOf {
            resultsHaveFocus &&
                !currentSearchBarRevealedState.value &&
                currentEffectiveAutoplayEnabledState.value &&
                !isSidebarExpanded.value &&
                !isRapidHorizontalNav.value &&
                currentTrailerPlaybackTargetState.value != FocusedPosterTrailerPlaybackTarget.EXPANDED_CARD &&
                !heroTrailerUrlsState.value.first.isNullOrBlank()
        }
    }

    var heroTrailerFirstFrameRendered by remember { mutableStateOf(false) }
    SearchResultsIsolatedReadScope {
        LaunchedEffect(heroTrailerUrlsState.value.first) {
            heroTrailerFirstFrameRendered = false
        }
    }

    val showHeroContentState = remember {
        derivedStateOf {
            resultsHaveFocus && !currentSearchBarRevealedState.value && displayedItemState.value != null
        }
    }

    val liveHeroSceneState = remember {
        derivedStateOf {
            val muted = currentTrailerMutedState.value
            val fullScreen = currentFullScreenBackdropState.value
            if (!showHeroContentState.value) {
                ModernHeroSceneState(
                    heroBackdrop = null,
                    preview = null,
                    enrichmentActive = false,
                    shouldPlayTrailer = false,
                    trailerFirstFrameRendered = false,
                    trailerUrl = null,
                    trailerAudioUrl = null,
                    trailerPlaybackKey = null,
                    trailerMuted = muted,
                    fullScreenBackdrop = fullScreen
                )
            } else {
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
                    trailerMuted = muted,
                    fullScreenBackdrop = fullScreen
                )
            }
        }
    }

    val stableHeroSceneStateRef = remember { mutableStateOf<ModernHeroSceneState?>(null) }
    val currentLiveHeroSceneStateHolder = remember {
        mutableStateOf(Snapshot.withoutReadObservation { liveHeroSceneState.value })
    }
    val isRapidHorizontalNavHolder = remember {
        mutableStateOf(Snapshot.withoutReadObservation { isRapidHorizontalNav.value })
    }

    SearchResultsIsolatedReadScope {
        val latestLive = liveHeroSceneState.value
        val rapidNav = isRapidHorizontalNav.value
        currentLiveHeroSceneStateHolder.value = latestLive
        isRapidHorizontalNavHolder.value = rapidNav
        if (!rapidNav && !latestLive.enrichmentActive) {
            val hasNewPreview = latestLive.preview?.title?.isNotBlank() == true &&
                stableHeroSceneStateRef.value?.preview != latestLive.preview
            val hasNewBackdrop = latestLive.heroBackdrop != null &&
                stableHeroSceneStateRef.value?.heroBackdrop != latestLive.heroBackdrop
            if (hasNewPreview || hasNewBackdrop || !showHeroContentState.value) {
                stableHeroSceneStateRef.value = latestLive
            }
        } else if (!showHeroContentState.value) {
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

    val enrichedCardArtStore = remember {
        com.nuvio.tv.ui.screens.home.EnrichedCardArtStore(
            androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation { enrichedPreviews.value }
        )
    }
    val targetFocusStore = remember { com.nuvio.tv.ui.screens.home.TargetFocusStore() }
    LaunchedEffect(enrichedPreviews) {
        snapshotFlow { enrichedPreviews.value }
            .collect { map -> enrichedCardArtStore.publish(map) }
    }
    LaunchedEffect(targetFocusStore) {
        snapshotFlow {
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
    val onRapidHorizontalNavChangeLambda = remember {
        { rapid: Boolean ->
            if (isRapidHorizontalNav.value != rapid) {
                isRapidHorizontalNav.value = rapid
            }
        }
    }
    val stableTrailerPreviewUrls = remember(trailerPreviewUrls) { trailerPreviewUrls.asStable() }
    val stableTrailerPreviewAudioUrls = remember(trailerPreviewAudioUrls) { trailerPreviewAudioUrls.asStable() }
    val isCatalogItemWatched = remember(watchedMovieIds, watchedSeriesIds) {
        { item: MetaPreview ->
            val isSeries = item.apiType.equals("series", ignoreCase = true) ||
                item.apiType.equals("tv", ignoreCase = true)
            if (isSeries) item.id in watchedSeriesIds else item.id in watchedMovieIds
        }
    }

    val captureRowScrollPositions: () -> Map<String, Pair<Int, Int>> = {
        rowListStates.mapValues { (_, listState) ->
            listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind {
                if (backgroundTrailerController?.isRenderingFor(SEARCH_HERO_TRAILER_OWNER) != true) {
                    drawRect(rootBackgroundColor)
                }
            }
    ) {
        val heroMediaModifier = remember(metrics.heroBackdropHeight, metrics.screenHeight, metrics.fullScreenBackdrop) {
            if (metrics.fullScreenBackdrop) {
                Modifier.align(Alignment.TopStart).fillMaxWidth().height(metrics.screenHeight)
            } else {
                Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = NuvioTheme.spacing.huge)
                    .fillMaxWidth(MODERN_HERO_MEDIA_WIDTH_FRACTION)
                    .height(metrics.heroBackdropHeight)
            }
        }

        val onHeroTrailerEnded = remember { { endedHeroTrailerFocusKey = expandedCatalogFocusKey.value } }
        val onHeroFirstFrameRendered = remember { { heroTrailerFirstFrameRendered = true } }

        ModernHeroScene(
            state = heroSceneStateLambda,
            isFullScreen = remember(metrics.fullScreenBackdrop) { { metrics.fullScreenBackdrop } },
            bgColor = rootBackgroundColor,
            modifier = heroMediaModifier,
            requestWidthPx = metrics.heroMediaWidthPx,
            requestHeightPx = metrics.heroMediaHeightPx,
            onTrailerEnded = onHeroTrailerEnded,
            onFirstFrameRendered = onHeroFirstFrameRendered,
            trailerOwner = SEARCH_HERO_TRAILER_OWNER,
            seedBackdropFromSharedState = false
        )

        HeroTitleBlock(
            previewProvider = {
                val state = heroSceneStateLambda()
                if (!showHeroContentState.value || isRapidHorizontalNav.value || state.enrichmentActive) null else state.preview
            },
            enrichmentActive = {
                !showHeroContentState.value || (!isRapidHorizontalNav.value && heroSceneStateLambda().enrichmentActive)
            },
            portraitMode = !metrics.useLandscapePosters,
            showImdbRatings = uiState.homeImdbRatingsVisibility.showRatings,
            mdbListShowOnHero = uiState.mdbListShowOnHero,
            mdbListRatingOrder = uiState.mdbListRatingOrder,
            descriptionAutoScrollEnabled = uiState.heroDescriptionAutoScrollEnabled,
            modifier = Modifier.align(Alignment.BottomStart).then(metrics.heroMetadataModifier)
        )

        val latestOnBackToFieldLatchedChange = rememberUpdatedState(onBackToFieldLatchedChange)
        val latestOnSearchFocusRestored = rememberUpdatedState(onSearchFocusRestored)
        val latestOnActivePositionChanged = rememberUpdatedState(onActivePositionChanged)
        val latestOnNavigateToDetailWithSave = rememberUpdatedState(onNavigateToDetailWithSave)
        val latestOnItemLongPress = rememberUpdatedState(onItemLongPress)

        val onFastScrollingChangedLambda = remember { { scrolling: Boolean -> isFastScrolling.value = scrolling } }
        val onRowItemFocusedInternalLambda = remember {
            { rowKey: String, index: Int, _: Boolean ->
                activeRowKey.value = rowKey
                activeItemIndex.intValue = index
                focusedItemByRow[rowKey] = index
                latestOnBackToFieldLatchedChange.value(false)
                if (restoringSearchFocus.value) {
                    latestOnSearchFocusRestored.value()
                }
                latestOnActivePositionChanged.value(
                    rowKey,
                    index,
                    captureRowScrollPositions(),
                    verticalRowListState.firstVisibleItemIndex,
                    verticalRowListState.firstVisibleItemScrollOffset
                )
            }
        }
        val onNavigateToDetailLambda = remember {
            { itemId: String, itemType: String, addonBaseUrl: String ->
                val currentRowKey = activeRowKey.value ?: currentPresentationState.value.rows.list.firstOrNull()?.key.orEmpty()
                val currentIndex = focusedItemByRow[currentRowKey] ?: activeItemIndex.intValue
                latestOnNavigateToDetailWithSave.value(
                    itemId,
                    itemType,
                    addonBaseUrl,
                    currentRowKey,
                    currentIndex,
                    captureRowScrollPositions(),
                    verticalRowListState.firstVisibleItemIndex,
                    verticalRowListState.firstVisibleItemScrollOffset
                )
            }
        }
        val onNavigateToFolderDetailLambda = remember { { _: String, _: String -> } }
        val onContinueWatchingClickLambda = remember { { _: com.nuvio.tv.ui.screens.home.ContinueWatchingItem -> } }
        val onContinueWatchingOptionsLambda = remember { { _: com.nuvio.tv.ui.screens.home.ContinueWatchingItem -> } }
        val onRequestLazyCatalogLoadLambda = remember { { _: String -> } }
        val onBackdropInteractionLambda = remember { { expansionInteractionNonce.intValue++; Unit } }
        val onExpandedCatalogFocusKeyChangeLambda = remember { { key: String? -> expandedCatalogFocusKey.value = key } }
        val onCatalogItemLongPressLambda = remember {
            { item: MetaPreview, addonBaseUrl: String ->
                val currentRowKey = activeRowKey.value ?: currentPresentationState.value.rows.list.firstOrNull()?.key.orEmpty()
                latestOnItemLongPress.value(currentRowKey, item, addonBaseUrl)
            }
        }
        val onPendingRowFocusClearedLambda = remember {
            {
                pendingRowFocusKey.value = null
                pendingRowFocusIndex.value = null
            }
        }
        val onActiveRowKeyChangeLambda = remember { { key: String? -> activeRowKey.value = key } }
        val onActiveItemIndexChangeLambda = remember { { index: Int -> activeItemIndex.intValue = index } }
        val onLastHeroNavigationAtMsChangeLambda = remember {
            { ms: Long ->
                lastNavGapMs.longValue = if (lastHeroNavigationAtMs.longValue == 0L) Long.MAX_VALUE else (ms - lastHeroNavigationAtMs.longValue)
                lastHeroNavigationAtMs.longValue = ms
            }
        }
        val onHeroFocusSettleDelayChangeLambda = remember { { settleDelay: Long -> heroFocusSettleDelayMs.longValue = settleDelay } }
        val onLastFocusedContinueWatchingIndexChangeLambda = remember { { index: Int -> lastFocusedContinueWatchingIndex.intValue = index } }
        val onFocusedCatalogSelectionChangeLambda = remember { { selection: FocusedCatalogSelection? -> focusedCatalogSelection.value = selection } }
        val onFocusedHeroMediaNonceChangeLambda = remember { { nonce: Int -> focusedHeroMediaNonce.intValue = nonce } }
        val onExpansionInteractionNonceChangeLambda = remember { { nonce: Int -> expansionInteractionNonce.intValue = nonce } }

        ModernHomeRowsList(
            isVerticalRowsScrollingState = isVerticalRowsScrollingState,
            carouselRows = presentation.rows,
            verticalRowListState = verticalRowListState,
            focusedItemByRow = stableFocusedItemByRow,
            rowListStates = stableRowListStates,
            loadMoreRequestedTotals = stableLoadMoreRequestedTotals,
            focusState = focusState,
            activeRowKey = activeRowKey,
            activeItemIndex = activeItemIndex,
            isFastScrolling = isFastScrolling,
            onFastScrollingChanged = onFastScrollingChangedLambda,
            contentFocusRequester = resultsContentFocusRequester,
            rowsViewportHeight = metrics.rowsViewportHeight,
            catalogBottomPadding = NuvioTheme.spacing.none,
            verticalRowBringIntoViewSpec = verticalRowBringIntoViewSpec,
            onRowItemFocusedInternal = onRowItemFocusedInternalLambda,
            onNavigateToDetail = onNavigateToDetailLambda,
            onNavigateToFolderDetail = onNavigateToFolderDetailLambda,
            onLoadMoreCatalog = onLoadMoreCatalog,
            onContinueWatchingClick = onContinueWatchingClickLambda,
            onContinueWatchingOptions = onContinueWatchingOptionsLambda,
            onRequestLazyCatalogLoad = onRequestLazyCatalogLoadLambda,
            onBackdropInteraction = onBackdropInteractionLambda,
            onItemFocus = onItemFocus,
            onPreloadAdjacentItem = onPreloadAdjacentItem,
            onExpandedCatalogFocusKeyChange = onExpandedCatalogFocusKeyChangeLambda,
            isCatalogItemWatched = isCatalogItemWatched,
            onCatalogItemLongPress = onCatalogItemLongPressLambda,
            enrichedCardArtStore = enrichedCardArtStore,
            targetFocusStore = targetFocusStore,
            onRapidHorizontalNavChange = onRapidHorizontalNavChangeLambda,
            trailerPreviewUrls = stableTrailerPreviewUrls,
            trailerPreviewAudioUrls = stableTrailerPreviewAudioUrls,
            useLandscapePosters = metrics.useLandscapePosters,
            alwaysShowLandscapeClearlogo = metrics.alwaysShowLandscapeClearlogo,
            showLabels = uiState.modernPosterLabelsEnabled,
            posterCardCornerRadius = uiState.posterCardCornerRadiusDp.dp,
            focusedPosterBackdropTrailerMuted = uiState.focusedPosterBackdropTrailerMuted,
            effectiveExpandEnabled = metrics.effectiveExpandEnabled,
            effectiveAutoplayEnabled = metrics.effectiveAutoplayEnabled,
            trailerPlaybackTarget = metrics.trailerPlaybackTarget,
            expandedCatalogFocusKey = expandedCatalogFocusKey,
            expandedTrailerPreviewUrl = remember { { heroTrailerUrlsState.value.first } },
            expandedTrailerPreviewAudioUrl = remember { { heroTrailerUrlsState.value.second } },
            portraitCatalogCardWidth = metrics.portraitCatalogCardWidth,
            portraitCatalogCardHeight = metrics.portraitCatalogCardHeight,
            landscapeCatalogCardWidth = metrics.landscapeCatalogCardWidth,
            landscapeCatalogCardHeight = metrics.landscapeCatalogCardHeight,
            continueWatchingCardWidth = metrics.portraitCatalogCardWidth,
            continueWatchingCardHeight = metrics.portraitCatalogCardHeight,
            blurUnwatchedEpisodes = false,
            useEpisodeThumbnails = false,
            continueWatchingCardStyle = com.nuvio.tv.domain.model.ContinueWatchingCardStyle.CARD,
            continueWatchingCornerRadius = uiState.posterCardCornerRadiusDp.dp,
            pendingRowFocusKey = pendingRowFocusKey,
            pendingRowFocusIndex = pendingRowFocusIndex,
            pendingRowFocusNonce = pendingRowFocusNonce,
            onPendingRowFocusCleared = onPendingRowFocusClearedLambda,
            onActiveRowKeyChange = onActiveRowKeyChangeLambda,
            onActiveItemIndexChange = onActiveItemIndexChangeLambda,
            lastHeroNavigationAtMs = lastHeroNavigationAtMs,
            onLastHeroNavigationAtMsChange = onLastHeroNavigationAtMsChangeLambda,
            onHeroFocusSettleDelayChange = onHeroFocusSettleDelayChangeLambda,
            lastFocusedContinueWatchingIndex = lastFocusedContinueWatchingIndex,
            onLastFocusedContinueWatchingIndexChange = onLastFocusedContinueWatchingIndexChangeLambda,
            focusedCatalogSelection = focusedCatalogSelection,
            onFocusedCatalogSelectionChange = onFocusedCatalogSelectionChangeLambda,
            focusedHeroMediaNonce = focusedHeroMediaNonce,
            onFocusedHeroMediaNonceChange = onFocusedHeroMediaNonceChangeLambda,
            onExpansionInteractionNonceChange = onExpansionInteractionNonceChangeLambda,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .onFocusChanged { state ->
                    val hasFocus = state.hasFocus
                    resultsHaveFocus = hasFocus
                    if (hasFocus) {
                        onSearchBarRevealedChanged(false)
                    } else {
                        focusedCatalogSelection.value = null
                        expandedCatalogFocusKey.value = null
                    }
                }
                .onPreviewKeyEvent { event ->
                    val firstRowKey = presentation.rows.list.firstOrNull()?.key
                    if (event.type == KeyEventType.KeyDown &&
                        event.key == Key.DirectionUp &&
                        resultsHaveFocus &&
                        activeRowKey.value == firstRowKey
                    ) {
                        expandedCatalogFocusKey.value = null
                        revealAndFocusInput(false)
                        return@onPreviewKeyEvent true
                    }
                    false
                }
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun ClassicSearchResults(
    uiState: SearchUiState,
    effectiveCatalogRows: List<CatalogRow>,
    posterCardStyle: PosterCardStyle,
    watchedMovieIds: Set<String>,
    watchedSeriesIds: Set<String>,
    trailerPreviewUrls: Map<String, String>,
    trailerPreviewAudioUrls: Map<String, String>,
    inputRowHasFocus: Boolean,
    backToFieldLatched: Boolean,
    focusResults: Boolean,
    focusResultsNonce: Int = 0,
    onFocusResultsHandled: () -> Unit,
    onBackToFieldLatchedChange: (Boolean) -> Unit,
    lastInputFocusRequester: FocusRequester,
    keyboardController: SoftwareKeyboardController?,
    restoringSearchFocus: State<Boolean>,
    savedFocusRowKey: String?,
    savedFocusItemIndex: Int,
    savedRowScrollPositions: Map<String, Pair<Int, Int>>,
    savedVerticalRowScrollIndex: Int,
    savedVerticalRowScrollOffset: Int,
    onSearchFocusRestored: () -> Unit,
    onNavigateToDetailWithSave: (
        itemId: String,
        itemType: String,
        addonBaseUrl: String,
        rowKey: String,
        itemIndex: Int,
        rowScrollPositions: Map<String, Pair<Int, Int>>,
        verticalScrollIndex: Int,
        verticalScrollOffset: Int
    ) -> Unit,
    onNavigateToSeeAll: (String, String, String) -> Unit,
    onItemFocus: (MetaPreview) -> Unit,
    onRequestTrailerPreview: (MetaPreview) -> Unit,
    onItemLongPress: (rowKey: String, item: MetaPreview, addonBaseUrl: String) -> Unit,
    onActivePositionChanged: (rowKey: String?, itemIndex: Int, rowScrollPositions: Map<String, Pair<Int, Int>>, verticalIndex: Int, verticalOffset: Int) -> Unit,
    searchHeaderSpacerHeight: Dp,
    onVerticalScrollOffsetChanged: (index: Int, offsetPx: Int) -> Unit,
    scrollToTopTrigger: Int = 0
) {
    val classicCatalogPosterCardStyle = remember(posterCardStyle) {
        posterCardStyle.copy(
            width = posterCardStyle.width * CLASSIC_SEARCH_POSTER_SCALE,
            height = posterCardStyle.height * CLASSIC_SEARCH_POSTER_SCALE
        )
    }
    val globalLandscape = LocalLandscapePosterMode.current
    val coroutineScope = rememberCoroutineScope()
    val listState = remember(uiState.submittedQuery) {
        LazyListState(
            firstVisibleItemIndex = if (restoringSearchFocus.value) savedVerticalRowScrollIndex else 0,
            firstVisibleItemScrollOffset = if (restoringSearchFocus.value) savedVerticalRowScrollOffset else 0
        )
    }
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .collect { (idx, off) -> onVerticalScrollOffsetChanged(idx, off) }
    }
    val searchRowStates = remember { mutableMapOf<String, LazyListState>() }
    val searchRowFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val searchRowEntryFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val searchRowFocusedItemIndex = remember { mutableMapOf<String, Int>() }
    var focusResetCounter by remember { mutableIntStateOf(0) }
    var focusResetRowKey by remember { mutableStateOf<String?>(null) }
    val focusedResultItemIndex = remember { mutableIntStateOf(savedFocusItemIndex.coerceAtLeast(0)) }
    var lastFocusedRowKey by remember { mutableStateOf(savedFocusRowKey) }
    var focusedArtwork by remember { mutableStateOf<ClassicFocusArtwork?>(null) }

    val visibleRowKeys = remember(effectiveCatalogRows) {
        effectiveCatalogRows.mapTo(mutableSetOf()) { it.stableKey() }
    }
    LaunchedEffect(visibleRowKeys) {
        searchRowStates.keys.retainAll(visibleRowKeys)
        searchRowFocusRequesters.keys.retainAll(visibleRowKeys)
        searchRowEntryFocusRequesters.keys.retainAll(visibleRowKeys)
        searchRowFocusedItemIndex.keys.retainAll(visibleRowKeys)
    }

    LaunchedEffect(
        uiState.searchClassicFocusGradientEnabled,
        inputRowHasFocus,
        lastFocusedRowKey,
        focusedResultItemIndex.intValue,
        effectiveCatalogRows,
        uiState.focusedPosterBackdropExpandEnabled,
        globalLandscape
    ) {
        if (!uiState.searchClassicFocusGradientEnabled || inputRowHasFocus) {
            focusedArtwork = null
            return@LaunchedEffect
        }
        val activeRow = lastFocusedRowKey?.let { key ->
            effectiveCatalogRows.firstOrNull { it.stableKey() == key }
        } ?: return@LaunchedEffect
        val item = activeRow.items.getOrNull(focusedResultItemIndex.intValue) ?: return@LaunchedEffect
        if (!item.id.startsWith("__placeholder_")) {
            focusedArtwork = item.toClassicFocusArtwork(
                useBackdrop = uiState.focusedPosterBackdropExpandEnabled,
                useLandscape = globalLandscape
            )
        }
    }

    var lastScrollResetQuery by remember { mutableStateOf(uiState.query) }
    LaunchedEffect(uiState.query) {
        if (uiState.query == lastScrollResetQuery) return@LaunchedEffect
        lastScrollResetQuery = uiState.query
        searchRowFocusedItemIndex.clear()
        focusedResultItemIndex.intValue = 0
        lastFocusedRowKey = null
        focusedArtwork = null
        listState.scrollToItem(0)
        searchRowStates.values.toList().forEach { it.scrollToItem(0) }
        onActivePositionChanged(null, 0, emptyMap(), 0, 0)
    }

    var lastScrollToTopTrigger by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(scrollToTopTrigger) {
        if (scrollToTopTrigger <= lastScrollToTopTrigger) return@LaunchedEffect
        lastScrollToTopTrigger = scrollToTopTrigger
        focusedArtwork = null
        listState.scrollToItem(0)
        onVerticalScrollOffsetChanged(0, 0)
    }

    val isVerticalScrollingState = remember(listState) {
        derivedStateOf { listState.isScrollInProgress }
    }

    BackHandler(enabled = !inputRowHasFocus && !backToFieldLatched && lastFocusedRowKey != null) {
        val focusedRowKey = lastFocusedRowKey
        val focusedIdx = focusedResultItemIndex.intValue
        if (focusedIdx > 0 && focusedRowKey != null) {
            searchRowFocusedItemIndex[focusedRowKey] = 0
            focusedResultItemIndex.intValue = 0
            focusResetRowKey = focusedRowKey
            focusResetCounter++
            coroutineScope.launch {
                repeat(2) { withFrameNanos { } }
                searchRowStates[focusedRowKey]?.scrollToItem(0)
                searchRowEntryFocusRequesters[focusedRowKey]?.let { runCatching { it.requestFocus() } }
            }
        } else {
            onBackToFieldLatchedChange(true)
            focusedArtwork = null
            coroutineScope.launch {
                listState.scrollToItem(0)
                repeat(2) { withFrameNanos { } }
                runCatching { lastInputFocusRequester.requestFocus() }
                keyboardController?.hide()
            }
        }
    }

    val captureScrollPositions: () -> Map<String, Pair<Int, Int>> = {
        searchRowStates.mapValues { (_, rowState) ->
            rowState.firstVisibleItemIndex to rowState.firstVisibleItemScrollOffset
        }
    }

    val firstRealRowIndex = remember(effectiveCatalogRows) {
        effectiveCatalogRows.indexOfFirst { row ->
            row.items.any { !it.id.startsWith("__placeholder_") }
        }.takeIf { it >= 0 } ?: 0
    }
    var classicResultsHaveFocus by remember { mutableStateOf(false) }

    LaunchedEffect(focusResultsNonce, firstRealRowIndex, effectiveCatalogRows) {
        if (!focusResults) return@LaunchedEffect
        val targetRow = effectiveCatalogRows.getOrNull(firstRealRowIndex) ?: return@LaunchedEffect
        if (targetRow.items.none { !it.id.startsWith("__placeholder_") }) return@LaunchedEffect
        val targetKey = targetRow.stableKey()
        if (listState.firstVisibleItemIndex > 0) {
            listState.scrollToItem(0)
        }
        var attempts = 0
        while (!classicResultsHaveFocus && attempts < 8) {
            withFrameNanos { }
            if (!classicResultsHaveFocus) {
                runCatching {
                    searchRowEntryFocusRequesters[targetKey]?.requestFocus()
                        ?: searchRowFocusRequesters[targetKey]?.requestFocus()
                }
            }
            attempts++
        }
        onFocusResultsHandled()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(NuvioTheme.colors.Background)
    ) {
        ClassicFocusGradientBackdrop(
            artworkProvider = { focusedArtwork },
            enabled = uiState.searchClassicFocusGradientEnabled,
            updatesPausedProvider = { isVerticalScrollingState.value },
            modifier = Modifier.fillMaxSize()
        )

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .onFocusChanged { classicResultsHaveFocus = it.hasFocus }
                .dpadRepeatThrottle(),
            state = listState,
            contentPadding = PaddingValues(top = NuvioTheme.spacing.lg, bottom = NuvioTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.lg)
        ) {
            item(key = "search_spacer") {
                Spacer(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(searchHeaderSpacerHeight)
                )
            }

            itemsIndexed(
                items = effectiveCatalogRows,
                key = { index, item -> "${item.stableKey()}_$index" },
                contentType = { _, _ -> "catalog_row" }
            ) { index, catalogRow ->
                val catalogKey = catalogRow.stableKey()
                val isPlaceholder = catalogRow.isLoading &&
                    catalogRow.items.firstOrNull()?.id?.startsWith("__placeholder_") == true
                val hasEnoughForSeeAll = !isPlaceholder && catalogRow.items.size >= 15

                val rowState = searchRowStates.getOrPut(catalogKey) {
                    val saved = savedRowScrollPositions[catalogKey]
                    LazyListState(
                        firstVisibleItemIndex = saved?.first ?: 0,
                        firstVisibleItemScrollOffset = saved?.second ?: 0
                    )
                }
                val rowFocusRequester = searchRowFocusRequesters.getOrPut(catalogKey) { FocusRequester() }
                val entryFocusRequester = searchRowEntryFocusRequesters.getOrPut(catalogKey) { FocusRequester() }

                CatalogRowSection(
                    catalogRow = catalogRow,
                    posterCardStyle = classicCatalogPosterCardStyle,
                    modifier = if (index == 0) {
                        Modifier.onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp) {
                                coroutineScope.launch {
                                    listState.scrollToItem(0)
                                    repeat(2) { withFrameNanos { } }
                                    runCatching { lastInputFocusRequester.requestFocus() }
                                    keyboardController?.hide()
                                }
                                true
                            } else {
                                false
                            }
                        }
                    } else {
                        Modifier
                    },
                    showSeeAll = hasEnoughForSeeAll,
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
                    onRequestTrailerPreview = onRequestTrailerPreview,
                    enableRowFocusRestorer = true,
                    rowFocusRequester = rowFocusRequester,
                    entryFocusRequester = entryFocusRequester,
                    upFocusRequester = if (index == 0) lastInputFocusRequester else null,
                    listState = rowState,
                    restorerFocusedIndex = if (restoringSearchFocus.value && catalogKey == savedFocusRowKey) {
                        savedFocusItemIndex
                    } else {
                        searchRowFocusedItemIndex[catalogKey] ?: -1
                    },
                    focusResetToken = if (catalogKey == focusResetRowKey) {
                        "${uiState.query}#$focusResetCounter"
                    } else {
                        uiState.query
                    },
                    isItemWatched = { item ->
                        val isSeries = item.apiType.equals("series", ignoreCase = true) ||
                            item.apiType.equals("tv", ignoreCase = true)
                        if (isSeries) item.id in watchedSeriesIds else item.id in watchedMovieIds
                    },
                    focusedItemIndex = when {
                        restoringSearchFocus.value && catalogKey == savedFocusRowKey -> savedFocusItemIndex
                        focusResults && index == firstRealRowIndex -> searchRowFocusedItemIndex[catalogKey] ?: 0
                        else -> -1
                    },
                    onItemFocused = { itemIndex ->
                        if (focusResults) onFocusResultsHandled()
                        if (restoringSearchFocus.value) onSearchFocusRestored()
                        onBackToFieldLatchedChange(false)
                        searchRowFocusedItemIndex[catalogKey] = itemIndex
                        focusedResultItemIndex.intValue = itemIndex
                        lastFocusedRowKey = catalogKey
                        onActivePositionChanged(
                            catalogKey,
                            itemIndex,
                            captureScrollPositions(),
                            listState.firstVisibleItemIndex,
                            listState.firstVisibleItemScrollOffset
                        )
                        catalogRow.items.getOrNull(itemIndex)?.let { item ->
                            if (!isPlaceholder) {
                                onItemFocus(item)
                                if (uiState.searchClassicFocusGradientEnabled) {
                                    focusedArtwork = item.toClassicFocusArtwork(
                                        useBackdrop = uiState.focusedPosterBackdropExpandEnabled,
                                        useLandscape = globalLandscape
                                    )
                                }
                            }
                        }
                    },
                    onItemFocus = { item ->
                        if (!isPlaceholder) {
                            onItemFocus(item)
                        }
                    },
                    onItemClick = { id, type, addonBaseUrl ->
                        lastFocusedRowKey = catalogKey
                        val clickedItem = catalogRow.items.firstOrNull { it.id == id }
                        HeroBackdropState.update(clickedItem?.backdropUrl)
                        onNavigateToDetailWithSave(
                            id,
                            type,
                            addonBaseUrl,
                            catalogKey,
                            searchRowFocusedItemIndex[catalogKey] ?: 0,
                            captureScrollPositions(),
                            listState.firstVisibleItemIndex,
                            listState.firstVisibleItemScrollOffset
                        )
                    },
                    onItemLongPress = { item, addonBaseUrl ->
                        onItemLongPress(catalogKey, item, addonBaseUrl)
                    },
                    onSeeAll = {
                        onNavigateToSeeAll(catalogRow.catalogId, catalogRow.addonId, catalogRow.apiType)
                    }
                )
            }
        }
    }
}

private sealed interface SearchGridEntry {
    val gridKey: String

    data class Divider(
        override val gridKey: String,
        val title: String,
        val subtitle: String?
    ) : SearchGridEntry

    data class Content(
        override val gridKey: String,
        val rowKey: String,
        val itemIndex: Int,
        val item: MetaPreview,
        val addonBaseUrl: String,
        val isPlaceholder: Boolean,
        val isFirstRow: Boolean = false
    ) : SearchGridEntry

    data class SeeAll(
        override val gridKey: String,
        val rowKey: String,
        val catalogId: String,
        val addonId: String,
        val type: String
    ) : SearchGridEntry
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalTvMaterial3Api::class)
@Composable
internal fun GridSearchResults(
    uiState: SearchUiState,
    effectiveCatalogRows: List<CatalogRow>,
    posterCardStyle: PosterCardStyle,
    watchedMovieIds: Set<String>,
    watchedSeriesIds: Set<String>,
    inputRowHasFocus: Boolean,
    backToFieldLatched: Boolean,
    focusResults: Boolean,
    focusResultsNonce: Int = 0,
    onFocusResultsHandled: () -> Unit,
    onBackToFieldLatchedChange: (Boolean) -> Unit,
    lastInputFocusRequester: FocusRequester,
    keyboardController: SoftwareKeyboardController?,
    restoringSearchFocus: State<Boolean>,
    savedFocusRowKey: String?,
    savedFocusItemIndex: Int,
    savedVerticalRowScrollIndex: Int,
    savedVerticalRowScrollOffset: Int,
    onSearchFocusRestored: () -> Unit,
    onNavigateToDetailWithSave: (
        itemId: String,
        itemType: String,
        addonBaseUrl: String,
        rowKey: String,
        itemIndex: Int,
        rowScrollPositions: Map<String, Pair<Int, Int>>,
        verticalScrollIndex: Int,
        verticalScrollOffset: Int
    ) -> Unit,
    onNavigateToSeeAll: (String, String, String) -> Unit,
    onItemFocus: (MetaPreview) -> Unit,
    onItemLongPress: (rowKey: String, item: MetaPreview, addonBaseUrl: String) -> Unit,
    onActivePositionChanged: (rowKey: String?, itemIndex: Int, rowScrollPositions: Map<String, Pair<Int, Int>>, verticalIndex: Int, verticalOffset: Int) -> Unit,
    searchHeaderSpacerHeight: Dp,
    onVerticalScrollOffsetChanged: (index: Int, offsetPx: Int) -> Unit,
    scrollToTopTrigger: Int = 0
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val gridState = remember(uiState.submittedQuery) {
        LazyGridState(
            firstVisibleItemIndex = if (restoringSearchFocus.value) savedVerticalRowScrollIndex else 0,
            firstVisibleItemScrollOffset = if (restoringSearchFocus.value) savedVerticalRowScrollOffset else 0
        )
    }
    LaunchedEffect(gridState) {
        snapshotFlow { gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset }
            .collect { (idx, off) -> onVerticalScrollOffsetChanged(idx, off) }
    }
    val itemFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val firstGridItemFocusRequester = remember { FocusRequester() }
    var gridHasFocus by remember { mutableStateOf(false) }
    var lastFocusedItem by remember { mutableStateOf<Pair<String, Int>?>(null) }

    var lastQueryReset by remember { mutableStateOf(uiState.query) }
    LaunchedEffect(uiState.query) {
        if (uiState.query == lastQueryReset) return@LaunchedEffect
        lastQueryReset = uiState.query
        lastFocusedItem = null
        gridState.scrollToItem(0)
        onActivePositionChanged(null, 0, emptyMap(), 0, 0)
    }

    var lastScrollToTopTrigger by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(scrollToTopTrigger) {
        if (scrollToTopTrigger <= lastScrollToTopTrigger) return@LaunchedEffect
        lastScrollToTopTrigger = scrollToTopTrigger
        gridState.scrollToItem(0)
        onVerticalScrollOffsetChanged(0, 0)
    }

    BackHandler(enabled = gridHasFocus && !inputRowHasFocus && !backToFieldLatched) {
        onBackToFieldLatchedChange(true)
        coroutineScope.launch {
            gridState.scrollToItem(0)
            repeat(2) { withFrameNanos { } }
            runCatching { lastInputFocusRequester.requestFocus() }
            keyboardController?.hide()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(NuvioTheme.colors.Background)
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val gridWidth = maxWidth
            val horizontalPadding = NuvioTheme.spacing.xxxl + NuvioTheme.spacing.xl
            val spacing = NuvioTheme.spacing.md
            val availableWidth = gridWidth - horizontalPadding
            val globalLandscape = LocalLandscapePosterMode.current
            val gridColumnMinSize = if (globalLandscape) posterCardStyle.height else posterCardStyle.width
            val actualColumnsPerRow = remember(availableWidth, gridColumnMinSize, spacing) {
                ((availableWidth + spacing) / (gridColumnMinSize + spacing)).toInt().coerceAtLeast(1)
            }
            val gridRowCount = if (posterCardStyle.width.value.toInt() <= 104) 2 else 3

            val gridEntries = remember(
                effectiveCatalogRows,
                actualColumnsPerRow,
                gridRowCount,
                uiState.catalogTypeSuffixEnabled,
                uiState.catalogAddonNameEnabled,
                context
            ) {
                val maxItems = actualColumnsPerRow * gridRowCount
                val entries = mutableListOf<SearchGridEntry>()
                effectiveCatalogRows.forEachIndexed { rowIndex, catalogRow ->
                    val rowKey = catalogRow.stableKey()
                    val formattedName = catalogRow.catalogName.replaceFirstChar { it.uppercase() }
                    val typeLabel = localizedContentType(
                        context,
                        catalogRow.rawType.takeIf { it.isNotBlank() } ?: catalogRow.apiType
                    )
                    val displayName = when {
                        formattedName.isBlank() -> ""
                        uiState.catalogTypeSuffixEnabled && typeLabel.isNotEmpty() -> "$formattedName - $typeLabel"
                        else -> formattedName
                    }
                    val subtitle = if (uiState.catalogAddonNameEnabled && displayName.isNotBlank() && catalogRow.addonName.isNotBlank()) {
                        context.getString(R.string.catalog_from_addon, catalogRow.addonName)
                    } else {
                        null
                    }
                    entries += SearchGridEntry.Divider(
                        gridKey = "divider_${rowKey}_$rowIndex",
                        title = displayName.ifBlank { " " },
                        subtitle = subtitle
                    )

                    val isPlaceholder = catalogRow.isLoading &&
                        catalogRow.items.firstOrNull()?.id?.startsWith("__placeholder_") == true
                    val hasEnoughForSeeAll = !isPlaceholder && catalogRow.items.size >= 15
                    val capped = if (hasEnoughForSeeAll) {
                        val candidate = catalogRow.items.take((maxItems - 1).coerceAtLeast(1))
                        val totalWithSeeAll = candidate.size + 1
                        if (actualColumnsPerRow > 1 && totalWithSeeAll % actualColumnsPerRow == 1 && candidate.size >= actualColumnsPerRow) {
                            candidate.dropLast(1)
                        } else {
                            candidate
                        }
                    } else {
                        catalogRow.items.take(maxItems.coerceAtLeast(1))
                    }

                    val occurrenceCounts = mutableMapOf<String, Int>()
                    capped.forEachIndexed { itemIndex, item ->
                        val occ = occurrenceCounts.getOrDefault(item.id, 0)
                        occurrenceCounts[item.id] = occ + 1
                        entries += SearchGridEntry.Content(
                            gridKey = "item_${rowKey}_${rowIndex}_${item.id}_$occ",
                            rowKey = rowKey,
                            itemIndex = itemIndex,
                            item = item,
                            addonBaseUrl = catalogRow.addonBaseUrl,
                            isPlaceholder = isPlaceholder,
                            isFirstRow = rowIndex == 0 && itemIndex < actualColumnsPerRow
                        )
                    }

                    if (hasEnoughForSeeAll) {
                        entries += SearchGridEntry.SeeAll(
                            gridKey = "see_all_${rowKey}_$rowIndex",
                            rowKey = rowKey,
                            catalogId = catalogRow.catalogId,
                            addonId = catalogRow.addonId,
                            type = catalogRow.apiType
                        )
                    }
                }
                entries
            }

            val firstContentKey = remember(gridEntries) {
                gridEntries.firstOrNull { it is SearchGridEntry.Content && !it.isPlaceholder }?.gridKey
            }
            val savedTargetKey = remember(gridEntries, restoringSearchFocus.value, savedFocusRowKey, savedFocusItemIndex) {
                if (!restoringSearchFocus.value || savedFocusRowKey == null) null
                else gridEntries.firstOrNull { entry ->
                    entry is SearchGridEntry.Content &&
                        entry.rowKey == savedFocusRowKey &&
                        entry.itemIndex == savedFocusItemIndex
                }?.gridKey
            }

            LaunchedEffect(focusResultsNonce, firstContentKey) {
                if (!focusResults) return@LaunchedEffect
                if (firstContentKey == null) return@LaunchedEffect
                gridState.scrollToItem(0)
                var attempts = 0
                while (!gridHasFocus && attempts < 8) {
                    withFrameNanos { }
                    if (!gridHasFocus) {
                        runCatching { firstGridItemFocusRequester.requestFocus() }
                    }
                    attempts++
                }
                onFocusResultsHandled()
            }

            LaunchedEffect(savedTargetKey) {
                val targetKey = savedTargetKey ?: return@LaunchedEffect
                val targetRequester = if (targetKey == firstContentKey) {
                    firstGridItemFocusRequester
                } else {
                    itemFocusRequesters[targetKey]
                } ?: return@LaunchedEffect
                val entryIdx = gridEntries.indexOfFirst { it.gridKey == targetKey }
                if (entryIdx >= 0) {
                    gridState.scrollToItem(entryIdx + 1)
                }
                repeat(8) {
                    withFrameNanos { }
                    if (runCatching { targetRequester.requestFocus(); true }.getOrDefault(false)) {
                        onSearchFocusRestored()
                        return@LaunchedEffect
                    }
                }
            }

            val currentStickySection by remember(gridState, gridEntries) {
                derivedStateOf {
                    val firstIdx = gridState.firstVisibleItemIndex
                    if (firstIdx <= 1) return@derivedStateOf null
                    val entryIndex = (firstIdx - 1).coerceIn(0, (gridEntries.size - 1).coerceAtLeast(0))
                    var title: String? = null
                    for (i in entryIndex downTo 0) {
                        val entry = gridEntries.getOrNull(i)
                        if (entry is SearchGridEntry.Divider && entry.title.isNotBlank()) {
                            title = entry.title
                            break
                        }
                    }
                    title
                }
            }

            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Adaptive(minSize = gridColumnMinSize),
                modifier = Modifier
                    .fillMaxSize()
                    .onFocusChanged { gridHasFocus = it.hasFocus }
                    .dpadRepeatThrottle(),
                contentPadding = PaddingValues(
                    start = NuvioTheme.spacing.xxxl,
                    end = NuvioTheme.spacing.xl,
                    top = NuvioTheme.spacing.lg,
                    bottom = NuvioTheme.spacing.xxl
                ),
                horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md),
                verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.lg)
            ) {
                item(
                    key = "search_spacer",
                    span = { GridItemSpan(maxLineSpan) },
                    contentType = { "search_spacer" }
                ) {
                    Spacer(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(searchHeaderSpacerHeight)
                    )
                }

                items(
                    items = gridEntries,
                    key = { it.gridKey },
                    span = { entry ->
                        when (entry) {
                            is SearchGridEntry.Divider -> GridItemSpan(maxLineSpan)
                            else -> GridItemSpan(1)
                        }
                    },
                    contentType = { entry ->
                        when (entry) {
                            is SearchGridEntry.Divider -> "divider"
                            is SearchGridEntry.Content -> "content"
                            is SearchGridEntry.SeeAll -> "see_all"
                        }
                    }
                ) { entry ->
                    when (entry) {
                        is SearchGridEntry.Divider -> {
                            SectionDivider(
                                catalogName = entry.title,
                                subtitle = entry.subtitle
                            )
                        }

                        is SearchGridEntry.Content -> {
                            val requester = if (entry.gridKey == firstContentKey) {
                                firstGridItemFocusRequester
                            } else {
                                itemFocusRequesters.getOrPut(entry.gridKey) { FocusRequester() }
                            }
                            GridContentCard(
                                item = entry.item,
                                modifier = if (entry.isFirstRow) {
                                    Modifier.onPreviewKeyEvent { event ->
                                        if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp) {
                                            coroutineScope.launch {
                                                gridState.scrollToItem(0)
                                                repeat(2) { withFrameNanos { } }
                                                runCatching { lastInputFocusRequester.requestFocus() }
                                                keyboardController?.hide()
                                            }
                                            true
                                        } else {
                                            false
                                        }
                                    }
                                } else {
                                    Modifier
                                },
                                posterCardStyle = posterCardStyle,
                                showLabel = uiState.posterLabelsEnabled && !entry.isPlaceholder,
                                isWatched = !entry.isPlaceholder && run {
                                    val isSeries = entry.item.apiType.equals("series", ignoreCase = true) ||
                                        entry.item.apiType.equals("tv", ignoreCase = true)
                                    if (isSeries) entry.item.id in watchedSeriesIds else entry.item.id in watchedMovieIds
                                },
                                focusRequester = requester,
                                upFocusRequester = if (entry.isFirstRow) lastInputFocusRequester else null,
                                onFocused = {
                                    if (focusResults) onFocusResultsHandled()
                                    if (restoringSearchFocus.value) onSearchFocusRestored()
                                    onBackToFieldLatchedChange(false)
                                    lastFocusedItem = entry.rowKey to entry.itemIndex
                                    onActivePositionChanged(
                                        entry.rowKey,
                                        entry.itemIndex,
                                        emptyMap(),
                                        gridState.firstVisibleItemIndex,
                                        gridState.firstVisibleItemScrollOffset
                                    )
                                    if (!entry.isPlaceholder) {
                                        onItemFocus(entry.item)
                                    }
                                },
                                onClick = {
                                    if (!entry.isPlaceholder) {
                                        HeroBackdropState.update(entry.item.backdropUrl)
                                        onNavigateToDetailWithSave(
                                            entry.item.id,
                                            entry.item.apiType,
                                            entry.addonBaseUrl,
                                            entry.rowKey,
                                            entry.itemIndex,
                                            emptyMap(),
                                            gridState.firstVisibleItemIndex,
                                            gridState.firstVisibleItemScrollOffset
                                        )
                                    }
                                },
                                onLongPress = {
                                    if (!entry.isPlaceholder) {
                                        onItemLongPress(entry.rowKey, entry.item, entry.addonBaseUrl)
                                    }
                                }
                            )
                        }

                        is SearchGridEntry.SeeAll -> {
                            SeeAllGridCard(
                                onClick = {
                                    onNavigateToSeeAll(entry.catalogId, entry.addonId, entry.type)
                                },
                                posterCardStyle = posterCardStyle,
                                focusRequester = itemFocusRequesters.getOrPut(entry.gridKey) { FocusRequester() },
                                onFocused = {
                                    if (restoringSearchFocus.value) onSearchFocusRestored()
                                    onBackToFieldLatchedChange(false)
                                }
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = currentStickySection != null,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.TopCenter)
            ) {
                StickyCategoryHeader(sectionName = currentStickySection.orEmpty())
            }
        }
    }
}

@Composable
private fun SearchResultsIsolatedReadScope(content: @Composable () -> Unit) {
    content()
}
