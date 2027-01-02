package com.nuvio.tv.ui.screens.detail

import com.nuvio.tv.core.util.formatRuntimeMinutes
import com.nuvio.tv.ui.util.RtlKeyUtils
import com.nuvio.tv.ui.util.isRtlLayout
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.BorderStroke
import com.nuvio.tv.ui.theme.NuvioPrimitives
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nuvio.tv.core.util.parseEpisodeReleaseLocalDate
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.imageLoader
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.allowRgb565
import coil3.request.crossfade
import coil3.request.transformations
import com.nuvio.tv.R
import com.nuvio.tv.core.tracking.TrackingMediaReference
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.Video
import com.nuvio.tv.domain.model.EpisodeOptionsOverlayStyle
import com.nuvio.tv.ui.components.FocusMarqueeText
import com.nuvio.tv.ui.components.ImdbRatingSourceLabel
import com.nuvio.tv.ui.components.LightweightCard
import com.nuvio.tv.ui.components.MonochromePosterPlaceholder
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.components.RewatchMarker
import com.nuvio.tv.ui.components.WatchedMarker
import com.nuvio.tv.ui.components.artwork.artworkTabColor
import com.nuvio.tv.ui.theme.NuvioMotion
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.domain.model.CardDepthSurface
import com.nuvio.tv.ui.components.LocalCardDepthStyle
import com.nuvio.tv.ui.components.nuvioCardDepth
import android.text.format.DateFormat
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.math.ceil
import com.nuvio.tv.ui.screens.home.NuvioFastText
import com.nuvio.tv.ui.util.contentTextDirection
import com.nuvio.tv.ui.util.localizeEpisodeTitle
import com.nuvio.tv.ui.util.SmoothDownscaleTransformation
import com.nuvio.tv.ui.util.rememberLongPressKeyTracker
import com.nuvio.tv.ui.util.toAbsoluteAlignment

private const val EPISODE_CARD_CONTENT_TYPE = "episode_card"
private val episodeRuntimeLabels = java.util.concurrent.ConcurrentHashMap<Pair<Locale, Int>, String>()
private val episodeDateFormatters = java.util.concurrent.ConcurrentHashMap<Locale, java.time.format.DateTimeFormatter>()
private const val EPISODE_SCROLL_REPEAT_THROTTLE_MS = 80L
private const val EPISODE_RESTORE_FALLBACK_MS = 250L
private const val EPISODE_RESTORE_FOCUS_ATTEMPTS = 24
private const val EPISODE_OVERLAY_PREFETCH_DELAY_MS = 120L
private const val SEASON_POSTER_ASPECT = 2f / 3f
private val SEASON_TAB_POSTER_HEIGHT = 150.dp
private val SEASON_TAB_POSTER_CORNER_RADIUS = 6.dp

@Immutable
data class SeasonPosterTabsStyle(
    val posters: Map<Int, String?>
)

/** Display order of the season tabs: regular seasons ascending, specials (season 0) last. */
internal fun seasonTabOrder(seasons: List<Int>): List<Int> {
    val regularSeasons = seasons.filter { it > 0 }.sorted()
    val specials = seasons.filter { it == 0 }
    return regularSeasons + specials
}

internal fun resolveSeasonPosters(meta: Meta, seasons: List<Int>): Map<Int, String>? {
    val posters = seasons.mapNotNull { season ->
        val poster = meta.videos.firstNotNullOfOrNull { video ->
            video.seasonPoster?.takeIf { video.season == season && it.isNotBlank() }
        } ?: meta.seasonPosters[season]?.takeIf { it.isNotBlank() }
        poster?.let { season to it }
    }.toMap()
    return posters.takeIf { it.isNotEmpty() }
}

