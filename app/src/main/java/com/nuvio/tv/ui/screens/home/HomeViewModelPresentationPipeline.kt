package com.nuvio.tv.ui.screens.home

import android.util.Log
import kotlinx.coroutines.CancellationException
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.LocaleCache
import com.nuvio.tv.core.build.AppFeaturePolicy
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.poster.CustomPosterScreen
import com.nuvio.tv.core.poster.patternForScreen
import com.nuvio.tv.core.poster.withCustomPosterUrls
import com.nuvio.tv.core.tmdb.TmdbEnrichment
import com.nuvio.tv.data.mediaserver.ServerItemRef
import com.nuvio.tv.data.trailer.TrailerPlaybackSource
import com.nuvio.tv.domain.model.FocusedPosterTrailerPlaybackTarget
import com.nuvio.tv.domain.model.HomeImdbRatingsVisibility
import com.nuvio.tv.domain.model.DetailImdbRatingsVisibility
import com.nuvio.tv.domain.model.HomeLayout
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.TmdbSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class CoreLayoutPrefs(
    val layout: HomeLayout,
    val heroCatalogKeys: List<String>,
    val heroSectionEnabled: Boolean,
    val posterLabelsEnabled: Boolean,
    val modernPosterLabelsEnabled: Boolean,
    val catalogAddonNameEnabled: Boolean,
    val catalogTypeSuffixEnabled: Boolean,
    val classicFocusGradientEnabled: Boolean,
    val hideUnreleasedContent: Boolean,
    val showFullReleaseDate: Boolean
)

private data class FocusedBackdropPrefs(
    val expandEnabled: Boolean,
    val expandDelaySeconds: Int,
    val trailerEnabled: Boolean,
    val trailerMuted: Boolean,
    val trailerPlaybackTarget: FocusedPosterTrailerPlaybackTarget
)

private data class LayoutUiPrefs(
    val layout: HomeLayout,
    val heroCatalogKeys: List<String>,
    val heroSectionEnabled: Boolean,
    val posterLabelsEnabled: Boolean,
    val modernPosterLabelsEnabled: Boolean,
    val catalogAddonNameEnabled: Boolean,
    val catalogTypeSuffixEnabled: Boolean,
    val classicFocusGradientEnabled: Boolean,
    val hideUnreleasedContent: Boolean,
    val showFullReleaseDate: Boolean,
    val modernLandscapePostersEnabled: Boolean,
    val alwaysShowLandscapeClearlogo: Boolean = false,
    val heroDescriptionAutoScrollEnabled: Boolean = false,
    val modernHeroFullScreenBackdropEnabled: Boolean,
    val homeImdbRatingsVisibility: HomeImdbRatingsVisibility,
    val detailImdbRatingsVisibility: DetailImdbRatingsVisibility = DetailImdbRatingsVisibility.SHOW_ALL,
    val focusedBackdropExpandEnabled: Boolean,
    val focusedBackdropExpandDelaySeconds: Int,
    val focusedBackdropTrailerEnabled: Boolean,
    val focusedBackdropTrailerMuted: Boolean,
    val focusedBackdropTrailerPlaybackTarget: FocusedPosterTrailerPlaybackTarget,
    val posterCardWidthDp: Int,
    val posterCardHeightDp: Int,
    val posterCardCornerRadiusDp: Int
)

private data class ModernLayoutPrefs(
    val landscapePosters: Boolean,
    val fullScreenBackdrop: Boolean,
    val homeImdbRatingsVisibility: HomeImdbRatingsVisibility,
    val alwaysShowLandscapeClearlogo: Boolean,
    val detailImdbRatingsVisibility: DetailImdbRatingsVisibility = DetailImdbRatingsVisibility.SHOW_ALL,
)

