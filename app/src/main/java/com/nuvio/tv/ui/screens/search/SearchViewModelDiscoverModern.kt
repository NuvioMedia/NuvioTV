package com.nuvio.tv.ui.screens.search

import android.util.Log
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.build.AppFeaturePolicy
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.tmdb.TmdbEnrichment
import com.nuvio.tv.data.mediaserver.ServerItemRef
import com.nuvio.tv.domain.model.FocusedPosterTrailerPlaybackTarget
import com.nuvio.tv.domain.model.HomeImdbRatingsVisibility
import com.nuvio.tv.domain.model.HomeLayout
import com.nuvio.tv.domain.model.MDBListRatings
import com.nuvio.tv.domain.model.MDBListSettings
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.ui.screens.home.extractYear
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "SearchDiscoverModern"
private const val FOCUS_ENRICH_DEBOUNCE_MS = 220L
private const val ADJACENT_ENRICH_DEBOUNCE_MS = 120L
private const val TRAILER_PREVIEW_DEBOUNCE_MS = 180L

private data class DiscoverModernBackdropPrefs(
    val expandEnabled: Boolean,
    val expandDelaySeconds: Int,
    val trailerEnabled: Boolean,
    val trailerMuted: Boolean,
    val trailerPlaybackTarget: FocusedPosterTrailerPlaybackTarget
)

private data class DiscoverModernVisualPrefs(
    val landscapePosters: Boolean,
    val alwaysShowLandscapeClearlogo: Boolean,
    val posterLabelsEnabled: Boolean,
    val fullScreenBackdrop: Boolean,
    val descriptionAutoScrollEnabled: Boolean,
    val homeImdbRatingsVisibility: HomeImdbRatingsVisibility,
    val showFullReleaseDate: Boolean
)