@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalFoundationApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun SeasonTabs(
    seasons: List<Int>,
    selectedSeason: Int,
    onSeasonSelected: (Int) -> Unit,
    onSeasonLongPress: (Int) -> Unit = {},
    selectedTabFocusRequester: FocusRequester,
    upFocusRequester: FocusRequester? = null,
    downFocusRequester: FocusRequester? = null,
    isFocusEnabled: Boolean = true,
    posterStyle: SeasonPosterTabsStyle? = null
) {
    // Move season 0 (specials) to the end
    val sortedSeasons = remember(seasons) { seasonTabOrder(seasons) }

    val isRtl = isRtlLayout()
    val initialSeasonIndex = remember(sortedSeasons, selectedSeason) {
        sortedSeasons.indexOf(selectedSeason).coerceAtLeast(0)
    }
    val lazyListState = rememberLazyListState(initialFirstVisibleItemIndex = initialSeasonIndex)

    var pendingSeason by remember { mutableStateOf<Int?>(null) }
    var seasonRowHasFocus by remember { mutableStateOf(false) }
    var lastHorizontalKeyRepeatTime by remember { mutableStateOf(0L) }
    val currentOnSeasonSelected by rememberUpdatedState(onSeasonSelected)
    val currentFocusEnabled by rememberUpdatedState(isFocusEnabled)
    val currentOnSeasonLongPress by rememberUpdatedState(onSeasonLongPress)
    val onTabClick: (Int) -> Unit = remember { { season -> currentOnSeasonSelected(season) } }
    val onTabLongPress: (Int) -> Unit = remember { { season -> currentOnSeasonLongPress(season) } }
    val onTabFocused: (Int, Boolean) -> Unit = remember {
        { season, isSelected ->
            if (currentFocusEnabled) {
                pendingSeason = if (isSelected) null else season
            }
        }
    }
    LaunchedEffect(isFocusEnabled) {
        if (!isFocusEnabled) pendingSeason = null
    }
    LaunchedEffect(pendingSeason) {
        val target = pendingSeason ?: return@LaunchedEffect
        delay(150)
        if (pendingSeason != target) return@LaunchedEffect
        currentOnSeasonSelected(target)
        if (pendingSeason == target) pendingSeason = null
    }

    LaunchedEffect(sortedSeasons, selectedSeason) {
        val selectedIndex = sortedSeasons.indexOf(selectedSeason)
        if (seasonRowHasFocus || selectedIndex < 0) return@LaunchedEffect
        lazyListState.requestScrollToItem(selectedIndex)
    }

    val defaultBringIntoViewSpec = LocalBringIntoViewSpec.current
    val rowStartPaddingPx = with(LocalDensity.current) { NuvioTheme.spacing.xxxl.toPx() }
    val seasonBringIntoViewSpec = remember(defaultBringIntoViewSpec, rowStartPaddingPx, isRtl) {
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        object : BringIntoViewSpec {
            override val scrollAnimationSpec: AnimationSpec<Float> = defaultBringIntoViewSpec.scrollAnimationSpec

            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
                if (isRtl) {
                    (offset + size) - (containerSize - rowStartPaddingPx)
                } else {
                    offset - rowStartPaddingPx
                }
        }
    }

    CompositionLocalProvider(LocalBringIntoViewSpec provides seasonBringIntoViewSpec) {
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { seasonRowHasFocus = it.hasFocus }
                .onPreviewKeyEvent { event ->
                    val native = event.nativeKeyEvent
                    val isHorizontalKey = native.keyCode == AndroidKeyEvent.KEYCODE_DPAD_LEFT ||
                        native.keyCode == AndroidKeyEvent.KEYCODE_DPAD_RIGHT
                    if (
                        isHorizontalKey &&
                        native.action == AndroidKeyEvent.ACTION_DOWN &&
                        native.repeatCount > 0
                    ) {
                        val now = System.currentTimeMillis()
                        if (now - lastHorizontalKeyRepeatTime < EPISODE_SCROLL_REPEAT_THROTTLE_MS) {
                            return@onPreviewKeyEvent true
                        }
                        lastHorizontalKeyRepeatTime = now
                    }
                    false
                }
                .focusProperties {
                    onEnter = {
                        if (pendingSeason != null) {
                            cancelFocusChange()
                        } else {
                            selectedTabFocusRequester.requestFocus()
                        }
                    }
                }
                .focusGroup(),
            state = lazyListState,
            contentPadding = PaddingValues(horizontal = NuvioTheme.spacing.xxxl, vertical = NuvioTheme.spacing.xl),
            horizontalArrangement = Arrangement.spacedBy(if (posterStyle != null) NuvioTheme.spacing.lg else NuvioTheme.spacing.md)
        ) {
            items(sortedSeasons, key = { it }) { season ->
                val isSelected = season == selectedSeason
                val seasonFocusRequester = if (isSelected) {
                    selectedTabFocusRequester
                } else {
                    remember(season) { FocusRequester() }
                }
                SeasonTab(
                    season = season,
                    isSelected = isSelected,
                    isLeftEdge = if (isRtl) season == sortedSeasons.last() else season == sortedSeasons.first(),
                    isRightEdge = if (isRtl) season == sortedSeasons.first() else season == sortedSeasons.last(),
                    isFocusEnabled = isFocusEnabled,
                    rowHasFocus = isSelected && seasonRowHasFocus,
                    isPosterMode = posterStyle != null,
                    posterUrl = posterStyle?.posters?.get(season),
                    focusRequester = seasonFocusRequester,
                    upFocusRequester = upFocusRequester,
                    downFocusRequester = downFocusRequester.takeIf { isSelected },
                    onClick = onTabClick,
                    onLongPress = onTabLongPress,
                    onFocused = onTabFocused
                )
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun SeasonTab(
    season: Int,
    isSelected: Boolean,
    isLeftEdge: Boolean,
    isRightEdge: Boolean,
    isFocusEnabled: Boolean,
    rowHasFocus: Boolean,
    isPosterMode: Boolean,
    posterUrl: String?,
    focusRequester: FocusRequester,
    upFocusRequester: FocusRequester?,
    downFocusRequester: FocusRequester?,
    onClick: (Int) -> Unit,
    onLongPress: (Int) -> Unit,
    onFocused: (Int, Boolean) -> Unit
) {
    val tabShape = remember(isPosterMode) {
        RoundedCornerShape(if (isPosterMode) SEASON_TAB_POSTER_CORNER_RADIUS else 20.dp)
    }
    val tabBorder = CardDefaults.border(
        focusedBorder = Border(
            border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
            shape = tabShape
        )
    )
    val selectedPosterTabBorder = CardDefaults.border(
        border = Border(
            border = BorderStroke(NuvioTheme.spacing.hairline, NuvioTheme.colors.TextPrimary.copy(alpha = 0.25f)),
            shape = tabShape
        ),
        focusedBorder = Border(
            border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
            shape = tabShape
        )
    )
    val tabScale = CardDefaults.scale(focusedScale = 1.0f)
    val textSecondary = NuvioTheme.extendedColors.textSecondary
    var isFocused by remember { mutableStateOf(false) }
    var longPressTriggered by remember { mutableStateOf(false) }
    val longPressKeyTracker = rememberLongPressKeyTracker()
    val label = if (season == 0) stringResource(R.string.episodes_specials) else stringResource(R.string.episodes_season, season)
    val isHighlighted = isFocused || (isSelected && !rowHasFocus)
    val containerColor by animateColorAsState(
        targetValue = artworkTabColor(isSelected && !isPosterMode, NuvioTheme.colors.SurfaceVariant),
        animationSpec = NuvioMotion.mediumTween(),
        label = "seasonTabContainer"
    )
    val textColor by animateColorAsState(
        targetValue = when {
            isFocused -> NuvioTheme.colors.OnSecondary
            isSelected -> NuvioTheme.colors.TextPrimary
            else -> textSecondary
        },
        animationSpec = if (isFocused) snap() else NuvioMotion.mediumTween(),
        label = "seasonTabText"
    )

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Card(
            onClick = {
                if (longPressTriggered) {
                    longPressTriggered = false
                } else {
                    onClick(season)
                }
            },
            modifier = Modifier
                .focusRequester(focusRequester)
                .focusProperties {
                    canFocus = isFocusEnabled
                    if (isRightEdge) right = FocusRequester.Cancel
                    if (isLeftEdge) left = FocusRequester.Cancel
                    if (isSelected && downFocusRequester != null) {
                        down = downFocusRequester
                    }
                    if (upFocusRequester != null) {
                        up = upFocusRequester
                    }
                }
                .onFocusChanged {
                    val nowFocused = it.isFocused
                    isFocused = nowFocused
                    if (nowFocused) {
                        onFocused(season, isSelected)
                    }
                }
                .onPreviewKeyEvent { event ->
                    val native = event.nativeKeyEvent
                    if (native.action == AndroidKeyEvent.ACTION_DOWN) {
                        if (native.keyCode == AndroidKeyEvent.KEYCODE_MENU) {
                            longPressTriggered = true
                            onLongPress(season)
                            return@onPreviewKeyEvent true
                        }
                    }
                    if (longPressKeyTracker.handle(native, ::isSelectKey) {
                            longPressTriggered = true
                            onLongPress(season)
                        }
                    ) {
                        if (native.action == AndroidKeyEvent.ACTION_UP) {
                            longPressTriggered = false
                        }
                        return@onPreviewKeyEvent true
                    }
                    if (native.action == AndroidKeyEvent.ACTION_UP &&
                        longPressTriggered &&
                        (isSelectKey(native.keyCode) || native.keyCode == AndroidKeyEvent.KEYCODE_MENU)
                    ) {
                        longPressTriggered = false
                        return@onPreviewKeyEvent true
                    }
                    false
                }
                .semantics {
                    role = Role.Tab
                    selected = isSelected
                },
            shape = CardDefaults.shape(shape = tabShape),
            colors = CardDefaults.colors(
                containerColor = containerColor,
                focusedContainerColor = NuvioTheme.colors.Secondary
            ),
            border = if (isPosterMode && isSelected && !rowHasFocus) selectedPosterTabBorder else tabBorder,
            scale = tabScale
        ) {
            if (isPosterMode) {
                SeasonPosterImage(posterUrl = posterUrl, shape = tabShape)
            } else {
                Text(
                    text = label,
                    style = MaterialTheme.typography.titleMedium,
                    color = textColor,
                    modifier = Modifier.padding(vertical = 10.dp, horizontal = 20.dp)
                )
            }
        }
        if (isPosterMode) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = if (isHighlighted) FontWeight.SemiBold else FontWeight.Normal,
                color = if (isHighlighted) NuvioTheme.colors.TextPrimary else textSecondary,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .width(SEASON_TAB_POSTER_HEIGHT * SEASON_POSTER_ASPECT)
                    .padding(top = NuvioTheme.spacing.sm)
            )
        }
    }
}

