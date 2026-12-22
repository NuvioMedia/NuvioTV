package com.nuvio.tv.ui.screens.search

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.tv.R
import com.nuvio.tv.core.player.LocalBackgroundTrailerController
import com.nuvio.tv.domain.model.DiscoverLocation
import com.nuvio.tv.ui.components.EmptyScreenState
import com.nuvio.tv.ui.screens.home.DISCOVER_HERO_TRAILER_OWNER
import com.nuvio.tv.ui.screens.home.HeroBackdropState
import com.nuvio.tv.ui.theme.NuvioTheme

@Composable
fun DiscoverScreen(
    viewModel: SearchViewModel = hiltViewModel(),
    showBuiltInHeader: Boolean = true,
    onNavigateToDetail: (String, String, String) -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val watchedMovieIds by viewModel.watchedMovieIds.collectAsStateWithLifecycle()
    val watchedSeriesIds by viewModel.watchedSeriesIds.collectAsStateWithLifecycle()
    val enrichingItemId = viewModel.enrichingItemId.collectAsStateWithLifecycle()
    val enrichedPreviews = viewModel.enrichedPreviews.collectAsStateWithLifecycle()
    val failedEnrichmentIds = viewModel.failedEnrichmentIds.collectAsStateWithLifecycle()
    val trailerPreviewUrls by viewModel.trailerPreviewUrls.collectAsStateWithLifecycle()
    val trailerPreviewAudioUrls by viewModel.trailerPreviewAudioUrls.collectAsStateWithLifecycle()

    val lifecycleOwner = LocalLifecycleOwner.current
    var discoverFocusedItemIndex by rememberSaveable { mutableStateOf(0) }
    var restoreDiscoverFocus by rememberSaveable { mutableStateOf(false) }
    var pendingDiscoverRestoreOnResume by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(uiState.discoverLocation) {
        if (uiState.discoverLocation != DiscoverLocation.OFF) {
            viewModel.ensureDiscoverModernLoaded()
        }
    }

    val latestPendingDiscoverRestore by rememberUpdatedState(pendingDiscoverRestoreOnResume)
    DisposableEffect(lifecycleOwner) {
        fun consumePendingDiscoverRestore() {
            if (!latestPendingDiscoverRestore) return
            restoreDiscoverFocus = true
            pendingDiscoverRestoreOnResume = false
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                consumePendingDiscoverRestore()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        // The RESUMED event can fire before this effect is registered (entry already resumed on
        // re-entry); consume it here so blockFilterFocus can never stay stuck.
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            consumePendingDiscoverRestore()
        }
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val backgroundTrailerController = LocalBackgroundTrailerController.current
    val rootBackgroundColor = NuvioTheme.colors.Background

    val navigateToDetailWithTrailer = remember(viewModel, onNavigateToDetail) {
        { itemId: String, itemType: String, addonBaseUrl: String ->
            pendingDiscoverRestoreOnResume = true
            viewModel.beginDiscoverTrailerHandoff(itemId)
            val clickedItem = viewModel.uiState.value.discoverResults.firstOrNull { it.id == itemId }
            val backdrop = viewModel.enrichedPreviews.value[itemId]?.backdropUrl ?: clickedItem?.backdropUrl
            HeroBackdropState.update(backdrop)
            onNavigateToDetail(itemId, itemType, addonBaseUrl)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind {
                if (backgroundTrailerController?.isRenderingFor(DISCOVER_HERO_TRAILER_OWNER) != true) {
                    drawRect(rootBackgroundColor)
                }
            }
    ) {
        if (uiState.discoverLocation == DiscoverLocation.OFF) {
            EmptyScreenState(
                title = stringResource(R.string.discover_disabled_title),
                subtitle = stringResource(R.string.discover_disabled_subtitle),
                icon = Icons.Default.Search
            )
        } else {
            DiscoverSection(
                uiState = uiState,
                watchedMovieIds = watchedMovieIds,
                watchedSeriesIds = watchedSeriesIds,
                enrichingItemId = enrichingItemId,
                enrichedPreviews = enrichedPreviews,
                failedEnrichmentIds = failedEnrichmentIds,
                trailerPreviewUrls = trailerPreviewUrls,
                trailerPreviewAudioUrls = trailerPreviewAudioUrls,
                showBuiltInHeader = showBuiltInHeader,
                focusedItemIndex = discoverFocusedItemIndex,
                shouldRestoreFocusedItem = restoreDiscoverFocus,
                blockFilterFocus = restoreDiscoverFocus || pendingDiscoverRestoreOnResume,
                onRestoreFocusedItemHandled = { restoreDiscoverFocus = false },
                onNavigateToDetail = navigateToDetailWithTrailer,
                onDiscoverItemFocused = { index ->
                    discoverFocusedItemIndex = index
                },
                onItemFocus = viewModel::onDiscoverItemFocus,
                onPreloadAdjacentItem = viewModel::preloadAdjacentDiscoverItem,
                onRequestTrailerPreview = { itemId, title, releaseInfo, apiType ->
                    viewModel.requestDiscoverTrailerPreview(itemId, title, releaseInfo, apiType)
                },
                onSelectType = {
                    discoverFocusedItemIndex = 0
                    viewModel.onEvent(SearchEvent.SelectDiscoverType(it))
                },
                onSelectCatalog = {
                    discoverFocusedItemIndex = 0
                    viewModel.onEvent(SearchEvent.SelectDiscoverCatalog(it))
                },
                onSelectGenre = {
                    discoverFocusedItemIndex = 0
                    viewModel.onEvent(SearchEvent.SelectDiscoverGenre(it))
                },
                onLoadMore = { viewModel.onEvent(SearchEvent.LoadNextDiscoverResults) },
                onItemLongPress = { item, addonBaseUrl ->
                    viewModel.posterOptions.show(item, addonBaseUrl)
                }
            )
        }

        val posterOptionsState by viewModel.posterOptions.state.collectAsState()
        com.nuvio.tv.ui.components.posteroptions.PosterOptionsHost(
            state = posterOptionsState,
            controller = viewModel.posterOptions,
            onNavigateToDetail = { id, type, addonBaseUrl ->
                navigateToDetailWithTrailer(id, type, addonBaseUrl)
            }
        )
    }
}