@OptIn(FlowPreview::class)
internal fun SearchViewModel.ensureDiscoverModernObserversPipeline() {
    if (discoverModernObserverStarted) return
    discoverModernObserverStarted = true

    viewModelScope.launch {
        combine(
            layoutPreferenceDataStore.selectedLayout,
            layoutPreferenceDataStore.searchLayoutFollowHome,
            layoutPreferenceDataStore.searchLayout,
            layoutPreferenceDataStore.discoverLayoutFollowHome,
            layoutPreferenceDataStore.discoverLayout
        ) { homeLayout, searchFollowHome, customSearchLayout, discoverFollowHome, customDiscoverLayout ->
            Triple(
                homeLayout,
                if (searchFollowHome) homeLayout else customSearchLayout,
                if (discoverFollowHome) homeLayout else customDiscoverLayout
            )
        }
            .distinctUntilChanged()
            .collectLatest { (homeLayout, searchLayout, discoverLayout) ->
                val enrichedById = _enrichedPreviews.value
                _uiState.update { state ->
                    val syncSearchMetadata = searchLayout != HomeLayout.MODERN
                    val updatedRows = if (syncSearchMetadata && enrichedById.isNotEmpty()) {
                        state.catalogRows.map { it.applyEnrichedMap(enrichedById, includeMetadata = true) }
                    } else {
                        state.catalogRows
                    }
                    val syncDiscoverMetadata = discoverLayout != HomeLayout.MODERN
                    val updatedDiscoverResults = if (syncDiscoverMetadata && enrichedById.isNotEmpty()) {
                        state.discoverResults.map { item ->
                            val enriched = enrichedById[item.id] ?: return@map item
                            item.mergeEnrichedFields(enriched)
                        }
                    } else {
                        state.discoverResults
                    }
                    state.copy(
                        homeLayout = homeLayout,
                        searchLayout = searchLayout,
                        discoverLayout = discoverLayout,
                        catalogRows = updatedRows,
                        discoverResults = updatedDiscoverResults
                    )
                }
                updateDiscoverHeroEnrichmentEnabled()
            }
    }

    viewModelScope.launch {
        combine(
            layoutPreferenceDataStore.classicFocusGradientEnabled,
            layoutPreferenceDataStore.searchLayoutFollowHome,
            layoutPreferenceDataStore.searchClassicFocusGradientEnabled,
            layoutPreferenceDataStore.discoverLayoutFollowHome,
            layoutPreferenceDataStore.discoverClassicFocusGradientEnabled
        ) { homeGradient, searchFollowHome, searchGradient, discoverFollowHome, discoverGradient ->
            Triple(
                homeGradient,
                if (searchFollowHome) homeGradient else searchGradient,
                if (discoverFollowHome) homeGradient else discoverGradient
            )
        }
            .distinctUntilChanged()
            .collectLatest { (homeGradient, searchGradient, discoverGradient) ->
                _uiState.update {
                    it.copy(
                        classicFocusGradientEnabled = homeGradient,
                        searchClassicFocusGradientEnabled = searchGradient,
                        discoverClassicFocusGradientEnabled = discoverGradient
                    )
                }
            }
    }

    viewModelScope.launch {
        combine(
            layoutPreferenceDataStore.modernHeroFullScreenBackdropEnabled,
            layoutPreferenceDataStore.searchLayoutFollowHome,
            layoutPreferenceDataStore.searchModernHeroFullScreenBackdropEnabled,
            layoutPreferenceDataStore.discoverLayoutFollowHome,
            layoutPreferenceDataStore.discoverModernHeroFullScreenBackdropEnabled
        ) { homeFullScreen, searchFollowHome, searchFullScreen, discoverFollowHome, discoverFullScreen ->
            (if (searchFollowHome) homeFullScreen else searchFullScreen) to
                (if (discoverFollowHome) homeFullScreen else discoverFullScreen)
        }
            .distinctUntilChanged()
            .collectLatest { (searchFullScreen, discoverFullScreen) ->
                _uiState.update {
                    it.copy(
                        searchModernHeroFullScreenBackdropEnabled = searchFullScreen,
                        discoverModernHeroFullScreenBackdropEnabled = discoverFullScreen
                    )
                }
            }
    }

    val backdropPrefsFlow = combine(
        layoutPreferenceDataStore.focusedPosterBackdropExpandEnabled,
        layoutPreferenceDataStore.focusedPosterBackdropExpandDelaySeconds,
        layoutPreferenceDataStore.focusedPosterBackdropTrailerEnabled,
        layoutPreferenceDataStore.focusedPosterBackdropTrailerMuted,
        layoutPreferenceDataStore.focusedPosterBackdropTrailerPlaybackTarget
    ) { expandEnabled, expandDelaySeconds, trailerEnabled, trailerMuted, target ->
        DiscoverModernBackdropPrefs(
            expandEnabled = expandEnabled,
            expandDelaySeconds = expandDelaySeconds,
            trailerEnabled = trailerEnabled && AppFeaturePolicy.inAppTrailerPlaybackEnabled,
            trailerMuted = trailerMuted,
            trailerPlaybackTarget = target
        )
    }

    val visualPrefsFlow = combine(
        layoutPreferenceDataStore.modernLandscapePostersEnabled,
        layoutPreferenceDataStore.alwaysShowLandscapeClearlogo,
        layoutPreferenceDataStore.modernPosterLabelsEnabled,
        layoutPreferenceDataStore.modernHeroFullScreenBackdropEnabled,
        layoutPreferenceDataStore.heroDescriptionAutoScrollEnabled
    ) { landscape, alwaysLogo, labels, fullScreen, autoScroll ->
        DiscoverModernVisualPrefs(
            landscapePosters = landscape,
            alwaysShowLandscapeClearlogo = alwaysLogo,
            posterLabelsEnabled = labels,
            fullScreenBackdrop = fullScreen,
            descriptionAutoScrollEnabled = autoScroll,
            homeImdbRatingsVisibility = HomeImdbRatingsVisibility.SHOW_ALL,
            showFullReleaseDate = true
        )
    }

    viewModelScope.launch {
        combine(
            backdropPrefsFlow,
            visualPrefsFlow,
            layoutPreferenceDataStore.homeImdbRatingsVisibility,
            layoutPreferenceDataStore.showFullReleaseDate
        ) { backdrop, visual, imdbVisibility, showFullReleaseDate ->
            backdrop to visual.copy(
                homeImdbRatingsVisibility = imdbVisibility,
                showFullReleaseDate = showFullReleaseDate
            )
        }
            .distinctUntilChanged()
            .debounce(100)
            .collectLatest { (backdrop, visual) ->
                _uiState.update {
                    it.copy(
                        modernLandscapePostersEnabled = visual.landscapePosters,
                        alwaysShowLandscapeClearlogo = visual.alwaysShowLandscapeClearlogo,
                        modernPosterLabelsEnabled = visual.posterLabelsEnabled,
                        modernHeroFullScreenBackdropEnabled = visual.fullScreenBackdrop,
                        heroDescriptionAutoScrollEnabled = visual.descriptionAutoScrollEnabled,
                        homeImdbRatingsVisibility = visual.homeImdbRatingsVisibility,
                        showFullReleaseDate = visual.showFullReleaseDate,
                        focusedPosterBackdropExpandEnabled = backdrop.expandEnabled,
                        focusedPosterBackdropExpandDelaySeconds = backdrop.expandDelaySeconds,
                        focusedPosterBackdropTrailerEnabled = backdrop.trailerEnabled,
                        focusedPosterBackdropTrailerMuted = backdrop.trailerMuted,
                        focusedPosterBackdropTrailerPlaybackTarget = backdrop.trailerPlaybackTarget
                    )
                }
            }
    }

    viewModelScope.launch {
        layoutPreferenceDataStore.focusedPosterTrailerContinueInDetails
            .distinctUntilChanged()
            .collectLatest { enabled ->
                discoverContinueTrailerInDetails = enabled
            }
    }

    viewModelScope.launch {
        layoutPreferenceDataStore.preferExternalMetaAddonDetail
            .collectLatest { enabled ->
                discoverExternalMetaPrefetchEnabled = enabled
                updateDiscoverHeroEnrichmentEnabled()
            }
    }

    viewModelScope.launch {
        tmdbSettingsDataStore.settings
            .collectLatest { settings ->
                val languageChanged = discoverTmdbSettings.language != settings.language
                discoverTmdbSettings = settings
                updateDiscoverHeroEnrichmentEnabled()
                if (languageChanged) {
                    discoverPrefetchedTmdbIds.clear()
                    discoverPrefetchedExternalMetaIds.clear()
                    _enrichedPreviews.value = emptyMap()
                    _failedEnrichmentIds.value = emptySet()
                }
            }
    }

    viewModelScope.launch {
        mdbListSettingsDataStore.settings
            .collectLatest { settings ->
                discoverMdbListSettings = settings
                _uiState.update {
                    it.copy(
                        mdbListShowOnHero = settings.showOnHero,
                        mdbListRatingOrder = settings.enabledRatingOrder()
                    )
                }
            }
    }
}

