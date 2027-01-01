package com.nuvio.tv.ui.screens.home

import android.util.Log
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.R
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.domain.model.CatalogDescriptor
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.Collection
import com.nuvio.tv.domain.model.HomeLayout
import com.nuvio.tv.domain.model.catalogRowStableKey
import com.nuvio.tv.domain.model.enabledAddons
import com.nuvio.tv.domain.model.legacyKey
import com.nuvio.tv.domain.model.mergeCatalogPage
import com.nuvio.tv.domain.model.nextCatalogSkip
import com.nuvio.tv.domain.model.skipStep
import com.nuvio.tv.domain.model.stableKey
import com.nuvio.tv.domain.model.WatchedItem
import com.nuvio.tv.domain.model.isSeriesLikeType
import com.nuvio.tv.domain.model.supportsExtra
import com.nuvio.tv.domain.model.isHomeRequestEligible
import com.nuvio.tv.domain.model.requiredExtraDefaults
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PLACEHOLDER_IMAGE_URL
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit
import com.nuvio.tv.core.util.filterReleasedItems
import kotlinx.coroutines.withContext
import java.time.LocalDate

private data class CatalogUpdateResult(
    val displayRows: List<CatalogRow>,
    val heroItems: List<com.nuvio.tv.domain.model.MetaPreview>,
    val gridItems: List<GridItem>,
    val fullRows: List<CatalogRow>
)

@OptIn(FlowPreview::class)
internal fun HomeViewModel.observeCollectionsPipeline() {
    viewModelScope.launch {
        var emittedInitial = false
        collectionsDataStore.collections
            .distinctUntilChanged()
            .debounce {
                if (!emittedInitial) {
                    emittedInitial = true
                    0L
                } else {
                    300L
                }
            }
            .collectLatest { collections ->
                // Deduplicate by collection ID (keep last occurrence) to prevent
                // duplicate LazyColumn keys when users import overlapping collections.
                val deduplicated = collections.associateBy { it.id }.values.toList()
                if (deduplicated == collectionsCache) return@collectLatest
                collectionsCache = deduplicated
                rebuildCatalogOrder(addonsCache)
                scheduleUpdateCatalogRows()
            }
    }
}

internal fun HomeViewModel.loadHomeCatalogOrderPreferencePipeline() {
    viewModelScope.launch {
        layoutPreferenceDataStore.homeCatalogOrderKeys.collectLatest { keys ->
            if (keys == homeCatalogOrderKeys) return@collectLatest
            homeCatalogOrderKeys = keys
            rebuildCatalogOrder(addonsCache)
            scheduleUpdateCatalogRows()
        }
    }
}

internal fun HomeViewModel.loadFollowAddonsOrderPipeline() {
    viewModelScope.launch {
        layoutPreferenceDataStore.followAddonsOrder.collectLatest { enabled ->
            if (enabled == followAddonsOrderEnabled) return@collectLatest
            followAddonsOrderEnabled = enabled
            rebuildCatalogOrder(addonsCache)
            scheduleUpdateCatalogRows()
        }
    }
}

internal fun HomeViewModel.loadDisabledHomeCatalogPreferencePipeline() {
    viewModelScope.launch {
        layoutPreferenceDataStore.disabledHomeCatalogKeys.collectLatest { keys ->
            val newKeys = keys.toSet()
            if (newKeys == disabledHomeCatalogKeys) return@collectLatest
            disabledHomeCatalogKeys = newKeys
            rebuildCatalogOrder(addonsCache)
            if (addonsCache.isNotEmpty()) {
                loadAllCatalogsPipeline(addonsCache)
            } else {
                scheduleUpdateCatalogRows()
            }
        }
    }
}

internal fun HomeViewModel.loadCustomCatalogTitlesPipeline() {
    viewModelScope.launch {
        layoutPreferenceDataStore.customCatalogTitles.collectLatest { titles ->
            if (titles == customCatalogTitles) return@collectLatest
            customCatalogTitles = titles
            scheduleUpdateCatalogRows()
        }
    }
}

internal fun HomeViewModel.observeTmdbSettingsPipeline() {
    viewModelScope.launch {
        tmdbSettingsDataStore.settings
            .collectLatest { settings ->
                val settingsChanged = currentTmdbSettings != settings
                val languageChanged = currentTmdbSettings.language != settings.language
                currentTmdbSettings = settings
                val tmdbEnabledForLayout = settings.enabled &&
                    (_uiState.value.homeLayout != HomeLayout.MODERN || settings.modernHomeEnabled)
                val enrichEnabled = tmdbEnabledForLayout || externalMetaPrefetchEnabled
                if (_uiState.value.heroEnrichmentEnabled != enrichEnabled) {
                    _uiState.update { it.copy(heroEnrichmentEnabled = enrichEnabled) }
                }
                if (languageChanged) {
                    // Allow re-enrichment with the updated TMDB metadata selection on next focus.
                    prefetchedTmdbIds.clear()
                    prefetchedExternalMetaIds.clear()
                    _enrichedPreviews.value = emptyMap()
                    _lastEnrichedPreview.value = null
                    clearEnrichmentFailures()
                }
                if (settingsChanged) {
                    scheduleUpdateCatalogRows()
                }
            }
    }
}

@OptIn(FlowPreview::class)
internal fun HomeViewModel.observeInstalledAddonsPipeline() {
    viewModelScope.launch {
        combine(
            addonRepository.getInstalledAddons(),
            addonRepository.installedAddonsLoaded,
            serverCatalog.addons
        ) { installed, installedLoaded, servers ->
            (installed.enabledAddons() + servers) to installedLoaded
        }
            .distinctUntilChanged()
            .collectLatest { (addons, installedLoaded) ->
                if (addons.isEmpty() && !installedLoaded) return@collectLatest
                addonsCache = addons
                loadAllCatalogsPipeline(addons, installedAddonsLoaded = installedLoaded)
            }
    }
}