@OptIn(FlowPreview::class)
internal fun HomeViewModel.observeLayoutPreferencesPipeline() {
    val coreLayoutPrefsFlow = combine(
        combine(
            layoutPreferenceDataStore.selectedLayout,
            layoutPreferenceDataStore.heroCatalogSelections,
            layoutPreferenceDataStore.heroSectionEnabled,
            combine(
                layoutPreferenceDataStore.posterLabelsEnabled,
                layoutPreferenceDataStore.modernPosterLabelsEnabled,
                ::Pair
            ),
            layoutPreferenceDataStore.catalogAddonNameEnabled
        ) { layout, heroCatalogKeys, heroSectionEnabled, (posterLabelsEnabled, modernPosterLabelsEnabled), catalogAddonNameEnabled ->
            CoreLayoutPrefs(
                layout = layout,
                heroCatalogKeys = heroCatalogKeys,
                heroSectionEnabled = heroSectionEnabled,
                posterLabelsEnabled = posterLabelsEnabled,
                modernPosterLabelsEnabled = modernPosterLabelsEnabled,
                catalogAddonNameEnabled = catalogAddonNameEnabled,
                catalogTypeSuffixEnabled = true,
                classicFocusGradientEnabled = false,
                hideUnreleasedContent = false,
                showFullReleaseDate = true
            )
        },
        layoutPreferenceDataStore.catalogTypeSuffixEnabled,
        layoutPreferenceDataStore.hideUnreleasedContent,
        layoutPreferenceDataStore.showFullReleaseDate,
        layoutPreferenceDataStore.classicFocusGradientEnabled
    ) { corePrefs, catalogTypeSuffixEnabled, hideUnreleasedContent, showFullReleaseDate, classicFocusGradientEnabled ->
        corePrefs.copy(
            catalogTypeSuffixEnabled = catalogTypeSuffixEnabled,
            classicFocusGradientEnabled = classicFocusGradientEnabled,
            hideUnreleasedContent = hideUnreleasedContent,
            showFullReleaseDate = showFullReleaseDate
        )
    }

    val focusedBackdropPrefsFlow = combine(
        layoutPreferenceDataStore.focusedPosterBackdropExpandEnabled,
        layoutPreferenceDataStore.focusedPosterBackdropExpandDelaySeconds,
        layoutPreferenceDataStore.focusedPosterBackdropTrailerEnabled,
        layoutPreferenceDataStore.focusedPosterBackdropTrailerMuted,
        layoutPreferenceDataStore.focusedPosterBackdropTrailerPlaybackTarget
    ) { expandEnabled, expandDelaySeconds, trailerEnabled, trailerMuted, trailerPlaybackTarget ->
        FocusedBackdropPrefs(
            expandEnabled = expandEnabled,
            expandDelaySeconds = expandDelaySeconds,
            trailerEnabled = trailerEnabled,
            trailerMuted = trailerMuted,
            trailerPlaybackTarget = trailerPlaybackTarget
        )
    }

    val modernLayoutPrefsFlow = combine(
        layoutPreferenceDataStore.modernLandscapePostersEnabled,
        layoutPreferenceDataStore.modernHeroFullScreenBackdropEnabled,
        layoutPreferenceDataStore.homeImdbRatingsVisibility,
        layoutPreferenceDataStore.alwaysShowLandscapeClearlogo,
        layoutPreferenceDataStore.detailImdbRatingsVisibility
    ) { landscapePosters, fullScreenBackdrop, homeImdbRatingsVisibility, alwaysShowLandscapeClearlogo, detailImdbRatingsVisibility ->
        ModernLayoutPrefs(
            landscapePosters = landscapePosters,
            fullScreenBackdrop = fullScreenBackdrop,
            homeImdbRatingsVisibility = homeImdbRatingsVisibility,
            alwaysShowLandscapeClearlogo = alwaysShowLandscapeClearlogo,
            detailImdbRatingsVisibility = detailImdbRatingsVisibility,
        )
    }

    val baseLayoutUiPrefsFlow = combine(
        coreLayoutPrefsFlow,
        focusedBackdropPrefsFlow,
        layoutPreferenceDataStore.posterCardWidthDp,
        layoutPreferenceDataStore.posterCardHeightDp,
        layoutPreferenceDataStore.posterCardCornerRadiusDp
    ) { corePrefs, focusedBackdropPrefs, posterCardWidthDp, posterCardHeightDp, posterCardCornerRadiusDp ->
        LayoutUiPrefs(
            layout = corePrefs.layout,
            heroCatalogKeys = corePrefs.heroCatalogKeys,
            heroSectionEnabled = corePrefs.heroSectionEnabled,
            posterLabelsEnabled = corePrefs.posterLabelsEnabled,
            modernPosterLabelsEnabled = corePrefs.modernPosterLabelsEnabled,
            catalogAddonNameEnabled = corePrefs.catalogAddonNameEnabled,
            catalogTypeSuffixEnabled = corePrefs.catalogTypeSuffixEnabled,
            classicFocusGradientEnabled = corePrefs.classicFocusGradientEnabled,
            hideUnreleasedContent = corePrefs.hideUnreleasedContent,
            showFullReleaseDate = corePrefs.showFullReleaseDate,
            modernLandscapePostersEnabled = false,
            modernHeroFullScreenBackdropEnabled = false,
            homeImdbRatingsVisibility = HomeImdbRatingsVisibility.SHOW_ALL,
            focusedBackdropExpandEnabled = focusedBackdropPrefs.expandEnabled,
            focusedBackdropExpandDelaySeconds = focusedBackdropPrefs.expandDelaySeconds,
            focusedBackdropTrailerEnabled = focusedBackdropPrefs.trailerEnabled &&
                AppFeaturePolicy.inAppTrailerPlaybackEnabled,
            focusedBackdropTrailerMuted = focusedBackdropPrefs.trailerMuted,
            focusedBackdropTrailerPlaybackTarget = focusedBackdropPrefs.trailerPlaybackTarget,
            posterCardWidthDp = posterCardWidthDp,
            posterCardHeightDp = posterCardHeightDp,
            posterCardCornerRadiusDp = posterCardCornerRadiusDp
        )
    }

    viewModelScope.launch {
        var emittedInitialLayoutPrefs = false
        combine(
            baseLayoutUiPrefsFlow,
            modernLayoutPrefsFlow,
            layoutPreferenceDataStore.heroDescriptionAutoScrollEnabled
        ) { basePrefs, modernPrefs, heroDescriptionAutoScrollEnabled ->
            basePrefs.copy(
                modernLandscapePostersEnabled = modernPrefs.landscapePosters,
                modernHeroFullScreenBackdropEnabled = modernPrefs.fullScreenBackdrop,
                homeImdbRatingsVisibility = modernPrefs.homeImdbRatingsVisibility,
                alwaysShowLandscapeClearlogo = modernPrefs.alwaysShowLandscapeClearlogo,
                detailImdbRatingsVisibility = modernPrefs.detailImdbRatingsVisibility,
                heroDescriptionAutoScrollEnabled = heroDescriptionAutoScrollEnabled,
            )
        }
            .distinctUntilChanged()
            .debounce {
                if (!emittedInitialLayoutPrefs) {
                    emittedInitialLayoutPrefs = true
                    0L
                } else {
                    300L
                }
            }
            .collectLatest { prefs ->
                val effectivePosterLabelsEnabled = if (prefs.layout == HomeLayout.MODERN) {
                    prefs.modernPosterLabelsEnabled
                } else {
                    prefs.posterLabelsEnabled
                }
                val previousState = _uiState.value
                val heroKeysChanged = currentHeroCatalogKeys != prefs.heroCatalogKeys
                val shouldRefreshCatalogPresentation =
                    heroKeysChanged ||
                        previousState.heroSectionEnabled != prefs.heroSectionEnabled ||
                        previousState.homeLayout != prefs.layout ||
                        previousState.hideUnreleasedContent != prefs.hideUnreleasedContent ||
                        previousState.posterCardWidthDp != prefs.posterCardWidthDp ||
                        previousState.homeImdbRatingsVisibility != prefs.homeImdbRatingsVisibility
                currentHeroCatalogKeys = prefs.heroCatalogKeys
                // Reset focus state when layout changes so the outgoing
                // layout's onDispose doesn't poison the incoming layout
                // (e.g., Modern dispose saves hasSavedFocus=true right
                // before Classic composes, preventing hero initial focus).
                if (previousState.layoutPreferencesReady && previousState.homeLayout != prefs.layout) {
                    // Suppress the outgoing layout's onDispose from saving
                    // stale focus state before the incoming layout composes.
                    suppressFocusSave = true
                    clearFocusState()
                }
                _uiState.update {
                    it.copy(
                        layoutPreferencesReady = true,
                        homeLayout = prefs.layout,
                        heroCatalogKeys = prefs.heroCatalogKeys,
                        heroSectionEnabled = prefs.heroSectionEnabled,
                        posterLabelsEnabled = effectivePosterLabelsEnabled,
                        catalogAddonNameEnabled = prefs.catalogAddonNameEnabled,
                        catalogTypeSuffixEnabled = prefs.catalogTypeSuffixEnabled,
                        classicFocusGradientEnabled = prefs.classicFocusGradientEnabled && prefs.layout == HomeLayout.CLASSIC,
                        hideUnreleasedContent = prefs.hideUnreleasedContent,
                        showFullReleaseDate = prefs.showFullReleaseDate,
                        modernLandscapePostersEnabled = prefs.modernLandscapePostersEnabled,
                        alwaysShowLandscapeClearlogo = prefs.alwaysShowLandscapeClearlogo,
                        heroDescriptionAutoScrollEnabled = prefs.heroDescriptionAutoScrollEnabled,
                        modernHeroFullScreenBackdropEnabled = prefs.modernHeroFullScreenBackdropEnabled,
                        homeImdbRatingsVisibility = prefs.homeImdbRatingsVisibility,
                        detailImdbRatingsVisibility = prefs.detailImdbRatingsVisibility,
                        focusedPosterBackdropExpandEnabled = prefs.focusedBackdropExpandEnabled,
                        focusedPosterBackdropExpandDelaySeconds = prefs.focusedBackdropExpandDelaySeconds,
                        focusedPosterBackdropTrailerEnabled = prefs.focusedBackdropTrailerEnabled,
                        focusedPosterBackdropTrailerMuted = prefs.focusedBackdropTrailerMuted,
                        focusedPosterBackdropTrailerPlaybackTarget = prefs.focusedBackdropTrailerPlaybackTarget,
                        posterCardWidthDp = prefs.posterCardWidthDp,
                        posterCardHeightDp = prefs.posterCardHeightDp,
                        posterCardCornerRadiusDp = prefs.posterCardCornerRadiusDp
                    )
                }
                if (shouldRefreshCatalogPresentation) {
                    // When switching to GRID layout, load all pending lazy catalogs
                    // since grid doesn't support placeholder shimmer rows.
                    if (prefs.layout == HomeLayout.GRID) {
                        loadAllPendingLazyCatalogs()
                    }
                    // When hero catalog keys change, load any hero catalogs
                    // not yet in catalogsMap (e.g., after startup race or
                    // when user changes hero selection in settings).
                    if (heroKeysChanged && prefs.heroCatalogKeys.isNotEmpty()) {
                        loadHeroCatalogsPipeline()
                    } else {
                        scheduleUpdateCatalogRows()
                    }
                }
            }
    }
}