private fun SearchViewModel.isTmdbEnrichmentEnabledForLayout(layout: HomeLayout): Boolean =
    discoverTmdbSettings.enabled &&
        (layout != HomeLayout.MODERN || discoverTmdbSettings.modernHomeEnabled)

private fun SearchViewModel.isSearchCatalogFocus(itemId: String, isSearchResult: Boolean): Boolean {
    if (isSearchResult) return true
    val state = _uiState.value
    return state.discoverResults.none { it.id == itemId } &&
        state.pendingDiscoverResults.none { it.id == itemId } &&
        state.catalogRows.any { row -> row.items.any { it.id == itemId } }
}

private fun SearchViewModel.isTmdbEnrichmentEnabledForItem(
    itemId: String,
    isSearchResult: Boolean
): Boolean {
    val state = _uiState.value
    val layout = if (isSearchCatalogFocus(itemId, isSearchResult)) {
        state.searchLayout
    } else {
        state.discoverLayout
    }
    return isTmdbEnrichmentEnabledForLayout(layout)
}

private fun SearchViewModel.updateDiscoverHeroEnrichmentEnabled() {
    val state = _uiState.value
    val discoverEnrichEnabled =
        isTmdbEnrichmentEnabledForLayout(state.discoverLayout) || discoverExternalMetaPrefetchEnabled
    val searchEnrichEnabled =
        isTmdbEnrichmentEnabledForLayout(state.searchLayout) || discoverExternalMetaPrefetchEnabled
    _uiState.update {
        if (it.heroEnrichmentEnabled == discoverEnrichEnabled &&
            it.searchHeroEnrichmentEnabled == searchEnrichEnabled
        ) it
        else it.copy(
            heroEnrichmentEnabled = discoverEnrichEnabled,
            searchHeroEnrichmentEnabled = searchEnrichEnabled
        )
    }
}

internal fun SearchViewModel.resetDiscoverModernTransientState() {
    discoverEnrichJob?.cancel()
    discoverAdjacentPrefetchJob?.cancel()
    discoverTrailerJob?.cancel()
    pendingDiscoverEnrichItemId = null
    pendingDiscoverAdjacentItemId = null
    activeDiscoverTrailerItemId = null
    discoverTrailerRequestVersion++
    _enrichingItemId.value = null
}

