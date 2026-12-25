package com.nuvio.tv.ui.screens.detail

import com.nuvio.tv.ui.pointer.pointerHorizontalDragScroll
import com.nuvio.tv.ui.theme.NuvioTheme

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewResponder
import androidx.compose.foundation.relocation.bringIntoViewResponder
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.build.AppFeaturePolicy
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.CardDepthSurface
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.MetaTrailer
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.ui.components.GridContentCard
import com.nuvio.tv.ui.components.PosterCardStyle

private data class TrailerListItem(
    val trailer: MetaTrailer,
    val preview: MetaPreview
)

internal fun localizedTrailerType(type: String?, trailerLabel: String): String? {
    val label = type?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return if (label.equals("Trailer", ignoreCase = true)) trailerLabel else label
}

@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
fun TrailerSection(
    trailers: List<MetaTrailer>,
    listState: LazyListState,
    fallbackThumbnail: String? = null,
    posterCardCornerRadius: Dp = NuvioTheme.spacing.md,
    upFocusRequester: FocusRequester? = null,
    downFocusRequester: FocusRequester? = null,
    sectionFocusRequester: FocusRequester? = null,
    restoreTrailerId: String? = null,
    restoreFocusToken: Int = 0,
    lastFocusedTrailerId: () -> String? = { null },
    onLastFocusedTrailerIdChange: (String) -> Unit = {},
    onRestoreFocusHandled: () -> Unit = {},
    onTrailerFocused: (MetaTrailer) -> Unit = {},
    onTrailerClick: (MetaTrailer) -> Unit,
    windowResetKey: String? = null
) {
    if (trailers.isEmpty()) return

    val trailerFallbackTitle = stringResource(R.string.detail_tab_trailer)
    val trailerItems = remember(trailers, trailerFallbackTitle, fallbackThumbnail) {
        val orderedTrailers = if (AppFeaturePolicy.youTubeTrailerPlaybackEnabled) {
            trailers
        } else {
            trailers.sortedByDescending { it.ytId.isNullOrBlank() && !it.url.isNullOrBlank() }
        }
        orderedTrailers.mapNotNull { trailer ->
            val key = trailer.playbackKey ?: return@mapNotNull null
            val ytId = trailer.ytId?.trim()?.takeIf { it.isNotBlank() }
            val title = trailer.name?.takeIf { it.isNotBlank() }
                ?: localizedTrailerType(trailer.type, trailerFallbackTitle)
                ?: trailerFallbackTitle
            val description = trailer.description
                ?.lines()
                ?.map(String::trim)
                ?.filter(String::isNotBlank)
                ?.joinToString(" • ")
                ?.takeIf(String::isNotBlank)
            val subtitle = description ?: buildList {
                localizedTrailerType(trailer.type, trailerFallbackTitle)?.let(::add)
                trailer.lang?.takeIf { it.isNotBlank() }?.uppercase()?.let(::add)
            }.joinToString(" • ")

            TrailerListItem(
                trailer = trailer,
                preview = MetaPreview(
                    id = key,
                    type = ContentType.MOVIE,
                    name = title,
                    poster = ytId?.let { "https://img.youtube.com/vi/$it/hqdefault.jpg" }
                        ?: trailer.thumbnail
                        ?: fallbackThumbnail,
                    posterShape = PosterShape.LANDSCAPE,
                    background = null,
                    logo = null,
                    description = null,
                    releaseInfo = subtitle.ifBlank { null },
                    imdbRating = null,
                    genres = emptyList(),
                    trailerYtIds = listOfNotNull(ytId),
                    trailerUrls = listOfNotNull(trailer.url?.takeIf { ytId == null }),
                    trailers = listOf(trailer)
                )
            )
        }
    }

    if (trailerItems.isEmpty()) return

    val trailerIds = remember(trailerItems) { trailerItems.map { it.preview.id } }
    listState.keepDetailRowWindow(
        itemIds = trailerIds,
        lazyKeyAt = { index ->
            trailerItems.getOrNull(index)?.let { previewRowLazyKey(index, it.preview.id, it.preview.name) }
        },
        resetKey = windowResetKey
    )

    val firstItemFocusRequester = remember { FocusRequester() }
    val restoreFocusRequester = remember { FocusRequester() }
    val itemFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    fun lastFocusedRequester(): FocusRequester {
        val lastFocusedId = lastFocusedTrailerId()
        return when {
            lastFocusedId == null -> firstItemFocusRequester
            lastFocusedId == restoreTrailerId -> restoreFocusRequester
            lastFocusedId == trailerItems.firstOrNull()?.preview?.id -> firstItemFocusRequester
            else -> itemFocusRequesters.getOrPut(lastFocusedId) { FocusRequester() }
        }
    }

    LaunchedEffect(trailerItems) {
        val validIds = trailerItems.mapTo(mutableSetOf()) { it.preview.id }
        itemFocusRequesters.keys.retainAll(validIds)
    }

    val suppressRestoreScroll = !restoreTrailerId.isNullOrBlank() && restoreFocusToken > 0
    var restorePending by remember(restoreTrailerId, restoreFocusToken) {
        mutableStateOf(suppressRestoreScroll)
    }
    var placedFocused by remember(restoreTrailerId, restoreFocusToken) { mutableStateOf(false) }
    LaunchedEffect(restoreFocusToken, restoreTrailerId, trailerItems) {
        if (restoreFocusToken <= 0 || restoreTrailerId.isNullOrBlank()) return@LaunchedEffect
        if (trailerItems.none { it.preview.id == restoreTrailerId }) return@LaunchedEffect
        restoreFocusRequester.requestFocusAfterFrames(frames = 0)
    }
    val restoreNoScrollResponder = remember {
        object : BringIntoViewResponder {
            override fun calculateRectForParent(localRect: Rect): Rect = Rect.Zero
            override suspend fun bringChildIntoView(localRect: () -> Rect?) {}
        }
    }
    val restoreItemModifier = if (suppressRestoreScroll) {
        Modifier.bringIntoViewResponder(restoreNoScrollResponder)
    } else {
        Modifier
    }

    val landscapeStyle = remember(posterCardCornerRadius) {
        PosterCardStyle(
            width = 260.dp,
            height = 146.dp,
            cornerRadius = posterCardCornerRadius,
            focusedBorderWidth = NuvioTheme.spacing.xxs,
            focusedScale = 1.02f
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = NuvioTheme.spacing.sm, bottom = NuvioTheme.spacing.sm)
    ) {
        LazyRow(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .then(if (sectionFocusRequester != null) Modifier.focusRequester(sectionFocusRequester) else Modifier)
                .focusRestorer {
                    when {
                        restorePending -> restoreFocusRequester
                        else -> lastFocusedRequester()
                    }
                }
                .pointerHorizontalDragScroll(listState)
                .focusGroup(),
            contentPadding = PaddingValues(horizontal = NuvioTheme.spacing.xxxl, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)
        ) {
            itemsIndexed(
                items = trailerItems,
                key = { index, item -> previewRowLazyKey(index, item.preview.id, item.preview.name) }
            ) { index, item ->
                val isRestoreTarget = item.preview.id == restoreTrailerId
                val isFirstItem = index == 0
                val focusRequester = when {
                    isRestoreTarget && restoreFocusToken > 0 -> restoreFocusRequester
                    isFirstItem -> firstItemFocusRequester
                    else -> remember(item.preview.id) {
                        itemFocusRequesters.getOrPut(item.preview.id) { FocusRequester() }
                    }
                }

                Column(
                    modifier = restoreItemModifier.then(
                        if (isRestoreTarget && suppressRestoreScroll) {
                            Modifier.onPlaced {
                                if (placedFocused) return@onPlaced
                                placedFocused = true
                                runCatching { focusRequester.requestFocus() }
                            }
                        } else {
                            Modifier
                        }
                    )
                ) {
                    GridContentCard(
                        item = item.preview,
                        onClick = { onTrailerClick(item.trailer) },
                        posterCardStyle = landscapeStyle,
                        showLabel = true,
                        imageCrossfade = true,
                        focusRequester = focusRequester,
                        upFocusRequester = upFocusRequester,
                        downFocusRequester = downFocusRequester,
                        depthSurface = CardDepthSurface.TRAILERS,
                        onFocused = {
                            onLastFocusedTrailerIdChange(item.preview.id)
                            onTrailerFocused(item.trailer)
                            if (isRestoreTarget && restoreFocusToken > 0) {
                                restorePending = false
                                onRestoreFocusHandled()
                            }
                        }
                    )

                    val subtitle = item.preview.releaseInfo
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = NuvioTheme.colors.TextTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .width(landscapeStyle.width)
                                .padding(start = NuvioTheme.spacing.xxs, end = NuvioTheme.spacing.xxs, top = NuvioTheme.spacing.xxs)
                        )
                    }
                }
            }
        }
    }
}
