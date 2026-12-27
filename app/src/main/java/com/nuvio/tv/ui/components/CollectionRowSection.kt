@file:OptIn(
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    androidx.tv.material3.ExperimentalTvMaterial3Api::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class
)

package com.nuvio.tv.ui.components

import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.util.contentTextDirection

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import com.nuvio.tv.ui.pointer.Card
import com.nuvio.tv.ui.pointer.pointerHorizontalDragScroll
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.Image
import coil3.compose.AsyncImage
import com.nuvio.tv.domain.model.Collection
import com.nuvio.tv.domain.model.CardDepthSurface
import com.nuvio.tv.domain.model.CollectionFolder
import com.nuvio.tv.domain.model.PosterShape

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun CollectionRowSection(
    collection: Collection,
    onFolderClick: (String, String) -> Unit,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    posterCardStyle: PosterCardStyle = PosterCardDefaults.Style,
    focusedItemIndex: Int = -1,
    onItemFocused: (itemIndex: Int) -> Unit = {},
    onFolderFocused: (collection: Collection, folder: CollectionFolder) -> Unit = { _, _ -> },
    entryFocusRequester: FocusRequester? = null,
    rowFocusRequester: FocusRequester = remember { FocusRequester() }
) {
    val currentOnFolderClick by rememberUpdatedState(onFolderClick)
    val currentOnItemFocused by rememberUpdatedState(onItemFocused)
    val currentOnFolderFocused by rememberUpdatedState(onFolderFocused)
    val itemFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    var lastRequestedFocusKey by remember { mutableStateOf<String?>(null) }
    var lastFocusedItemIndex by remember { mutableIntStateOf(-1) }

    fun folderFocusKey(index: Int, folder: CollectionFolder): String {
        return "collection_${collection.id}_folder_${folder.id}"
    }

    // Clean up stale focus requesters when folders change
    LaunchedEffect(collection.folders) {
        val validKeys = collection.folders.mapIndexedTo(mutableSetOf()) { index, folder ->
            folderFocusKey(index, folder)
        }
        itemFocusRequesters.keys.retainAll(validKeys)
        if (lastRequestedFocusKey !in validKeys) {
            lastRequestedFocusKey = null
        }
    }

    // Request focus on the target item when focusedItemIndex is set
    LaunchedEffect(focusedItemIndex, collection.folders) {
        if (focusedItemIndex >= 0 && focusedItemIndex < collection.folders.size) {
            val targetFolder = collection.folders[focusedItemIndex]
            val targetKey = folderFocusKey(focusedItemIndex, targetFolder)
            if (lastRequestedFocusKey == targetKey) return@LaunchedEffect
            val requester = itemFocusRequesters.getOrPut(targetKey) { FocusRequester() }
            repeat(2) { withFrameNanos { } }
            val focused = runCatching { requester.requestFocus() }.isSuccess
            if (focused) {
                lastRequestedFocusKey = targetKey
            }
        } else {
            lastRequestedFocusKey = null
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = NuvioTheme.spacing.xxxl, end = NuvioTheme.spacing.xxxl, bottom = NuvioTheme.spacing.md),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = collection.title,
                style = MaterialTheme.typography.headlineMedium.copy(
                    textDirection = collection.title.contentTextDirection()
                ),
                color = NuvioTheme.colors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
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

        CompositionLocalProvider(LocalBringIntoViewSpec provides horizontalBringIntoViewSpec) {
            LazyRow(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(rowFocusRequester)
                    .focusRestorer {
                        val visibleIndices = listState.layoutInfo.visibleItemsInfo.map { it.index }
                        val restoreIdx = lastFocusedItemIndex.takeIf { it in visibleIndices }
                            ?: visibleIndices.firstOrNull()
                        restoreIdx?.let { index ->
                            collection.folders.getOrNull(index)?.let { folder ->
                                itemFocusRequesters[folderFocusKey(index, folder)]
                            }
                        }
                            ?: FocusRequester.Default
                    }
                    .pointerHorizontalDragScroll(listState)
                    .focusGroup(),
                contentPadding = PaddingValues(start = NuvioTheme.spacing.xxxl, end = 200.dp),
                horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.lg)
            ) {
                itemsIndexed(
                    items = collection.folders,
                    key = { index, folder -> folderFocusKey(index, folder) },
                    contentType = { _, _ -> "collection_folder" }
                ) { index, folder ->
                    val isEntryTarget by remember(entryFocusRequester, index) {
                        derivedStateOf {
                            val targetIndex = if (lastFocusedItemIndex >= 0) {
                                lastFocusedItemIndex
                            } else {
                                0
                            }
                            entryFocusRequester != null && index == targetIndex
                        }
                    }

                    FolderCard(
                        folder = folder,
                        collection = collection,
                        posterCardStyle = posterCardStyle,
                        onClick = remember(collection.id, folder.id) { { currentOnFolderClick(collection.id, folder.id) } },
                        onFocused = remember(index, folder.id) {
                            {
                                if (lastFocusedItemIndex != index) {
                                    lastFocusedItemIndex = index
                                    currentOnItemFocused(index)
                                }
                                currentOnFolderFocused(collection, folder)
                            }
                        },
                        modifier = if (isEntryTarget) Modifier.focusRequester(entryFocusRequester!!) else Modifier,
                        focusRequester = itemFocusRequesters.getOrPut(
                            folderFocusKey(index, folder)
                        ) { FocusRequester() }
                    )
                }
            }
        } // CompositionLocalProvider
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun FolderCard(
    folder: CollectionFolder,
    collection: Collection,
    posterCardStyle: PosterCardStyle,
    onClick: () -> Unit,
    onFocused: () -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester = remember { FocusRequester() }
) {
    val tileWidth: Dp
    val tileHeight: Dp
    var isFocused by remember { mutableStateOf(false) }
    when (folder.tileShape) {
        PosterShape.POSTER -> { tileWidth = posterCardStyle.width; tileHeight = posterCardStyle.height }
        PosterShape.LANDSCAPE -> { tileWidth = posterCardStyle.width * (16f / 9f); tileHeight = posterCardStyle.width }
        PosterShape.SQUARE -> { tileWidth = posterCardStyle.width; tileHeight = posterCardStyle.width }
    }

    val shape = RoundedCornerShape(posterCardStyle.cornerRadius)
    val cardDepthStyle = LocalCardDepthStyle.current
    val activeImageUrl = collectionFolderCardImageUrl(folder, isFocused)
    val coverRequest = rememberCollectionFolderCover(activeImageUrl)
    val loadedCover = remember(activeImageUrl) { mutableStateOf<Image?>(null) }
    val cardGlow = rememberArtworkBackedCardGlow(
        cover = loadedCover.value,
        isFocused = isFocused,
        fallbackSeed = "${collection.title}:${folder.title}:${folder.coverEmoji.orEmpty()}",
        enabled = collection.focusGlowEnabled
    )

    Card(
        onClick = onClick,
        modifier = modifier
            .width(tileWidth)
            .height(tileHeight)
            .focusRequester(focusRequester)
            .onFocusChanged {
                isFocused = it.isFocused
                if (it.isFocused) onFocused()
            },
        shape = CardDefaults.shape(shape = shape),
        colors = CardDefaults.colors(
            containerColor = NuvioTheme.colors.BackgroundCard,
            focusedContainerColor = NuvioTheme.colors.BackgroundCard
        ),
        border = CardDefaults.border(
            focusedBorder = Border(
                border = NuvioTheme.focusRing.border(posterCardStyle.focusedBorderWidth),
                shape = shape
            )
        ),
        scale = CardDefaults.scale(focusedScale = posterCardStyle.focusedScale),
        glow = cardGlow
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(shape)
                .nuvioCardDepth(
                    shape = shape,
                    surface = CardDepthSurface.POSTERS,
                    style = cardDepthStyle
                )
        ) {
            if (coverRequest != null) {
                AsyncImage(
                    model = coverRequest,
                    contentDescription = if (folder.hideTitle) folder.title else null,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(shape),
                    contentScale = ContentScale.FillBounds,
                    onSuccess = { loadedCover.value = it.result.image }
                )
            } else if (!folder.coverEmoji.isNullOrBlank()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = folder.coverEmoji,
                        fontSize = 48.sp
                    )
                }
            } else {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = folder.title.take(2).uppercase(),
                        style = MaterialTheme.typography.headlineLarge,
                        color = NuvioTheme.colors.TextSecondary
                    )
                }
            }

            // GIF overlay: show on top of cover image or emoji, visible only once loaded
            val focusGifUrl = if (isFocused && folder.focusGifEnabled) folder.focusGifUrl else null
            if (!focusGifUrl.isNullOrBlank()) {
                var gifLoaded by remember(focusGifUrl) { mutableStateOf(false) }
                val gifAlpha by animateFloatAsState(
                    targetValue = if (gifLoaded) 1f else 0f,
                    animationSpec = tween(durationMillis = 200),
                    label = "gifFadeIn"
                )
                AsyncImage(
                    model = focusGifUrl,
                    contentDescription = null,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(shape)
                        .graphicsLayer { alpha = gifAlpha },
                    contentScale = ContentScale.FillBounds,
                    onSuccess = { gifLoaded = true }
                )
            }

            if (!folder.hideTitle) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .padding(NuvioTheme.spacing.sm),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = folder.title,
                        style = MaterialTheme.typography.labelMedium.copy(
                            textDirection = folder.title.contentTextDirection()
                        ),
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}