internal fun SearchViewModel.onDiscoverItemFocusPipeline(
    item: MetaPreview,
    isSearchResult: Boolean = false
) {
    if (item.id.isBlank() || item.id.startsWith("__placeholder_")) return

    val tmdbEnabled = isTmdbEnrichmentEnabledForItem(item.id, isSearchResult)
    val mdbSettings = discoverMdbListSettings
    val mdbNeeded = mdbSettings != null &&
        mdbListRepository.isAvailable(mdbSettings) &&
        mdbSettings.showOnHero &&
        (findDiscoverItemById(item.id)?.mdbListRatings == null) &&
        item.id !in discoverMdbNegativeIds

    val tmdbReadyOrDone = item.id in discoverPrefetchedTmdbIds || item.id in discoverPrefetchedExternalMetaIds
    val externalOutstanding = discoverExternalMetaPrefetchEnabled && item.id !in discoverPrefetchedExternalMetaIds
    if ((tmdbReadyOrDone || (!tmdbEnabled && !discoverExternalMetaPrefetchEnabled)) && !externalOutstanding && !mdbNeeded) {
        if (item.id !in _enrichedPreviews.value) {
            addDiscoverEnrichedPreview(item.id, findDiscoverItemById(item.id) ?: item)
        }
        if (_enrichingItemId.value == item.id) _enrichingItemId.value = null
        prefetchDiscoverDetailMeta(item)
        return
    }
    if (pendingDiscoverEnrichItemId == item.id) return

    if (_enrichingItemId.value != null && _enrichingItemId.value != item.id) {
        _enrichingItemId.value = null
    }

    val willEnrich = tmdbEnabled || discoverExternalMetaPrefetchEnabled
    pendingDiscoverEnrichItemId = item.id
    discoverEnrichJob?.cancel()
    discoverEnrichJob = viewModelScope.launch {
        delay(FOCUS_ENRICH_DEBOUNCE_MS)
        if (pendingDiscoverEnrichItemId != item.id) {
            if (_enrichingItemId.value == item.id) _enrichingItemId.value = null
            return@launch
        }
        prefetchDiscoverDetailMeta(item)
        val alreadyEnriched = item.id in _enrichedPreviews.value
        if (willEnrich && !alreadyEnriched) {
            _enrichingItemId.value = item.id
        }

        try {
            withContext(Dispatchers.IO) {
                enrichDiscoverItemInternal(item, fetchMdbList = true, isSearchResult = isSearchResult)
                watchProgressRepository.getAllEpisodeProgress(item.id.substringBefore(":")).first()
            }
        } finally {
            if (pendingDiscoverEnrichItemId == item.id) pendingDiscoverEnrichItemId = null
            if (_enrichingItemId.value == item.id) {
                _enrichingItemId.value = null
                if (item.id !in _enrichedPreviews.value &&
                    item.id !in discoverPrefetchedExternalMetaIds &&
                    item.id !in discoverPrefetchedTmdbIds
                ) {
                    _failedEnrichmentIds.update { it + item.id }
                }
            }
        }
    }
}

internal fun SearchViewModel.preloadAdjacentDiscoverItemPipeline(
    item: MetaPreview,
    isSearchResult: Boolean = false
) {
    if (item.id.isBlank() || item.id.startsWith("__placeholder_")) return
    if (item.id in discoverPrefetchedTmdbIds || item.id in discoverPrefetchedExternalMetaIds) return
    val mdbSettings = discoverMdbListSettings
    val mdbNeeded = mdbSettings != null &&
        mdbListRepository.isAvailable(mdbSettings) &&
        mdbSettings.showOnHero &&
        (findDiscoverItemById(item.id)?.mdbListRatings == null) &&
        item.id !in discoverMdbNegativeIds
    if (item.id in _enrichedPreviews.value && !mdbNeeded) return
    if (pendingDiscoverEnrichItemId == item.id || pendingDiscoverAdjacentItemId == item.id) return

    pendingDiscoverAdjacentItemId = item.id
    discoverAdjacentPrefetchJob?.cancel()
    discoverAdjacentPrefetchJob = viewModelScope.launch {
        delay(ADJACENT_ENRICH_DEBOUNCE_MS)
        if (pendingDiscoverAdjacentItemId != item.id) return@launch
        if (item.id in discoverPrefetchedTmdbIds || item.id in discoverPrefetchedExternalMetaIds) return@launch
        prefetchDiscoverDetailMeta(item)
        try {
            withContext(Dispatchers.IO) {
                enrichDiscoverItemInternal(item, fetchMdbList = true, isSearchResult = isSearchResult)
            }
        } finally {
            if (pendingDiscoverAdjacentItemId == item.id) {
                pendingDiscoverAdjacentItemId = null
            }
        }
    }
}

