package com.nuvio.tv.ui.screens.collection

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.R
import com.nuvio.tv.core.build.AppFeaturePolicy
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.tmdb.TmdbCollectionSourceResolver
import com.nuvio.tv.core.util.hasNoReleaseInfo
import com.nuvio.tv.core.util.isUnreleased
import com.nuvio.tv.core.trakt.TraktPublicListSourceResolver
import com.nuvio.tv.data.trailer.TrailerPlaybackSource
import com.nuvio.tv.data.trailer.TrailerService
import com.nuvio.tv.data.local.CollectionsDataStore
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.domain.model.AddonCatalogCollectionSource
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.CollectionSource
import com.nuvio.tv.domain.model.CollectionFolder
import com.nuvio.tv.domain.model.FocusedPosterTrailerPlaybackTarget
import com.nuvio.tv.domain.model.FolderViewMode
import com.nuvio.tv.domain.model.HomeImdbRatingsVisibility
import com.nuvio.tv.domain.model.HomeLayout
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.TmdbCollectionSource
import com.nuvio.tv.domain.model.TraktCollectionSource
import com.nuvio.tv.domain.model.enabledAddons
import com.nuvio.tv.domain.model.findCollectionCatalog
import com.nuvio.tv.domain.model.mergeCatalogPage
import com.nuvio.tv.domain.model.nextCatalogSkip
import com.nuvio.tv.domain.model.skipStep
import com.nuvio.tv.domain.model.supportsExtra
import com.nuvio.tv.domain.model.isSeriesLikeType
import com.nuvio.tv.domain.repository.AddonRepository
import com.nuvio.tv.domain.repository.WatchProgressRepository
import com.nuvio.tv.ui.screens.home.GridItem
import com.nuvio.tv.ui.screens.home.HomeRow
import com.nuvio.tv.ui.screens.home.HomeUiState
import com.nuvio.tv.ui.screens.home.ModernCarouselRowBuildCache
import com.nuvio.tv.ui.screens.home.ModernHomePresentationInput
import com.nuvio.tv.domain.model.PLACEHOLDER_IMAGE_URL
import com.nuvio.tv.ui.screens.home.buildModernHomePresentation
import com.nuvio.tv.ui.screens.home.homeItemStatusKey
import com.nuvio.tv.domain.repository.CatalogRepository
import com.nuvio.tv.core.poster.withCustomPosterUrls
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject

data class FolderDetailUiState(
    val folder: CollectionFolder? = null,
    val collectionTitle: String = "",
    val viewMode: FolderViewMode = FolderViewMode.TABBED_GRID,
    val homeLayout: HomeLayout = HomeLayout.MODERN,
    val homeImdbRatingsVisibility: HomeImdbRatingsVisibility = HomeImdbRatingsVisibility.SHOW_ALL,
    val posterLabelsEnabled: Boolean = true,
    val modernPosterLabelsEnabled: Boolean = false,
    val catalogAddonNameEnabled: Boolean = true,
    val catalogTypeSuffixEnabled: Boolean = true,
    val hideUnreleasedContent: Boolean = false,
    val showFullReleaseDate: Boolean = true,
    val modernLandscapePostersEnabled: Boolean = false,
    val modernHeroFullScreenBackdropEnabled: Boolean = false,
    val modernHeroCinematicBackgroundEnabled: Boolean = false,
    val alwaysShowLandscapeClearlogo: Boolean = false,
    val heroDescriptionAutoScrollEnabled: Boolean = false,
    val focusedPosterBackdropExpandEnabled: Boolean = false,
    val focusedPosterBackdropExpandDelaySeconds: Int = 3,
    val focusedPosterBackdropTrailerEnabled: Boolean = false,
    val focusedPosterBackdropTrailerMuted: Boolean = true,
    val focusedPosterBackdropTrailerPlaybackTarget: FocusedPosterTrailerPlaybackTarget =
        FocusedPosterTrailerPlaybackTarget.HERO_MEDIA,
    val classicFocusGradientEnabled: Boolean = false,
    val posterCardWidthDp: Int = 126,
    val posterCardHeightDp: Int = 189,
    val posterCardCornerRadiusDp: Int = 12,
    val tabs: List<FolderTab> = emptyList(),
    val selectedTabIndex: Int = 0,
    val isLoading: Boolean = true,
    val followLayoutHomeState: HomeUiState? = null,
    val movieWatchedStatus: Map<String, Boolean> = emptyMap()
)

data class FolderTab(
    val label: String,
    val typeLabel: String = "",
    val rawType: String = "",
    val source: CollectionSource? = null,
    val catalogRow: CatalogRow? = null,
    val isLoading: Boolean = true,
    val error: String? = null,
    val isAllTab: Boolean = false,
    val nextPageFailed: Boolean = false
)

data class FolderDetailGridFocusState(
    val verticalScrollIndex: Int = 0,
    val verticalScrollOffset: Int = 0,
    val focusedItemKey: String? = null,
    val hasSavedFocus: Boolean = false
)

private const val TRAILER_PREVIEW_DEBOUNCE_MS = 180L

