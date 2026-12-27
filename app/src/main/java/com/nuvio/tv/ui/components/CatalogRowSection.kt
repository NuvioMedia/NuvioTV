package com.nuvio.tv.ui.components

import androidx.compose.ui.semantics.clearAndSetSemantics

import com.nuvio.tv.ui.theme.NuvioTheme

import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextDirection
import com.nuvio.tv.R
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import com.nuvio.tv.ui.pointer.Card
import com.nuvio.tv.ui.pointer.pointerHorizontalDragScroll
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.stableKey
import com.nuvio.tv.domain.model.stableItemKeys
import com.nuvio.tv.domain.model.CardDepthSurface
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.stableItemKey
import com.nuvio.tv.domain.model.stableItemKeys
import com.nuvio.tv.domain.model.PLACEHOLDER_IMAGE_URL
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.ui.util.formatAddonTypeLabel
import com.nuvio.tv.ui.util.localizedContentType
import com.nuvio.tv.ui.util.contentTextDirection
import androidx.compose.ui.platform.LocalContext

@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
fun CatalogRowSection(
    catalogRow: CatalogRow,
    onItemClick: (String, String, String) -> Unit,
    onSeeAll: () -> Unit = {},
    showSeeAll: Boolean = catalogRow.hasMore || catalogRow.items.size >= 15,
    seeAllLabel: String? = null,
    posterCardStyle: PosterCardStyle = PosterCardDefaults.Style,
    showPosterLabels: Boolean = true,
    showImdbRatings: Boolean = true,
    showAddonName: Boolean = true,
    showCatalogTypeSuffix: Boolean = true,
    focusedPosterBackdropExpandEnabled: Boolean = false,
    focusedPosterBackdropExpandDelaySeconds: Int = 3,
    focusedPosterBackdropTrailerEnabled: Boolean = false,
    focusedPosterBackdropTrailerMuted: Boolean = true,
    descriptionAutoScrollEnabled: Boolean = false,
    trailerPreviewUrls: Map<String, String> = emptyMap(),
    trailerPreviewAudioUrls: Map<String, String> = emptyMap(),
    onRequestTrailerPreview: (MetaPreview) -> Unit = {},
    onItemFocus: (MetaPreview) -> Unit = {},
    isItemWatched: (MetaPreview) -> Boolean = { false },
    onItemLongPress: (MetaPreview, String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
    enableRowFocusRestorer: Boolean = true,
    initialScrollIndex: Int = 0,
    /** Used only for initial focus restore (e.g. returning from detail screen). */
    focusedItemIndex: Int = -1,
    /** Persisted focus index from parent — used only by focusRestorer to
     *  survive LazyColumn recycling.  Does NOT trigger a focus request. */
    restorerFocusedIndex: Int = -1,
    /** Clears the remembered focus index when this changes, including when the new content has
     *  the same items. */
    focusResetToken: String? = null,
    onItemFocused: (itemIndex: Int) -> Unit = {},
    rowFocusRequester: FocusRequester? = null,
    /** FocusRequester that will be attached to the first-or-last-focused card.
     *  Wide elements above (CW, collections) can point their D-pad down here. */
    entryFocusRequester: FocusRequester? = null,
    upFocusRequester: FocusRequester? = null,
    listState: LazyListState = rememberLazyListState(initialFirstVisibleItemIndex = initialScrollIndex)
) {
    val catalogRowKey = remember(catalogRow) { catalogRow.stableKey() }
    val rowItemIdentities = remember(catalogRow.items) { catalogRow.stableItemKeys() }

    // Item keys carry item identity, which the placeholder the ring sits on loses when real data
    // arrives: its key changes and Compose tears the focused node down. Lend that one card a
    // positional key for as long as the ring can be on it, so the node is reused instead.
    //
    // Armed from the item id, not a loading flag: a lazily loaded catalog composes its row
    // before loading starts and would never see the flag go up.
    val firstCardKey = remember(catalogRowKey) { catalogRowKey + "__first" }
    val firstIsPlaceholder = catalogRow.items.firstOrNull()?.id?.startsWith("__placeholder_") == true
    val pinFirstCard = remember(catalogRowKey) { mutableStateOf(firstIsPlaceholder) }
    val pinSpent = remember(catalogRowKey) { mutableStateOf(false) }
    // Lent to the card, not the slot: slot 0 would hand the key to whatever lands there.
    val pinnedItemKey = remember(catalogRowKey) { mutableStateOf<String?>(null) }
    if (firstIsPlaceholder && !pinSpent.value) pinFirstCard.value = true
    if (pinFirstCard.value && !firstIsPlaceholder && pinnedItemKey.value == null) {
        pinnedItemKey.value = rowItemIdentities.firstOrNull()
    }

    fun rowItemFocusKey(index: Int, item: MetaPreview): String {
        val identity = rowItemIdentities.getOrElse(index) { catalogRow.stableItemKey(item) }
        if (!pinFirstCard.value) return identity
        val pinned = pinnedItemKey.value
        return when {
            pinned != null -> if (identity == pinned) firstCardKey else identity
            index == 0 -> firstCardKey
            else -> identity
        }
    }

    val seeAllCardShape = RoundedCornerShape(posterCardStyle.cornerRadius)
    val internalRowFocusRequester = remember { FocusRequester() }
    val resolvedRowFocusRequester = rowFocusRequester ?: internalRowFocusRequester
    val itemFocusRequestersByKey = remember { mutableMapOf<String, FocusRequester>() }
    var lastRequestedFocusItemKey by remember { mutableStateOf<String?>(null) }
    val lastFocusedItemIndex = remember { mutableIntStateOf(-1) }
    // Item keys as they were when lastFocusedItemIndex was recorded, so the index can be
    // relocated when the row changes instead of pointing at whatever took that slot.
    val previousRowItemKeys = remember { mutableStateOf<List<String>>(emptyList()) }
    // Update during composition so focusRestorer sees the reset immediately.
    val lastFocusResetToken = remember { mutableStateOf(focusResetToken) }
    if (lastFocusResetToken.value != focusResetToken) {
        lastFocusResetToken.value = focusResetToken
        lastFocusedItemIndex.intValue = -1
    }
    // Runs during composition, not in an effect: focusRestorer below is driven by the user and
    // can fire before an effect would have relocated the index, which would restore focus onto
    // whatever took that slot.
    if (previousRowItemKeys.value !== rowItemIdentities) {
        val storedIndex = lastFocusedItemIndex.intValue
        val previousKeys = previousRowItemKeys.value
        if (storedIndex >= 0 && previousKeys.isNotEmpty()) {
            val wanted = previousKeys.getOrNull(storedIndex)
            val relocated = wanted?.let { rowItemIdentities.indexOf(it) } ?: -1
            if (relocated != storedIndex) lastFocusedItemIndex.intValue = relocated
        }
        previousRowItemKeys.value = rowItemIdentities
    }

    val blockingFocusExit = remember { mutableStateOf(false) }
    val rowHasFocusRef = remember { mutableStateOf(false) }
    val firstItemId = catalogRow.items.firstOrNull()?.id
    val wasPlaceholderRef = remember { mutableStateOf(firstItemId?.startsWith("__placeholder_") == true) }
    val isNowReal = firstItemId?.startsWith("__placeholder_") != true

    if (wasPlaceholderRef.value && isNowReal && rowHasFocusRef.value) {
        blockingFocusExit.value = true
    }
    wasPlaceholderRef.value = firstItemId?.startsWith("__placeholder_") == true

    // Released once the ring has left the row: swapping the node earlier is visible for nothing.
    if (pinFirstCard.value && !firstIsPlaceholder && !rowHasFocusRef.value) {
        pinFirstCard.value = false
        pinnedItemKey.value = null
        pinSpent.value = true
    }

    LaunchedEffect(blockingFocusExit.value) {
        if (!blockingFocusExit.value) return@LaunchedEffect
        val targetKey = rowItemFocusKey(0, catalogRow.items.firstOrNull() ?: run {
            blockingFocusExit.value = false
            return@LaunchedEffect
        })
        repeat(15) {
            val req = itemFocusRequestersByKey[targetKey]
            if (req != null) {
                val ok = runCatching { req.requestFocus(); true }.getOrDefault(false)
                if (ok) { blockingFocusExit.value = false; return@LaunchedEffect }
            }
            withFrameNanos { }
        }
        blockingFocusExit.value = false
    }

    val latestOnItemClick by rememberUpdatedState(onItemClick)
    val latestOnSeeAll by rememberUpdatedState(onSeeAll)
    val latestOnItemFocus by rememberUpdatedState(onItemFocus)
    val latestIsItemWatched by rememberUpdatedState(isItemWatched)
    val latestOnItemLongPress by rememberUpdatedState(onItemLongPress)
    val latestOnItemFocused by rememberUpdatedState(onItemFocused)
    val latestOnRequestTrailerPreview by rememberUpdatedState(onRequestTrailerPreview)

    LaunchedEffect(catalogRow.items) {
        val validKeys = catalogRow.items.mapIndexedTo(mutableSetOf()) { index, item ->
            rowItemFocusKey(index, item)
        }
        itemFocusRequestersByKey.keys.retainAll(validKeys)
        if (lastRequestedFocusItemKey !in validKeys) {
            lastRequestedFocusItemKey = null
        }
    }

    // Restore focus from saved state when focusedItemIndex is set.
    LaunchedEffect(focusedItemIndex, catalogRow.items) {
        if (focusedItemIndex >= 0 && focusedItemIndex < catalogRow.items.size) {
            val targetItem = catalogRow.items[focusedItemIndex]
            val targetItemKey = rowItemFocusKey(focusedItemIndex, targetItem)
            if (lastRequestedFocusItemKey == targetItemKey) return@LaunchedEffect
            val requester = itemFocusRequestersByKey.getOrPut(targetItemKey) { FocusRequester() }
            if (!listState.isScrollInProgress) {
                runCatching { listState.scrollToItem(focusedItemIndex) }
            }
            var focused = false
            for (attempt in 0 until 6) {
                withFrameNanos { }
                runCatching { requester.requestFocus() }
                withFrameNanos { }
                focused = lastFocusedItemIndex.intValue == focusedItemIndex
                if (focused) break
            }
            if (focused) {
                lastRequestedFocusItemKey = targetItemKey
            }
        } else {
            lastRequestedFocusItemKey = null
        }
    }

    val directionalFocusModifier = if (upFocusRequester != null) {
        Modifier.focusProperties { up = upFocusRequester }
    } else {
        Modifier
    }

    val catalogContext = LocalContext.current
    val typeLabel = remember(catalogRow.rawType, catalogRow.apiType, catalogContext) {
        val raw = catalogRow.rawType.takeIf { it.isNotBlank() } ?: catalogRow.apiType
        localizedContentType(catalogContext, raw)
    }
    val catalogTitle = remember(catalogRow.catalogName, typeLabel, showCatalogTypeSuffix) {
        val formattedName = catalogRow.catalogName.replaceFirstChar { it.uppercase() }
        if (formattedName.isBlank()) ""
        else if (showCatalogTypeSuffix && typeLabel.isNotEmpty()) "$formattedName - $typeLabel" else formattedName
    }

    Column(modifier = modifier.fillMaxWidth().then(
        if (blockingFocusExit.value) {
            Modifier.focusProperties {
                up = FocusRequester.Cancel
                down = FocusRequester.Cancel
            }
        } else Modifier
    )) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = NuvioTheme.spacing.xxxl, end = NuvioTheme.spacing.xxxl, bottom = NuvioTheme.spacing.md),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs)) {
                Text(
                    text = catalogTitle.ifBlank { " " },
                    style = MaterialTheme.typography.headlineMedium.copy(
                        textDirection = catalogTitle.contentTextDirection()
                    ),
                    color = if (catalogTitle.isBlank()) Color.Transparent else NuvioTheme.colors.TextPrimary,
                    maxLines = 3,
                    overflow = TextOverflow.Clip
                )
                if (showAddonName) {
                    val addonText = if (catalogTitle.isBlank()) " " else stringResource(R.string.catalog_from_addon, catalogRow.addonName)
                    Text(
                        text = addonText,
                        style = MaterialTheme.typography.labelMedium.copy(
                            textDirection = addonText.contentTextDirection()
                        ),
                        color = if (catalogTitle.isBlank()) Color.Transparent else NuvioTheme.colors.TextTertiary
                    )
                }
            }
        }

        val density = LocalDensity.current
        val defaultBringIntoViewSpec = LocalBringIntoViewSpec.current
        val layoutDirection = LocalLayoutDirection.current
        val isRtl = layoutDirection == LayoutDirection.Rtl
        val horizontalBringIntoViewSpec = remember(density, defaultBringIntoViewSpec, isRtl) {
            val startPx = with(density) { NuvioTheme.spacing.xxxl.roundToPx() }
            @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
            object : BringIntoViewSpec {
                override val scrollAnimationSpec: AnimationSpec<Float> =
                    defaultBringIntoViewSpec.scrollAnimationSpec
                override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
                    val childSize = kotlin.math.abs(size)
                    if (isRtl) {
                        val childSmallerThanParent = childSize <= containerSize
                        val initialTarget = containerSize - startPx.toFloat()
                        val targetForTrailingEdge =
                            if (childSmallerThanParent && initialTarget < childSize) {
                                childSize
                            } else {
                                initialTarget
                            }
                        return (offset + size) - targetForTrailingEdge
                    } else {
                        val target = startPx.toFloat()
                        val space = containerSize - target
                        val leading = if (childSize <= containerSize && space < childSize) containerSize - childSize else target
                        return offset - leading
                    }
                }
            }
        }

        val usesPlaceholderShimmer = catalogRow.isLoading &&
            catalogRow.items.firstOrNull()?.poster == PLACEHOLDER_IMAGE_URL
        val placeholderShimmerOffsetState = if (usesPlaceholderShimmer) {
            rememberPlaceholderShimmerOffsetState(label = "classicPlaceholderShimmer")
        } else {
            null
        }

        CompositionLocalProvider(LocalBringIntoViewSpec provides horizontalBringIntoViewSpec) {
        LazyRow(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { rowHasFocusRef.value = it.hasFocus }
                .focusRequester(resolvedRowFocusRequester)
                .focusRestorer {
                    if (enableRowFocusRestorer) {
                        val visibleIndices = listState.layoutInfo.visibleItemsInfo
                            .map { it.index }
                            .filter { it in catalogRow.items.indices }
                        val preferredIndex = if (lastFocusedItemIndex.intValue >= 0) {
                            lastFocusedItemIndex.intValue
                        } else {
                            restorerFocusedIndex
                        }
                        val idx = preferredIndex.takeIf { it in visibleIndices }
                            ?: visibleIndices.firstOrNull()
                        idx?.let { visibleIndex ->
                            catalogRow.items.getOrNull(visibleIndex)?.let { item ->
                                itemFocusRequestersByKey[rowItemFocusKey(visibleIndex, item)]
                            }
                        }
                            ?: FocusRequester.Default
                    } else {
                        FocusRequester.Default
                    }
                }
                .pointerHorizontalDragScroll(listState)
                .focusGroup(),
            contentPadding = PaddingValues(start = NuvioTheme.spacing.xxxl, end = 200.dp),
            horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.lg)
        ) {
            itemsIndexed(
                items = catalogRow.items,
                key = { index, item ->
                    rowItemFocusKey(index, item)
                },
                contentType = { _, _ -> "catalog_card" } // All cards share the same composable tree for reuse
            ) { index, item ->
                val isEntryTarget by remember(entryFocusRequester, index) {
                    derivedStateOf {
                        val targetIndex = if (lastFocusedItemIndex.intValue >= 0) {
                            lastFocusedItemIndex.intValue
                        } else {
                            0
                        }
                        entryFocusRequester != null && index == targetIndex
                    }
                }
                val cardFocusRequester = itemFocusRequestersByKey.getOrPut(
                    rowItemFocusKey(index, item)
                ) { FocusRequester() }

                val isPlaceholder = item.id.startsWith("__placeholder_")
                val isNonFirstPlaceholder = isPlaceholder && index > 0
                val onItemClickStable = remember(item.id, catalogRow.addonBaseUrl) {
                    { if (!isPlaceholder) latestOnItemClick(item.id, item.apiType, catalogRow.addonBaseUrl) }
                }
                val onItemLongPressStable = remember(item.id, catalogRow.addonBaseUrl) {
                    { if (!isPlaceholder) latestOnItemLongPress(item, catalogRow.addonBaseUrl) }
                }
                val onFocusStable = remember(index) {
                    { focusedItem: MetaPreview ->
                        latestOnItemFocus(focusedItem)
                        lastFocusedItemIndex.intValue = index
                        latestOnItemFocused(index)
                    }
                }

                val trailerPreviewUrl = if (focusedPosterBackdropTrailerEnabled) {
                    remember(item.id, trailerPreviewUrls) {
                        derivedStateOf { trailerPreviewUrls[item.id] }
                    }.value
                } else {
                    null
                }
                val trailerPreviewAudioUrl = if (focusedPosterBackdropTrailerEnabled) {
                    remember(item.id, trailerPreviewAudioUrls) {
                        derivedStateOf { trailerPreviewAudioUrls[item.id] }
                    }.value
                } else {
                    null
                }

                ContentCard(
                    item = item,
                    posterCardStyle = posterCardStyle,
                    showLabels = showPosterLabels,
                    showImdbRatings = showImdbRatings,
                    placeholderShimmerOffsetState = placeholderShimmerOffsetState,
                    focusedPosterBackdropExpandEnabled = focusedPosterBackdropExpandEnabled,
                    focusedPosterBackdropExpandDelaySeconds = focusedPosterBackdropExpandDelaySeconds,
                    focusedPosterBackdropTrailerEnabled = focusedPosterBackdropTrailerEnabled,
                    focusedPosterBackdropTrailerMuted = focusedPosterBackdropTrailerMuted,
                    descriptionAutoScrollEnabled = descriptionAutoScrollEnabled,
                    trailerPreviewUrl = trailerPreviewUrl,
                    trailerPreviewAudioUrl = trailerPreviewAudioUrl,
                    onRequestTrailerPreview = latestOnRequestTrailerPreview,
                    isWatched = latestIsItemWatched(item),
                    onFocus = onFocusStable,
                    onBackdropExpandedChanged = null,
                    onClick = onItemClickStable,
                    onLongPress = onItemLongPressStable,
                    modifier = Modifier
                        .then(directionalFocusModifier)
                        .then(
                            if (isNonFirstPlaceholder) Modifier.focusProperties { canFocus = false }
                            else Modifier
                        )
                        .then(
                            if (isEntryTarget) Modifier.focusRequester(entryFocusRequester!!) else Modifier
                        ),
                    focusRequester = cardFocusRequester
                )
            }

            if (!showSeeAll && catalogRow.isLoading) {
                item(key = "${catalogRow.type}_${catalogRow.catalogId}_loading") {
                    val cardDepthStyle = LocalCardDepthStyle.current
                    val globalLandscape = LocalLandscapePosterMode.current
                    val loadingCardWidth = if (globalLandscape) posterCardStyle.height else posterCardStyle.width
                    val loadingCardHeight = if (globalLandscape) posterCardStyle.height / PosterShape.LANDSCAPE.aspectRatio() else posterCardStyle.height
                    Card(
                        onClick = {},
                        modifier = Modifier
                            .width(loadingCardWidth)
                            .height(loadingCardHeight)
                              .clearAndSetSemantics {}
                              .focusProperties { canFocus = false },
                        shape = CardDefaults.shape(shape = seeAllCardShape),
                        colors = CardDefaults.colors(
                            containerColor = NuvioTheme.colors.BackgroundCard,
                            focusedContainerColor = NuvioTheme.colors.BackgroundCard
                        )
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(seeAllCardShape)
                                .nuvioCardDepth(
                                    shape = seeAllCardShape,
                                    surface = CardDepthSurface.POSTERS,
                                    style = cardDepthStyle
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            LoadingIndicator()
                        }
                    }
                }
            }
            if (showSeeAll) {
                item(key = "${catalogRow.type}_${catalogRow.catalogId}_see_all") {
                    val cardDepthStyle = LocalCardDepthStyle.current
                    val globalLandscape = LocalLandscapePosterMode.current
                    val seeAllCardWidth = if (globalLandscape) posterCardStyle.height else posterCardStyle.width
                    val seeAllCardHeight = if (globalLandscape) posterCardStyle.height / PosterShape.LANDSCAPE.aspectRatio() else posterCardStyle.height
                    Card(
                        onClick = onSeeAll,
                        modifier = Modifier
                            .width(seeAllCardWidth)
                            .height(seeAllCardHeight)
                            .then(directionalFocusModifier),
                        shape = CardDefaults.shape(shape = seeAllCardShape),
                        colors = CardDefaults.colors(
                            containerColor = NuvioTheme.colors.BackgroundCard,
                            focusedContainerColor = NuvioTheme.colors.BackgroundCard
                        ),
                        border = CardDefaults.border(
                            focusedBorder = Border(
                                border = NuvioTheme.focusRing.border(posterCardStyle.focusedBorderWidth),
                                shape = seeAllCardShape
                            )
                        ),
                        scale = CardDefaults.scale(focusedScale = posterCardStyle.focusedScale)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(seeAllCardShape)
                                .nuvioCardDepth(
                                    shape = seeAllCardShape,
                                    surface = CardDepthSurface.POSTERS,
                                    style = cardDepthStyle
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                    contentDescription = null,
                                    modifier = Modifier.size(NuvioTheme.spacing.xxl),
                                    tint = NuvioTheme.colors.TextSecondary
                                )
                                Spacer(modifier = Modifier.height(NuvioTheme.spacing.sm))
                                Text(
                                    text = seeAllLabel ?: stringResource(R.string.action_see_all),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = NuvioTheme.colors.TextSecondary
                                )
                            }
                        }
                    }
                }
            }
        }
        } // CompositionLocalProvider
    }
}