internal suspend fun HomeViewModel.loadAllCatalogsPipeline(
    addons: List<Addon>,
    forceReload: Boolean = false,
    installedAddonsLoaded: Boolean = addonRepository.installedAddonsLoaded.value
) {
    val signature = buildHomeCatalogLoadSignature(addons)
    val hasActiveLoads = synchronized(activeCatalogLoadJobs) { activeCatalogLoadJobs.any { it.isActive } }
    if (!forceReload &&
        signature == activeCatalogLoadSignature &&
        (hasActiveLoads || hasAnyCatalogRows())
    ) {
        return
    }

    // currentHeroCatalogKeys is otherwise only filled by the layout preference
    // collector, a separate coroutine with no ordering guarantee against this
    // load. If it hasn't emitted yet, the hero-only catalogs are left out below
    // and the hero falls back to whichever catalog answered first. Read the
    // saved hero sources before loading so the hero only ever renders its own.
    currentHeroCatalogKeys = layoutPreferenceDataStore.heroCatalogSelections.first()

    activeCatalogLoadSignature = signature
    catalogsLoadInProgress = true
    if (forceReload) {
        catalogRepository.clearPrefetchedCatalogs()
    }
    startupFlushDeadlineJob?.cancel()
    startupFlushDeadlineJob = null
    startupFirstSuccessFlushJob?.cancel()
    startupFirstSuccessFlushJob = null
    startupFlushHold = false
    cancelPendingCatalogUpdate()
    clearHeldCatalogRowRefreshes()
    // A full load leaves every catalog fresh, so the next return to Home has nothing to do.
    lastHomeCatalogRefreshAtMs = android.os.SystemClock.elapsedRealtime()
    catalogLoadGeneration += 1
    val generation = catalogLoadGeneration
    cancelInFlightCatalogLoads()
    pendingCatalogLoads = 0

    // On reload (not first load), keep existing UI data visible while new
    // catalogs load in the background to avoid a flash of empty content.
    val isReload = _uiState.value.catalogRows.isNotEmpty() || _uiState.value.homeRows.isNotEmpty()
    if (!isReload) {
        hasPublishedInitialModernPresentation = false
        _uiState.update { it.copy(isLoading = true, error = null, installedAddonsCount = addons.size) }
        synchronized(catalogStateLock) {
            catalogOrder.clear()
        }
        clearCatalogData()
    } else {
        _uiState.update { it.copy(error = null, installedAddonsCount = addons.size) }
    }
    posterStatusReconcileJob?.cancel()
    reconcilePosterStatusObserversPipeline(emptyList())
    _fullCatalogRows.value = emptyList()
    hasRenderedFirstCatalog = false
    firstCatalogRenderPending = false
    catalogUpdateComputing = false
    catalogUpdateDirty = false
    catalogUpdateDirtyImmediate = false
    trailerPreviewLoadingIds.clear()
    trailerPreviewNegativeCache.clear()
    trailerPreviewUrlsState.clear()
    trailerPreviewAudioUrlsState.clear()
    trailerPreviewYoutubeKeys.clear()
    activeTrailerPreviewItemId = null
    trailerPreviewRequestVersion = 0L
    prefetchedExternalMetaIds.clear()
    externalMetaPrefetchInFlightIds.clear()
    externalMetaPrefetchJob?.cancel()
    pendingExternalMetaPrefetchItemId = null
    prefetchedTmdbIds.clear()
    tmdbEnrichFocusJob?.cancel()
    pendingTmdbEnrichItemId = null
    clearEnrichmentFailures()
    lastHeroEnrichmentSignature = null
    lastHeroEnrichedItems = emptyList()
    heroItemOrder = emptyList()

    try {
        if (addons.isEmpty()) {
            catalogsLoadInProgress = false
            if (installedAddonsLoaded) {
                _uiState.update { it.copy(isLoading = false, error = appContext.getString(R.string.home_empty_no_sources_title)) }
            }
            return
        }

        rebuildCatalogOrder(addons)

        // Hero has its own catalog sources (heroCatalogKeys) configured
        // independently in Layout Settings.  When the user has explicitly
        // selected hero catalogs, load those even if they are disabled from
        // home rows.  When no hero catalogs are selected, the hero simply
        // piggybacks on whatever home catalogs are loaded — if none are
        // loaded, the hero has no data and won't render.
        val heroCatalogSet = currentHeroCatalogKeys.toSet()
        val hasHeroSelections = heroCatalogSet.isNotEmpty()

        if (isCatalogOrderEmpty() && !hasHeroSelections) {
            catalogsLoadInProgress = false
            if (installedAddonsLoaded) {
                _uiState.update { it.copy(isLoading = false, error = appContext.getString(R.string.home_error_no_catalog_addons)) }
            }
            return
        }

        val (catalogsToLoad, heroOnlyCatalogs) = collectHomeCatalogsToLoad(
            addons = addons,
            disabledHomeCatalogKeys = disabledHomeCatalogKeys,
            heroCatalogKeys = heroCatalogSet
        )

        val allCatalogsToLoad = catalogsToLoad + heroOnlyCatalogs
        if (allCatalogsToLoad.isEmpty()) {
            // No home catalogs and no hero catalogs to load —
            // but collections may still exist to render.
            catalogsLoadInProgress = false
            if (hasCatalogOrderEntries()) {
                scheduleUpdateCatalogRows()
            } else if (installedAddonsLoaded) {
                _uiState.update { it.copy(isLoading = false, error = appContext.getString(R.string.home_error_no_catalog_addons)) }
            }
            return
        }

        // ── Lazy loading: split into eager and deferred ──
        val heroOnlyKeys = heroOnlyCatalogs.map { (addon, catalog) ->
            catalogKey(addonId = addon.id, type = catalog.apiType, catalogId = catalog.id)
        }.toSet()

        // Build display title helper (respects custom titles)
        val titlesSnapshot = customCatalogTitles
        val showTypeSuffix = _uiState.value.catalogTypeSuffixEnabled
        val strTypeMovie = appContext.getString(R.string.type_movie)
        val strTypeSeries = appContext.getString(R.string.type_series)
        fun displayTitle(addon: Addon, catalog: CatalogDescriptor): String {
            val key = catalogKey(addonId = addon.id, type = catalog.apiType, catalogId = catalog.id)
            val custom = titlesSnapshot[key]
            val baseName = if (!custom.isNullOrBlank()) custom else catalog.name
            val catalogName = baseName.replaceFirstChar { it.uppercase() }
            if (!showTypeSuffix) return catalogName
            val typeLabel = when (catalog.apiType.lowercase()) {
                "movie" -> strTypeMovie.ifBlank { catalog.apiType.replaceFirstChar { it.uppercase() } }
                "series" -> strTypeSeries.ifBlank { catalog.apiType.replaceFirstChar { it.uppercase() } }
                else -> catalog.apiType.replaceFirstChar { it.uppercase() }
            }
            return "$catalogName - $typeLabel"
        }

        // Determine which home catalogs to load eagerly vs lazily.
        // Grid layout loads all catalogs eagerly since it doesn't support
        // placeholder shimmer rows — all content must be available upfront.
        // Wait for layout preferences if not yet ready, to avoid wrong eager/lazy split.
        if (!_uiState.value.layoutPreferencesReady) {
            _uiState.first { it.layoutPreferencesReady }
        }
        if (generation != catalogLoadGeneration) return
        val currentHomeLayout = _uiState.value.homeLayout
        val isGridLayout = currentHomeLayout == HomeLayout.GRID
        val (eagerHomeCatalogs, lazyHomeCatalogs) = splitEagerHomeCatalogs(
            catalogsToLoad = catalogsToLoad,
            heroCatalogKeys = heroCatalogSet,
            homeLayout = currentHomeLayout,
            eagerCount = eagerCatalogLoadCount
        )

        // Build placeholder descriptors for lazy catalogs
        synchronized(catalogStateLock) {
            pendingLazyCatalogs.clear()
            placeholderDescriptors.clear()
        }
        lazyLoadRequestedKeys.clear()

        (eagerHomeCatalogs + lazyHomeCatalogs).forEach { (addon, catalog) ->
            val key = catalogKey(addonId = addon.id, type = catalog.apiType, catalogId = catalog.id)
            synchronized(catalogStateLock) {
                placeholderDescriptors.add(
                    HomeViewModel.PlaceholderDescriptor(
                        catalogKey = key,
                        addonId = addon.id,
                        addonName = addon.displayName,
                        addonBaseUrl = addon.baseUrl,
                        catalogId = catalog.id,
                        catalogName = catalog.name,
                        apiType = catalog.apiType,
                        displayTitle = displayTitle(addon, catalog)
                    )
                )
            }
        }

        lazyHomeCatalogs.forEach { (addon, catalog) ->
            val key = catalogKey(addonId = addon.id, type = catalog.apiType, catalogId = catalog.id)
            synchronized(catalogStateLock) {
                pendingLazyCatalogs[key] = addon to catalog
            }
        }

        Log.d(HomeViewModel.TAG,
            "Lazy loading: eager=${eagerHomeCatalogs.size} lazy=${lazyHomeCatalogs.size}"
        )

        val eagerCatalogs = eagerHomeCatalogs + heroOnlyCatalogs
        val shouldHoldStartupFlush = !isReload && !forceReload && !isGridLayout && eagerCatalogs.isNotEmpty()
        startupFlushHold = shouldHoldStartupFlush
        pendingCatalogLoads += eagerCatalogs.size
        eagerCatalogs.forEach { (addon, catalog) ->
            val key = catalogKey(addonId = addon.id, type = catalog.apiType, catalogId = catalog.id)
            loadCatalogPipeline(
                addon = addon,
                catalog = catalog,
                generation = generation,
                bypassPrefetch = forceReload,
                isHeroOnly = key in heroOnlyKeys
            )
        }

        if (!shouldHoldStartupFlush && pendingCatalogLoads > 0) {
            // Immediately schedule an update so placeholder rows appear in the UI
            // while catalogs are still loading.
            scheduleUpdateCatalogRows()
        }

        // Safety deadline: if catalogs trickle in slowly (e.g., slow addons),
        // release the startup hold and ensure the user sees whatever content is
        // available within a reasonable window, even if not all catalogs have completed yet.
        if (shouldHoldStartupFlush && startupFlushHold) {
            startupFlushDeadlineJob = viewModelScope.launch {
                delay(HomeViewModel.STARTUP_FLUSH_DEADLINE_MS)
                if (generation != catalogLoadGeneration) return@launch
                releaseStartupFlushHoldAndFlush(reason = "safety deadline", fromDeadline = true)
            }
        }
    } catch (e: CancellationException) {
        if (generation == catalogLoadGeneration && pendingCatalogLoads == 0) {
            catalogsLoadInProgress = false
        }
        throw e
    } catch (e: Exception) {
        startupFlushHold = false
        startupFlushDeadlineJob?.cancel()
        startupFlushDeadlineJob = null
        startupFirstSuccessFlushJob?.cancel()
        startupFirstSuccessFlushJob = null
        catalogsLoadInProgress = false
        _uiState.update { it.copy(isLoading = false, error = e.message) }
    }
}