private suspend fun SearchViewModel.enrichDiscoverItemInternal(
    item: MetaPreview,
    fetchMdbList: Boolean,
    isSearchResult: Boolean = false
) = coroutineScope {
    val tmdbEnabled = isTmdbEnrichmentEnabledForItem(item.id, isSearchResult)
    val tmdbDeferred = if (tmdbEnabled && item.id !in discoverPrefetchedTmdbIds) {
        val tmdbId = runCatching { tmdbService.ensureTmdbId(item.id, item.apiType) }.getOrNull()
        if (tmdbId != null) {
            async {
                runCatching {
                    tmdbMetadataService.fetchEnrichment(
                        tmdbId = tmdbId,
                        contentType = item.type,
                        language = discoverTmdbSettings.language
                    )
                }.getOrNull()
            }
        } else null
    } else null

    val externalDeferred = if (discoverExternalMetaPrefetchEnabled &&
        item.id !in discoverPrefetchedExternalMetaIds &&
        discoverExternalMetaInFlightIds.add(item.id)
    ) {
        async { fetchDiscoverExternalMeta(item) }
            .also { d -> d.invokeOnCompletion { discoverExternalMetaInFlightIds.remove(item.id) } }
    } else null

    val mdbSettings = discoverMdbListSettings
    val mdbEnabled = fetchMdbList &&
        mdbSettings != null &&
        mdbListRepository.isAvailable(mdbSettings) &&
        mdbSettings.showOnHero &&
        item.id !in discoverMdbNegativeIds &&
        (findDiscoverItemById(item.id)?.mdbListRatings == null)
    val cachedMdb = if (mdbEnabled) {
        mdbListRepository.cachedRatingsForMeta(
            meta = item.toDiscoverMdbMeta(),
            fallbackItemId = item.id,
            fallbackItemType = item.apiType,
            settings = mdbSettings
        )
    } else null
    val mdbDeferred = if (mdbEnabled && cachedMdb == null) {
        async {
            runCatching {
                mdbListRepository.getRatingsForMeta(
                    meta = item.toDiscoverMdbMeta(),
                    fallbackItemId = item.id,
                    fallbackItemType = item.apiType
                )
            }.getOrNull()
        }
    } else null

    val tmdbEnrichment = tmdbDeferred?.await()
    val externalOutcome = externalDeferred?.await()
    val externalMeta = (externalOutcome as? DiscoverExternalMetaOutcome.Resolved)?.meta
    val mdbResult = cachedMdb ?: mdbDeferred?.await()

    if (tmdbEnrichment != null) discoverPrefetchedTmdbIds.add(item.id)
    if (externalOutcome != null && externalOutcome != DiscoverExternalMetaOutcome.Failed) {
        discoverPrefetchedExternalMetaIds.add(item.id)
    }
    if (mdbEnabled && mdbResult == null) {
        discoverMdbNegativeIds.add(item.id)
    }

    if (externalMeta != null || tmdbEnrichment != null) {
        discoverEnrichmentMergedIds.add(item.id)
    }

    if (externalMeta != null || tmdbEnrichment != null || (mdbResult != null && mdbSettings != null)) {
        val ratingOrder = mdbSettings?.enabledRatingOrder().orEmpty()
        updateDiscoverItem(item.id, fallbackItem = item) { current ->
            var merged = current
            if (externalMeta != null) {
                merged = merged.mergeDiscoverExternalMeta(externalMeta)
            }
            if (tmdbEnrichment != null) {
                merged = merged.mergeDiscoverTmdbEnrichment(tmdbEnrichment, discoverTmdbSettings)
            }
            if (mdbResult != null && mdbSettings != null) {
                merged = merged.mergeDiscoverMdbRatings(mdbResult.ratings, ratingOrder)
            }
            merged
        }
        val trailerYtId = externalMeta?.trailerYtIds?.firstOrNull()
            ?: tmdbEnrichment?.trailers?.firstNotNullOfOrNull { it.ytId }
        retryTrailerIfActive(item.id, trailerYtId)
    }

    if (tmdbEnrichment == null && externalMeta == null && item.id !in discoverEnrichmentMergedIds) {
        val current = findDiscoverItemById(item.id) ?: item
        addDiscoverEnrichedPreview(item.id, current)
    }
}

private sealed interface DiscoverExternalMetaOutcome {
    data class Resolved(val meta: Meta) : DiscoverExternalMetaOutcome
    object Final : DiscoverExternalMetaOutcome
    object Failed : DiscoverExternalMetaOutcome
}

private fun MetaPreview.hasCompleteCatalogMeta(): Boolean =
    !description.isNullOrBlank() && !backdropUrl.isNullOrBlank() && !logo.isNullOrBlank()