@Composable
private fun SeasonPosterImage(posterUrl: String?, shape: Shape) {
    val context = LocalContext.current
    val cardDepthStyle = LocalCardDepthStyle.current
    val density = LocalDensity.current
    val height = SEASON_TAB_POSTER_HEIGHT
    val width = height * SEASON_POSTER_ASPECT
    val imageRequest = remember(posterUrl, density) {
        posterUrl?.let { url ->
            val widthPx = with(density) { width.roundToPx() }.coerceAtLeast(1)
            val heightPx = with(density) { height.roundToPx() }.coerceAtLeast(1)
            ImageRequest.Builder(context)
                .data(url)
                .crossfade(true)
                .size(width = widthPx * 2, height = heightPx * 2)
                .allowRgb565(false)
                .transformations(SmoothDownscaleTransformation(widthPx, heightPx))
                .build()
        }
    }
    Box(
        modifier = Modifier
            .size(width = width, height = height)
            .clip(shape)
            .background(NuvioTheme.colors.BackgroundCard)
            .nuvioCardDepth(
                shape = shape,
                surface = CardDepthSurface.POSTERS,
                style = cardDepthStyle
            )
    ) {
        if (imageRequest == null) {
            MonochromePosterPlaceholder(modifier = Modifier.fillMaxSize())
        } else {
            AsyncImage(
                model = imageRequest,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalFoundationApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun EpisodesRow(
    episodes: List<Video>,
    episodeProgressMap: Map<Pair<Int, Int>, com.nuvio.tv.domain.model.WatchProgress> = emptyMap(),
    episodeRatings: Map<Pair<Int, Int>, Double> = emptyMap(),
    watchedEpisodes: Set<Pair<Int, Int>> = emptySet(),
    rewatchedEpisodes: Set<Pair<Int, Int>> = emptySet(),
    episodeWatchedPendingKeys: Set<String> = emptySet(),
    blurUnwatchedEpisodes: Boolean = false,
    episodeOptionsOverlayStyle: EpisodeOptionsOverlayStyle = EpisodeOptionsOverlayStyle.ARTWORK,
    posterCardCornerRadiusDp: Int = 12,
    onEpisodeClick: (Video) -> Unit,
    canPlayEpisode: (Video) -> Boolean = { true },
    onEpisodeManualPlayClick: (Video) -> Unit = onEpisodeClick,
    onEpisodeStartFromBeginningClick: (Video) -> Unit = onEpisodeClick,
    onToggleEpisodeWatched: (Video) -> Unit,
    onMarkEpisodeRewatched: (Video) -> Unit = {},
    onUnmarkEpisodeRewatched: (Video) -> Unit = {},
    showManualPlayOption: Boolean = false,
    onMarkSeasonWatched: (Int) -> Unit = {},
    onMarkSeasonUnwatched: (Int) -> Unit = {},
    isSeasonFullyWatched: Boolean = false,
    selectedSeason: Int = 1,
    onOpenEpisodeComments: (Video) -> Unit = {},
    showOpenEpisodeComments: Boolean = false,
    onMarkPreviousEpisodesWatched: (Video) -> Unit = {},
    upFocusRequester: FocusRequester? = null,
    downFocusRequester: FocusRequester? = null,
    episodeFocusRequesters: MutableMap<String, FocusRequester> = mutableMapOf(),
    restoreEpisodeId: String? = null,
    restoreFocusToken: Int = 0,
    onRestoreFocusHandled: () -> Unit = {},
    onEpisodeFocused: (episodeId: String) -> Unit = {},
    scrollToEpisodeId: String? = null,
    onScrollToEpisodeHandled: () -> Unit = {},
    anchorEpisodeId: String? = null,
    windowResetKey: String? = null,
    ratingMedia: (Video) -> TrackingMediaReference? = { null },
    /**
     * Called when the user moves past the row's start (direction = -1) or end (direction = 1).
     * Return true if a season switch was triggered.
     */
    onSeasonEdgeReached: (direction: Int) -> Boolean = { false },
    /**
     * False while this row is animating out after a season change. Its cards stay focusable so the
     * focused card keeps focus until the new row takes it, but it no longer triggers season switches.
     */
    isInteractive: Boolean = true
) {
    val dedupedEpisodes = remember(episodes) { episodes.distinctBy { it.id } }
    var focusedEpisodeId by remember { mutableStateOf<String?>(null) }
    var optionsEpisode by remember { mutableStateOf<Video?>(null) }
    val isOverlayOpen = optionsEpisode != null
    val cardMetrics = rememberEpisodeCardMetrics(posterCardCornerRadiusDp)
    val density = LocalDensity.current
    val cardScrim = remember(cardMetrics.cardHeight, density) {
        createEpisodeCardScrim(with(density) { cardMetrics.cardHeight.roundToPx() })
    }
    val rowPrefetchStrategy = remember { LazyListPrefetchStrategy(nestedPrefetchItemCount = 2) }
    val initialEpisodeIndex = remember(dedupedEpisodes, restoreEpisodeId, scrollToEpisodeId, anchorEpisodeId) {
        val initialEpisodeId = restoreEpisodeId ?: scrollToEpisodeId ?: anchorEpisodeId
        val targetIndex = dedupedEpisodes.indexOfFirst { it.id == initialEpisodeId }
        if (restoreEpisodeId != null) {
            (targetIndex - 1).coerceAtLeast(0)
        } else {
            targetIndex.coerceAtLeast(0)
        }
    }
    val initialEpisodeScrollOffset = remember(initialEpisodeIndex, restoreEpisodeId, cardMetrics, density) {
        if (restoreEpisodeId != null && dedupedEpisodes.indexOfFirst { it.id == restoreEpisodeId } > 0) {
            with(density) { (cardMetrics.cardWidth / 3f + cardMetrics.itemSpacing * 2f).roundToPx() }
        } else {
            0
        }
    }
    val lazyListState = rememberLazyListState(
        initialFirstVisibleItemIndex = initialEpisodeIndex,
        initialFirstVisibleItemScrollOffset = initialEpisodeScrollOffset,
        prefetchStrategy = rowPrefetchStrategy
    )
    val episodeWindowIds = remember(dedupedEpisodes) { dedupedEpisodes.map { it.id } }
    lazyListState.keepDetailRowWindow(
        itemIds = episodeWindowIds,
        lazyKeyAt = { index -> dedupedEpisodes.getOrNull(index)?.id },
        resetKey = windowResetKey
    )
    val currentOnEpisodeClick by rememberUpdatedState(onEpisodeClick)
    var lastHorizontalKeyRepeatTime by remember { mutableStateOf(0L) }
    val episodeIds = remember(dedupedEpisodes) { dedupedEpisodes.mapTo(mutableSetOf()) { it.id } }
    LaunchedEffect(episodeIds, episodeFocusRequesters, isInteractive) {
        if (isInteractive) {
            episodeFocusRequesters.keys.retainAll(episodeIds)
        }
    }

    LaunchedEffect(restoreFocusToken, restoreEpisodeId, dedupedEpisodes) {
        if (restoreFocusToken <= 0 || restoreEpisodeId.isNullOrBlank()) return@LaunchedEffect
        if (dedupedEpisodes.none { it.id == restoreEpisodeId }) {
            if (dedupedEpisodes.isEmpty()) return@LaunchedEffect
            delay(EPISODE_RESTORE_FALLBACK_MS)
            if (dedupedEpisodes.none { it.id == restoreEpisodeId }) {
                onRestoreFocusHandled()
            }
            return@LaunchedEffect
        }
        val index = dedupedEpisodes.indexOfFirst { it.id == restoreEpisodeId }
        if (index >= 0) {
            val offsetPx = with(density) { (cardMetrics.cardWidth * 2f / 3f - cardMetrics.itemSpacing).roundToPx() }
            lazyListState.scrollToItem(index, scrollOffset = -offsetPx)
        }
        repeat(EPISODE_RESTORE_FOCUS_ATTEMPTS) {
            val requester = episodeFocusRequesters[restoreEpisodeId]
            if (requester != null && requester.requestFocusAfterFrames(frames = 1)) {
                delay(EPISODE_RESTORE_FALLBACK_MS)
                onRestoreFocusHandled()
                return@LaunchedEffect
            }
            withFrameNanos { }
        }
        onRestoreFocusHandled()
    }

    LaunchedEffect(scrollToEpisodeId, dedupedEpisodes) {
        if (scrollToEpisodeId.isNullOrBlank()) return@LaunchedEffect
        val index = dedupedEpisodes.indexOfFirst { it.id == scrollToEpisodeId }
        if (index < 0) return@LaunchedEffect
        val offsetPx = with(density) { (cardMetrics.cardWidth * 2f / 3f - cardMetrics.itemSpacing).roundToPx() }
        lazyListState.scrollToItem(index, scrollOffset = -offsetPx)
        onScrollToEpisodeHandled()
    }

    var anchorPlaced by remember { mutableStateOf(false) }
    LaunchedEffect(dedupedEpisodes) {
        if (anchorPlaced) return@LaunchedEffect
        if (!restoreEpisodeId.isNullOrBlank() || !scrollToEpisodeId.isNullOrBlank()) {
            anchorPlaced = true
            return@LaunchedEffect
        }
        val anchor = anchorEpisodeId ?: run {
            anchorPlaced = true
            return@LaunchedEffect
        }
        val index = dedupedEpisodes.indexOfFirst { it.id == anchor }
        if (index < 0) return@LaunchedEffect
        snapshotFlow { lazyListState.layoutInfo.visibleItemsInfo.map { it.index } }
            .first { it.isNotEmpty() }
        if (index !in lazyListState.layoutInfo.visibleItemsInfo.map { it.index }) {
            lazyListState.scrollToItem(index)
        }
        anchorPlaced = true
    }

    val endKey = RtlKeyUtils.endDpadKey(isRtlLayout())
    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                val isHorizontalKey = native.keyCode == AndroidKeyEvent.KEYCODE_DPAD_LEFT ||
                    native.keyCode == AndroidKeyEvent.KEYCODE_DPAD_RIGHT
                if (
                    isHorizontalKey &&
                    native.action == AndroidKeyEvent.ACTION_DOWN &&
                    native.repeatCount == 0
                ) {
                    val towardEnd = native.keyCode == endKey
                    val edgeEpisodeId = if (towardEnd) {
                        dedupedEpisodes.lastOrNull()?.id
                    } else {
                        dedupedEpisodes.firstOrNull()?.id
                    }
                    if (isInteractive && edgeEpisodeId != null && focusedEpisodeId == edgeEpisodeId) {
                        val direction = if (towardEnd) 1 else -1
                        if (onSeasonEdgeReached(direction)) return@onPreviewKeyEvent true
                    }
                }
                if (
                    isHorizontalKey &&
                    native.action == AndroidKeyEvent.ACTION_DOWN &&
                    native.repeatCount > 0
                ) {
                    val now = System.currentTimeMillis()
                    if (now - lastHorizontalKeyRepeatTime < EPISODE_SCROLL_REPEAT_THROTTLE_MS) {
                        return@onPreviewKeyEvent true
                    }
                    lastHorizontalKeyRepeatTime = now
                }
                false
            },
        state = lazyListState,
        contentPadding = PaddingValues(
            horizontal = cardMetrics.rowHorizontalPadding,
            vertical = cardMetrics.rowVerticalPadding
        ),
        horizontalArrangement = Arrangement.spacedBy(cardMetrics.itemSpacing)
    ) {
        items(
            items = dedupedEpisodes,
            key = { it.id },
            contentType = { EPISODE_CARD_CONTENT_TYPE }
        ) { episode ->
            val seasonEp = remember(episode.season, episode.episode) { episode.season?.let { s -> episode.episode?.let { e -> s to e } } }
            val progress = remember(seasonEp, episodeProgressMap) { seasonEp?.let { episodeProgressMap[it] } }
            val imdbRating = remember(seasonEp, episodeRatings) { seasonEp?.let { episodeRatings[it] } }
            val isMarkedWatched = remember(seasonEp, watchedEpisodes) { seasonEp?.let { watchedEpisodes.contains(it) } ?: false }
            val isMarkedRewatched = remember(seasonEp, rewatchedEpisodes) { seasonEp?.let { rewatchedEpisodes.contains(it) } ?: false }
            val episodeFocusRequester = remember(episode.id) { episodeFocusRequesters.getOrPut(episode.id) { FocusRequester() } }
            val episodeOnClick = remember(episode) { { currentOnEpisodeClick(episode) } }
            val episodeOnLongPress = remember(episode.id) { { optionsEpisode = episode } }
            val episodeOnFocused = remember(episode.id) {
                {
                    focusedEpisodeId = episode.id
                    onEpisodeFocused(episode.id)
                }
            }
            val isRestoreTarget = episode.id == restoreEpisodeId
            val episodeOnFocusRestored = remember(isRestoreTarget, onRestoreFocusHandled) {
                if (isRestoreTarget) onRestoreFocusHandled else null
            }
            EpisodeCard(
                episode = episode,
                watchProgress = progress,
                imdbRating = imdbRating,
                isMarkedWatched = isMarkedWatched,
                isMarkedRewatched = isMarkedRewatched,
                blurUnwatched = blurUnwatchedEpisodes,
                suppressMarquee = isOverlayOpen,
                cardMetrics = cardMetrics,
                scrim = cardScrim,
                onClick = episodeOnClick,
                onLongPress = episodeOnLongPress,
                upFocusRequester = upFocusRequester,
                downFocusRequester = downFocusRequester,
                focusRequester = episodeFocusRequester,
                isFocusEnabled = restoreEpisodeId.isNullOrBlank() || isRestoreTarget,
                onFocused = episodeOnFocused,
                onFocusRestored = episodeOnFocusRestored
            )
        }
    }

    optionsEpisode?.let { selectedEpisode ->
        val selectedWatched = selectedEpisode.season?.let { season ->
            selectedEpisode.episode?.let { episode ->
                episodeProgressMap[season to episode]?.isCompleted() == true
                    || watchedEpisodes.contains(season to episode)
            }
        } ?: false
        val isPending = episodeWatchedPendingKeys.contains(episodePendingKey(selectedEpisode))
        val firstEpisodeInSeason = dedupedEpisodes.minByOrNull { it.episode ?: Int.MAX_VALUE }
        val hasPreviousEpisodes = selectedEpisode.episode != null &&
            firstEpisodeInSeason?.episode != null &&
            selectedEpisode.episode > firstEpisodeInSeason.episode

        EpisodeOptionsOverlay(
            episode = selectedEpisode,
            imdbRating = selectedEpisode.season?.let { season ->
                selectedEpisode.episode?.let { episode -> episodeRatings[season to episode] }
            },
            isWatched = selectedWatched,
            isRewatched = selectedEpisode.season?.let { season ->
                selectedEpisode.episode?.let { episode -> rewatchedEpisodes.contains(season to episode) }
            } ?: false,
            hasActiveRewatch = rewatchedEpisodes.isNotEmpty(),
            blurUnwatchedEpisodes = blurUnwatchedEpisodes,
            style = episodeOptionsOverlayStyle,
            isPending = isPending,
            isSeasonFullyWatched = isSeasonFullyWatched,
            hasPreviousEpisodes = hasPreviousEpisodes,
            hasProgress = selectedEpisode.season?.let { season ->
                selectedEpisode.episode?.let { episode ->
                    episodeProgressMap[season to episode]?.let { progress ->
                        !progress.isCompleted() && progress.position > 0
                    }
                }
            } ?: false,
            onDismiss = { optionsEpisode = null },
            onNavigateEpisode = { step ->
                adjacentEpisode(dedupedEpisodes, selectedEpisode, step)?.let { optionsEpisode = it }
            },
            isPlayEnabled = canPlayEpisode(selectedEpisode),
            onPlay = {
                onEpisodeClick(selectedEpisode)
                optionsEpisode = null
            },
            onStartFromBeginning = {
                onEpisodeStartFromBeginningClick(selectedEpisode)
                optionsEpisode = null
            },
            onOpenEpisodeComments = {
                onOpenEpisodeComments(selectedEpisode)
                optionsEpisode = null
            },
            showOpenEpisodeComments = showOpenEpisodeComments,
            onPlayManually = {
                onEpisodeManualPlayClick(selectedEpisode)
                optionsEpisode = null
            },
            showPlayManually = showManualPlayOption && canPlayEpisode(selectedEpisode),
            showPlayIncognito = true,
            onToggleWatched = {
                onToggleEpisodeWatched(selectedEpisode)
                optionsEpisode = null
            },
            onMarkRewatched = {
                onMarkEpisodeRewatched(selectedEpisode)
                optionsEpisode = null
            },
            onUnmarkRewatched = {
                onUnmarkEpisodeRewatched(selectedEpisode)
                optionsEpisode = null
            },
            onMarkSeasonWatched = {
                onMarkSeasonWatched(selectedSeason)
                optionsEpisode = null
            },
            onMarkSeasonUnwatched = {
                onMarkSeasonUnwatched(selectedSeason)
                optionsEpisode = null
            },
            onMarkPreviousEpisodesWatched = {
                onMarkPreviousEpisodesWatched(selectedEpisode)
                optionsEpisode = null
            },
            ratingMedia = ratingMedia(selectedEpisode)
        )
    }
}

private fun createEpisodeCardScrim(heightPx: Int): ImageBitmap {
    // Floor-fade text-protection scrim across the whole card: fully transparent
    // over the artwork up top, easing in gradually (no abrupt onset, which banded
    // into a visible "line" over smooth/blurred thumbnails) and ramping to ~95%
    // black in the bottom strip where the text sits. The scrim - not the shadow -
    // carries legibility (WCAG 3:1 title / ~4.5:1 description).
    val scrim = ImageBitmap(1, heightPx)
    val gradient = Paint().apply {
        shader = LinearGradientShader(
            from = Offset.Zero,
            to = Offset(0f, heightPx.toFloat()),
            colors = listOf(
                Color.Transparent,
                Color.Black.copy(alpha = 0.04f),
                Color.Black.copy(alpha = 0.26f),
                Color.Black.copy(alpha = 0.56f),
                Color.Black.copy(alpha = 0.76f),
                Color.Black.copy(alpha = 0.88f),
                Color.Black.copy(alpha = 0.95f),
            ),
            colorStops = listOf(0.0f, 0.20f, 0.38f, 0.54f, 0.70f, 0.86f, 1.0f)
        )
    }
    Canvas(scrim).drawRect(0f, 0f, 1f, heightPx.toFloat(), gradient)
    return scrim
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun EpisodeCard(
    episode: Video,
    watchProgress: com.nuvio.tv.domain.model.WatchProgress? = null,
    imdbRating: Double? = null,
    isMarkedWatched: Boolean = false,
    isMarkedRewatched: Boolean = false,
    blurUnwatched: Boolean = false,
    suppressMarquee: Boolean = false,
    cardMetrics: EpisodeCardMetrics,
    scrim: ImageBitmap,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
    upFocusRequester: FocusRequester? = null,
    downFocusRequester: FocusRequester? = null,
    focusRequester: FocusRequester,
    isFocusEnabled: Boolean = true,
    onFocused: (() -> Unit)? = null,
    onFocusRestored: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val formattedDate = remember(episode.released) {
        episode.released?.let(::formatEpisodeCardDate).orEmpty()
    }
    val runtimeLabel = remember(episode.runtime) {
        episode.runtime?.takeIf { it > 0 }?.let(::formatEpisodeRuntime)
    }
    val ratingLabel = remember(imdbRating) {
        imdbRating?.takeIf { it > 0.0 }?.let { String.format(Locale.US, "%.1f", it) }
    }
    val description = remember(episode.overview) { episode.overview?.trim().orEmpty() }
    val isWatched = remember(watchProgress, isMarkedWatched) { watchProgress?.isCompleted() == true || isMarkedWatched }
    val shouldBlur = remember(blurUnwatched, isWatched) { blurUnwatched && !isWatched }
    val progressPercent = remember(watchProgress) { watchProgress?.progressPercentage ?: 0f }
    val showProgress = remember(watchProgress) { watchProgress?.isInProgress() == true }
    val showCompletedBadge = isWatched
    // The check marks any watched episode. The R beside it is the rewatch marker and only appears
    // when the running session has covered this exact episode.
    val showRewatchBadge = showCompletedBadge && isMarkedRewatched
    val showNotStartedBadge = !showCompletedBadge && !showProgress
    val isUnavailable = remember(episode.available) { episode.available == false }
    val cardBgColor = NuvioTheme.colors.BackgroundCard
    val isFocusedState = remember { mutableStateOf(false) }
    val cardCornerRadius = remember(cardMetrics.cornerRadius, density) {
        with(density) { cardMetrics.cornerRadius.toPx() }
    }
    var isFocused by isFocusedState
    var longPressTriggered by remember { mutableStateOf(false) }
    val longPressKeyTracker = rememberLongPressKeyTracker()
    val shape = remember(cardMetrics.cornerRadius) { RoundedCornerShape(cardMetrics.cornerRadius) }
    val cardDepthStyle = LocalCardDepthStyle.current
    val thumbnailWidthPx = remember(cardMetrics.cardWidth, density) {
        with(density) { cardMetrics.cardWidth.roundToPx() }
    }
    val thumbnailHeightPx = remember(cardMetrics.cardHeight, density) {
        with(density) { cardMetrics.cardHeight.roundToPx() }
    }
    val overlayBrush = remember {
        Brush.verticalGradient(
            colorStops = arrayOf(
                0.0f to Color.Transparent,
                0.15f to Color.Black.copy(alpha = 0.08f),
                0.35f to Color.Black.copy(alpha = 0.28f),
                0.60f to Color.Black.copy(alpha = 0.72f),
                0.85f to Color.Black.copy(alpha = 0.90f),
                1.0f to Color.Black.copy(alpha = 0.96f)
            )
        )
    }
    val typography = MaterialTheme.typography
    val episodeBadgeStyle = remember(typography, cardMetrics) {
        typography.labelSmall.copy(
            fontWeight = FontWeight.SemiBold,
            letterSpacing = cardMetrics.episodeBadgeLetterSpacing,
            color = Color.White.copy(alpha = 0.9f)
        )
    }
    val titleStyle = remember(typography, cardMetrics) {
        typography.titleMedium.copy(
            fontWeight = FontWeight.ExtraBold,
            lineHeight = cardMetrics.titleLineHeight,
            shadow = Shadow(
                color = Color.Black,
                offset = Offset(0f, 1f),
                blurRadius = 1f
            )
        )
    }
    val descriptionStyle = remember(typography, cardMetrics) {
        typography.bodySmall.copy(
            color = Color.White.copy(alpha = 0.9f),
            lineHeight = cardMetrics.descriptionLineHeight,
            shadow = Shadow(
                color = Color.Black,
                offset = Offset(0f, 1f),
                blurRadius = 1f
            )
        )
    }
    val textSecondary = NuvioTheme.colors.TextSecondary
    val metaLabelStyle = remember(typography, textSecondary) {
        typography.labelSmall.copy(color = textSecondary)
    }
    val ratingStyle = remember(typography) {
        typography.labelSmall.copy(
            color = NuvioPrimitives.imdb,
            fontWeight = FontWeight.SemiBold
        )
    }
    val badgeBgColor = remember { Color.Black.copy(alpha = 0.42f) }
    val badgeShape = remember(cardMetrics.episodeBadgeCornerRadius) { RoundedCornerShape(cardMetrics.episodeBadgeCornerRadius) }
    val progressBgColor = remember { Color.Black.copy(alpha = 0.45f) }
    val notStartedBadgeColor = remember(textSecondary) { textSecondary.copy(alpha = 0.9f) }
    val thumbnailRequest = remember(context, episode.thumbnail, thumbnailWidthPx, thumbnailHeightPx, shouldBlur) {
        ImageRequest.Builder(context)
            .data(episode.thumbnail)
            .crossfade(true)
            .size(width = thumbnailWidthPx, height = thumbnailHeightPx)
            .apply {
                if (shouldBlur) {
                    transformations(com.nuvio.tv.ui.util.BlurTransformation())
                }
            }
            .build()
    }
    val overlayBackdropUrl = remember(episode.thumbnail) {
        episodeOverlayBackdropUrl(episode.thumbnail)
    }
    val overlayBackdropWidthPx = remember(configuration, density) {
        with(density) { configuration.screenWidthDp.dp.roundToPx() }
    }
    val overlayBackdropHeightPx = remember(configuration, density) {
        with(density) { configuration.screenHeightDp.dp.roundToPx() }
    }
    val imageLoader = context.imageLoader
    val overlayPrefetchUrl = remember(episode.thumbnail, shouldBlur) {
        if (shouldBlur) {
            episode.thumbnail?.takeIf { it.isNotBlank() }
        } else {
            overlayBackdropUrl
        }
    }
    LaunchedEffect(
        isFocused,
        overlayPrefetchUrl,
        overlayBackdropWidthPx,
        overlayBackdropHeightPx,
        shouldBlur
    ) {
        if (!isFocused) return@LaunchedEffect
        val url = overlayPrefetchUrl ?: return@LaunchedEffect
        if (overlayBackdropWidthPx <= 0 || overlayBackdropHeightPx <= 0) return@LaunchedEffect
        delay(EPISODE_OVERLAY_PREFETCH_DELAY_MS)
        val (decodeWidthPx, decodeHeightPx) = episodeOverlayBackdropDecodeSize(
            overlayBackdropWidthPx,
            overlayBackdropHeightPx,
            shouldBlur
        )
        val cacheKey = episodeOverlayBackdropMemoryCacheKey(
            url,
            decodeWidthPx,
            decodeHeightPx,
            shouldBlur
        )
        if (imageLoader.memoryCache?.get(MemoryCache.Key(cacheKey)) != null) return@LaunchedEffect
        imageLoader.enqueue(
            episodeOverlayBackdropRequest(
                context,
                url,
                overlayBackdropWidthPx,
                overlayBackdropHeightPx,
                blur = shouldBlur
            )
        )
    }
    val strEpisode = stringResource(R.string.episodes_episode)
    val strUnavailable = stringResource(R.string.episodes_unavailable)
    val episodeCode = remember(episode.episode, strEpisode) {
        val prefix = strEpisode.uppercase(Locale.getDefault())
        episode.episode?.let { number -> "$prefix $number" } ?: prefix
    }

    val primaryColor = NuvioTheme.colors.Secondary
    val textPrimary = NuvioTheme.colors.TextPrimary
    val focusRingBorder = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs)

    LightweightCard(
        onClick = {
            if (longPressTriggered) {
                longPressTriggered = false
            } else {
                onClick()
            }
        },
        modifier = Modifier
            .width(cardMetrics.cardWidth)
            .focusRequester(focusRequester)
            .onFocusChanged {
                isFocused = it.isFocused
                if (it.isFocused) {
                    onFocused?.invoke()
                    onFocusRestored?.invoke()
                }
            }
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                if (native.action == AndroidKeyEvent.ACTION_DOWN) {
                    if (native.keyCode == AndroidKeyEvent.KEYCODE_MENU) {
                        longPressTriggered = true
                        onLongPress()
                        return@onPreviewKeyEvent true
                    }
                }
                if (longPressKeyTracker.handle(native, ::isSelectKey) {
                        longPressTriggered = true
                        onLongPress()
                    }
                ) {
                    if (native.action == AndroidKeyEvent.ACTION_UP) {
                        longPressTriggered = false
                    }
                    return@onPreviewKeyEvent true
                }
                if (native.action == AndroidKeyEvent.ACTION_UP &&
                    longPressTriggered &&
                    (isSelectKey(native.keyCode) || native.keyCode == AndroidKeyEvent.KEYCODE_MENU)
                ) {
                    longPressTriggered = false
                    return@onPreviewKeyEvent true
                }
                false
            }
            .focusProperties {
                canFocus = isFocusEnabled
                if (upFocusRequester != null) {
                    up = upFocusRequester
                }
                if (downFocusRequester != null) {
                    down = downFocusRequester
                }
            },
        shape = shape,
        containerColor = Color.Transparent,
        focusedBorder = Border(
            border = focusRingBorder,
            shape = shape
        )
    ) {
        Box(
            modifier = Modifier
                .width(cardMetrics.cardWidth)
                .height(cardMetrics.cardHeight)
                .clip(shape)
                .nuvioCardDepth(
                    shape = shape,
                    surface = CardDepthSurface.EPISODE_CARDS,
                    style = cardDepthStyle,
                    fallbackBorderAlpha = 0.12f
                )
        ) {
            val bgPainter = remember(cardBgColor) { androidx.compose.ui.graphics.painter.ColorPainter(cardBgColor) }
            AsyncImage(
                model = thumbnailRequest,
                // The card announces the episode title through FocusMarqueeText below, so the
                // artwork must not repeat it.
                contentDescription = null,
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds()

                    //Gradient for text legibility
                    .drawWithContent {
                        drawContent()
                        drawImage(
                            image = scrim,
                            dstSize = IntSize(ceil(size.width).toInt(), ceil(size.height).toInt()),
                            alpha = if (isFocusedState.value) 1f else 0.94f,
                            filterQuality = FilterQuality.None
                        )
                    },
                contentScale = ContentScale.Crop,
                placeholder = bgPainter,
                error = bgPainter,
                fallback = bgPainter
            )

            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(
                        start = cardMetrics.contentPadding,
                        end = cardMetrics.contentPadding,
                        top = cardMetrics.contentPadding,
                        bottom = cardMetrics.contentBottomPadding
                    ),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .background(
                            color = badgeBgColor,
                            shape = badgeShape
                        )
                        .padding(
                            horizontal = cardMetrics.episodeBadgeHorizontalPadding,
                            vertical = cardMetrics.episodeBadgeVerticalPadding
                        )
                ) {
                    NuvioFastText(
                        text = episodeCode,
                        style = episodeBadgeStyle,
                        color = Color.Unspecified,
                        maxLines = 1
                    )
                }

                val episodeName = episode.title.localizeEpisodeTitle(context)
                FocusMarqueeText(
                    text = episodeName,
                    focused = isFocused && !suppressMarquee,
                    modifier = Modifier.align(episodeName.contentTextDirection().toAbsoluteAlignment()),
                    style = titleStyle.copy(textDirection = episodeName.contentTextDirection()),
                    color = textPrimary,
                )

                if (description.isNotBlank()) {
                    NuvioFastText(
                        text = description,
                        modifier = Modifier.align(description.contentTextDirection().toAbsoluteAlignment()),
                        style = descriptionStyle.copy(textDirection = description.contentTextDirection()),
                        color = Color.Unspecified,
                        maxLines = cardMetrics.descriptionMaxLines,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (runtimeLabel != null || ratingLabel != null || formattedDate.isNotBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        runtimeLabel?.let { runtime ->
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Schedule,
                                    contentDescription = null,
                                    tint = textSecondary,
                                    modifier = Modifier.size(cardMetrics.metadataIconSize)
                                )
                                NuvioFastText(
                                    text = runtime,
                                    style = metaLabelStyle,
                                    color = Color.Unspecified,
                                    maxLines = 1
                                )
                            }
                        }

                        ratingLabel?.let { rating ->
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                ImdbRatingSourceLabel(
                                    logoModifier = Modifier
                                        .width(cardMetrics.imdbLogoWidth)
                                        .height(cardMetrics.imdbLogoHeight),
                                    textStyle = metaLabelStyle,
                                    textColor = textSecondary
                                )
                                NuvioFastText(
                                    text = rating,
                                    style = ratingStyle,
                                    color = Color.Unspecified,
                                    maxLines = 1
                                )
                            }
                        }

                        if (formattedDate.isNotBlank()) {
                            NuvioFastText(
                                text = formattedDate,
                                style = metaLabelStyle.copy(textAlign = TextAlign.End),
                                color = Color.Unspecified,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            if (showProgress) {
                val progressBarRadius = cardMetrics.progressBarHeight / 2
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(
                            start = cardMetrics.contentPadding,
                            end = cardMetrics.contentPadding,
                            bottom = cardMetrics.contentPadding * 0.5f
                        )
                        .fillMaxWidth()
                        .height(cardMetrics.progressBarHeight)
                        .drawWithCache {
                            val r = progressBarRadius.toPx()
                            val cr = androidx.compose.ui.geometry.CornerRadius(r)
                            val fillWidth = size.width * progressPercent
                            onDrawBehind {
                                drawRoundRect(color = progressBgColor, cornerRadius = cr)
                                drawRoundRect(
                                    color = primaryColor,
                                    size = androidx.compose.ui.geometry.Size(fillWidth, size.height),
                                    cornerRadius = cr
                                )
                            }
                        }
                )
            }

            if (showCompletedBadge) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(
                            end = cardMetrics.statusBadgeInset,
                            top = cardMetrics.statusBadgeInset
                        ),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (showRewatchBadge) {
                        RewatchMarker(
                            size = cardMetrics.statusBadgeSize,
                            iconSize = cardMetrics.statusRewatchIconSize
                        )
                    }
                    WatchedMarker(
                        size = cardMetrics.statusBadgeSize,
                        iconSize = cardMetrics.statusIconSize
                    )
                }
            }

            if (isUnavailable) {
                Box(
                    modifier = Modifier
                        .align(if (showCompletedBadge) Alignment.TopStart else Alignment.TopEnd)
                        .padding(
                            start = if (showCompletedBadge) cardMetrics.statusBadgeInset else 0.dp,
                            end = if (showCompletedBadge) 0.dp else cardMetrics.statusBadgeInset,
                            top = cardMetrics.statusBadgeInset
                        )
                        .background(
                            color = Color(0xCC5D4037),
                            shape = badgeShape
                        )
                        .padding(
                            horizontal = cardMetrics.episodeBadgeHorizontalPadding,
                            vertical = cardMetrics.episodeBadgeVerticalPadding
                        )
                ) {
                    NuvioFastText(
                        text = strUnavailable.uppercase(Locale.getDefault()),
                        style = episodeBadgeStyle,
                        color = Color.Unspecified,
                        maxLines = 1
                    )
                }
            } else if (showNotStartedBadge) {
                val dashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(7f, 5f), 0f) }
                Canvas(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(
                            end = cardMetrics.statusBadgeInset,
                            top = cardMetrics.statusBadgeInset
                        )
                        .size(cardMetrics.statusBadgeSize)
                ) {
                    drawCircle(
                        color = notStartedBadgeColor,
                        style = Stroke(
                            width = NuvioTheme.spacing.xxs.toPx(),
                            pathEffect = dashEffect
                        )
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun SeasonOptionsDialog(
    season: Int,
    isFullyWatched: Boolean,
    hasPreviousSeasons: Boolean = false,
    onDismiss: () -> Unit,
    onMarkSeasonWatched: () -> Unit,
    onMarkSeasonUnwatched: () -> Unit,
    onMarkPreviousSeasonsWatched: () -> Unit = {}
) {
    val primaryFocusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        primaryFocusRequester.requestFocus()
    }

    NuvioDialog(
        onDismiss = onDismiss,
        title = if (season == 0) stringResource(R.string.episodes_specials) else stringResource(R.string.episodes_season, season),
        subtitle = stringResource(R.string.episodes_season_actions)
    ) {
        Button(
            onClick = if (isFullyWatched) onMarkSeasonUnwatched else onMarkSeasonWatched,
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(primaryFocusRequester),
            colors = ButtonDefaults.colors(
                containerColor = NuvioTheme.colors.BackgroundCard,
                contentColor = NuvioTheme.colors.TextPrimary
            )
        ) {
            Text(if (isFullyWatched) stringResource(R.string.episodes_mark_season_unwatched) else stringResource(R.string.episodes_mark_season_watched))
        }

        if (hasPreviousSeasons && season > 0) {
            Button(
                onClick = onMarkPreviousSeasonsWatched,
                colors = ButtonDefaults.colors(
                    containerColor = NuvioTheme.colors.BackgroundCard,
                    contentColor = NuvioTheme.colors.TextPrimary
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(R.string.episodes_mark_previous_seasons_watched))
            }
        }
    }
}

private data class EpisodeCardMetrics(
    val rowHorizontalPadding: Dp,
    val rowVerticalPadding: Dp,
    val itemSpacing: Dp,
    val cardWidth: Dp,
    val cardHeight: Dp,
    val cornerRadius: Dp,
    val contentPadding: Dp,
    val contentBottomPadding: Dp,
    val episodeBadgeHorizontalPadding: Dp,
    val episodeBadgeVerticalPadding: Dp,
    val episodeBadgeCornerRadius: Dp,
    val episodeBadgeLetterSpacing: androidx.compose.ui.unit.TextUnit,
    val titleLineHeight: androidx.compose.ui.unit.TextUnit,
    val descriptionLineHeight: androidx.compose.ui.unit.TextUnit,
    val descriptionMaxLines: Int,
    val metadataIconSize: Dp,
    val imdbLogoWidth: Dp,
    val imdbLogoHeight: Dp,
    val progressBarHeight: Dp,
    val statusBadgeSize: Dp,
    val statusIconSize: Dp,
    val statusRewatchIconSize: Dp,
    val statusBadgeInset: Dp
)

@Composable
private fun rememberEpisodeCardMetrics(posterCardCornerRadiusDp: Int = 12): EpisodeCardMetrics {
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val userCornerRadius = posterCardCornerRadiusDp.dp
    return remember(screenWidthDp, userCornerRadius) {
        when {
            screenWidthDp >= 1300 -> EpisodeCardMetrics(
                rowHorizontalPadding = NuvioTheme.spacing.huge,
                rowVerticalPadding = 18.dp,
                itemSpacing = 20.dp,
                cardWidth = 400.dp,
                cardHeight = 263.dp,
                cornerRadius = userCornerRadius,
                contentPadding = 20.dp,
                contentBottomPadding = NuvioTheme.spacing.xl,
                episodeBadgeHorizontalPadding = 10.dp,
                episodeBadgeVerticalPadding = 5.dp,
                episodeBadgeCornerRadius = NuvioTheme.spacing.sm,
                episodeBadgeLetterSpacing = 1.0.sp,
                titleLineHeight = 28.sp,
                descriptionLineHeight = 22.sp,
                descriptionMaxLines = 4,
                metadataIconSize = NuvioTheme.spacing.lg,
                imdbLogoWidth = 28.dp,
                imdbLogoHeight = 14.dp,
                progressBarHeight = NuvioTheme.spacing.xs,
                statusBadgeSize = NuvioTheme.spacing.xxl,
                statusIconSize = 23.dp,
                statusRewatchIconSize = 26.dp,
                statusBadgeInset = NuvioTheme.spacing.lg
            )

            screenWidthDp >= 1000 -> EpisodeCardMetrics(
                rowHorizontalPadding = 52.dp,
                rowVerticalPadding = 18.dp,
                itemSpacing = 18.dp,
                cardWidth = 360.dp,
                cardHeight = 235.dp,
                cornerRadius = userCornerRadius,
                contentPadding = 18.dp,
                contentBottomPadding = 22.dp,
                episodeBadgeHorizontalPadding = 9.dp,
                episodeBadgeVerticalPadding = NuvioTheme.spacing.xs,
                episodeBadgeCornerRadius = 7.dp,
                episodeBadgeLetterSpacing = 0.9.sp,
                titleLineHeight = 25.sp,
                descriptionLineHeight = 20.sp,
                descriptionMaxLines = 4,
                metadataIconSize = 15.dp,
                imdbLogoWidth = 26.dp,
                imdbLogoHeight = 13.dp,
                progressBarHeight = NuvioTheme.spacing.xs,
                statusBadgeSize = 28.dp,
                statusIconSize = 20.dp,
                statusRewatchIconSize = 23.dp,
                statusBadgeInset = 14.dp
            )

            screenWidthDp >= 760 -> EpisodeCardMetrics(
                rowHorizontalPadding = NuvioTheme.spacing.xxxl,
                rowVerticalPadding = NuvioTheme.spacing.lg,
                itemSpacing = NuvioTheme.spacing.lg,
                cardWidth = 320.dp,
                cardHeight = 207.dp,
                cornerRadius = userCornerRadius,
                contentPadding = NuvioTheme.spacing.lg,
                contentBottomPadding = 20.dp,
                episodeBadgeHorizontalPadding = NuvioTheme.spacing.sm,
                episodeBadgeVerticalPadding = NuvioTheme.spacing.xs,
                episodeBadgeCornerRadius = 6.dp,
                episodeBadgeLetterSpacing = 0.9.sp,
                titleLineHeight = 22.sp,
                descriptionLineHeight = 18.sp,
                descriptionMaxLines = 3,
                metadataIconSize = 14.dp,
                imdbLogoWidth = NuvioTheme.spacing.xl,
                imdbLogoHeight = NuvioTheme.spacing.md,
                progressBarHeight = NuvioTheme.spacing.xs,
                statusBadgeSize = NuvioTheme.spacing.xl,
                statusIconSize = 17.dp,
                statusRewatchIconSize = 19.dp,
                statusBadgeInset = NuvioTheme.spacing.md
            )

            else -> EpisodeCardMetrics(
                rowHorizontalPadding = NuvioTheme.spacing.xxl,
                rowVerticalPadding = 14.dp,
                itemSpacing = 14.dp,
                cardWidth = 280.dp,
                cardHeight = 179.dp,
                cornerRadius = userCornerRadius,
                contentPadding = 14.dp,
                contentBottomPadding = NuvioTheme.spacing.lg,
                episodeBadgeHorizontalPadding = 7.dp,
                episodeBadgeVerticalPadding = 3.dp,
                episodeBadgeCornerRadius = 5.dp,
                episodeBadgeLetterSpacing = 0.8.sp,
                titleLineHeight = 19.sp,
                descriptionLineHeight = 16.sp,
                descriptionMaxLines = 3,
                metadataIconSize = 13.dp,
                imdbLogoWidth = 22.dp,
                imdbLogoHeight = 11.dp,
                progressBarHeight = NuvioTheme.spacing.xs,
                statusBadgeSize = 22.dp,
                statusIconSize = 16.dp,
                statusRewatchIconSize = 18.dp,
                statusBadgeInset = 10.dp
            )
        }
    }
}

private fun formatEpisodeRuntime(runtimeMinutes: Int): String {
    return episodeRuntimeLabels.getOrPut(Locale.getDefault() to runtimeMinutes) {
        formatRuntimeMinutes(runtimeMinutes).orEmpty()
    }
}

private fun formatEpisodeCardDate(isoDate: String): String {
    val formatter = episodeDateFormatters.getOrPut(Locale.getDefault()) {
        val locale = Locale.getDefault()
        val bestPattern = android.text.format.DateFormat.getBestDateTimePattern(locale, "dMMMMy")
        java.time.format.DateTimeFormatter.ofPattern(bestPattern, locale)
    }
    val localDate = parseEpisodeReleaseLocalDate(isoDate) ?: return ""
    return formatter.format(localDate)
}

private fun isSelectKey(keyCode: Int): Boolean {
    return keyCode == AndroidKeyEvent.KEYCODE_DPAD_CENTER ||
        keyCode == AndroidKeyEvent.KEYCODE_ENTER ||
        keyCode == AndroidKeyEvent.KEYCODE_NUMPAD_ENTER
}

private fun episodePendingKey(video: Video): String {
    return "${video.id}:${video.season ?: -1}:${video.episode ?: -1}"
}