@HiltViewModel
class FolderDetailViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    savedStateHandle: SavedStateHandle,
    private val collectionsDataStore: CollectionsDataStore,
    private val addonRepository: AddonRepository,
    private val catalogRepository: CatalogRepository,
    private val layoutPreferenceDataStore: LayoutPreferenceDataStore,
    private val watchProgressRepository: WatchProgressRepository,
    private val watchedSeriesStateHolder: com.nuvio.tv.data.local.WatchedSeriesStateHolder,
    private val tmdbService: com.nuvio.tv.core.tmdb.TmdbService,
    private val tmdbMetadataService: com.nuvio.tv.core.tmdb.TmdbMetadataService,
    private val tmdbSettingsDataStore: com.nuvio.tv.data.local.TmdbSettingsDataStore,
    private val mdbListRepository: com.nuvio.tv.data.repository.MDBListRepository,
    private val mdbListSettingsDataStore: com.nuvio.tv.data.local.MDBListSettingsDataStore,
    private val metaRepository: com.nuvio.tv.domain.repository.MetaRepository,
    private val trailerService: TrailerService,
    private val tmdbCollectionSourceResolver: TmdbCollectionSourceResolver,
    private val traktPublicListSourceResolver: TraktPublicListSourceResolver,
    private val trailerPlayerPool: com.nuvio.tv.core.player.TrailerPlayerPool,
    private val backgroundTrailerController: com.nuvio.tv.core.player.BackgroundTrailerController,
    val posterOptions: com.nuvio.tv.ui.components.posteroptions.PosterOptionsController
) : ViewModel() {

    private val collectionId: String = savedStateHandle["collectionId"] ?: ""
    private val folderId: String = savedStateHandle["folderId"] ?: ""

    private val _uiState = MutableStateFlow(FolderDetailUiState())
    val uiState: StateFlow<FolderDetailUiState> = _uiState.asStateFlow()

    private var movieWatchedJob: Job? = null
    private var enrichFocusJob: Job? = null
    private val enrichedItemIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val backgroundMetaPrefetchedIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val _enrichingItemId = MutableStateFlow<String?>(null)
    val enrichingItemId: StateFlow<String?> = _enrichingItemId.asStateFlow()
    private val _enrichedPreviews = MutableStateFlow<Map<String, MetaPreview>>(emptyMap())
    val enrichedPreviews: StateFlow<Map<String, MetaPreview>> = _enrichedPreviews.asStateFlow()
    private val _trailerPreviewUrls = MutableStateFlow<Map<String, String>>(emptyMap())
    val trailerPreviewUrls: StateFlow<Map<String, String>> = _trailerPreviewUrls.asStateFlow()
    private val _trailerPreviewAudioUrls = MutableStateFlow<Map<String, String>>(emptyMap())
    val trailerPreviewAudioUrls: StateFlow<Map<String, String>> = _trailerPreviewAudioUrls.asStateFlow()
    private val trailerPreviewLoadingIds = mutableSetOf<String>()
    private val trailerPreviewNegativeCache = mutableSetOf<String>()
    private val trailerPreviewYoutubeKeys = mutableMapOf<String, String>()
    private var continueTrailerInDetails = false
    private val modernCarouselRowBuildCache = ModernCarouselRowBuildCache()
    private var activeTrailerPreviewItemId: String? = null
    private var trailerPreviewRequestVersion: Long = 0L
    private var trailerPreviewJob: Job? = null

    /** Items for which enrichment was attempted but produced no enriched data. */
    private val _failedEnrichmentIds = MutableStateFlow<Set<String>>(emptySet())
    val failedEnrichmentIds: StateFlow<Set<String>> = _failedEnrichmentIds.asStateFlow()

    private val _scrollToTopTrigger = MutableStateFlow(0)
    val scrollToTopTrigger: StateFlow<Int> = _scrollToTopTrigger.asStateFlow()

    private var adjacentItemPrefetchJob: Job? = null
    private var pendingAdjacentPrefetchItemId: String? = null
    private val prefetchedTmdbIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val prefetchedExternalMetaIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    // MDBList batch prefetch for folder detail (follow-layout modern hero)
    private val mdbBatchNegativeIds: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private var mdbBatchJob: Job? = null
    @Volatile private var mdbBatchHasFired = false
    @Volatile private var mdbLastFocusedRowKey: String? = null
    @Volatile private var currentMdbListSettings: com.nuvio.tv.domain.model.MDBListSettings? = null

    private val _rowsFocusState = MutableStateFlow(com.nuvio.tv.ui.screens.home.HomeScreenFocusState())
    val rowsFocusState: StateFlow<com.nuvio.tv.ui.screens.home.HomeScreenFocusState> = _rowsFocusState.asStateFlow()

    private val _followLayoutFocusState = MutableStateFlow(com.nuvio.tv.ui.screens.home.HomeScreenFocusState())
    val followLayoutFocusState: StateFlow<com.nuvio.tv.ui.screens.home.HomeScreenFocusState> = _followLayoutFocusState.asStateFlow()

    private val _tabFocusStates = MutableStateFlow<Map<Int, FolderDetailGridFocusState>>(emptyMap())
    val tabFocusStates: StateFlow<Map<Int, FolderDetailGridFocusState>> = _tabFocusStates.asStateFlow()

    init {
        posterOptions.bind(viewModelScope)
        loadFolder()
        observeWatchedStatusCombined()
        viewModelScope.launch {
            mdbListSettingsDataStore.settings.distinctUntilChanged().collect { currentMdbListSettings = it }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.focusedPosterTrailerContinueInDetails.collect { enabled ->
                continueTrailerInDetails = enabled
            }
        }
    }

    private fun observeWatchedStatusCombined() {
        movieWatchedJob = viewModelScope.launch {
            combine(
                watchProgressRepository.observeWatchedMovieIds(),
                watchedSeriesStateHolder.fullyWatchedSeriesIds,
                _uiState.map { state -> state.tabs.flatMap { it.catalogRow?.items.orEmpty() } }
                    .distinctUntilChanged()
            ) { movieWatchedIds, seriesWatchedIds, allItems ->
                Triple(movieWatchedIds, seriesWatchedIds, allItems)
            }.collectLatest { (movieWatchedIds, seriesWatchedIds, allItems) ->
                val newStatus = mutableMapOf<String, Boolean>()
                allItems.forEach { item ->
                    val key = com.nuvio.tv.ui.screens.home.homeItemStatusKey(item.id, item.apiType)
                    val isWatched = when (item.apiType) {
                        "series", "tv" -> item.id in seriesWatchedIds
                        else -> !isSeriesLikeType(item.apiType) && item.id in movieWatchedIds
                    }
                    newStatus[key] = isWatched
                }
                _uiState.update { s ->
                    if (s.movieWatchedStatus == newStatus) s else s.copy(movieWatchedStatus = newStatus)
                }
                rebuildFollowLayoutState()
            }
        }
    }

    private val hasAllTab: Boolean
        get() {
            val state = _uiState.value
            val folder = state.folder ?: return false
            return state.tabs.firstOrNull()?.isAllTab == true && folder.sources.size >= 2
        }

    private fun loadFolder() {
        viewModelScope.launch {
            val collections = collectionsDataStore.collections.first()
            val collection = collections.find { it.id == collectionId }
            val folder = collection?.folders?.find { it.id == folderId }

            if (folder == null || folder.sources.isEmpty()) {
                _uiState.update {
                    it.copy(
                        folder = folder,
                        collectionTitle = collection?.title ?: "",
                        viewMode = collection?.viewMode ?: FolderViewMode.TABBED_GRID,
                        isLoading = false
                    )
                }
                return@launch
            }

            val addons = addonRepository.getInstalledAddons().first().enabledAddons()
            val homeLayout = layoutPreferenceDataStore.selectedLayout.first()
            val homeImdbRatingsVisibility = layoutPreferenceDataStore.homeImdbRatingsVisibility.first()
            val posterLabelsEnabled = layoutPreferenceDataStore.posterLabelsEnabled.first()
            val modernPosterLabelsEnabled = layoutPreferenceDataStore.modernPosterLabelsEnabled.first()
            val catalogAddonNameEnabled = layoutPreferenceDataStore.catalogAddonNameEnabled.first()
            val catalogTypeSuffixEnabled = layoutPreferenceDataStore.catalogTypeSuffixEnabled.first()
            val hideUnreleasedContent = layoutPreferenceDataStore.hideUnreleasedContent.first()
            val showFullReleaseDate = layoutPreferenceDataStore.showFullReleaseDate.first()
            val modernLandscapePosters = layoutPreferenceDataStore.modernLandscapePostersEnabled.first()
            val modernFullScreenBackdrop = layoutPreferenceDataStore.modernHeroFullScreenBackdropEnabled.first()
            val modernHeroCinematicBackground = layoutPreferenceDataStore.modernHeroCinematicBackgroundEnabled.first()
            val alwaysShowLandscapeClearlogo = layoutPreferenceDataStore.alwaysShowLandscapeClearlogo.first()
            val heroDescriptionAutoScrollEnabled = layoutPreferenceDataStore.heroDescriptionAutoScrollEnabled.first()
            val focusedPosterBackdropExpandEnabled = layoutPreferenceDataStore.focusedPosterBackdropExpandEnabled.first()
            val focusedPosterBackdropExpandDelaySeconds = layoutPreferenceDataStore.focusedPosterBackdropExpandDelaySeconds.first()
            val focusedPosterBackdropTrailerEnabled = layoutPreferenceDataStore.focusedPosterBackdropTrailerEnabled.first()
            val focusedPosterBackdropTrailerMuted = layoutPreferenceDataStore.focusedPosterBackdropTrailerMuted.first()
            val focusedPosterBackdropTrailerPlaybackTarget =
                layoutPreferenceDataStore.focusedPosterBackdropTrailerPlaybackTarget.first()
            val classicFocusGradientEnabled = layoutPreferenceDataStore.classicFocusGradientEnabled.first()
            val posterCardWidthDp = layoutPreferenceDataStore.posterCardWidthDp.first()
            val posterCardHeightDp = layoutPreferenceDataStore.posterCardHeightDp.first()
            val posterCardCornerRadiusDp = layoutPreferenceDataStore.posterCardCornerRadiusDp.first()
            val showAll = (collection?.showAllTab ?: true) && folder.sources.size >= 2

            val viewMode = collection?.viewMode ?: FolderViewMode.TABBED_GRID
            val useShimmerPlaceholders = viewMode == FolderViewMode.FOLLOW_LAYOUT &&
                (homeLayout == HomeLayout.MODERN || homeLayout == HomeLayout.CLASSIC)

            val sourceTabs = folder.sources.map { source ->
                val (name, typeLabel, rawType) = when (source) {
                    is AddonCatalogCollectionSource -> {
                        val addon = addons.find { it.id == source.addonId }
                        val catalog = addon?.catalogs?.findCollectionCatalog(source.type, source.catalogId)
                            ?: addon?.catalogs?.findCollectionCatalog(source.type, source.catalogId.substringBefore(","))
                            ?: addons.firstNotNullOfOrNull { a -> a.catalogs.findCollectionCatalog(source.type, source.catalogId) }
                        val labels = buildAddonTabLabels(source, catalog?.name)
                        Triple(labels.first, labels.second, catalog?.apiType ?: source.type)
                    }
                    is TmdbCollectionSource -> Triple(source.title, buildTmdbTypeLabel(source), source.mediaType.value.toCollectionRawType())
                    is TraktCollectionSource -> Triple(source.title, buildTraktTypeLabel(source), source.mediaType.value.toCollectionRawType())
                }
                // Generate placeholder CatalogRow with shimmer items for Modern/Classic follow-layout
                val placeholderRow = if (useShimmerPlaceholders) {
                    val (placeholderAddonId, placeholderCatalogId, placeholderBaseUrl) = when (source) {
                        is AddonCatalogCollectionSource -> {
                            val baseUrl = addons.find { it.id == source.addonId }?.baseUrl ?: ""
                            Triple(source.addonId, source.catalogId, baseUrl)
                        }
                        is TmdbCollectionSource -> Triple("tmdb", buildTmdbSourceKey(source), "")
                        is TraktCollectionSource -> Triple("trakt", buildTraktSourceKey(source), "")
                    }
                    val apiType = rawType.ifBlank { "movie" }
                    val fakeItems = (0 until 8).map { i ->
                        MetaPreview(
                            id = "__placeholder_${placeholderCatalogId}_$i",
                            type = com.nuvio.tv.domain.model.ContentType.fromString(apiType),
                            rawType = apiType,
                            name = " ",
                            poster = PLACEHOLDER_IMAGE_URL,
                            posterShape = com.nuvio.tv.domain.model.PosterShape.POSTER,
                            background = null,
                            logo = null,
                            description = null,
                            releaseInfo = " ",
                            imdbRating = null,
                            genres = emptyList()
                        )
                    }
                    CatalogRow(
                        addonId = placeholderAddonId,
                        addonName = "",
                        addonBaseUrl = placeholderBaseUrl,
                        catalogId = placeholderCatalogId,
                        catalogName = name,
                        type = com.nuvio.tv.domain.model.ContentType.fromString(apiType),
                        rawType = apiType,
                        items = fakeItems,
                        isLoading = true,
                        hasMore = false
                    )
                } else null
                FolderTab(label = name, typeLabel = typeLabel, rawType = rawType, source = source, catalogRow = placeholderRow, isLoading = true)
            }

            val tabs = if (showAll) {
                listOf(
                    FolderTab(
                        label = appContext.getString(com.nuvio.tv.R.string.collections_tab_all),
                        typeLabel = appContext.getString(com.nuvio.tv.R.string.collections_tab_combined),
                        isLoading = true,
                        isAllTab = true
                    )
                ) + sourceTabs
            } else {
                sourceTabs
            }

            _uiState.update {
                it.copy(
                    folder = folder,
                    collectionTitle = collection?.title ?: "",
                    viewMode = viewMode,
                    homeLayout = homeLayout,
                    homeImdbRatingsVisibility = homeImdbRatingsVisibility,
                    posterLabelsEnabled = posterLabelsEnabled,
                    modernPosterLabelsEnabled = modernPosterLabelsEnabled,
                    catalogAddonNameEnabled = catalogAddonNameEnabled,
                    catalogTypeSuffixEnabled = catalogTypeSuffixEnabled,
                    hideUnreleasedContent = hideUnreleasedContent,
                    showFullReleaseDate = showFullReleaseDate,
                    modernLandscapePostersEnabled = modernLandscapePosters,
                    modernHeroFullScreenBackdropEnabled = modernFullScreenBackdrop,
                    modernHeroCinematicBackgroundEnabled = modernHeroCinematicBackground,
                    alwaysShowLandscapeClearlogo = alwaysShowLandscapeClearlogo,
                    heroDescriptionAutoScrollEnabled = heroDescriptionAutoScrollEnabled,
                    focusedPosterBackdropExpandEnabled = focusedPosterBackdropExpandEnabled,
                    focusedPosterBackdropExpandDelaySeconds = focusedPosterBackdropExpandDelaySeconds,
                    focusedPosterBackdropTrailerEnabled = focusedPosterBackdropTrailerEnabled &&
                        AppFeaturePolicy.inAppTrailerPlaybackEnabled,
                    focusedPosterBackdropTrailerMuted = focusedPosterBackdropTrailerMuted,
                    focusedPosterBackdropTrailerPlaybackTarget = focusedPosterBackdropTrailerPlaybackTarget,
                    classicFocusGradientEnabled = classicFocusGradientEnabled && homeLayout == HomeLayout.CLASSIC,
                    posterCardWidthDp = posterCardWidthDp,
                    posterCardHeightDp = posterCardHeightDp,
                    posterCardCornerRadiusDp = posterCardCornerRadiusDp,
                    tabs = tabs,
                    isLoading = false
                )
            }

            // The offset for source tab indices when "All" tab is present
            val tabOffset = if (showAll) 1 else 0

            // Immediately build shimmer placeholders for FOLLOW_LAYOUT mode
            rebuildFollowLayoutState()

            folder.sources.forEachIndexed { index, source ->
                loadSourceForTab(index + tabOffset, source)
            }
        }
    }

    private fun rebuildAllTab() {
        val state = _uiState.value
        if (!hasAllTab) return
        val sourceTabs = state.tabs.drop(1) // skip the All tab
        val anyLoading = sourceTabs.any { tab ->
            tab.catalogRow?.isLoading == true || tab.isLoading
        }
        // Only include real loaded rows (exclude placeholder shimmer rows)
        val loadedRows = sourceTabs.mapNotNull { tab ->
            tab.catalogRow?.takeIf { !it.isLoading }
        }

        if (loadedRows.isEmpty()) return

        val currentAllRow = state.tabs.getOrNull(0)?.catalogRow

        if (anyLoading && currentAllRow != null && currentAllRow.items.isNotEmpty()) {
            _uiState.update { s ->
                val tabs = s.tabs.toMutableList()
                tabs[0] = tabs[0].copy(
                    isLoading = false,
                    catalogRow = currentAllRow.copy(isLoading = true)
                )
                s.copy(tabs = tabs)
            }
            return
        }

        // All pending loads completed — compute the new batch of items via round-robin
        // and APPEND them to the existing ALL tab content (stable scroll position).
        val mergedItems = roundRobinMerge(loadedRows.map { it.items })
        val existingItems = currentAllRow?.items.orEmpty()
        val existingIds = existingItems.mapTo(mutableSetOf()) { it.id }
        val newItems = mergedItems.filter { it.id !in existingIds }
        val finalItems = existingItems + newItems

        val templateRow = loadedRows.first()
        val hasMore = sourceTabs.any { tab -> tab.catalogRow?.hasMore == true && !tab.nextPageFailed }
        val mergedRow = templateRow.copy(
            catalogName = "All",
            items = finalItems,
            hasMore = hasMore,
            isLoading = false
        )

        _uiState.update { s ->
            val tabs = s.tabs.toMutableList()
            tabs[0] = tabs[0].copy(
                catalogRow = mergedRow,
                isLoading = false
            )
            s.copy(tabs = tabs)
        }
    }

    private fun rebuildFollowLayoutState() {
        val state = _uiState.value
        if (state.viewMode != FolderViewMode.FOLLOW_LAYOUT) return
        val sourceTabs = state.tabs.filter { !it.isAllTab }
        val loadedRows = sourceTabs.mapNotNull { it.catalogRow }
        val useShimmer = state.homeLayout == HomeLayout.MODERN || state.homeLayout == HomeLayout.CLASSIC

        // Build rows including placeholder shimmer rows for tabs still loading (Modern/Classic)
        val allRows = if (useShimmer) {
            sourceTabs.map { tab ->
                if (tab.catalogRow != null) {
                    tab.catalogRow
                } else if (tab.isLoading) {
                    // Generate a placeholder CatalogRow with shimmer items
                    val (phAddonId, phCatalogId, phBaseUrl) = when (val src = tab.source) {
                        is AddonCatalogCollectionSource -> Triple(src.addonId, src.catalogId, "")
                        is TmdbCollectionSource -> Triple("tmdb", buildTmdbSourceKey(src), "")
                        is TraktCollectionSource -> Triple("trakt", buildTraktSourceKey(src), "")
                        else -> Triple("placeholder", tab.label, "")
                    }
                    val apiType = tab.rawType.ifBlank { "movie" }
                    val fakeItems = (0 until 8).map { i ->
                        MetaPreview(
                            id = "__placeholder_${phCatalogId}_$i",
                            type = com.nuvio.tv.domain.model.ContentType.fromString(apiType),
                            rawType = apiType,
                            name = " ",
                            poster = PLACEHOLDER_IMAGE_URL,
                            posterShape = com.nuvio.tv.domain.model.PosterShape.POSTER,
                            background = null,
                            logo = null,
                            description = null,
                            releaseInfo = " ",
                            imdbRating = null,
                            genres = emptyList()
                        )
                    }
                    CatalogRow(
                        addonId = phAddonId,
                        addonName = "",
                        addonBaseUrl = phBaseUrl,
                        catalogId = phCatalogId,
                        catalogName = tab.label,
                        type = com.nuvio.tv.domain.model.ContentType.fromString(apiType),
                        rawType = apiType,
                        items = fakeItems,
                        isLoading = true,
                        hasMore = false
                    )
                } else {
                    null // error state or other – skip
                }
            }.filterNotNull()
        } else {
            loadedRows
        }

        if (allRows.isEmpty()) return

        val homeRows = allRows.map { HomeRow.Catalog(it) }
        // Only include real (non-placeholder) rows in grid items
        val realRows = allRows.filter { !it.isLoading }
        val gridItems = buildList<GridItem> {
            realRows.forEach { row ->
                add(GridItem.SectionDivider(
                    catalogName = row.catalogName,
                    catalogId = row.catalogId,
                    addonBaseUrl = row.addonBaseUrl,
                    addonId = row.addonId,
                    type = row.apiType
                ))
                row.items.forEach { item ->
                    add(GridItem.Content(
                        item = item,
                        addonBaseUrl = row.addonBaseUrl,
                        catalogId = row.catalogId,
                        catalogName = row.catalogName
                    ))
                }
                if (row.hasMore && !row.isLoading) {
                    add(GridItem.SeeAll(
                        catalogId = row.catalogId,
                        addonId = row.addonId,
                        addonBaseUrl = row.addonBaseUrl,
                        type = row.apiType
                    ))
                }
            }
        }

        val anyLoading = sourceTabs.any { it.isLoading }

        // Build modern presentation off the main thread to avoid jank.
        val needsModernPresentation = _uiState.value.homeLayout == HomeLayout.MODERN
        if (needsModernPresentation) {
            viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) {
                val tmdbSettings = tmdbSettingsDataStore.settings.first()
                val currentHomeLayout = _uiState.value.homeLayout
                val tmdbEnabledForModern = tmdbSettings.enabled &&
                    (currentHomeLayout != HomeLayout.MODERN || tmdbSettings.modernHomeEnabled)
                val externalMetaEnabled = layoutPreferenceDataStore.preferExternalMetaAddonDetail.first()
                val computedHeroEnrichmentEnabled = tmdbEnabledForModern || externalMetaEnabled
                val modernPresentation = buildModernHomePresentation(
                    input = ModernHomePresentationInput(
                        homeRows = homeRows,
                        catalogRows = allRows,
                        continueWatchingItems = emptyList(),
                        upcomingItems = emptyList(),
                        useLandscapePosters = state.modernLandscapePostersEnabled,
                        showCatalogTypeSuffix = state.catalogTypeSuffixEnabled,
                        showFullReleaseDate = state.showFullReleaseDate,
                        showImdbRatings = state.homeImdbRatingsVisibility.showRatings,
                        localeTag = com.nuvio.tv.LocaleCache.localeTag
                    ),
                    cache = modernCarouselRowBuildCache,
                    context = appContext
                )
                _uiState.update { s ->
                    val homeState = HomeUiState(
                        catalogRows = allRows,
                        homeRows = homeRows,
                        gridItems = gridItems,
                        heroItems = emptyList(),
                        heroSectionEnabled = false,
                        isLoading = anyLoading,
                        homeLayout = s.homeLayout,
                        homeImdbRatingsVisibility = s.homeImdbRatingsVisibility,
                        posterLabelsEnabled = if (s.homeLayout == HomeLayout.MODERN) s.modernPosterLabelsEnabled else s.posterLabelsEnabled,
                        modernLandscapePostersEnabled = s.modernLandscapePostersEnabled,
                        modernHeroFullScreenBackdropEnabled = s.modernHeroFullScreenBackdropEnabled,
                        modernHeroCinematicBackgroundEnabled = s.modernHeroCinematicBackgroundEnabled,
                        alwaysShowLandscapeClearlogo = s.alwaysShowLandscapeClearlogo,
                        heroDescriptionAutoScrollEnabled = s.heroDescriptionAutoScrollEnabled,
                        catalogAddonNameEnabled = s.catalogAddonNameEnabled,
                        catalogTypeSuffixEnabled = s.catalogTypeSuffixEnabled,
                        focusedPosterBackdropExpandEnabled = s.focusedPosterBackdropExpandEnabled,
                        focusedPosterBackdropExpandDelaySeconds = s.focusedPosterBackdropExpandDelaySeconds,
                        focusedPosterBackdropTrailerEnabled = s.focusedPosterBackdropTrailerEnabled,
                        focusedPosterBackdropTrailerMuted = s.focusedPosterBackdropTrailerMuted,
                        focusedPosterBackdropTrailerPlaybackTarget = s.focusedPosterBackdropTrailerPlaybackTarget,
                        posterCardWidthDp = s.posterCardWidthDp,
                        posterCardHeightDp = s.posterCardHeightDp,
                        posterCardCornerRadiusDp = s.posterCardCornerRadiusDp,
                        hideUnreleasedContent = s.hideUnreleasedContent,
                        showFullReleaseDate = s.showFullReleaseDate,
                        movieWatchedStatus = s.movieWatchedStatus,
                        heroEnrichmentEnabled = computedHeroEnrichmentEnabled,
                        classicFocusGradientEnabled = s.classicFocusGradientEnabled,
                        mdbListShowOnHero = currentMdbListSettings?.showOnHero ?: false,
                        mdbListRatingOrder = currentMdbListSettings?.enabledRatingOrder() ?: com.nuvio.tv.domain.model.MDBListSettings.DEFAULT_RATING_ORDER
                    )
                    s.copy(followLayoutHomeState = homeState.copy(modernHomePresentation = modernPresentation))
                }
                scheduleMdbBatchPrefetch()
            }
        } else {
            _uiState.update { s ->
                val homeState = HomeUiState(
                    catalogRows = allRows,
                    homeRows = homeRows,
                    gridItems = gridItems,
                    heroItems = emptyList(),
                    heroSectionEnabled = false,
                    isLoading = anyLoading,
                    homeLayout = s.homeLayout,
                    homeImdbRatingsVisibility = s.homeImdbRatingsVisibility,
                    posterLabelsEnabled = s.posterLabelsEnabled,
                    modernLandscapePostersEnabled = s.modernLandscapePostersEnabled,
                    modernHeroFullScreenBackdropEnabled = s.modernHeroFullScreenBackdropEnabled,
                    modernHeroCinematicBackgroundEnabled = s.modernHeroCinematicBackgroundEnabled,
                    alwaysShowLandscapeClearlogo = s.alwaysShowLandscapeClearlogo,
                    heroDescriptionAutoScrollEnabled = s.heroDescriptionAutoScrollEnabled,
                    catalogAddonNameEnabled = s.catalogAddonNameEnabled,
                    catalogTypeSuffixEnabled = s.catalogTypeSuffixEnabled,
                    focusedPosterBackdropExpandEnabled = s.focusedPosterBackdropExpandEnabled,
                    focusedPosterBackdropExpandDelaySeconds = s.focusedPosterBackdropExpandDelaySeconds,
                    focusedPosterBackdropTrailerEnabled = s.focusedPosterBackdropTrailerEnabled,
                    focusedPosterBackdropTrailerMuted = s.focusedPosterBackdropTrailerMuted,
                    focusedPosterBackdropTrailerPlaybackTarget = s.focusedPosterBackdropTrailerPlaybackTarget,
                    posterCardWidthDp = s.posterCardWidthDp,
                    posterCardHeightDp = s.posterCardHeightDp,
                    posterCardCornerRadiusDp = s.posterCardCornerRadiusDp,
                    hideUnreleasedContent = s.hideUnreleasedContent,
                    showFullReleaseDate = s.showFullReleaseDate,
                    movieWatchedStatus = s.movieWatchedStatus,
                    heroEnrichmentEnabled = false,
                    classicFocusGradientEnabled = s.classicFocusGradientEnabled,
                    mdbListShowOnHero = currentMdbListSettings?.showOnHero ?: false,
                    mdbListRatingOrder = currentMdbListSettings?.enabledRatingOrder() ?: com.nuvio.tv.domain.model.MDBListSettings.DEFAULT_RATING_ORDER
                )
                s.copy(followLayoutHomeState = homeState)
            }
            scheduleMdbBatchPrefetch()
        }
    }

    fun onFocusedRowChanged(rowKey: String?) {
        if (rowKey == null) return
        mdbLastFocusedRowKey = rowKey
        val state = _uiState.value
        if (state.viewMode != FolderViewMode.FOLLOW_LAYOUT || state.homeLayout != HomeLayout.MODERN) return
        val settings = currentMdbListSettings
        if (settings == null || !mdbListRepository.isAvailable(settings) || !settings.showOnHero) return

        val isFirst = !mdbBatchHasFired
        mdbBatchJob?.cancel()
        mdbBatchJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            if (!isFirst) kotlinx.coroutines.delay(250)
            mdbBatchHasFired = true
            val homeState = _uiState.value.followLayoutHomeState ?: return@launch
            val allRows = homeState.modernHomePresentation.rows.list
            val focusedIdx = allRows.indexOfFirst { it.key == rowKey }
            if (focusedIdx < 0) return@launch

            val targetRowKeys = mutableListOf(rowKey)
            if (focusedIdx + 1 < allRows.size) {
                targetRowKeys.add(allRows[focusedIdx + 1].key)
            }

            val itemsToFetch = mutableListOf<MetaPreview>()
            for (rk in targetRowKeys) {
                val carouselRow = allRows.firstOrNull { it.key == rk } ?: continue
                for (carouselItem in carouselRow.items.list) {
                    val meta = carouselItem.metaPreview ?: continue
                    if (meta.mdbListRatings != null) continue
                    if (meta.id in mdbBatchNegativeIds) continue
                    if (meta.id.startsWith("__placeholder")) continue
                    itemsToFetch.add(meta)
                }
            }

            if (itemsToFetch.isEmpty()) return@launch
            val ratingOrder = settings.enabledRatingOrder()
            kotlinx.coroutines.coroutineScope {
                itemsToFetch.map { item ->
                    async(kotlinx.coroutines.Dispatchers.IO) {
                        try {
                            val meta = com.nuvio.tv.domain.model.Meta(
                                id = item.id, type = item.type, name = item.name,
                                poster = item.poster, posterShape = item.posterShape,
                                background = item.background, logo = item.logo,
                                description = item.description, releaseInfo = item.releaseInfo,
                                imdbRating = item.imdbRating, genres = item.genres,
                                runtime = item.runtime, director = item.director,
                                cast = emptyList(), videos = emptyList(),
                                country = item.country, awards = null,
                                language = item.language, links = item.links
                            )
                            val result = mdbListRepository.getRatingsForMeta(
                                meta = meta, fallbackItemId = item.id, fallbackItemType = item.apiType
                            )
                            if (result != null) {
                                updateItemInTabs(item.id) { current ->
                                    current.copy(
                                        mdbListRatings = result.ratings,
                                        mdbListRatingOrder = ratingOrder,
                                        imdbRating = result.ratings.imdb?.toFloat() ?: current.imdbRating
                                    )
                                }
                                val existing = _enrichedPreviews.value[item.id]
                                if (existing != null) {
                                    val enriched = _uiState.value.tabs
                                        .firstNotNullOfOrNull { tab -> tab.catalogRow?.items?.firstOrNull { it.id == item.id } }
                                    if (enriched != null) {
                                        publishEnrichedPreview(item.id, enriched)
                                    }
                                }
                            } else {
                                mdbBatchNegativeIds.add(item.id)
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (_: Exception) { }
                    }
                }.awaitAll()
            }
            rebuildFollowLayoutState()
        }
    }

    private fun scheduleMdbBatchPrefetch() {
        val state = _uiState.value
        if (state.viewMode != FolderViewMode.FOLLOW_LAYOUT || state.homeLayout != HomeLayout.MODERN) return
        val homeState = state.followLayoutHomeState ?: return
        val rowKey = mdbLastFocusedRowKey
            ?: homeState.modernHomePresentation.rows.list.firstOrNull()?.key
            ?: return
        onFocusedRowChanged(rowKey)
    }

    private fun roundRobinMerge(lists: List<List<MetaPreview>>): List<MetaPreview> {
        val result = mutableListOf<MetaPreview>()
        val seen = mutableSetOf<String>()
        val maxSize = lists.maxOfOrNull { it.size } ?: 0
        for (i in 0 until maxSize) {
            for (list in lists) {
                val item = list.getOrNull(i) ?: continue
                if (seen.add(item.id)) {
                    result.add(item)
                }
            }
        }
        return result
    }

    private fun loadSourceForTab(tabIndex: Int, source: CollectionSource) {
        when (source) {
            is AddonCatalogCollectionSource -> loadAddonCatalogForTab(tabIndex, source)
            is TmdbCollectionSource -> loadTmdbSourceForTab(tabIndex, source, page = 1, append = false)
            is TraktCollectionSource -> loadTraktSourceForTab(tabIndex, source, page = 1, append = false)
        }
    }

    private fun loadAddonCatalogForTab(tabIndex: Int, source: AddonCatalogCollectionSource) {
        viewModelScope.launch {
            val addons = addonRepository.getInstalledAddons().first().enabledAddons()
            val addon = addons.find { it.id == source.addonId }

            if (addon == null) {
                _uiState.update { state ->
                    val tabs = state.tabs.toMutableList()
                    if (tabIndex < tabs.size) {
                        tabs[tabIndex] = tabs[tabIndex].copy(
                            isLoading = false,
                            error = appContext.getString(R.string.addon_error_not_found)
                        )
                    }
                    state.copy(tabs = tabs)
                }
                return@launch
            }

            var catalog = addon.catalogs.findCollectionCatalog(source.type, source.catalogId)
                ?: addon.catalogs.findCollectionCatalog(source.type, source.catalogId.substringBefore(","))
            // If the catalog wasn't found in the declared addon, search all installed addons.
            var effectiveAddon: com.nuvio.tv.domain.model.Addon = addon
            if (catalog == null) {
                for (a in addons) {
                    val match = a.catalogs.findCollectionCatalog(source.type, source.catalogId)
                    if (match != null) {
                        effectiveAddon = a
                        catalog = match
                        break
                    }
                }
            }
            val tab = _uiState.value.tabs.getOrNull(tabIndex)
            val catalogName = catalog?.name
                ?: tab?.label?.takeIf { it.isNotBlank() }
                ?: source.catalogId

            val supportsSkip = catalog?.supportsExtra("skip") ?: false
            val skipStep = catalog?.skipStep() ?: 100
            val extraArgs = buildCatalogExtraArgs(source)

            catalogRepository.getCatalog(
                addonBaseUrl = effectiveAddon.baseUrl,
                addonId = effectiveAddon.id,
                addonName = effectiveAddon.displayName,
                catalogId = source.catalogId,
                catalogName = catalogName,
                type = catalog?.apiType ?: source.type,
                skip = 0,
                skipStep = skipStep,
                extraArgs = extraArgs,
                supportsSkip = supportsSkip,
                posterScreen = com.nuvio.tv.core.poster.CustomPosterScreen.COLLECTIONS
            ).collect { result ->
                when (result) {
                    is NetworkResult.Success -> {
                        _uiState.update { state ->
                            val tabs = state.tabs.toMutableList()
                            if (tabIndex < tabs.size) {
                                tabs[tabIndex] = tabs[tabIndex].copy(
                                    catalogRow = result.data.filteredForRelease(state.hideUnreleasedContent),
                                    isLoading = false
                                )
                            }
                            state.copy(tabs = tabs)
                        }
                        rebuildAllTab()
                        rebuildFollowLayoutState()
                    }
                    is NetworkResult.Error -> {
                        _uiState.update { state ->
                            val tabs = state.tabs.toMutableList()
                            if (tabIndex < tabs.size) {
                                tabs[tabIndex] = tabs[tabIndex].copy(isLoading = false, error = result.message)
                            }
                            state.copy(tabs = tabs)
                        }
                        rebuildAllTab()
                        rebuildFollowLayoutState()
                    }
                    NetworkResult.Loading -> {}
                }
            }
        }
    }

    fun loadMoreItems(tabIndex: Int, retryFailed: Boolean = false) {
        val state = _uiState.value
        val tab = state.tabs.getOrNull(tabIndex) ?: return

        // All tab: load more from all source tabs that still have more
        if (tab.isAllTab && hasAllTab) {
            val tabOffset = 1
            state.tabs.drop(tabOffset).forEachIndexed { index, sourceTab ->
                val sourceRow = sourceTab.catalogRow ?: return@forEachIndexed
                if (sourceRow.hasMore && !sourceRow.isLoading) {
                    loadMoreItems(index + tabOffset, retryFailed)
                }
            }
            return
        }

        val row = tab.catalogRow ?: return
        if (!row.hasMore || row.isLoading || (tab.nextPageFailed && !retryFailed)) return

        if (tab.source is TmdbCollectionSource) {
            loadTmdbSourceForTab(tabIndex, tab.source, page = row.currentPage + 1, append = true)
            return
        }

        if (tab.source is TraktCollectionSource) {
            loadTraktSourceForTab(tabIndex, tab.source, page = row.currentPage + 1, append = true)
            return
        }

        // Mark the tab's catalogRow as loading
        _uiState.update { s ->
            val tabs = s.tabs.toMutableList()
            if (tabIndex < tabs.size) {
                tabs[tabIndex] = tabs[tabIndex].copy(
                    catalogRow = row.copy(isLoading = true),
                    nextPageFailed = false
                )
            }
            s.copy(tabs = tabs)
        }
        rebuildAllTab()
        rebuildFollowLayoutState()

        viewModelScope.launch {
            val nextSkip = row.nextCatalogSkip()

            catalogRepository.getCatalog(
                addonBaseUrl = row.addonBaseUrl,
                addonId = row.addonId,
                addonName = row.addonName,
                catalogId = row.catalogId,
                catalogName = row.catalogName,
                type = row.apiType,
                skip = nextSkip,
                skipStep = row.skipStep,
                extraArgs = row.extraArgs,
                supportsSkip = row.supportsSkip,
                posterScreen = com.nuvio.tv.core.poster.CustomPosterScreen.COLLECTIONS
            ).collect { result ->
                when (result) {
                    is NetworkResult.Success -> {
                        _uiState.update { s ->
                            val currentTab = s.tabs.getOrNull(tabIndex)
                            val currentRow = currentTab?.catalogRow ?: return@update s
                            val incomingFiltered = if (s.hideUnreleasedContent) {
                                val today = java.time.LocalDate.now()
                                result.data.items.filterNot { it.isUnreleased(today) }
                            } else {
                                result.data.items
                            }
                            val mergedRow = currentRow.mergeCatalogPage(result.data, incomingFiltered)

                            val tabs = s.tabs.toMutableList()
                            tabs[tabIndex] = tabs[tabIndex].copy(
                                catalogRow = mergedRow.copy(isLoading = false)
                            )
                            s.copy(tabs = tabs)
                        }
                        rebuildAllTab()
                        rebuildFollowLayoutState()
                    }
                    is NetworkResult.Error -> {
                        _uiState.update { s ->
                            val currentRow = s.tabs.getOrNull(tabIndex)?.catalogRow ?: return@update s
                            val tabs = s.tabs.toMutableList()
                            tabs[tabIndex] = tabs[tabIndex].copy(
                                catalogRow = currentRow.copy(isLoading = false),
                                nextPageFailed = true
                            )
                            s.copy(tabs = tabs)
                        }
                        rebuildAllTab()
                        rebuildFollowLayoutState()
                    }
                    NetworkResult.Loading -> {}
                }
            }
        }
    }

    fun loadMoreForCatalog(catalogId: String, addonId: String, type: String) {
        val state = _uiState.value
        val tabIndex = state.tabs.indexOfFirst { tab ->
            val row = tab.catalogRow ?: return@indexOfFirst false
            row.catalogId == catalogId && row.addonId == addonId && row.apiType == type
        }
        if (tabIndex >= 0) loadMoreItems(tabIndex, retryFailed = true)
    }

    fun selectTab(index: Int) {
        _uiState.update { it.copy(selectedTabIndex = index) }
    }

    fun saveTabFocusState(
        tabIndex: Int,
        verticalScrollIndex: Int,
        verticalScrollOffset: Int,
        focusedItemKey: String?
    ) {
        val nextState = FolderDetailGridFocusState(
            verticalScrollIndex = verticalScrollIndex,
            verticalScrollOffset = verticalScrollOffset,
            focusedItemKey = focusedItemKey,
            hasSavedFocus = true
        )
        _tabFocusStates.update { states ->
            if (states[tabIndex] == nextState) states else states + (tabIndex to nextState)
        }
    }

    fun saveRowsFocusState(
        verticalScrollIndex: Int,
        verticalScrollOffset: Int,
        focusedRowKey: String?,
        focusedItemKeyByRow: Map<String, String>,
        catalogRowScrollStates: Map<String, Int>,
        catalogRowScrollAnchors: Map<String, String>,
        focusedRowIndex: Int = 0,
        focusedItemIndex: Int = 0
    ) {
        val nextState = com.nuvio.tv.ui.screens.home.HomeScreenFocusState(
            verticalScrollIndex = verticalScrollIndex,
            verticalScrollOffset = verticalScrollOffset,
            focusedRowKey = focusedRowKey,
            focusedItemKeyByRow = focusedItemKeyByRow,
            catalogRowScrollStates = catalogRowScrollStates,
            catalogRowScrollAnchors = catalogRowScrollAnchors,
            focusedRowIndex = focusedRowIndex,
            focusedItemIndex = focusedItemIndex,
            hasSavedFocus = true
        )
        if (_rowsFocusState.value != nextState) {
            _rowsFocusState.value = nextState
        }
    }

    fun saveFollowLayoutFocusState(
        verticalScrollIndex: Int,
        verticalScrollOffset: Int,
        focusedRowKey: String?,
        focusedItemKeyByRow: Map<String, String>,
        catalogRowScrollStates: Map<String, Int>,
        catalogRowScrollAnchors: Map<String, String>,
        focusedRowIndex: Int = 0,
        focusedItemIndex: Int = 0
    ) {
        val nextState = com.nuvio.tv.ui.screens.home.HomeScreenFocusState(
            verticalScrollIndex = verticalScrollIndex,
            verticalScrollOffset = verticalScrollOffset,
            focusedRowKey = focusedRowKey,
            focusedItemKeyByRow = focusedItemKeyByRow,
            catalogRowScrollStates = catalogRowScrollStates,
            catalogRowScrollAnchors = catalogRowScrollAnchors,
            focusedRowIndex = focusedRowIndex,
            focusedItemIndex = focusedItemIndex,
            hasSavedFocus = true
        )
        if (_followLayoutFocusState.value != nextState) {
            _followLayoutFocusState.value = nextState
        }
    }

    fun saveFollowLayoutGridFocusState(
        verticalScrollIndex: Int,
        verticalScrollOffset: Int,
        focusedItemKey: String?
    ) {
        val nextState = com.nuvio.tv.ui.screens.home.HomeScreenFocusState(
            verticalScrollIndex = verticalScrollIndex,
            verticalScrollOffset = verticalScrollOffset,
            focusedItemKey = focusedItemKey,
            hasSavedFocus = true
        )
        if (_followLayoutFocusState.value != nextState) {
            _followLayoutFocusState.value = nextState
        }
    }

    private fun loadTmdbSourceForTab(tabIndex: Int, source: TmdbCollectionSource, page: Int, append: Boolean) {
        if (append) {
            _uiState.update { s ->
                val tabs = s.tabs.toMutableList()
                val row = tabs.getOrNull(tabIndex)?.catalogRow
                if (row != null) tabs[tabIndex] = tabs[tabIndex].copy(catalogRow = row.copy(isLoading = true), nextPageFailed = false)
                s.copy(tabs = tabs)
            }
            rebuildAllTab()
            rebuildFollowLayoutState()
        }
        viewModelScope.launch {
            tmdbCollectionSourceResolver.resolve(source, page).collect { result ->
                when (result) {
                    is NetworkResult.Success -> {
                        val posterPattern = layoutPreferenceDataStore.customPosterUrlPattern.first()
                        val enabledScreens = layoutPreferenceDataStore.customPosterEnabledScreens.first()
                        _uiState.update { s ->
                            val tabs = s.tabs.toMutableList()
                            val currentRow = tabs.getOrNull(tabIndex)?.catalogRow
                            val filteredData = result.data.filteredForRelease(
                                hideUnreleased = s.hideUnreleasedContent,
                                treatMissingDateAsUnreleased = true
                            )
                            val row = if (append && currentRow != null) {
                                val existingIds = currentRow.items.map { "${it.apiType}:${it.id}" }.toHashSet()
                                val newItems = filteredData.items.filter { "${it.apiType}:${it.id}" !in existingIds }
                                filteredData.copy(
                                    items = currentRow.items + newItems,
                                    hasMore = filteredData.hasMore && newItems.isNotEmpty(),
                                    isLoading = false
                                )
                            } else {
                                filteredData
                            }
                            if (tabIndex < tabs.size) tabs[tabIndex] = tabs[tabIndex].copy(catalogRow = row.copy(items = row.items.withCustomPosterUrls(com.nuvio.tv.core.poster.patternForScreen(posterPattern, com.nuvio.tv.core.poster.CustomPosterScreen.COLLECTIONS, enabledScreens))), isLoading = false)
                            s.copy(tabs = tabs)
                        }
                        rebuildAllTab()
                        rebuildFollowLayoutState()
                    }
                    is NetworkResult.Error -> {
                        _uiState.update { s ->
                            val tabs = s.tabs.toMutableList()
                            val current = tabs.getOrNull(tabIndex)
                            if (current != null) {
                                tabs[tabIndex] = current.copy(
                                    isLoading = false,
                                    error = result.message.takeUnless { append },
                                    catalogRow = current.catalogRow?.copy(isLoading = false),
                                    nextPageFailed = append
                                )
                            }
                            s.copy(tabs = tabs)
                        }
                        rebuildAllTab()
                        rebuildFollowLayoutState()
                    }
                    NetworkResult.Loading -> {}
                }
            }
        }
    }

    private fun loadTraktSourceForTab(tabIndex: Int, source: TraktCollectionSource, page: Int, append: Boolean) {
        if (append) {
            _uiState.update { s ->
                val tabs = s.tabs.toMutableList()
                val row = tabs.getOrNull(tabIndex)?.catalogRow
                if (row != null) tabs[tabIndex] = tabs[tabIndex].copy(catalogRow = row.copy(isLoading = true), nextPageFailed = false)
                s.copy(tabs = tabs)
            }
            rebuildAllTab()
            rebuildFollowLayoutState()
        }
        viewModelScope.launch {
            traktPublicListSourceResolver.resolve(source, page).collect { result ->
                when (result) {
                    is NetworkResult.Success -> {
                        val posterPattern = layoutPreferenceDataStore.customPosterUrlPattern.first()
                        val enabledScreens = layoutPreferenceDataStore.customPosterEnabledScreens.first()
                        _uiState.update { s ->
                            val tabs = s.tabs.toMutableList()
                            val currentRow = tabs.getOrNull(tabIndex)?.catalogRow
                            val filteredData = result.data.filteredForRelease(
                                hideUnreleased = s.hideUnreleasedContent,
                                treatMissingDateAsUnreleased = true
                            )
                            val row = if (append && currentRow != null) {
                                val existingIds = currentRow.items.map { "${it.apiType}:${it.id}" }.toHashSet()
                                val newItems = filteredData.items.filter { "${it.apiType}:${it.id}" !in existingIds }
                                filteredData.copy(
                                    items = currentRow.items + newItems,
                                    hasMore = filteredData.hasMore && newItems.isNotEmpty(),
                                    isLoading = false
                                )
                            } else {
                                filteredData
                            }
                            if (tabIndex < tabs.size) tabs[tabIndex] = tabs[tabIndex].copy(catalogRow = row.copy(items = row.items.withCustomPosterUrls(com.nuvio.tv.core.poster.patternForScreen(posterPattern, com.nuvio.tv.core.poster.CustomPosterScreen.COLLECTIONS, enabledScreens))), isLoading = false)
                            s.copy(tabs = tabs)
                        }
                        rebuildAllTab()
                        rebuildFollowLayoutState()
                    }
                    is NetworkResult.Error -> {
                        _uiState.update { s ->
                            val tabs = s.tabs.toMutableList()
                            val current = tabs.getOrNull(tabIndex)
                            if (current != null) {
                                tabs[tabIndex] = current.copy(
                                    isLoading = false,
                                    error = result.message.takeUnless { append },
                                    catalogRow = current.catalogRow?.copy(isLoading = false),
                                    nextPageFailed = append
                                )
                            }
                            s.copy(tabs = tabs)
                        }
                        rebuildAllTab()
                        rebuildFollowLayoutState()
                    }
                    NetworkResult.Loading -> {}
                }
            }
        }
    }

    private fun buildAddonTabLabels(source: AddonCatalogCollectionSource, catalogName: String?): Pair<String, String> {
        val typeLabel = when (source.type.lowercase()) {
            "movie" -> appContext.getString(R.string.type_movies)
            "series" -> appContext.getString(R.string.type_series_plural)
            else -> source.type.replaceFirstChar { it.uppercase() }
        }
        val baseName = if (!catalogName.isNullOrBlank()) {
            catalogName.replaceFirstChar { it.uppercase() }
        } else {
            typeLabel
        }
        val effectiveGenre = source.genre?.takeIf { it.isNotBlank() && !it.equals("None", ignoreCase = true) }
        val name = effectiveGenre?.let { "$baseName · $it" } ?: baseName
        return name to typeLabel
    }

    private fun buildTmdbTypeLabel(source: TmdbCollectionSource): String {
        return when (source.sourceType.name) {
            "LIST" -> appContext.getString(R.string.collections_editor_tmdb_default_list)
            "COLLECTION" -> appContext.getString(R.string.collections_editor_tmdb_movie_collection)
            "COMPANY" -> appContext.getString(R.string.collections_editor_tmdb_mode_production)
            "NETWORK" -> appContext.getString(R.string.collections_editor_tmdb_mode_network)
            "PERSON" -> appContext.getString(R.string.collections_editor_tmdb_person_credits)
            "DIRECTOR" -> appContext.getString(R.string.collections_editor_tmdb_director_credits)
            else -> appContext.getString(R.string.collections_editor_tmdb_default_discover)
        }
    }

    private fun buildTraktTypeLabel(source: TraktCollectionSource): String {
        return when (source.mediaType) {
            com.nuvio.tv.domain.model.TmdbCollectionMediaType.MOVIE -> appContext.getString(R.string.collections_editor_trakt_movie_list)
            com.nuvio.tv.domain.model.TmdbCollectionMediaType.TV -> appContext.getString(R.string.collections_editor_trakt_series_list)
        }
    }

    private fun buildTmdbSourceKey(source: TmdbCollectionSource): String {
        return buildString {
            append("tmdb_")
            append(source.sourceType.name.lowercase(java.util.Locale.US))
            source.tmdbId?.let {
                append("_")
                append(it)
            }
            append("_")
            append(source.mediaType.value)
            append("_")
            append(source.sortBy.replace('.', '_'))
            if (source.sourceType == com.nuvio.tv.domain.model.TmdbCollectionSourceType.DISCOVER) {
                append("_")
                append(source.filters.hashCode().toUInt().toString(16))
            }
        }
    }

    private fun buildTraktSourceKey(source: TraktCollectionSource): String {
        return listOf(
            "trakt",
            "list",
            source.traktListId.toString(),
            source.mediaType.value,
            source.sortBy.lowercase(java.util.Locale.US),
            source.sortHow.lowercase(java.util.Locale.US)
        ).joinToString("_")
    }

    private fun String.toCollectionRawType(): String {
        return if (lowercase() == "tv") "series" else this
    }

    private fun buildCatalogExtraArgs(source: AddonCatalogCollectionSource): Map<String, String> {
        val genre = source.genre?.takeIf { it.isNotBlank() && !it.equals("None", ignoreCase = true) } ?: return emptyMap()
        return mapOf("genre" to genre)
    }

    fun onItemFocused(item: MetaPreview) {
        // Clear enriching for previous item immediately.
        if (_enrichingItemId.value != null && _enrichingItemId.value != item.id) {
            _enrichingItemId.value = null
        }
        if (item.id in enrichedItemIds) {
            // Ensure enrichedPreviews has this item for hero display.
            if (item.id !in _enrichedPreviews.value) {
                val enrichedItem = _uiState.value.tabs
                    .firstNotNullOfOrNull { tab -> tab.catalogRow?.items?.firstOrNull { it.id == item.id } }
                if (enrichedItem != null) {
                    publishEnrichedPreview(item.id, enrichedItem)
                }
            }
            return
        }


        enrichFocusJob?.cancel()
        enrichFocusJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            kotlinx.coroutines.delay(350)

            // Background-prefetch meta from addons so detail screen opens instantly.
            if (backgroundMetaPrefetchedIds.add(item.id)) {
                viewModelScope.launch {
                    metaRepository.getMetaFromAllAddons(
                        type = item.apiType,
                        id = item.id
                    ).first { it !is com.nuvio.tv.core.network.NetworkResult.Loading }
                }
            }

            val tmdbSettings = tmdbSettingsDataStore.settings.first()
            val homeLayout = _uiState.value.homeLayout
            val tmdbEnabled = tmdbSettings.enabled &&
                (homeLayout != HomeLayout.MODERN || tmdbSettings.modernHomeEnabled)
            val externalMetaEnabled = layoutPreferenceDataStore.preferExternalMetaAddonDetail.first()

            // Only signal enriching if at least one source is active and we're
            // in modern follow-layout mode — prevents hero from hiding indefinitely
            // when no enrichment source can provide data.
            val viewMode = _uiState.value.viewMode
            val willEnrich = tmdbEnabled || externalMetaEnabled
            if (willEnrich && viewMode == FolderViewMode.FOLLOW_LAYOUT && homeLayout == HomeLayout.MODERN) {
                _enrichingItemId.value = item.id
            }

            if (!tmdbEnabled && !externalMetaEnabled) {
                // No enrichment source is active — mark as failed so the hero
                // shows addon data immediately instead of waiting indefinitely.
                _failedEnrichmentIds.value = _failedEnrichmentIds.value + item.id
                if (_enrichingItemId.value == item.id) _enrichingItemId.value = null
                return@launch
            }

            var enrichment: com.nuvio.tv.core.tmdb.TmdbEnrichment? = null
            if (tmdbEnabled) {
                val tmdbId = runCatching { tmdbService.ensureTmdbId(item.id, item.apiType) }.getOrNull()
                if (tmdbId != null) {
                    enrichment = runCatching {
                        tmdbMetadataService.fetchEnrichment(
                            tmdbId = tmdbId,
                            contentType = item.type,
                            language = tmdbSettings.language
                        )
                    }.getOrNull()
                }
            }

            if (enrichment == null && !externalMetaEnabled) {
                // Mark as failed so the UI can show addon data immediately.
                if (item.id !in _enrichedPreviews.value) {
                    _failedEnrichmentIds.value = _failedEnrichmentIds.value + item.id
                }
                if (_enrichingItemId.value == item.id) _enrichingItemId.value = null
                return@launch
            }
            enrichedItemIds.add(item.id)

            // Apply TMDB enrichment if available.
            if (enrichment != null) {
                val finalEnrichment = enrichment

                updateItemInTabs(item.id) { merged ->
                    var result = merged
                if (finalEnrichment != null) {
                    if (tmdbSettings.useBasicInfo) {
                        val isModern = _uiState.value.homeLayout == HomeLayout.MODERN
                        result = result.copy(
                            name = if (isModern) finalEnrichment.localizedTitle ?: result.name else result.name,
                            description = finalEnrichment.description ?: result.description,
                            genres = if (finalEnrichment.genres.isNotEmpty()) finalEnrichment.genres else result.genres
                        )
                    }
                    if (tmdbSettings.useArtwork) {
                        result = result.copy(
                            background = finalEnrichment.backdrop ?: result.background,
                            logo = finalEnrichment.logo ?: result.logo
                        )
                    }
                    if (tmdbSettings.useDetails) {
                        result = result.copy(
                            runtime = finalEnrichment.runtimeMinutes?.toString() ?: result.runtime,
                            ageRating = finalEnrichment.ageRating ?: result.ageRating,
                            status = finalEnrichment.status ?: result.status
                        )
                    }
                    // Propagate TMDB-fetched localized trailer YT ids onto the item
                    // so the trailer pipeline can use them as a fallback when the
                    // direct TMDB videos lookup misses the user locale (e.g. Trakt
                    // list items that didn't carry trailers from their addon).
                    val enrichedYtIds = finalEnrichment.trailers.mapNotNull { it.ytId }.distinct()
                    if (enrichedYtIds.isNotEmpty() && result.trailerYtIds.isEmpty()) {
                        result = result.copy(trailerYtIds = enrichedYtIds)
                    }
                }
                result
            }
            }

            // If the trailer pipeline already ran for this item without a hit and
            // enrichment just brought localized YT ids, retry now using them as
            // fallback. Mirrors the behaviour in HomeViewModelPresentationPipeline.
            if (enrichment != null) {
                val ytFallback = enrichment.trailers.mapNotNull { it.ytId }.firstOrNull()
                if (ytFallback != null && !_trailerPreviewUrls.value.containsKey(item.id)) {
                    trailerPreviewNegativeCache.remove(item.id)
                    trailerPreviewLoadingIds.remove(item.id)
                    if (activeTrailerPreviewItemId == item.id) trailerPreviewRequestVersion++
                    val refreshedItem = _uiState.value.tabs
                        .firstNotNullOfOrNull { tab ->
                            tab.catalogRow?.items?.firstOrNull { it.id == item.id }
                        }
                    if (refreshedItem != null) {
                        requestTrailerPreview(
                            itemId = refreshedItem.id,
                            title = refreshedItem.name,
                            releaseInfo = refreshedItem.releaseInfo,
                            apiType = refreshedItem.apiType,
                            fallbackYtId = ytFallback
                        )
                    }
                }
            }

            // External meta addon fallback:
            // 1. When TMDB didn't enrich at all, OR
            // 2. When TMDB enriched but useArtwork is off and the item still lacks a logo.
            val artworkStillMissing = enrichment != null && !tmdbSettings.useArtwork &&
                item.logo.isNullOrBlank()
            val needsExternalAddon = enrichment == null || artworkStillMissing
            if (needsExternalAddon && externalMetaEnabled) {
                val metaResult = metaRepository.getMetaFromAllAddons(item.apiType, item.id, item.sourceAddonBaseUrl)
                    .first { it is NetworkResult.Success || it is NetworkResult.Error }
                when {
                    metaResult is NetworkResult.Success -> {
                        val meta = metaResult.data
                        if (artworkStillMissing) {
                            // Only apply artwork — TMDB already provided the rest.
                            updateItemInTabs(item.id) { merged ->
                                merged.copy(
                                    background = meta.background?.takeIf { it.isNotBlank() } ?: merged.background,
                                    logo = meta.logo?.takeIf { it.isNotBlank() } ?: merged.logo
                                )
                            }
                        } else {
                            updateItemInTabs(item.id) { merged ->
                                merged.copy(
                                    name = meta.name.takeIf { it.isNotBlank() } ?: merged.name,
                                    description = meta.description?.takeIf { it.isNotBlank() } ?: merged.description,
                                    background = meta.background?.takeIf { it.isNotBlank() } ?: merged.background,
                                    logo = meta.logo?.takeIf { it.isNotBlank() } ?: merged.logo,
                                    genres = meta.genres.takeIf { it.isNotEmpty() } ?: merged.genres,
                                    imdbRating = meta.imdbRating ?: merged.imdbRating,
                                    releaseInfo = meta.releaseInfo?.takeIf { it.isNotBlank() } ?: merged.releaseInfo,
                                    trailerYtIds = meta.trailerYtIds.takeIf { it.isNotEmpty() } ?: merged.trailerYtIds,
                                    trailerUrls = meta.trailerUrls.takeIf { it.isNotEmpty() } ?: merged.trailerUrls
                                )
                            }
                        }
                    }
                    metaResult is NetworkResult.Error && metaResult.code == NetworkResult.SOURCE_SUFFICIENT_CODE -> {
                        // Catalog already has the best available meta — no update needed.
                    }
                    else -> {
                        // External meta also failed — mark as failed enrichment.
                        if (item.id !in _enrichedPreviews.value) {
                            _failedEnrichmentIds.value = _failedEnrichmentIds.value + item.id
                        }
                    }
                }
            }

            // External meta may bring the addon's trailers the catalog lacked. If the
            // focused item found none yet, look again now, as the home screen does.
            val itemWithTrailers = findItemById(item.id)
            if (itemWithTrailers != null &&
                (itemWithTrailers.trailerUrls.isNotEmpty() || itemWithTrailers.trailerYtIds.isNotEmpty()) &&
                item.trailerUrls.isEmpty() && item.trailerYtIds.isEmpty() &&
                !_trailerPreviewUrls.value.containsKey(item.id) &&
                activeTrailerPreviewItemId == item.id
            ) {
                trailerPreviewNegativeCache.remove(item.id)
                trailerPreviewLoadingIds.remove(item.id)
                trailerPreviewRequestVersion++
                requestTrailerPreview(
                    itemId = itemWithTrailers.id,
                    title = itemWithTrailers.name,
                    releaseInfo = itemWithTrailers.releaseInfo,
                    apiType = itemWithTrailers.apiType
                )
            }

            // Sync enriched tabs into followLayoutHomeState for FOLLOW_LAYOUT mode.
            if (_enrichingItemId.value == item.id) _enrichingItemId.value = null
            // Emit enriched preview for Modern expanded poster cards.
            val enrichedItem = _uiState.value.tabs
                .firstNotNullOfOrNull { tab ->
                    tab.catalogRow?.items?.firstOrNull { it.id == item.id }
                }
            if (enrichedItem != null) {
                publishEnrichedPreview(item.id, enrichedItem)
            }
            enrichedItemIds.add(item.id)
            rebuildFollowLayoutState()
        }
    }

    private fun findItemById(itemId: String): MetaPreview? =
        _uiState.value.tabs.firstNotNullOfOrNull { tab ->
            tab.catalogRow?.items?.firstOrNull { it.id == itemId }
        }

    fun requestTrailerPreview(
        itemId: String,
        title: String,
        releaseInfo: String?,
        apiType: String,
        fallbackYtId: String? = null,
        fallbackUrl: String? = null
    ) {
        if (!AppFeaturePolicy.inAppTrailerPlaybackEnabled) return
        // The Modern layout only passes the item id: take the addon's trailers
        // from the item itself, as the home screen does.
        val folderItem = if (fallbackYtId == null || fallbackUrl == null) findItemById(itemId) else null
        val resolvedFallbackYtId = fallbackYtId ?: folderItem?.trailerYtIds?.firstOrNull()
        val resolvedFallbackUrl = fallbackUrl ?: folderItem?.trailerUrls?.firstOrNull()
        if (activeTrailerPreviewItemId != itemId) {
            activeTrailerPreviewItemId = itemId
            trailerPreviewRequestVersion++
        }
        if (itemId in trailerPreviewNegativeCache) return
        if (_trailerPreviewUrls.value.containsKey(itemId)) return
        if (!trailerPreviewLoadingIds.add(itemId)) return

        val requestVersion = trailerPreviewRequestVersion
        // Only the focused item's lookup is kept. Scrolling through a row used to start a
        // full YouTube extraction for every poster it passed, all running at once.
        trailerPreviewJob?.cancel()
        trailerPreviewJob = viewModelScope.launch {
            try {
                // Wait for focus to settle before hitting the network, as the home screen does.
                delay(TRAILER_PREVIEW_DEBOUNCE_MS)
                if (trailerPreviewRequestVersion != requestVersion) return@launch

                val tmdbId = runCatching { tmdbService.ensureTmdbId(itemId, apiType) }.getOrNull()
                val trailerSource = trailerService.getTrailerPlaybackSource(
                    title = title,
                    year = extractYear(releaseInfo),
                    tmdbId = tmdbId,
                    type = apiType
                )

                val isLatestFocusedItem =
                    activeTrailerPreviewItemId == itemId && trailerPreviewRequestVersion == requestVersion
                if (!isLatestFocusedItem) return@launch

                // When the direct TMDB videos lookup finds nothing, fall back to the
                // item's own trailers: an addon trailer stream plays its url directly,
                // otherwise the YT id (addon trailers or localized TMDB enrichment).
                val resolvedSource = if (trailerSource?.videoUrl.isNullOrBlank()) {
                    resolvedFallbackUrl?.let { url ->
                        TrailerPlaybackSource(videoUrl = url)
                    } ?: resolvedFallbackYtId?.let { ytId ->
                        trailerService.getTrailerPlaybackSourceFromYouTubeUrl(
                            youtubeUrl = "https://www.youtube.com/watch?v=$ytId",
                            title = title,
                            year = extractYear(releaseInfo)
                        )
                    }
                } else {
                    trailerSource
                }

                if (resolvedSource?.videoUrl.isNullOrBlank()) {
                    // While YouTube is rate limiting, a miss isn't remembered, so the
                    // trailer comes back on a later focus once the pause is over.
                    if (!trailerService.isRateLimited()) {
                        trailerPreviewNegativeCache.add(itemId)
                    }
                    _trailerPreviewUrls.update { it - itemId }
                    _trailerPreviewAudioUrls.update { it - itemId }
                    trailerPreviewYoutubeKeys.remove(itemId)
                } else {
                    _trailerPreviewUrls.update { it + (itemId to resolvedSource.videoUrl) }
                    resolvedSource.youtubeKey?.let { trailerPreviewYoutubeKeys[itemId] = it }
                        ?: trailerPreviewYoutubeKeys.remove(itemId)
                    val audioUrl = resolvedSource.audioUrl
                    if (audioUrl.isNullOrBlank()) {
                        _trailerPreviewAudioUrls.update { it - itemId }
                    } else {
                        _trailerPreviewAudioUrls.update { it + (itemId to audioUrl) }
                    }
                }
            } finally {
                trailerPreviewLoadingIds.remove(itemId)
            }
        }
    }

    fun beginTrailerHandoff(itemId: String) {
        if (!continueTrailerInDetails) return
        val videoUrl = _trailerPreviewUrls.value[itemId] ?: return
        val audioUrl = _trailerPreviewAudioUrls.value[itemId]
        val youtubeKey = trailerPreviewYoutubeKeys[itemId]
        if (backgroundTrailerController.beginTransfer(itemId, videoUrl, audioUrl, youtubeKey)) return
        val handedOff = trailerPlayerPool.beginHandoff(
            itemId = itemId,
            videoUrl = videoUrl,
            audioUrl = audioUrl,
            youtubeKey = youtubeKey
        )
        if (handedOff) trailerPlayerPool.peekHandoff(itemId)?.let(backgroundTrailerController::beginCardTransfer)
    }

    private fun extractYear(releaseInfo: String?): String? {
        if (releaseInfo.isNullOrBlank()) return null
        return Regex("\\b(19|20)\\d{2}\\b").find(releaseInfo)?.value
    }

    private fun publishEnrichedPreview(itemId: String, item: MetaPreview) {
        val withRatings = if (item.mdbListRatings == null) {
            val existingRatings = _enrichedPreviews.value[itemId]?.mdbListRatings
            val tabsRatings = if (existingRatings == null) {
                _uiState.value.tabs
                    .firstNotNullOfOrNull { tab -> tab.catalogRow?.items?.firstOrNull { it.id == itemId } }
                    ?.mdbListRatings
            } else null
            val ratings = existingRatings ?: tabsRatings
            if (ratings != null) {
                val order = _enrichedPreviews.value[itemId]?.mdbListRatingOrder
                    ?: _uiState.value.tabs
                        .firstNotNullOfOrNull { tab -> tab.catalogRow?.items?.firstOrNull { it.id == itemId } }
                        ?.mdbListRatingOrder
                    ?: currentMdbListSettings?.enabledRatingOrder()
                    ?: com.nuvio.tv.domain.model.MDBListSettings.DEFAULT_RATING_ORDER
                item.copy(
                    mdbListRatings = ratings,
                    mdbListRatingOrder = order,
                    imdbRating = ratings.imdb?.toFloat() ?: item.imdbRating
                )
            } else item
        } else item
        _enrichedPreviews.update { it + (itemId to withRatings) }
    }

    private fun updateItemInTabs(itemId: String, transform: (MetaPreview) -> MetaPreview) {
        _uiState.update { state ->
            var changed = false
            val updatedTabs = state.tabs.map { tab ->
                val row = tab.catalogRow ?: return@map tab
                val idx = row.items.indexOfFirst { it.id == itemId }
                if (idx < 0) return@map tab
                val merged = transform(row.items[idx])
                if (merged == row.items[idx]) return@map tab
                changed = true
                val items = row.items.toMutableList()
                items[idx] = merged
                tab.copy(catalogRow = row.copy(items = items))
            }
            if (changed) state.copy(tabs = updatedTabs) else state
        }
    }

    fun scrollToTop() {
        _scrollToTopTrigger.value++
    }

    /**
     * Preloads enrichment data for an adjacent item (next item in the row) so that
     * when the user navigates to it, the hero/backdrop data is already available.
     * Mirrors HomeViewModel.preloadAdjacentItem behavior.
     */
    fun preloadAdjacentItem(item: MetaPreview) {
        if (item.id in enrichedItemIds) return
        if (item.id in prefetchedTmdbIds || item.id in prefetchedExternalMetaIds) return
        if (pendingAdjacentPrefetchItemId == item.id) return

        pendingAdjacentPrefetchItemId = item.id
        adjacentItemPrefetchJob?.cancel()
        adjacentItemPrefetchJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            kotlinx.coroutines.delay(600)
            if (pendingAdjacentPrefetchItemId != item.id) return@launch
            if (item.id in prefetchedTmdbIds || item.id in prefetchedExternalMetaIds) return@launch

            val tmdbSettings = tmdbSettingsDataStore.settings.first()
            val homeLayout = _uiState.value.homeLayout
            val tmdbEnabled = tmdbSettings.enabled &&
                (homeLayout != HomeLayout.MODERN || tmdbSettings.modernHomeEnabled)
            val externalMetaEnabled = layoutPreferenceDataStore.preferExternalMetaAddonDetail.first()

            if (!tmdbEnabled && !externalMetaEnabled) return@launch

            try {
                var tmdbEnriched = false
                if (tmdbEnabled) {
                    val tmdbId = runCatching { tmdbService.ensureTmdbId(item.id, item.apiType) }.getOrNull()
                    if (tmdbId != null) {
                        val enrichment = runCatching {
                            tmdbMetadataService.fetchEnrichment(
                                tmdbId = tmdbId,
                                contentType = item.type,
                                language = tmdbSettings.language
                            )
                        }.getOrNull()
                        if (enrichment != null) {
                            prefetchedTmdbIds.add(item.id)
                            // Only mark fully done if artwork was applied or not needed.
                            if (tmdbSettings.useArtwork || !item.logo.isNullOrBlank()) {
                                prefetchedExternalMetaIds.add(item.id)
                                enrichedItemIds.add(item.id)
                            }
                            updateItemInTabs(item.id) { merged ->
                                var result = merged
                                if (tmdbSettings.useBasicInfo) {
                                    val isModern = _uiState.value.homeLayout == HomeLayout.MODERN
                                    result = result.copy(
                                        name = if (isModern) enrichment.localizedTitle ?: result.name else result.name,
                                        description = enrichment.description ?: result.description,
                                        genres = if (enrichment.genres.isNotEmpty()) enrichment.genres else result.genres
                                    )
                                }
                                if (tmdbSettings.useArtwork) {
                                    result = result.copy(
                                        background = enrichment.backdrop ?: result.background,
                                        logo = enrichment.logo ?: result.logo
                                    )
                                }
                                if (tmdbSettings.useDetails) {
                                    result = result.copy(
                                        runtime = enrichment.runtimeMinutes?.toString() ?: result.runtime,
                                        ageRating = enrichment.ageRating ?: result.ageRating,
                                        status = enrichment.status ?: result.status
                                    )
                                }
                                result
                            }
                            // Don't emit enrichedPreviews yet if artwork fallback is pending —
                            // avoids flashing hero without logo.
                            val artworkWillFollow = !tmdbSettings.useArtwork && item.logo.isNullOrBlank() && externalMetaEnabled
                            if (!artworkWillFollow) {
                                val enrichedItem = _uiState.value.tabs
                                    .firstNotNullOfOrNull { tab ->
                                        tab.catalogRow?.items?.firstOrNull { it.id == item.id }
                                    }
                                if (enrichedItem != null) {
                                    publishEnrichedPreview(item.id, enrichedItem)
                                }
                                rebuildFollowLayoutState()
                            }
                            tmdbEnriched = true
                        }
                    }
                }
                if (!tmdbEnriched && externalMetaEnabled && item.id !in prefetchedExternalMetaIds) {
                    prefetchedExternalMetaIds.add(item.id)
                    val result = metaRepository.getMetaFromAllAddons(item.apiType, item.id, item.sourceAddonBaseUrl)
                        .first { it is com.nuvio.tv.core.network.NetworkResult.Success || it is com.nuvio.tv.core.network.NetworkResult.Error }
                    if (result is com.nuvio.tv.core.network.NetworkResult.Success) {
                        enrichedItemIds.add(item.id)
                        val meta = result.data
                        updateItemInTabs(item.id) { merged ->
                            merged.copy(
                                name = meta.name.takeIf { it.isNotBlank() } ?: merged.name,
                                description = meta.description?.takeIf { it.isNotBlank() } ?: merged.description,
                                background = meta.background?.takeIf { it.isNotBlank() } ?: merged.background,
                                logo = meta.logo?.takeIf { it.isNotBlank() } ?: merged.logo,
                                genres = meta.genres.takeIf { it.isNotEmpty() } ?: merged.genres,
                                imdbRating = meta.imdbRating ?: merged.imdbRating,
                                releaseInfo = meta.releaseInfo?.takeIf { it.isNotBlank() } ?: merged.releaseInfo
                            )
                        }
                        val enrichedItem = _uiState.value.tabs
                            .firstNotNullOfOrNull { tab -> tab.catalogRow?.items?.firstOrNull { it.id == item.id } }
                        if (enrichedItem != null) {
                            publishEnrichedPreview(item.id, enrichedItem)
                        }
                    } else if (result is com.nuvio.tv.core.network.NetworkResult.Error && result.code == com.nuvio.tv.core.network.NetworkResult.SOURCE_SUFFICIENT_CODE) {
                        enrichedItemIds.add(item.id)
                        val enrichedItem = _uiState.value.tabs
                            .firstNotNullOfOrNull { tab -> tab.catalogRow?.items?.firstOrNull { it.id == item.id } }
                        if (enrichedItem != null) {
                            publishEnrichedPreview(item.id, enrichedItem)
                        }
                    }
                }
                // Artwork-only fallback: TMDB enriched but useArtwork is off and item lacks logo.
                val adjArtworkMissing = tmdbEnriched && !tmdbSettings.useArtwork &&
                    item.logo.isNullOrBlank() && item.id !in prefetchedExternalMetaIds
                if (adjArtworkMissing && externalMetaEnabled) {
                    prefetchedExternalMetaIds.add(item.id)
                    val result = metaRepository.getMetaFromAllAddons(item.apiType, item.id, item.sourceAddonBaseUrl)
                        .first { it is com.nuvio.tv.core.network.NetworkResult.Success || it is com.nuvio.tv.core.network.NetworkResult.Error }
                    if (result is com.nuvio.tv.core.network.NetworkResult.Success) {
                        val meta = result.data
                        updateItemInTabs(item.id) { merged ->
                            merged.copy(
                                background = meta.background?.takeIf { it.isNotBlank() } ?: merged.background,
                                logo = meta.logo?.takeIf { it.isNotBlank() } ?: merged.logo
                            )
                        }
                        val enrichedItem = _uiState.value.tabs
                            .firstNotNullOfOrNull { tab ->
                                tab.catalogRow?.items?.firstOrNull { it.id == item.id }
                            }
                        if (enrichedItem != null) {
                            publishEnrichedPreview(item.id, enrichedItem)
                        }
                        enrichedItemIds.add(item.id)
                        rebuildFollowLayoutState()
                    } else if (result is com.nuvio.tv.core.network.NetworkResult.Error && result.code == com.nuvio.tv.core.network.NetworkResult.SOURCE_SUFFICIENT_CODE) {
                        // Source addon matched — catalog data is sufficient, mark as enriched.
                        enrichedItemIds.add(item.id)
                    } else {
                        // External addon failed — still mark as enriched to avoid infinite retries.
                        enrichedItemIds.add(item.id)
                    }
                }
            } finally {
                if (pendingAdjacentPrefetchItemId == item.id) {
                    pendingAdjacentPrefetchItemId = null
                }
            }
        }
    }

}

/**
 * Drops unreleased items from a freshly-loaded row when the user toggle is on.
 * [treatMissingDateAsUnreleased] additionally drops items that have no release
 * information at all — used for TMDB- and Trakt-resolved rows, where a missing
 * release date means the title is unannounced (#2793). Addon rows keep the
 * lenient behavior because sparse addon metadata often omits dates for
 * released content.
 */
private fun CatalogRow.filteredForRelease(
    hideUnreleased: Boolean,
    treatMissingDateAsUnreleased: Boolean = false
): CatalogRow {
    if (!hideUnreleased) return this
    val today = java.time.LocalDate.now()
    val filtered = items.filterNot { item ->
        item.isUnreleased(today) || (treatMissingDateAsUnreleased && item.hasNoReleaseInfo())
    }
    return if (filtered.size == items.size) this else copy(items = filtered)
}