private suspend fun SearchViewModel.fetchDiscoverExternalMeta(item: MetaPreview): DiscoverExternalMetaOutcome =
    try {
        // Catalog items can arrive as bare stubs from the primary metadata addon; passing
        // sourceAddonBaseUrl for incomplete items would trigger SOURCE_SUFFICIENT and skip /meta/.
        val sourceAddon = item.sourceAddonBaseUrl.takeIf { item.hasCompleteCatalogMeta() }
        val result = metaRepository.getMetaFromAllAddons(item.apiType, item.id, sourceAddon)
            .first { it is NetworkResult.Success || it is NetworkResult.Error }
        when {
            result is NetworkResult.Success -> DiscoverExternalMetaOutcome.Resolved(result.data)
            result is NetworkResult.Error &&
                (result.code == NetworkResult.SOURCE_SUFFICIENT_CODE ||
                    result.code == NetworkResult.META_NOT_FOUND_CODE) ->
                DiscoverExternalMetaOutcome.Final
            else -> DiscoverExternalMetaOutcome.Failed
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "External meta fetch threw for ${item.id}: ${e.message}")
        DiscoverExternalMetaOutcome.Failed
    }

private fun SearchViewModel.prefetchDiscoverDetailMeta(item: MetaPreview) {
    if (!discoverBackgroundMetaPrefetchedIds.add(item.id)) return
    viewModelScope.launch(Dispatchers.IO) {
        metaRepository.getMetaFromAllAddons(
            type = item.apiType,
            id = item.id
        ).first { it !is NetworkResult.Loading }
    }
}

private fun MetaPreview.mergeDiscoverExternalMeta(meta: Meta): MetaPreview {
    val incomingTrailerYtIds = meta.trailerYtIds
    val resolvedSeasonCount = meta.videos
        .asSequence()
        .mapNotNull { it.season }
        .filter { it > 0 }
        .distinct()
        .count()
        .takeIf { it > 0 }
    return copy(
        background = meta.backdropUrl ?: backdropUrl,
        logo = meta.logo ?: logo,
        description = meta.description ?: description,
        imdbRating = meta.imdbRating ?: imdbRating,
        genres = if (meta.genres.isNotEmpty()) meta.genres else genres,
        runtime = meta.runtime ?: runtime,
        status = meta.status ?: status,
        ageRating = meta.ageRating ?: ageRating,
        language = meta.language ?: language,
        country = meta.country ?: country,
        seasonCount = resolvedSeasonCount ?: seasonCount,
        trailerYtIds = if (incomingTrailerYtIds.isNotEmpty()) incomingTrailerYtIds else trailerYtIds
    )
}

private fun MetaPreview.mergeDiscoverTmdbEnrichment(
    enrichment: TmdbEnrichment,
    tmdbSettings: com.nuvio.tv.domain.model.TmdbSettings
): MetaPreview {
    val enrichedYtIds = enrichment.trailers.mapNotNull { it.ytId }.distinct()
    var merged = this
    if (tmdbSettings.useBasicInfo) {
        merged = merged.copy(
            name = enrichment.localizedTitle ?: merged.name,
            description = enrichment.description ?: merged.description,
            genres = if (enrichment.genres.isNotEmpty()) enrichment.genres else merged.genres
        )
    }
    if (tmdbSettings.useArtwork) {
        merged = merged.copy(
            background = enrichment.backdrop ?: merged.background,
            logo = enrichment.logo ?: merged.logo
        )
    }
    if (tmdbSettings.useDetails) {
        merged = merged.copy(
            runtime = enrichment.runtimeMinutes?.toString() ?: merged.runtime,
            ageRating = enrichment.ageRating ?: merged.ageRating,
            status = enrichment.status ?: merged.status
        )
    }
    if (enrichedYtIds.isNotEmpty() && merged.trailerYtIds.isEmpty()) {
        merged = merged.copy(trailerYtIds = enrichedYtIds)
    }
    return merged
}

private fun MetaPreview.mergeDiscoverMdbRatings(
    ratings: MDBListRatings,
    ratingOrder: List<String>
): MetaPreview = copy(
    mdbListRatings = ratings,
    mdbListRatingOrder = ratingOrder,
    imdbRating = ratings.imdb?.toFloat() ?: imdbRating
)

private fun SearchViewModel.retryTrailerIfActive(itemId: String, fallbackYtId: String?) {
    if (fallbackYtId.isNullOrBlank()) return
    if (_trailerPreviewUrls.value.containsKey(itemId)) return
    if (activeDiscoverTrailerItemId != itemId) return
    discoverTrailerNegativeCache.remove(itemId)
    discoverTrailerLoadingIds.remove(itemId)
    discoverTrailerRequestVersion++
    val current = findDiscoverItemById(itemId) ?: return
    requestDiscoverTrailerPreviewPipeline(
        itemId = current.id,
        title = current.name,
        releaseInfo = current.releaseInfo,
        apiType = current.apiType,
        fallbackYtId = fallbackYtId
    )
}