private data class ContinueWatchingPosterInput(
    val enabled: Boolean,
    val pattern: String,
    val screens: Set<CustomPosterScreen>,
    val continueWatchingItems: List<ContinueWatchingItem>,
    val upcomingItems: List<ContinueWatchingItem>,
)

private data class ContinueWatchingPosterOverlay(
    val continueWatchingItems: List<ContinueWatchingItem>,
    val upcomingItems: List<ContinueWatchingItem>,
)

@OptIn(FlowPreview::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun HomeViewModel.observeModernHomePresentationPipeline() {
    viewModelScope.launch {
        uiState
            .map { it.homeLayout == HomeLayout.MODERN }
            .distinctUntilChanged()
            .flatMapLatest { isModern ->
                if (!isModern) {
                    hasPublishedInitialModernPresentation = false
                    if (_modernHomePresentation.value.rows.list.isNotEmpty()) {
                        _modernHomePresentation.value = ModernHomePresentationState()
                    }
                    emptyFlow()
                } else {
                    // Poster URLs are resolved only when the list or the pattern changes.
                    // uiState also emits on focus and catalog updates; resolving there
                    // reran placeholder replacement for every row on each scroll step.
                    val posterOverlay = uiState
                        .map { state ->
                            ContinueWatchingPosterInput(
                                enabled = state.continueWatchingEnabled,
                                pattern = state.customPosterUrlPattern,
                                screens = state.customPosterEnabledScreens,
                                continueWatchingItems = state.continueWatchingItems,
                                upcomingItems = state.upcomingItems,
                            )
                        }
                        .distinctUntilChanged()
                        .map { input ->
                            if (!input.enabled) {
                                ContinueWatchingPosterOverlay(emptyList(), emptyList())
                            } else {
                                val pattern = patternForScreen(
                                    input.pattern,
                                    CustomPosterScreen.CONTINUE_WATCHING,
                                    input.screens,
                                )
                                ContinueWatchingPosterOverlay(
                                    continueWatchingItems = input.continueWatchingItems.withCustomPosterUrls(pattern),
                                    upcomingItems = input.upcomingItems.withCustomPosterUrls(pattern),
                                )
                            }
                        }
                        .distinctUntilChanged()

                    combine(uiState, _currentLocaleTag, posterOverlay) { state, localeTag, overlay ->
                        ModernHomePresentationInput(
                            homeRows = state.homeRows,
                            catalogRows = state.catalogRows,
                            continueWatchingItems = overlay.continueWatchingItems,
                            upcomingItems = overlay.upcomingItems,
                            useLandscapePosters = state.modernLandscapePostersEnabled,
                            showCatalogTypeSuffix = state.catalogTypeSuffixEnabled,
                            showFullReleaseDate = state.showFullReleaseDate,
                            showImdbRatings = state.homeImdbRatingsVisibility.showRatings,
                            detailImdbRatingsVisibility = state.detailImdbRatingsVisibility,
                            localeTag = localeTag
                        )
                    }
                        // Compare by row structure only (keys + item counts), not by
                        // item content.  TMDB/meta enrichment changes item fields but
                        // not the row structure — the hero section reads enriched data
                        // via lastEnrichedPreview instead.
                        .distinctUntilChanged { old, new ->
                            old.homeRows === new.homeRows
                                && old.continueWatchingItems == new.continueWatchingItems
                                && old.upcomingItems == new.upcomingItems
                                && old.useLandscapePosters == new.useLandscapePosters
                                && old.showCatalogTypeSuffix == new.showCatalogTypeSuffix
                                && old.showFullReleaseDate == new.showFullReleaseDate
                                && old.showImdbRatings == new.showImdbRatings
                                && old.localeTag == new.localeTag
                                && old.catalogRows.size == new.catalogRows.size
                        }
                        .debounce { input ->
                            // Publish the first presentation with real catalog rows immediately once
                            // eager loading completes so cold start does not sit behind another delay.
                            val hasRealCatalogRows = input.catalogRows.any { it.items.isNotEmpty() }
                            if (!hasPublishedInitialModernPresentation && hasRealCatalogRows) {
                                0L
                            } else if (catalogsLoadInProgress) {
                                // Use a longer debounce while catalogs are still loading to
                                // avoid repeated expensive presentation builds during the
                                // initial burst of catalog arrivals.
                                300L
                            } else {
                                80L
                            }
                        }
                }
            }
            .collectLatest { input ->
                val shouldWarmStart = _modernHomePresentation.value.rows.list.isEmpty() &&
                    pendingCatalogLoads > 0
                val visibleCatalogRowCount = input.catalogRows.count { it.items.isNotEmpty() }
                val warmStartCatalogRowCount = if (input.continueWatchingItems.isNotEmpty()) 2 else 3

                if (shouldWarmStart && visibleCatalogRowCount > warmStartCatalogRowCount) {
                    val currentPresentation = _modernHomePresentation.value
                    val warmStartPresentation = withContext(Dispatchers.Default) {
                        val built = buildModernHomePresentation(
                            input = input,
                            cache = modernCarouselRowBuildCache,
                            context = appContext,
                            maxCatalogRows = warmStartCatalogRowCount
                        )
                        if (built != currentPresentation) built else null
                    }
                    if (warmStartPresentation != null) {
                        _modernHomePresentation.value = warmStartPresentation
                    }
                }

                val currentPresentation = _modernHomePresentation.value
                val presentation = withContext(Dispatchers.Default) {
                    val built = buildModernHomePresentation(
                        input = input,
                        cache = modernCarouselRowBuildCache,
                        context = appContext
                    )
                    if (built != currentPresentation) built else null
                }
                if (presentation != null) {
                    _modernHomePresentation.value = presentation
                }
                if (visibleCatalogRowCount > 0 && _modernHomePresentation.value.rows.list.isNotEmpty()) {
                    hasPublishedInitialModernPresentation = true
                }
            }
    }
}

internal fun HomeViewModel.observeExternalMetaPrefetchPreferencePipeline() {
    viewModelScope.launch {
        layoutPreferenceDataStore.preferExternalMetaAddonDetail
            .collectLatest { enabled ->
                externalMetaPrefetchEnabled = enabled
                if (!enabled) {
                    externalMetaPrefetchJob?.cancel()
                    pendingExternalMetaPrefetchItemId = null
                    externalMetaPrefetchInFlightIds.clear()
                }
            }
    }
}

internal fun HomeViewModel.requestTrailerPreviewPipeline(item: MetaPreview) {
    requestTrailerPreviewPipeline(
        itemId = item.id,
        title = item.name,
        releaseInfo = item.releaseInfo,
        apiType = item.apiType,
        fallbackYtId = item.trailerYtIds.firstOrNull(),
        fallbackUrl = item.trailerUrls.firstOrNull()
    )
}

internal fun HomeViewModel.requestTrailerPreviewPipeline(
    itemId: String,
    title: String,
    releaseInfo: String?,
    apiType: String,
    fallbackYtId: String? = null,
    fallbackUrl: String? = null
) {
    if (!AppFeaturePolicy.inAppTrailerPlaybackEnabled) return
    if (startupGracePeriodActive) return
    if (ServerItemRef.isServerId(itemId)) return

    // Resolve fallbackYtId from catalog item if not provided
    val catalogItem = if (fallbackYtId == null || fallbackUrl == null) findCatalogItemById(itemId) else null
    val resolvedFallbackYtId = fallbackYtId ?: catalogItem?.trailerYtIds?.firstOrNull()
    val resolvedFallbackUrl = fallbackUrl ?: catalogItem?.trailerUrls?.firstOrNull()

    // Always bump version — only the latest request (highest version) will proceed after debounce
    activeTrailerPreviewItemId = itemId
    trailerPreviewRequestVersion++
    val requestVersion = trailerPreviewRequestVersion

    if (trailerPreviewNegativeCache.contains(itemId)) return
    if (trailerPreviewUrlsState.containsKey(itemId)) return
    if (!trailerPreviewLoadingIds.add(itemId)) return

    trailerPreviewJob?.cancel()
    trailerPreviewJob = viewModelScope.launch(Dispatchers.IO) {
        try {
            // Debounce: wait for focus to settle before hitting network
            delay(180)

            // Only the LATEST request proceeds — all earlier ones are stale
            if (trailerPreviewRequestVersion != requestVersion) {
                return@launch
            }

            val tmdbId = try {
                tmdbService.ensureTmdbId(itemId, apiType)
            } catch (_: Exception) {
                null
            }

            val trailerSource = trailerService.getTrailerPlaybackSource(
                title = title,
                year = extractYear(releaseInfo),
                tmdbId = tmdbId,
                type = apiType
            )

            withContext(Dispatchers.Main) {
                if (trailerSource?.videoUrl.isNullOrBlank()) {
                    val fallbackSource = resolvedFallbackUrl?.let { url ->
                        TrailerPlaybackSource(videoUrl = url)
                    } ?: resolvedFallbackYtId?.let { ytId ->
                        trailerService.getTrailerPlaybackSourceFromYouTubeUrl(
                            youtubeUrl = "https://www.youtube.com/watch?v=$ytId",
                            title = title,
                            year = extractYear(releaseInfo)
                        )
                    }
                    if (fallbackSource?.videoUrl != null) {
                        if (trailerPreviewUrlsState[itemId] != fallbackSource.videoUrl) {
                            trailerPreviewUrlsState[itemId] = fallbackSource.videoUrl
                        }
                        fallbackSource.youtubeKey?.let { trailerPreviewYoutubeKeys[itemId] = it }
                            ?: trailerPreviewYoutubeKeys.remove(itemId)
                        val fallbackAudio = fallbackSource.audioUrl
                        if (fallbackAudio.isNullOrBlank()) {
                            trailerPreviewAudioUrlsState.remove(itemId)
                        } else if (trailerPreviewAudioUrlsState[itemId] != fallbackAudio) {
                            trailerPreviewAudioUrlsState[itemId] = fallbackAudio
                        }
                    } else {
                        // While YouTube is rate limiting, a miss isn't remembered, so the
                        // trailer comes back on a later focus once the pause is over.
                        if (!trailerService.isRateLimited()) {
                            trailerPreviewNegativeCache.add(itemId)
                        }
                        trailerPreviewUrlsState.remove(itemId)
                        trailerPreviewAudioUrlsState.remove(itemId)
                        trailerPreviewYoutubeKeys.remove(itemId)
                    }
                } else {
                    val videoUrl = trailerSource.videoUrl
                    if (trailerPreviewUrlsState[itemId] != videoUrl) {
                        trailerPreviewUrlsState[itemId] = videoUrl
                    }
                    trailerSource.youtubeKey?.let { trailerPreviewYoutubeKeys[itemId] = it }
                        ?: trailerPreviewYoutubeKeys.remove(itemId)
                    val audioUrl = trailerSource.audioUrl
                    if (audioUrl.isNullOrBlank()) {
                        trailerPreviewAudioUrlsState.remove(itemId)
                    } else if (trailerPreviewAudioUrlsState[itemId] != audioUrl) {
                        trailerPreviewAudioUrlsState[itemId] = audioUrl
                    }
                }
            }
        } finally {
            trailerPreviewLoadingIds.remove(itemId)
        }
    }
}

/**
 * What an external meta prefetch produced. A failed fetch must be distinguishable from an addon
 * that answered with nothing to add: the first is retried on the next focus, the second is not.
 * Both used to collapse to null, so one unreachable addon suppressed enrichment for the session.
 *
 * Callers own the in-flight id: they claim it before launching and release it on completion.
 */
private sealed interface ExternalMetaOutcome {
    data class Resolved(val meta: Meta) : ExternalMetaOutcome
    /**
     * The addons answered and there is nothing more to fetch: either the catalog item is already
     * sufficient, or no addon carries this item. Both are final, so neither is retried.
     */
    object Final : ExternalMetaOutcome
    object Failed : ExternalMetaOutcome
}

/**
 * Whether an external meta fetch is still outstanding. A TMDB success must not stand in for one
 * that has not resolved, and both gates ask this rather than keeping their own copy of the rule.
 */
private fun HomeViewModel.externalEnrichmentOutstanding(itemId: String): Boolean =
    externalMetaPrefetchEnabled && itemId !in prefetchedExternalMetaIds

private suspend fun HomeViewModel.fetchExternalMetaOutcome(item: MetaPreview): ExternalMetaOutcome =
    try {
        val result = metaRepository.getMetaFromAllAddons(item.apiType, item.id, item.sourceAddonBaseUrl)
            .first { it is NetworkResult.Success || it is NetworkResult.Error }
        when {
            result is NetworkResult.Success -> ExternalMetaOutcome.Resolved(result.data)
            result is NetworkResult.Error &&
                (result.code == NetworkResult.SOURCE_SUFFICIENT_CODE ||
                    result.code == NetworkResult.META_NOT_FOUND_CODE) ->
                ExternalMetaOutcome.Final
            else -> ExternalMetaOutcome.Failed
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // The repository reports request failures as NetworkResult.Error, so this is the path it
        // does not promise: anything thrown outside its own per-addon handling. It used to leave
        // the launched enrichment coroutine to fail with it, which loses the focus pipeline for
        // that item. Treating it as Failed keeps the outcome exhaustive and lets the next focus
        // retry, which is what any other failure does.
        Log.w(HomeViewModel.TAG, "External meta fetch threw for ${item.id}: ${e.message}")
        ExternalMetaOutcome.Failed
    }

private fun HomeViewModel.prefetchDetailMeta(item: MetaPreview) {
    if (!backgroundMetaPrefetchedIds.add(item.id)) return
    viewModelScope.launch(Dispatchers.IO) {
        val result = metaRepository.getMetaFromAllAddons(
            type = item.apiType,
            id = item.id
        ).first { it !is NetworkResult.Loading }
        if (result is NetworkResult.Success && externalMetaPrefetchEnabled) {
            mergeMissingCatalogMetaFields(item.id, result.data)
        }
    }
}

internal fun putEnrichedPreviewBounded(
    current: Map<String, MetaPreview>,
    id: String,
    preview: MetaPreview
): Map<String, MetaPreview> {
    val updated = LinkedHashMap<String, MetaPreview>(
        minOf(current.size + 1, HomeViewModel.MAX_ENRICHMENT_CACHE_SIZE + 1)
    )
    current.forEach { (key, value) ->
        if (key != id) updated[key] = value
    }
    updated[id] = preview
    while (updated.size > HomeViewModel.MAX_ENRICHMENT_CACHE_SIZE) {
        updated.remove(updated.keys.first())
    }
    return updated
}

private fun HomeViewModel.publishFallbackPreviewIfUnmerged(
    item: MetaPreview,
    seedIfEvictedAndFinal: Boolean = false
) {
    val alreadyMerged = item.id in enrichmentMergedIds
    if (alreadyMerged && !seedIfEvictedAndFinal) return
    val catalogCandidate = findCatalogItemById(item.id) ?: item
    _enrichedPreviews.update { current ->
        val existing = current[item.id]
        if (existing != null) {
            if (item.id in enrichmentMergedIds) return@update current
            val merged = existing.fillMissingMetadataFrom(catalogCandidate)
            if (merged == existing) return@update current
            return@update putEnrichedPreviewBounded(current, item.id, merged)
        }
        if (item.id in enrichmentMergedIds && !seedIfEvictedAndFinal) return@update current
        val preview = catalogCandidate.fillMissingMetadataFrom(item)
        putEnrichedPreviewBounded(current, item.id, preview)
    }
}

internal fun HomeViewModel.onItemFocusPipeline(item: MetaPreview) {
    if (startupGracePeriodActive) {
        deferredEnrichItem = item
        return
    }
    val tmdbEnabledForCurrentLayout = currentTmdbSettings.enabled &&
        (_uiState.value.homeLayout != HomeLayout.MODERN || currentTmdbSettings.modernHomeEnabled)
    val willEnrich = tmdbEnabledForCurrentLayout || externalMetaPrefetchEnabled

    if (item.id in prefetchedTmdbIds || item.id in prefetchedExternalMetaIds) {
        // Only external enrichment re-opens this gate, so a cached external result still shuts out
        // an unresolved TMDB fetch. That is unchanged from before and deliberate: TMDB is never
        // marked prefetched when an item has no TMDB match, so gating on it too would re-enter on
        // every focus and call ensureTmdbId each time. Fixing it needs a terminal marker for TMDB
        // first. The fetches below are gated per source, so re-entering issues only the external
        // request.
        if (!externalEnrichmentOutstanding(item.id)) {
            val cachedPreview = _enrichedPreviews.value[item.id]
            if (cachedPreview != null) {
                val catalogSnapshot = findCatalogItemById(item.id)
                if (catalogSnapshot != null) {
                    val refreshed = cachedPreview.fillMissingMetadataFrom(catalogSnapshot)
                    if (refreshed != cachedPreview) {
                        addEnrichedPreview(item.id, refreshed)
                    }
                }
                if (_enrichingItemId.value == item.id) setEnrichingItemId(null)
                // Still prefetch full meta in background for instant detail screen.
                prefetchDetailMeta(item)
                return
            }

            // If a previously merged preview was evicted from _enrichedPreviews, allow a bounded
            // retry so cached meta / TMDB can restore it instead of caching a raw catalog snapshot.
            // Legitimately unrated or unmerged titles are not in enrichmentMergedIds and skip retry.
            if (item.id in enrichmentMergedIds && willEnrich) {
                if (externalMetaPrefetchEnabled) {
                    prefetchedExternalMetaIds.remove(item.id)
                    backgroundMetaPrefetchedIds.remove(item.id)
                }
                if (tmdbEnabledForCurrentLayout) {
                    prefetchedTmdbIds.remove(item.id)
                }
            } else {
                val enriched = (findCatalogItemById(item.id) ?: item).fillMissingMetadataFrom(item)
                addEnrichedPreview(item.id, enriched)
                if (_enrichingItemId.value == item.id) setEnrichingItemId(null)
                // Still prefetch full meta in background for instant detail screen.
                prefetchDetailMeta(item)
                return
            }
        }
    }
    if (pendingTmdbEnrichItemId == item.id) return

    // Clear enriching for previous item immediately when focus moves away
    if (_enrichingItemId.value != null && _enrichingItemId.value != item.id) {
        setEnrichingItemId(null)
    }

    pendingTmdbEnrichItemId = item.id
    tmdbEnrichFocusJob?.cancel()
    tmdbEnrichFocusJob = viewModelScope.launch(Dispatchers.IO) {
        delay(HomeViewModel.EXTERNAL_META_PREFETCH_FOCUS_DEBOUNCE_MS)
        if (pendingTmdbEnrichItemId != item.id) {
            if (_enrichingItemId.value == item.id) setEnrichingItemId(null)
            return@launch
        }
        prefetchDetailMeta(item)
        // Don't hide the hero if we already have enriched data for this item.
        // The enrichment can proceed in the background without visual disruption.
        val alreadyEnriched = item.id in _enrichedPreviews.value
        if (willEnrich && !alreadyEnriched) setEnrichingItemId(item.id)
        if (item.id in prefetchedTmdbIds || item.id in prefetchedExternalMetaIds) {
            if (!externalEnrichmentOutstanding(item.id)) {
                if (_enrichingItemId.value == item.id) setEnrichingItemId(null)
                // Still prefetch full meta in background for instant detail screen.
                prefetchDetailMeta(item)
                return@launch
            }
        }

        try {
            // Launch TMDB and external meta addon fetch in parallel.
            // Which sources are used depends on settings:
            // - tmdbEnabledForCurrentLayout: controls TMDB enrichment
            // - externalMetaPrefetchEnabled: controls external meta addon fetch
            val tmdbDeferred = if (tmdbEnabledForCurrentLayout && item.id !in prefetchedTmdbIds) {
                val tmdbId = runCatching { tmdbService.ensureTmdbId(item.id, item.apiType) }.getOrNull()
                if (tmdbId != null) async {
                    runCatching {
                        tmdbMetadataService.fetchEnrichment(
                            tmdbId = tmdbId,
                            contentType = item.type,
                            language = currentTmdbSettings.language
                        )
                    }.getOrNull()
                } else null
            } else null


            val externalMetaDeferred = if (externalMetaPrefetchEnabled &&
                item.id !in prefetchedExternalMetaIds &&
                externalMetaPrefetchInFlightIds.add(item.id)
            ) {
                // The id is claimed here, in the enclosing coroutine, but released when the
                // deferred completes rather than inside its body. A focus that moves on during
                // the debounce cancels this job before the body runs, and a body that never runs
                // never reaches its own finally, which would strand the id in the in-flight set
                // and block every later fetch for that item.
                async { fetchExternalMetaOutcome(item) }
                    .also { d -> d.invokeOnCompletion { externalMetaPrefetchInFlightIds.remove(item.id) } }
            } else null

            // Await both results
            val tmdbEnrichment = tmdbDeferred?.await()
            val externalOutcome = externalMetaDeferred?.await()
            val externalMeta = (externalOutcome as? ExternalMetaOutcome.Resolved)?.meta

            // Mark as prefetched
            if (tmdbEnrichment != null) prefetchedTmdbIds.add(item.id)
            if (externalOutcome != null && externalOutcome != ExternalMetaOutcome.Failed) {
                prefetchedExternalMetaIds.add(item.id)
            }

            // Merge results: apply external meta first (base layer), then TMDB on top
            // respecting which TMDB settings are enabled.
            if (externalMeta != null) {
                updateCatalogItemWithMeta(item.id, externalMeta)
            }
            if (tmdbEnrichment != null) {
                updateCatalogItemWithTmdb(item.id, tmdbEnrichment)
            }

            // If neither source produced anything, mark enrichment in previews
            // so UI doesn't keep showing spinner. Skip titles a merge already reached: a row
            // loaded after that merge carries raw data, and publishing it would downgrade them.
            if (tmdbEnrichment == null && externalMeta == null) {
                val finalizedWithoutData = item.id in prefetchedExternalMetaIds || item.id in prefetchedTmdbIds
                publishFallbackPreviewIfUnmerged(
                    item = item,
                    seedIfEvictedAndFinal = finalizedWithoutData
                )
            }

            // Warm up watch progress pipeline so detail screen reads are fast.
            viewModelScope.launch {
                watchProgressRepository.getAllEpisodeProgress(item.id.substringBefore(":")).first()
            }

        } finally {
            // Release the claim only if it is still ours: a later focus may have claimed another item.
            if (pendingTmdbEnrichItemId == item.id) pendingTmdbEnrichItemId = null
            if (_enrichingItemId.value == item.id) {
                setEnrichingItemId(null)
                // If enrichment completed but no enriched data exists for this item,
                // mark it as failed so the UI can show addon data immediately.
                if (item.id !in _enrichedPreviews.value &&
                    item.id !in prefetchedExternalMetaIds &&
                    item.id !in prefetchedTmdbIds) {
                    markEnrichmentFailed(item.id)
                }
            }
        }
    }
}

/**
 * Shares the fetch with the focused path but deliberately not its gate: an item whose TMDB fetch
 * succeeded is skipped here even when external metadata is outstanding. Adjacent prefetch is
 * opportunistic and the focused path retries anyway, so aligning the two would only add requests.
 */
internal fun HomeViewModel.preloadAdjacentItemPipeline(item: MetaPreview) {
    if (startupGracePeriodActive) return
    if (item.id in prefetchedTmdbIds || item.id in prefetchedExternalMetaIds) return
    if (pendingTmdbEnrichItemId == item.id || pendingAdjacentPrefetchItemId == item.id) return

    pendingAdjacentPrefetchItemId = item.id
    adjacentItemPrefetchJob?.cancel()
    adjacentItemPrefetchJob = viewModelScope.launch(Dispatchers.IO) {
        val tmdbEnabledForCurrentLayout = currentTmdbSettings.enabled &&
            (_uiState.value.homeLayout != HomeLayout.MODERN || currentTmdbSettings.modernHomeEnabled)
        delay(HomeViewModel.EXTERNAL_META_PREFETCH_ADJACENT_DEBOUNCE_MS)
        if (pendingAdjacentPrefetchItemId != item.id) return@launch

        if (item.id in prefetchedTmdbIds || item.id in prefetchedExternalMetaIds) return@launch

        prefetchDetailMeta(item)
        try {
            // Launch TMDB and external meta addon fetch in parallel (same as focused pipeline).
            val tmdbDeferred = if (tmdbEnabledForCurrentLayout) {
                val tmdbId = runCatching { tmdbService.ensureTmdbId(item.id, item.apiType) }.getOrNull()
                if (tmdbId != null) async {
                    runCatching {
                        tmdbMetadataService.fetchEnrichment(
                            tmdbId = tmdbId,
                            contentType = item.type,
                            language = currentTmdbSettings.language
                        )
                    }.getOrNull()
                } else null
            } else null

            val externalMetaDeferred = if (externalMetaPrefetchEnabled &&
                item.id !in prefetchedExternalMetaIds &&
                externalMetaPrefetchInFlightIds.add(item.id)
            ) {
                // The id is claimed here, in the enclosing coroutine, but released when the
                // deferred completes rather than inside its body. A focus that moves on during
                // the debounce cancels this job before the body runs, and a body that never runs
                // never reaches its own finally, which would strand the id in the in-flight set
                // and block every later fetch for that item.
                async { fetchExternalMetaOutcome(item) }
                    .also { d -> d.invokeOnCompletion { externalMetaPrefetchInFlightIds.remove(item.id) } }
            } else null

            val tmdbEnrichment = tmdbDeferred?.await()
            val externalOutcome = externalMetaDeferred?.await()
            val externalMeta = (externalOutcome as? ExternalMetaOutcome.Resolved)?.meta

            if (tmdbEnrichment != null) prefetchedTmdbIds.add(item.id)
            if (externalOutcome != null && externalOutcome != ExternalMetaOutcome.Failed) {
                prefetchedExternalMetaIds.add(item.id)
            }

            if (externalMeta != null) {
                updateCatalogItemWithMeta(item.id, externalMeta)
            }
            if (tmdbEnrichment != null) {
                updateCatalogItemWithTmdb(item.id, tmdbEnrichment)
            }

            // MDBList ratings are handled by batch row prefetch
            // (see HomeViewModelMdbListBatchPrefetch.kt).

            if (tmdbEnrichment == null && externalMeta == null) {
                publishFallbackPreviewIfUnmerged(item)
            }

        } finally {
            if (pendingAdjacentPrefetchItemId == item.id) {
                pendingAdjacentPrefetchItemId = null
            }
        }
    }
}

/**
 * Applies enrichment to the collections consumed by the non-modern layouts.
 *
 * [transform] must be pure and idempotent: _uiState.update can retry, and the item is merged in
 * each collection independently.
 */
private fun HomeViewModel.applyEnrichmentToDisplayedRows(
    itemId: String,
    transform: (MetaPreview) -> MetaPreview
) {
    _uiState.update { state ->
        if (state.homeLayout == HomeLayout.MODERN) return@update state
        var changed = false

        fun patch(row: com.nuvio.tv.domain.model.CatalogRow): com.nuvio.tv.domain.model.CatalogRow {
            val index = row.items.indexOfFirst { it.id == itemId }
            if (index < 0) return row
            val merged = transform(row.items[index])
            if (merged == row.items[index]) return row
            changed = true
            return row.copy(items = row.items.toMutableList().apply { set(index, merged) })
        }

        val updatedCatalogRows = state.catalogRows.map(::patch)
        val updatedHomeRows = state.homeRows.map { homeRow ->
            if (homeRow is HomeRow.Catalog) {
                val patched = patch(homeRow.row)
                if (patched === homeRow.row) homeRow else HomeRow.Catalog(patched)
            } else {
                homeRow
            }
        }
        val updatedGridItems = state.gridItems.map { gridItem ->
            if (gridItem is GridItem.Content && gridItem.item.id == itemId) {
                val merged = transform(gridItem.item)
                if (merged == gridItem.item) {
                    gridItem
                } else {
                    changed = true
                    gridItem.copy(item = merged)
                }
            } else {
                gridItem
            }
        }

        if (changed) {
            state.copy(
                catalogRows = updatedCatalogRows,
                homeRows = updatedHomeRows,
                gridItems = updatedGridItems
            )
        } else {
            state
        }
    }
}

private fun HomeViewModel.updateCatalogItemWithTmdb(itemId: String, enrichment: TmdbEnrichment) {
    enrichmentMergedIds.add(itemId)
    val isModernLayout = _uiState.value.homeLayout == HomeLayout.MODERN
    fun mergeItem(currentItem: MetaPreview): MetaPreview {
        var merged = currentItem
        if (currentTmdbSettings.useBasicInfo) {
            merged = merged.copy(
                name = if (isModernLayout) enrichment.localizedTitle ?: merged.name else merged.name,
                description = enrichment.description ?: merged.description,
                genres = if (enrichment.genres.isNotEmpty()) enrichment.genres else merged.genres
            )
        }
        if (currentTmdbSettings.useArtwork) {
            merged = merged.copy(
                background = enrichment.backdrop ?: merged.background,
                logo = enrichment.logo ?: merged.logo
            )
        }
        if (currentTmdbSettings.useDetails) {
            merged = merged.copy(
                runtime = enrichment.runtimeMinutes?.toString() ?: merged.runtime,
                ageRating = enrichment.ageRating?.trim()?.takeIf { it.isNotBlank() } ?: merged.ageRating,
                status = enrichment.status?.trim()?.takeIf { it.isNotBlank() } ?: merged.status,
                country = enrichment.countries?.joinToString(", ")?.takeIf { it.isNotBlank() } ?: merged.country,
                language = enrichment.language?.trim()?.takeIf { it.isNotBlank() } ?: merged.language
            )
        }
        return merged
    }

    updateIndexedCatalogItem(itemId, ::mergeItem)
    clearEnrichmentFailure(itemId)

    applyEnrichmentToDisplayedRows(itemId, ::mergeItem)

    val base = findCatalogItemById(itemId)
    var published: MetaPreview? = null
    _enrichedPreviews.update { current ->
        val existing = current[itemId]
        val target = when {
            existing != null && base != null -> mergeItem(existing.fillMissingMetadataFrom(base))
            existing != null -> mergeItem(existing)
            base != null -> base
            else -> return@update current
        }
        published = target
        putEnrichedPreviewBounded(current, itemId, target)
    }
    published?.let { _lastEnrichedPreview.value = it }
}

internal fun HomeViewModel.updateCatalogItemsMdbListRatingsBatch(
    ratingsByItemId: Map<String, com.nuvio.tv.domain.model.MDBListRatings>
) {
    if (ratingsByItemId.isEmpty()) return
    val order = currentMdbListSettings.ratingOrder
    fun mergeItem(currentItem: MetaPreview, ratings: com.nuvio.tv.domain.model.MDBListRatings): MetaPreview =
        currentItem.copy(
            mdbListRatings = ratings,
            mdbListRatingOrder = order,
            imdbRating = ratings.imdb?.toFloat() ?: currentItem.imdbRating
        )

    ratingsByItemId.forEach { (itemId, ratings) ->
        updateIndexedCatalogItem(itemId) { mergeItem(it, ratings) }
    }

    _uiState.update { state ->
        var changed = false
        val updatedRows = state.catalogRows.map { row ->
            var rowChanged = false
            var mutableItems: MutableList<MetaPreview>? = null
            for (idx in row.items.indices) {
                val item = row.items[idx]
                val ratings = ratingsByItemId[item.id] ?: continue
                val merged = mergeItem(item, ratings)
                if (merged != item) {
                    if (mutableItems == null) {
                        mutableItems = row.items.toMutableList()
                    }
                    mutableItems[idx] = merged
                    rowChanged = true
                }
            }
            if (rowChanged && mutableItems != null) {
                changed = true
                row.copy(items = mutableItems)
            } else {
                row
            }
        }
        if (changed) state.copy(catalogRows = updatedRows) else state
    }

    var lastUpdatedPreview: MetaPreview? = null
    _enrichedPreviews.update { current ->
        var updatedMap: LinkedHashMap<String, MetaPreview>? = null
        ratingsByItemId.forEach { (itemId, ratings) ->
            val existing = current[itemId] ?: return@forEach
            val merged = mergeItem(existing, ratings)
            if (merged != existing) {
                if (updatedMap == null) {
                    updatedMap = LinkedHashMap(current)
                }
                updatedMap!![itemId] = merged
                lastUpdatedPreview = merged
            }
        }
        updatedMap ?: current
    }
    _lastEnrichedPreview.update { current ->
        when {
            current != null && current.id in ratingsByItemId ->
                mergeItem(current, ratingsByItemId.getValue(current.id))
            lastUpdatedPreview != null -> lastUpdatedPreview
            else -> current
        }
    }
}

internal fun HomeViewModel.updateCatalogItemImdbRating(itemId: String, rating: Float) {
    updateIndexedCatalogItem(itemId) { currentItem ->
        currentItem.copy(imdbRating = rating)
    }
    _uiState.update { state ->
        var changed = false
        val updatedRows = state.catalogRows.map { row ->
            val idx = row.items.indexOfFirst { it.id == itemId }
            if (idx < 0) row
            else {
                val updated = row.items[idx].copy(imdbRating = rating)
                if (updated == row.items[idx]) row
                else {
                    changed = true
                    val mutableItems = row.items.toMutableList()
                    mutableItems[idx] = updated
                    row.copy(items = mutableItems)
                }
            }
        }
        if (changed) state.copy(catalogRows = updatedRows) else state
    }
}

private fun HomeViewModel.updateCatalogItemWithMeta(itemId: String, meta: Meta) {
    enrichmentMergedIds.add(itemId)
    val incomingTrailerYtIds = meta.trailerYtIds
    val incomingTrailerUrls = meta.trailerUrls
    val seasonCount = meta.videos
        .asSequence()
        .mapNotNull { it.season }
        .filter { it > 0 }
        .distinct()
        .count()
        .takeIf { it > 0 }

    fun mergeItem(currentItem: MetaPreview): MetaPreview = currentItem.copy(
        background = meta.backdropUrl ?: currentItem.backdropUrl,
        logo = meta.logo ?: currentItem.logo,
        description = meta.description ?: currentItem.description,
        imdbRating = meta.imdbRating ?: currentItem.imdbRating,
        genres = if (meta.genres.isNotEmpty()) meta.genres else currentItem.genres,
        runtime = meta.runtime ?: currentItem.runtime,
        status = meta.status?.trim()?.takeIf { it.isNotBlank() } ?: currentItem.status,
        ageRating = meta.ageRating?.trim()?.takeIf { it.isNotBlank() } ?: currentItem.ageRating,
        language = meta.language?.trim()?.takeIf { it.isNotBlank() } ?: currentItem.language,
        country = meta.country?.trim()?.takeIf { it.isNotBlank() } ?: currentItem.country,
        seasonCount = seasonCount ?: currentItem.seasonCount,
        trailerYtIds = if (incomingTrailerYtIds.isNotEmpty()) incomingTrailerYtIds else currentItem.trailerYtIds,
        trailerUrls = if (incomingTrailerUrls.isNotEmpty()) incomingTrailerUrls else currentItem.trailerUrls
    )

    updateIndexedCatalogItem(itemId, ::mergeItem)
    clearEnrichmentFailure(itemId)

    applyEnrichmentToDisplayedRows(itemId, ::mergeItem)
    val base = findCatalogItemById(itemId)
    var published: MetaPreview? = null
    _enrichedPreviews.update { current ->
        val existing = current[itemId]
        val target = when {
            existing != null && base != null -> mergeItem(existing.fillMissingMetadataFrom(base))
            existing != null -> mergeItem(existing)
            base != null -> base
            else -> return@update current
        }
        published = target
        putEnrichedPreviewBounded(current, itemId, target)
    }
    published?.let { _lastEnrichedPreview.value = it }

    // If external meta brought new trailerYtIds and the item has no trailer resolved yet, retry.
    // Only retry if this item is currently focused — avoid prefetching trailers for adjacent items.
    if ((incomingTrailerYtIds.isNotEmpty() || incomingTrailerUrls.isNotEmpty()) && !trailerPreviewUrlsState.containsKey(itemId) && activeTrailerPreviewItemId == itemId) {
        trailerPreviewNegativeCache.remove(itemId)
        trailerPreviewLoadingIds.remove(itemId)
        // Bump version so any in-flight pipeline for this item treats itself as stale
        // and won't overwrite the retry result with a negative cache entry.
        trailerPreviewRequestVersion++
        val currentItem = findCatalogItemById(itemId) ?: return
        requestTrailerPreviewPipeline(currentItem)
    }
}

/**
 * Fills only missing metadata fields on an item from a background detail-meta fetch without
 * overriding values already supplied by TMDB or an earlier enrichment merge.
 */
private fun HomeViewModel.mergeMissingCatalogMetaFields(itemId: String, meta: Meta) {
    val incomingTrailerYtIds = meta.trailerYtIds
    val incomingTrailerUrls = meta.trailerUrls
    val seasonCount = meta.videos
        .asSequence()
        .mapNotNull { it.season }
        .filter { it > 0 }
        .distinct()
        .count()
        .takeIf { it > 0 }

    fun mergeMissing(currentItem: MetaPreview): MetaPreview = currentItem.copy(
        background = currentItem.background?.takeIf { it.isNotBlank() } ?: meta.backdropUrl,
        logo = currentItem.logo?.takeIf { it.isNotBlank() } ?: meta.logo,
        description = currentItem.description?.takeIf { it.isNotBlank() } ?: meta.description,
        imdbRating = currentItem.imdbRating ?: meta.imdbRating,
        genres = currentItem.genres.ifEmpty { meta.genres },
        runtime = currentItem.runtime?.takeIf { it.isNotBlank() } ?: meta.runtime,
        status = currentItem.status?.takeIf { it.isNotBlank() } ?: meta.status?.trim()?.takeIf { it.isNotBlank() },
        ageRating = currentItem.ageRating?.takeIf { it.isNotBlank() } ?: meta.ageRating?.trim()?.takeIf { it.isNotBlank() },
        language = currentItem.language?.takeIf { it.isNotBlank() } ?: meta.language?.trim()?.takeIf { it.isNotBlank() },
        country = currentItem.country?.takeIf { it.isNotBlank() } ?: meta.country?.trim()?.takeIf { it.isNotBlank() },
        seasonCount = currentItem.seasonCount ?: seasonCount,
        trailerYtIds = currentItem.trailerYtIds.ifEmpty { incomingTrailerYtIds },
        trailerUrls = currentItem.trailerUrls.ifEmpty { incomingTrailerUrls }
    )

    val indexedChanged = updateIndexedCatalogItem(itemId, ::mergeMissing)
    applyEnrichmentToDisplayedRows(itemId, ::mergeMissing)

    var previewChanged = false
    var published: MetaPreview? = null
    val base = findCatalogItemById(itemId)
    _enrichedPreviews.update { current ->
        val existing = current[itemId]
        val target = when {
            existing != null -> {
                val merged = mergeMissing(existing)
                if (merged == existing) return@update current
                merged
            }
            base != null && indexedChanged -> mergeMissing(base)
            else -> return@update current
        }
        previewChanged = true
        published = target
        putEnrichedPreviewBounded(current, itemId, target)
    }
    if (indexedChanged || previewChanged) {
        enrichmentMergedIds.add(itemId)
        clearEnrichmentFailure(itemId)
        published?.let { _lastEnrichedPreview.value = it }
    }
}

private fun HomeViewModel.updateCatalogItemArtworkOnly(itemId: String, meta: Meta) {
    fun mergeItem(currentItem: MetaPreview): MetaPreview = currentItem.copy(
        background = meta.backdropUrl ?: currentItem.backdropUrl,
        logo = meta.logo ?: currentItem.logo
    )

    updateIndexedCatalogItem(itemId, ::mergeItem)

    _uiState.update { state ->
        var changed = false
        val updatedRows = state.catalogRows.map { row ->
            val itemIndex = row.items.indexOfFirst { it.id == itemId }
            if (itemIndex < 0) {
                row
            } else {
                val mergedItem = mergeItem(row.items[itemIndex])
                if (mergedItem == row.items[itemIndex]) {
                    row
                } else {
                    changed = true
                    val mutableItems = row.items.toMutableList()
                    mutableItems[itemIndex] = mergedItem
                    row.copy(items = mutableItems)
                }
            }
        }
        if (changed) state.copy(catalogRows = updatedRows) else state
    }
    findCatalogItemById(itemId)?.let { enriched ->
        _lastEnrichedPreview.value = enriched
        addEnrichedPreview(itemId, enriched)
    }
}

internal suspend fun HomeViewModel.enrichHeroItemsPipeline(
    items: List<MetaPreview>,
    settings: TmdbSettings
): List<MetaPreview> = metaPreviewEnricher.enrich(items, settings, currentMdbListSettings)

internal fun HomeViewModel.replaceGridHeroItemsPipeline(
    gridItems: List<GridItem>,
    heroItems: List<MetaPreview>
): List<GridItem> {
    if (gridItems.isEmpty()) return gridItems
    return gridItems.map { item ->
        if (item is GridItem.Hero) {
            item.copy(items = heroItems)
        } else {
            item
        }
    }
}

internal fun HomeViewModel.heroEnrichmentSignaturePipeline(
    items: List<MetaPreview>,
    settings: TmdbSettings
): String {
    val itemSignature = items.joinToString(separator = "|") { item ->
        "${item.id}:${item.apiType}:${item.name}:${item.backdropUrl}:${item.logo}:${item.poster}"
    }
    return buildString {
        append(settings.enabled)
        append(':')
        append(settings.language)
        append(':')
        append(settings.useArtwork)
        append(':')
        append(settings.useBasicInfo)
        append(':')
        append(settings.useDetails)
        append("::")
        append(itemSignature)
    }
}