internal fun HomeViewModel.releaseStartupFlushHoldAndFlush(
    reason: String,
    fromDeadline: Boolean = false,
    fromFirstSuccessWindow: Boolean = false
) {
    val wasHolding = startupFlushHold
    startupFlushHold = false
    if (!fromDeadline) {
        startupFlushDeadlineJob?.cancel()
    }
    startupFlushDeadlineJob = null
    if (!fromFirstSuccessWindow) {
        startupFirstSuccessFlushJob?.cancel()
    }
    startupFirstSuccessFlushJob = null
    if (pendingCatalogLoads > 0 && wasHolding) {
        Log.d(HomeViewModel.TAG, "Startup flush ($reason): pending=$pendingCatalogLoads — forcing UI update")
        scheduleUpdateCatalogRows(immediate = true)
    }
}

/**
 * Additively loads hero-selected catalogs that are not already in [catalogsMap].
 * Unlike [loadAllCatalogsPipeline] this does NOT clear existing state — it only
 * fills in missing hero catalog data so the hero section can render.
 *
 * Called from the presentation pipeline when [currentHeroCatalogKeys] arrives
 * after the initial catalog load (the layout-preferences collector runs
 * independently of the load and can emit after it starts).
 */
internal fun HomeViewModel.loadHeroCatalogsPipeline() {
    val heroCatalogKeys = currentHeroCatalogKeys
    if (heroCatalogKeys.isEmpty() || addonsCache.isEmpty()) return

    val heroCatalogSet = heroCatalogKeys.toSet()
    val alreadyLoadedKeys = snapshotCatalogKeys()
    val missingHeroKeys = heroCatalogSet - alreadyLoadedKeys
    if (missingHeroKeys.isEmpty()) {
        // All hero catalogs already loaded — just refresh presentation
        scheduleUpdateCatalogRows()
        return
    }

    val heroToLoad = addonsCache.flatMap { addon ->
        addon.catalogs
            .filter { catalog ->
                val key = catalogKey(addonId = addon.id, type = catalog.apiType, catalogId = catalog.id)
                key in missingHeroKeys &&
                    catalog.isHomeRequestEligible()
            }
            .map { catalog -> addon to catalog }
    }

    if (heroToLoad.isEmpty()) {
        scheduleUpdateCatalogRows()
        return
    }

    val generation = catalogLoadGeneration
    pendingCatalogLoads += heroToLoad.size
    heroToLoad.forEach { (addon, catalog) ->
        val isHomeRow = catalog.shouldShowOnHome() && !isHomeCatalogDisabled(
            disabledHomeCatalogKeys = disabledHomeCatalogKeys,
            addonBaseUrl = addon.baseUrl,
            addonId = addon.id,
            type = catalog.apiType,
            catalogId = catalog.id,
            catalogName = catalog.name
        )
        loadCatalogPipeline(addon, catalog, generation, isHeroOnly = !isHomeRow)
    }
}