private fun SearchViewModel.updateDiscoverItem(
    itemId: String,
    fallbackItem: MetaPreview? = null,
    transform: (MetaPreview) -> MetaPreview
) {
    _failedEnrichmentIds.update { if (itemId in it) it - itemId else it }
    val current = findDiscoverItemById(itemId) ?: fallbackItem ?: return
    val merged = transform(current)
    addDiscoverEnrichedPreview(itemId, merged)
    applySearchCatalogRowEnrichment(itemId, merged)
    applyDiscoverResultEnrichment(itemId, merged)
}

private fun SearchViewModel.applyDiscoverResultEnrichment(itemId: String, enriched: MetaPreview) {
    _uiState.update { state ->
        if (state.discoverLayout == HomeLayout.MODERN) return@update state
        var changed = false
        val updatedResults = state.discoverResults.map { item ->
            if (item.id != itemId) item
            else {
                val merged = item.mergeEnrichedFields(enriched)
                if (merged != item) changed = true
                merged
            }
        }
        if (changed) state.copy(discoverResults = updatedResults) else state
    }
}

private fun SearchViewModel.applySearchCatalogRowEnrichment(itemId: String, enriched: MetaPreview) {
    _uiState.update { state ->
        val includeMetadata = state.searchLayout != HomeLayout.MODERN
        var changed = false
        val updatedRows = state.catalogRows.map { row ->
            val patched = row.patchEnrichedItem(itemId, enriched, includeMetadata)
            if (patched !== row) {
                changed = true
            }
            patched
        }
        if (changed) state.copy(catalogRows = updatedRows) else state
    }
}

internal fun com.nuvio.tv.domain.model.CatalogRow.applyEnrichedMap(
    enrichedById: Map<String, MetaPreview>,
    includeMetadata: Boolean
): com.nuvio.tv.domain.model.CatalogRow {
    var row = this
    for (item in items) {
        val enriched = enrichedById[item.id] ?: continue
        row = row.patchEnrichedItem(item.id, enriched, includeMetadata)
    }
    return row
}

internal fun com.nuvio.tv.domain.model.CatalogRow.patchEnrichedItem(
    itemId: String,
    enriched: MetaPreview,
    includeMetadata: Boolean = true
): com.nuvio.tv.domain.model.CatalogRow {
    val index = items.indexOfFirst { it.id == itemId }
    if (index < 0) return this
    val current = items[index]
    val merged = if (includeMetadata) current.mergeEnrichedFields(enriched) else current.mergeRatingFields(enriched)
    if (merged == current) return this
    return copy(items = items.toMutableList().apply { set(index, merged) })
}

internal fun MetaPreview.mergeRatingFields(enriched: MetaPreview): MetaPreview = copy(
    imdbRating = enriched.imdbRating ?: imdbRating,
    mdbListRatings = enriched.mdbListRatings ?: mdbListRatings,
    mdbListRatingOrder = if (enriched.mdbListRatingOrder.isNotEmpty()) enriched.mdbListRatingOrder else mdbListRatingOrder
)

internal fun MetaPreview.mergeEnrichedFields(enriched: MetaPreview): MetaPreview = mergeRatingFields(enriched).copy(
    background = enriched.background ?: background,
    logo = enriched.logo ?: logo,
    description = enriched.description ?: description,
    genres = if (enriched.genres.isNotEmpty()) enriched.genres else genres,
    runtime = enriched.runtime ?: runtime,
    status = enriched.status ?: status,
    ageRating = enriched.ageRating ?: ageRating,
    language = enriched.language ?: language,
    country = enriched.country ?: country,
    seasonCount = enriched.seasonCount ?: seasonCount,
    trailerYtIds = if (enriched.trailerYtIds.isNotEmpty()) enriched.trailerYtIds else trailerYtIds
)

private fun SearchViewModel.addDiscoverEnrichedPreview(itemId: String, preview: MetaPreview) {
    _enrichedPreviews.update { current ->
        val existing = current[itemId]
        val merged = if (preview.mdbListRatings == null && existing?.mdbListRatings != null) {
            preview.copy(
                mdbListRatings = existing.mdbListRatings,
                mdbListRatingOrder = existing.mdbListRatingOrder,
                imdbRating = existing.mdbListRatings.imdb?.toFloat() ?: preview.imdbRating
            )
        } else {
            preview
        }
        val updated = current + (itemId to merged)
        if (updated.size <= 64) updated
        else LinkedHashMap(updated).apply { while (size > 64) remove(keys.first()) }
    }
}

private fun SearchViewModel.findDiscoverItemById(itemId: String): MetaPreview? {
    _enrichedPreviews.value[itemId]?.let { return it }
    val state = _uiState.value
    return state.discoverResults.firstOrNull { it.id == itemId }
        ?: state.pendingDiscoverResults.firstOrNull { it.id == itemId }
        ?: state.catalogRows.asSequence().flatMap { it.items.asSequence() }.firstOrNull { it.id == itemId }
}

internal fun SearchViewModel.requestDiscoverTrailerPreviewPipeline(
    itemId: String,
    title: String,
    releaseInfo: String?,
    apiType: String,
    fallbackYtId: String? = null
) {
    if (!AppFeaturePolicy.inAppTrailerPlaybackEnabled) return
    if (ServerItemRef.isServerId(itemId)) return

    val resolvedFallbackYtId = fallbackYtId ?: findDiscoverItemById(itemId)?.trailerYtIds?.firstOrNull()

    activeDiscoverTrailerItemId = itemId
    discoverTrailerRequestVersion++
    val requestVersion = discoverTrailerRequestVersion

    if (itemId in discoverTrailerNegativeCache) return
    if (_trailerPreviewUrls.value.containsKey(itemId)) return
    if (!discoverTrailerLoadingIds.add(itemId)) return

    discoverTrailerJob?.cancel()
    discoverTrailerJob = viewModelScope.launch {
        try {
            delay(TRAILER_PREVIEW_DEBOUNCE_MS)
            if (discoverTrailerRequestVersion != requestVersion) return@launch

            val (trailerSource, resolvedFallback) = withContext(Dispatchers.IO) {
                val tmdbId = runCatching { tmdbService.ensureTmdbId(itemId, apiType) }.getOrNull()
                val source = trailerService.getTrailerPlaybackSource(
                    title = title,
                    year = extractYear(releaseInfo),
                    tmdbId = tmdbId,
                    type = apiType
                )
                val fallback = if (source?.videoUrl.isNullOrBlank() && !resolvedFallbackYtId.isNullOrBlank()) {
                    trailerService.getTrailerPlaybackSourceFromYouTubeUrl(
                        youtubeUrl = "https://www.youtube.com/watch?v=$resolvedFallbackYtId",
                        title = title,
                        year = extractYear(releaseInfo)
                    )
                } else {
                    source
                }
                source to fallback
            }

            if (activeDiscoverTrailerItemId != itemId || discoverTrailerRequestVersion != requestVersion) {
                return@launch
            }

            val resolvedSource = resolvedFallback ?: trailerSource

            if (resolvedSource?.videoUrl.isNullOrBlank()) {
                if (!trailerService.isRateLimited()) {
                    discoverTrailerNegativeCache.add(itemId)
                }
                _trailerPreviewUrls.update { it - itemId }
                _trailerPreviewAudioUrls.update { it - itemId }
                discoverTrailerYoutubeKeys.remove(itemId)
            } else {
                _trailerPreviewUrls.update { it + (itemId to resolvedSource.videoUrl) }
                resolvedSource.youtubeKey?.let { discoverTrailerYoutubeKeys[itemId] = it }
                    ?: discoverTrailerYoutubeKeys.remove(itemId)
                val audioUrl = resolvedSource.audioUrl
                if (audioUrl.isNullOrBlank()) {
                    _trailerPreviewAudioUrls.update { it - itemId }
                } else {
                    _trailerPreviewAudioUrls.update { it + (itemId to audioUrl) }
                }
            }
        } finally {
            discoverTrailerLoadingIds.remove(itemId)
        }
    }
}

internal fun SearchViewModel.beginDiscoverTrailerHandoffPipeline(itemId: String) {
    if (!discoverContinueTrailerInDetails) return
    val videoUrl = _trailerPreviewUrls.value[itemId] ?: return
    val audioUrl = _trailerPreviewAudioUrls.value[itemId]
    val youtubeKey = discoverTrailerYoutubeKeys[itemId]
    if (backgroundTrailerController.beginTransfer(itemId, videoUrl, audioUrl, youtubeKey)) return
    trailerPlayerPool.beginHandoff(
        itemId = itemId,
        videoUrl = videoUrl,
        audioUrl = audioUrl,
        youtubeKey = youtubeKey
    )
}

private fun MetaPreview.toDiscoverMdbMeta(): Meta = Meta(
    id = id,
    type = type,
    name = name,
    poster = poster,
    posterShape = posterShape,
    background = background,
    logo = logo,
    description = description,
    releaseInfo = releaseInfo,
    imdbRating = imdbRating,
    genres = genres,
    runtime = runtime,
    director = director,
    cast = emptyList(),
    videos = emptyList(),
    country = country,
    awards = null,
    language = language,
    links = links
)