internal fun HomeViewModel.loadCatalogPipeline(
    addon: Addon,
    catalog: CatalogDescriptor,
    generation: Long,
    /** True only for the ON_RESUME refresh, where a row already on screen must be merged into. */
    isRefresh: Boolean = false,
    requestedByUser: Boolean = false,
    forceReplace: Boolean = false,
    bypassPrefetch: Boolean = false,
    isHeroOnly: Boolean = false
) {
    val startedProfileId = profileManager.activeProfileId.value
    val key = catalogKey(
        addonId = addon.id,
        type = catalog.apiType,
        catalogId = catalog.id
    )
    val loadJob = viewModelScope.launch {
        var hasCountedCompletion = false
        val currentJob = coroutineContext[Job]
        if (currentJob != null) {
            synchronized(catalogStateLock) {
                inFlightCatalogLoadJobsByKey.getOrPut(key) { mutableSetOf() }.add(currentJob)
            }
        }
        try {
            catalogLoadSemaphore.withPermit {
                if (generation != catalogLoadGeneration) return@withPermit
                val supportsSkip = catalog.supportsExtra("skip")
                val skipStep = catalog.skipStep()
                Log.d(
                    HomeViewModel.TAG,
                    "Loading home catalog addonId=${addon.id} addonName=${addon.name} type=${catalog.apiType} catalogId=${catalog.id} catalogName=${catalog.name} supportsSkip=$supportsSkip skipStep=$skipStep"
                )
                catalogRepository.getCatalog(
                    addonBaseUrl = addon.baseUrl,
                    addonId = addon.id,
                    addonName = addon.displayName,
                    catalogId = catalog.id,
                    catalogName = catalog.name,
                    type = catalog.apiType,
                    skip = 0,
                    skipStep = skipStep,
                    extraArgs = catalog.requiredExtraDefaults(),
                    supportsSkip = supportsSkip,
                    bypassPrefetch = bypassPrefetch || isRefresh
                ).collect { result ->
                    if (generation != catalogLoadGeneration) return@collect
                    when (result) {
                        is NetworkResult.Success -> {
                            val previousRow = if (isRefresh) readCatalogRow(key) else null
                            if (!isRefresh || !mergeRefreshedCatalogRow(key, result.data, requestedByUser, forceReplace)) {
                                replaceCatalogRow(key, result.data)
                            }
                            val rowChanged = !isRefresh || readCatalogRow(key) !== previousRow
                            if (rowChanged) {
                                // Trigger MDBList batch for newly loaded catalog data.
                                onCatalogRowItemsChanged(key)
                            }
                            // Remove placeholder descriptor now that real data is available
                            synchronized(catalogStateLock) {
                                placeholderDescriptors.removeAll { it.catalogKey == key }
                            }
                            if (!hasCountedCompletion) {
                                pendingCatalogLoads = (pendingCatalogLoads - 1).coerceAtLeast(0)
                                hasCountedCompletion = true
                            }
                            Log.d(
                                HomeViewModel.TAG,
                                "Home catalog loaded addonId=${addon.id} type=${catalog.apiType} catalogId=${catalog.id} items=${result.data.items.size} pending=$pendingCatalogLoads"
                            )
                            val wasHolding = startupFlushHold
                            if (pendingCatalogLoads == 0) {
                                catalogsLoadInProgress = false
                                startupFlushHold = false
                                startupFlushDeadlineJob?.cancel()
                                startupFlushDeadlineJob = null
                                startupFirstSuccessFlushJob?.cancel()
                                startupFirstSuccessFlushJob = null
                            }
                            if (isRefresh && !rowChanged && !wasHolding) {
                                return@collect
                            }
                            // Batch updates: flush immediately when all eager catalogs
                            // finish, hold until a bounded window after the first non-empty
                            // success during cold start, and schedule throttled progressive
                            // updates once the hold is inactive.
                            if (pendingCatalogLoads == 0) {
                                scheduleUpdateCatalogRows()
                            } else if (startupFlushHold) {
                                if (result.data.items.isNotEmpty() && startupFirstSuccessFlushJob == null) {
                                    startupFirstSuccessFlushJob = viewModelScope.launch {
                                        delay(HomeViewModel.STARTUP_FLUSH_FIRST_SUCCESS_WINDOW_MS)
                                        if (generation != catalogLoadGeneration) return@launch
                                        releaseStartupFlushHoldAndFlush(
                                            reason = "first-success window",
                                            fromFirstSuccessWindow = true
                                        )
                                    }
                                }
                            } else {
                                scheduleUpdateCatalogRows()
                            }
                        }
                        is NetworkResult.Error -> {
                            // Remove placeholder on error so it doesn't show forever
                            synchronized(catalogStateLock) {
                                placeholderDescriptors.removeAll { it.catalogKey == key }
                            }
                            if (!hasCountedCompletion) {
                                pendingCatalogLoads = (pendingCatalogLoads - 1).coerceAtLeast(0)
                                hasCountedCompletion = true
                            }
                            Log.w(
                                HomeViewModel.TAG,
                                "Home catalog failed addonId=${addon.id} type=${catalog.apiType} catalogId=${catalog.id} code=${result.code} message=${result.message}"
                            )
                            if (pendingCatalogLoads == 0) {
                                catalogsLoadInProgress = false
                                startupFlushHold = false
                                startupFlushDeadlineJob?.cancel()
                                startupFlushDeadlineJob = null
                                startupFirstSuccessFlushJob?.cancel()
                                startupFirstSuccessFlushJob = null
                            }
                            // Same batching logic as success path.
                            if (pendingCatalogLoads == 0 || !startupFlushHold) {
                                scheduleUpdateCatalogRows()
                            }
                        }
                        NetworkResult.Loading -> {
                            /* Handled by individual row */
                        }
                    }
                }
            }
        } finally {
            val reQueueLazy = synchronized(catalogStateLock) {
                if (currentJob != null) {
                    val jobs = inFlightCatalogLoadJobsByKey[key]
                    if (jobs != null) {
                        jobs.remove(currentJob)
                        if (jobs.isEmpty()) inFlightCatalogLoadJobsByKey.remove(key)
                    }
                }
                if (!hasCountedCompletion && generation == catalogLoadGeneration) {
                    val otherLoadInFlight = inFlightCatalogLoadJobsByKey[key]?.any { it.isActive } == true
                    val canReQueue = coroutineContext.isActive &&
                        !isRefresh &&
                        !isHeroOnly &&
                        profileManager.activeProfileId.value == startedProfileId &&
                        _uiState.value.homeLayout != HomeLayout.GRID &&
                        key !in catalogsMap &&
                        !otherLoadInFlight &&
                        placeholderDescriptors.any { it.catalogKey == key }
                    if (canReQueue) {
                        pendingLazyCatalogs[key] = addon to catalog
                    } else if (!otherLoadInFlight) {
                        placeholderDescriptors.removeAll { it.catalogKey == key }
                    }
                    canReQueue
                } else {
                    false
                }
            }
            if (!hasCountedCompletion && generation == catalogLoadGeneration) {
                if (reQueueLazy) {
                    lazyLoadRequestedKeys.remove(key)
                }
                pendingCatalogLoads = (pendingCatalogLoads - 1).coerceAtLeast(0)
                hasCountedCompletion = true
                if (pendingCatalogLoads == 0) {
                    catalogsLoadInProgress = false
                    startupFlushHold = false
                    startupFlushDeadlineJob?.cancel()
                    startupFlushDeadlineJob = null
                    startupFirstSuccessFlushJob?.cancel()
                    startupFirstSuccessFlushJob = null
                    scheduleUpdateCatalogRows()
                } else if (!startupFlushHold) {
                    scheduleUpdateCatalogRows()
                }
            }
        }
    }
    registerCatalogLoadJob(loadJob)
}

internal fun HomeViewModel.loadMoreCatalogItemsPipeline(catalogId: String, addonId: String, type: String) {
    val key = catalogKey(addonId = addonId, type = type, catalogId = catalogId)
    val currentRow = readCatalogRow(key)

    if (currentRow == null) {
        return
    }

    if (currentRow.isLoading || !currentRow.hasMore) {
        return
    }
    if (key in _loadingCatalogs.value) {
        return
    }

    updateCatalogRow(key) { it.copy(isLoading = true) }
    _loadingCatalogs.update { it + key }

    viewModelScope.launch {
        val addon = addonsCache.find { it.id == addonId }
        if (addon == null) {
            return@launch
        }

        val nextSkip = currentRow.nextCatalogSkip()
        // Keep the extras the row was loaded with (e.g. a required genre default);
        // the next offset is passed as `skip`.
        val extraArgs = currentRow.extraArgs.filterKeys { !it.equals("skip", ignoreCase = true) }
        catalogRepository.getCatalog(
            addonBaseUrl = addon.baseUrl,
            addonId = addon.id,
            addonName = addon.displayName,
            catalogId = catalogId,
            catalogName = currentRow.catalogName,
            type = currentRow.apiType,
            skip = nextSkip,
            skipStep = currentRow.skipStep,
            extraArgs = extraArgs,
            supportsSkip = currentRow.supportsSkip
        ).collect { result ->
            when (result) {
                is NetworkResult.Success -> {
                    updateCatalogRow(key) { latestRow ->
                        val mergedRow = latestRow.mergeCatalogPage(result.data)
                        mergedRow
                    }
                    _loadingCatalogs.update { it - key }
                    scheduleUpdateCatalogRows()
                    onCatalogRowItemsChanged(key)
                }
                is NetworkResult.Error -> {
                    updateCatalogRow(key) { it.copy(isLoading = false) }
                    _loadingCatalogs.update { it - key }
                    scheduleUpdateCatalogRows()
                }
                NetworkResult.Loading -> { }
            }
        }
    }
}

internal suspend fun HomeViewModel.updateCatalogRowsPipeline() {
    val (orderedKeys, catalogSnapshot) = snapshotCatalogState()
    val collectionsSnapshot = collectionsCache.associateBy { "collection_${it.id}" }
    val heroCatalogKeys = currentHeroCatalogKeys
    val currentLayout = _uiState.value.homeLayout
    val currentGridItems = _uiState.value.gridItems
    val heroSectionEnabled = _uiState.value.heroSectionEnabled
    val hideUnreleased = _uiState.value.hideUnreleasedContent
    val titlesSnapshot = customCatalogTitles

    val (displayRows, baseHeroItems, baseGridItems, fullRowsFiltered) = withContext(catalogUpdateComputeDispatcher) {
        val rawRows = orderedKeys.mapNotNull { key ->
            val row = catalogSnapshot[key] ?: return@mapNotNull null
            val custom = titlesSnapshot[key]
            if (!custom.isNullOrBlank()) row.copy(catalogName = custom) else row
        }
        val orderedRows = if (hideUnreleased) {
            val today = LocalDate.now()
            rawRows.map { it.filterReleasedItems(today) }
        } else {
            rawRows
        }
        val selectedHeroCatalogSet = heroCatalogKeys.toSet()
        val orderedKeySet = orderedKeys.toSet()
        val selectedHeroRows = if (selectedHeroCatalogSet.isNotEmpty()) {
            // Include hero catalogs from ordered rows
            val fromOrdered = orderedRows.filter { row ->
                val key = row.legacyKey()
                key in selectedHeroCatalogSet
            }
            // Also include hero catalogs loaded but not in catalog order
            // (e.g., catalogs disabled from home rows but selected for hero)
            val heroOnlyRows = selectedHeroCatalogSet
                .filter { it !in orderedKeySet }
                .mapNotNull { catalogSnapshot[it] }
            val heroOnlyFiltered = if (hideUnreleased) {
                val today = LocalDate.now()
                heroOnlyRows.map { it.filterReleasedItems(today) }
            } else {
                heroOnlyRows
            }
            fromOrdered + heroOnlyFiltered
        } else {
            emptyList()
        }
        fun stableHeroCandidates(row: CatalogRow, candidates: kotlin.collections.Collection<MetaPreview>): List<MetaPreview> {
            return candidates.sortedWith(
                compareBy<MetaPreview> { stableHeroSortKey(row, it) }
                    .thenBy { it.id }
            )
        }
        fun slotShuffled(rows: List<CatalogRow>, filter: (MetaPreview) -> Boolean, currentOrder: List<String>): List<MetaPreview> {
            val totalCatalogs = rows.size.coerceAtLeast(1)
            val baseSlot = 7 / totalCatalogs
            val remainder = 7 % totalCatalogs
            val seen = mutableSetOf<String>()
            val result = mutableListOf<MetaPreview>()
            rows.forEachIndexed { index, row ->
                val slot = baseSlot + if (index < remainder) 1 else 0
                val existing = currentOrder.filter { id -> row.items.any { it.id == id } }
                val byId = row.items.filter(filter).associateBy { it.id }
                val ordered = existing.mapNotNull { byId[it] }
                val new = stableHeroCandidates(
                    row = row,
                    candidates = byId.values.filter { it.id !in existing }
                )
                // Filter out duplicates but keep taking until slot is filled
                val unique = (ordered + new).filter { seen.add(it.id) }
                result += unique.take(slot)
            }
            return result
        }

        val currentHeroOrder = heroItemOrder

        val heroItemsFromSelectedCatalogs = slotShuffled(
            selectedHeroRows, { it.hasHeroArtwork() }, currentHeroOrder
        )
        val fallbackHeroItemsFromSelectedCatalogs = slotShuffled(
            selectedHeroRows, { true }, currentHeroOrder
        )
        // When orderedRows is empty (all catalogs disabled), include any
        // hero-only loaded catalogs as fallback hero sources.
        val allHeroFallbackRows = if (orderedRows.isNotEmpty()) {
            orderedRows
        } else {
            val nonOrderedRows = catalogSnapshot.keys
                .filter { it !in orderedKeySet }
                .mapNotNull { catalogSnapshot[it] }
            if (hideUnreleased) {
                val today = LocalDate.now()
                nonOrderedRows.map { it.filterReleasedItems(today) }
            } else {
                nonOrderedRows
            }
        }
        val fallbackHeroItemsWithArtwork = slotShuffled(
            allHeroFallbackRows, { it.hasHeroArtwork() }, currentHeroOrder
        )

        val computedHeroItems = when {
            heroItemsFromSelectedCatalogs.isNotEmpty() -> heroItemsFromSelectedCatalogs
            fallbackHeroItemsFromSelectedCatalogs.isNotEmpty() -> fallbackHeroItemsFromSelectedCatalogs
            selectedHeroCatalogSet.isNotEmpty() -> emptyList()
            fallbackHeroItemsWithArtwork.isNotEmpty() -> fallbackHeroItemsWithArtwork
            else -> emptyList()
        }

        val computedDisplayRows = orderedRows.map { row ->
            val shouldKeepFullRowInModern = currentLayout == HomeLayout.MODERN
            val gridTruncateLimit = 24
            if (row.items.size > gridTruncateLimit && !shouldKeepFullRowInModern) {
                val key = row.legacyKey()
                val cachedEntry = getTruncatedRowCacheEntry(key)
                if (cachedEntry != null && cachedEntry.sourceRow === row) {
                    cachedEntry.truncatedRow
                } else {
                    val truncatedRow = row.copy(
                        items = row.items.take(gridTruncateLimit),
                        hasMore = true
                    )
                    putTruncatedRowCacheEntry(
                        key,
                        HomeViewModel.TruncatedRowCacheEntry(
                            sourceRow = row,
                            truncatedRow = truncatedRow
                        )
                    )
                    truncatedRow
                }
            } else {
                val key = row.legacyKey()
                removeTruncatedRowCacheEntry(key)
                row
            }
        }

        CatalogUpdateResult(computedDisplayRows, computedHeroItems, emptyList(), orderedRows)
    }

    _fullCatalogRows.update { rows ->
        if (rows == fullRowsFiltered) rows else fullRowsFiltered
    }

    heroItemOrder = baseHeroItems.map { it.id }

    val (computedHomeRows, nextGridItems) = withContext(catalogUpdateComputeDispatcher) {
        val computedHomeRows = buildList {
            val displayRowsByKey = displayRows.associateBy { it.legacyKey() }
            // Build a lookup of placeholder descriptors by key for lazy catalogs
            val placeholdersByKey = synchronized(catalogStateLock) {
                placeholderDescriptors.associateBy { it.catalogKey }
            }
            val addedCollectionIds = mutableSetOf<String>()
            collectionsCache.forEach { collection ->
                val key = "collection_${collection.id}"
            if (collection.pinToTop && key !in disabledHomeCatalogKeys && addedCollectionIds.add(collection.id)) {
                add(HomeRow.CollectionRow(collection))
            }
        }
        for (key in orderedKeys) {
            if (key in disabledHomeCatalogKeys) continue
            val collectionEntry = collectionsSnapshot[key]
            if (collectionEntry != null) {
                if (!collectionEntry.pinToTop && addedCollectionIds.add(collectionEntry.id)) {
                    add(HomeRow.CollectionRow(collectionEntry))
                }
            } else {
                    val catalogRow = displayRowsByKey[key]
                    if (catalogRow != null && catalogRow.items.isNotEmpty()) {
                        add(HomeRow.Catalog(catalogRow))
                    } else {
                        val placeholder = placeholdersByKey[key]
                        if (placeholder != null) {
                        if (currentLayout == HomeLayout.MODERN) {
                            add(HomeRow.PlaceholderCatalog(
                                catalogKey = placeholder.catalogKey,
                                stableCatalogKey = catalogRowStableKey(
                                    placeholder.addonId,
                                    placeholder.addonBaseUrl,
                                    placeholder.apiType,
                                    placeholder.catalogId
                                ),
                                addonId = placeholder.addonId,
                                addonName = placeholder.addonName,
                                addonBaseUrl = placeholder.addonBaseUrl,
                                catalogId = placeholder.catalogId,
                                catalogName = placeholder.catalogName,
                                apiType = placeholder.apiType,
                                displayTitle = placeholder.displayTitle
                            ))
                        } else {
                            val fakeItems = (0 until 8).map { i ->
                                MetaPreview(
                                    id = "__placeholder_${placeholder.catalogKey}_$i",
                                    type = com.nuvio.tv.domain.model.ContentType.fromString(placeholder.apiType),
                                    rawType = placeholder.apiType,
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
                            add(HomeRow.Catalog(CatalogRow(
                                addonId = placeholder.addonId,
                                addonName = placeholder.addonName,
                                addonBaseUrl = placeholder.addonBaseUrl,
                                catalogId = placeholder.catalogId,
                                catalogName = placeholder.catalogName,
                                type = com.nuvio.tv.domain.model.ContentType.fromString(placeholder.apiType),
                                rawType = placeholder.apiType,
                                items = fakeItems,
                                isLoading = true,
                                hasMore = false
                            )))
                        }
                    }
                }
            }
        }
    }

    val nextGridItems = if (currentLayout == HomeLayout.GRID) {
        val posterCardWidthDp = _uiState.value.posterCardWidthDp
        val rowCount = if (posterCardWidthDp <= 104) 2 else 3
        // Provide generous upper bound of items — the Composable layer will trim
        // based on the actual column count from GridCells.Adaptive layout info.
        // We use 8 as safe max columns (widest known config) to avoid cutting too early.
        val safeMaxColumns = 8
        val maxDisplaySlots = safeMaxColumns * rowCount
        buildList {
            if (heroSectionEnabled && baseHeroItems.isNotEmpty()) {
                add(GridItem.Hero(baseHeroItems))
            }
            computedHomeRows.forEach { homeRow ->
                when (homeRow) {
                    is HomeRow.Catalog -> {
                        val row = homeRow.row
                        val isPlaceholderRow = row.isLoading &&
                            row.items.firstOrNull()?.id?.startsWith("__placeholder_") == true
                        if (row.items.isNotEmpty() && !isPlaceholderRow) {
                            add(GridItem.SectionDivider(
                                catalogName = row.catalogName,
                                catalogId = row.catalogId,
                                addonBaseUrl = row.addonBaseUrl,
                                addonId = row.addonId,
                                type = row.apiType
                            ))
                            // Show "See All" if there are more items than fit in the
                            // displayed rows, or the API indicates more pages exist.
                            val showSeeAll = row.hasMore || row.items.size > maxDisplaySlots
                            val rawMax = if (showSeeAll) maxDisplaySlots - 1 else maxDisplaySlots
                            val displayItems = row.items.take(rawMax)
                            displayItems.forEach { item ->
                                add(GridItem.Content(
                                    item = item,
                                    addonBaseUrl = row.addonBaseUrl,
                                    catalogId = row.catalogId,
                                    catalogName = row.catalogName,
                                    addonId = row.addonId
                                ))
                            }
                            if (showSeeAll) {
                                add(GridItem.SeeAll(
                                    catalogId = row.catalogId,
                                    addonId = row.addonId,
                                    addonBaseUrl = row.addonBaseUrl,
                                    type = row.apiType
                                ))
                            }
                        }
                    }
                    is HomeRow.CollectionRow -> {
                        val col = homeRow.collection
                        add(GridItem.CollectionHeader(
                            collectionId = col.id,
                            title = col.title
                        ))
                        col.folders.forEach { folder ->
                            add(GridItem.CollectionFolder(
                                collectionId = col.id,
                                collectionTitle = col.title,
                                focusGlowEnabled = col.focusGlowEnabled,
                                folder = folder
                            ))
                        }
                    }
                    is HomeRow.PlaceholderCatalog -> {
                        // Grid layout: skip placeholders (grid loads all at once)
                    }
                }
            }
        }.let { replaceGridHeroItemsPipeline(it, baseHeroItems) }
    } else {
        currentGridItems
    }

        computedHomeRows to nextGridItems
    }

    // Clear any stale error when content is now available (e.g., hero
    // catalogs loaded after the initial startup race set an error).
    val hasContent = computedHomeRows.isNotEmpty() || baseHeroItems.isNotEmpty() || displayRows.isNotEmpty()

    val tmdbSettings = currentTmdbSettings
    val tmdbEnabledForCurrentLayout = tmdbSettings.enabled &&
        (currentLayout != HomeLayout.MODERN || tmdbSettings.modernHomeEnabled)
    val shouldUseEnrichedHeroItems = tmdbEnabledForCurrentLayout &&
        (tmdbSettings.useArtwork || tmdbSettings.useBasicInfo || tmdbSettings.useDetails)

    val enrichmentSignature = if (shouldUseEnrichedHeroItems && baseHeroItems.isNotEmpty()) {
        heroEnrichmentSignaturePipeline(baseHeroItems, tmdbSettings)
    } else {
        null
    }
    val hasCachedEnrichedHero = enrichmentSignature != null &&
        lastHeroEnrichmentSignature == enrichmentSignature
    val resolvedHeroItems = if (hasCachedEnrichedHero) lastHeroEnrichedItems else baseHeroItems
    val resolvedGridItems = if (hasCachedEnrichedHero && currentLayout == HomeLayout.GRID) {
        replaceGridHeroItemsPipeline(nextGridItems, resolvedHeroItems)
    } else {
        nextGridItems
    }

    _uiState.update { state ->
        state.copy(
            catalogRows = if (state.catalogRows == displayRows) state.catalogRows else displayRows,
            heroItems = if (state.heroItems == resolvedHeroItems) state.heroItems else resolvedHeroItems,
            gridItems = if (state.gridItems == resolvedGridItems) state.gridItems else resolvedGridItems,
            homeRows = if (state.homeRows == computedHomeRows) state.homeRows else computedHomeRows,
            isLoading = if (catalogsLoadInProgress && pendingCatalogLoads == 0) state.isLoading else false,
            error = if (hasContent) null else state.error
        )
    }

    if (enrichmentSignature != null) {
        heroEnrichmentJob?.cancel()
        if (!hasCachedEnrichedHero) {
            heroEnrichmentJob = viewModelScope.launch {
                val enrichedItems = enrichHeroItemsPipeline(baseHeroItems, tmdbSettings)
                lastHeroEnrichmentSignature = enrichmentSignature
                lastHeroEnrichedItems = enrichedItems
                _uiState.update { state ->
                    state.copy(
                        heroItems = if (state.heroItems == enrichedItems) state.heroItems else enrichedItems,
                        gridItems = if (currentLayout == HomeLayout.GRID) {
                            val enrichedGrid = replaceGridHeroItemsPipeline(state.gridItems, enrichedItems)
                            if (state.gridItems == enrichedGrid) state.gridItems else enrichedGrid
                        } else state.gridItems
                    )
                }
            }
        }
    } else {
        heroEnrichmentJob?.cancel()
        lastHeroEnrichmentSignature = null
        lastHeroEnrichedItems = emptyList()
        heroItemOrder = emptyList()
    }

    schedulePosterStatusReconcilePipeline(displayRows)
}

private fun stableHeroSortKey(
    row: CatalogRow,
    item: MetaPreview
): Int {
    return "${row.addonId}|${row.apiType}|${row.catalogId}|${item.id}".hashCode()
}

internal fun HomeViewModel.schedulePosterStatusReconcilePipeline(rows: List<CatalogRow>) {
    posterStatusReconcileJob?.cancel()
    if (rows.isEmpty()) {
        reconcilePosterStatusObserversPipeline(rows)
        return
    }
    posterStatusReconcileJob = viewModelScope.launch {
        delay(500)
        reconcilePosterStatusObserversPipeline(rows)
    }
}

private fun extractPosterStatusItemKeys(
    rows: List<CatalogRow>
): Pair<Map<String, String>, Map<String, String>> {
    val allMovieItemsByKey = linkedMapOf<String, String>()
    val allSeriesItemsByKey = linkedMapOf<String, String>()
    for (row in rows) {
        for (item in row.items) {
            val key = homeItemStatusKey(item.id, item.apiType)
            if (!isSeriesLikeType(item.apiType)) {
                if (key !in allMovieItemsByKey) {
                    allMovieItemsByKey[key] = item.id
                }
            }
            if (item.apiType.equals("series", ignoreCase = true) || item.apiType.equals("tv", ignoreCase = true)) {
                if (key !in allSeriesItemsByKey) {
                    allSeriesItemsByKey[key] = item.id
                }
            }
        }
    }
    return allMovieItemsByKey to allSeriesItemsByKey
}

internal fun HomeViewModel.reconcilePosterStatusObserversPipeline(
    rows: List<CatalogRow>,
    precomputedKeys: Pair<Map<String, String>, Map<String, String>>? = null
) {
    // Movies and every other one-video type (an add-on's "youtube", say) are watched as a whole.
    val (allMovieItemsByKey, allSeriesItemsByKey) = precomputedKeys ?: extractPosterStatusItemKeys(rows)
    val desiredMovieKeys = allMovieItemsByKey.keys

    if (desiredMovieKeys != lastMovieWatchedItemKeys) {
        lastMovieWatchedItemKeys = desiredMovieKeys
        movieWatchedObserverJobs.values.forEach { it.cancel() }
        movieWatchedObserverJobs.clear()
        movieWatchedBatchJob?.cancel()

        if (desiredMovieKeys.isNotEmpty()) {
            movieWatchedBatchJob = viewModelScope.launch {
                watchProgressRepository.observeWatchedMovieIds()
                    .collectLatest { watchedIds ->
                        val movieStatus = buildMap(allMovieItemsByKey.size) {
                            allMovieItemsByKey.forEach { (statusKey, contentId) ->
                                put(statusKey, contentId in watchedIds)
                            }
                        }
                        _uiState.update { state ->
                            // Merge with existing status to preserve series entries.
                            val merged = state.movieWatchedStatus
                                .filterKeys { it !in desiredMovieKeys } + movieStatus
                            if (state.movieWatchedStatus == merged) {
                                state
                            } else {
                                state.copy(movieWatchedStatus = merged)
                            }
                        }
                    }
            }
        }
    }

    // Update series watched status from CW pipeline's fully-watched resolution.
    // This piggybacks on the meta lookups CW already performs — no extra network calls.
    val desiredSeriesKeys = allSeriesItemsByKey.keys
    if (desiredSeriesKeys != lastSeriesWatchedItemKeys) {
        lastSeriesWatchedItemKeys = desiredSeriesKeys
        seriesWatchedObserverJob?.cancel()
        if (desiredSeriesKeys.isNotEmpty()) {
            // A profile switch cancels this job and starts the new profile's, so its badge writes name this profile.
            val observerProfileId = profileManager.activeProfileId.value
            seriesWatchedObserverJob = viewModelScope.launch {
                combine(
                    fullyWatchedSeriesIds.fullyWatchedSeriesIds,
                    watchProgressRepository.watchedItems
                ) { fullyWatched, watchedItems ->
                    fullyWatched to watchedItems
                }.collectLatest { (fullyWatched, watchedItems) ->
                    val seriesStatus = withContext(Dispatchers.Default) {
                        val effectiveFullyWatched = if (
                            watchProgressRepository.activeProviderOwnsCompletedHistoryProjection()
                        ) {
                            fullyWatched
                        } else {
                            reconcileFullyWatchedFromLocalItems(
                                fullyWatched = fullyWatched,
                                watchedItems = watchedItems,
                                seriesContentIds = allSeriesItemsByKey.values,
                                profileId = observerProfileId
                            )
                        }
                        buildMap(allSeriesItemsByKey.size) {
                            allSeriesItemsByKey.forEach { (statusKey, contentId) ->
                                put(statusKey, contentId in effectiveFullyWatched)
                            }
                        }
                    }
                    _uiState.update { state ->
                        val merged = state.movieWatchedStatus
                            .filterKeys { it !in desiredSeriesKeys } + seriesStatus
                        if (state.movieWatchedStatus == merged) state
                        else state.copy(movieWatchedStatus = merged)
                    }
                }
            }
        } else {
            seriesWatchedObserverJob = null
        }
    }

    _uiState.update { state ->
        val trimmedMovieWatchedPending =
            state.movieWatchedPending.filterTo(linkedSetOf()) { it in desiredMovieKeys }

        if (trimmedMovieWatchedPending == state.movieWatchedPending) {
            state
        } else {
            state.copy(movieWatchedPending = trimmedMovieWatchedPending)
        }
    }
}

internal fun HomeViewModel.reconcileFullyWatchedFromLocalItems(
    fullyWatched: Set<String>,
    watchedItems: List<WatchedItem>,
    seriesContentIds: Iterable<String>,
    profileId: Int
): Set<String> {
    val watchedEpisodesByContentId = watchedItems
        .filter { it.season != null && it.episode != null }
        .groupBy { it.contentId }
        .mapValues { (_, items) -> items.map { it.season!! to it.episode!! }.toSet() }
    val cacheResolvedIds = mutableSetOf<String>()
    val cacheResolvedFullyWatched = buildSet {
        seriesContentIds.forEach { contentId ->
            val requiredEpisodes = synchronized(cwBadgeEpisodeCache) {
                cwBadgeEpisodeCache["series:$contentId"] ?: cwBadgeEpisodeCache["tv:$contentId"]
            } ?: return@forEach
            cacheResolvedIds.add(contentId)
            val watchedEpisodes = watchedEpisodesByContentId[contentId].orEmpty()
            if (requiredEpisodes.isNotEmpty() && requiredEpisodes.all { it in watchedEpisodes }) {
                add(contentId)
            }
        }
    }
    if (cacheResolvedIds.isEmpty()) return fullyWatched
    return fullyWatchedSeriesIds.updateIdsWithValidation(cacheResolvedIds, profileId = profileId) { ids ->
        (ids - cacheResolvedIds) + cacheResolvedFullyWatched
    } ?: emptySet()
}

/**
 * Re-request page 1 of every catalog that is already on screen and swap each result in
 * place.  Unlike [loadAllCatalogsPipeline] with `forceReload`, this leaves the row list,
 * its order and the loading placeholders untouched, so the vertical layout never reflows
 * and focus stays on the card the user left it on.
 */
/**
 * Merges a freshly fetched page 1 into the row that is already on screen.
 *
 * Returns true when the row has been dealt with here, false when the caller should just replace
 * it.  Three outcomes, in order:
 *
 *  - **nothing changed**: keep the row, and with it the pages the user has already paginated in;
 *  - **a pure prepend**: the addon put items in front and what follows still matches the head of
 *    the row, in order.  Nothing disappears and no card changes identity, so this is applied
 *    straight away even while the row holds focus.  The pagination window moves by the same
 *    amount, otherwise the next page would re-serve items the row already has;
 *  - **a real restructuring**: reorder, removal or turnover.  Rebuilding drops the cards under
 *    the focus ring, so the row the user has focus on is left alone for now.  The fetched page
 *    is kept and applied once focus leaves that row.
 */
internal fun HomeViewModel.mergeRefreshedCatalogRow(
    key: String,
    fresh: CatalogRow,
    /** True when the user asked for the refresh, in which case seeing the change wins over
     *  keeping their place in the row they happen to be on. */
    requestedByUser: Boolean = false,
    /** True when poster URLs may have changed (e.g. custom poster pattern update).
     *  Forces a full row replacement even if IDs haven't changed. */
    forceReplace: Boolean = false
): Boolean {
    val current = readCatalogRow(key)
    if (current == null) {
        clearHeldCatalogRowRefresh(key)
        return false
    }
    if (current.items.isEmpty()) {
        clearHeldCatalogRowRefresh(key)
        return false
    }
    if (fresh.items.isEmpty()) return true
    if (forceReplace) {
        clearHeldCatalogRowRefresh(key)
        return false
    }

    val identity = { item: com.nuvio.tv.domain.model.MetaPreview -> item.apiType + ":" + item.id }
    val currentIds = current.items.map(identity)
    val freshIds = fresh.items.map(identity)

    if (freshIds == currentIds.take(freshIds.size)) {
        clearHeldCatalogRowRefresh(key)
        return true
    }

    val existing = currentIds.toHashSet()
    val added = fresh.items.takeWhile { identity(it) !in existing }
    val rest = freshIds.drop(added.size)
    val isPrepend = added.isNotEmpty() && rest.isNotEmpty() &&
        rest.size <= currentIds.size &&
        rest.indices.all { rest[it] == currentIds[it] }

    val focusedRowKey = liveFocusedRowKey
    val rowHasFocus = focusedRowKey != null && focusedRowKey == fresh.stableKey()

    if (isPrepend) {
        // Nothing is removed and every card already on screen keeps its key, so the focused card
        // only shifts along and its node is reused. That holds in the modern layout, which keeps
        // the whole row; the others cut it at a fixed length, where the focused card can be
        // pushed past the cut and no key brings back a card that has left the list.
        if (!requestedByUser && rowHasFocus && _uiState.value.homeLayout != HomeLayout.MODERN) {
            holdCatalogRowRefresh(key, fresh)
            return true
        }
        clearHeldCatalogRowRefresh(key)
        val shiftedSkip = if (current.supportsSkip && current.nextSkip > 0) {
            current.nextSkip + added.size
        } else {
            current.nextSkip
        }
        replaceCatalogRow(key, current.copy(items = added + current.items, nextSkip = shiftedSkip))
        Log.d(
            HomeViewModel.TAG,
            "Home catalog refresh: +${added.size} item(s) catalogId=${fresh.catalogId}"
        )
        onCatalogRowItemsChanged(key)
        return true
    }

    // The row was restructured. Rebuilding it drops the cards under the focus ring, so keep the
    // fetched page and apply it once focus leaves this row.
    if (rowHasFocus && !requestedByUser) {
        holdCatalogRowRefresh(key, fresh)
        return true
    }
    clearHeldCatalogRowRefresh(key)
    return false
}

private fun HomeViewModel.holdCatalogRowRefresh(key: String, fresh: CatalogRow) {
    synchronized(catalogStateLock) {
        heldCatalogRowRefreshes[key] = fresh
    }
}

private fun HomeViewModel.clearHeldCatalogRowRefresh(key: String) {
    synchronized(catalogStateLock) {
        heldCatalogRowRefreshes.remove(key)
    }
}

internal fun HomeViewModel.clearHeldCatalogRowRefreshes() {
    synchronized(catalogStateLock) {
        heldCatalogRowRefreshes.clear()
    }
}

/**
 * Applies refresh results that were held back while their row had focus once [focusedRowKey]
 * has moved on. Rows that are still focused are left alone.
 */
internal fun HomeViewModel.applyHeldCatalogRowRefreshes(focusedRowKey: String?) {
    val ready = synchronized(catalogStateLock) {
        if (heldCatalogRowRefreshes.isEmpty()) return
        val held = heldCatalogRowRefreshes.filterValues { it.stableKey() != focusedRowKey }
        held.keys.forEach { key -> heldCatalogRowRefreshes.remove(key) }
        held
    }

    var rowsChanged = false
    ready.forEach { (key, fresh) ->
        val previousRow = readCatalogRow(key) ?: return@forEach
        if (!mergeRefreshedCatalogRow(key, fresh)) {
            replaceCatalogRow(key, fresh)
        }
        if (readCatalogRow(key) !== previousRow) {
            onCatalogRowItemsChanged(key)
            rowsChanged = true
        }
    }
    if (rowsChanged) {
        scheduleUpdateCatalogRows()
    }
}


internal fun HomeViewModel.refreshVisibleCatalogsPipeline(requestedByUser: Boolean = false, forceReplace: Boolean = false) {
    val loadedKeys = synchronized(catalogStateLock) { catalogsMap.keys.toSet() }
    if (loadedKeys.isEmpty()) return

    val toRefresh = addonsCache.flatMap { addon ->
        addon.catalogs
            .filter { catalog ->
                catalog.isHomeRequestEligible() && catalogKey(
                    addonId = addon.id,
                    type = catalog.apiType,
                    catalogId = catalog.id
                ) in loadedKeys
            }
            .map { catalog -> addon to catalog }
    }
    if (toRefresh.isEmpty()) return

    Log.d(HomeViewModel.TAG, "Refreshing ${toRefresh.size} home catalogs in place")
    val generation = catalogLoadGeneration
    pendingCatalogLoads += toRefresh.size
    toRefresh.forEach { (addon, catalog) ->
        loadCatalogPipeline(addon, catalog, generation, isRefresh = true, requestedByUser = requestedByUser, forceReplace = forceReplace)
    }
}
